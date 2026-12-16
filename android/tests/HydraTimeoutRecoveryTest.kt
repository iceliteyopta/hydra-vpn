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

    recovery.profileChanged(emptyMap(), setOf("primary", "second"), setOf("direct"))
    val direct = "connection: open connection using outbound/direct[direct]: i/o timeout"
    val dns = "dns: exchange failed for example.ru. IN A: context deadline exceeded"
    repeat(10) {
        check(recovery.record("dns: lookup failed for invalid.test: NXDOMAIN", 230_000) == null)
        check(recovery.record("untrusted [direct]: i/o timeout", 230_000) == null)
    }
    repeat(2) { check(recovery.record(dns, 230_000) == null) }
    repeat(4) {
        check(recovery.record(direct, 230_000) == null)
        check(recovery.record(error, 230_000) == null)
    }
    check(recovery.record(dns, 230_100)?.kind == HydraTimeoutRecovery.Kind.DNS)
    check(recovery.record(direct, 230_100)?.kind == HydraTimeoutRecovery.Kind.DIRECT)
    val tunnel = checkNotNull(recovery.record(error, 230_100))
    check(tunnel.kind == HydraTimeoutRecovery.Kind.TUNNEL && tunnel.tag == "primary")
    repeat(8) {
        check(recovery.record(direct, 230_110) == null)
        check(recovery.record(dns, 230_110) == null)
    }
    val second = "outbound/vless[second]: i/o timeout"
    repeat(4) { check(recovery.record(second, 230_200) == null) }
    check(recovery.record(second, 230_300)?.tag == "second")
    recovery.underlayChanged(false, 231_000)
    check(!recovery.isCurrent(tunnel))
    println("Verified independent direct, tunnel, relay and DNS recovery thresholds and network changes")
}
