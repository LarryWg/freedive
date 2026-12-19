package dev.freedive

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.SystemClock
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.MotionEvent
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.MonitoringInstrumentation
import androidx.test.runner.intercepting.SingleActivityFactory
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class VoiceStopTest {
    private class Input(private val deferLocale: Boolean = false) : VoiceInput {
        lateinit var events: VoiceInput.Listener
        var language: String? = null
        var cancellations = 0
        var failCancellation = false
        var releases = 0
        var starts = 0
        lateinit var onLocale: (SpeechSupport) -> Unit

        override fun checkLocale(languageTag: String?, result: (SpeechSupport) -> Unit) {
            onLocale = result
            if (!deferLocale) result(SpeechSupport.LEGACY)
        }

        override fun listen(listener: VoiceInput.Listener, languageTag: String?) {
            starts++
            events = listener
            language = languageTag
        }

        override fun cancel() {
            cancellations++
            if (::events.isInitialized) events.result("Open camera")
            if (failCancellation) throw IllegalStateException("Recognizer disconnected")
        }

        override fun destroy() {
            releases++
        }

        fun deliverLateResult() {
            assertEquals(1, cancellations)
            assertEquals(1, releases)
            events.partial("Open")
            events.result("Open camera")
            events.timeout()
        }
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation() as MonitoringInstrumentation
    private val context = instrumentation.targetContext
    private val previous = VoicePreference.language
    private lateinit var activity: MainActivity
    private lateinit var latest: Input
    private var deferLocale = false
    private val command get() = activity.findViewById<EditText>(R.id.command)
    private val status get() = activity.findViewById<TextView>(R.id.status).text.toString()
    private val confirm get() = activity.findViewById<View>(R.id.confirm)

    private fun reefSelected(): Boolean {
        val views = ArrayList<View>()
        activity.window.decorView.findViewsWithText(views, "Reef", View.FIND_VIEWS_WITH_TEXT)
        return views.single { it.id == R.id.practice_label }.isSelected
    }

    @Before fun launch() {
        // The substitute lives only in the test process. Android grants no permission.
        val factory = object : SingleActivityFactory<MainActivity>(MainActivity::class.java) {
            override fun create(intent: Intent) = object : MainActivity() {
                override val voice by lazy { LocalVoice(this::getString) { Input(deferLocale).also { latest = it } } }

                override fun checkSelfPermission(permission: String): Int =
                    if (permission == Manifest.permission.RECORD_AUDIO) PackageManager.PERMISSION_GRANTED
                    else super.checkSelfPermission(permission)
            }
        }
        instrumentation.interceptActivityUsing(factory)
        try {
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            activity = instrumentation.startActivitySync(intent) as MainActivity
        } finally {
            instrumentation.useDefaultInterceptingActivityFactory()
        }
        instrumentation.waitForIdleSync()
    }

    @After fun close() = instrumentation.runOnMainSync {
        VoicePreference.language = previous
        if (::activity.isInitialized) activity.finish()
    }

    private fun tap(id: Int) {
        assertTrue(activity.findViewById<View>(id).performClick())
    }

    @Test fun tappingSpeakAgainDoesNotRestartAfterFailedTeardown() = instrumentation.runOnMainSync {
        tap(R.id.speak)
        val old = latest
        assertEquals(1, old.starts)
        old.failCancellation = true

        tap(R.id.speak)
        old.deliverLateResult()

        assertTrue(latest === old)
        assertFalse(activity.voice.isListening)
        assertEquals(context.getString(R.string.voice_error_recognition), status)
        assertTrue(command.text.isEmpty())
        assertFalse(confirm.isEnabled)
    }

    @Test fun tappingSpeakAgainRestartsWhenTeardownSucceeds() = instrumentation.runOnMainSync {
        tap(R.id.speak)
        val old = latest

        tap(R.id.speak)
        old.deliverLateResult()

        assertTrue(latest !== old)
        assertEquals(1, latest.starts)
        assertTrue(activity.voice.isListening)
        assertEquals(context.getString(R.string.voice_listening), status)
        assertTrue(command.text.isEmpty())
        assertFalse(confirm.isEnabled)
    }

    @Test fun stopCancelsTheSelectedLanguageCheckBeforeTheMicrophoneStarts() {
        instrumentation.runOnMainSync {
            deferLocale = true
            VoicePreference.language = SpeechLanguage.MANDARIN
            tap(R.id.speak)
            val cancelled = latest
            assertEquals(0, cancelled.starts)
            tap(R.id.stop)
            cancelled.onLocale(SpeechSupport.INSTALLED)
            assertEquals(0, cancelled.starts)
            assertEquals(1, cancelled.releases)
            assertTrue(command.text.isEmpty())
            assertFalse(confirm.isEnabled)
        }
    }

    @Test fun customLanguageRequiresAValidCodeAndNeverStartsListeningUntilSpeak() {
        val device = UiDevice.getInstance(instrumentation)
        val positive = By.res("android", "button1")
        val field = By.res(context.packageName, "speech_code")
        instrumentation.runOnMainSync {
            tap(R.id.language)
        }
        checkNotNull(device.wait(Until.findObject(positive), 5000)).click()
        checkNotNull(device.wait(Until.findObject(field), 5000)).text = "fr_CA"
        checkNotNull(device.wait(Until.findObject(positive), 5000)).click()
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.voice_code_error))), 5000))
        instrumentation.runOnMainSync {
            assertEquals(previous, VoicePreference.language)
            assertFalse(::latest.isInitialized)
        }
        checkNotNull(device.wait(Until.findObject(field), 5000)).text = "fr-ca"
        checkNotNull(device.wait(Until.findObject(positive), 5000)).click()
        assertTrue(device.wait(Until.gone(field), 5000))
        instrumentation.runOnMainSync {
            assertEquals("fr-CA", VoicePreference.language.tag)
            assertFalse(::latest.isInitialized)
            tap(R.id.speak)
            assertEquals("fr-CA", latest.language)
            latest.events.error(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
            latest.deliverLateResult()
            assertEquals(context.getString(R.string.voice_error_language_unavailable), status)
            assertFalse(confirm.isEnabled)
            assertTrue(command.text.isEmpty())
        }
    }

    @Test fun phoneLanguageSearchWorksWhenNoSpeechEngineExists() {
        val device = UiDevice.getInstance(instrumentation)
        val picker = CommandDialogs(activity, { error("Unexpected command") }, { false }, {})
        val field = By.res(context.packageName, "speech_code")
        val row = By.res(context.packageName, "speech_row").textEndsWith("ja-JP")
        try {
            instrumentation.runOnMainSync { picker.language(available = false) {} }
            checkNotNull(device.wait(Until.findObject(By.res("android", "button1")), 5000)).click()
            checkNotNull(device.wait(Until.findObject(field), 5000)).text = "ja-JP"
            checkNotNull(device.wait(Until.findObject(row), 5000)).click()
            assertTrue(device.wait(Until.gone(field), 5000))
            instrumentation.runOnMainSync {
                assertEquals("ja-JP", VoicePreference.language.tag)
                assertFalse(::latest.isInitialized)
            }
        } finally {
            instrumentation.runOnMainSync { picker.dismiss() }
        }
    }

    @Test fun openingTheLanguageMenuStopsSpeechAndCancelKeepsTheSelection() {
        val device = UiDevice.getInstance(instrumentation)
        instrumentation.runOnMainSync {
            tap(R.id.speak)
            latest.events.partial("Open camera")
            tap(R.id.language)
            latest.deliverLateResult()
            assertTrue(command.text.isEmpty())
            assertFalse(confirm.isEnabled)
        }
        val cancel = By.res("android", "button2")
        checkNotNull(device.wait(Until.findObject(cancel), 5000)).click()
        assertTrue(device.wait(Until.gone(cancel), 5000))
        instrumentation.runOnMainSync {
            assertEquals(previous, VoicePreference.language)
            assertEquals(context.getString(R.string.preview_first), status)
        }
    }

    @Test fun recognitionIntentUsesOnlyTheSelectedLanguageOrTheDeviceDefault() {
        val intent = speechIntent("sr-Latn-RS")
        assertEquals("sr-Latn-RS", intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        assertFalse(speechIntent(null).hasExtra(RecognizerIntent.EXTRA_LANGUAGE))
    }

    @Test fun pillShowsSeparateStopAndProgressBeforeRecognitionIsReady() {
        lateinit var pill: VoicePill
        val input = Input()
        val finals = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val voice = LocalVoice(context::getString) { input }
        instrumentation.runOnMainSync {
            pill = VoicePill(activity).apply {
                cancel = {
                    voice.cancel()
                    reset()
                }
                begin()
            }
            val content = FrameLayout(activity)
            content.addView(pill, FrameLayout.LayoutParams(pill.preferredWidth, FrameLayout.LayoutParams.WRAP_CONTENT))
            activity.setContentView(content)
            voice.start(pill, pill::partial, finals::add, errors::add)
        }
        instrumentation.waitForIdleSync()
        lateinit var startupStop: Rect
        instrumentation.runOnMainSync {
            val stop = pill.findViewById<ImageButton>(R.id.pill_stop)
            val progress = pill.findViewById<View>(R.id.pill_meter)
            startupStop = Rect()
            val progressBounds = Rect()
            assertTrue(stop.isShown && stop.isClickable && stop.drawable != null)
            assertTrue(stop.getGlobalVisibleRect(startupStop))
            assertTrue(progress.getGlobalVisibleRect(progressBounds))
            assertFalse(Rect.intersects(startupStop, progressBounds))
            val hit = Rect(0, 0, stop.width, stop.height)
            pill.offsetDescendantRectToMyCoords(stop, hit)
            val now = SystemClock.uptimeMillis()
            val press = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, hit.exactCenterX(), hit.exactCenterY(), 0)
            try {
                assertTrue(pill.dispatchTouchEvent(press))
            } finally {
                press.recycle()
            }
            input.deliverLateResult()
            assertFalse(voice.isListening)
            assertFalse(pill.isShown)
            assertTrue(finals.isEmpty() && errors.isEmpty())
            pill.begin()
            pill.ready()
        }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            val readyStop = Rect()
            val stop = pill.findViewById<ImageButton>(R.id.pill_stop)
            assertTrue(stop.drawable != null && stop.getGlobalVisibleRect(readyStop))
            assertEquals(startupStop.left, readyStop.left)
            assertEquals(startupStop.right, readyStop.right)
        }
    }

    @Test fun stopDiscardsAPartialAndBothQueuedAndLateResults() {
        instrumentation.runOnMainSync {
            command.setText("Open Tide")
            tap(R.id.preview)
            assertTrue(confirm.isEnabled)
            tap(R.id.speak)
            latest.events.partial("Open Reef")
            assertEquals("Open Reef", status)
            assertTrue(reefSelected())
            assertFalse(confirm.isEnabled)
        }
        val device = UiDevice.getInstance(instrumentation)
        // A short display pins Stop outside the scrolling form.
        val stop = By.pkg(context.packageName).text(context.getString(R.string.stop)).clickable(true).enabled(true)
        checkNotNull(device.wait(Until.findObject(stop), 3000)).click()
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.stopped))), 3000))
        instrumentation.runOnMainSync {
            latest.deliverLateResult()
            assertEquals("Open Tide", command.text.toString())
            assertEquals(context.getString(R.string.stopped), status)
            assertFalse(reefSelected())
            assertFalse(confirm.isEnabled)
        }
    }

    @Test fun onlyTheFinalTranscriptCanPreviewAPersonalPhrase() {
        activity.awaitCommandFocus()
        val phrase = "ਮੇਰਾ ਕੈਲਕੁਲੇਟਰ"
        val target = Destination.CALCULATOR
        val phrases = PersonalPhrases(context)
        assertTrue(phrases.add(phrase, target))
        try {
            assertFalse(phrases.add(phrase, Destination.WIFI))
            assertEquals(target, PersonalPhrases(context)[phrase])
            instrumentation.runOnMainSync {
                activity.findViewById<CheckBox>(R.id.quick_run).isChecked = true
                tap(R.id.speak)
                latest.events.partial(phrase)
                assertFalse(confirm.isEnabled)
                latest.events.result(phrase)
                latest.deliverLateResult()
                assertTrue(confirm.isEnabled)
                assertEquals(context.getString(R.string.handoff_question, target.displayName(context)), status)
                tap(R.id.stop)
                assertFalse(confirm.isEnabled)
            }
        } finally {
            phrases.forget(phrase)
        }
    }

    @Test fun runWhileListeningMustNotLaunchAnOldTimer() {
        activity.awaitCommandFocus()
        instrumentation.runOnMainSync {
            activity.findViewById<CheckBox>(R.id.quick_run).isChecked = true
            command.setText("Timer 5 minutes")
            tap(R.id.speak)
            latest.events.partial("Open Reef")
            tap(R.id.preview)
            latest.deliverLateResult()
            assertFalse(activity.findViewById<View>(R.id.timer_status).isShown)
            assertFalse(confirm.isEnabled)
            assertEquals(context.getString(R.string.stopped), status)
        }
    }

    @Test fun quickRunWaitsForAFinalResultAndIgnoresLateCallbacks() {
        activity.awaitCommandFocus()
        instrumentation.runOnMainSync { checkDirectRun() }
    }

    private fun checkDirectRun() {
        val quick = activity.findViewById<CheckBox>(R.id.quick_run)
        quick.performClick()
        assertTrue(quick.isChecked)
        tap(R.id.speak)
        latest.events.partial("Timer 5 minutes")
        assertFalse(activity.findViewById<View>(R.id.timer_status).isShown)
        latest.events.result("Timer 5 minutes")
        latest.deliverLateResult()
        assertEquals(context.getString(R.string.timer_started), status)
        assertFalse(confirm.isEnabled)
        assertTrue(activity.findViewById<View>(R.id.timer_status).isShown)
        tap(R.id.stop)
        tap(R.id.speak)
        tap(R.id.stop)
        latest.deliverLateResult()
        assertFalse(activity.findViewById<View>(R.id.timer_status).isShown)
        assertEquals(context.getString(R.string.stopped), status)
    }

    @Test fun finalTranscriptAloneCanPreviewAndNeverConfirms() = instrumentation.runOnMainSync {
        VoicePreference.language = SpeechLanguage.MANDARIN
        tap(R.id.speak)
        assertEquals("zh-CN", latest.language)
        latest.events.result("珊瑚礁在哪里？")
        assertEquals(context.getString(R.string.found, "Reef"), status)
        assertFalse(confirm.isEnabled)
        val first = latest
        tap(R.id.speak)
        first.deliverLateResult()
        assertEquals(context.getString(R.string.voice_listening), status)
        latest.events.partial("打开它")
        assertFalse(confirm.isEnabled)
        latest.events.result("打开它")
        latest.deliverLateResult()
        assertEquals("打开它", command.text.toString())
        assertEquals(context.getString(R.string.open_question, "Reef"), status)
        assertTrue(confirm.isEnabled)
        assertFalse(activity.findViewById<View>(R.id.detail).isShown)
    }

    @Test fun aDifferentPartialTargetDiscardsTheOldHint() = instrumentation.runOnMainSync {
        tap(R.id.speak)
        latest.events.result("Find Tide")
        tap(R.id.speak)
        latest.events.partial("找到珊瑚礁")
        assertFalse(confirm.isEnabled)
        latest.events.result("Open it")
        assertEquals(context.getString(R.string.find_first), status)
        assertFalse(confirm.isEnabled)
    }

    @Test fun typingAndStartingANewUtteranceBothRetireTheOldListener() = instrumentation.runOnMainSync {
        tap(R.id.speak)
        val first = latest
        tap(R.id.speak)
        first.deliverLateResult()
        assertEquals(context.getString(R.string.voice_listening), status)
        command.setText("Open Reef")
        latest.deliverLateResult()
        assertEquals("Open Reef", command.text.toString())
        assertEquals(context.getString(R.string.draft_match, "Reef", context.getString(R.string.preview)), status)
        assertFalse(confirm.isEnabled)
    }

    @Test fun timeoutClearsTheHintBeforeTheNextSpokenFollowUp() = instrumentation.runOnMainSync {
        tap(R.id.speak)
        latest.events.result("Where is Tide?")
        assertEquals(context.getString(R.string.found, "Tide"), status)
        tap(R.id.speak)
        latest.events.partial("Open it")
        latest.events.timeout()
        latest.deliverLateResult()
        assertEquals(context.getString(R.string.voice_error_timeout), status)
        tap(R.id.speak)
        latest.events.result("Open it")
        assertEquals(context.getString(R.string.find_first), status)
        assertFalse(confirm.isEnabled)
    }

    @Test fun goingHomeDiscardsTheUtterance() {
        instrumentation.runOnMainSync { tap(R.id.speak) }
        val device = UiDevice.getInstance(instrumentation)
        assertTrue(device.pressHome())
        assertTrue(device.wait(Until.gone(By.res(context.packageName, "command")), 5000))
        instrumentation.runOnMainSync {
            latest.deliverLateResult()
            assertEquals(context.getString(R.string.paused), status)
            assertFalse(confirm.isEnabled)
        }
    }
}
