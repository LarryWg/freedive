package dev.freedive

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.AnimationDrawable
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.CompoundButton
import android.widget.Switch
import android.widget.TextView
import androidx.core.content.edit
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.math.roundToInt

class PipHomeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val before = ModelSession.current
    private val model = ModelSession(PlannerConfig("https://one.example/v1", "material"), null)
    private var host: Activity? = null

    @After fun restore() {
        instrumentation.runOnMainSync {
            host?.finish()
            ModelSession.current = before
        }
    }

    private fun open(intent: Intent, check: Activity.() -> Unit) {
        val launched = instrumentation.startActivitySync(
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        val activity = instrumentation.afterPipSetup(launched)
        host = activity
        activity.awaitCommandFocus()
        instrumentation.runOnMainSync {
            assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
            activity.check()
        }
    }

    @Test fun oneLauncherOpensHomeAndIgnoresIncomingGoals() {
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
        val entries = context.packageManager.queryIntentActivities(main, 0)
        assertEquals(ControlActivity::class.java.name, entries.single().activityInfo.name)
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

    @Test fun emptyHomePromptKeepsSendVisibleButInactive() {
        open(Intent(context, ControlActivity::class.java)) {
            val field = findViewById<EditText>(R.id.model_prompt)
            val send = findViewById<View>(R.id.model_ask)
            val stop = findViewById<View>(R.id.model_stop)
            fun checkSend(enabled: Boolean) {
                assertTrue(send.isShown && !stop.isShown)
                assertEquals(enabled, send.isEnabled)
                assertEquals(if (enabled) 1f else 0.45f, send.alpha, 0.01f)
            }
            checkSend(false)
            field.setText("   ")
            checkSend(false)
            field.setText("Open the clock")
            checkSend(true)
            field.text.clear()
            checkSend(false)
        }
    }

    @Test fun theFirstRunModelHintOpensTheModelPicker() = firstRunPicker(R.id.control_model_status)

    @Test fun aTypedQuestionBeforeSetupOffersAModelAndKeepsTheDraft() = firstRunPicker(R.id.model_ask)

    private fun firstRunPicker(action: Int) {
        assumeTrue(ControlService.connected == null)
        val question = "Why are leaves green?"
        ModelSession.current = null
        val monitor = instrumentation.addMonitor(ModelSettings::class.java.name, null, false)
        try {
            open(Intent(context, ControlActivity::class.java)) {
                assertEquals(getString(R.string.pip_setup_hint), findViewById<TextView>(R.id.control_model_status).text)
                findViewById<EditText>(R.id.model_prompt).setText(question)
                findViewById<View>(action).performClick()
            }
            val picker = checkNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 3000)) {
                "The first-run action did not open the model picker"
            }
            picker.awaitCommandFocus()
            instrumentation.runOnMainSync { picker.finish() }
            val home = checkNotNull(host)
            home.awaitCommandFocus()
            instrumentation.runOnMainSync {
                assertEquals(question, home.findViewById<EditText>(R.id.model_prompt).text.toString())
                assertNull(ModelSession.current)
                assertNull(ControlService.connected)
            }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test fun modelOnlyHomeDistinguishesLocalProcessingFromSharing() {
        assumeTrue(ControlService.connected == null)
        fun checkSummary(session: ModelSession, message: Int) {
            ModelSession.current = session
            open(Intent(context, ControlActivity::class.java)) {
                assertNull(ControlService.connected)
                assertEquals(getString(message), findViewById<TextView>(R.id.control_model_status).text.toString())
                assertEquals(getString(message), findViewById<View>(R.id.model_ask).stateDescription)
                assertEquals(0, session.requests)
            }
        }
        checkSummary(model, R.string.pip_no_access)
        checkSummary(ModelSession(PlannerConfig.phone(), null), R.string.model_on_phone)
    }

    @Test fun portraitPausesOutsideTheScrollViewportAndResumesOnReturn() {
        val motion = ValueAnimator.areAnimatorsEnabled()
        assumeTrue(context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT)
        lateinit var page: ScrollView
        lateinit var answer: TextView
        lateinit var portrait: PipPortrait
        lateinit var art: ImageView
        fun View.descendants(): List<View> = if (this is ViewGroup) {
            (0 until childCount).flatMap { listOf(getChildAt(it)) + getChildAt(it).descendants() }
        } else emptyList()
        open(Intent(context, ControlActivity::class.java)) {
            answer = findViewById(R.id.model_status)
            page = generateSequence(answer.parent) { it.parent }.filterIsInstance<ScrollView>().first()
            portrait = page.descendants().filterIsInstance<PipPortrait>().single()
            art = portrait.descendants().filterIsInstance<ImageView>().first()
        }
        fun matches(visible: Boolean): Boolean {
            var matched = false
            instrumentation.runOnMainSync {
                val blinking = (art.drawable as? AnimationDrawable)?.isRunning == true
                val moving = visible && motion
                val bounds = Rect()
                val inView = portrait.getLocalVisibleRect(bounds)
                matched = inView == visible && (!visible || bounds.height() == portrait.height) &&
                    blinking == moving && (art.scaleY != 1f) == moving
            }
            return matched
        }
        assertTrue("Initial portrait motion did not follow system settings", waitUntil(2500) { matches(true) })
        if (!motion) assertTrue(holds(300) { matches(true) })
        // The transcript automatically follows a new answer.
        instrumentation.runOnMainSync { answer.text = "Another line of the answer\n".repeat(80) }
        assertTrue("The clipped portrait kept animating", waitUntil(1500) { matches(false) })
        assertTrue(holds(300) { matches(false) })
        instrumentation.runOnMainSync { page.scrollTo(0, 0) }
        assertTrue("Portrait motion did not match after scrolling", waitUntil(2500) { matches(true) })
        if (!motion) assertTrue(holds(300) { matches(true) })
    }

    @Test fun settingsGroupsHaveLargeTargetsAndNoSwitches() {
        ModelSession.current = model
        open(Intent(context, PipSettings::class.java)) {
            val minimum = (resources.displayMetrics.density * 48).roundToInt()
            for (id in listOf(R.id.pip_phone_settings, R.id.control_model, R.id.pip_sharing, R.id.pip_voice_settings,
                R.id.pip_appearance, R.id.pip_skills, R.id.pip_entries)) {
                val action = findViewById<View>(id)
                assertTrue(action.isShown && action.isClickable && action.filterTouchesWhenObscured)
                assertTrue(action.isFocusable && action.height >= minimum && action.width >= minimum)
            }
            fun containsSwitch(view: View): Boolean = view is Switch ||
                (view is ViewGroup && (0 until view.childCount).any { containsSwitch(view.getChildAt(it)) })
            assertFalse(containsSwitch(window.decorView))
            assertFalse(agentScreenAccess)
        }
    }

    @Test fun sharingNamesTheCustomServerWithoutItsPathOrKey() {
        val config = PlannerConfig("https://inference.example:9443/restricted-team/v1", "material", "test-secret")
        val session = ModelSession(config, null)
        ModelSession.current = session
        open(Intent(context, ScreenSharing::class.java)) {
            val recipient = findViewById<TextView>(R.id.pip_recipient)
            for (text in listOf(recipient.text.toString(), session.description(context))) {
                assertTrue(text.contains("inference.example:9443"))
                assertFalse(text.contains("restricted-team"))
                assertFalse(text.contains("test-secret"))
            }
            assertTrue(findViewById<CompoundButton>(R.id.agent_goal).isChecked)
            assertFalse(agentScreenAccess)
            assertEquals(0, session.requests)
        }
    }

    @Test fun screenSharingRequiresAModelAndGivesOneChoiceAtATime() {
        ModelSession.current = null
        open(Intent(context, ScreenSharing::class.java)) {
            assertNull(findViewById<View>(R.id.agent_screen_access))
            assertNull(findViewById<View>(R.id.agent_vision))
            assertTrue(findViewById<View>(R.id.control_model).isEnabled)
        }
        ModelSession.current = model
        open(Intent(context, ScreenSharing::class.java)) {
            val goal = findViewById<CompoundButton>(R.id.agent_goal)
            val agent = findViewById<CompoundButton>(R.id.agent_screen_access)
            val images = findViewById<CompoundButton>(R.id.agent_vision)
            val recognition = findViewById<CompoundButton>(R.id.agent_recognize)
            fun selected(row: CompoundButton) {
                assertEquals(row, listOf(goal, agent, images).single { it.isChecked })
                assertEquals(row !== goal, agentScreenAccess)
                assertEquals(row === images, agentVision)
            }
            selected(goal)
            assertFalse(recognition.isShown || model.recognizeText)
            assertEquals(model.config.supportsVision, images.isEnabled)
            if (images.isEnabled) {
                images.performClick()
                selected(images)
                assertTrue(recognition.isShown)
                assertFalse(recognition.isChecked || model.recognizeText)
                recognition.performClick()
                assertTrue(model.recognizeText)
                agent.performClick()
                selected(agent)
                assertFalse(recognition.isShown || model.recognizeText)
                images.performClick()
                assertFalse(recognition.isChecked || model.recognizeText)
                recognition.performClick()
            }
            goal.performClick()
            selected(goal)
            assertFalse(model.recognizeText || recognition.isChecked)
            agent.performClick()
            selected(agent)
            val replacement = ModelSession(model.config, null)
            ModelSession.current = replacement
            images.performClick()
            assertFalse(agentScreenAccess || agentVision)
            assertEquals(0, replacement.requests)
        }
    }

    @Test fun onlyOnDeviceProcessingStartsWithScreenTextAndAllowsOptingOut() {
        val local = ModelSession(PlannerConfig.phone(), null)
        ModelSession.current = local
        open(Intent(context, ScreenSharing::class.java)) {
            assertTrue(findViewById<CompoundButton>(R.id.agent_screen_access).isChecked)
            assertFalse(agentVision || agentLive || earlyPlanning || local.recognizeText)
            findViewById<View>(R.id.agent_goal).performClick()
            assertFalse(agentScreenAccess)
        }
        open(Intent(context, ScreenSharing::class.java)) {
            assertTrue(findViewById<CompoundButton>(R.id.agent_goal).isChecked)
        }
        ModelSession.current = model
        assertFalse(context.agentScreenAccess || context.agentVision)
        assertEquals(0, local.requests + model.requests)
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

    @Test fun quickNavigationDefaultsOnAndPreservesAnExplicitOptOut() {
        val preferences = context.pipOptions
        val saved = preferences.all
        fun select(current: Int, next: Int) {
            open(Intent(context, PhoneControls::class.java)) {
                findViewById<View>(R.id.pip_navigation).performClick()
            }
            val dialog = checkNotNull(waitFor(4000) {
                var root: View? = null
                instrumentation.runOnMainSync {
                    root = WindowInspector.getGlobalWindowViews().singleOrNull {
                        it.hasWindowFocus() && it.findViewById<View>(next) != null
                    }
                }
                root
            })
            instrumentation.runOnMainSync {
                assertTrue(dialog.findViewById<CompoundButton>(current).isChecked)
                dialog.findViewById<View>(next).performClick()
            }
        }
        try {
            preferences.edit {
                remove("quick_navigation")
                remove("classic_planner")
            }
            assertTrue(context.quickNavigation)
            ModelSession.current = model
            select(R.id.screen_quick, R.id.pip_review_steps)
            assertFalse(context.quickNavigation)
            ModelSession.current = null
            select(R.id.pip_review_steps, R.id.screen_quick)
            assertTrue(context.quickNavigation)
        } finally {
            preferences.edit {
                for (key in listOf("quick_navigation", "classic_planner")) {
                    val value = saved[key] as? Boolean
                    if (value == null) remove(key) else putBoolean(key, value)
                }
            }
            context.flushControlOptions()
        }
    }

    @Test fun planningWhileListeningNeedsSeparateConsentAndStopsWhenAccessChanges() {
        val grant = JSONObject().put("scope", "resource.invoke chatgpt.tokens.use.direct")
            .put("access_token", "example").put("token_type", "Bearer").put("expires_in", 3600)
        val chat = ModelProvider.CHATGPT
        val config = PlannerConfig(chat.url, "demo", provider = chat, account = ProviderAccount.chatGpt("test", grant))
        val session = ModelSession(config, null)
        val previousQuick = context.quickNavigation
        val previousFollowUp = context.followUpVoiceEnabled
        val previousInterrupt = context.interruptibleVoiceEnabled
        try {
            ModelSession.current = session
            context.followUpVoiceEnabled = false
            context.quickNavigation = true
            context.earlyPlanning = true
            assertFalse(context.earlyPlanning)
            assertNull(session.predictionClient())
            open(Intent(context, VoiceSettings::class.java)) {
                val early = findViewById<CompoundButton>(R.id.agent_early_planning)
                assertTrue(early.isShown && !early.isEnabled)
            }
            context.agentScreenAccess = true
            open(Intent(context, VoiceSettings::class.java)) {
                val early = findViewById<CompoundButton>(R.id.agent_early_planning)
                assertTrue(early.isEnabled && !early.isChecked)
                agentLive = true
                assertFalse(agentLive)
                for (change in listOf<() -> Unit>({ early.performClick() }, { quickNavigation = false },
                    { agentScreenAccess = false }, { findViewById<View>(R.id.pip_follow_up_voice).performClick() })) {
                    early.performClick()
                    assertTrue(earlyPlanning)
                    val client = requireNotNull(session.predictionClient())
                    change()
                    assertFalse(earlyPlanning)
                    assertNull(session.predictionClient())
                    assertEquals(PlannerError.CANCELLED, client.plan("").error)
                    quickNavigation = true
                    agentScreenAccess = true
                    findViewById<View>(R.id.pip_push_to_talk).performClick()
                    assertTrue(early.isEnabled && !early.isChecked)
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
            context.followUpVoiceEnabled = previousFollowUp
            context.interruptibleVoiceEnabled = previousInterrupt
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
        open(Intent(context, ScreenSharing::class.java)) {
            assertTrue(findViewById<CompoundButton>(R.id.agent_live).isChecked)
            assertNull(findViewById<View>(R.id.agent_early_planning))
            findViewById<View>(R.id.agent_goal).performClick()
            assertFalse(agentLive || agentScreenAccess)
            assertFalse(findViewById<View>(R.id.agent_live).isShown)
        }
    }

    @Test fun differentAccountOnTheSameModelStartsWithGoalOnly() {
        fun session(key: String) = ModelSession(PlannerConfig("https://one.example/v1", "material", key), null)
        ModelSession.current = session("first")
        open(Intent(context, ScreenSharing::class.java)) {
            val images = findViewById<View>(R.id.agent_vision)
            if (images.isEnabled) images.performClick() else findViewById<View>(R.id.agent_screen_access).performClick()
            assertTrue(agentScreenAccess)
        }
        ModelSession.current = session("second")
        open(Intent(context, ScreenSharing::class.java)) {
            assertTrue(findViewById<CompoundButton>(R.id.agent_goal).isChecked)
            assertFalse(agentScreenAccess || agentVision)
        }
    }
}
