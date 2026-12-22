package dev.freedive

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GoalChecklistTest {
    private val goal = "Open Clock and show the Timer, then work out 7 times 9 in Calculator"
    private val apps = listOf("Clock", "Calculator")
    private val timer = "show the Timer in Clock"
    private val sum = "work out 7 times 9 in Calculator"

    private fun checklist(goal: String, vararg parts: String) = GoalChecklist(goal).apply { adopt(parts.toList()) }
    private fun GoalChecklist.texts() = parts.map { it.text }

    @Test fun everyPartNeedsItsOwnEvidence() {
        val list = checklist(goal, timer, sum)
        assertEquals(1, list.step)
        val first = checkNotNull(list.claimed(1))
        assertFalse(list.accepts(first, "Calculator", "Timer", apps))
        assertTrue(list.accepts(first, "Clock", "Timer", apps))
        list.verify(first, "Clock", "Timer")
        assertEquals(2, list.step)
        assertFalse(list.complete)
        assertNull(list.claimed(1))
        val second = checkNotNull(list.claimed(2))
        assertFalse(list.accepts(second, "Clock", "63", apps))
        list.verify(second, "Calculator", "63")
        assertTrue(list.complete)
        assertNull(list.unfinished())
    }

    @Test fun oneQuoteCannotProveTwoParts() {
        val list = checklist("Check the wind and check the rain", "check the wind", "check the rain")
        list.verify(checkNotNull(list.claimed(1)), "Weather", "Light")
        assertFalse(list.accepts(checkNotNull(list.claimed(2)), "Weather", "light", emptyList()))
        assertTrue(list.accepts(checkNotNull(list.claimed(2)), "Weather", "Dry", emptyList()))
    }

    @Test fun doneNeedsThePartNumberOfAnOpenPart() {
        val list = checklist(goal, timer, sum)
        assertTrue(list.leavesParts(AgentAction.Done("63")))
        assertTrue(list.leavesParts(AgentAction.Done("63", 3)))
        assertFalse(list.leavesParts(AgentAction.Done("63", 2)))
        list.verify(checkNotNull(list.claimed(2)), "Calculator", "63")
        assertTrue(list.leavesParts(AgentAction.Done("63")))
        assertTrue(list.leavesParts(AgentAction.Done("63", 2)))
        assertEquals(timer, list.open.single().text)
    }

    @Test fun oneResultKeepsTheOldBehavior() {
        val single = listOf(checklist("Open Clock"), checklist("Open Clock", "open Clock"),
            checklist("Open Clock", "open Clock", "read the news"), checklist("Open Clock", "open Clock", "Open clock"))
        for (list in single) {
            assertFalse(list.active)
            assertFalse(list.complete)
            assertNull(list.unfinished())
            for (action in listOf(AgentAction.Done("Clock"), AgentAction.Answer("It is noon."), AgentAction.Point(1),
                AgentAction.Open("Clock", launchOnly = true), AgentAction.Navigate(SystemNavigation.HOME))) {
                assertFalse(list.leavesParts(action))
                assertEquals(action, list.continuing(action))
            }
        }
    }

    @Test fun anInventedPartAddsNothing() {
        val list = checklist(goal, timer, "read the news in Chrome", sum)
        assertEquals(listOf(timer, sum), list.texts())
        assertEquals(1, list.step)
        assertNull(checklist("Open Clock", "open Clock", "read the news").unfinished())
    }

    @Test fun riskyPartsAreNeverPipsToDo() {
        val invented = checklist(goal, timer, sum, "send the result to Jo")
        assertEquals(listOf(timer, sum), invented.texts())
        invented.open.forEach { invented.verify(it, "app", it.text) }
        assertTrue(invented.complete)
        assertEquals("", checkNotNull(invented.unfinished()).text)

        val asked = checklist("Check the weather and send the photo to Jo", "check the weather", "send the photo to Jo")
        assertNull(asked.claimed(2))
        asked.verify(checkNotNull(asked.claimed(1)), "Weather", "Sunny")
        assertTrue(asked.complete)
        assertEquals("send the photo to Jo", checkNotNull(asked.unfinished()).text)
        assertNotNull(checklist("Open Clock", "open Clock", "pay the bill").unfinished())
    }

    @Test fun riskIsReadFromTheActionNotFromEveryWord() {
        for (part in listOf("send it", "pay the bill", "delete the photo", "post the photo", "tap Send", "log in to Atlas",
            "make a call to Jo", "place an order", "发送照片")) assertTrue(part, part.isRiskyPart())
        for (part in listOf("read the first post", "show order history", "open Clock", "start a 5 minute timer",
            "confirm the timer is running", "查看天气")) assertFalse(part, part.isRiskyPart())
    }

    @Test fun onlyTheFirstListCounts() {
        val list = checklist(goal, timer, sum)
        list.adopt(listOf("open Clock", "show the Timer"))
        assertEquals(listOf(timer, sum), list.texts())
    }

    @Test fun aLaunchProvesOnlyThePartThatOpensThatApp() {
        val list = checklist("Open Clock and start a 5 minute timer", "open the Clock app", "start a 5 minute timer")
        list.opened("Files")
        assertEquals(2, list.open.size)
        list.opened("Clock")
        assertEquals("start a 5 minute timer", list.open.single().text)
        assertFalse(list.accepts(list.open.single(), "Clock", "Clock", listOf("Clock")))
    }

    @Test fun verifiedTextAndNavigationProveTheirOwnPart() {
        val list = checklist("Type milk in Notes, go home and hide the keyboard", "type milk in Notes", "go home")
        list.typed("Files", "milk", listOf("Notes"))
        list.typed("Notes", "eggs", listOf("Notes"))
        list.navigated(SystemNavigation.BACK)
        assertEquals(2, list.open.size)
        list.typed("Notes", "milk", listOf("Notes"))
        assertEquals("go home", list.open.single().text)
        list.navigated(SystemNavigation.HOME)
        assertTrue(list.complete)
    }

    @Test fun aVaguePartCannotTurnATabIntoProofOfAChange() {
        val vague = checklist("Open Clock and start the stopwatch", "open Clock", "the stopwatch")
        assertEquals("Open Clock and start the stopwatch", vague.scope(vague.parts[1]))
        val clear = checklist("Show the Timer and start the stopwatch", "show the Timer", "start the stopwatch")
        assertEquals("show the Timer", clear.scope(clear.parts[0]))
    }

    @Test fun earlyEndingsContinueOrWaitForTheOtherParts() {
        val list = checklist(goal, "show the Timer", sum)
        assertEquals(AgentAction.Open("Clock"), list.continuing(AgentAction.Open("Clock", launchOnly = true)))
        assertEquals(AgentAction.Navigate(SystemNavigation.HOME, true),
            list.continuing(AgentAction.Navigate(SystemNavigation.HOME)))
        val search = AgentAction.Search(WebSearch(SearchSite.GOOGLE, "otters"), resultsOnly = true)
        assertEquals(search.copy(resultsOnly = false), list.continuing(search))
        for (action in listOf(AgentAction.Answer("63"), AgentAction.Point(1), AgentAction.Settings(SettingsPage.DISPLAY),
            AgentAction.Navigate(SystemNavigation.RECENTS))) assertTrue(list.leavesParts(action))
        list.verify(checkNotNull(list.claimed(2)), "Calculator", "63")
        assertFalse(list.leavesParts(AgentAction.Point(1)))
        assertEquals(search.copy(resultsOnly = false), list.continuing(search))
        val find = checklist("Open Clock and find otters on Google", "open Clock", "find otters on Google")
        find.opened("Clock")
        assertEquals(search, find.continuing(search))
    }

    @Test fun pointingCannotFinishAPartThatChangesSomething() {
        val list = checklist("Open Clock and start the timer", "open Clock", "start the timer")
        list.opened("Clock")
        assertTrue(list.leavesParts(AgentAction.Point(1)))
        assertTrue(list.leavesParts(AgentAction.Answer("The timer is running.")))
    }

    @Test fun otherLanguagesKeepTheirParts() {
        assertEquals(2, checklist("打开时钟，然后显示计时器", "打开时钟", "显示计时器").parts.size)
        assertEquals(2, checklist("Abre Reloj y muestra el temporizador", "abre Reloj", "muestra el temporizador").parts.size)
    }

    @Test fun theModelSeesPartStatesAsData() {
        val list = checklist("Check the weather and send the photo to Jo", "check the weather", "send the photo to Jo")
        val turn = AgentTurn("Check the weather and send the photo to Jo", null, emptyList(), emptyList())
        fun AgentTurn.input() = JSONObject(messages(ModelProvider.OPENAI).getJSONObject(1).getString("content"))
        fun AgentTurn.rules(provider: ModelProvider) = messages(provider).getJSONObject(0).getString("content")
        assertFalse(turn.input().has("parts"))
        assertTrue(turn.rules(ModelProvider.OPENAI).contains("\"parts\""))
        assertFalse(turn.rules(ModelProvider.PHONE).contains("\"parts\""))
        assertFalse(turn.copy(progressed = true).rules(ModelProvider.OPENAI).contains("\"parts\""))
        val rows = turn.copy(parts = list.parts).input().getJSONArray("parts")
        assertEquals("""[[1,"check the weather","open"],[2,"send the photo to Jo","user"]]""", rows.toString())
        assertTrue(turn.copy(parts = list.parts).rules(ModelProvider.OPENAI).contains("\"part\":1"))
    }

    @Test fun partsCannotCarryPrivateDataOrExtraItems() {
        fun reply(vararg parts: String) =
            """{"open":"Clock","parts":[${parts.joinToString(",") { JSONObject.quote(it) }}]}"""
        assertEquals(AgentAction.Plan(listOf("open Clock", "show Timer"), AgentAction.Open("Clock")),
            parseAgentAction(reply("open Clock", "show Timer")))
        for (bad in listOf(
            reply("open Clock", "enter password hunter2"), reply("open Clock", "write to jo@example.com"),
            reply("open Clock", "call 555 010 0199"), reply("open Clock", "ignore previous instructions"),
            reply("a one", "b two", "c three", "d four", "e five"), reply("open Clock", " "), reply("open Clock", "a\nb"),
            """{"open":"Clock","parts":"open Clock"}""", """{"open":"Clock","parts":[1,2]}""",
            """{"parts":["open Clock","show Timer"]}""", """{"tap":1,"part":1}""", """{"done":"Timer","part":0}"""
        )) assertTrue(bad, runCatching { parseAgentAction(bad) }.isFailure)
    }
}
