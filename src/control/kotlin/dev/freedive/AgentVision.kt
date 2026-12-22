package dev.freedive

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.util.Base64
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream
import java.util.concurrent.RejectedExecutionException
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val VISION_GRID = 1000
private const val SHADE_SIZE = 32
private const val SHADE_TOLERANCE = 32

internal data class ScreenPoint(val x: Int, val y: Int)

// Kept in memory for one turn. The shade grid lets a tap check that the picture still matches.
internal class ScreenImage(
    val data: String,
    private val window: Rect,
    private val pixelWidth: Int,
    private val pixelHeight: Int,
    private val shade: ByteArray
) {
    fun spot(x: Int, y: Int): ScreenPoint? {
        if (x !in 0..VISION_GRID || y !in 0..VISION_GRID || window.isEmpty ||
            pixelWidth != window.width() || pixelHeight != window.height()) return null
        return ScreenPoint(
            window.left + (x * (window.width() - 1) + VISION_GRID / 2) / VISION_GRID,
            window.top + (y * (window.height() - 1) + VISION_GRID / 2) / VISION_GRID
        )
    }

    fun sameScreen(other: ScreenImage) = window == other.window && pixelWidth == other.pixelWidth &&
        pixelHeight == other.pixelHeight && shade.size == other.shade.size &&
        shade.indices.all { abs((shade[it].toInt() and 0xFF) - (other.shade[it].toInt() and 0xFF)) <= SHADE_TOLERANCE }
}

internal sealed interface ScreenCapture {
    class Image(val image: ScreenImage) : ScreenCapture
    data object Secure : ScreenCapture
    data object Unavailable : ScreenCapture
}

// The tree wins whenever it names enough controls to act on.
internal fun ControlScreen.needsVision(): Boolean {
    val named = targets.count {
        it.available && it.label.isNotBlank() && (it.clickable || it.longClickable || it.editable)
    }
    val unnamed = targets.count { it.available && it.label.isBlank() && it.clickable }
    return named < 2 || unnamed > named
}

internal enum class VisionGap(val message: Int) {
    UNSUPPORTED(R.string.agent_vision_unsupported),
    OFF(R.string.agent_vision_off),
    PRIVATE(R.string.agent_private),
    SECURE(R.string.agent_screenshot_blocked)
}

internal fun visionGap(screen: ControlScreen, supported: Boolean, images: Boolean, capture: ScreenCapture? = null) = when {
    !supported -> VisionGap.UNSUPPORTED
    !images -> VisionGap.OFF
    !screen.visionSafe || screen.requiresPerson() -> VisionGap.PRIVATE
    capture == ScreenCapture.Secure -> VisionGap.SECURE
    else -> null
}

// Only a consented capture of a private-safe screen enters a turn.
internal fun ScreenCapture.imageFor(screen: ControlScreen, supported: Boolean, images: Boolean): ScreenImage? =
    (this as? ScreenCapture.Image)?.image?.takeIf { visionGap(screen, supported, images, this) == null }

// A picture tap keeps the same refusals as a row tap for anything the tree knows at that point.
internal fun ControlScreen.tapAtDecision(point: ScreenPoint): Decision {
    if (requiresPerson()) return Decision.MANUAL
    val blocked = targets.any {
        val id = it.node.viewId?.substringAfterLast('/')?.replace('_', ' ').orEmpty()
        it.contains(point.x, point.y) &&
            (it.editor || !it.available && it.clickable || "${it.label} $id".riskyControl())
    }
    return if (blocked) Decision.MANUAL else Decision.REVIEW
}

// Window capture excludes notifications, the keyboard and Pip's own overlay.
internal fun ControlService.agentCapture(
    source: SelectionSource, onBusy: (() -> Unit)? = null, ready: (ScreenCapture) -> Unit
) {
    if (Build.VERSION.SDK_INT < 34 || !agentVision || tree.activeWindowId() != source.windowId ||
        tree.isSettings(source) || !controlApp(source.packageName, packageName)) return ready(ScreenCapture.Unavailable)
    val window = try {
        withWindows { windows ->
            windows.singleOrNull { it.id == source.windowId }?.let { Rect().also(it::getBoundsInScreen) }
        }
    } catch (_: RuntimeException) {
        null
    } ?: return ready(ScreenCapture.Unavailable)
    try {
        takeScreenshotOfWindow(source.windowId, mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onFailure(errorCode: Int) = when {
                errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && onBusy != null -> onBusy()
                errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> ready(ScreenCapture.Secure)
                else -> ready(ScreenCapture.Unavailable)
            }

            override fun onSuccess(screenshot: ScreenshotResult) {
                if (!agentVision || tree.activeWindowId() != source.windowId) {
                    screenshot.hardwareBuffer.close()
                    return ready(ScreenCapture.Unavailable)
                }
                try {
                    reads.execute {
                        val image = try {
                            screenshot.hardwareBuffer.use { buffer ->
                                Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)?.screenImage(window)
                            }
                        } catch (_: RuntimeException) {
                            null
                        }
                        mainExecutor.execute { ready(image?.let(ScreenCapture::Image) ?: ScreenCapture.Unavailable) }
                    }
                } catch (_: RejectedExecutionException) {
                    screenshot.hardwareBuffer.close()
                    ready(ScreenCapture.Unavailable)
                }
            }
        })
    } catch (_: RuntimeException) {
        ready(ScreenCapture.Unavailable)
    }
}

internal fun ControlService.agentImage(source: SelectionSource, onBusy: (() -> Unit)? = null, ready: (String?) -> Unit) =
    agentCapture(source, onBusy) { ready((it as? ScreenCapture.Image)?.image?.data) }

private fun Bitmap.screenImage(window: Rect): ScreenImage? {
    val ratio = minOf(1f, 960f / maxOf(width, height))
    val resized = scale((width * ratio).roundToInt(), (height * ratio).roundToInt(), filter = true)
    return try {
        val bytes = ByteArrayOutputStream()
        if (!resized.compress(Bitmap.CompressFormat.JPEG, 78, bytes) || bytes.size() > 480 * 1024) return null
        val data = "data:image/jpeg;base64," + Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        ScreenImage(data, window, width, height, resized.shade())
    } finally {
        if (resized !== this) resized.recycle()
        recycle()
    }
}

private fun Bitmap.shade(): ByteArray {
    val small = scale(SHADE_SIZE, SHADE_SIZE, filter = true)
    val soft = small.copy(Bitmap.Config.ARGB_8888, false)
    try {
        val pixels = IntArray(SHADE_SIZE * SHADE_SIZE)
        soft.getPixels(pixels, 0, SHADE_SIZE, 0, 0, SHADE_SIZE, SHADE_SIZE)
        return ByteArray(pixels.size) {
            val pixel = pixels[it]
            ((Color.red(pixel) * 299 + Color.green(pixel) * 587 + Color.blue(pixel) * 114) / 1000).toByte()
        }
    } finally {
        if (soft !== small) soft.recycle()
        if (small !== this) small.recycle()
    }
}
