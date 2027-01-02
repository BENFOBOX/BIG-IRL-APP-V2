package uk.co.bigirl.sender

import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.PasswordVisualTransformation
import java.net.URL
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val TAILSCALE_CONTROLLER_URL = "https://100.68.249.56:8091"
private const val HOME_LAN_CONTROLLER_URL = "https://192.168.1.27:8091"
private const val CERTIFICATE_SHA256 =
    "8d359c8514e1a2eb2a5a437873def4101666033c696aa87463a50329e0561ee3"
private const val MAX_SESSION_MS = 15 * 60 * 1000L
private const val MAX_OFFLINE_MS = 15 * 1000L

private fun request(
    controllerUrl: String,
    path: String,
    token: String,
    body: JSONObject? = null,
): JSONObject {
    val trust = object : X509TrustManager {
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
            throw java.security.cert.CertificateException("Client certificates are not accepted")
        }
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            val digest = chain.firstOrNull()?.encoded?.let {
                MessageDigest.getInstance("SHA-256").digest(it)
            } ?: throw java.security.cert.CertificateException("Missing certificate")
            val hex = digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
            if (hex != CERTIFICATE_SHA256) {
                throw java.security.cert.CertificateException("Controller certificate mismatch")
            }
        }
    }
    val ssl = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf(trust), null)
    }
    val connection = (URL(controllerUrl + path).openConnection() as HttpsURLConnection).apply {
        sslSocketFactory = ssl.socketFactory
        // The Nano's exact self-signed certificate is verified above.
        hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
        instanceFollowRedirects = false
        connectTimeout = 2_000
        readTimeout = 2_000
        setRequestProperty("Authorization", "Bearer $token")
        if (body != null) {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
    }
    try {
        if (body != null) connection.outputStream.use { it.write(body.toString().toByteArray()) }
        check(connection.responseCode == 200) { "Controller rejected request" }
        return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
    } finally {
        connection.disconnect()
    }
}

internal class RemoteTestController(private val service: StreamingService) {
    var enabled by mutableStateOf(false)
        private set
    var status by mutableStateOf("Remote tests disabled")
        private set
    private var ownsStream = false
    private var adaptive: RistAdaptiveController? = null
    private var bondedAdaptive: BondedAdaptiveController? = null
    private val ristFeedback = RistFeedbackTracker()
    private val srtlaFeedback = SrtlaFeedbackTracker()
    private var latestBondedFeedback = emptyList<BondedPathFeedback>()
    private var adaptiveWasStreaming = false
    private var hudEnabled = true
    private var lastHudMs = 0L
    private var hudFrameShortfall = 0

    private fun hudUpdate(state: StreamingService.StreamState, now: Long) {
        if (!state.isStreaming) {
            hudFrameShortfall = 0
            return
        }
        if (!hudEnabled || now - lastHudMs < 1_000) return
        lastHudMs = now
        val fps = service.currentEncoderFps() ?: -1
        val expectedFps = if (state.profile.name.contains("60")) 60 else 30
        if (fps in 0 until expectedFps) hudFrameShortfall += expectedFps - fps
        val wifiFeedback = latestBondedFeedback.firstOrNull { it.pathMask == 1 }
        val simFeedback = latestBondedFeedback.firstOrNull { it.pathMask == 2 }
        val wifiTx = freshPathTxRate(state.wifiTxRate, now)
        val simTx = freshPathTxRate(state.simTxRate, now)
        val wifiUp: Boolean
        val simUp: Boolean
        val links: Int
        val total: Int
        when {
            state.transportMode.isRist -> {
                wifiUp = state.ristPathMask and 1 != 0
                simUp = state.ristPathMask and 2 != 0
                links = state.ristLinksConnected
                total = 2
            }
            state.transportMode.isSrtla -> {
                links = state.srtlaLinksConnected
                total = state.srtlaLinksTotal
                wifiUp = links > 0 && (links >= total || (wifiTx ?: 0) > 0)
                simUp = links > 0 && (links >= total || (simTx ?: 0) > 0)
            }
            else -> {
                wifiUp = true
                simUp = true
                links = state.bondedLinksConnected
                total = 2
            }
        }
        fun rtt(feedback: BondedPathFeedback?) = feedback?.rttMs?.takeIf { it > 0 }?.toString() ?: "-"
        fun loss(feedback: BondedPathFeedback?) =
            feedback?.lossPermille?.let { "%.1f".format(it / 10.0) } ?: "-"
        val lines = listOf(
            "WIFI ${if (wifiUp) "UP ${wifiTx ?: 0}k" else "DOWN"} | " +
                "SIM ${if (simUp) "UP ${simTx ?: 0}k" else "DOWN"}",
            "${state.bitrateKbps}/${state.requestedBitrateKbps}k | ${fps}fps | links $links/$total",
            "rtt ${rtt(wifiFeedback)}/${rtt(simFeedback)}ms | " +
                "loss ${loss(wifiFeedback)}/${loss(simFeedback)}%",
            "~drop $hudFrameShortfall",
        )
        val color = when {
            wifiUp && simUp -> android.graphics.Color.GREEN
            wifiUp || simUp -> android.graphics.Color.YELLOW
            else -> android.graphics.Color.RED
        }
        service.setStreamHud(lines, color)
    }

