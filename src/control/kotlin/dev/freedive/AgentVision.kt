package dev.freedive

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.graphics.Bitmap
import android.os.Build
import android.util.Base64
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream
import java.util.concurrent.RejectedExecutionException
import kotlin.math.roundToInt

// Window capture excludes notifications, the keyboard and Pip's own overlay.
internal fun ControlService.agentImage(
    source: SelectionSource, onBusy: (() -> Unit)? = null, ready: (String?) -> Unit
) {
    if (Build.VERSION.SDK_INT < 34 || !agentVision || tree.activeWindowId() != source.windowId) return ready(null)
    try {
        takeScreenshotOfWindow(source.windowId, mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onFailure(errorCode: Int) {
                if (errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && onBusy != null) onBusy()
                else ready(null)
            }

            override fun onSuccess(screenshot: ScreenshotResult) {
                if (!agentVision || tree.activeWindowId() != source.windowId) {
                    screenshot.hardwareBuffer.close()
                    return ready(null)
                }
                try {
                    reads.execute {
                        val image = try {
                            screenshot.hardwareBuffer.use { buffer ->
                                Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)?.jpegThumbnail()
                            }
                        } catch (_: RuntimeException) {
                            null
                        }
                        mainExecutor.execute { ready(image) }
                    }
                } catch (_: RejectedExecutionException) {
                    screenshot.hardwareBuffer.close()
                    ready(null)
                }
            }
        })
    } catch (_: RuntimeException) {
        ready(null)
    }
}

internal const val IMAGE_SIDE = 960

private fun Bitmap.jpegThumbnail(): String? {
    val ratio = minOf(1f, IMAGE_SIDE.toFloat() / maxOf(width, height))
    val resized = scale((width * ratio).roundToInt(), (height * ratio).roundToInt(), filter = true)
    return try {
        resized.jpegData()
    } finally {
        if (resized !== this) resized.recycle()
        recycle()
    }
}

internal fun Bitmap.jpegData(): String? {
    val bytes = ByteArrayOutputStream()
    if (!compress(Bitmap.CompressFormat.JPEG, 78, bytes) || bytes.size() > 480 * 1024) return null
    return "data:image/jpeg;base64," + Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
}
