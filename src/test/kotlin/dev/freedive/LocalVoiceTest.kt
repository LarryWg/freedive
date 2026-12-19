package dev.freedive

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class LocalVoiceTest {
    private companion object {
        // Resolve real translations without an Android device.
        fun messages(directory: String): (Int) -> String {
            val source = File("src/main/res/$directory/voice_errors.xml")
            val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(source)
            val nodes = document.getElementsByTagName("string")
            val strings = (0 until nodes.length).associate {
                val node = nodes.item(it) as Element
                R.string::class.java.getField(node.getAttribute("name")).getInt(null) to node.textContent
            }
            return strings::getValue
        }

        val english = messages("values")
        val chinese = messages("values-zh-rCN")
    }

    private class FakeInput : VoiceInput {
        lateinit var events: VoiceInput.Listener
        var languageTag: String? = null
        var cancelled = 0
        var destroyed = 0
        var failStart = false
        var deferLocale = false
        var starts = 0
        var checkedTag: String? = null
        lateinit var onLocale: (SpeechSupport) -> Unit

        override fun checkLocale(languageTag: String?, result: (SpeechSupport) -> Unit) {
            checkedTag = languageTag
            onLocale = result
            if (!deferLocale) result(SpeechSupport.LEGACY)
        }

        var onCancel: () -> Unit = {}
        var onDestroy: () -> Unit = {}

        override fun listen(listener: VoiceInput.Listener, languageTag: String?) {
            starts++
            this.languageTag = languageTag
            events = listener
            if (failStart) throw SecurityException()
        }

        override fun cancel() {
            cancelled++
            onCancel()
        }

        override fun destroy() {
            destroyed++
            onDestroy()
        }

        fun assertReleased() {
            assertEquals(1, cancelled)
            assertEquals(1, destroyed)
        }
    }

    private val first = FakeInput()
    private var input: FakeInput? = first
    private val voice = LocalVoice(english, { input != null }) { input }
    private val partials = mutableListOf<String>()
    private val finals = mutableListOf<String>()
    private val errors = mutableListOf<String>()

    private fun start() = voice.start(partials::add, finals::add, errors::add)

    @Test fun chineseUiExplainsMissingSpeechSupport() {
        val localized = LocalVoice(chinese) { first }
        localized.language = SpeechLanguage.MANDARIN
        localized.start(partials::add, finals::add, errors::add)
        first.events.error(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        first.events.result("打开相机")
        assertTrue(finals.isEmpty())
        first.assertReleased()
        assertEquals(listOf("暂时无法识别此语言。请切换语言或直接输入。"), errors)
    }

    @Test fun uiLanguageIsIndependentOfSpeechLanguage() {
        val localized = LocalVoice(chinese) { first }
        localized.language = SpeechLanguage.ENGLISH
        localized.start(partials::add, finals::add, errors::add)
        assertEquals("en-US", first.languageTag)
        first.events.timeout()
        assertEquals(listOf("语音输入超时。请重试或直接输入。"), errors)
    }

    @Test fun languageSelectionIsLocalToTheSession() {
        assertEquals(SpeechLanguage.DEVICE, voice.language)
        start()
        assertNull(first.languageTag)
        assertTrue(voice.isAvailable())
        voice.language = SpeechLanguage.DEVICE
        assertTrue(voice.isListening)
        first.events.result("Open Tide")
        voice.language = SpeechLanguage.ENGLISH
        val second = FakeInput()
        input = second
        start()
        assertEquals("en-US", second.languageTag)
        second.events.result("Open Reef")
        assertEquals(listOf("Open Tide", "Open Reef"), finals)
        assertEquals(SpeechLanguage.DEVICE, LocalVoice(english) { FakeInput() }.language)
    }

    @Test fun languageChangeCancelsAndIgnoresOldCallbacks() {
        voice.language = SpeechLanguage.ENGLISH
        start()
        first.onCancel = { first.events.result("Open camera") }
        voice.language = SpeechLanguage.MANDARIN
        first.assertReleased()
        assertFalse(voice.isListening)
        val second = FakeInput()
        input = second
        start()
        assertEquals("zh-CN", second.languageTag)
        first.events.partial("Open")
        first.events.result("Open camera")
        first.events.error(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        first.events.timeout()
        second.events.result("打开珊瑚礁")
        assertEquals(listOf("打开珊瑚礁"), finals)
        assertTrue(partials.isEmpty() && errors.isEmpty())
        second.assertReleased()
    }

    @Test fun customLanguageKeepsItsScriptAndStopsOnMissingPack() {
        voice.language = requireNotNull(SpeechLanguage.parse("sr-Latn-RS"))
        start()
        assertEquals("sr-Latn-RS", first.languageTag)
        voice.language = requireNotNull(SpeechLanguage.parse("SR-latn-rs"))
        assertTrue(voice.isListening)
        voice.language = requireNotNull(SpeechLanguage.parse("sr-Cyrl-RS"))
        first.assertReleased()
        first.events.result("Open camera")
        val second = FakeInput()
        input = second
        start()
        assertEquals("sr-Cyrl-RS", second.languageTag)
        second.events.error(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        second.events.result("Open Reef")
        assertEquals(listOf("Speech is unavailable for this language. Choose another or type."), errors)
        assertTrue(finals.isEmpty())
        assertFalse(voice.isListening)
        second.assertReleased()
    }

    @Test fun unavailableOrFailingEngineCheckNeverOpensTheMicrophone() {
        var available = true
        val guarded = LocalVoice(english, {
            if (available) true else throw IllegalStateException()
        }) { error("Recognizer must stay closed") }
        assertTrue(guarded.isAvailable())
        available = false
        assertFalse(guarded.isAvailable())
        guarded.start(partials::add, finals::add, errors::add)
        assertEquals(listOf("On-device voice is unavailable. Type a command instead."), errors)
        assertFalse(guarded.isListening)
    }

    @Test fun partialsAreFeedbackAndOnlyOneFinalIsDelivered() {
        start()
        first.events.partial("  ")
        first.events.partial(" Open ")
        assertEquals(listOf("Open"), partials)
        assertTrue(finals.isEmpty())
        first.events.result(" Open Tide ")
        first.events.result("Open camera")
        first.events.partial("Reef")
        first.events.timeout()
        assertEquals(listOf("Open Tide"), finals)
        assertEquals(listOf("Open"), partials)
        assertTrue(errors.isEmpty())
        first.assertReleased()
    }

    @Test fun stopInvalidatesBeforeCleanupAndIgnoresQueuedCallbacks() {
        first.onCancel = { first.events.result("Open Reef") }
        start()
        assertTrue(voice.isListening)
        voice.cancel()
        assertFalse(voice.isListening)
        voice.cancel()
        first.events.partial("Open")
        first.events.result("Open camera")
        first.events.error(SpeechRecognizer.ERROR_CLIENT)
        first.events.timeout()
        assertTrue(partials.isEmpty() && finals.isEmpty() && errors.isEmpty())
        first.assertReleased()
    }

    @Test fun stopDiscardsSpeechEvenWhenTheRecognizerDisconnectsDuringTeardown() {
        start()
        first.onCancel = {
            first.events.result("Open Reef")
            throw IllegalStateException("Recognizer disconnected")
        }
        first.onDestroy = {
            first.events.result("Open Tide")
            throw IllegalStateException("Recognizer already gone")
        }

        voice.cancel()
        first.events.result("Open Reef")
        first.events.timeout()

        assertFalse(voice.isListening)
        assertTrue(partials.isEmpty() && finals.isEmpty() && errors.isEmpty())
        first.assertReleased()

        val second = FakeInput()
        input = second
        start()
        first.events.ready()
        first.events.partial("Open Reef")
        first.events.error(SpeechRecognizer.ERROR_CLIENT)
        first.events.result("Open Reef")
        first.events.timeout()
        assertTrue(voice.isListening)
        assertTrue(partials.isEmpty() && finals.isEmpty() && errors.isEmpty())
        second.events.result("Open Tide")
        assertEquals(listOf("Open Tide"), finals)
        second.assertReleased()
    }

    @Test fun teardownFailureDoesNotSubmitAResult() {
        start()
        first.onDestroy = { throw IllegalStateException("Recognizer disconnected") }
        first.events.result("Open Tide")
        first.events.result("Open Reef")

        assertFalse(voice.isListening)
        assertTrue(finals.isEmpty())
        assertEquals(listOf(english(R.string.voice_error_recognition)), errors)
        first.assertReleased()
    }

    @Test fun failedTeardownDoesNotStartAReplacementUtterance() {
        start()
        first.onCancel = { throw IllegalStateException("Recognizer disconnected") }
        val second = FakeInput()
        input = second

        start()
        first.events.result("Open Reef")

        assertFalse(voice.isListening)
        assertEquals(0, second.starts)
        assertTrue(finals.isEmpty())
        assertEquals(listOf(english(R.string.voice_error_recognition)), errors)
        first.assertReleased()
    }

    @Test fun newerUtteranceSurvivesOldResultsErrorsAndTimeout() {
        start()
        val second = FakeInput()
        input = second
        start()
        first.assertReleased()
        first.events.partial("Open")
        first.events.timeout()
        first.events.error(SpeechRecognizer.ERROR_NO_MATCH)
        first.events.result("Open camera")
        second.events.result("打开珊瑚礁")
        assertEquals(listOf("打开珊瑚礁"), finals)
        assertTrue(partials.isEmpty() && errors.isEmpty())
        second.assertReleased()
    }

    @Test fun finalCallbackCanStartTheNextUtterance() {
        val second = FakeInput()
        voice.start(partials::add, {
            first.assertReleased()
            finals.add(it)
            input = second
            start()
        }, errors::add)
        first.events.result("Where is Tide?")
        first.events.timeout()
        second.events.result("Open it")
        assertEquals(listOf("Where is Tide?", "Open it"), finals)
        assertTrue(errors.isEmpty())
        second.assertReleased()
    }

    @Test fun timeoutAndBlankResultAreTerminal() {
        start()
        first.events.timeout()
        first.events.result("Open camera")
        first.assertReleased()
        val second = FakeInput()
        input = second
        start()
        second.events.result("  ")
        second.events.result("Open Tide")
        second.assertReleased()
        assertTrue(finals.isEmpty())
        assertEquals(listOf("Voice input timed out. Try again or type.", "No speech detected. Try again."), errors)
    }

    @Test fun unavailableInputRevokesPreviousUtterance() {
        start()
        input = null
        assertFalse(voice.isAvailable())
        start()
        first.events.result("Open Reef")
        first.assertReleased()
        assertTrue(finals.isEmpty())
        assertEquals(listOf("On-device voice is unavailable. Type a command instead."), errors)
    }

    @Test fun unavailableServiceReportsOneErrorWithoutRetry() {
        var attempts = 0
        val unavailable = LocalVoice(english) {
            attempts++
            throw IllegalStateException()
        }
        unavailable.start(partials::add, finals::add, errors::add)
        assertEquals(1, attempts)
        assertTrue(partials.isEmpty() && finals.isEmpty())
        assertEquals(listOf("Could not open on-device voice. Type a command instead."), errors)
    }

    @Test fun recognizerErrorsDiscardLateResults() {
        for ((code, message) in mapOf(
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS to "Microphone access is off. Type a command instead.",
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE to "Speech is unavailable for this language. Choose another or type.",
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED to "This language is unsupported. Choose another or type.",
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT to "Voice input timed out. Try again or type."
        )) {
            val current = FakeInput()
            input = current
            start()
            current.events.error(code)
            current.events.result("Open Tide")
            current.assertReleased()
            assertEquals(message, errors.last())
        }
        assertEquals(4, errors.size)
        assertTrue(finals.isEmpty())
    }

    @Test fun revokedPermissionDuringStartupStillReleasesTheInput() {
        first.failStart = true
        first.onCancel = { throw SecurityException() }
        start()
        first.events.result("Open Tide")
        assertTrue(finals.isEmpty())
        assertEquals(listOf("Microphone access is off. Type a command instead."), errors)
        first.assertReleased()
    }

    private val updates = mutableListOf<String>()
    private val feedback = object : LocalVoice.Feedback {
        override fun ready() { updates.add("ready") }
        override fun level(rmsDb: Float) { updates.add(rmsDb.toString()) }
        override fun processing() { updates.add("processing") }
    }

    @Test fun meterFollowsTheActiveMicrophoneOnly() {
        voice.start(feedback, partials::add, finals::add, errors::add)
        with(first.events) {
            level(10f)
            ready()
            ready()
            level(Float.NaN)
            level(4f)
            processing()
            processing()
            ready()
            level(8f)
            partial("late")
            result("Open Reef")
        }
        assertEquals(listOf("ready", "4.0", "processing"), updates)
        assertTrue(partials.isEmpty())
        assertEquals(listOf("Open Reef"), finals)
    }

    @Test fun stopBeforeReadyDiscardsAllQueuedStartupCallbacks() {
        voice.start(feedback, partials::add, finals::add, errors::add)
        fun deliver() = with(first.events) {
            ready()
            level(8f)
            partial("Open Reef")
            processing()
            result("Open Reef")
            error(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
            timeout()
        }
        first.onCancel = ::deliver
        voice.cancel()
        deliver()
        first.assertReleased()
        assertFalse(voice.isListening)
        assertTrue(updates.isEmpty() && partials.isEmpty() && finals.isEmpty() && errors.isEmpty())
    }

    @Test fun cancelledStartupCannotLightUpTheNextMicrophone() {
        voice.start(feedback, partials::add, finals::add, errors::add)
        val second = FakeInput()
        input = second
        first.onCancel = { first.events.ready() }
        voice.start(feedback, partials::add, finals::add, errors::add)
        first.events.ready()
        first.events.level(8f)
        first.events.processing()
        assertTrue(updates.isEmpty())
        second.events.partial("Tap")
        second.events.level(6f)
        voice.cancel()
        second.events.processing()
        second.events.result("Tap Search")
        assertEquals(listOf("ready", "6.0"), updates)
        assertEquals(listOf("Tap"), partials)
        assertTrue(finals.isEmpty() && errors.isEmpty())
    }

    @Test fun selectedLanguageIsCheckedBeforeStartingTheMicrophone() {
        first.deferLocale = true
        voice.language = SpeechLanguage.MANDARIN
        start()
        assertEquals("zh-CN", first.checkedTag)
        assertEquals(0, first.starts)
        first.onLocale(SpeechSupport.INSTALLED)
        first.onLocale(SpeechSupport.INSTALLED)
        assertEquals(1, first.starts)
        assertEquals("zh-CN", first.languageTag)
    }

    @Test fun cancelledPackCheckCannotStartSpeechOrDismissReplacement() {
        first.deferLocale = true
        voice.language = SpeechLanguage.ENGLISH
        start()
        first.onCancel = { first.onLocale(SpeechSupport.INSTALLED) }
        voice.cancel()
        val second = FakeInput()
        input = second
        start()
        first.onLocale(SpeechSupport.INSTALLED)
        first.onLocale(SpeechSupport.DOWNLOADABLE)
        first.assertReleased()
        assertEquals(0, first.starts)
        assertTrue(voice.isListening)
        assertTrue(errors.isEmpty())
    }

    @Test fun unavailablePackStatesNeverStartSpeech() {
        voice.language = SpeechLanguage.MANDARIN
        for ((support, status) in listOf(
            SpeechSupport.PENDING to R.string.voice_error_language_pending,
            SpeechSupport.DOWNLOADABLE to R.string.voice_error_language_download,
            SpeechSupport.UNSUPPORTED to R.string.voice_error_language_unsupported,
            SpeechSupport.UNAVAILABLE to R.string.voice_error_language_unavailable
        )) {
            val next = FakeInput().apply { deferLocale = true }
            input = next
            start()
            next.onLocale(support)
            next.onLocale(SpeechSupport.INSTALLED)
            next.assertReleased()
            assertEquals(0, next.starts)
            assertEquals(english(status), errors.last())
        }
        assertEquals(4, errors.size)
    }

    @Test fun unknownSupportStillAllowsTheExplicitOnDeviceAttempt() {
        first.deferLocale = true
        voice.language = requireNotNull(SpeechLanguage.parse("es-MX"))
        start()
        assertEquals("es-MX", first.checkedTag)
        first.onLocale(SpeechSupport.UNKNOWN)
        assertEquals("es-MX", first.languageTag)
        assertEquals(1, first.starts)
    }

    @Test fun deviceDefaultStartsWithoutAnExtraPackCheck() {
        first.deferLocale = true
        start()
        assertNull(first.checkedTag)
        assertNull(first.languageTag)
        assertEquals(1, first.starts)
    }

    @Test fun packReportsDistinguishInstalledPendingDownloadableAndUnknown() {
        fun classify(tag: String) = speechSupport(
            tag, listOf("EN-us", "sr-Latn-RS"), listOf("zh-CN"), listOf("es-ES", "zh-CN")
        )
        assertEquals(SpeechSupport.INSTALLED, classify("en-US"))
        assertEquals(SpeechSupport.PENDING, classify("zh-CN"))
        assertEquals(SpeechSupport.DOWNLOADABLE, classify("es-ES"))
        assertEquals(SpeechSupport.UNKNOWN, classify("sr-Cyrl-RS"))
        assertEquals(SpeechSupport.UNKNOWN, classify("en-GB"))
    }

}