    private var lastBondedPollMs: Long? = null
    private var latestRistStats: RistSenderStats? = null
    private var ristRttDropMs: Int? = null
    private var srtlaLatencyMs: Int? = null
    private var offlineGraceMs = MAX_OFFLINE_MS
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var generation = 0L
    private val listener = object : StreamingService.Listener {
        override fun onStreamState(state: StreamingService.StreamState) = Unit
        override fun onStreamStopped() {
            ownsStream = false
            adaptive = null
            bondedAdaptive = null
            latestRistStats = null
            resetBondedFeedback()
            ristRttDropMs = null
            srtlaLatencyMs = null
        }
    }

    init {
        service.addListener(listener)
    }

    fun enable(token: String, homeLan: Boolean = false) {
        if (enabled || token.length < 24) return
        enabled = true
        status = "Waiting for Nano"
        service.refreshTestControlNotification()
        val currentGeneration = ++generation
        val controllerUrl = if (homeLan) HOME_LAN_CONTROLLER_URL else TAILSCALE_CONTROLLER_URL
        job = scope.launch { runSession(token, controllerUrl, currentGeneration) }
    }

    fun disable() {
        enabled = false
        generation++
        job?.cancel()
        job = null
        if (ownsStream) service.stopStream()
        ownsStream = false
        status = "Remote tests disabled"
        service.refreshTestControlNotification()
    }

    fun close() {
        disable()
        service.removeListener(listener)
        scope.cancel()
    }

    fun onRistStats(stats: RistSenderStats) {
        if (!ownsStream || !service.currentState().wantsStreaming) return
        latestRistStats = stats
        ristFeedback.observe(stats)
        val state = service.currentState()
        if (!state.isStreaming) return
        adaptive?.observe(SystemClock.elapsedRealtime(), stats, state.bitrateKbps)?.let {
            applyAdaptiveBitrate(it)
        }
    }

    fun onManualBitrateChange() {
        if (adaptive == null && bondedAdaptive == null) return
        adaptive = null
        bondedAdaptive = null
        resetBondedFeedback()
        status = "Adaptive test stopped: manual bitrate change"
    }

    private fun applyAdaptiveBitrate(bitrate: Int) {
        if (service.setAdaptiveVideoBitrateKbps(bitrate.toLong())) {
            status = "Adaptive test running | target $bitrate Kbps"
        } else {
            adaptive = null
            bondedAdaptive = null
            status = "Adaptive test failed: bitrate change rejected"
        }
    }

    private fun resetBondedFeedback() {
        ristFeedback.clear()
        srtlaFeedback.clear()
        latestBondedFeedback = emptyList()
        bondedAdaptive?.resetFeedback()
        adaptiveWasStreaming = false
        lastBondedPollMs = null
    }

