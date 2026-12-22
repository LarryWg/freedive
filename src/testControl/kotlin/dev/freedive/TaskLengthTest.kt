package dev.freedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskLengthTest {
    @Test fun shortIsTheDefaultAndKeepsTheOriginalLimits() {
        assertEquals(AgentLimits(turns = 20, runMs = 240_000L, reviewMs = 25_000L), TaskLength.SHORT.limits)
        assertEquals(TaskLength.SHORT, TaskLength.saved(null))
        assertEquals(TaskLength.SHORT, TaskLength.saved("FOREVER"))
        assertEquals(TaskLength.SHORT, TaskLength.saved("long"))
        assertEquals(TaskLength.LONG, TaskLength.saved("LONG"))
        assertEquals(TaskLength.EXTENDED, TaskLength.saved("EXTENDED"))
    }

    @Test fun eachPresetChoosesItsOwnReviewExpiry() {
        assertEquals(listOf(25_000L, 60_000L, 120_000L), TaskLength.entries.map { it.limits.reviewMs })
        assertEquals(listOf(240_000L, 480_000L, 900_000L), TaskLength.entries.map { it.limits.runMs })
    }

    @Test fun journalStopsAtEachPresetTurnCount() {
        for (length in TaskLength.entries) {
            val journal = AgentJournal(turnLimit = length.limits.turns)
            repeat(length.limits.turns) { assertTrue(journal.nextTurn()) }
            assertFalse(journal.nextTurn())
            assertFalse(journal.nextTurn())
            assertEquals(length.limits.turns, journal.turns)
        }
        assertEquals(listOf(20, 40, 60), TaskLength.entries.map { it.limits.turns })
    }

    @Test fun waitsAndRetriesStayFixedForLongerPresets() {
        val journal = AgentJournal(turnLimit = TaskLength.EXTENDED.limits.turns)
        repeat(3) { assertTrue(journal.begin(null, AgentAction.Wait)) }
        assertFalse(journal.begin(null, AgentAction.Wait))
        assertTrue(journal.retry("No change"))
        assertTrue(journal.retry("Stale"))
        assertFalse(journal.retry("Still stuck"))
    }
}
