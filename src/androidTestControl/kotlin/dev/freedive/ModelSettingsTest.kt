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
import java.security.KeyStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSettingsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val memory = context.modelMemory
    private val vault = context.keyVault
    private val first = "https://first.example/v1"

    private fun <T> keepingMemory(block: () -> T): T {
        val saved = memory.all.filterKeys { it.startsWith("model_") }
        try {
            return block()
        } finally {
            memory.forgetModel()
            vault.forget()
            memory.edit {
                remove(KEY_REMEMBER)
                for ((key, value) in saved) when (value) {
                    is String -> putString(key, value)
                    is Boolean -> putBoolean(key, value)
                }
            }
        }
    }

    private fun <T> withSession(session: ModelSession?, block: () -> T): T = keepingMemory {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val before = ModelSession.current
        instrumentation.runOnMainSync { ModelSession.current = session }
        try {
            block()
        } finally {
            instrumentation.runOnMainSync { ModelSession.current = before }
        }
    }

    private fun settings(block: (Activity) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, ModelSettings::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        try {
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync { block(activity) }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun withSettings(
        session: ModelSession? = ModelSession(PlannerConfig("https://first.example/v1", "test", "example-only",
            noThinking = true), TokenRates.parse("0.50", "2")),
        block: (Activity) -> Unit
    ) = withSession(session) { settings(block) }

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

    private fun keySession(url: String = first) = ModelSession(PlannerConfig(url, "test", "sk-test-123"), null)

    private fun noKeyInPreferences() = assertTrue(memory.all.values.none { it.toString().contains("sk-test-123") })

    private fun applyRemembered() = settings { host ->
        assertTrue(host.findViewById<CheckBox>(R.id.model_key_remember).isChecked)
        assertTrue(host.findViewById<TextView>(R.id.model_apply).performClick())
        assertTrue(vault.exists)
    }

    @Test fun usingAModelRemembersTheKeyEncryptedAndReusesIt() = withSession(keySession()) {
        applyRemembered()
        val saved = requireNotNull(memory.savedModel())
        assertEquals(first, saved.baseUrl)
        assertEquals(ModelResume.KEY, saved.resume)
        noKeyInPreferences()
        assertFalse(context.noBackupFilesDir.resolve("model_key").readText().contains("sk-test-123"))
        val reopened = requireNotNull(memory.openKey(vault, saved))
        assertEquals("sk-test-123", reopened.config.token)
        assertEquals(first, reopened.config.baseUrl)
        assertEquals(ScreenAccess.GOAL, reopened.access)
        ModelSession.current = reopened
        settings { host ->
            assertEquals("sk-test-123", host.findViewById<EditText>(R.id.model_token).text.toString())
            assertTrue(host.findViewById<CheckBox>(R.id.model_key_remember).isChecked)
        }
    }

    @Test fun turningRememberOffForgetsTheStoredKey() = withSession(keySession()) {
        applyRemembered()
        settings { host ->
            val remember = host.findViewById<CheckBox>(R.id.model_key_remember)
            remember.performClick()
            assertFalse(remember.isChecked)
            assertFalse(vault.exists)
            assertTrue(host.findViewById<View>(android.R.id.content).allText()
                .contains(host.getString(R.string.model_key_forgotten)))
            host.findViewById<TextView>(R.id.model_apply).performClick()
        }
        assertFalse(vault.exists)
        assertEquals(ModelResume.KEY, memory.savedModel()?.resume)
        assertEquals("sk-test-123", ModelSession.current?.config?.token)
        settings { host -> assertFalse(host.findViewById<CheckBox>(R.id.model_key_remember).isChecked) }
    }

    @Test fun aRememberedKeyIsNotSentToANewAddress() = withSession(keySession()) {
        applyRemembered()
        settings { host ->
            host.findViewById<EditText>(R.id.model_url).setText("https://other.example/v1")
            assertTrue(host.findViewById<EditText>(R.id.model_token).text.isEmpty())
            host.findViewById<TextView>(R.id.model_apply).performClick()
        }
        val session = requireNotNull(ModelSession.current)
        assertEquals("https://other.example/v1", session.config.baseUrl)
        assertTrue(session.config.token.isEmpty())
        assertFalse(vault.exists)

        vault.save(ModelProvider.CUSTOM, first, "sk-test-123")
        memory.saveModel(PlannerConfig("https://other.example/v1", "test", "sk-test-123"), null)
        assertNull(memory.openKey(vault, requireNotNull(memory.savedModel())))
        assertFalse(vault.exists)
        assertFalse(memory.contains(KEY_LOST))
    }

    @Test fun aKeyThatCannotBeUnlockedIsDroppedAndAskedForAgain() = withSession(null) {
        val config = PlannerConfig(first, "test", "sk-test-123")
        memory.saveModel(config, null)
        assertTrue(vault.save(config.provider, config.baseUrl, config.token))
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("freedive_model_key")
        assertNull(memory.openKey(vault, requireNotNull(memory.savedModel())))
        assertFalse(vault.exists)
        assertTrue(memory.getBoolean(KEY_LOST, false))
        settings { host ->
            assertNull(ModelSession.current)
            val key = host.findViewById<EditText>(R.id.model_token)
            assertTrue(key.text.isEmpty() && key.hasFocus())
            assertTrue(host.findViewById<View>(android.R.id.content).allText()
                .contains(host.getString(R.string.model_key_lost)))
            key.setText("sk-test-123")
            host.findViewById<View>(R.id.model_apply).performClick()
        }
        assertFalse(memory.contains(KEY_LOST))
        assertTrue(vault.exists)
        noKeyInPreferences()
    }

    @Test fun forgetModelDeletesTheStoredKey() = withSession(keySession()) {
        applyRemembered()
        settings { host -> assertTrue(host.findViewById<View>(R.id.model_reset).performClick()) }
        assertNull(ModelSession.current)
        assertNull(memory.savedModel())
        assertFalse(vault.exists)
    }

    private fun View.allText(): String = when (this) {
        is TextView -> text.toString()
        is android.view.ViewGroup -> (0 until childCount).joinToString("\n") { getChildAt(it).allText() }
        else -> ""
    }
}