    private fun tickBondedAdaptive(now: Long, state: StreamingService.StreamState) {
        if (!state.transportMode.isRist && !state.transportMode.isSrtla) return
        if (lastBondedPollMs?.let { now - it < 1_000 } == true) return
        lastBondedPollMs = now
        val connectedMask: Int
        if (state.transportMode.isRist) {
            connectedMask = state.ristPathMask
            latestBondedFeedback = ristFeedback.feedback(now)
        } else {
            val stats = service.srtlaFeedback()
            connectedMask = if (state.srtlaLinksConnected > 0 &&
                state.srtlaLinksConnected == stats.size
            ) {
                stats.fold(0) { mask, link -> mask or link.pathMask }
            } else {
                0
            }
            latestBondedFeedback = srtlaFeedback.observe(now, stats)
        }
        bondedAdaptive?.tick(now, connectedMask, latestBondedFeedback, state.bitrateKbps)?.let {
            applyAdaptiveBitrate(it)
        }
    }

    private fun adaptivePathsJson(now: Long): JSONArray = JSONArray().apply {
        latestBondedFeedback.forEach { path ->
            put(JSONObject()
                .put("path", if (path.pathMask == 1) "wifi" else "sim")
                .put("rtt_ms", path.rttMs)
                .put("tx_kbps", path.txKbps)
                .put("loss_permille", path.lossPermille ?: -1)
                .put("excluded", path.excluded)
                .put("feedback_fresh", path.feedbackFresh)
                .put("sample_age_ms", now - path.sampledAtMs))
        }
    }

