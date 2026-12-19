package dev.freedive

import android.app.Activity
import android.app.UiAutomation
import android.content.Intent
import android.widget.Switch
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class SpokenFeedbackDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val before = context.speakAnswers
    private var host: Activity? = null

    @After fun restore() {
        instrumentation.runOnMainSync {
            host?.finish()
            context.speakAnswers = before
        }
    }

    @Test fun settingIsOffUntilTurnedOn() {
        context.speakAnswers = false
        val activity = instrumentation.startActivitySync(Intent(context, PipSettings::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        host = activity
        activity.awaitCommandFocus()
        instrumentation.runOnMainSync {
            val speak = activity.findViewById<Switch>(R.id.pip_speak)
            assertFalse(speak.isChecked)
            speak.performClick()
            assertTrue(speak.isChecked && context.speakAnswers)
            speak.performClick()
            assertFalse(speak.isChecked || context.speakAnswers)
        }
    }

    @Test fun stopSilencesPip() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("controlVoice") == "true")
        val config = Configurator.getInstance()
        val flags = config.uiAutomationFlags
        config.uiAutomationFlags = flags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        val control = try {
            UiDevice.getInstance(instrumentation).awaitControl()
        } finally {
            config.uiAutomationFlags = flags
        }
        context.speakAnswers = true
        instrumentation.runOnMainSync {
            val speaker = control.speaker
            speaker.say(SpokenEvent.Ended(PipMood.DONE))
            control.showHandle()
            assertFalse(speaker.speaking)
            speaker.say(SpokenEvent.Review)
            speaker.stop()
            assertFalse(speaker.speaking)
            speaker.say(SpokenEvent.Answer("me@example.test"))
            assertFalse(speaker.speaking)
        }
    }
}
