package uk.co.bigirl.sender

import android.os.SystemClock
import android.view.WindowManager
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.net.URL
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val CONTROLLER_URL = "https://100.68.249.56:8091"
private const val CERTIFICATE_SHA256 =
    "8d359c8514e1a2eb2a5a437873def4101666033c696aa87463a50329e0561ee3"
private const val MAX_SESSION_MS = 15 * 60 * 1000L
private const val MAX_OFFLINE_MS = 15 * 1000L

private fun request(path: String, token: String, body: JSONObject? = null): JSONObject {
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
    val connection = (URL(CONTROLLER_URL + path).openConnection() as HttpsURLConnection).apply {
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

@Composable
internal fun TestControlPanel(service: StreamingService?) {
    val activity = LocalContext.current as MainActivity
    var token by remember { mutableStateOf("") }
    var enabled by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Remote tests disabled") }
    var ownsStream by remember { mutableStateOf(false) }

    DisposableEffect(activity, service) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) enabled = false
        }
        val listener = object : StreamingService.Listener {
            override fun onStreamState(state: StreamingService.StreamState) = Unit
            override fun onStreamStopped() { ownsStream = false }
        }
        activity.lifecycle.addObserver(observer)
        service?.addListener(listener)
        onDispose {
            activity.lifecycle.removeObserver(observer)
            enabled = false
            if (ownsStream) service?.stopStream()
            ownsStream = false
            service?.removeListener(listener)
        }
    }

    LaunchedEffect(enabled, service) {
        if (!enabled || service == null) return@LaunchedEffect
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val sessionEnd = SystemClock.elapsedRealtime() + MAX_SESSION_MS
        var lastContact = SystemClock.elapsedRealtime()
        var testEnd = 0L
        var commandId = ""
        val session = UUID.randomUUID().toString()
        try {
            while (enabled && SystemClock.elapsedRealtime() < sessionEnd) {
                val now = SystemClock.elapsedRealtime()
                if (ownsStream && (now >= testEnd || now - lastContact > MAX_OFFLINE_MS)) {
                    service.stopStream()
                    ownsStream = false
                    status = "Test stopped"
                }
                val state = service.currentState()
                val network = readPhoneNetworkState(activity)
                val report = JSONObject()
                    .put("session", session)
                    .put("id", commandId)
                    .put("status", status)
                    .put("mode", state.transportMode.name)
                    .put("profile", state.profile.name)
                    .put("prepared", state.isPrepared)
                    .put("streaming", state.isStreaming)
                    .put("wants_streaming", state.wantsStreaming)
                    .put("bitrate_kbps", state.bitrateKbps)
                    .put("target_kbps", state.requestedBitrateKbps)
                    .put("rist_links", state.ristLinksConnected)
                    .put("active_transport", network.activeTransport)
                    .put("wifi_available", network.wifiAvailable)
                    .put("cellular_available", network.cellularAvailable)
                    .put("message", state.message)
                    .put("rist_trace", if (state.transportMode.isRist) {
                        runCatching { RistNative.diagnosticNative().orEmpty().takeLast(5000) }
                            .getOrDefault("")
                    } else "")
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        request("/v1/status", token, report)
                        request("/v1/next", token).optJSONObject("command")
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
                            commandId = id
                            if (mode == "stop") {
                                if (ownsStream) service.stopStream()
                                ownsStream = false
                                status = "Test stopped remotely"
                            } else if (ownsStream || service.currentState().wantsStreaming) {
                                status = "Rejected: a stream is already running"
                            } else {
                                val transport = when (mode) {
                                    "rist_private", "rist_public" -> TransportMode.RIST
                                    "srt_public" -> TransportMode.SINGLE_SRT
                                    else -> null
                                }
                                val profile = when (command.optString("profile")) {
                                    "RELIABLE_720P30" -> StreamProfile.RELIABLE_720P30
                                    "MAXIMUM_1080P60" -> StreamProfile.MAXIMUM_1080P60
                                    else -> null
                                }
                                val bitrate = command.optInt("bitrate_kbps", 0)
                                val seconds = command.optInt("duration_seconds", 0)
                                val endpoint = when (mode) {
                                    "rist_private" -> "rist://100.68.249.56:11000"
                                    "rist_public" -> TransportMode.RIST.defaultEndpoint
                                    "srt_public" -> TransportMode.SINGLE_SRT.defaultEndpoint
                                    else -> ""
                                }
                                if (transport == null || profile == null ||
                                    bitrate !in 1000..8000 || seconds !in 10..60 ||
                                    !service.currentState().isPrepared
                                ) {
                                    status = "Rejected: invalid test or preview unavailable"
                                } else {
                                    testEnd = SystemClock.elapsedRealtime() + seconds * 1000L
                                    val started = service.selectTransport(transport) &&
                                        service.selectProfile(profile) &&
                                        service.startTransport(transport, endpoint)
                                    if (started) {
                                        ownsStream = true
                                        val delta = bitrate - service.currentState().requestedBitrateKbps.toInt()
                                        status = if (delta == 0 || service.adjustVideoBitrateKbps(delta)) {
                                            "Test running"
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
            if (ownsStream) service.stopStream()
            ownsStream = false
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            enabled = false
        }
    }

    Column {
        Text("Debug test control: $status")
        if (!enabled) {
            OutlinedTextField(
                value = token,
                onValueChange = { token = it.trim() },
                label = { Text("Nano pairing secret") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
            )
        }
        Button(
            enabled = service != null && (enabled || token.length >= 24),
            onClick = {
                enabled = !enabled
                status = if (enabled) "Waiting for Nano" else "Remote tests disabled"
            },
        ) { Text(if (enabled) "Disable remote tests" else "Enable remote tests (15 min)") }
    }
}
