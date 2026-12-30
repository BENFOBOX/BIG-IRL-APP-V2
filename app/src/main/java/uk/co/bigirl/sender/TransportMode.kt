package uk.co.bigirl.sender

internal fun validTransportEndpoint(mode: TransportMode, endpoint: String): Boolean {
    val parsed = runCatching { java.net.URI(endpoint) }.getOrNull()
    return when {
        mode == TransportMode.SINGLE_SRT ->
            parsed?.scheme.equals(mode.scheme, ignoreCase = true) &&
                !parsed?.host.isNullOrBlank() &&
                (parsed?.port ?: -1) in 1..65535 &&
                !parsed?.path.isNullOrBlank() && parsed?.path != "/"
        mode.isRist ->
            parsed?.scheme.equals(mode.scheme, ignoreCase = true) &&
                !parsed?.host.isNullOrBlank() &&
                (parsed?.port ?: -1) in 1..65535
        mode == TransportMode.BONDED_SRT -> BondingConfig.parseEndpoint(endpoint) != null
        mode.isSrtla -> SrtlaConfig.parseEndpoint(endpoint) != null
        else -> false
    }
}

enum class NetworkPathSelection(
    val usesWifi: Boolean,
    val usesCellular: Boolean,
) {
    WIFI_ONLY(usesWifi = true, usesCellular = false),
    SIM_ONLY(usesWifi = false, usesCellular = true),
    WIFI_AND_SIM(usesWifi = true, usesCellular = true);

    val maxPaths: Int
        get() = if (usesWifi && usesCellular) 2 else 1
}

internal fun selectedPathOverlayLabel(
    selection: NetworkPathSelection?,
    wantsStreaming: Boolean,
    wifi: Boolean,
): String? {
    if (!wantsStreaming || selection == null) return null
    val selected = if (wifi) selection.usesWifi else selection.usesCellular
    return if (selected) "selected" else "not selected"
}

internal fun idlePathOverlayLabel(wantsStreaming: Boolean, available: Boolean): String? =
    if (wantsStreaming) null else if (available) "standby" else "unavailable"

internal fun ignoreRepeatedRistAvailability(
    mode: TransportMode,
    previousHandle: Long?,
    availableHandle: Long,
    transportStarted: Boolean,
    reconnecting: Boolean,
): Boolean =
    mode == TransportMode.RIST_MULTIPATH &&
        previousHandle == availableHandle &&
        transportStarted &&
        !reconnecting

/** True when a path loss or return can be applied without restarting the stream. */
internal fun canUpdateRistPathInPlace(
    mode: TransportMode,
    transportStarted: Boolean,
    reconnecting: Boolean,
    networkHandle: Long?,
    otherNetworkHandle: Long?,
): Boolean =
    mode == TransportMode.RIST_MULTIPATH &&
        transportStarted &&
        !reconnecting &&
        (networkHandle != null || otherNetworkHandle != null)

internal fun shouldUseActiveDefaultNetwork(
    selectedNetworkHandles: Pair<Long?, Long?>,
    activeNetworkHandle: Long?,
    activeNetworkIsVpnOverCellular: Boolean = false,
): Boolean {
    val selectedHandles = listOfNotNull(
        selectedNetworkHandles.first,
        selectedNetworkHandles.second,
    )
    val selectedHandle = selectedHandles.singleOrNull()
    if (selectedHandle == null || selectedHandle == 0L) return false
    return selectedHandle == activeNetworkHandle ||
        (selectedNetworkHandles.first == null &&
            selectedNetworkHandles.second != null &&
            activeNetworkIsVpnOverCellular)
}

private const val SRTLA_DEFAULT_ENDPOINT =
    "srtla://[2a0e:cb01:e9:cf00:4ab0:2dff:fe2f:610e]:10012?streamid=live"

