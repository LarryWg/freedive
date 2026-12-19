package dev.freedive

import android.app.Activity
import android.content.Intent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.Switch
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class PipHomeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val before = ModelSession.current
    private val model = ModelSession(PlannerConfig("https://one.example/v1", "material"), null)
    private var host: Activity? = null
    private val seen = context.setupSeen

    @After fun restore() {
        instrumentation.runOnMainSync {
            host?.finish()
            ModelSession.current = before
        }
        context.setupSeen = seen
    }

    private fun open(intent: Intent, check: Activity.() -> Unit) {
        val activity = instrumentation.startActivitySync(
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        host = activity
        activity.awaitCommandFocus()
        instrumentation.runOnMainSync {
            assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            activity.check()
        }
    }

    @Test fun oneLauncherOpensHomeAndIgnoresIncomingGoals() {
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
        val entries = context.packageManager.queryIntentActivities(main, 0)
        assertEquals(ControlActivity::class.java.name, entries.single().activityInfo.name)
        context.setupSeen = true
        val launch = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
        open(launch.putExtra(Intent.EXTRA_TEXT, "Search for lupins").putExtra("goal", "Open camera")) {
            assertTrue(findViewById<EditText>(R.id.model_prompt).text.isEmpty())
            val minimum = (resources.displayMetrics.density * 48).roundToInt()
            val actions = listOf(R.id.model_prompt, R.id.control_model, R.id.control_toggle, R.id.control_model_status,
                R.id.pip_settings, R.id.pip_mic, R.id.model_ask)
            for (id in actions) {
                val action = findViewById<View>(id)
                assertTrue(action.isShown && action.filterTouchesWhenObscured)
                assertTrue(resources.getResourceEntryName(id), action.width >= minimum && action.height >= minimum)
            }
        }
    }

    @Test fun screenSharingRequiresASelectionAndVisionRequiresScreenSharing() {
        ModelSession.current = null
        open(Intent(context, PipSettings::class.java)) {
            assertFalse(findViewById<Switch>(R.id.agent_screen_access).isEnabled)
            assertFalse(findViewById<Switch>(R.id.agent_vision).isEnabled)
        }
        ModelSession.current = model
        context.agentScreenAccess = false
        open(Intent(context, PipSettings::class.java)) {
            val agent = findViewById<Switch>(R.id.agent_screen_access)
            val images = findViewById<Switch>(R.id.agent_vision)
            assertFalse(agent.isChecked || images.isChecked || images.isEnabled)
            agent.performClick()
            assertTrue(agentScreenAccess)
            assertFalse(agentVision)
            assertEquals(model.config.supportsVision, images.isEnabled)
            if (images.isEnabled) {
                images.performClick()
                assertTrue(agentVision)
            }
            agent.performClick()
            assertFalse(images.isChecked || images.isEnabled || agentVision || agentScreenAccess)
        }
    }

    @Test fun changingProvidersAndForgettingDoNotCarryAccess() {
        ModelSession.current = model
        context.agentScreenAccess = true
        context.agentVision = true
        ModelSession.current = ModelSession(PlannerConfig("https://two.example/v1", "material"), null)
        assertFalse(context.agentScreenAccess || context.agentVision)
        ModelSession.current = model
        open(Intent(context, ModelSettings::class.java)) {
            findViewById<View>(R.id.model_reset).performClick()
            assertNull(ModelSession.current)
        }
        ModelSession.current = model
        assertFalse(context.agentScreenAccess || context.agentVision)
    }

    @Test fun planningWhileListeningNeedsSeparateConsentAndStopsWhenAccessChanges() {
        val grant = JSONObject().put("scope", "resource.invoke chatgpt.tokens.use.direct")
            .put("access_token", "example").put("token_type", "Bearer").put("expires_in", 3600)
        val chat = ModelProvider.CHATGPT
        val config = PlannerConfig(chat.url, "demo", provider = chat, account = ProviderAccount.chatGpt("test", grant))
        val session = ModelSession(config, null)
        val previousQuick = context.quickNavigation
        try {
            ModelSession.current = session
            context.quickNavigation = true
            context.earlyPlanning = true
            assertFalse(context.earlyPlanning)
            assertNull(session.predictionClient())
            open(Intent(context, PipSettings::class.java)) {
                val agent = findViewById<Switch>(R.id.agent_screen_access)
                val early = findViewById<Switch>(R.id.agent_early_planning)
                val quick = findViewById<Switch>(R.id.screen_quick)
                assertFalse(findViewById<Switch>(R.id.agent_live).isShown)
                assertTrue(early.isShown && !early.isEnabled)
                agent.performClick()
                assertTrue(early.isEnabled && !early.isChecked)
                agentLive = true
                assertFalse(agentLive)
                for (switch in listOf(early, quick, agent)) {
                    early.performClick()
                    assertTrue(earlyPlanning)
                    val client = requireNotNull(session.predictionClient())
                    switch.performClick()
                    assertFalse(earlyPlanning || early.isChecked)
                    assertNull(session.predictionClient())
                    // An empty goal never reaches a provider, even if cancellation fails.
                    assertEquals(PlannerError.CANCELLED, client.plan("").error)
                    if (switch !== early) switch.performClick()
                    assertFalse(earlyPlanning)
                }
                early.performClick()
                val client = requireNotNull(session.predictionClient())
                ModelSession.current = ModelSession(config, null)
                agentScreenAccess = true
                assertFalse(earlyPlanning)
                assertNull(session.predictionClient())
                assertEquals(PlannerError.CANCELLED, client.plan("").error)
            }
        } finally {
            context.quickNavigation = previousQuick
        }
    }

    @Test fun realtimeConsentDoesNotEnableChatGptPredictions() {
        val session = ModelSession(PlannerConfig("http://127.0.0.1:1234/v1", "realtime/demo"), null)
        ModelSession.current = session
        context.agentScreenAccess = true
        context.agentLive = true
        context.earlyPlanning = true
        assertTrue(context.agentLive)
        assertFalse(context.earlyPlanning)
        assertNull(session.predictionClient())
        open(Intent(context, PipSettings::class.java)) {
            assertTrue(findViewById<Switch>(R.id.agent_live).isChecked)
            assertFalse(findViewById<Switch>(R.id.agent_early_planning).isShown)
        }
    }

    @Test fun differentAccountOnTheSameModelStartsWithGoalOnly() {
        fun session(key: String) = ModelSession(PlannerConfig("https://one.example/v1", "material", key), null)
        ModelSession.current = session("first")
        open(Intent(context, PipSettings::class.java)) {
            val text = findViewById<Switch>(R.id.agent_screen_access)
            val images = findViewById<Switch>(R.id.agent_vision)
            if (!text.isChecked) text.performClick()
            if (images.isEnabled && !images.isChecked) images.performClick()
            assertTrue(agentScreenAccess)
        }
        ModelSession.current = session("second")
        open(Intent(context, PipSettings::class.java)) {
            assertFalse(findViewById<Switch>(R.id.agent_screen_access).isChecked)
            assertFalse(findViewById<Switch>(R.id.agent_vision).isChecked)
        }
    }
}