    private suspend fun runSession(token: String, controllerUrl: String, currentGeneration: Long) {
        var sessionEnd = SystemClock.elapsedRealtime() + MAX_SESSION_MS
        var lastContact = SystemClock.elapsedRealtime()
        var testEnd = 0L
        var commandId = ""
        val session = UUID.randomUUID().toString()
        StreamDiagnostics.append(service, "remote control session started | id=$session", durable = true)
        val watchdog = scope.launch {
            while (enabled && generation == currentGeneration) {
                val now = SystemClock.elapsedRealtime()
                if (ownsStream && remoteTestMustStop(
                        now, testEnd, lastContact, offlineGraceMs,
                    )
                ) {
                    StreamDiagnostics.append(
                        service,
                        "remote test stopped | session=$session | " +
                            if (now >= testEnd) "reason=time limit" else "reason=controller contact timeout",
                        durable = true,
                    )
                    service.stopStream()
                    ownsStream = false
                    status = if (now >= testEnd) {
                        "Test stopped: time limit"
                    } else {
                        "Test stopped: controller connection lost"
                    }
                }
                val current = service.currentState()
                hudUpdate(current, now)
                if (ownsStream && current.isStreaming) {
                    adaptiveWasStreaming = true
                    adaptive?.tick(now)?.let { applyAdaptiveBitrate(it) }
                    tickBondedAdaptive(now, current)
                } else if (adaptiveWasStreaming) {
                    bondedAdaptive?.onDisruption(now)?.let { applyAdaptiveBitrate(it) }
                    resetBondedFeedback()
                }
                delay(250)
            }
        }
        try {
            while (enabled && SystemClock.elapsedRealtime() < sessionEnd) {
                val state = service.currentState()
                sessionEnd = remoteSessionEnd(sessionEnd, ownsStream, testEnd)
                if (ownsStream && state.isStreaming &&
                    (status == "Test started; connecting" || status == "Adaptive test started; connecting")
                ) {
                    status = if (adaptive != null || bondedAdaptive != null) "Adaptive test running" else "Test running"
                }
                val network = readPhoneNetworkState(service)
                val report = JSONObject()
                    .put("session", session)
                    .put("id", commandId)
                    .put("status", status)
                    .put("mode", state.transportMode.name)
                    .put("profile", state.profile.name)
                    .put("video_source", if (state.benchmarkVideo) "test_video" else "camera")
                    .put("torch_enabled", state.torchEnabled)
                    .put("prepared", state.isPrepared)
                    .put("streaming", state.isStreaming)
                    .put("wants_streaming", state.wantsStreaming)
                    .put("bitrate_kbps", state.bitrateKbps)
                    .put("target_kbps", state.requestedBitrateKbps)
                    .put("encoder_fps", service.currentEncoderFps() ?: -1)
                    .put("bonded_links", state.bondedLinksConnected)
                    .put("rist_links", state.ristLinksConnected)
                    .put("rist_path_mask", state.ristPathMask)
                    .put("srtla_links", state.srtlaLinksConnected)
                    .put("srtla_links_total", state.srtlaLinksTotal)
                    .put("wifi_tx_kbps", freshPathTxRate(state.wifiTxRate, SystemClock.elapsedRealtime()) ?: -1)
                    .put("sim_tx_kbps", freshPathTxRate(state.simTxRate, SystemClock.elapsedRealtime()) ?: -1)
                    .put("adaptive", adaptive != null || bondedAdaptive != null)
                    .put("adaptive_assessment", bondedAdaptive?.assessment ?: "")
                    .put("link_feedback_type", when {
                        state.transportMode.isRist -> "rist_retransmits_per_sent"
                        state.transportMode.isSrtla -> "srtla_cc_loss"
                        else -> ""
                    })
                    .put("link_feedback", adaptivePathsJson(SystemClock.elapsedRealtime()))
                    .put("rist_rtt_drop_ms", ristRttDropMs ?: 0)
                    .put("srtla_latency_ms", srtlaLatencyMs ?: 0)
                    .put("rist_rtt_ms", latestRistStats?.rttMs ?: 0)
                    .put("rist_stats_age_ms", latestRistStats?.let {
                        SystemClock.elapsedRealtime() - it.sampledAtMs
                    } ?: -1)
                    .put("rist_sent_packets", latestRistStats?.sentPackets ?: 0)
                    .put("rist_retransmitted_packets", latestRistStats?.retransmittedPackets ?: 0)
                    .put("rist_retry_bps", latestRistStats?.retryBitrateBps ?: 0)
                    .put("active_transport", network.activeTransport)
                    .put("wifi_available", network.wifiAvailable)
                    .put("cellular_available", network.cellularAvailable)
                    .put("message", state.message)
                    .put("app_ui", service.appUiStatus())
                    .put("session_remaining_s", (sessionEnd - SystemClock.elapsedRealtime()) / 1000)
                    .put("app_events", StreamDiagnostics.recentEvents(service, 4_000))
                    .put("rist_trace", if (state.transportMode.isRist) {
                        runCatching { RistNative.diagnosticNative().orEmpty().takeLast(5000) }
                            .getOrDefault("")
                    } else "")
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        request(controllerUrl, "/v1/status", token, report)
                        request(controllerUrl, "/v1/next", token).optJSONObject("command")
                    }
                }
                if (result.isSuccess) {
                    lastContact = SystemClock.elapsedRealtime()
                    val command = result.getOrNull()
                    if (command == null &&
                        (status == "Waiting for Nano" || status == "Controller unreachable or pairing rejected")
                    ) {
                        status = "Connected; waiting for test"
                    }
                    if (command != null) {
                        val id = command.optString("id")
                        val mode = command.optString("mode")
                        val expiration = command.optLong("expires_at", 0)
                        if (id.isNotBlank() && command.optString("session") == session &&
                            expiration > System.currentTimeMillis() / 1000 &&
                            expiration <= System.currentTimeMillis() / 1000 + 120
                        ) {
                            StreamDiagnostics.append(
                                service,
                                "remote test command | session=$session | command=$id | mode=$mode",
                                durable = true,
                            )
                            commandId = id
                            if (mode == "stop") {
                                if (service.currentState().wantsStreaming) service.stopStream()
                                ownsStream = false
                                status = "Test stopped remotely"
                            } else if (mode == "configure") {
                                val requestedMode = command.optString("transport")
                                val transport = remoteTestTransport(requestedMode)
                                val destination = command.opt("destination") as? String
                                val validated = destination?.let {
                                    remoteTestEndpoint(requestedMode, destination = it)
                                }
                                status = if (!service.currentState().wantsStreaming &&
                                    transport != null && validated != null
                                ) {
                                    saveTransportEndpoint(
                                        service.getSharedPreferences("big_irl_v2", android.content.Context.MODE_PRIVATE),
                                        transport,
                                        validated,
                                    )
                                    "Destination updated for ${transport.label}"
                                } else {
                                    "Rejected: streaming or invalid destination"
                                }
                            } else if (mode == "source") {
                                val source = command.optString("source")
                                status = if (!service.currentState().wantsStreaming &&
                                    service.selectRemoteVideoSource(source)
                                ) {
                                    "Video source updated"
                                } else {
                                    "Rejected: streaming or source unavailable"
                                }
                            } else if (mode == "hud") {
                                val desired = command.opt("enabled")
                                status = if (desired is Boolean) {
                                    hudEnabled = desired
                                    if (!desired) service.setStreamHud(null, 0)
                                    "HUD ${if (desired) "on" else "off"}"
                                } else {
                                    "Rejected: invalid HUD setting"
                                }
                            } else if (mode == "torch") {
                                val desired = command.opt("enabled")
                                status = if (desired is Boolean &&
                                    (service.currentState().torchEnabled == desired || service.toggleTorch())
                                ) {
                                    "Torch updated"
                                } else {
                                    "Rejected: torch unavailable"
                                }
                            } else if (mode == "bitrate") {
                                val bitrate = command.optInt("bitrate_kbps", 0)
                                status = if (service.currentState().wantsStreaming &&
                                    bitrate in 1000..8000 &&
                                    service.adjustVideoBitrateKbps(
                                        bitrate - service.currentState().requestedBitrateKbps.toInt(),
                                    )
                                ) {
                                    adaptive = null
                                    bondedAdaptive = null
                                    resetBondedFeedback()
                                    "Test running | target $bitrate Kbps"
                                } else {
                                    "Rejected: no stream or invalid bitrate"
                                }
                            } else if (ownsStream || service.currentState().wantsStreaming) {
                                status = "Rejected: a stream is already running"
                            } else {
                                val transport = remoteTestTransport(mode)
                                val profile = when (command.optString("profile")) {
                                    "RELIABLE_720P30" -> StreamProfile.RELIABLE_720P30
                                    "SMOOTH_720P60" -> StreamProfile.SMOOTH_720P60
                                    "QUALITY_1080P30" -> StreamProfile.QUALITY_1080P30
                                    "MAXIMUM_1080P60" -> StreamProfile.MAXIMUM_1080P60
                                    else -> null
                                }
                                val bitrate = command.optInt("bitrate_kbps", 0)
                                val seconds = command.optInt("duration_seconds", 0)
                                val offlineSeconds = command.optInt("offline_grace_seconds", 15)
                                val limitFps = command.opt("limit_fps")
                                val adaptiveRequested = command.opt("adaptive") == true
                                val dropValue = command.opt("rist_rtt_drop_ms")
                                val latencyValue = command.opt("srtla_latency_ms")
                                val destinationValue = command.opt("destination")
                                val tuningTypesValid =
                                    (!command.has("rist_rtt_drop_ms") || dropValue is Int) &&
                                    (!command.has("srtla_latency_ms") || latencyValue is Int) &&
                                    (!command.has("destination") || destinationValue is String) &&
                                    (!command.has("limit_fps") || limitFps is Boolean) &&
                                    (!command.has("offline_grace_seconds") ||
                                        command.opt("offline_grace_seconds") is Int)
                                val endpoint = remoteTestEndpoint(
                                    mode, dropValue as? Int, latencyValue as? Int, destinationValue as? String,
                                )
                                if (transport == null || profile == null ||
                                    endpoint == null || !tuningTypesValid ||
                                    bitrate !in 1000..8000 || seconds !in 10..300 ||
                                    offlineSeconds !in 15..120 ||
                                    (offlineSeconds > 15 && offlineSeconds > seconds) ||
                                    (command.has("adaptive") && command.opt("adaptive") !is Boolean) ||
                                    (adaptiveRequested && !transport.isRist && !transport.isSrtla)
                                ) {
                                    status = "Rejected: invalid test"
                                } else {
                                    testEnd = SystemClock.elapsedRealtime() + seconds * 1000L
                                    offlineGraceMs = offlineSeconds * 1000L
                                    ownsStream = true
                                    ristRttDropMs = dropValue as? Int
                                    srtlaLatencyMs = latencyValue as? Int
                                    val started = service.selectTransport(transport) &&
                                        service.selectProfile(profile) &&
                                        service.prepareForRemoteTest() &&
                                        service.setTestFpsLimit(limitFps as? Boolean ?: true) &&
                                        service.startTransport(transport, endpoint)
                                    if (started) {
                                        val bonded = if (adaptiveRequested &&
                                            (transport.isSrtla || transport == TransportMode.RIST_MULTIPATH)
                                        ) BondedAdaptiveController(bitrate) else null
                                        val controller = if (adaptiveRequested && bonded == null) {
                                            RistAdaptiveController(bitrate)
                                        } else null
                                        val initialBitrate = controller?.targetKbps ?: bonded?.targetKbps ?: bitrate
                                        val delta = initialBitrate - service.currentState().requestedBitrateKbps.toInt()
                                        val applied = if (controller != null || bonded != null) {
                                            service.setAdaptiveVideoBitrateKbps(initialBitrate.toLong())
                                        } else {
                                            delta == 0 || service.adjustVideoBitrateKbps(delta)
                                        }
                                        status = if (applied) {
                                            adaptive = controller
                                            bondedAdaptive = bonded
                                            if (controller != null || bonded != null) {
                                                "Adaptive test started; connecting"
                                            } else {
                                                "Test started; connecting"
                                            }
                                        } else {
                                            service.stopStream()
                                            ownsStream = false
                                            "Rejected: bitrate adjustment failed"
                                        }
                                    } else {
                                        service.stopStream()
                                        ownsStream = false
                                        status = "Test could not start"
                                    }
                                }
                            }
                        }
                    }
                } else {
                    status = "Controller unreachable or pairing rejected"
                }
                delay(2_000)
            }
        } finally {
            watchdog.cancel()
            if (generation == currentGeneration) {
                if (ownsStream) service.stopStream()
                ownsStream = false
                enabled = false
                status = "Remote tests disabled"
                service.refreshTestControlNotification()
            }
        }
    }
}

