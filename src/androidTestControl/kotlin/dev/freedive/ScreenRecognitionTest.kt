package dev.freedive

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock.elapsedRealtime
import android.util.Base64
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenRecognitionTest {
    private val source = ControlScreen("sample", 2, emptyList(), visionSafe = true,
        windowBounds = WindowBounds(20, 60, 500, 220, 0, 0L))
    private val page = source.forAgent("Reader")

    private fun render(label: String) = Bitmap.createBitmap(480, 160, Bitmap.Config.ARGB_8888).also {
        it.eraseColor(Color.WHITE)
        Canvas(it).drawText(label, 32f, 104f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 58f
            color = Color.BLACK
        })
    }

    private fun image(label: String): String {
        val bytes = ByteArrayOutputStream()
        val bitmap = render(label)
        try {
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 78, bytes))
        } finally {
            bitmap.recycle()
        }
        return JPEG_HEADER + Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    }

    private fun read(image: String): Pair<Boolean, List<List<Any>>> {
        val frame = ScreenFrame(source, image, elapsedRealtime())
        val done = CountDownLatch(1)
        var result: Pair<Boolean, List<List<Any>>>? = null
        frame.recognize(page, { true }) { text ->
            if (text != null) result = text.restricted to text.linesFor(frame, page, elapsedRealtime())
            done.countDown()
        }
        assertTrue("Recognition callback missing", done.await(3, TimeUnit.SECONDS))
        return checkNotNull(result) { "Recognition missed the frame deadline" }
    }

    @Test fun bundledRecognitionReadsOnlyNonSensitivePixelsWithoutAddingATarget() {
        // Load the bundled model separately so this checks recognition inside the frame budget.
        val warm = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val sample = render("Sample")
        try {
            Tasks.await(warm.process(InputImage.fromBitmap(sample, 0)), 10, TimeUnit.SECONDS)
            // No rendering delay between the first callback and the next read.
            val hills = image("Amber hills")
            val passcode = image("Passcode")
            val (restricted, lines) = read(hills)
            val (blocked, hidden) = read(passcode)
            assertFalse(restricted)
            val box = lines.single()
            assertEquals("Amber hills", box.first())
            assertEquals(5, box.size)
            assertTrue(box.drop(1).all { it is Int && it in 0..1000 })
            assertNull(page.button(1))
            assertFalse(page.evidence("Amber hills"))
            assertTrue(blocked)
            assertTrue(hidden.isEmpty())
        } finally {
            sample.recycle()
            warm.close()
        }
    }
}
