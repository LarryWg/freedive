package dev.freedive

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

internal fun speechIntent(languageTag: String?) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    languageTag?.let { putExtra(RecognizerIntent.EXTRA_LANGUAGE, it) }
    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
}

// Query installed packs without requesting audio, starting recognition or downloading anything.
internal fun checkSpeechPacks(context: Context, result: (List<String>?) -> Unit): () -> Unit {
    if (Build.VERSION.SDK_INT < 33) {
        result(null)
        return {}
    }
    val recognizer = try {
        SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
    } catch (_: RuntimeException) {
        result(null)
        return {}
    }
    val timer = Handler(Looper.getMainLooper())
    var closed = false
    fun close() {
        if (closed) return
        closed = true
        timer.removeCallbacksAndMessages(null)
        recognizer.destroy()
    }
    fun finish(tags: List<String>?) {
        if (closed) return
        close()
        result(tags)
    }
    timer.postDelayed({ finish(null) }, 2500L)
    try {
        recognizer.checkRecognitionSupport(speechIntent(null), context.mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(support: RecognitionSupport) = finish(support.installedOnDeviceLanguages)
            override fun onError(error: Int) = finish(null)
        })
    } catch (_: RuntimeException) {
        finish(null)
    }
    return ::close
}

internal enum class SpeechSupport {
    INSTALLED, PENDING, DOWNLOADABLE, UNAVAILABLE, UNSUPPORTED, UNKNOWN, LEGACY
}

internal fun speechSupport(
    languageTag: String?,
    installed: List<String>,
    pending: List<String>,
    downloadable: List<String>
): SpeechSupport {
    val requested = SpeechLanguage.parse(languageTag.orEmpty()) ?: return SpeechSupport.UNKNOWN
    fun List<String>.includes() = any { SpeechLanguage.parse(it) == requested }
    return when {
        installed.includes() -> SpeechSupport.INSTALLED
        pending.includes() -> SpeechSupport.PENDING
        downloadable.includes() -> SpeechSupport.DOWNLOADABLE
        else -> SpeechSupport.UNKNOWN
    }
}

internal interface VoiceInput {
    interface Listener : LocalVoice.Feedback {
        fun partial(text: String?)
        fun result(text: String?)
        fun error(code: Int)
        fun timeout()
    }

    fun checkLocale(languageTag: String?, result: (SpeechSupport) -> Unit) =
        result(SpeechSupport.LEGACY)

    fun listen(listener: Listener, languageTag: String?)
    fun cancel()
    fun destroy()
}

/** One utterance at a time. Call on the main thread and cancel when leaving the foreground. */
class LocalVoice internal constructor(
    private val message: (Int) -> String,
    private val hasEngine: () -> Boolean = { true },
    private val openInput: () -> VoiceInput?
) {
    constructor(context: Context) : this(
        context::getString,
        { Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context) },
        {
            if (Build.VERSION.SDK_INT >= 31) {
                AndroidVoiceInput(SpeechRecognizer.createOnDeviceSpeechRecognizer(context), context)
            } else null
        }
    )

    private var active: Utterance? = null
    val isListening: Boolean get() = active != null
    var language: SpeechLanguage = SpeechLanguage.DEVICE
        set(value) {
            if (field == value) return
            cancel()
            field = value
        }

    // An available engine may still lack the selected language.
    fun isAvailable(): Boolean = try {
        hasEngine()
    } catch (_: RuntimeException) {
        false
    }

    internal interface Feedback {
        fun ready()
        fun level(rmsDb: Float)
        fun processing()
    }

    fun start(onPartial: (String) -> Unit, onFinal: (String) -> Unit, onError: (String) -> Unit) =
        start(null, onPartial, onFinal, onError)

    internal fun start(
        feedback: Feedback?,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        cancel()
        val input = try {
            if (isAvailable()) openInput() else null
        } catch (_: SecurityException) {
            return onError(message(R.string.voice_error_microphone))
        } catch (_: RuntimeException) {
            return onError(message(R.string.voice_error_open))
        } ?: return onError(message(R.string.voice_error_engine))

        val request = Utterance(input, feedback, onPartial, onFinal, onError)
        active = request
        try {
            val tag = language.tag
            if (tag == null) {
                request.localeChecked(null, SpeechSupport.LEGACY)
            } else {
                input.checkLocale(tag) { support -> request.localeChecked(tag, support) }
            }
        } catch (_: SecurityException) {
            request.fail(R.string.voice_error_microphone)
        } catch (_: RuntimeException) {
            request.fail(R.string.voice_error_start)
        }
    }

    fun cancel() {
        val input = active?.input ?: return
        // Invalidate first in case cancel delivers a queued result.
        active = null
        try {
            input.cancel()
        } catch (_: SecurityException) {
            // Microphone access may have been revoked.
        } finally {
            input.destroy()
        }
    }

    private inner class Utterance(
        val input: VoiceInput,
        val feedback: Feedback?,
        val onPartial: (String) -> Unit,
        val onFinal: (String) -> Unit,
        val onError: (String) -> Unit
    ) : VoiceInput.Listener {
        private var localeResolved = false
        private var listening = false
        private var ended = false

        fun localeChecked(tag: String?, support: SpeechSupport) {
            if (active !== this || localeResolved) return
            localeResolved = true
            when (support) {
                SpeechSupport.PENDING -> return fail(R.string.voice_error_language_pending)
                SpeechSupport.DOWNLOADABLE -> return fail(R.string.voice_error_language_download)
                SpeechSupport.UNSUPPORTED -> return fail(R.string.voice_error_language_unsupported)
                SpeechSupport.UNAVAILABLE -> return fail(R.string.voice_error_language_unavailable)
                // An incomplete report cannot distinguish a missing pack from an engine
                // that cannot inspect its packs. Let the recognizer check the request.
                SpeechSupport.INSTALLED, SpeechSupport.UNKNOWN, SpeechSupport.LEGACY -> Unit
            }
            try {
                input.listen(this, tag)
            } catch (_: SecurityException) {
                fail(R.string.voice_error_microphone)
            } catch (_: RuntimeException) {
                fail(R.string.voice_error_start)
            }
        }

        override fun ready() {
            if (active !== this || listening || ended) return
            listening = true
            feedback?.ready()
        }

        override fun level(rmsDb: Float) {
            if (active === this && listening && !ended && rmsDb.isFinite()) feedback?.level(rmsDb)
        }

        override fun processing() {
            if (active !== this || ended) return
            ended = true
            feedback?.processing()
        }

        override fun partial(text: String?) {
            if (active !== this || ended || text.isNullOrBlank()) return
            ready()
            if (active === this) onPartial(text.trim())
        }

        override fun result(text: String?) {
            if (active !== this) return
            if (text.isNullOrBlank()) return fail(R.string.voice_error_empty)
            cancel()
            onFinal(text.trim())
        }

        fun fail(resource: Int) {
            if (active !== this) return
            cancel()
            onError(message(resource))
        }

        override fun timeout() {
            // The capture deadline stops applying once the engine has the
            // audio and is processing it. The input enforces a separate
            // processing deadline, so a late capture timeout must not
            // discard a result that is still on its way.
            if (ended) return
            fail(R.string.voice_error_timeout)
        }

        override fun error(code: Int) {
            fail(when (code) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> R.string.voice_error_microphone
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> R.string.voice_error_language_unavailable
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> R.string.voice_error_language_unsupported
                SpeechRecognizer.ERROR_NO_MATCH -> R.string.voice_error_empty
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> R.string.voice_error_timeout
                else -> R.string.voice_error_recognition
            })
        }
    }
}

