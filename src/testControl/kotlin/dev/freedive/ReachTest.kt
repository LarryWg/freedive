package dev.freedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReachTest {
    private val right = ReachZone(0, 0, 1000, 2000, leftHanded = false)
    private val left = right.copy(leftHanded = true)

    private fun button(label: String, x: Int, y: Int, path: String = label) = ControlTarget(
        label, ControlNode("0.$path", path.hashCode(), "android.widget.Button", null, null),
        x, y, x + 120, y + 100, clickable = true
    )

    private fun screen(vararg rows: ControlTarget) = ControlScreen("demo.app", 7, rows.toList())

    private fun ControlScreen.labels(zone: ReachZone = right) = reachItems(zone, 48).map { it.label }

    @Test fun onlyControlsFarFromTheThumbAreMirrored() {
        val page = screen(
            button("Menu", 20, 40), button("Search", 860, 40),
            button("Filters", 20, 1000), button("Sort", 860, 1000),
            button("Close", 20, 1600)
        )
        assertEquals(listOf("Menu", "Search", "Filters"), page.labels(right))
        assertEquals(listOf("Menu", "Search", "Sort"), page.labels(left))
    }

    @Test fun editsSensitiveAndAmbiguousControlsStayOnScreen() {
        val page = screen(
            button("Menu", 20, 40),
            button("Delete", 160, 40), button("Send", 300, 40), button("Sign in", 440, 40),
            button("Password", 580, 40), button("Save", 720, 40), button("Settings", 20, 200),
            button("Search", 160, 200).copy(editor = true, clickable = false, editable = true),
            button("Wi-Fi", 300, 200).copy(checked = false),
            button("Tab", 440, 200).copy(selected = true),
            button("Details", 580, 200).copy(available = false),
            button("Back", 720, 200), button("back", 860, 200, "copy"),
            button("Home", 20, 400).copy(caption = ControlNode("0.c", 1, null, null, null)),
            button("Recent", 160, 400).copy(clickable = false, longClickable = true)
        )
        assertEquals(listOf("Menu"), page.labels())
        assertTrue(page.copy(needsUser = true).labels().isEmpty())
        assertTrue(screen(button("Menu", 20, 40), button("Verify you are human", 20, 200)).labels().isEmpty())
    }

    @Test fun tabsAndSearchAreMirroredInReadingOrderUpToTheLimit() {
        val tab = ControlTarget("Inbox", ControlNode("0.9", 9, "android.widget.FrameLayout", "demo:id/tab_inbox", null),
            300, 300, 400, 400, clickable = true)
        val search = button("Find a place", 860, 60).copy(node = ControlNode("0.s", 3, "android.widget.SearchView", null, null))
        val rows = listOf(tab, search, button("Menu", 20, 70), button("Sort", 500, 50))
        assertEquals(listOf("Menu", "Sort", "Find a place", "Inbox"), screen(*rows.toTypedArray()).labels())

        val names = listOf("Menu", "Sort", "Filters", "Details", "Close", "All", "Recent", "Today", "Explore",
            "Browse", "History", "Overview", "Categories", "Images", "Videos", "Results", "Home", "Next", "Tabs")
        val many = names.mapIndexed { i, name -> button(name, 0, i * 60) }.reversed()
        val mirrored = screen(*many.toTypedArray()).reachItems(right, 48)
        assertEquals(REACH_MAX, mirrored.size)
        assertEquals((1..REACH_MAX).toList(), mirrored.map { it.id })
        assertEquals(names.take(REACH_MAX), mirrored.map { it.label })
    }

    @Test fun aChangedOrUnreadableScreenRefreshesInsteadOfTapping() {
        val menu = button("Menu", 20, 40)
        val observed = screen(menu, button("Sort", 300, 40))
        assertEquals(ReachCheck.TAP, observed.reachCheck(observed.copy(), menu))
        assertEquals(ReachCheck.REFRESH, observed.reachCheck(null, menu))
        assertEquals(ReachCheck.REFRESH, observed.reachCheck(screen(menu, button("Sort by date", 300, 40)), menu))
        assertEquals(ReachCheck.REFRESH, observed.reachCheck(screen(menu.copy(top = 50), observed.targets[1]), menu))
        assertEquals(ReachCheck.REFRESH, observed.reachCheck(observed.copy(needsUser = true), menu))
        assertEquals(ReachCheck.REFRESH, observed.reachCheck(observed, menu.copy(label = "Close")))
        assertEquals(ReachCheck.CLOSE, observed.reachCheck(observed.copy(windowId = 8), menu))
        assertEquals(ReachCheck.CLOSE, observed.reachCheck(observed.copy(packageName = "other.app"), menu))
    }

    @Test fun reachPhrasesAreExactAndLocal() {
        for (phrase in listOf("Bring it down", "within reach.", "One-handed", "one handed mode", "单手", "单手模式！")) {
            assertTrue(phrase, isReachRequest(phrase))
        }
        for (phrase in listOf("reach", "Bring it down and tap Send", "Open Reach", "单手 点击发送", "")) {
            assertFalse(phrase, isReachRequest(phrase))
        }
    }
}
