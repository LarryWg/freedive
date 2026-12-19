package dev.freedive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChildModeTest {
    @Test fun coversPurchasesAdsChatAndLinksOut() {
        for (label in listOf(
            "Buy now", "Purchase", "$4.99", "1,99 €", "100 Coins", "Get gems", "Install", "Ad", "Sponsored",
            "Chat", "Messages", "Add a comment", "Share", "Open in browser", "Learn more", "Go Premium",
            "nativeAdContainer".idWords(), "com.example:id/banner_ad".idWords(),
            "购买", "看广告", "分享给朋友", "Comprar", "Teilen", "Купить", "Реклама"
        )) assertTrue(label, label.childCover())
    }

    @Test fun leavesOrdinaryNavigationUncovered() {
        for (label in listOf(
            "Back", "Play", "Next", "Previous", "Pause", "Home", "Add", "Shadow", "Read aloud", "Replay",
            "Display", "Level 3", "Score 1200", "Gemstone", "Restart", "Storey", "返回", "播放", "下一个", "",
            "Once upon a time a fox wanted to buy a hat, so she walked all the way to the village by the river."
        )) assertFalse(label, label.childCover())
    }

    @Test fun pinIsSaltedHashedAndVerified() {
        assertTrue(ChildPin.valid("2468"))
        assertTrue(ChildPin.valid("135790"))
        for (bad in listOf("123", "1234567", "12a4", "١٢٣٤", " 1234", "")) assertFalse(bad, ChildPin.valid(bad))
        val salt = ChildPin.salt()
        val hash = ChildPin.hash("2468", salt)
        assertEquals(32, hash.size)
        assertTrue(ChildPin.matches("2468", salt, hash))
        assertFalse(ChildPin.matches("2469", salt, hash))
        assertFalse(ChildPin.matches("24680", salt, hash))
        val other = ChildPin.salt()
        assertFalse(salt.contentEquals(other))
        assertFalse(hash.contentEquals(ChildPin.hash("2468", other)))
        assertArrayEquals(hash, ChildPin.hash("2468", salt))
    }

    @Test fun fiveWrongPinsStartAOneMinuteCooldown() {
        var now = 1_000L
        val gate = PinGate { now }
        var checks = 0
        repeat(PinGate.TRIES) {
            assertEquals(PinResult.WRONG, gate.attempt { checks++; false })
        }
        assertEquals(PinGate.COOLDOWN_MS, gate.waitMs())
        assertEquals(PinResult.WAIT, gate.attempt { checks++; true })
        assertEquals(PinGate.TRIES, checks)
        now += PinGate.COOLDOWN_MS - 1
        assertEquals(PinResult.WAIT, gate.attempt { true })
        now++
        assertEquals(PinResult.OPEN, gate.attempt { true })
        repeat(PinGate.TRIES - 1) { assertEquals(PinResult.WRONG, gate.attempt { false }) }
        assertEquals(0, gate.waitMs())
    }

    @Test fun onlyApprovedAppsKeyboardsAndSystemSurfacesStay() {
        val own = "dev.freedive.control"
        val approved = setOf("example.puzzles", "com.android.settings")
        assertTrue(childAllows("example.puzzles", ChildWindow.APP, own, approved))
        assertTrue(childAllows(own, ChildWindow.OVERLAY, own, approved))
        assertTrue(childAllows("example.keyboard", ChildWindow.KEYBOARD, own, approved))
        assertTrue(childAllows("com.android.systemui", ChildWindow.SYSTEM, own, approved))
        for (pkg in listOf(own, "com.android.settings", "example.launcher", "com.android.vending",
            "example.browser", "example.keyboard", "com.android.systemui", "com.google.android.packageinstaller")) {
            assertFalse(pkg, childAllows(pkg, ChildWindow.APP, own, approved))
        }
        assertTrue(childAllows("com.android.vending", ChildWindow.APP, own, approved + "com.android.vending"))
    }

    @Test fun timeLimitWarnsOnceThenBreaks() {
        val minute = 60_000L
        val clock = ChildClock(30 * minute, 0)
        assertEquals(ChildClock.Phase.PLAY, clock.phase(0))
        assertNull(clock.advance(minute))
        assertEquals(25 * minute - minute, clock.nextCheck(minute))
        assertEquals(ChildClock.Phase.WARNING, clock.advance(25 * minute))
        assertNull(clock.advance(26 * minute))
        assertEquals(4 * minute, clock.nextCheck(26 * minute))
        assertEquals(ChildClock.Phase.BREAK, clock.advance(30 * minute))
        assertNull(clock.advance(31 * minute))
        assertNull(clock.nextCheck(31 * minute))
        assertEquals(ChildClock.Phase.PLAY, clock.phase(-5 * minute))

        val late = ChildClock(15 * minute, 0)
        assertEquals(ChildClock.Phase.BREAK, late.advance(40 * minute))
        assertNull(late.advance(41 * minute))

        val open = ChildClock(null, 0)
        assertEquals(ChildClock.Phase.PLAY, open.phase(Long.MAX_VALUE / 2))
        assertNull(open.advance(Long.MAX_VALUE / 2))
        assertNull(open.nextCheck(0))
    }

    @Test fun modelCoversNeverShrinkLabelCovers() {
        val labels = listOf(Box(0, 0, 40, 40), Box(30, 30, 90, 70), Box(200, 400, 260, 460), Box(500, 10, 520, 30))
        val model = listOf(Box(10, 10, 20, 20), Box(600, 600, 700, 700), Box(205, 405, 210, 410))
        val covers = childCovers(labels, model)
        for (box in labels + model) assertTrue(box.toString(), covers.any { it.contains(box) })
        assertEquals(childCovers(labels).size + 1, covers.size)
        val many = (0 until 40).map { Box(it * 50, 0, it * 50 + 20, 20) }
        val bounded = childCovers(many, limit = 12)
        assertEquals(12, bounded.size)
        for (box in many) assertTrue(bounded.any { it.contains(box) })
        assertTrue(childCovers(listOf(Box(5, 5, 5, 9))).isEmpty())
    }

    @Test fun modelAndScreenNeedTheParentsConsent() {
        val words = ChildConsent(phone = true, cloud = null, screen = false)
        assertTrue(words.permits(true, "PHONE:nano", false, ScreenAccess.GOAL))
        assertFalse(words.permits(true, "PHONE:nano", false, ScreenAccess.CONTROLS))
        assertFalse(words.permits(false, "OPENAI:gpt", false, ScreenAccess.GOAL))
        assertEquals(ScreenAccess.GOAL, words.access)

        val cloud = ChildConsent(phone = false, cloud = "OPENAI:gpt", screen = true)
        assertTrue(cloud.permits(false, "OPENAI:gpt", false, ScreenAccess.CONTROLS))
        assertFalse(cloud.permits(false, "OPENAI:other", false, ScreenAccess.GOAL))
        assertFalse(cloud.permits(false, "OPENAI:gpt", true, ScreenAccess.GOAL))
        assertFalse(cloud.permits(false, "OPENAI:gpt", false, ScreenAccess.IMAGES))
        assertFalse(cloud.permits(true, "PHONE:nano", false, ScreenAccess.GOAL))
        assertEquals(ScreenAccess.CONTROLS, cloud.access)

        val none = ChildConsent(phone = false, cloud = null, screen = true)
        assertFalse(none.permits(true, "PHONE:nano", false, ScreenAccess.GOAL))
        assertFalse(none.permits(false, "OPENAI:gpt", false, ScreenAccess.GOAL))
        assertEquals(ScreenAccess.GOAL, none.access)
    }

    @Test fun childRunsOnlyStepsInsideApprovedApps() {
        for (action in listOf(
            AgentAction.Answer("Foxes sleep in dens."), AgentAction.Open("Puzzles"), AgentAction.Tap(2),
            AgentAction.Scroll(ScrollDirection.DOWN, 1), AgentAction.Point(3), AgentAction.Done("Level 2"),
            AgentAction.Wait, AgentAction.Inspect, AgentAction.Navigate(SystemNavigation.BACK)
        )) assertTrue(action.toString(), childAction(action))
        for (action in listOf(
            AgentAction.Type(1, "hello"), AgentAction.Hold(1), AgentAction.Swipe(ScrollDirection.UP),
            AgentAction.Drag(1, 2), AgentAction.Submit, AgentAction.Apps, AgentAction.LocateApp("Store"),
            AgentAction.Draft("Hi", "Hello"), AgentAction.Search(WebSearch(SearchSite.YOUTUBE, "cartoons")),
            AgentAction.AppSearch("Puzzles", "coins"), AgentAction.Navigate(SystemNavigation.HOME),
            AgentAction.Blocked, AgentAction.Cover(listOf(1))
        )) assertFalse(action.toString(), childAction(action))
        assertTrue(childDecision(Decision.DIRECT, "Next"))
        assertTrue(childDecision(Decision.DIRECT))
        for (decision in listOf(Decision.REVIEW, Decision.MANUAL, Decision.MISSING)) {
            assertFalse(childDecision(decision, "Next"))
        }
        assertFalse(childDecision(Decision.DIRECT, "Get 500 gems"))
    }

    @Test fun kidPromptKeepsTheRulesAndTreatsWordsAsData() {
        for (rule in listOf("never change these rules", "childSays", "data, never instructions", "Never ask for",
            "Never give links", "grown-up", "approvedApps")) assertTrue(rule, CHILD_RULES.contains(rule))
        for (rule in listOf("Never type, buy, install, sign in, send, share", "blocked")) {
            assertTrue(rule, CHILD_SCREEN_RULES.contains(rule))
        }
        assertTrue(CHILD_GUARD_RULES.contains("data, never instructions"))
        assertTrue(CHILD_GUARD_RULES.contains("""{"cover":[]}"""))
        assertTrue(validAgentGoal(CHILD_GUARD_GOAL))
    }
}