private class AndroidVoiceInput(
    private val recognizer: SpeechRecognizer,
    private val context: Context
) : VoiceInput {
    private companion object {
        const val CAPTURE_TIMEOUT_MS = 12_000L
        const val PROCESSING_TIMEOUT_MS = 10_000L
    }

    private val timer = Handler(Looper.getMainLooper())
    private var listenRequested = false

    override fun checkLocale(languageTag: String?, result: (SpeechSupport) -> Unit) {
        if (Build.VERSION.SDK_INT < 33) {
            result(SpeechSupport.LEGACY)
            return
        }
        var finished = false
        val timeout = Runnable {
            finished = true
            result(SpeechSupport.UNKNOWN)
        }
        fun finish(support: SpeechSupport) {
            if (finished) return
            finished = true
            timer.removeCallbacks(timeout)
            result(support)
        }
        timer.postDelayed(timeout, 600L)
        try {
            recognizer.checkRecognitionSupport(
                speechIntent(languageTag),
                context.mainExecutor,
                object : RecognitionSupportCallback {
                    override fun onSupportResult(support: RecognitionSupport) = finish(
                        speechSupport(
                            languageTag,
                            support.installedOnDeviceLanguages,
                            support.pendingOnDeviceLanguages,
                            support.supportedOnDeviceLanguages
                        )
                    )

                    override fun onError(error: Int) = finish(when (error) {
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> SpeechSupport.UNSUPPORTED
                        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> SpeechSupport.UNAVAILABLE
                        else -> SpeechSupport.UNKNOWN
                    })
                }
            )
        } catch (error: SecurityException) {
            throw error
        } catch (_: RuntimeException) {
            finish(SpeechSupport.UNKNOWN)
        }
    }

    override fun listen(listener: VoiceInput.Listener, languageTag: String?) {
        val captureTimeout = Runnable { listener.timeout() }
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onPartialResults(partialResults: Bundle?) = listener.partial(transcript(partialResults))
            override fun onResults(results: Bundle?) = listener.result(transcript(results))
            override fun onError(error: Int) = listener.error(error)
            override fun onReadyForSpeech(params: Bundle?) = listener.ready()
            override fun onBeginningOfSpeech() = listener.ready()
            override fun onRmsChanged(rmsdB: Float) = listener.level(rmsdB)
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() {
                // Capture is over, but the engine may still need time to
                // transcribe the audio. Swap the capture deadline for a
                // processing one so a slow result is not discarded, while
                // an engine that never answers still times out.
                timer.removeCallbacks(captureTimeout)
                timer.postDelayed(
                    { listener.error(SpeechRecognizer.ERROR_SPEECH_TIMEOUT) },
                    PROCESSING_TIMEOUT_MS
                )
                listener.processing()
            }
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        timer.postDelayed(captureTimeout, CAPTURE_TIMEOUT_MS)
        listenRequested = true
        recognizer.startListening(speechIntent(languageTag))
    }

    override fun cancel() {
        timer.removeCallbacksAndMessages(null)
        if (listenRequested) recognizer.cancel()
    }

    override fun destroy() = recognizer.destroy()

    private fun transcript(results: Bundle?): String? =
        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
}
