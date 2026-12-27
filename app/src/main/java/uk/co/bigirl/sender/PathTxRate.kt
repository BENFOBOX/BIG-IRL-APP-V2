package uk.co.bigirl.sender

data class PathTxRate(val bitrateKbps: Long, val sampledAtMs: Long)

internal fun freshPathTxRate(rate: PathTxRate?, nowMs: Long): Long? =
    rate?.takeIf { nowMs >= it.sampledAtMs && nowMs - it.sampledAtMs <= 3_000 }
        ?.bitrateKbps
