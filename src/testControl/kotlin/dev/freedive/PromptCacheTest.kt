package dev.freedive

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptCacheTest {
    private val row = ControlTarget("Title", ControlNode("0", 1, "Text", null, null), 0, 1, 160, 72)
    private val page = ControlScreen("demo", 1, listOf(row)).forAgent("Notes")
    private val goals = listOf("hi", "Open Clock", "Draw a boat", "三杯水有多少毫升", "Write an email to Jo")

    private fun turns(goal: String) = AgentTurn(goal, null, emptyList(), emptyList()).let {
        listOf(it, it.copy(screen = page, history = listOf("opened Notes")), it.copy(screen = page, feedback = "Failed"),
            it.copy(delegated = true), it.copy(screen = page, previous = PreviousExchange("Earlier", "Sure")))
    }

    @Test fun staticRulesComeFirstForEveryTurnAndGoal() {
        for (provider in ModelProvider.entries) {
            val prefix = staticRules(provider)
            assertTrue(prefix.contains("Return exactly one JSON object") && prefix.contains("\"draw\""))
            for (goal in goals) for (turn in turns(goal)) assertTrue(goal, turn.rules(provider).startsWith(prefix))
            val standalone = AgentTurn("Open Clock", null, emptyList(), emptyList(), standalone = true)
            assertTrue(standalone.rules(provider).startsWith(staticRules(provider, standalone = true)))
        }
    }

    @Test fun turnContextStillFollowsTheSharedRules() {
        val provider = ModelProvider.OPENAI
        val prefix = staticRules(provider).length
        val (first, screen, failed, delegated, previous) = turns("Open Clock")
        fun after(turn: AgentTurn, text: String) = turn.rules(provider).indexOf(text).also {
            assertTrue(text, it >= prefix)
        }
        after(first, "You have no screen yet.")
        assertFalse(first.rules(provider).contains("Use only current screen rows"))
        after(screen, "Use only current screen rows")
        assertFalse(screen.rules(provider).contains("You have no screen yet."))
        assertTrue(after(failed, "Correct the previous proposal") > after(failed, "Use only current screen rows"))
        after(delegated, "The voice assistant delegated this task")
        after(previous, "Use previous only to resolve references.")
        assertFalse(first.rules(provider).contains("delegated") || first.rules(provider).contains("lastResult"))
        val email = previous.copy(goal = "Write an email to Jo")
        assertFalse(email.rules(provider).contains("Use previous only"))
        after(email, "You have no screen yet.")
    }

    @Test fun eachRuleLineIsSentOnce() {
        for (turn in turns("Open Clock")) {
            val lines = turn.rules(ModelProvider.OPENAI).lines().filter { it.isNotBlank() }
            assertEquals(lines.size, lines.toSet().size)
        }
        val drawing = turns("Draw a boat").first()
        assertFalse(drawing.rules(ModelProvider.OPENAI).contains("Colors 0 ink 1 coral"))
        assertTrue(drawing.rules(ModelProvider.PHONE).contains("Colors 0 ink 1 coral"))
    }

    @Test fun onlyOpenAiProvidersReceiveACacheKey() {
        assertEquals(setOf(ModelProvider.OPENAI, ModelProvider.CHATGPT), ModelProvider.entries.filter { it.cachesPrompts }.toSet())
    }

    @Test fun eachModelChoiceGetsItsOwnCacheKey() {
        val config = PlannerConfig(ModelProvider.OPENAI.url, "chosen", "example-key", provider = ModelProvider.OPENAI)
        val session = ModelSession(config, null)
        assertEquals(session.cacheKey, session.cacheKey)
        assertEquals(session.cacheKey, UUID.fromString(session.cacheKey).toString())
        val keys = List(20) { ModelSession(config, null).cacheKey } + session.cacheKey
        assertEquals(keys.size, keys.toSet().size)
    }
}
