package uk.co.bigirl.sender

import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import java.io.PrintWriter
import java.io.StringWriter
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.system.exitProcess

internal object StreamDiagnostics {
    private const val PREFS = "big_irl_v2_stream_diagnostics"
    private const val KEY_EVENTS = "events"
    private const val KEY_LAST_CRASH = "last_crash"
    private const val KEY_ATTEMPT_ACTIVE = "attempt_active"
    private const val KEY_LAST_ATTEMPT = "last_attempt"
    private const val KEY_PREVIOUS_INTERRUPTED = "previous_interrupted"
    private const val KEY_LEGACY_IMPORTED = "legacy_rist_trace_imported"
    private const val MAX_EVENT_CHARS = 20_000
    private const val MAX_CRASH_CHARS = 16_000
    private val lock = Any()
    private val clock = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US)
    private val endpointPattern = Regex("(?i)\\b(srt|srtla|rist)://[^\\s,|]+")
    private var crashHandlerInstalled = false

    fun install(context: Context) {
        val appContext = context.applicationContext
        synchronized(lock) {
            if (!crashHandlerInstalled) {
                val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
                Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                    try {
                        recordCrash(appContext, thread, error)
                    } catch (recordingFailure: Throwable) {
                        android.util.Log.e("BIG_IRL_DIAGNOSTICS", "Could not persist crash report", recordingFailure)
                    }
                    if (previousHandler != null) {
                        previousHandler.uncaughtException(thread, error)
                    } else {
                        Process.killProcess(Process.myPid())
                        exitProcess(10)
                    }
                }
                crashHandlerInstalled = true
            }
        }

        synchronized(lock) {
            val preferences = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!preferences.getBoolean(KEY_LEGACY_IMPORTED, false)) {
                val legacyTrace = appContext
                    .getSharedPreferences("big_irl_v2_rist_diagnostics", Context.MODE_PRIVATE)
                    .getString("trace", "")
                    .orEmpty()
                if (legacyTrace.isNotBlank()) {
                    val nextEvents = (
                        preferences.getString(KEY_EVENTS, "").orEmpty() +
                            "Imported RIST app history:\n" + sanitize(legacyTrace)
                        ).takeLast(MAX_EVENT_CHARS)
                    preferences.edit()
                        .putString(KEY_EVENTS, nextEvents)
                        .putBoolean(KEY_LEGACY_IMPORTED, true)
                        .commit()
                } else {
                    preferences.edit().putBoolean(KEY_LEGACY_IMPORTED, true).apply()
                }
            }
            if (preferences.getBoolean(KEY_ATTEMPT_ACTIVE, false)) {
                val previousAttempt = preferences.getString(KEY_LAST_ATTEMPT, "unknown attempt")
                    .orEmpty()
                val line = eventLine("previous process ended during active transport attempt")
                val nextEvents = (preferences.getString(KEY_EVENTS, "").orEmpty() + line + "\n")
                    .takeLast(MAX_EVENT_CHARS)
                preferences.edit()
                    .putBoolean(KEY_ATTEMPT_ACTIVE, false)
                    .putBoolean(KEY_PREVIOUS_INTERRUPTED, true)
                    .putString(KEY_EVENTS, nextEvents)
                    .putString(KEY_LAST_ATTEMPT, previousAttempt)
                    .commit()
            }
        }
    }

    fun append(context: Context, message: String, durable: Boolean = false) {
        synchronized(lock) {
            val preferences = context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val line = eventLine(sanitize(message.replace('\n', ' ')).take(1_000))
            val next = (preferences.getString(KEY_EVENTS, "").orEmpty() + line + "\n")
                .takeLast(MAX_EVENT_CHARS)
            val editor = preferences.edit().putString(KEY_EVENTS, next)
            if (durable) editor.commit() else editor.apply()
        }
    }

    fun recentEvents(context: Context, maxChars: Int): String = synchronized(lock) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_EVENTS, "")
            .orEmpty()
            .takeLast(maxChars)
    }

    fun markAttempt(
        context: Context,
        active: Boolean,
        mode: TransportMode,
        endpoint: String,
    ) {
        synchronized(lock) {
            val preferences = context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val detail = "${mode.label} | ${safeEndpoint(endpoint)}"
            val line = eventLine(
                if (active) "transport attempt started | $detail"
                else "transport attempt stopped | $detail",
            )
            val next = (preferences.getString(KEY_EVENTS, "").orEmpty() + line + "\n")
                .takeLast(MAX_EVENT_CHARS)
            preferences.edit()
                .putBoolean(KEY_ATTEMPT_ACTIVE, active)
                .putBoolean(KEY_PREVIOUS_INTERRUPTED, false)
                .putString(KEY_LAST_ATTEMPT, detail)
                .putString(KEY_EVENTS, next)
                .commit()
        }
    }

    fun report(
        context: Context,
        state: StreamingService.StreamState,
        selectedMode: TransportMode,
        selectedEndpoint: String,
        selectedProfile: StreamProfile,
        network: PhoneNetworkState,
        telemetry: StreamBoxTelemetry,
    ): String = synchronized(lock) {
        val preferences = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val events = preferences.getString(KEY_EVENTS, "").orEmpty()
        val crash = preferences.getString(KEY_LAST_CRASH, "").orEmpty()
        val lastAttempt = preferences.getString(KEY_LAST_ATTEMPT, "none").orEmpty()
        val previousInterrupted = preferences.getBoolean(KEY_PREVIOUS_INTERRUPTED, false)
        val runtime = Runtime.getRuntime()
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        val ristTrace = if (selectedMode.isRist || state.transportMode.isRist) {
            runCatching { RistNative.diagnosticNative().orEmpty() }
                .getOrElse { "RIST native trace unavailable: ${it.javaClass.simpleName}" }
        } else {
            "Not applicable to selected transport."
        }

        buildString {
            appendLine("BIG IRL APP V2 - Stream diagnostic")
            appendLine("Generated: ${clock.format(Date())}")
            appendLine("App: ${context.packageName} ${packageInfo.versionName} (${packageInfo.versionCode})")
            appendLine("Source commit: ${BuildConfig.SOURCE_COMMIT}")
            appendLine("App source changes: ${if (BuildConfig.APP_SOURCE_DIRTY) "uncommitted" else "clean"}")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Uptime: ${SystemClock.elapsedRealtime() / 1_000}s")
            appendLine("Heap: ${(runtime.totalMemory() - runtime.freeMemory()) / 1_048_576} MB used / ${runtime.maxMemory() / 1_048_576} MB max")
            appendLine("Native heap: ${Debug.getNativeHeapAllocatedSize() / 1_048_576} MB allocated")
            appendLine()
            appendLine("Selected test: ${selectedMode.label} [${selectedMode.name}]")
            appendLine("Selected destination: ${safeEndpoint(selectedEndpoint)} (path, credentials and query redacted)")
            appendLine("Selected profile: ${selectedProfile.label} ${selectedProfile.width}x${selectedProfile.height} @ ${selectedProfile.fps} fps")
            appendLine("Service mode: ${state.transportMode.label} [${state.transportMode.name}]")
            appendLine("Service destination: ${safeEndpoint(state.endpoint)} (path, credentials and query redacted)")
            appendLine("Prepared: ${state.isPrepared}")
            appendLine("Wants streaming: ${state.wantsStreaming}")
            appendLine("Streaming: ${state.isStreaming}")
            appendLine("Reconnecting: ${state.isReconnecting}")
            appendLine("Status: ${sanitize(state.message)}")
            appendLine("Transmit rate: ${if (state.isStreaming) "${state.bitrateKbps} Kbps" else "n/a"} / ${state.requestedBitrateKbps} Kbps requested")
            val sampledAtMs = SystemClock.elapsedRealtime()
            appendLine("Path transmit rates: Wi-Fi ${freshPathTxRate(state.wifiTxRate, sampledAtMs)?.let { "$it Kbps" } ?: "n/a"}; SIM ${freshPathTxRate(state.simTxRate, sampledAtMs)?.let { "$it Kbps" } ?: "n/a"}")
            appendLine("Links: SRT redundancy ${state.bondedLinksConnected}/2; SRTLA ${state.srtlaLinksConnected}/${state.srtlaLinksTotal}; RIST ${state.ristLinksConnected} (Wi-Fi ${if (state.ristPathMask and 1 != 0) "up" else "down"}, SIM ${if (state.ristPathMask and 2 != 0) "up" else "down"})")
            appendLine()
            appendLine("Phone network snapshot:")
            appendLine("Wi-Fi available: ${network.wifiAvailable}")
            appendLine("Cellular available: ${network.cellularAvailable}")
            appendLine("Active default route: ${network.activeTransport}")
            appendLine("VPN network present: ${network.vpnActive}")
            appendLine(network.networkSummary)
            appendLine()
            appendLine("StreamBox telemetry:")
            appendLine("Probe result: ${sanitize(telemetry.probeStatus)}")
            appendLine("Online: ${telemetry.online}; connected: ${telemetry.connected}")
            appendLine("Receive rate: ${receiverRateLabel(telemetry.online, telemetry.connected, telemetry.receivedKbps)}")
            appendLine("Video: ${telemetry.width}x${telemetry.height} at ${telemetry.fps} fps")
            appendLine("Nano temperature: ${telemetry.nanoTemperatureC} C")
            appendLine()
            appendLine("Last transport attempt: ${sanitize(lastAttempt)}")
            appendLine("Previous process ended during an active attempt: $previousInterrupted")
            appendLine("Last uncaught Java exception:")
            appendLine(crash.ifBlank { "None captured. Native crashes may not expose a Java stack trace." })
            appendLine()
            appendLine("RIST native trace:")
            appendLine(ristTrace.ifBlank { "No native RIST trace recorded." })
            appendLine("Recent app event history:")
            append(events.ifBlank { "No app events recorded.\n" })
        }
    }

    private fun recordCrash(context: Context, thread: Thread, error: Throwable) {
        val stackTrace = StringWriter().also { writer ->
            error.printStackTrace(PrintWriter(writer))
        }.toString()
        synchronized(lock) {
            val details = sanitize(
                "Captured: ${clock.format(Date())}\nThread: ${thread.name}\n$stackTrace",
            ).takeLast(MAX_CRASH_CHARS)
            val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val line = eventLine(sanitize(
                "uncaught Java exception | thread=${thread.name} | ${error.javaClass.name}: ${error.message}",
            ))
            val next = (preferences.getString(KEY_EVENTS, "").orEmpty() + line + "\n")
                .takeLast(MAX_EVENT_CHARS)
            preferences.edit()
                .putString(KEY_LAST_CRASH, details)
                .putString(KEY_EVENTS, next)
                .commit()
        }
    }

    private fun eventLine(message: String): String =
        "${clock.format(Date())} | uptime=${SystemClock.elapsedRealtime()}ms | $message"

    private fun sanitize(value: String): String =
        endpointPattern.replace(value) { match ->
            "${match.groupValues[1]}://<redacted>"
        }

    private fun safeEndpoint(value: String): String {
        val trimmed = value.trim()
        if (trimmed.startsWith("srt-bond://", ignoreCase = true)) {
            val config = BondingConfig.parseEndpoint(trimmed)
                ?: return "srt-bond://unparseable destination"
            return "srt-bond://${config.host}:${config.wifiPort},${config.cellularPort}"
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return "unparseable destination"
        val scheme = uri.scheme ?: return "unparseable destination"
        val host = uri.host ?: return "$scheme://unparseable destination"
        val formattedHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        val port = if (uri.port >= 0) ":${uri.port}" else ""
        return "$scheme://$formattedHost$port"
    }
}