enum class TransportMode(
    val label: String,
    val scheme: String,
    val defaultEndpoint: String,
    val destinationLabel: String,
    val destinationHelp: String,
    val networkPaths: NetworkPathSelection? = null,
) {
    SINGLE_SRT(
        label = "SRT | Single connection (current network)",
        scheme = "srt",
        defaultEndpoint = "srt://[2a0e:cb01:e9:cf00:4ab0:2dff:fe2f:610e]:10020/live",
        destinationLabel = "SRT destination",
        destinationHelp = "Use the public receiver address; the private 192.168.1.27 address only works on the home network.",
    ),
    BONDED_SRT(
        label = "SRT redundancy | Wi-Fi + SIM (duplicate packets)",
        scheme = "srt-bond",
        defaultEndpoint = BondingConfig().endpoint,
        destinationLabel = "Bonded SRT destinations",
        destinationHelp = "Broadcasts duplicate packets to the Wi-Fi and SIM SRT group members; this adds redundancy, not bandwidth.",
        networkPaths = NetworkPathSelection.WIFI_AND_SIM,
    ),
    SRTLA_WIFI(
        label = "SRTLA | Wi-Fi only",
        scheme = "srtla",
        defaultEndpoint = SRTLA_DEFAULT_ENDPOINT,
        destinationLabel = "SRTLA receiver",
        destinationHelp = "Tests SRTLA using only the Wi-Fi network; requires the SRTLA receiver on the Nano.",
        networkPaths = NetworkPathSelection.WIFI_ONLY,
    ),
    SRTLA_SIM(
        label = "SRTLA | SIM only",
        scheme = "srtla",
        defaultEndpoint = SRTLA_DEFAULT_ENDPOINT,
        destinationLabel = "SRTLA receiver",
        destinationHelp = "Tests SRTLA using only the SIM network; requires the SRTLA receiver on the Nano.",
        networkPaths = NetworkPathSelection.SIM_ONLY,
    ),
    SRTLA(
        label = "SRTLA | Wi-Fi + SIM",
        scheme = "srtla",
        defaultEndpoint = SRTLA_DEFAULT_ENDPOINT,
        destinationLabel = "SRTLA receiver",
        destinationHelp = "Tests SRTLA using Wi-Fi and SIM when available; requires the SRTLA receiver on the Nano.",
        networkPaths = NetworkPathSelection.WIFI_AND_SIM,
    ),
    RIST_WIFI(
        label = "RIST Main | Wi-Fi only",
        scheme = "rist",
        defaultEndpoint = "rist://[2a0e:cb01:e9:cf00:4ab0:2dff:fe2f:610e]:11000",
        destinationLabel = "RIST destination",
        destinationHelp = "Tests RIST Main using only Wi-Fi; StreamBox RIST listens on UDP 11000.",
        networkPaths = NetworkPathSelection.WIFI_ONLY,
    ),
    RIST(
        label = "RIST Main | SIM only",
        scheme = "rist",
        defaultEndpoint = "rist://[2a0e:cb01:e9:cf00:4ab0:2dff:fe2f:610e]:11000",
        destinationLabel = "RIST destination",
        destinationHelp = "Tests RIST Main using only SIM; StreamBox RIST listens on UDP 11000.",
        networkPaths = NetworkPathSelection.SIM_ONLY,
    ),
    RIST_MULTIPATH(
        label = "RIST Main | Wi-Fi + SIM (multipath)",
        scheme = "rist",
        defaultEndpoint = "rist://[2a0e:cb01:e9:cf00:4ab0:2dff:fe2f:610e]:11000",
        destinationLabel = "RIST multipath destination",
        destinationHelp = "Use a public address reachable on both paths; Tailscale-only IPs cannot verify Wi-Fi + SIM bonding.",
        networkPaths = NetworkPathSelection.WIFI_AND_SIM,
    );

    val isSrtla: Boolean
        get() = scheme == "srtla"

    val isRist: Boolean
        get() = scheme == "rist"

    val usesWifiPath: Boolean
        get() = networkPaths?.usesWifi == true

    val usesCellularPath: Boolean
        get() = networkPaths?.usesCellular == true
}
