package dev.freedive

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.view.accessibility.AccessibilityManager
import java.util.Locale

internal sealed interface SpokenEvent {
    class Answer(val text: String) : SpokenEvent
    data object Review : SpokenEvent
    data object Allow : SpokenEvent
    class Ended(val mood: PipMood, val reason: Int = 0, val state: Int = 0) : SpokenEvent
}

// Only Pip's own strings and validated answers. Never a screen label or field value.
internal fun spokenText(event: SpokenEvent, string: (Int) -> String): String? = when (event) {
    is SpokenEvent.Answer -> event.text.takeIf(::validAnswerText)?.replace('\n', ' ')
    SpokenEvent.Review -> string(R.string.agent_review)
    SpokenEvent.Allow -> string(R.string.pip_conversation_allow)
    is SpokenEvent.Ended -> when (event.mood) {
        PipMood.DONE -> string(R.string.agent_done)
        // Say what the strip says, such as Pip stopped after a takeover.
        PipMood.PAUSED -> string(if (event.state == 0) R.string.agent_handed_off else event.state)
        PipMood.ERROR -> if (event.reason == 0) string(R.string.agent_stopped)
            else string(R.string.pip_speak_stopped).format(string(R.string.agent_stopped), string(event.reason))
        else -> null
    }
}

internal fun sameLanguage(voice: Locale, wanted: Locale) = voice.language == wanted.language ||
    setOf(voice.language, wanted.language) == setOf("zh", "cmn")

// Main thread only. The engine starts on the first utterance and offline voices are required.
internal class PipSpeaker(private val context: Context) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val audio by lazy { context.getSystemService(AudioManager::class.java) }
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener({ if (it < 0) stop() }, main)
            .build()
    }
    private var engine: TextToSpeech? = null
    private var ready = false
    private var pending: String? = null
    private var utterance: String? = null
    private var count = 0
    private var checked: (() -> Unit)? = null
    private val slowStart = Runnable {
        if (!ready) pending = null
        update()
    }
    private var announced = false

    val speaking get() = pending != null || utterance != null
    var changed: ((Boolean) -> Unit)? = null

    private fun update() {
        if (announced == speaking) return
        announced = speaking
        changed?.invoke(announced)
    }

    fun say(event: SpokenEvent) {
        if (!context.speakAnswers) return
        // TalkBack already reads Pip's overlays.
        if (context.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled) return
        val text = spokenText(event, context::getString) ?: return
        stop()
        pending = text
        if (ready) flush() else start()
        update()
    }

    fun prepare(done: () -> Unit) {
        if (ready) return done()
        checked = done
        start()
    }

    private fun start() {
        if (engine != null) return
        main.postDelayed(slowStart, 3_000)
        engine = TextToSpeech(context) { status -> main.post { initialized(status) } }
    }

    private fun initialized(status: Int) {
        val tts = engine ?: return
        main.removeCallbacks(slowStart)
        val voice = if (status == TextToSpeech.SUCCESS) tts.offlineVoice() else null
        context.offlineVoiceMissing = voice == null
        checked?.invoke()
        checked = null
        if (voice == null || tts.setVoice(voice) != TextToSpeech.SUCCESS) {
            // Try again next time in case a voice is installed meanwhile.
            pending = null
            update()
            return release()
        }
        tts.setAudioAttributes(attributes)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) = Unit
            override fun onDone(id: String) {
                main.post { finished(id) }
            }
            override fun onStop(id: String, interrupted: Boolean) {
                main.post { finished(id) }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String) {
                main.post { finished(id) }
            }
        })
        ready = true
        flush()
    }

    private fun TextToSpeech.offlineVoice(): Voice? {
        val wanted = context.resources.configuration.locales[0]
        return voices.orEmpty().filter {
            !it.isNetworkConnectionRequired && sameLanguage(it.locale, wanted) &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features
        }.maxWithOrNull(compareBy<Voice>({ it.locale.country == wanted.country }, { it.quality }, { -it.latency }))
    }

    private fun flush() {
        val text = pending ?: return
        pending = null
        val tts = engine ?: return
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return update()
        val id = "pip-${++count}"
        utterance = id
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), id) != TextToSpeech.SUCCESS) finished(id)
    }

    private fun finished(id: String) {
        if (utterance != id) return
        utterance = null
        audio.abandonAudioFocusRequest(focus)
        update()
    }

    fun stop() {
        pending = null
        if (utterance != null) {
            utterance = null
            engine?.stop()
            audio.abandonAudioFocusRequest(focus)
        }
        update()
    }

    private fun release() {
        main.removeCallbacks(slowStart)
        ready = false
        engine?.shutdown()
        engine = null
    }

    override fun close() {
        stop()
        checked = null
        release()
    }
}
