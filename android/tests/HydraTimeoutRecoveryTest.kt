package io.nekohasekai.sfa.bg

fun main() {
    val recovery = HydraTimeoutRecovery()
    val error = "outbound/hysteria2[primary]: i/o timeout"
    val relay = "outbound/hysteria2[backup]: context deadline exceeded"
    recovery.profileChanged(mapOf("backup" to "wifi"), setOf("primary"))
    recovery.underlayChanged(true, 0)
    repeat(4) { check(recovery.record(error, 30_000) == null) }
    recovery.underlayChanged(false, 31_000)
    repeat(8) { check(recovery.record(error, 100_000) == null) }
    recovery.underlayChanged(true, 101_000)
    repeat(8) { check(recovery.record(error, 120_999) == null) }
    repeat(4) { check(recovery.record(error, 121_000) == null) }
    val reset = checkNotNull(recovery.record(error, 121_000))
    check(reset.group == null && recovery.isCurrent(reset))
    repeat(8) { check(recovery.record(error, 121_001) == null) }
    repeat(4) { check(recovery.record(relay, 121_001) == null) }
    val probe = checkNotNull(recovery.record(relay, 121_002))
    check(probe.group == "wifi" && recovery.isCurrent(probe))
    // Android can replace a default network without first announcing a gap.
    recovery.underlayChanged(true, 122_000)
    check(!recovery.isCurrent(reset) && !recovery.isCurrent(probe))
    repeat(5) { check(recovery.record(relay, 141_000) == null) }
    repeat(4) { check(recovery.record(relay, 142_000) == null) }
    val current = checkNotNull(recovery.record(relay, 142_010))
    recovery.profileChanged(emptyMap(), emptySet())
    check(!recovery.isCurrent(current))
    repeat(8) { check(recovery.record(error, 220_000) == null) }
}
