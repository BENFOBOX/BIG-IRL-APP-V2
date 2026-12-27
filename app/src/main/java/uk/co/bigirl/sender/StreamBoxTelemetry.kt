package uk.co.bigirl.sender

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class StreamBoxTelemetry(
    val online: Boolean = false,
    val connected: Boolean = false,
    val receivedKbps: Long? = null,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Double = 0.0,
    val nanoTemperatureC: Double = 0.0,
    val probeStatus: String = "No probe performed",
)

data class PhoneNetworkState(
    val wifiAvailable: Boolean = false,
    val cellularAvailable: Boolean = false,
    val activeTransport: String = "none",
    val activeVpnOverWifi: Boolean = false,
    val activeVpnOverCellular: Boolean = false,
    val vpnActive: Boolean = false,
    val networkSummary: String = "Network details unavailable",
) {
    val activeNetworkUsesWifi: Boolean
        get() = activeTransport == "wifi" ||
            (activeTransport == "vpn" && activeVpnOverWifi)

    val activeNetworkUsesCellular: Boolean
        get() = activeTransport == "cellular" ||
            (activeTransport == "vpn" && activeVpnOverCellular)
}

suspend fun isStreamBoxReachableOverTailscale(): Boolean = withContext(Dispatchers.IO) {
    if (runCatching {
            EmbeddedNanoStatus.readStatus()?.let { JSONObject(it); true } ?: false
        }.getOrDefault(false)
    ) {
        return@withContext true
    }
    var connection: HttpURLConnection? = null
    try {
        val probe = (URL("http://100.68.249.56:8082/status").openConnection() as HttpURLConnection).apply {
            connectTimeout = 1_200
            readTimeout = 1_200
            requestMethod = "GET"
        }
        connection = probe
        probe.responseCode in 200..299
    } catch (_: Exception) {
        false
    } finally {
        connection?.disconnect()
    }
}

suspend fun fetchStreamBoxTelemetry(): StreamBoxTelemetry = withContext(Dispatchers.IO) {
    try {
        EmbeddedNanoStatus.readStatus()?.let { body ->
            return@withContext parseStreamBoxTelemetry(body, "Embedded Tailscale")
        }
    } catch (_: Exception) {
        // Continue through existing LAN and Tailscale routes.
    }
    val endpoints = listOf(
        "LAN" to "http://192.168.1.27:8082/status",
        "Tailscale" to "http://100.68.249.56:8082/status",
    )
    var lastFailure = "No response from LAN or Tailscale"
    for ((route, endpoint) in endpoints) {
        var connection: HttpURLConnection? = null
        try {
            val probe = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                connectTimeout = 700
                readTimeout = 700
                requestMethod = "GET"
            }
            connection = probe
            val responseCode = probe.responseCode
            if (responseCode !in 200..299) {
                lastFailure = "$route probe returned HTTP $responseCode"
                continue
            }
            val body = probe.inputStream.bufferedReader().use { it.readText() }
            return@withContext parseStreamBoxTelemetry(body, route, responseCode)
        } catch (error: Exception) {
            lastFailure = "$route probe failed: ${error.javaClass.simpleName}: ${error.message ?: "no details"}"
        } finally {
            connection?.disconnect()
        }
    }
    StreamBoxTelemetry(probeStatus = lastFailure)
}

private fun parseStreamBoxTelemetry(
    body: String,
    route: String,
    responseCode: Int = 200,
): StreamBoxTelemetry {
    val json = JSONObject(body)
    return StreamBoxTelemetry(
        online = true,
        connected = json.optBoolean("connected", false),
        receivedKbps = if (json.has("received_kbps") && !json.isNull("received_kbps")) {
            json.optLong("received_kbps")
        } else {
            null
        },
        width = json.optInt("width", 0),
        height = json.optInt("height", 0),
        fps = json.optDouble("fps", 0.0),
        nanoTemperatureC = json.optDouble("temperature_c", 0.0),
        probeStatus = "$route probe succeeded (HTTP $responseCode)",
    )
}

fun readPhoneNetworkState(context: Context): PhoneNetworkState {
    val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    var wifi = false
    var cellular = false

    manager.allNetworks.forEach { network ->
        manager.getNetworkCapabilities(network)?.let { capabilities ->
            wifi = wifi || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            cellular = cellular || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        }
    }

    val activeCapabilities = manager.activeNetwork?.let(manager::getNetworkCapabilities)
    val activeTransport = when {
        activeCapabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true -> "vpn"
        activeCapabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "wifi"
        activeCapabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "cellular"
        else -> "none"
    }
    val activeVpnOverWifi =
        activeTransport == "vpn" &&
            activeCapabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    val activeVpnOverCellular =
        activeTransport == "vpn" &&
            activeCapabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
    val networkSummary = manager.allNetworks
        .mapNotNull { network ->
            manager.getNetworkCapabilities(network)?.let { capabilities ->
                val transports = buildList {
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add("Wi-Fi")
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add("cellular")
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add("VPN")
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add("Ethernet")
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) add("Bluetooth")
                }.ifEmpty { listOf("other") }.joinToString("+")
                val internet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                "${network.networkHandle}: $transports, internet=$internet, validated=$validated"
            }
        }
        .take(12)
        .joinToString("\n")
        .ifBlank { "No network capabilities reported" }
    val vpnActive = manager.allNetworks.any { network ->
        manager.getNetworkCapabilities(network)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    return PhoneNetworkState(
        wifiAvailable = wifi,
        cellularAvailable = cellular,
        activeTransport = activeTransport,
        activeVpnOverWifi = activeVpnOverWifi,
        activeVpnOverCellular = activeVpnOverCellular,
        vpnActive = vpnActive,
        networkSummary = networkSummary,
    )
}
