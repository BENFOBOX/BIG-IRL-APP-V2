package uk.co.bigirl.sender

internal fun remoteTestTransport(mode: String): TransportMode? = when (mode) {
    "rist_private", "rist_public" -> TransportMode.RIST
    "rist_wifi" -> TransportMode.RIST_WIFI
    "rist_multipath" -> TransportMode.RIST_MULTIPATH
    "srtla_wifi" -> TransportMode.SRTLA_WIFI
    "srtla_sim" -> TransportMode.SRTLA_SIM
    "srtla_multipath" -> TransportMode.SRTLA
    "srt_public" -> TransportMode.SINGLE_SRT
    "srt_bonded" -> TransportMode.BONDED_SRT
    else -> null
}

internal fun remoteTestEndpoint(
    mode: String,
    ristRttDropMs: Int? = null,
    srtlaLatencyMs: Int? = null,
    destination: String? = null,
): String? {
    if (ristRttDropMs != null && (mode != "rist_multipath" || ristRttDropMs !in 200..5000)) return null
    if (srtlaLatencyMs != null && (!mode.startsWith("srtla_") || srtlaLatencyMs !in 120..5000)) return null
    if (destination != null) {
        val transport = remoteTestTransport(mode) ?: return null
        if (destination.isBlank() || destination.length > 1024 ||
            destination.any { it.isWhitespace() } || ristRttDropMs != null || srtlaLatencyMs != null ||
            !validTransportEndpoint(transport, destination)
        ) return null
        return destination
    }
    return when (mode) {
        "rist_private" -> "rist://100.68.249.56:11000"
        "rist_public" -> TransportMode.RIST.defaultEndpoint
        "rist_wifi" -> TransportMode.RIST_WIFI.defaultEndpoint
        "rist_multipath" -> TransportMode.RIST_MULTIPATH.defaultEndpoint +
            (ristRttDropMs?.let { "?rtt-drop=$it" } ?: "")
        "srtla_wifi", "srtla_sim", "srtla_multipath" -> {
            val host = TransportMode.RIST_MULTIPATH.defaultEndpoint
                .removePrefix("rist://").substringBeforeLast(':')
            "srtla://$host:10012?streamid=live" +
                (srtlaLatencyMs?.let { "&latency=$it" } ?: "")
        }
        "srt_public" -> TransportMode.SINGLE_SRT.defaultEndpoint
        "srt_bonded" -> null
        else -> null
    }
}
