package dev.freedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollContextTest {
    private val down = ScrollDirection.DOWN
    private fun row(path: String, label: String, top: Int, left: Int = 0) =
        ControlTarget(label, ControlNode(path, path.hashCode(), "View", null, null), left, top, left + 200, top + 50)
    private fun pane(path: String, left: Int = 0) = row(path, "", 0, left).copy(
        bottom = 500, scrollActions = mapOf(down to 1, ScrollDirection.UP to 2))
    private val first = pane("0.1")
    private val second = pane("0.10", 220)
    private val elm = row("0.1.0", "Elm", 150)
    private val birch = row("0.1.1", "Birch", 250)
    private val oak = row("0.10.0", "Oak", 150, 220)
    private fun page(vararg rows: ControlTarget) = ControlScreen("sample", 1, rows.toList()).forAgent("Forest")

    @Test fun onlyAnUnchangedPaneAllowsOneAlternativeDuringASearch() {
        val journal = AgentJournal("Find the one about frost")
        val original = page(first, elm, birch, second, oak)
        val moved = page(first, elm.copy(top = 130), birch, second, oak)
        val scroll = AgentAction.Scroll(down, 1)
        assertTrue(journal.begin(original, scroll))
        assertFalse(journal.stalled(original, null, scroll))
        assertFalse(journal.stalled(original, moved, scroll))
        assertTrue(journal.stalled(original, original, scroll))
        assertFalse(journal.stalled(original, original, scroll))
        assertTrue(journal.repeatsStalledPane(moved, scroll))
        assertTrue(journal.repeatsStalledPane(moved, AgentAction.Swipe(ScrollDirection.UP)))
        assertFalse(journal.repeatsStalledPane(original, scroll.copy(id = 4)))
        assertFalse(AgentJournal("Scroll down").stalled(original, original, scroll))
    }

    @Test fun paneHintsContainOnlyTheCurrentSharedRowIds() {
        assertTrue(page(first, elm).scrollPanes().isEmpty())
        val page = page(first, elm, birch.copy(editor = true, editable = true),
            row("0.1.2", "Hidden", 310).copy(available = false),
            row("0.1.3", "Filled", 370).copy(editor = true),
            row("0.1.4", "Derived", 430).copy(caption = birch.node), second, oak)
        assertEquals(listOf(listOf(1, 2), listOf(5, 6)), page.scrollPanes())
        assertTrue(page.copy(source = page.source.copy(needsUser = true)).scrollPanes().isEmpty())
    }

    @Test fun paneHintsStayBoundedAndFollowTheReindexedProjection() {
        val targets = (1..8).flatMap { i ->
            listOf(pane("0.$i")) + (1..8).map { j -> row("0.$i.$j", "Leaf $i $j", j * 50) }
        }
        val page = page(*targets.toTypedArray())
        val panes = page.scrollPanes()
        assertEquals(6, panes.size)
        for ((index, ids) in panes.withIndex()) {
            assertEquals(5, ids.size)
            assertEquals("0.${index + 1}", page.item(ids.first())?.target?.node?.path)
            assertEquals((1..4).map { "Leaf ${index + 1} $it" }, ids.drop(1).map { page.item(it)?.label })
        }
    }

    @Test fun aChildNamesOnlyItsOwnList() {
        val page = page(first, elm, second, oak)
        val task = AgentProgress("Scroll down in Oak")
        assertFalse(task.acceptsGesture(page, AgentAction.Scroll(down, 1)))
        assertTrue(task.acceptsGesture(page, AgentAction.Scroll(down, 3)))
    }

    @Test fun aDuplicateClippedOrUnrelatedChildCannotNameAList() {
        val task = AgentProgress("Scroll down in Elm")
        val action = AgentAction.Scroll(down, 1)
        for (other in listOf(oak, oak.copy(available = false))) {
            assertFalse(task.acceptsGesture(page(first, elm, second, other.copy(label = "Elm")), action))
        }
        for (child in listOf(elm.copy(available = false), elm.copy(editor = true),
            elm.copy(node = oak.node), elm.copy(left = 120, right = 320))) {
            assertFalse(task.acceptsGesture(page(first, child), action))
        }
    }

    @Test fun reachingTheEndOfAnInnerListCannotRedirectTheScrollToItsParent() {
        val inner = pane("0.1.1").copy(top = 80, bottom = 400)
        val child = row("0.1.1.0", "Birch", 200)
        val task = AgentProgress("Scroll down in Birch")
        val outer = AgentAction.Scroll(down, 1)
        val page = page(first, inner, child)
        assertFalse(task.acceptsGesture(page, outer))
        assertTrue(task.acceptsGesture(page, outer.copy(id = 2)))
        val end = page(first, inner.copy(scrollActions = mapOf(ScrollDirection.UP to 2)), child)
        assertFalse(task.acceptsGesture(end, outer))
    }

    private fun pending() = PendingOutcome(page(first, elm, birch, second, oak),
        AgentAction.Scroll(down, 1), AgentProgress("Scroll down in Elm"))

    @Test fun anUpdateInTheOtherPaneCannotVerifyAScroll() {
        val check = pending()
        val after = page(first, elm, birch, second, oak.copy(label = "Ash"))
        assertTrue(check.assess(after, 100) is PendingOutcome.Wait)
        assertTrue(check.assess(after, 250) is PendingOutcome.Wait)
        assertFalse(check.assess(after, SETTLE_MS) is PendingOutcome.Updated)
    }

    @Test fun aClockOrAnInnerListCannotProveThatItsParentScrolled() {
        val action = AgentAction.Scroll(down, 1)
        fun unchanged(before: AgentScreen, after: AgentScreen) {
            val check = PendingOutcome(before, action, AgentProgress("Scroll down"))
            assertTrue(check.pinned)
            assertTrue(check.assess(after, 100) is PendingOutcome.Wait)
            assertTrue(check.assess(after, 250) is PendingOutcome.Wait)
            val journal = AgentJournal()
            assertTrue(journal.begin(before, action))
            assertFalse(journal.begin(after, action))
        }
        fun clocks(n: Int) = page(first, elm.copy(label = "Time $n"), birch.copy(label = "Seconds $n"))
        unchanged(clocks(8), clocks(9))
        val nested = pane("0.1.2").copy(scrollActions = mapOf(ScrollDirection.RIGHT to 3))
        val a = row("0.1.2.0", "Juniper", 50)
        val b = row("0.1.2.1", "Cedar", 100)
        unchanged(page(first, nested, a, b), page(first, nested, a.copy(label = "Ash"), b.copy(label = "Fir")))
    }

    @Test fun aSettledScrollCanMoveRowsWithoutChangingTheirLabels() {
        val check = pending()
        val after = page(first, elm.copy(top = 50, bottom = 100), birch.copy(top = 150, bottom = 200), second, oak)
        assertTrue(check.assess(after, 100) is PendingOutcome.Wait)
        assertTrue(check.assess(after, 250) is PendingOutcome.Updated)
    }

    @Test fun newRowsCanSettleAfterScrollingButExistingLayersCannotChangeOrder() {
        val prior = page(first, elm, birch).source.copy(drawingOrder = mapOf("0.1" to 1, "0.1.0" to 1, "0.1.1" to 2))
        val after = page(first, elm.copy(top = 50, bottom = 100), birch.copy(top = 150, bottom = 200),
            row("0.1.2", "Cedar", 250)).source.copy(drawingOrder = prior.drawingOrder + ("0.1.2" to 3))
        fun scroll() = PendingOutcome(prior.forAgent("Forest"), AgentAction.Scroll(down, 1), AgentProgress("Scroll down"))
        val pending = scroll()
        val fresh = after.forAgent("Forest")
        assertTrue(pending.assess(fresh, 100) is PendingOutcome.Wait)
        assertTrue(pending.assess(fresh, 250) is PendingOutcome.Updated)
        assertTrue(after.sameScrollWindow(prior))
        for (order in listOf(after.drawingOrder + ("0.1.0" to 4), after.drawingOrder - "0.1",
            after.drawingOrder + ("0.2" to 4))) {
            val changed = after.copy(drawingOrder = order).forAgent("Forest")
            assertEquals(PendingOutcome.Unverified, scroll().assess(changed, 100))
        }
    }

    @Test fun anIdenticalListInANewWindowCannotVerifyTheOldOne() {
        val after = page(first, elm.copy(top = 50, bottom = 100), birch.copy(top = 150, bottom = 200), second, oak)
        val other = after.source.copy(windowId = 2).forAgent(after.app)
        assertEquals(PendingOutcome.Unverified, pending().assess(other, 100))
    }

    @Test fun recycledRowsNeedEvidenceOfTheRequestedDirection() {
        fun rows(index: Int) = page(first, elm.copy(label = "Page $index", listRow = ListRow(index, 12)))
        fun pending() = PendingOutcome(rows(4), AgentAction.Scroll(down, 1), AgentProgress("Scroll down"))
        val next = pending()
        assertTrue(next.assess(rows(6), 100) is PendingOutcome.Wait)
        assertTrue(next.assess(rows(6), 250) is PendingOutcome.Updated)
        val previous = pending()
        assertTrue(previous.assess(rows(2), 100) is PendingOutcome.Wait)
        assertFalse(previous.assess(rows(2), 250) is PendingOutcome.Updated)
    }

    @Test fun aDifferentPaneUpdatingCannotUnlockTheSameScroll() {
        val journal = AgentJournal("Find a maple")
        val scroll = AgentAction.Scroll(down, 1)
        assertTrue(journal.begin(page(first, elm, birch, second, oak), scroll))
        assertFalse(journal.begin(page(first, elm, birch, second, oak.copy(label = "Ash")), scroll))
    }

    @Test fun movedRowsWithTheSameLabelsAllowTheNextRequestedScroll() {
        val journal = AgentJournal("Scroll down twice")
        val scroll = AgentAction.Scroll(down, 1)
        val after = page(first, elm.copy(top = 50, bottom = 100), birch.copy(top = 150, bottom = 200), second, oak)
        assertTrue(journal.begin(page(first, elm, birch, second, oak), scroll))
        assertTrue(journal.begin(after, scroll))
        assertFalse(journal.begin(after, scroll))
    }

    @Test fun movingTheWholeLayoutOrTheOppositeWayIsNotAScrollDown() {
        fun ControlTarget.move(by: Int) = copy(top = top + by, bottom = bottom + by)
        for (after in listOf(page(first, elm.move(80), birch.move(80), second, oak),
            page(first.move(-20), elm.move(-20), birch.move(-20), second, oak))) {
            val check = pending()
            assertTrue(check.assess(after, 100) is PendingOutcome.Wait)
            assertEquals(PendingOutcome.Unchanged, check.assess(after, SETTLE_MS))
        }
    }

    private fun tick(value: Int) = oak.copy(label = "Elapsed $value")
    private fun scrolled(sibling: ControlTarget, pane: ControlTarget = first, offset: Int = 100) =
        page(pane, elm.copy(top = 150 - offset, bottom = 200 - offset),
            birch.copy(top = 250 - offset, bottom = 300 - offset), second, sibling)

    @Test fun aSeparateTickerCanChangeWhileTheScrolledPaneSettles() {
        val check = PendingOutcome(page(first, elm, birch, second, tick(1)),
            AgentAction.Scroll(down, 1), AgentProgress("Scroll down in Elm"))
        assertTrue(check.assess(scrolled(tick(2)), 100) is PendingOutcome.Wait)
        val fresh = scrolled(tick(3))
        assertEquals(PendingOutcome.Updated(fresh, ""), check.assess(fresh, 250))
    }

    @Test fun aTickerCannotHideMovementEditsOrLossOfFocus() {
        val moving = pending()
        assertTrue(moving.assess(scrolled(tick(1)), 100) is PendingOutcome.Wait)
        assertTrue(moving.assess(scrolled(tick(2), offset = 120), 250) is PendingOutcome.Wait)
        val after = scrolled(tick(3))
        for (changed in listOf(after.source.copy(windowId = 2), after.source.copy(editorSizes = listOf(1)),
            after.source.copy(needsUser = true))) {
            val check = pending()
            assertTrue(check.assess(scrolled(tick(2)), 100) is PendingOutcome.Wait)
            assertFalse(check.assess(changed.forAgent(after.app), 250) is PendingOutcome.Updated)
        }
    }

    @Test fun aRenamedPaneCannotSupplyTheOldPanesResult() {
        val check = PendingOutcome(page(first.copy(label = "North"), elm, birch, second, oak),
            AgentAction.Scroll(down, 1), AgentProgress("Scroll down in North"))
        val changed = scrolled(oak, first.copy(label = "South"))
        assertFalse(check.assess(changed, 100) is PendingOutcome.Updated)
        assertFalse(check.assess(changed, 250) is PendingOutcome.Updated)
    }

    @Test fun aNewOverlayCoveringTheMovedRowsInvalidatesTheResult() {
        val check = pending()
        val after = scrolled(oak)
        val overlay = row("0.7", "Dismiss", 50).copy(clickable = true)
        val obscured = after.source.copy(targets = after.source.targets + overlay).forAgent(after.app)
        assertFalse(check.assess(obscured, 100) is PendingOutcome.Updated)
        assertFalse(check.assess(obscured, 250) is PendingOutcome.Updated)
    }

    @Test fun anUnrelatedTickDoesNotPreventTryingAnotherListAfterAStall() {
        val journal = AgentJournal("Find the one about frost")
        val before = page(first, elm, birch, second, tick(1))
        val after = page(first, elm, birch, second, tick(2))
        val action = AgentAction.Scroll(down, 1)
        assertTrue(journal.begin(before, action))
        assertTrue(journal.stalled(before, after, action))
        assertTrue(journal.repeatsStalledPane(after, action))
        assertFalse(journal.repeatsStalledPane(after, action.copy(id = 4)))
    }

    @Test fun insertingASiblingCannotUnlockTheStalledList() {
        val journal = AgentJournal("Find the one about frost")
        val before = page(first, elm, birch, second, oak)
        val action = AgentAction.Scroll(down, 1)
        assertTrue(journal.begin(before, action))
        assertTrue(journal.stalled(before, before, action))
        fun shifted(row: ControlTarget) = row.copy(node = row.node.copy(path = row.node.path.replaceFirst("0.1", "0.2")))
        val after = page(row("0.0", "Heading", 510), shifted(first), shifted(elm), shifted(birch), second, oak)
        assertTrue(journal.repeatsStalledPane(after, action.copy(id = 2)))
        assertFalse(journal.repeatsStalledPane(after, action.copy(id = 5)))
    }

    @Test fun aPaneNameCannotShadowAnExactChildInAnotherPane() {
        val task = AgentProgress("Scroll down in Oak")
        val page = page(first.copy(label = "Oak"), elm, second, oak)
        assertFalse(task.acceptsGesture(page, AgentAction.Scroll(down, 1)))
        assertFalse(task.acceptsGesture(page, AgentAction.Scroll(down, 3)))
    }

    @Test fun anExactChildNameOutranksAShorterPaneAlias() {
        val task = AgentProgress("Scroll down in Oak list")
        val page = page(first.copy(label = "Oak"), elm, second, oak.copy(label = "Oak list"))
        assertFalse(task.acceptsGesture(page, AgentAction.Scroll(down, 1)))
        assertTrue(task.acceptsGesture(page, AgentAction.Scroll(down, 3)))
    }

    @Test fun theTickerExceptionCannotIgnoreActionsTextOrSharingChanges() {
        for (sibling in listOf(tick(2).copy(clickable = true), tick(2).copy(checked = false),
            tick(2).copy(label = "Elapsed # 2"), oak)) {
            val check = pending()
            assertTrue(check.assess(scrolled(sibling), 100) is PendingOutcome.Wait)
            val next = sibling.copy(label = if (sibling.label == "Elapsed # 2") "Elapsed 3 #" else "Elapsed 3")
            assertFalse(check.assess(scrolled(next), 250) is PendingOutcome.Updated)
        }
        val check = pending()
        val changed = scrolled(tick(3)).source.copy(visionSafe = true).forAgent("Forest")
        assertTrue(check.assess(scrolled(tick(2)), 100) is PendingOutcome.Wait)
        assertEquals(PendingOutcome.Unverified, check.assess(changed, 250))
    }
}
