package com.example.dynamicisland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IslandPriorityManagerTest {

    @Test
    fun emptySnapshotProducesEmptyDisplay() {
        val result = resolveIslandDisplay(PrioritySnapshot(entries = emptyList(), nowMs = 1_000L))
        assertNull(result.main)
    }

    @Test
    fun priorityOrderMatchesSpecAndSelectsSingleWinner() {
        val entries = listOf(
            PriorityEntry("torch", PriorityKind.TORCH_ON),
            PriorityEntry("music", PriorityKind.MUSIC),
            PriorityEntry("timer", PriorityKind.TIMER_OR_STOPWATCH),
            PriorityEntry("temp", PriorityKind.TEMP_EVENT, expiresAtMs = 5_000L),
            PriorityEntry("urgentTimer", PriorityKind.TIMER_URGENT),
            PriorityEntry("call", PriorityKind.INCOMING_CALL),
        )
        val result = resolveIslandDisplay(PrioritySnapshot(entries = entries, nowMs = 1_000L))
        assertEquals("call", result.main?.id)
    }

    @Test
    fun timerBeatsMusicWhileMusicWaitsHidden() {
        val entries = listOf(
            PriorityEntry("music", PriorityKind.MUSIC),
            PriorityEntry("timer", PriorityKind.TIMER_OR_STOPWATCH),
        )
        val result = resolveIslandDisplay(PrioritySnapshot(entries = entries, nowMs = 1_000L))
        assertEquals("timer", result.main?.id)
    }

    @Test
    fun lowerPriorityStatesWaitHiddenAndPromoteInOrder() {
        val entries = listOf(
            PriorityEntry("music", PriorityKind.MUSIC),
            PriorityEntry("timer", PriorityKind.TIMER_OR_STOPWATCH),
            PriorityEntry("torch", PriorityKind.TORCH_ON),
        )
        assertEquals("timer", resolveIslandDisplay(PrioritySnapshot(entries, nowMs = 1_000L)).main?.id)

        val afterTimer = entries.filterNot { it.id == "timer" }
        assertEquals("music", resolveIslandDisplay(PrioritySnapshot(afterTimer, nowMs = 1_000L)).main?.id)

        val afterMusic = afterTimer.filterNot { it.id == "music" }
        assertEquals("torch", resolveIslandDisplay(PrioritySnapshot(afterMusic, nowMs = 1_000L)).main?.id)
    }

    @Test
    fun expiredTemporaryEventIsDroppedNeverReplayed() {
        val entries = listOf(
            PriorityEntry("music", PriorityKind.MUSIC),
            PriorityEntry("temp", PriorityKind.TEMP_EVENT, expiresAtMs = 2_000L),
        )
        val result = resolveIslandDisplay(PrioritySnapshot(entries = entries, nowMs = 2_000L))
        assertEquals("music", result.main?.id)
    }

    @Test
    fun expandedMusicIsNotReplacedByTempEventOrNormalTimer() {
        val entries = listOf(
            PriorityEntry("music", PriorityKind.MUSIC),
            PriorityEntry("temp", PriorityKind.TEMP_EVENT, expiresAtMs = 5_000L),
            PriorityEntry("timer", PriorityKind.TIMER_OR_STOPWATCH),
        )
        val result = resolveIslandDisplay(
            PrioritySnapshot(entries = entries, expandedEntryId = "music", nowMs = 1_000L)
        )
        assertEquals("music", result.main?.id)
    }

    @Test
    fun expandedMusicIsReplacedByIncomingCall() {
        val entries = listOf(
            PriorityEntry("music", PriorityKind.MUSIC),
            PriorityEntry("call", PriorityKind.INCOMING_CALL),
        )
        val result = resolveIslandDisplay(
            PrioritySnapshot(entries = entries, expandedEntryId = "music", nowMs = 1_000L)
        )
        assertEquals("call", result.main?.id)
    }

    @Test
    fun expandedMusicIsReplacedByUrgentTimer() {
        val entries = listOf(
            PriorityEntry("music", PriorityKind.MUSIC),
            PriorityEntry("urgentTimer", PriorityKind.TIMER_URGENT),
        )
        val result = resolveIslandDisplay(
            PrioritySnapshot(entries = entries, expandedEntryId = "music", nowMs = 1_000L)
        )
        assertEquals("urgentTimer", result.main?.id)
    }

    @Test
    fun tempEventBeatsOngoingTimerAndMusicWhenNotExpanded() {
        val entries = listOf(
            PriorityEntry("music", PriorityKind.MUSIC),
            PriorityEntry("timer", PriorityKind.TIMER_OR_STOPWATCH),
            PriorityEntry("charger", PriorityKind.TEMP_EVENT, expiresAtMs = 4_000L),
        )
        val result = resolveIslandDisplay(PrioritySnapshot(entries = entries, nowMs = 1_000L))
        assertEquals("charger", result.main?.id)
    }

    @Test
    fun torchOnIsLowestOngoingPriority() {
        val entries = listOf(
            PriorityEntry("torch", PriorityKind.TORCH_ON),
            PriorityEntry("music", PriorityKind.MUSIC),
        )
        val result = resolveIslandDisplay(PrioritySnapshot(entries = entries, nowMs = 1_000L))
        assertEquals("music", result.main?.id)
    }
}
