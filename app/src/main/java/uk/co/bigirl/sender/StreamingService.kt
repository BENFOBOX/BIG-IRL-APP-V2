package uk.co.bigirl.sender

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.view.SurfaceView
import androidx.core.app.NotificationCompat
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.gl.render.filters.`object`.TextFilterRender
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.encoder.input.sources.video.VideoFileSource
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.utils.gl.AspectRatioMode
import com.pedro.library.base.StreamBase
import com.pedro.library.generic.GenericStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CopyOnWriteArraySet

class StreamingService : Service(), ConnectChecker {

    interface Listener {
        fun onStreamState(state: StreamState)
        fun onStreamStopped() {}
    }

    private fun updateBondedLinkCount(count: Int) {
        mainHandler.post {
            if (state.transportMode != TransportMode.BONDED_SRT) return@post
            if (state.bondedLinksConnected != count.coerceIn(0, 2)) {
                StreamDiagnostics.append(this, "SRT redundancy links changed | ${count.coerceIn(0, 2)}/2")
            }
            state = state.copy(bondedLinksConnected = count.coerceIn(0, 2))
            if (state.isStreaming && count > 0) {
                updateMessage("Live over Bonded SRT | ${state.bondedLinksConnected}/2 links")
            } else {
                publishState()
            }
        }
    }

    private fun updateRistLinkMask(mask: Int) {
        mainHandler.post {
            if (!state.transportMode.isRist) {
                return@post
            }
            if (!state.wantsStreaming) return@post
            val maxLinks = state.transportMode.networkPaths?.maxPaths ?: 1
            val safeMask = mask and 3
            if (state.ristPathMask != safeMask) {
                StreamDiagnostics.append(
                    this,
                    "RIST paths changed | wifi=${safeMask and 1 != 0} | sim=${safeMask and 2 != 0}",
                )
            }
            state = state.copy(
                ristLinksConnected = Integer.bitCount(safeMask).coerceAtMost(maxLinks),
                ristPathMask = safeMask,
            )
            if (state.isStreaming) {
                updateMessage(
                    "RIST | ${ristPathSummary()} | " +
                        "${state.ristLinksConnected}/$maxLinks links",
                )
            } else {
                publishState()
            }
        }
    }

    private fun ristPathSummary(): String {
        val wifi = if (state.ristPathMask and 1 != 0) "up" else "down"
        val sim = if (state.ristPathMask and 2 != 0) "up" else "down"
        return when (state.transportMode.networkPaths) {
            NetworkPathSelection.WIFI_ONLY -> "Wi-Fi $wifi"
            NetworkPathSelection.SIM_ONLY -> "SIM $sim"
            NetworkPathSelection.WIFI_AND_SIM -> "Wi-Fi $wifi | SIM $sim"
            null -> "No selected network"
        }
    }

    private fun updateSrtlaLinkCount(count: Int, total: Int) {
        mainHandler.post {
            if (!state.transportMode.isSrtla || !state.wantsStreaming) return@post
            val previousCount = state.srtlaLinksConnected
            val previousTotal = state.srtlaLinksTotal
            if (previousCount != count || previousTotal != total) {
                StreamDiagnostics.append(this, "SRTLA receiver links changed | $count/$total")
            }
            state = state.copy(
                srtlaLinksConnected = count.coerceIn(0, total),
                srtlaLinksTotal = total,
            )
            if (
                state.isStreaming &&
                (previousCount != state.srtlaLinksConnected || previousTotal != total)
            ) {
                updateMessage(
                    "SRTLA | ${state.srtlaLinksConnected}/${state.srtlaLinksTotal} receiver links",
                )
            } else {
                publishState()
            }
        }
    }

    data class StreamState(
        val message: String = "Ready",
        val isPrepared: Boolean = false,
        val isStreaming: Boolean = false,
        val wantsStreaming: Boolean = false,
        val isReconnecting: Boolean = false,
        val bitrateKbps: Long = 0,
        val requestedBitrateKbps: Long = 8_000,
        val endpoint: String = "",
        val profile: StreamProfile = StreamProfile.MAXIMUM_1080P60,
        val transportMode: TransportMode = TransportMode.SINGLE_SRT,
        val bondedLinksConnected: Int = 0,
        val ristLinksConnected: Int = 0,
        val ristPathMask: Int = 0,
        internal val wifiTxRate: PathTxRate? = null,
        internal val simTxRate: PathTxRate? = null,
        val srtlaLinksConnected: Int = 0,
        val srtlaLinksTotal: Int = 0,
        val torchEnabled: Boolean = false,
        val benchmarkVideo: Boolean = false,
    )

    inner class LocalBinder : Binder() {
        fun service(): StreamingService = this@StreamingService
    }

    companion object {
        private const val TAG = "BIG_IRL_V2"
        private const val CHANNEL_ID = "big_irl_streaming"
        private const val NOTIFICATION_ID = 1001
        private const val SRTLA_POLL_INTERVAL_MS = 500L
        private const val SRTLA_PATH_RETRY_MS = 1_000L
        private const val SRTLA_PATH_RETRY_LIMIT = 8
        private const val HUD_TEXT_SIZE = 44f
        private const val HUD_FRAME_WIDTH_PX = 1080f
        private const val HUD_FRAME_HEIGHT_PX = 1920f
        private const val HUD_TOP_MARGIN_PCT = 3f
        private const val SRTLA_LINK_TIMEOUT_MS = 15_000L
        private const val STREAMBOX_SESSION_BASE_URL =
            "http://100.68.249.56:8082/session"
        private const val STREAMBOX_CONNECT_TIMEOUT_MS = 2_000
        private const val STREAMBOX_READ_TIMEOUT_MS = 2_000
        private const val STREAMBOX_CONTROL_WAIT_MS = 3_000L
        private const val EMBEDDED_CONTROL_WAIT_MS = 7_500L
        const val ACTION_KILL_STREAM = "uk.co.bigirl.sender.KILL_STREAM"

        private val RETRY_DELAYS_MS =
            longArrayOf(0, 500, 1_000, 2_000, 5_000)
    }

    private val binder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()
    internal val testController by lazy { RemoteTestController(this) }

    private lateinit var stream: StreamBase

    private var state = StreamState()
    private var wakeLock: PowerManager.WakeLock? = null
    private var activeSurface: SurfaceView? = null
    private var lastSurface: SurfaceView? = null
    private var benchmarkVideoUri: Uri? = null
    private var retainedBenchmarkVideoUri: Uri? = null
    private var retryIndex = 0
    private var retryRunnable: Runnable? = null
    private var userStopping = false
    private var ristSessionStartConfirmed = false
    private var previewAttachInProgress = false
    private var appForeground = true
    private val connectivityManager by lazy {
        getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
    }
    private var cellularNetwork: Network? = null
    private var cellularRequestActive = false
    private var wifiNetwork: Network? = null
    private var wifiRequestActive = false
    private var srtlaProxy: SrtlaProxy? = null
    private var srtlaPoll: Runnable? = null
    private var testFpsLimitOverridden = false
    private var connectAttempt = 0L
    @Volatile private var encoderFpsSample: Pair<Int, Long>? = null

