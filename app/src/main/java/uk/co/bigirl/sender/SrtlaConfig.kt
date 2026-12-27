package uk.co.bigirl.sender

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal fun selectSrtlaUplinkAddress(addresses: List<InetAddress>, receiverHost: String): String? =
    addresses.asSequence()
        .filterNot {
            it.isAnyLocalAddress || it.isLoopbackAddress ||
                it.isLinkLocalAddress || it.isMulticastAddress
        }
        .filter { ':' !in receiverHost || it is Inet6Address }
        .sortedByDescending { it is Inet4Address }
        .firstOrNull()
        ?.hostAddress
        ?.substringBefore('%')

internal data class SrtlaConfig(
    val host: String,
    val port: Int,
    val streamId: String,
    val latencyMs: Int? = null,
) {
    init {
        require(latencyMs == null || latencyMs in 120..5000)
    }

    fun localSrtEndpoint(localPort: Int): String {
        require(localPort in 1..65535)
        val encoded = URLEncoder.encode(streamId, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
            .replace("%21", "!")
            .replace("%27", "'")
            .replace("%28", "(")
            .replace("%29", ")")
            .replace("%7E", "~")
        val latency = latencyMs?.let { "&latency=$it" }.orEmpty()
        return "srt://127.0.0.1:$localPort?streamid=$encoded$latency"
    }

    companion object {
        fun parseEndpoint(endpoint: String): SrtlaConfig? =
            runCatching {
                val uri = URI(endpoint.trim())
                if (!uri.scheme.equals("srtla", ignoreCase = true)) return null
                val host = uri.host?.removeSurrounding("[", "]")
                    ?.takeIf(String::isNotBlank)
                    ?: return null
                val port = uri.port.takeIf { it in 1..65535 } ?: return null
                if (uri.rawUserInfo != null || uri.rawFragment != null || !uri.rawPath.isNullOrEmpty()) {
                    return null
                }
                val parameters = uri.rawQuery?.split('&') ?: return null
                if (parameters.any { !it.startsWith("streamid=") && !it.startsWith("latency=") }) return null
                val streamId = parameters.filter { it.startsWith("streamid=") }
                    .singleOrNull()?.substringAfter('=')
                    ?.let { URLDecoder.decode(it.replace("+", "%2B"), StandardCharsets.UTF_8.name()) }
                    ?.takeIf { it.isNotBlank() && it.length <= 512 && it.none(Char::isISOControl) }
                    ?: return null
                val latencyParameters = parameters.filter { it.startsWith("latency=") }
                if (latencyParameters.size > 1) return null
                val latencyMs = latencyParameters.singleOrNull()?.let {
                    it.substringAfter('=').toIntOrNull()?.takeIf { value -> value in 120..5000 }
                        ?: return null
                }
                SrtlaConfig(host, port, streamId, latencyMs)
            }.getOrNull()
    }
}
