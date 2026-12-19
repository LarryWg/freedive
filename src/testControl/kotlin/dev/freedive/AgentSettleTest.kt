package dev.freedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentSettleTest {
    private fun row(label: String, i: Int, type: String = "android.widget.Button", id: String? = null) = ControlTarget(
        label, ControlNode("0.$i", i, type, id, null), 0, i * 100, 400, i * 100 + 80, clickable = true
    )

    private val details = row("Details", 1)
    private fun screen(vararg rows: ControlTarget, idle: Boolean = true) =
        ControlScreen("demo.app", 4, rows.toList()).also { it.idle = idle }

    @Test fun aPlainTapEndsAfterAQuietSecond() {
        assertTrue(canEndEarly(details, screen(details), 900, 600))
        assertTrue(canEndEarly(details, screen(details), 2_000, 5_000))
    }

    @Test fun aRecentTapOrEventKeepsWaiting() {
        assertFalse(canEndEarly(details, screen(details), 899, 5_000))
        assertFalse(canEndEarly(details, screen(details), 4_000, 599))
        assertFalse(canEndEarly(details, screen(details), 0, 0))
    }

    @Test fun toggleAndSelectionStateKeepTheFullWait() {
        val toggle = details.copy(checked = false)
        assertFalse(canEndEarly(toggle, screen(toggle), 4_000, 4_000))
        val switch = row("Wi-Fi", 2, "android.widget.Switch")
        assertFalse(canEndEarly(switch, screen(switch), 4_000, 4_000))
        val chip = row("Nearby", 3, "com.google.android.material.chip.Chip")
        assertFalse(canEndEarly(chip, screen(chip), 4_000, 4_000))
        val selected = details.copy(selected = true)
        assertFalse(canEndEarly(selected, screen(selected), 4_000, 4_000))
        val tab = row("Alarm", 4, "android.widget.FrameLayout", "demo:id/tab_alarm")
        assertFalse(canEndEarly(tab, screen(tab), 4_000, 4_000))
        val cell = row("Timer", 5, "android.view.View")
        assertFalse(canEndEarly(cell, screen(cell).copy(tabRows = listOf(listOf(cell.node))).also { it.idle = true },
            4_000, 4_000))
    }

    @Test fun aLoadingOrCopiedScreenKeepsTheFullWait() {
        assertFalse(canEndEarly(details, screen(details, idle = false), 4_000, 4_000))
        assertFalse(canEndEarly(details, screen(details).copy(), 4_000, 4_000))
        assertTrue(loadingView("android.widget.ProgressBar"))
        assertTrue(loadingView("com.google.android.material.progressindicator.CircularProgressIndicator"))
        assertTrue(loadingView("android.webkit.WebView"))
        assertFalse(loadingView("android.widget.SeekBar"))
        assertFalse(loadingView(null))
    }

    @Test fun anEarlyWakeCannotShortenTheInterval() {
        val window = Steady()
        assertEquals(85, window.wait(true, 85, 1_000))
        assertEquals(55, window.wait(false, 85, 1_030))
        assertEquals(0, window.wait(false, 85, 1_085))
        assertEquals(85, window.wait(true, 85, 1_090))
        assertEquals(85, window.wait(true, 85, 1_120))
        assertEquals(0, window.wait(false, 85, 1_300))
    }

    @Test fun anUnanchoredEqualReadKeepsTheEarlierRule() {
        assertEquals(0, Steady().wait(false, 85, 50_000))
    }
}