    internal fun currentEncoderFps(): Int? {
        val sample = encoderFpsSample ?: return null
        return sample.first.takeIf {
            state.wantsStreaming && SystemClock.elapsedRealtime() - sample.second <= 3_000
        }
    }
    private val cellularCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            mainHandler.post {
                val previous = cellularNetwork
                cellularNetwork = network
                val mode = state.transportMode
                StreamDiagnostics.append(
                    this@StreamingService,
                    "cellular onAvailable | previous=${previous?.networkHandle ?: 0L} " +
                        "current=${network.networkHandle} | mode=${mode.name} " +
                        "wants=${state.wantsStreaming} streaming=${stream.isStreaming} " +
                        "reconnecting=${state.isReconnecting}",
                )
                if (
                    mode != TransportMode.SINGLE_SRT && !mode.usesCellularPath
                ) {
                    StreamDiagnostics.append(this@StreamingService, "cellular onAvailable ignored | path not selected")
                    return@post
                }
                if (!state.wantsStreaming) {
                    StreamDiagnostics.append(this@StreamingService, "cellular onAvailable ignored | no active attempt")
                    return@post
                }
                val ignored = ignoreRepeatedRistAvailability(
                    mode,
                    previous?.networkHandle,
                    network.networkHandle,
                    stream.isStreaming,
                    state.isReconnecting,
                )
                StreamDiagnostics.append(
                    this@StreamingService,
                    "cellular onAvailable decision | ${if (ignored) "ignore repeated handle" else "connect"}",
                )
                if (ignored) return@post
                if (updatePathInPlace(2, network.networkHandle)) return@post
                connectNow("cellular onAvailable")
            }
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            mainHandler.post {
                if (cellularNetwork == network) updateSrtlaPathsInPlace()
            }
        }

        override fun onUnavailable() {
            mainHandler.post {
                if (cellularNetwork == null && state.wantsStreaming) {
                    updateMessage("SIM network unavailable")
                }
            }
        }

        override fun onLost(network: Network) {
            mainHandler.post {
                val isCurrent = cellularNetwork == network
                StreamDiagnostics.append(
                    this@StreamingService,
                    "cellular onLost | handle=${network.networkHandle} current=$isCurrent",
                )
                if (!isCurrent) return@post
                cellularNetwork = null
                if (
                    state.wantsStreaming &&
                    (state.transportMode == TransportMode.SINGLE_SRT ||
                        state.transportMode.usesCellularPath) &&
                    !updatePathInPlace(2, null)
                ) {
                    reconnectForNetworkChange("SIM lost")
                }
            }
        }
    }

    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            mainHandler.post {
                val previous = wifiNetwork
                wifiNetwork = network
                val mode = state.transportMode
                StreamDiagnostics.append(
                    this@StreamingService,
                    "Wi-Fi onAvailable | previous=${previous?.networkHandle ?: 0L} " +
                        "current=${network.networkHandle} | mode=${mode.name} " +
                        "wants=${state.wantsStreaming} streaming=${stream.isStreaming} " +
                        "reconnecting=${state.isReconnecting}",
                )
                if (!mode.usesWifiPath) {
                    StreamDiagnostics.append(this@StreamingService, "Wi-Fi onAvailable ignored | path not selected")
                    return@post
                }
                if (!state.wantsStreaming) {
                    StreamDiagnostics.append(this@StreamingService, "Wi-Fi onAvailable ignored | no active attempt")
                    return@post
                }
                val ignored = ignoreRepeatedRistAvailability(
                    mode,
                    previous?.networkHandle,
                    network.networkHandle,
                    stream.isStreaming,
                    state.isReconnecting,
                )
                StreamDiagnostics.append(
                    this@StreamingService,
                    "Wi-Fi onAvailable decision | ${if (ignored) "ignore repeated handle" else "connect"}",
                )
                if (!ignored && !updatePathInPlace(1, network.networkHandle)) {
                    connectNow("Wi-Fi onAvailable")
                }
            }
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            mainHandler.post {
                if (wifiNetwork == network) updateSrtlaPathsInPlace()
            }
        }

        override fun onLost(network: Network) {
            mainHandler.post {
                val isCurrent = wifiNetwork == network
                StreamDiagnostics.append(
                    this@StreamingService,
                    "Wi-Fi onLost | handle=${network.networkHandle} current=$isCurrent",
                )
                if (!isCurrent) return@post
                wifiNetwork = null
                if (state.wantsStreaming && state.transportMode.usesWifiPath &&
                    !updatePathInPlace(1, null)
                ) {
                    reconnectForNetworkChange("Wi-Fi lost")
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        StreamDiagnostics.append(this, "streaming service created")

        createStream(state.transportMode)
        createNotificationChannel()
    }

    private fun createStream(mode: TransportMode) {
        stream = when (mode) {
            TransportMode.SINGLE_SRT -> GenericStream(applicationContext, this)
            TransportMode.RIST_WIFI, TransportMode.RIST, TransportMode.RIST_MULTIPATH -> RistStream(
                applicationContext,
                this,
                {
                    Pair(
                        wifiNetwork?.networkHandle.takeIf { mode.usesWifiPath },
                        cellularNetwork?.networkHandle.takeIf { mode.usesCellularPath },
                    )
                },
                activeNetworkHandle = {
                    connectivityManager.activeNetwork?.networkHandle
                },
                activeNetworkIsVpnOverCellular = ::activeNetworkIsVpnOverCellular,
                pathSelection = checkNotNull(mode.networkPaths),
                onLinkMaskChanged = ::updateRistLinkMask,
                onStats = { stats ->
                    if (state.wantsStreaming && state.transportMode.isRist) {
                        val rate = PathTxRate(stats.bitrateBps.coerceAtLeast(0) / 1000, stats.sampledAtMs)
                        state = when (stats.pathMask) {
                            1 -> state.copy(wifiTxRate = rate)
                            2 -> state.copy(simTxRate = rate)
                            else -> state
                        }
                        publishState()
                    }
                    testController.onRistStats(stats)
                },
            )
            TransportMode.SRTLA_WIFI, TransportMode.SRTLA_SIM, TransportMode.SRTLA ->
                GenericStream(applicationContext, this)
            TransportMode.BONDED_SRT -> SrtBondedStream(
                applicationContext,
                this,
                { Pair(wifiNetwork?.networkHandle, cellularNetwork?.networkHandle) },
                ::updateBondedLinkCount,
            )
        }.apply {
            setFpsListener { fps -> encoderFpsSample = fps to SystemClock.elapsedRealtime() }
            benchmarkVideoUri?.let { uri ->
                changeVideoSource(VideoFileSource(applicationContext, uri, loopMode = true))
                checkNotNull(audioSource as? MicrophoneSource) {
                    "Test video requires a mutable microphone source"
                }.mute()
            }
            getGlInterface().autoHandleOrientation = true
            getGlInterface().setAspectRatioMode(
                AspectRatioMode.Adjust,
            )
        }
    }

    override fun onBind(intent: Intent?): IBinder {
        return binder
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == ACTION_KILL_STREAM) {
            stopStream()
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, notification(state.message))
        acquireWakeLock()
        return START_NOT_STICKY
    }

    fun appUiStatus(): String {
        val surface = activeSurface ?: lastSurface
        val surfaceValid = surface?.holder?.surface?.isValid == true
        val onPreview = runCatching { stream.isOnPreview }.getOrDefault(false)
        return "foreground=$appForeground surface_valid=$surfaceValid " +
            "on_preview=$onPreview attached=${activeSurface != null}"
    }

    fun setAppForeground(foreground: Boolean) {
        appForeground = foreground
        StreamDiagnostics.append(this, "app foreground=$foreground | ${appUiStatus()}")
        if (foreground) {
            refreshPreview()
            // The Compose surface callback normally re-attaches; this recovers if it did not.
            mainHandler.postDelayed({
                val surface = lastSurface
                if (appForeground && surface != null && surface.holder.surface.isValid &&
                    !(activeSurface === surface && stream.isOnPreview)
                ) {
                    StreamDiagnostics.append(this, "preview re-attach fallback | ${appUiStatus()}")
                    prepareAndAttachPreview(surface, state.profile)
                }
            }, 700)
        }
    }

    fun refreshPreview() {
        (activeSurface ?: lastSurface)?.let { surface ->
            if (surface.holder.surface.isValid) {
                mainHandler.post { prepareAndAttachPreview(surface, state.profile) }
            }
        }
    }

    private fun holdCellularWhileStreaming(): Boolean {
        if (cellularRequestActive) return true
        val request = android.net.NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .build()
        return runCatching {
            connectivityManager.requestNetwork(request, cellularCallback)
            cellularRequestActive = true
            true
        }.getOrElse { error ->
            Log.e(TAG, "Could not request cellular network", error)
            updateMessage("Could not request SIM network: ${error.message ?: "unknown error"}")
            false
        }
    }

    private fun releaseCellularHold() {
        if (!cellularRequestActive) return
        runCatching { connectivityManager.unregisterNetworkCallback(cellularCallback) }
        cellularRequestActive = false
        cellularNetwork = null
    }

    private fun holdNetworksWhileStreaming(mode: TransportMode): Boolean {
        val needsCellular = mode == TransportMode.SINGLE_SRT || mode.usesCellularPath
        val needsWifi = mode.usesWifiPath
        if (needsCellular) {
            if (!holdCellularWhileStreaming()) return false
        } else if (cellularRequestActive) {
            releaseCellularHold()
        }
        if (!needsWifi) {
            if (wifiRequestActive) releaseWifiHold()
            return true
        }
        if (wifiRequestActive) return true

        val request = android.net.NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        return runCatching {
            connectivityManager.registerNetworkCallback(request, wifiCallback)
            wifiRequestActive = true
            true
        }.getOrElse { error ->
            Log.e(TAG, "Could not observe Wi-Fi network", error)
            releaseCellularHold()
            updateMessage("Could not observe Wi-Fi network: ${error.message ?: "unknown error"}")
            false
        }
    }

    private fun releaseWifiHold() {
        if (!wifiRequestActive) return
        runCatching { connectivityManager.unregisterNetworkCallback(wifiCallback) }
        wifiRequestActive = false
        wifiNetwork = null
    }

    private fun updatePathInPlace(pathMask: Int, networkHandle: Long?): Boolean =
        if (state.transportMode == TransportMode.SRTLA) {
            val proxy = srtlaProxy
            // The sender refuses updates until its first link is active; restarting instead
            // aborts the attempt and leaves stale state on the receiver.
            if (networkHandle != null && proxy != null && state.wantsStreaming &&
                proxy.activeLinks() <= 0
            ) {
                deferSrtlaPathUpdate(0)
                true
            } else {
                updateSrtlaPathsInPlace()
            }
        } else {
            updateRistPathInPlace(pathMask, networkHandle)
        }

    private var srtlaPathRetry: Runnable? = null

    private fun deferSrtlaPathUpdate(attempt: Int) {
        srtlaPathRetry?.let(mainHandler::removeCallbacks)
        val retry = Runnable {
            srtlaPathRetry = null
            if (state.transportMode != TransportMode.SRTLA || !state.wantsStreaming) return@Runnable
            if (srtlaProxy?.activeLinks()?.let { it > 0 } == true && updateSrtlaPathsInPlace()) return@Runnable
            if (attempt < SRTLA_PATH_RETRY_LIMIT) {
                deferSrtlaPathUpdate(attempt + 1)
            } else {
                connectNow("SRTLA path update not accepted")
            }
        }
        srtlaPathRetry = retry
        StreamDiagnostics.append(this, "SRTLA path update deferred | attempt=$attempt", durable = true)
        mainHandler.postDelayed(retry, SRTLA_PATH_RETRY_MS)
    }

    private fun updateSrtlaPathsInPlace(): Boolean {
        if (state.transportMode != TransportMode.SRTLA || !state.wantsStreaming) return false
        val proxy = srtlaProxy ?: return false
        val config = SrtlaConfig.parseEndpoint(state.endpoint) ?: return false
        val wifi = wifiNetwork
        val cellular = cellularNetwork
        val updated = runCatching {
            proxy.updateUplinks(
                wifi?.let { networkAddress(it, config.host) },
                wifi?.networkHandle,
                cellular?.let { networkAddress(it, config.host) },
                cellular?.networkHandle,
            )
        }.onFailure { Log.w(TAG, "Could not update SRTLA paths", it) }.getOrDefault(false)
        StreamDiagnostics.append(
            this,
            "SRTLA live path update | wifi=${wifi?.networkHandle ?: 0L} " +
                "sim=${cellular?.networkHandle ?: 0L} links=${proxy.uplinkCount} updated=$updated",
            durable = true,
        )
        if (updated) requestKeyframeAfterPathChange()
        return updated
    }

    private fun requestKeyframeAfterPathChange() {
        // Packets in flight on a lost or new path can corrupt P frames until the next keyframe.
        runCatching { stream.requestKeyframe() }
            .onFailure { Log.w(TAG, "Keyframe request after path change failed", it) }
    }

    private fun updateRistPathInPlace(pathMask: Int, networkHandle: Long?): Boolean {
        val ristStream = stream as? RistStream ?: return false
        val otherHandle = (if (pathMask == 1) cellularNetwork else wifiNetwork)?.networkHandle
        if (!canUpdateRistPathInPlace(
                state.transportMode,
                ristStream.isStreaming,
                state.isReconnecting,
                networkHandle,
                otherHandle,
            )
        ) {
            return false
        }
        val updated = runCatching { ristStream.setPath(pathMask, networkHandle, otherHandle) }
            .onFailure { Log.w(TAG, "Could not update RIST path", it) }
            .getOrDefault(false)
        StreamDiagnostics.append(
            this,
            "RIST live path update | path=$pathMask handle=${networkHandle ?: 0L} updated=$updated",
            durable = true,
        )
        if (updated) requestKeyframeAfterPathChange()
        if (updated && networkHandle == null) {
            state = if (pathMask == 1) state.copy(wifiTxRate = null) else state.copy(simTxRate = null)
            publishState()
        }
        return updated
    }

    private fun reconnectForNetworkChange(reason: String) {
        StreamDiagnostics.append(
            this,
            "network reconnect requested | reason=$reason | mode=${state.transportMode.name} " +
                "wifi=${wifiNetwork?.networkHandle ?: 0L} sim=${cellularNetwork?.networkHandle ?: 0L} " +
                "streaming=${stream.isStreaming}",
            durable = true,
        )
        runCatching {
            if (stream.isStreaming) stream.stopStream()
        }.onFailure { error ->
            Log.w(TAG, "Could not stop transport after network change", error)
        }
        stopSrtlaProxy()
        state = state.copy(
            isStreaming = false,
            isReconnecting = true,
            bitrateKbps = 0,
            bondedLinksConnected = 0,
            ristLinksConnected = 0,
            ristPathMask = 0,
            wifiTxRate = null,
            simTxRate = null,
            srtlaLinksConnected = 0,
            srtlaLinksTotal = 0,
        )
        if (hasRequiredNetworks(state.transportMode)) {
            connectNow("network change: $reason")
        } else {
            updateMessage("$reason; waiting for a usable network path")
        }
    }

    private fun hasRequiredNetworks(mode: TransportMode): Boolean =
        when (mode) {
            TransportMode.SINGLE_SRT, TransportMode.RIST -> cellularNetwork != null
            TransportMode.BONDED_SRT -> cellularNetwork != null && wifiNetwork != null
            else -> when (mode.networkPaths) {
                NetworkPathSelection.WIFI_ONLY -> wifiNetwork != null
                NetworkPathSelection.SIM_ONLY -> cellularNetwork != null
                NetworkPathSelection.WIFI_AND_SIM ->
                    wifiNetwork != null || cellularNetwork != null
                null -> false
            }
        }

    fun addListener(listener: Listener) {
        listeners += listener
        listener.onStreamState(state)
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    fun currentState(): StreamState {
        return state
    }

    private fun usesRistSessionControl(
        mode: TransportMode,
    ): Boolean = mode.isRist || mode.isSrtla

    private fun sendStreamBoxSessionCommand(
        command: String,
    ): Boolean {
        val completed = CountDownLatch(1)
        val successful = AtomicBoolean(false)

        Thread {
            try {
                val embeddedResult = EmbeddedNanoStatus.sendSessionCommand(command)
                if (embeddedResult != null) {
                    StreamDiagnostics.append(this, "StreamBox session $command via embedded Tailscale")
                    successful.set(embeddedResult)
                    if (!embeddedResult) {
                        StreamDiagnostics.append(
                            this,
                            "StreamBox session $command failed over embedded Tailscale",
                        )
                    }
                    return@Thread
                }
                StreamDiagnostics.append(
                    this,
                    "StreamBox session $command: embedded control unavailable; using direct route",
                )
                val connection = (
                    URL(
                        "$STREAMBOX_SESSION_BASE_URL/$command"
                    ).openConnection() as HttpURLConnection
                ).apply {
                    connectTimeout = STREAMBOX_CONNECT_TIMEOUT_MS
                    readTimeout = STREAMBOX_READ_TIMEOUT_MS
                    requestMethod = "POST"
                    useCaches = false
                    doInput = true
                    setRequestProperty("Accept", "application/json")
                }

                try {
                    successful.set(connection.responseCode in 200..299)
                } finally {
                    connection.disconnect()
                }
            } catch (error: Throwable) {
                Log.e(
                    TAG,
                    "StreamBox session $command failed",
                    error,
                )
                StreamDiagnostics.append(
                    this,
                    "StreamBox session $command failed | " +
                        (error.message ?: error.javaClass.simpleName),
                )
            } finally {
                completed.countDown()
            }
        }.apply {
            name = "StreamBox-session-$command"
            isDaemon = true
            start()
        }

        val finished = runCatching {
            completed.await(
                if (EmbeddedNanoStatus.isAvailable()) {
                    EMBEDDED_CONTROL_WAIT_MS
                } else {
                    STREAMBOX_CONTROL_WAIT_MS
                },
                TimeUnit.MILLISECONDS,
            )
        }.getOrDefault(false)

        return finished && successful.get()
    }

    fun prepareAndAttachPreview(
        surfaceView: SurfaceView,
        profile: StreamProfile = state.profile,
    ): Boolean {
        if (previewAttachInProgress) {
            return true
        }

        if (
            activeSurface === surfaceView &&
            stream.isOnPreview
        ) {
            updatePreviewSize(
                surfaceView.width,
                surfaceView.height,
            )

            return true
        }

        previewAttachInProgress = true
        activeSurface = surfaceView
        lastSurface = surfaceView

        return try {
            if (
                state.isPrepared &&
                profile != state.profile &&
                !state.wantsStreaming
            ) {
                rebuildForProfile(profile)
            }

            if (!state.isPrepared) {
                if (!prepareEncoders(profile)) return false
            }

            if (stream.isOnPreview) {
                stream.stopPreview()
            }

            stream.startPreview(surfaceView)

            if (
                surfaceView.width > 0 &&
                surfaceView.height > 0
            ) {
                stream.getGlInterface()
                    .setPreviewResolution(
                        surfaceView.width,
                        surfaceView.height,
                    )
            }

            restoreTorchIfRequested()

            if (!state.wantsStreaming) {
                updateMessage(
                    "${if (state.benchmarkVideo) "Test video" else "Camera"} ready | ${state.profile.label}",
                )
            } else {
                publishState()
            }

            true
        } catch (error: Throwable) {
            Log.e(
                TAG,
                "Preview preparation failed",
                error,
            )

            updateMessage(
                "Camera error: " +
                    (
                        error.message
                            ?: error.javaClass.simpleName
                    ),
            )

            false
        } finally {
            previewAttachInProgress = false
        }
    }

    private fun prepareEncoders(profile: StreamProfile): Boolean {
        updateMessage("Preparing ${profile.label}")
        val videoReady = stream.prepareVideo(
            profile.width, profile.height, profile.videoBitrate, profile.fps,
        )
        val audioReady = stream.prepareAudio(profile.sampleRate, true, profile.audioBitrate)
        if (!videoReady || !audioReady) {
            updateMessage("Encoder preparation failed")
            return false
        }
        state = state.copy(isPrepared = true, profile = profile)
        return true
    }

    internal fun prepareForRemoteTest(): Boolean {
        if (state.isPrepared) return true
        return runCatching { prepareEncoders(state.profile) }.getOrElse { error ->
            Log.e(TAG, "Remote test encoder preparation failed", error)
            updateMessage("Test preparation failed: ${error.message ?: error.javaClass.simpleName}")
            false
        }
    }

    internal fun setTestFpsLimit(enabled: Boolean): Boolean {
        if (state.wantsStreaming || !state.isPrepared) return false
        stream.forceFpsLimit(enabled)
        testFpsLimitOverridden = !enabled
        return true
    }

    internal fun selectBenchmarkVideo(uri: Uri?): Boolean {
        if (state.wantsStreaming) {
            updateMessage("Stop streaming before changing the video source")
            return false
        }
        if (uri == benchmarkVideoUri) return true
        if (uri != null) {
            val readable = runCatching {
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(this, uri, null)
                    (0 until extractor.trackCount).any {
                        extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                            ?.startsWith("video/") == true
                    }
                } finally {
                    extractor.release()
                }
            }.getOrDefault(false)
            if (!readable) {
                updateMessage("Cannot read a video track from that file")
                return false
            }
            if (runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }.isFailure
            ) {
                updateMessage("Cannot retain permission to read that video")
                return false
            }
        }

        val previous = benchmarkVideoUri
        val previouslyRetained = retainedBenchmarkVideoUri
        benchmarkVideoUri = uri
        state = state.copy(benchmarkVideo = uri != null, torchEnabled = false)
        val changed = runCatching {
            rebuildForProfile(state.profile)
            val surface = activeSurface
            if (surface != null && surface.holder.surface.isValid) {
                check(prepareAndAttachPreview(surface, state.profile)) { "Video preview failed" }
            } else {
                publishState()
            }
        }.onFailure { error ->
            Log.e(TAG, "Video source change failed", error)
            benchmarkVideoUri = previous
            state = state.copy(benchmarkVideo = previous != null)
            runCatching {
                rebuildForProfile(state.profile)
                activeSurface?.takeIf { it.holder.surface.isValid }?.let {
                    prepareAndAttachPreview(it, state.profile)
                }
            }
            updateMessage("Video source change failed")
        }.isSuccess

        if (changed && uri != null) retainedBenchmarkVideoUri = uri
        val release = if (changed && uri != null) previouslyRetained else if (!changed) uri else null
        if (release != null && release != retainedBenchmarkVideoUri) {
            runCatching {
                contentResolver.releasePersistableUriPermission(
                    release, Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
        if (changed) {
            StreamDiagnostics.append(this, "video source selected | ${if (uri == null) "camera" else "test video"}")
        }
        return changed
    }

    internal fun selectRemoteVideoSource(source: String): Boolean = when (source) {
        "camera" -> selectBenchmarkVideo(null)
        "test_video" -> retainedBenchmarkVideoUri?.let(::selectBenchmarkVideo) ?: false
        else -> false
    }

    fun selectProfile(
        profile: StreamProfile,
    ): Boolean {
        if (state.wantsStreaming) {
            updateMessage(
                "Stop streaming before changing profile",
            )

            return false
        }

        if (
            profile == state.profile &&
            state.isPrepared
        ) {
            return true
        }

        return try {
            rebuildForProfile(profile)

            activeSurface?.takeIf { it.holder.surface.isValid }?.let { surface ->
                prepareAndAttachPreview(
                    surface,
                    profile,
                )
            } ?: run {
                state = state.copy(
                    profile = profile,
                )

                publishState()

                true
            }
        } catch (error: Throwable) {
            Log.e(
                TAG,
                "Profile change failed",
                error,
            )

            updateMessage(
                "Profile error: " +
                    (
                        error.message
                            ?: error.javaClass.simpleName
                    ),
            )

            false
        }
    }

    private fun rebuildForProfile(
        profile: StreamProfile,
    ) {
        val restoreTorch = state.torchEnabled

        cancelRetry()

        runCatching {
            if (stream.isStreaming) {
                stream.stopStream()
            }
        }

        runCatching {
            if (stream.isOnPreview) {
                stream.stopPreview()
            }
        }

        runCatching {
            stream.release()
        }

        createStream(state.transportMode)

        state = state.copy(
            isPrepared = false,
            isStreaming = false,
            wantsStreaming = false,
            isReconnecting = false,
            bitrateKbps = 0,
            profile = profile,
            torchEnabled = restoreTorch,
        )
    }

    fun selectTransport(mode: TransportMode): Boolean {
        if (state.wantsStreaming) {
            updateMessage("Stop streaming before changing transport")
            return false
        }
        if (mode == state.transportMode) return true

        val restoreTorch = state.torchEnabled
        cancelRetry()
        runCatching {
            if (stream.isStreaming) stream.stopStream()
        }.onFailure { error ->
            Log.w(TAG, "Could not stop previous transport", error)
        }
        if (testFpsLimitOverridden) {
            runCatching { stream.forceFpsLimit(true) }
                .onFailure { Log.w(TAG, "Could not restore the FPS limit after test", it) }
            testFpsLimitOverridden = false
        }
        stopSrtlaProxy()
        runCatching {
            if (stream.isOnPreview) stream.stopPreview()
        }.onFailure { error ->
            Log.w(TAG, "Could not stop previous preview", error)
        }
        runCatching {
            stream.release()
        }.onFailure { error ->
            Log.w(TAG, "Could not release previous transport", error)
        }

        state = state.copy(
            transportMode = mode,
            isPrepared = false,
            isStreaming = false,
            wantsStreaming = false,
            isReconnecting = false,
            bitrateKbps = 0,
            bondedLinksConnected = 0,
            ristLinksConnected = 0,
            ristPathMask = 0,
            wifiTxRate = null,
            simTxRate = null,
            srtlaLinksConnected = 0,
            srtlaLinksTotal = 0,
            torchEnabled = restoreTorch,
        )
        createStream(mode)

        val preview = activeSurface
        if (preview != null && preview.holder.surface.isValid) {
            return prepareAndAttachPreview(preview, state.profile)
        }
        updateMessage("${mode.label} selected")
        return true
    }

    private val hudFilters = mutableListOf<TextFilterRender>()
    private var hudStream: StreamBase? = null

    // Draws test status lines onto the encoded video, so they appear in the stream and the recording.
    // A filter stretches its text bitmap over the whole frame unless it is scaled to the bitmap's size
    // as a percentage of the (portrait) frame, so each line measures its own text.
    fun setStreamHud(lines: List<String>?, color: Int) {
        mainHandler.post {
            runCatching {
                val glInterface = stream.getGlInterface()
                if (hudStream !== stream) {
                    hudFilters.clear()
                    hudStream = stream
                }
                if (lines == null || lines.isEmpty()) {
                    hudFilters.forEach { glInterface.removeFilter(it) }
                    hudFilters.clear()
                    return@runCatching
                }
                while (hudFilters.size > lines.size) {
                    glInterface.removeFilter(hudFilters.removeAt(hudFilters.lastIndex))
                }
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                paint.textSize = HUD_TEXT_SIZE
                val lineHeight = paint.descent() - paint.ascent()
                lines.forEachIndexed { index, line ->
                    val filter = hudFilters.getOrNull(index) ?: TextFilterRender().also {
                        glInterface.addFilter(it)
                        hudFilters.add(it)
                    }
                    filter.setText(line, HUD_TEXT_SIZE, color, android.graphics.Color.argb(170, 0, 0, 0))
                    val widthPct = (paint.measureText(line) / HUD_FRAME_WIDTH_PX * 100f).coerceIn(1f, 100f)
                    val heightPct = lineHeight / HUD_FRAME_HEIGHT_PX * 100f
                    filter.setScale(widthPct, heightPct)
                    filter.setPosition(0f, HUD_TOP_MARGIN_PCT + index * heightPct)
                }
            }.onFailure { Log.w(TAG, "Could not update the stream HUD", it) }
        }
    }

    fun detachPreview() {
        StreamDiagnostics.append(this, "preview detached | ${appUiStatus()}")
        runCatching {
            if (stream.isOnPreview) {
                stream.stopPreview()
            }
        }.onFailure { error ->
            Log.w(
                TAG,
                "Could not detach preview",
                error,
            )
        }

        activeSurface = null
    }

    fun toggleTorch(): Boolean {
        val cameraSource =
            stream.videoSource as? Camera2Source

        if (cameraSource == null) {
            updateMessage(
                "Torch unavailable for current camera source",
            )

            return false
        }

        return try {
            val enabled = !state.torchEnabled

            if (enabled) {
                cameraSource.enableLantern()
            } else {
                cameraSource.disableLantern()
            }

            state = state.copy(
                torchEnabled = enabled,
            )

            publishState()

            true
        } catch (error: Throwable) {
            Log.e(
                TAG,
                "Torch error",
                error,
            )

            updateMessage(
                "Torch error: " +
                    (
                        error.message
                            ?: error.javaClass.simpleName
                    ),
            )

            false
        }
    }

    private fun restoreTorchIfRequested() {
        if (!state.torchEnabled) {
            return
        }

        runCatching {
            (
                stream.videoSource as? Camera2Source
            )?.enableLantern()
        }.onFailure { error ->
            Log.w(
                TAG,
                "Could not restore torch",
                error,
            )

            state = state.copy(
                torchEnabled = false,
            )

            updateMessage(
                "Torch restore error: " +
                    (
                        error.message
                            ?: error.javaClass.simpleName
                    ),
            )
        }
    }

    fun updatePreviewSize(
        width: Int,
        height: Int,
    ) {
        if (
            !state.isPrepared ||
            width <= 0 ||
            height <= 0
        ) {
            return
        }

        runCatching {
            stream.getGlInterface()
                .setPreviewResolution(
                    width,
                    height,
                )
        }.onFailure { error ->
            Log.w(
                TAG,
                "Could not resize preview",
                error,
            )
        }
    }

    fun startSrt(
        endpoint: String,
    ): Boolean = startTransport(TransportMode.SINGLE_SRT, endpoint)

    fun startTransport(
        mode: TransportMode,
        endpoint: String,
    ): Boolean {
        if (state.wantsStreaming) return false
        val clean = endpoint.trim()

        if (!validTransportEndpoint(mode, clean)) {
            StreamDiagnostics.append(this, "start rejected: invalid destination | mode=${mode.name}")
            val example = when {
                mode == TransportMode.SINGLE_SRT -> "srt://host:port/streamid"
                mode.isRist -> "rist://host:port"
                mode == TransportMode.BONDED_SRT -> BondingConfig().endpoint
                mode.isSrtla -> mode.defaultEndpoint
                else -> mode.defaultEndpoint
            }
            updateMessage("Use $example (IPv6 must use [brackets])")
            return false
        }

        if (mode != state.transportMode && !selectTransport(mode)) return false

        if (!state.isPrepared) {
            StreamDiagnostics.append(this, "start rejected: preview is not prepared | mode=${mode.name}")
            updateMessage(
                "Start camera preview first",
            )

            return false
        }

        userStopping = false
        retryIndex = 0
        encoderFpsSample = null

        if (!holdNetworksWhileStreaming(mode)) return false

        ristSessionStartConfirmed = usesRistSessionControl(mode) &&
            sendStreamBoxSessionCommand("start")
        if (usesRistSessionControl(mode) && !ristSessionStartConfirmed) {
            StreamDiagnostics.append(
                this,
                "StreamBox start control unavailable; continuing transport test",
            )
        }

        state = state.copy(
            transportMode = mode,
            endpoint = clean,
            wantsStreaming = true,
            isReconnecting = false,
            bitrateKbps = 0,
            bondedLinksConnected = 0,
            ristLinksConnected = 0,
            ristPathMask = 0,
            wifiTxRate = null,
            simTxRate = null,
            srtlaLinksConnected = 0,
            srtlaLinksTotal = 0,
            requestedBitrateKbps = state.profile.videoBitrate / 1000L,
        )
        StreamDiagnostics.markAttempt(this, active = true, mode = mode, endpoint = clean)

        val started = connectNow("transport start requested")
        return started
    }

    private fun connectNow(reason: String): Boolean {
        if (
            !state.wantsStreaming ||
            state.endpoint.isBlank()
        ) {
            StreamDiagnostics.append(
                this,
                "connectNow skipped | reason=$reason | wants=${state.wantsStreaming} " +
                    "endpointPresent=${state.endpoint.isNotBlank()}",
            )
            return false
        }
        val attempt = ++connectAttempt
        StreamDiagnostics.append(
            this,
            "connectNow | attempt=$attempt | reason=$reason | mode=${state.transportMode.name} " +
                "wifi=${wifiNetwork?.networkHandle ?: 0L} sim=${cellularNetwork?.networkHandle ?: 0L} " +
                "streaming=${stream.isStreaming} reconnecting=${state.isReconnecting}",
            durable = true,
        )

        if (!hasRequiredNetworks(state.transportMode)) {
            StreamDiagnostics.append(
                this,
                "waiting for required network | attempt=$attempt | mode=${state.transportMode.name} | " +
                    "wifi=${wifiNetwork?.networkHandle ?: 0L} | sim=${cellularNetwork?.networkHandle ?: 0L}",
            )
            state = state.copy(
                isStreaming = false,
                isReconnecting = true,
                bitrateKbps = 0,
            )
            val reason = when {
                state.transportMode == TransportMode.SINGLE_SRT ||
                    state.transportMode.networkPaths == NetworkPathSelection.SIM_ONLY ->
                    "Waiting for SIM network"
                state.transportMode == TransportMode.BONDED_SRT ->
                    "Waiting for Wi-Fi and SIM networks"
                state.transportMode.networkPaths == NetworkPathSelection.WIFI_ONLY ->
                    "Waiting for Wi-Fi network"
                else -> "Waiting for Wi-Fi or SIM network"
            }
            updateMessage(reason)
            return true
        }
        cancelRetry()

        return try {
            if (stream.isStreaming) {
                StreamDiagnostics.append(
                    this,
                    "connectNow stopping active transport | attempt=$attempt | reason=$reason",
                    durable = true,
                )
                stream.stopStream()
            }
            stopSrtlaProxy()

            val message = if (retryIndex == 0) {
                "Connecting over ${state.transportMode.label}"
            } else {
                "Reconnecting | attempt ${retryIndex + 1}"
            }

            state = state.copy(
                isStreaming = false,
                isReconnecting = retryIndex > 0,
                bitrateKbps = 0,
            )

            updateMessage(message)

            Log.i(TAG, "Starting ${state.transportMode.label}")
            StreamDiagnostics.append(
                this,
                "connect begin | attempt=$attempt | reason=$reason | mode=${state.transportMode.name} | " +
                    "wifi=${wifiNetwork?.networkHandle ?: 0L} | sim=${cellularNetwork?.networkHandle ?: 0L}",
                durable = true,
            )

            if (state.transportMode.isSrtla) {
                startSrtlaProxy(state.endpoint)
            } else {
                startOutputStream(state.endpoint)
            }

            true
        } catch (error: Throwable) {
            Log.e(TAG, "${state.transportMode.label} start failed", error)
            StreamDiagnostics.append(
                this,
                "start failed | ${error.javaClass.simpleName}: ${error.message}",
                durable = true,
            )

            scheduleReconnect(
                error.message
                    ?: error.javaClass.simpleName,
            )

            false
        }
    }

    private fun startOutputStream(endpoint: String) {
        val resetPreview = state.benchmarkVideo && stream.isOnPreview
        val preview = activeSurface?.takeIf {
            resetPreview && it.holder.surface.isValid
        }
        if (resetPreview) stream.stopPreview()
        try {
            stream.startStream(endpoint)
        } finally {
            if (preview != null && preview.holder.surface.isValid && !stream.isOnPreview) {
                stream.startPreview(preview)
            }
        }
        if (state.requestedBitrateKbps != state.profile.videoBitrate / 1000L) {
            runCatching {
                applyVideoBitrateWhenRunning(stream.isStreaming, state.requestedBitrateKbps) {
                    stream.setVideoBitrateOnFly(it)
                }
            }.onFailure { error ->
                Log.e(TAG, "Could not apply requested bitrate after starting", error)
                updateMessage("Bitrate change failed")
            }
        }
    }

    private fun startSrtlaProxy(endpoint: String) {
        val config = SrtlaConfig.parseEndpoint(endpoint)
            ?: throw IllegalArgumentException("Invalid SRTLA destination")
        val pathSelection = checkNotNull(state.transportMode.networkPaths)
        val selectedWifi = wifiNetwork.takeIf { pathSelection.usesWifi }
        val selectedCellular = cellularNetwork.takeIf { pathSelection.usesCellular }
        val wifiIp = selectedWifi?.let { networkAddress(it, config.host) }
        val cellularIp = selectedCellular?.let { networkAddress(it, config.host) }
        val proxy = SrtlaProxy(
            applicationContext,
            config,
            wifiIp,
            wifiIp?.let { selectedWifi?.networkHandle },
            cellularIp,
            cellularIp?.let { selectedCellular?.networkHandle },
            connectivityManager.activeNetwork?.networkHandle,
            activeNetworkIsVpnOverCellular(),
        )
        state = state.copy(
            srtlaLinksConnected = 0,
            srtlaLinksTotal = proxy.uplinkCount,
        )
        srtlaProxy = proxy
        monitorSrtlaProxy(proxy, config.localSrtEndpoint(proxy.localSrtPort))
    }

    private fun networkAddress(network: Network, receiverHost: String): String? =
        connectivityManager.getLinkProperties(network)
            ?.linkAddresses
            ?.map { it.address }
            ?.let { selectSrtlaUplinkAddress(it, receiverHost) }

    private fun activeNetworkIsVpnOverCellular(): Boolean {
        val capabilities = connectivityManager.activeNetwork
            ?.let(connectivityManager::getNetworkCapabilities)
        return capabilities?.let {
            it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        } == true
    }

    private fun monitorSrtlaProxy(proxy: SrtlaProxy, localEndpoint: String) {
        val startedAt = SystemClock.elapsedRealtime()
        var localStreamStarted = false
        val poll = object : Runnable {
            override fun run() {
                if (srtlaProxy !== proxy || !state.wantsStreaming) return
                val activeLinks = proxy.activeLinks()
                updateSrtlaLinkCount(activeLinks, proxy.uplinkCount)
                if (activeLinks < 0) {
                    val reason = proxy.error() ?: "SRTLA sender stopped"
                    stopSrtlaProxy()
                    onConnectionFailed(reason)
                    return
                }
                updateSrtlaPathRates(proxy)
                if (activeLinks > 0) retryIndex = 0
                when (srtlaStartupAction(
                    activeLinks,
                    localStreamStarted,
                    SystemClock.elapsedRealtime() - startedAt,
                    SRTLA_LINK_TIMEOUT_MS,
                )) {
                    SrtlaStartupAction.START -> {
                        localStreamStarted = true
                        StreamDiagnostics.append(this@StreamingService, "SRTLA receiver ready; starting local SRT")
                        try {
                            startOutputStream(localEndpoint)
                        } catch (error: Throwable) {
                            stopSrtlaProxy()
                            onConnectionFailed(error.message ?: "Could not start local SRT")
                            return
                        }
                    }
                    SrtlaStartupAction.TIMEOUT -> {
                        stopSrtlaProxy()
                        onConnectionFailed("No SRTLA receiver links became active")
                        return
                    }
                    SrtlaStartupAction.WAIT -> Unit
                }
                mainHandler.postDelayed(this, SRTLA_POLL_INTERVAL_MS)
            }
        }
        srtlaPoll = poll
        mainHandler.postDelayed(poll, SRTLA_POLL_INTERVAL_MS)
    }

    private fun stopSrtlaProxy() {
        srtlaPoll?.let(mainHandler::removeCallbacks)
        srtlaPoll = null
        srtlaProxy?.close()
        srtlaProxy = null
        state = state.copy(wifiTxRate = null, simTxRate = null)
    }

    private fun updateSrtlaPathRates(proxy: SrtlaProxy) {
        val sampledAtMs = SystemClock.elapsedRealtime()
        state = state.copy(
            wifiTxRate = proxy.wifiTxRateKbps()?.let { PathTxRate(it, sampledAtMs) },
            simTxRate = proxy.cellularTxRateKbps()?.let { PathTxRate(it, sampledAtMs) },
        )
        publishState()
    }

    private fun scheduleReconnect(
        reason: String,
    ) {
        if (
            !state.wantsStreaming ||
            userStopping
        ) {
            return
        }

        cancelRetry()

        val delay =
            RETRY_DELAYS_MS[
                retryIndex.coerceAtMost(
                    RETRY_DELAYS_MS.lastIndex,
                )
            ]

        state = state.copy(
            isStreaming = false,
            isReconnecting = true,
            bitrateKbps = 0,
        )

        updateMessage(
            "Reconnecting in ${delay}ms | " +
                reason.ifBlank {
                    "connection lost"
                },
        )

        retryRunnable = Runnable {
            retryIndex =
                (retryIndex + 1).coerceAtMost(
                    RETRY_DELAYS_MS.lastIndex,
                )

            connectNow("retry timer")
        }.also { runnable ->
            mainHandler.postDelayed(
                runnable,
                delay,
            )
        }
    }

    private fun cancelRetry() {
        retryRunnable?.let { runnable ->
            mainHandler.removeCallbacks(runnable)
        }

        retryRunnable = null
        srtlaPathRetry?.let { mainHandler.removeCallbacks(it) }
        srtlaPathRetry = null
    }

    fun adjustVideoBitrateKbps(deltaKbps: Int): Boolean {
        if (!state.wantsStreaming) return false
        val next = (state.requestedBitrateKbps + deltaKbps).coerceIn(1_000L, 20_000L)
        val applied = setVideoBitrateKbps(next, kotlin.math.abs(deltaKbps) >= 1_000)
        if (applied) testController.onManualBitrateChange()
        return applied
    }

    internal fun setAdaptiveVideoBitrateKbps(bitrateKbps: Long): Boolean {
        if (!state.wantsStreaming || (!state.transportMode.isRist && !state.transportMode.isSrtla)) return false
        return setVideoBitrateKbps(bitrateKbps.coerceIn(1_000L, 8_000L), false)
    }

    internal fun srtlaFeedback(): List<SrtlaLinkFeedback> = srtlaProxy?.linkFeedback().orEmpty()

    private fun setVideoBitrateKbps(next: Long, requestKeyframe: Boolean): Boolean {
        return runCatching {
            applyVideoBitrateWhenRunning(stream.isStreaming, next) {
                stream.setVideoBitrateOnFly(it)
            }
            state = state.copy(requestedBitrateKbps = next)
            publishState()
            if (requestKeyframe) stream.requestKeyframe()
            true
        }.getOrElse {
            Log.e(TAG, "Live bitrate adjustment failed", it)
            updateMessage("Bitrate change failed")
            false
        }
    }

    fun stopStream() {
        val wasStreaming = state.wantsStreaming
        val finaliseRistRecording =
            state.wantsStreaming &&
                usesRistSessionControl(state.transportMode)
        if (state.wantsStreaming && state.endpoint.isNotBlank()) {
            StreamDiagnostics.markAttempt(
                this,
                active = false,
                mode = state.transportMode,
                endpoint = state.endpoint,
            )
        }

        userStopping = true

        cancelRetry()
        releaseCellularHold()
        releaseWifiHold()

        state = state.copy(
            wantsStreaming = false,
            isReconnecting = false,
            bitrateKbps = 0,
            bondedLinksConnected = 0,
            ristLinksConnected = 0,
            ristPathMask = 0,
            wifiTxRate = null,
            simTxRate = null,
            srtlaLinksConnected = 0,
            srtlaLinksTotal = 0,
        )
        if (wasStreaming) listeners.forEach { it.onStreamStopped() }

        runCatching {
            if (stream.isStreaming) {
                stream.stopStream()
            }
        }.onFailure { error ->
            Log.w(
                TAG,
                "Stop stream failed",
                error,
            )
        }
        if (testFpsLimitOverridden) {
            runCatching { stream.forceFpsLimit(true) }
                .onFailure { Log.w(TAG, "Could not restore the FPS limit after test", it) }
            testFpsLimitOverridden = false
        }
        stopSrtlaProxy()

        state = state.copy(
            isStreaming = false,
        )

        val recordingFinalised =
            !finaliseRistRecording ||
                sendStreamBoxSessionCommand("stop")

        val message = streamStopMessage(
            wasStreaming, finaliseRistRecording, ristSessionStartConfirmed, recordingFinalised,
        )
        if (wasStreaming) ristSessionStartConfirmed = false
        if (message != null) updateMessage(message) else publishState()
    }

    private fun updateMessage(
        message: String,
    ) {
        if (state.message != message) {
            StreamDiagnostics.append(this, "${state.transportMode.name} | $message")
        }
        state = state.copy(
            message = message,
        )

        publishState()

        getSystemService(
            NotificationManager::class.java,
        ).notify(
            NOTIFICATION_ID,
            notification(message),
        )
    }

    override fun onConnectionStarted(
        url: String,
    ) {
        Log.i(
            TAG,
            "Connection started: $url",
        )
        StreamDiagnostics.append(this, "connection started | mode=${state.transportMode.name}")

        if (state.wantsStreaming) {
            updateMessage("Connecting over ${state.transportMode.label}")
        }
    }

    override fun onConnectionSuccess() {
        if (!state.wantsStreaming) return
        Log.i(TAG, "${state.transportMode.label} connected")
        StreamDiagnostics.append(
            this,
            "connected | mode=${state.transportMode.name} | links=${state.bondedLinksConnected}/${state.srtlaLinksConnected}/${state.ristLinksConnected}",
        )
        if (!state.transportMode.isSrtla) retryIndex = 0
        state = state.copy(isStreaming = true, isReconnecting = false)
        val connectedMessage = if (state.transportMode == TransportMode.BONDED_SRT) {
            "Live over Bonded SRT | ${state.bondedLinksConnected}/2 links"
        } else if (state.transportMode.isRist) {
            val maxLinks = state.transportMode.networkPaths?.maxPaths ?: 1
            "Live over RIST | ${ristPathSummary()} | ${state.ristLinksConnected}/$maxLinks links"
        } else if (state.transportMode.isSrtla) {
            "Local SRT connected | SRTLA receiver links ${state.srtlaLinksConnected}/${state.srtlaLinksTotal}"
        } else {
            "Live over ${state.transportMode.label}"
        }
        updateMessage(connectedMessage)

        // Give the receiver a fresh decoder entry point as soon as SRT is established.
        // RootEncoder prepends the current codec configuration when requesting a keyframe.
        runCatching { stream.requestKeyframe() }
            .onFailure { Log.w(TAG, "Immediate keyframe request failed", it) }

        mainHandler.postDelayed({
            if (state.wantsStreaming && stream.isStreaming) {
                runCatching { stream.requestKeyframe() }
                    .onFailure { Log.w(TAG, "Follow-up keyframe request failed", it) }
            }
        }, 750L)
    }

    override fun onConnectionFailed(
        reason: String,
    ) {
        if (!state.wantsStreaming) return
        val detail =
            reason.ifBlank {
                "connection failed"
            }

        Log.e(TAG, "${state.transportMode.label} connection failed: $detail")
        StreamDiagnostics.append(
            this,
            "connection failed | mode=${state.transportMode.name} | $detail",
            durable = true,
        )

        state = state.copy(
            isStreaming = false,
            bitrateKbps = 0,
        )

        if (
            state.wantsStreaming &&
            !userStopping
        ) {
            scheduleReconnect(detail)
        } else {
            updateMessage(
                "${state.transportMode.label} failed: $detail",
            )
        }
    }

    override fun onNewBitrate(
        bitrate: Long,
    ) {
        if (!state.wantsStreaming) {
            return
        }

        state = state.copy(
            message = if (state.isStreaming && state.transportMode == TransportMode.BONDED_SRT) {
                "Bonded SRT | ${state.bondedLinksConnected}/2 links | Sending ${bitrate / 1000} Kbps"
            } else if (state.isStreaming && state.transportMode.isSrtla) {
                "SRTLA | ${state.srtlaLinksConnected}/${state.srtlaLinksTotal} receiver links | Sending ${bitrate / 1000} Kbps"
            } else if (state.isStreaming && state.transportMode.isRist) {
                val maxLinks = state.transportMode.networkPaths?.maxPaths ?: 1
                "RIST | ${ristPathSummary()} | ${state.ristLinksConnected}/$maxLinks links | Sending ${bitrate / 1000} Kbps"
            } else if (state.isStreaming) {
                "Sending ${bitrate / 1000} Kbps"
            } else {
                state.message
            },
            bitrateKbps = bitrate / 1000,
        )

        publishState()
    }

    private fun publishState() {
        val snapshot = state

        mainHandler.post {
            listeners.forEach { listener ->
                listener.onStreamState(snapshot)
            }
        }
    }

    override fun onDisconnect() {
        Log.w(
            TAG,
            "${state.transportMode.label} disconnected",
        )
        StreamDiagnostics.append(this, "disconnected | mode=${state.transportMode.name}")

        state = state.copy(
            isStreaming = false,
            bitrateKbps = 0,
        )

        if (
            state.wantsStreaming &&
            !userStopping
        ) {
            scheduleReconnect(
                "disconnected",
            )
        } else {
            updateMessage(
                "Disconnected",
            )
        }
    }

    override fun onAuthError() {
        StreamDiagnostics.append(this, "authentication failed | mode=${state.transportMode.name}")
        updateMessage(
            "Authentication failed",
        )
    }

    override fun onAuthSuccess() {
        StreamDiagnostics.append(this, "authentication succeeded | mode=${state.transportMode.name}")
        updateMessage(
            "Authenticated",
        )
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the app away is an explicit emergency stop.
        stopStream()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        testController.close()
        if (state.wantsStreaming && state.endpoint.isNotBlank()) {
            StreamDiagnostics.markAttempt(
                this,
                active = false,
                mode = state.transportMode,
                endpoint = state.endpoint,
            )
        }
        StreamDiagnostics.append(this, "streaming service destroyed")
        userStopping = true

        cancelRetry()

        runCatching {
            (
                stream.videoSource as? Camera2Source
            )?.disableLantern()
        }

        state = state.copy(
            torchEnabled = false,
        )

        runCatching {
            if (stream.isStreaming) {
                stream.stopStream()
            }
        }
        stopSrtlaProxy()

        runCatching {
            if (stream.isOnPreview) {
                stream.stopPreview()
            }
        }

        runCatching {
            stream.release()
        }
        retainedBenchmarkVideoUri?.let { uri ->
            runCatching {
                contentResolver.releasePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
        releaseCellularHold()
        releaseWifiHold()

        wakeLock
            ?.takeIf { it.isHeld }
            ?.release()

        wakeLock = null

        super.onDestroy()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) {
            return
        }

        val power =
            getSystemService(
                Context.POWER_SERVICE,
            ) as PowerManager

        wakeLock = power.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "BIGIRL:StreamingWakeLock",
        ).apply {
            acquire()
        }
    }

    private fun createNotificationChannel() {
        if (
            Build.VERSION.SDK_INT >=
            Build.VERSION_CODES.O
        ) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "BIG IRL streaming",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description =
                    "Keeps camera, microphone " +
                        "and SRT streaming active"

                setShowBadge(false)
            }

            getSystemService(
                NotificationManager::class.java,
            ).createNotificationChannel(
                channel,
            )
        }
    }

    private fun notification(
        message: String,
    ): android.app.Notification {
        val launchIntent =
            Intent(
                this,
                MainActivity::class.java,
            )

        val pendingIntent =
            PendingIntent.getActivity(
                this,
                0,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_IMMUTABLE,
            )

        val killIntent = Intent(this, StreamingService::class.java).apply {
            action = ACTION_KILL_STREAM
        }
        val killPendingIntent = PendingIntent.getService(
            this, 1002, killIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(
            this,
            CHANNEL_ID,
        )
            .setSmallIcon(
                android.R.drawable
                    .presence_video_online,
            )
            .setContentTitle(
                "BIG IRL APP V2",
            )
            .setContentText(if (testController.enabled) "$message | Remote tests enabled" else message)
            .setOngoing(
                state.wantsStreaming || testController.enabled,
            )
            .setContentIntent(
                pendingIntent,
            )
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "KILL STREAM", killPendingIntent)
            .setOnlyAlertOnce(true)
            .build()
    }

    internal fun refreshTestControlNotification() {
        getSystemService(NotificationManager::class.java).notify(
            NOTIFICATION_ID,
            notification(state.message),
        )
    }
}
