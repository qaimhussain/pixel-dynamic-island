package com.example.dynamicisland

enum class PriorityKind(val rank: Int) {
    INCOMING_CALL(0),
    TIMER_URGENT(1),
    ONGOING_CALL(2),
    TEMP_EVENT(3),
    TIMER_OR_STOPWATCH(4),
    MUSIC(5),
    TORCH_ON(6),
    PREVIEW(7),
}

data class PriorityEntry(
    val id: String,
    val kind: PriorityKind,
    val expiresAtMs: Long? = null,
)

data class PrioritySnapshot(
    val entries: List<PriorityEntry>,
    val expandedEntryId: String? = null,
    val nowMs: Long = 0L,
)

data class IslandDisplay(
    val main: PriorityEntry? = null,
)

/**
 * Pure Kotlin priority resolver with zero Android dependencies.
 *
 * Priority: incoming call > timer finished or under 10s > ongoing call >
 * temporary events (2-4s: torch toggle, ringer, charger) > timer/stopwatch > music > torch on > preview.
 *
 * Always selects at most ONE winning pill ([main]). Lower-priority active entries
 * remain tracked in the snapshot and appear when the higher-priority state clears.
 */
fun resolveIslandDisplay(snapshot: PrioritySnapshot): IslandDisplay {
    val active = snapshot.entries
        .filter { entry -> entry.expiresAtMs == null || entry.expiresAtMs > snapshot.nowMs }
        .sortedBy { it.kind.rank }

    if (active.isEmpty()) {
        return IslandDisplay()
    }

    val expandedId = snapshot.expandedEntryId
    if (expandedId != null) {
        val currentExpanded = active.firstOrNull { it.id == expandedId }
        val topInterrupt = active.firstOrNull {
            it.kind == PriorityKind.INCOMING_CALL || it.kind == PriorityKind.TIMER_URGENT
        }
        val shouldKeepExpanded = currentExpanded != null &&
            (topInterrupt == null || topInterrupt.id == currentExpanded.id)

        if (shouldKeepExpanded) {
            return IslandDisplay(main = currentExpanded)
        }
    }

    return IslandDisplay(main = active.firstOrNull())
}