@Composable
internal fun TestControlPanel(service: StreamingService?, streamState: StreamingService.StreamState) {
    var token by remember { mutableStateOf("") }
    val controller = service?.testController
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) service?.selectBenchmarkVideo(uri)
    }
    Column {
        Text(if (streamState.benchmarkVideo) "Source: TEST VIDEO (microphone muted)" else "Source: camera")
        Button(enabled = service != null && !streamState.wantsStreaming, onClick = {
            videoPicker.launch(arrayOf("video/*"))
        }) { Text("Choose test video") }
        if (streamState.benchmarkVideo) {
            Button(enabled = service != null && !streamState.wantsStreaming, onClick = {
                service?.selectBenchmarkVideo(null)
            }) { Text("Return to camera") }
        }
        Text("Debug test control: ${controller?.status ?: "Service unavailable"}")
        Text("Paired control can change source, torch and destinations, and start or stop streams.")
        Text("The selected test video stays available until this service closes.")
        if (controller?.enabled != true) {
            OutlinedTextField(
                value = token,
                onValueChange = { token = it.trim() },
                label = { Text("Nano pairing secret") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
            )
        }
        if (controller?.enabled == true) {
            Button(onClick = { controller.disable() }) { Text("Disable remote tests") }
        } else {
            Button(enabled = controller != null && token.length >= 24, onClick = {
                controller?.enable(token)
            }) { Text("Enable remote tests over Tailscale (15 min)") }
            Button(enabled = controller != null && token.length >= 24, onClick = {
                controller?.enable(token, homeLan = true)
            }) { Text("Enable home Wi-Fi diagnostic (15 min)") }
        }
        EmbeddedTailnetProbePanel()
    }
}
