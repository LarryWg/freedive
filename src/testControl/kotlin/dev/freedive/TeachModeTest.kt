package dev.freedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TeachModeTest {
    private val page = ControlScreen("dev.example", 4, listOf(
        ControlTarget("Timer", ControlNode("0.1", 1, "Button", null, null), 5, 10, 600, 720, clickable = true)
    )).forAgent("Clock")

    private val acting = listOf(
        "tap", "select", "type", "hold", "drag", "swipe", "scroll", "submit", "open", "search", "appSearch",
        "locateApp", "defaultApp", "settings", "apps", "allApps", "draw", "subject"
    ) + SystemNavigation.entries.map { it.tool }

    @Test fun teachRulesOfferOnlyPointingAndExplaining() {
        for (provider in ModelProvider.entries) {
            for (turn in listOf(
                AgentTurn("Show me how to set a timer", page, emptyList(), emptyList(), teach = true),
                AgentTurn("Teach me to set a timer", null, emptyList(), emptyList(), teach = true),
                AgentTurn("Teach me", page, listOf("opened Clock"), listOf("Clock"), feedback = "Changed", teach = true,
                    previous = PreviousExchange("Where is Clock?", "On Home"))
            )) {
                val rules = turn.rules(provider)
                for (key in acting) assertFalse("$provider $key", rules.contains("\"$key\""))
                for (key in listOf("answer", "blocked")) assertTrue(key, rules.contains("\"$key\""))
                if (turn.screen == null) assertTrue(rules.contains("\"inspect\""))
                else for (key in listOf("point", "say", "done", "wait")) assertTrue(key, rules.contains("\"$key\""))
            }
        }
        val ordinary = AgentTurn("Set a timer", page, emptyList(), emptyList()).rules(ModelProvider.OPENAI)
        assertTrue(ordinary.contains("\"tap\""))
        assertFalse(ordinary.contains("\"say\""))
    }

    @Test fun explanationsAreShortPlainSentences() {
        assertTrue(validTeachSay("Tap Timer to see your timers"))
        assertTrue(validTeachSay("点按“计时器”"))
        assertTrue(validTeachSay("a".repeat(TEACH_SAY_LIMIT)))
        for (bad in listOf(
            "", " Tap Timer", "Tap Timer ", "a".repeat(TEACH_SAY_LIMIT + 1), "Tap\nTimer", "Visit https://example.test",
            "Write to jo@example.test", "Call 555 0100 123", "Tap\u202eTimer", "Tap\u0007"
        )) assertFalse(bad, validTeachSay(bad))
    }

    @Test fun consequentialControlsAreLeftToTheUser() {
        for (label in listOf("Timer", "Orders", "Add alarm", "Search", "计时器")) assertTrue(label, teachCanPoint(label))
        for (label in listOf("Send", "Buy now", "Delete", "Sign in", "Allow", "Pay", "发送", "删除")) {
            assertFalse(label, teachCanPoint(label))
        }
    }

    @Test fun onlyHowToRequestsStartTeaching() {
        for (goal in listOf(
            "Show me how to set a timer", "show me how I can add a contact", "Teach me to take a screenshot",
            "Pip, teach me how to send a photo", "Can you walk me through adding an alarm?",
            "Could you please guide me through Wi-Fi setup", "Set an alarm step by step", "教我怎么设置闹钟",
            "请教教我用计算器", "手把手教我拍照", "一步一步告诉我怎么截图"
        )) assertTrue(goal, wantsTeach(goal))
        for (goal in listOf(
            "Show me the Timer tab in Clock", "Open Clock", "Where is the timer in Clock?", "What is a teacher?",
            "Draft an email to my teacher", "Show me my photos", "Search YouTube for how to bake bread"
        )) assertFalse(goal, wantsTeach(goal))
    }

    @Test fun noActionThatDispatchesIsReachableInTeachMode() {
        val drawing = checkNotNull(InkDrawing.from(listOf(listOf(0, 3, 1, 1, 40, 40))))
        val dispatching = listOf(
            AgentAction.Open("Clock"), AgentAction.Open("Clock", "Timer"), AgentAction.Open("Clock", "Timer", pointOnly = true),
            AgentAction.DefaultApp(AndroidHandler.CAMERA), AgentAction.Settings(SettingsPage.DISPLAY),
            AgentAction.AppSearch("Files", "orchids"), AgentAction.Search(WebSearch(SearchSite.GOOGLE, "orchids")),
            AgentAction.LocateApp("Clock"), AgentAction.Apps, AgentAction.Tap(1), AgentAction.Tap(1, true),
            AgentAction.Hold(1), AgentAction.Swipe(ScrollDirection.UP), AgentAction.Drag(1, 2),
            AgentAction.Type(1, "orchids"), AgentAction.Type(1, "orchids", true), AgentAction.Submit,
            AgentAction.Scroll(ScrollDirection.DOWN, 1), AgentAction.Draw(drawing, null), AgentAction.Draw(drawing, 1),
            AgentAction.Draft("Hi", "Hello")
        ) + SystemNavigation.entries.flatMap { listOf(AgentAction.Navigate(it), AgentAction.Navigate(it, true)) }
        for (action in dispatching) assertEquals(action.toString(), TeachRoute.REFUSE, action.teachRoute())
        assertEquals(TeachRoute.STEP, AgentAction.Point(1, "Tap Timer").teachRoute())
        assertEquals(TeachRoute.STEP, AgentAction.Say("Open Clock from Home").teachRoute())
        assertEquals(TeachRoute.OBSERVE, AgentAction.Inspect.teachRoute())
        assertEquals(TeachRoute.OBSERVE, AgentAction.Wait.teachRoute())
        for (end in listOf(AgentAction.Done("Timer"), AgentAction.Answer("It keeps time."), AgentAction.Blocked)) {
            assertEquals(TeachRoute.FINISH, end.teachRoute())
        }
    }
}
