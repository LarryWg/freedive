package dev.freedive

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutineTest {
    private val folder = Files.createTempDirectory("routines").toFile()
    private val file = File(folder, "routines")
    private val store = RoutineStore(file)
    private val clock = "dev.example.clock"
    private val open = RoutineStep(RoutineKind.OPEN, "Example Clock", clock)
    private val alarm = RoutineStep(RoutineKind.TAP, "Alarm", clock)

    @After fun clean() {
        folder.deleteRecursively()
    }

    private fun record(vararg moves: RoutineStep?, outcome: TaskOutcome = TaskOutcome.DONE, goal: String = "Open the Alarm tab in Example Clock") =
        TaskRecord(goal, 1_700_000_000_000, 4_200, outcome, null, "Example · model-1", moves.size,
            moves.map { it?.let { "Step" } ?: "Entered text in a field" }, moves.toList())

    private fun row(label: String, key: Int, clickable: Boolean = true) = ControlTarget(
        label, ControlNode("0.$key", key, "View", null, null), 5, 10 + key * 80, 600, 80 + key * 80, clickable = clickable
    )

    private fun screen(vararg targets: ControlTarget, pkg: String = clock, editors: List<Int> = emptyList()) =
        ControlScreen(pkg, 4, targets.toList(), editorSizes = editors).forAgent("Example Clock")

    @Test fun keepsOnlyDirectNavigationSteps() {
        val back = RoutineStep(RoutineKind.BACK, pkg = clock)
        val scroll = RoutineStep(RoutineKind.SCROLL, "DOWN", clock)
        val saved = record(open, alarm, scroll, back, RoutineStep(RoutineKind.HOME)).toRoutine("  Morning   alarm ", 7)!!
        assertEquals("Morning alarm", saved.name)
        assertEquals(5, saved.steps.size)
        assertEquals(alarm, saved.steps[1])
        assertNull(record(open, outcome = TaskOutcome.CHECK).toRoutine("x", 1))
        assertNull(record(open, outcome = TaskOutcome.ANSWERED).toRoutine("x", 1))
        assertEquals("Open the Alarm tab in Example Clock", record(open).toRoutine(" ", 1)?.name)
    }

    @Test fun aTypedApprovedOrTruncatedRunKeepsOnlyTheGoal() {
        for (routine in listOf(
            record(open, null, alarm).toRoutine("Typed", 1),
            record(open).copy(stepCount = 41).toRoutine("Truncated", 2),
            record().copy(stepCount = 1, steps = listOf("Open Example Clock")).toRoutine("Old", 3),
            record(open, RoutineStep(RoutineKind.TAP, "Send", clock)).toRoutine("Risky", 4),
            record(RoutineStep(RoutineKind.TAP, "Call 555 0100 2233", clock)).toRoutine("Number", 5),
            record(RoutineStep(RoutineKind.TAP, "Alarm", "not a package")).toRoutine("Package", 6),
            record(RoutineStep(RoutineKind.SCROLL, "SIDEWAYS", clock)).toRoutine("Scroll", 7)
        )) {
            assertEquals(routine?.name, emptyList<RoutineStep>(), routine?.steps)
            assertEquals("Open the Alarm tab in Example Clock", routine?.goal)
        }
        assertNull(record(open, goal = "Text test@example.test").toRoutine("Mail", 1))
    }

    @Test fun journalRecordsMovesWithoutTypedTextAndHistoryRoundTrips() {
        val journal = AgentJournal()
        journal.step("Open Example Clock", open)
        journal.step("Tap “Alarm”", alarm)
        journal.observed("Tap “Alarm”", "Wake 6:40, Sam Example")
        journal.step("Entered text in a field")
        journal.observed("Enter “example secret 4417” in Label", "text verified")
        journal.step("Tap “Pay”", RoutineStep(RoutineKind.TAP, "Pay", clock))
        val saved = journal.record("Set the alarm label", 1, 900, TaskOutcome.DONE, null, "Example")
        assertEquals(listOf(open, alarm, null, null), saved.moves)
        val history = TaskHistoryStore(File(folder, "task_history"))
        history.add(saved)
        assertEquals(saved, history.load().single())
        assertEquals(emptyList<RoutineStep>(), saved.toRoutine("Label", 1)?.steps)
        store.add(saved.toRoutine("Label", 1)!!)
        store.add(record(open, alarm).toRoutine("Alarm", 2)!!)
        val text = file.readText()
        for (secret in listOf("4417", "secret", "Wake", "Sam", "Pay", "Entered", "Step")) {
            assertFalse(secret, text.contains(secret))
        }
    }

    @Test fun olderHistoryLinesStillLoadWithoutMoves() {
        val history = File(folder, "task_history")
        history.writeText("1\nOpen+Clock\t1\t2\tDONE\t\tExample\t1\tOpen+Clock")
        val old = TaskHistoryStore(history).load().single()
        assertEquals(emptyList<RoutineStep?>(), old.moves)
        history.writeText("1\nOpen+Clock\t1\t2\tDONE\t\tExample\t2\tOpen+Clock,Tap\t-,TAP:Alarm:dev.example.clock")
        assertEquals(listOf(null, alarm), TaskHistoryStore(history).load().single().moves)
    }

    @Test fun storeKeepsTwentyRoutinesAndRoundTripsText() {
        val goal = "Open Example Clock, set 7:00 · 打开时钟 100%"
        val first = Routine(1, "早上 alarm\t", goal, listOf(open, RoutineStep(RoutineKind.TAP, "7:00, AM: Wake", clock)))
        assertTrue(store.add(first))
        assertFalse(store.add(first))
        assertEquals(first, store.load().single())
        repeat(19) { assertTrue(store.add(Routine(it + 2L, "R$it", "Open Example Clock", emptyList()))) }
        assertFalse(store.add(Routine(99, "Extra", "Open Example Clock", emptyList())))
        assertEquals(20, store.load().size)
        assertTrue(store.rename(1, "  Wake   up "))
        assertEquals("Wake up", store.load().single { it.id == 1L }.name)
        assertFalse(store.rename(1, "   "))
        assertFalse(store.rename(500, "Missing"))
        assertTrue(store.delete(1))
        assertFalse(store.delete(1))
        assertEquals(19, store.load().size)
        assertTrue(store.add(Routine(99, "Extra", "Open Example Clock", emptyList())))
        assertEquals(99L, store.load().first().id)
    }

    @Test fun skipsCorruptRoutines() {
        store.add(Routine(1, "Clock", "Open Example Clock", listOf(open)))
        val good = file.readLines()[1]
        file.writeText(listOf("1", good.replace("OPEN:", "TYPE:"), "not a routine", "\t\t\t",
            good.replace("Open+Example+Clock\t", "Read+123+456\t"), good.replaceFirst("1\t", "soon\t"),
            good.replace("dev.example.clock", "..")).joinToString("\n"))
        assertTrue(store.load().isEmpty())
        file.writeText("1\n$good\n$good")
        assertEquals(1, store.load().size)
        file.writeText("2\n$good")
        assertTrue(store.load().isEmpty())
        file.writeBytes(byteArrayOf(0, -1, 10, 1))
        assertTrue(store.load().isEmpty())
    }

    @Test fun aUniqueDirectLabelCanRunLocally() {
        val goal = "Open the Alarm tab in Example Clock"
        val ui = screen(row("Clock", 1), row("Alarm", 2), row("Timer", 3))
        assertEquals(AgentAction.Tap(2), ui.routineAction(alarm, goal))
        val list = row("List", 4, clickable = false).copy(scrollActions = mapOf(ScrollDirection.DOWN to 1))
        val scroll = RoutineStep(RoutineKind.SCROLL, "DOWN", clock)
        assertEquals(AgentAction.Scroll(ScrollDirection.DOWN, 3), screen(row("Clock", 1), row("Alarm", 2), list).routineAction(scroll, goal))
        assertNull(screen(row("Alarm", 1), list, list.copy(node = list.node.copy(path = "0.9"))).routineAction(scroll, goal))
        assertNull(ui.routineAction(open, goal))
    }

    @Test fun everyMismatchReturnsToTheModel() {
        val goal = "Open the Alarm tab in Example Clock"
        val alarmRow = row("Alarm", 2)
        val cases = mapOf(
            "ambiguous" to screen(alarmRow, row("alarm", 3)),
            "plain text twin" to screen(alarmRow, row("Alarm", 3, clickable = false)),
            "missing" to screen(row("Timer", 2)),
            "other app" to screen(alarmRow, pkg = "dev.example.other"),
            "filled editor" to screen(alarmRow, row("Label", 3).copy(editor = true, editable = true), editors = listOf(4)),
            "focused editor" to screen(alarmRow, row("", 3).copy(editor = true, editable = true, editorFocused = true),
                editors = listOf(0)),
            "person check" to screen(alarmRow, row("Verify you are human", 3)),
            "not clickable" to screen(row("Alarm", 2, clickable = false)),
            "changes state" to screen(row("Alarm", 2).copy(checked = false))
        )
        for ((name, ui) in cases) assertNull(name, ui.routineAction(alarm, goal))
        val ready = RoutineStep(RoutineKind.TAP, "Ready", clock)
        assertNull("review", screen(row("Ready", 2)).routineAction(ready, "Look around"))
        val send = RoutineStep(RoutineKind.TAP, "Send", clock)
        assertNull("risky", screen(row("Send", 2)).routineAction(send, "Send it"))
        assertNull("wrong case", screen(row("ALARM", 2)).routineAction(alarm, goal))
        assertNull("needs user", ControlScreen(clock, 4, listOf(alarmRow), needsUser = true).forAgent("Example Clock")
            .routineAction(alarm, goal))
    }
}
