package dev.freedive

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock.elapsedRealtime
import android.util.Base64
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

private val recognizing = AtomicBoolean()
private val worker = Dispatchers.Default.asExecutor()
private val main by lazy { Handler(Looper.getMainLooper()) }

// Reserve time for the final native read and transport checks. Never queue a second frame.
internal fun ScreenFrame.recognize(page: AgentScreen, isCurrent: () -> Boolean, done: (ScreenText?) -> Unit) {
    val now = elapsedRealtime()
    val budget = MAX_FRAME_AGE_MS - (now - capturedAt) - 100L
    if (budget <= 0 || !canReadText(page, now) || !isCurrent() || !recognizing.compareAndSet(false, true)) {
        main.post { done(null) }
        return
    }
    val read = TextRead(this, page, now + budget, isCurrent, done)
    PipTiming.mark("ocr_start")
    main.postDelayed(read, budget)
    worker.execute(read::start)
}

private class TextRead(
    private val frame: ScreenFrame,
    private val page: AgentScreen,
    private val deadline: Long,
    @Volatile private var current: (() -> Boolean)?,
    private var reply: ((ScreenText?) -> Unit)?
) : Runnable {
    @Volatile private var result: ScreenText? = null
    private var bitmap: Bitmap? = null
    private var client: TextRecognizer? = null

    private fun active() = elapsedRealtime() < deadline && current?.invoke() == true

    fun start() {
        try {
            if (!active() || !frame.image.startsWith(JPEG_HEADER) || frame.image.length > 656_000) return finish(null)
            val bytes = Base64.decode(frame.image.substring(JPEG_HEADER.length), Base64.NO_WRAP)
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
            if (size.outWidth !in 1..960 || size.outHeight !in 1..960) return finish(null)
            val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return finish(null)
            bitmap = image
            if (!active()) return finish(null)
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            client = recognizer
            if (!active()) return finish(null)
            recognizer.process(InputImage.fromBitmap(image, 0)).addOnCompleteListener(worker) { task ->
                val text = try {
                    if (active() && task.isSuccessful) ScreenText.from(frame, page, image.width, image.height,
                        task.result.lines(), elapsedRealtime()) else null
                } catch (_: RuntimeException) {
                    null
                }
                finish(text)
            }
        } catch (_: RuntimeException) {
            finish(null)
        }
    }

    private fun finish(text: ScreenText?) {
        try {
            bitmap?.recycle()
            client?.close()
        } finally {
            // The callback can immediately request the next frame.
            recognizing.set(false)
            result = text
            main.post(this)
        }
    }

    // ML Kit may complete after Stop or the deadline. Release the caller at the first callback.
    override fun run() {
        val callback = reply ?: return
        reply = null
        main.removeCallbacks(this)
        val value = result
        val answer = value?.takeIf { it.restricted || active() }
        current = null
        PipTiming.mark(when {
            answer?.restricted == true -> "ocr_restricted"
            answer != null -> "ocr_complete"
            elapsedRealtime() >= deadline -> "ocr_timeout"
            else -> "ocr_skipped"
        })
        callback(answer)
    }
}

private fun Text.lines() = textBlocks.flatMap { block ->
    block.lines.map { line ->
        val box = line.boundingBox
        TextLine(line.text, line.confidence, box?.left ?: 0, box?.top ?: 0, box?.right ?: 0, box?.bottom ?: 0)
    }
}
