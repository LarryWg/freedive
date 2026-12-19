package dev.freedive

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.core.content.edit
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSettingsTest {
    private val memory = InstrumentationRegistry.getInstrumentation().targetContext.modelMemory

    private fun <T> keepingMemory(block: () -> T): T {
        val saved = memory.all.filterKeys { it.startsWith("model_") }
        try {
            return block()
        } finally {
            memory.forgetModel()
            memory.edit {
                for ((key, value) in saved) when (value) {
                    is String -> putString(key, value)
                    is Boolean -> putBoolean(key, value)
                }
            }
        }
    }

    private fun withSettings(
        session: ModelSession? = ModelSession(PlannerConfig("https://first.example/v1", "test", "example-only",
            noThinking = true), TokenRates.parse("0.50", "2")),
        block: (Activity) -> Unit
    ) = keepingMemory {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val before = ModelSession.current
        ModelSession.current = session
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, ModelSettings::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        try {
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync { block(activity) }
        } finally {
            instrumentation.runOnMainSync {
                activity.finish()
                ModelSession.current = before
            }
        }
    }

    @Test fun estimateShowsTheRealPerRequestLimits() = withSettings { host ->
        val quote = host.findViewById<TextView>(R.id.model_quote).text.toString()
        assertEquals(ModelSession.current?.quote(host), quote)
        for (limit in listOf(PLANNER_MAX_TOKENS, AGENT_MAX_TOKENS, DRAW_MAX_TOKENS)) {
            assertTrue(quote.contains(limit.toString()))
        }
    }

    @Test fun anExpiredCatalogOffersSignInWithoutLosingTheSelectedModel() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val before = ModelSession.current
        val account = ProviderAccount.openRouter("example").apply { signOut() }
        val provider = ModelProvider.OPENROUTER
        val session = ModelSession(PlannerConfig(provider.url, "example", provider = provider, account = account), null)
        ModelSession.current = session
        val host = instrumentation.startActivitySync(Intent(instrumentation.targetContext, ModelSettings::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        try {
            host.awaitCommandFocus()
            instrumentation.runOnMainSync { host.findViewById<View>(R.id.model_list).performClick() }
            val end = SystemClock.uptimeMillis() + 5000
            var ready = false
            while (!ready && SystemClock.uptimeMillis() < end) {
                instrumentation.runOnMainSync { ready = host.findViewById<View>(R.id.login_openrouter).isShown }
                if (!ready) SystemClock.sleep(25)
            }
            assertTrue(ready)
            instrumentation.runOnMainSync {
                assertEquals(host.getString(R.string.sign_in_again), host.findViewById<TextView>(R.id.model_status).text)
                assertTrue(ModelSession.current === session)
            }
        } finally {
            instrumentation.runOnMainSync {
                host.finish()
                ModelSession.current = before
            }
        }
    }

    @Test fun switchingProvidersStartsBlankAndCannotReplaceTheSessionWithAnInvalidForm() = withSettings { host ->
        val previous = ModelSession.current
        host.findViewById<View>(R.id.model_provider).performClick()
        val custom = host.findViewById<View>(R.id.model_custom)
        assertTrue(!custom.isShown)
        host.findViewById<View>(R.id.model_servers).performClick()
        assertTrue(custom.isShown)
        custom.performClick()
        for (field in listOf(R.id.model_id, R.id.model_token, R.id.model_url, R.id.model_input_rate, R.id.model_output_rate)) {
            assertTrue(host.findViewById<EditText>(field).text.isEmpty())
        }
        host.findViewById<View>(R.id.model_apply).performClick()
        assertTrue(ModelSession.current === previous)
    }

    @Test fun switchServersWithoutCarryingCredentialsOrRates() = withSettings { host ->
        host.findViewById<EditText>(R.id.model_url).setText("https://second.example/v1")
        assertTrue(host.findViewById<EditText>(R.id.model_token).text.isEmpty())
        assertTrue(host.findViewById<TextView>(R.id.model_apply).performClick())
        val saved = requireNotNull(ModelSession.current)
        assertEquals("https://second.example/v1", saved.config.baseUrl)
        assertTrue(saved.config.token.isEmpty())
        assertTrue(!saved.config.noThinking)
        assertNull(saved.rates)
    }

    @Test fun changeModelKeepsOnlyTheSameServerKey() = withSettings { host ->
        val mode = host.findViewById<CheckBox>(R.id.model_short)
        assertTrue(mode.isChecked)
        host.findViewById<EditText>(R.id.model_id).setText("other-model")
        assertTrue(!mode.isChecked)
        assertTrue(host.findViewById<TextView>(R.id.model_apply).performClick())
        val saved = requireNotNull(ModelSession.current)
        assertEquals("other-model", saved.config.model)
        assertTrue(saved.config.token.isNotEmpty())
        assertNull(saved.rates)
    }

    @Test fun blankPricesDifferFromFreeAndForgetClearsSettings() = withSettings { host ->
        val quote = host.findViewById<TextView>(R.id.model_quote)
        assertTrue(quote.text.contains("USD 0.001"))
        val input = host.findViewById<EditText>(R.id.model_input_rate)
        val output = host.findViewById<EditText>(R.id.model_output_rate)
        input.setText("")
        assertEquals(host.getString(R.string.model_bad_rates), quote.text)
        output.setText("")
        assertEquals(host.getString(R.string.model_unknown), quote.text)
        input.setText("0")
        output.setText("0")
        assertTrue(quote.text.contains("USD 0"))
        assertTrue(host.findViewById<TextView>(R.id.model_reset).performClick())
        assertNull(ModelSession.current)
    }

    @Test fun aRememberedKeyProviderAsksForTheKeyAndForgetClearsIt() = keepingMemory {
        val provider = ModelProvider.DEEPSEEK
        memory.saveModel(PlannerConfig(provider.url, "example-chat", "example-only", provider = provider), null)
        assertTrue(memory.all.values.none { it.toString().contains("example-only") })
        withSettings(null) { host ->
            assertNull(ModelSession.current)
            assertEquals("example-chat", host.findViewById<EditText>(R.id.model_id).text.toString())
            val key = host.findViewById<EditText>(R.id.model_token)
            assertTrue(key.text.isEmpty() && key.hasFocus())
            assertTrue(host.findViewById<View>(R.id.model_reset).isShown)
            host.findViewById<View>(R.id.model_reset).performClick()
            assertNull(memory.savedModel())
        }
    }

    @Test fun usingAModelRemembersItWithoutTheKey() = withSettings { host ->
        assertTrue(host.findViewById<TextView>(R.id.model_apply).performClick())
        val saved = requireNotNull(memory.savedModel())
        assertEquals("https://first.example/v1", saved.baseUrl)
        assertEquals(ModelResume.KEY, saved.resume)
        assertTrue(memory.all.values.none { it.toString().contains("example-only") })
    }
}
