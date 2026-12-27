package uk.co.bigirl.sender

internal fun remoteTestTransport(mode: String): TransportMode? = when (mode) {
    "rist_private", "rist_public" -> TransportMode.RIST
    "rist_wifi" -> TransportMode.RIST_WIFI
    "rist_multipath" -> TransportMode.RIST_MULTIPATH
    "srtla_wifi" -> TransportMode.SRTLA_WIFI
    "srtla_sim" -> TransportMode.SRTLA_SIM
    "srtla_multipath" -> TransportMode.SRTLA
    "srt_public" -> TransportMode.SINGLE_SRT
    else -> null
}

internal fun remoteTestEndpoint(mode: String): String = when (mode) {
    "rist_private" -> "rist://100.68.249.56:11000"
    "rist_public" -> TransportMode.RIST.defaultEndpoint
    "rist_wifi" -> TransportMode.RIST_WIFI.defaultEndpoint
    "rist_multipath" -> TransportMode.RIST_MULTIPATH.defaultEndpoint
    "srtla_wifi", "srtla_sim", "srtla_multipath" -> {
        val host = TransportMode.RIST_MULTIPATH.defaultEndpoint
            .removePrefix("rist://").substringBeforeLast(':')
        "srtla://$host:10012?streamid=live"
    }
    "srt_public" -> TransportMode.SINGLE_SRT.defaultEndpoint
    else -> ""
}
