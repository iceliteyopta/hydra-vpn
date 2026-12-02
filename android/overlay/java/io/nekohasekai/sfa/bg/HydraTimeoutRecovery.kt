package io.nekohasekai.sfa.bg

/** Counts failures on the same underlay and profile. Times use the monotonic Android clock. */
internal class HydraTimeoutRecovery {
    data class Action(val group: String?, val generation: Long)

    private var generation = 0L
    private var online = false
    private var eligibleFrom = 0L
    private var owners: Map<String, String> = emptyMap()
    private var tags: Set<String> = emptySet()
    private val timeouts = mutableMapOf<String, java.util.ArrayDeque<Long>>()
    private val nextGroupCheck = mutableMapOf<String, Long>()
    private var nextReset = 0L

    @Synchronized
    fun underlayChanged(available: Boolean, now: Long) {
        online = available
        // Old sockets can report a burst of timeouts while the replacement path is being validated.
        eligibleFrom = now + 20_000
        clearFailures()
    }

    @Synchronized
    fun profileChanged(relayOwners: Map<String, String>, tunnelTags: Set<String>) {
        owners = relayOwners
        tags = tunnelTags
        clearFailures()
    }

    private fun clearFailures() {
        generation++
        timeouts.clear()
        nextGroupCheck.clear()
        nextReset = 0L
    }

    @Synchronized
    fun isCurrent(action: Action) = online && action.generation == generation

    @Synchronized
    fun record(line: String, now: Long): Action? {
        if (!online || now < eligibleFrom) return null
        if (!line.contains("i/o timeout") && !line.contains("timed out") &&
            !line.contains("context deadline exceeded") && !line.contains("timeout: no recent network activity")) return null
        val group = owners.entries.firstOrNull { line.contains("[${it.key}]") }?.value
        val tag = group ?: tags.firstOrNull { line.contains("[$it]") } ?: return null
        val nextCheck = if (group == null) nextReset else nextGroupCheck[group] ?: 0L
        if (now < nextCheck) return null
        val times = timeouts.getOrPut(tag) { java.util.ArrayDeque() }
        while (times.isNotEmpty() && now - times.first > 60_000) times.removeFirst()
        times.addLast(now)
        if (times.size < 5) return null
        times.clear()
        if (group == null) nextReset = now + 180_000 else nextGroupCheck[group] = now + 30_000
        return Action(group, generation)
    }
}
