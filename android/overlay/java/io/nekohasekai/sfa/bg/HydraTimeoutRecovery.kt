package io.nekohasekai.sfa.bg

/** Failure windows and backoff belong to one path, profile and Android network. */
internal class HydraTimeoutRecovery {
    enum class Kind { DNS, RELAY, DIRECT, TUNNEL }
    data class Action(val kind: Kind, val tag: String, val generation: Long) {
        val group get() = tag.takeIf { kind == Kind.RELAY }
    }

    private var generation = 0L
    private var online = false
    private var eligibleFrom = 0L
    private var owners: Map<String, String> = emptyMap()
    private var tags: Set<String> = emptySet()
    private var direct: Set<String> = emptySet()
    private val timeouts = mutableMapOf<Action, java.util.ArrayDeque<Long>>()
    private val nextCheck = mutableMapOf<Action, Long>()

    @Synchronized
    fun underlayChanged(available: Boolean, now: Long) {
        online = available
        // Ignore timeouts from sockets belonging to the previous Android network.
        eligibleFrom = now + 20_000
        clearFailures()
    }

    @Synchronized
    fun profileChanged(relayOwners: Map<String, String>, tunnelTags: Set<String>, directTags: Set<String> = emptySet()) {
        owners = relayOwners
        tags = tunnelTags
        direct = directTags
        clearFailures()
    }

    private fun clearFailures() {
        generation++
        timeouts.clear()
        nextCheck.clear()
    }

    @Synchronized
    fun isCurrent(action: Action) = online && action.generation == generation

    @Synchronized
    fun record(line: String, now: Long): Action? {
        if (!online || now < eligibleFrom) return null
        val dns = "exchange failed for " in line || "lookup failed for " in line || "dns:" in line
        val timeout = "i/o timeout" in line || "timed out" in line || "context deadline exceeded" in line ||
            "timeout: no recent network activity" in line || "ETIMEDOUT" in line
        if (!timeout && !(dns && ("SERVFAIL" in line || "connection reset" in line || "server misbehaving" in line))) return null
        val action = if (dns) Action(Kind.DNS, "", generation) else {
            // Accept tags only from an outbound log prefix, not arbitrary bracketed text.
            val tag = outbound.find(line)?.groupValues?.get(1) ?: return null
            val group = owners[tag]
            when {
                group != null -> Action(Kind.RELAY, group, generation)
                tag in direct -> Action(Kind.DIRECT, tag, generation)
                tag in tags -> Action(Kind.TUNNEL, tag, generation)
                else -> return null
            }
        }
        if (now < (nextCheck[action] ?: 0L)) return null
        val times = timeouts.getOrPut(action) { java.util.ArrayDeque() }
        while (times.isNotEmpty() && now - times.first > 60_000) times.removeFirst()
        times.addLast(now)
        if (times.size < (if (action.kind == Kind.DNS) 3 else 5)) return null
        times.clear()
        nextCheck[action] = now + when (action.kind) {
            Kind.RELAY -> 30_000L
            Kind.DNS -> 60_000L
            else -> 180_000L
        }
        return action
    }

    private companion object {
        val outbound = Regex("""(?:outbound|endpoint)/[^\s\[]+\[([^\]]+)]""")
    }
}
