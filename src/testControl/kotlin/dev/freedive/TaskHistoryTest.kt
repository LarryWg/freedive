package dev.freedive

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskHistoryTest {
    private val folder = Files.createTempDirectory("history").toFile()
    private val file = File(folder, "task_history")
    private val store = TaskHistoryStore(file)

    private fun record(goal: String, outcome: TaskOutcome = TaskOutcome.DONE, steps: List<String> = listOf("Tap “Alarm”")) =
        TaskRecord(goal, 1_700_000_000_000, 4_200, outcome, null, "Example · model-1", steps.size, steps)

    @After fun clean() {
        folder.deleteRecursively()
    }

    @Test fun keepsNewestFirstAndDropsTheOldestPastTheCap() {
        repeat(55) { store.add(record("Set alarm $it")) }
        val saved = store.load()
        assertEquals(50, saved.size)
        assertEquals("Set alarm 54", saved.first().goal)
        assertEquals("Set alarm 5", saved.last().goal)
    }

    @Test fun roundTripsSeparatorsAndOtherLanguages() {
        val goal = "Open \"Clock\"\tthen, set 7:00 · 打开时钟\nnow 100%"
        val steps = listOf("Tap “7:00, AM”", "Search Maps", "")
        store.add(record(goal, TaskOutcome.FAILED, steps).copy(reason = "agent_focus"))
        val saved = store.load().single()
        assertEquals(goal, saved.goal)
        assertEquals(steps, saved.steps)
        assertEquals(TaskOutcome.FAILED, saved.outcome)
        assertEquals("agent_focus", saved.reason)
        assertEquals(4_200, saved.duration)
    }

    @Test fun clearRemovesTheFile() {
        store.add(record("Open Clock"))
        store.clear()
        assertFalse(file.exists())
        assertTrue(store.load().isEmpty())
    }

    @Test fun skipsMalformedLinesAndUnknownFiles() {
        store.add(record("Open Clock"))
        store.add(record("Open Maps"))
        val (header, maps, clock) = file.readLines()
        file.writeText(listOf(header, maps.replace("\tDONE\t", "\tMAYBE\t"), "not a record", "\t".repeat(7),
            clock.replace("1700000000000", "soon"), clock.replaceFirst("Open+Clock", "")).joinToString("\n"))
        assertTrue(store.load().isEmpty())
        store.add(record("Open Files"))
        assertEquals(listOf("Open Files"), store.load().map { it.goal })
        file.writeText("2\n" + file.readLines().drop(1).joinToString("\n"))
        assertTrue(store.load().isEmpty())
        file.writeBytes(byteArrayOf(0, -1, 10, 1))
        assertTrue(store.load().isEmpty())
    }

    @Test fun recordKeepsOnlyApprovedStepsFromTheJournal() {
        val journal = AgentJournal()
        journal.step("Tap “Messages”")
        journal.observed("Tap “Messages”", "Sam Example, Meet at 6:40")
        journal.step("Entered text in a field")
        journal.observed("Enter “example secret 4417” in Message", "text verified")
        journal.accepted("Tap “Send”")
        journal.step("Answered")
        val saved = journal.record("  Text Sam that I’m late  ", 1, 900, TaskOutcome.ANSWERED, "agent_focus", "Example")
        assertEquals("Text Sam that I’m late", saved.goal)
        assertEquals(listOf("Tap “Messages”", "Entered text in a field", "Answered"), saved.steps)
        assertEquals(3, saved.stepCount)
        store.add(saved)
        val text = file.readText()
        for (secret in listOf("4417", "secret", "Meet", "Sam+Example", "verified", "Send")) {
            assertFalse(secret, text.contains(secret))
        }
    }

    @Test fun recordCapsLengthsAndRejectsUnexpectedReasons() {
        val journal = AgentJournal()
        repeat(45) { journal.step("Tap “Row $it ${"x".repeat(200)}”") }
        val saved = journal.record("g".repeat(900), 1, -5, TaskOutcome.FAILED, "../agent focus", "m".repeat(300))
        assertEquals(512, saved.goal.length)
        assertEquals(0, saved.duration)
        assertEquals(45, saved.stepCount)
        assertEquals(40, saved.steps.size)
        assertTrue(saved.steps.all { it.length == 120 })
        assertEquals(120, saved.model.length)
        assertNull(saved.reason)
    }
}
