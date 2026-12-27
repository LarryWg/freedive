package dev.freedive

import android.app.Activity
import android.content.Intent
import android.view.View
import android.widget.RadioButton
import androidx.core.content.edit
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSettingsTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val previous = ModelSession.current
    private val saved = context.pipOptions.all
    private var host: Activity? = null

    @After fun restore() {
        inst.runOnMainSync {
            host?.finish()
            ModelSession.current = previous
            context.pipOptions.edit {
                for (key in listOf("follow_up_voice", "interruptible_voice")) {
                    val enabled = saved[key] as? Boolean
                    if (enabled == null) remove(key) else putBoolean(key, enabled)
                }
            }
        }
        context.flushControlOptions()
    }

    private fun open(model: ModelSession, check: Activity.() -> Unit) {
        ModelSession.current = model
        val page = inst.startActivitySync(Intent(context, VoiceSettings::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        host = page
        page.awaitCommandFocus()
        inst.runOnMainSync { page.check() }
    }

    @Test fun oneListeningChoiceAtATimeAndNoConsentFromAStaleTap() {
        context.pipOptions.edit {
            remove("follow_up_voice")
            remove("interruptible_voice")
        }
        val config = PlannerConfig("https://example.test/v1", "demo")
        open(ModelSession(config, null)) {
            val tap = findViewById<RadioButton>(R.id.pip_push_to_talk)
            val after = findViewById<RadioButton>(R.id.pip_follow_up_voice)
            val during = findViewById<RadioButton>(R.id.pip_voice_interrupt)
            val choices = listOf(tap, after, during)
            assertTrue(choices.all { it.isShown && it.filterTouchesWhenObscured })
            fun selected(row: RadioButton) {
                assertEquals(row, choices.single { it.isChecked })
                assertEquals(row !== tap, followUpVoiceEnabled)
                assertEquals(row === during, interruptibleVoiceEnabled)
            }
            selected(tap)
            during.performClick()
            selected(during)
            after.performClick()
            selected(after)
            tap.performClick()
            selected(tap)
            ModelSession.current = ModelSession(config, null)
            during.performClick()
            selected(tap)
            assertEquals(0, ModelSession.current?.requests)
        }
    }

    @Test fun realtimeModelHidesUnsupportedChoicesAndPreservesVoicePreferences() {
        val session = ModelSession(PlannerConfig("http://127.0.0.1:1234/v1", "realtime/demo"), null)
        context.pipOptions.edit { putBoolean("follow_up_voice", true) }
        open(session) {
            assertTrue(findViewById<View>(R.id.pip_mic).isShown)
            assertTrue(findViewById<View>(R.id.live_sessions).isShown)
            assertFalse(findViewById<View>(R.id.pip_follow_up_voice).isShown)
            assertFalse(findViewById<View>(R.id.pip_voice_interrupt).isShown)
            assertFalse(findViewById<View>(R.id.agent_early_planning).isShown)
            assertTrue(followUpVoiceEnabled)
            assertFalse(agentLive)
        }
    }
}
