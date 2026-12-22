package dev.freedive

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.Region
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.view.Display
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.RejectedExecutionException

private fun ControlTarget.sensitive(): Boolean {
    val words = "$label ${node.viewId?.substringAfterLast('/')?.replace('_', ' ').orEmpty()}"
    return editor || checked != null || words.riskyControl()
}

internal fun ControlScreen.canAgentDrag(from: ControlTarget, to: ControlTarget): Boolean {
    if (requiresPerson() || from.sensitive() || to.sensitive()) return false
    val step = ControlStep.Drag(from.label, to.label)
    return resolve(step) == from && resolve(ControlStep.Point(to.label)) == to
}

private fun ControlTarget.slider(): Boolean {
    val type = node.className.orEmpty()
    return type.endsWith("SeekBar") || type.endsWith("RatingBar")
}

private fun ControlTarget.blocksSwipe() = sensitive() || draggable || longClickable && !clickable && !scrollable ||
    !available && clickable || slider()

internal fun ControlScreen.canAgentSwipe(target: ControlTarget? = null): Boolean {
    if (requiresPerson()) return false
    if (target == null) return targets.any { it.available }
    if (!target.available || target.blocksSwipe() || target.caption != null ||
        targets.singleOrNull { it.node == target.node } != target) return false
    return if (target.label.isEmpty()) {
        target.scrollable && targets.singleOrNull { it.scrollable && it.label.isEmpty() } == target
    } else resolve(ControlStep.Point(target.label)) == target
}

// Pinch and double tap stay inside one named surface, like a scoped swipe.
internal fun ControlScreen.canAgentZoom(target: ControlTarget) = canAgentSwipe(target)

internal fun ControlScreen.canAgentHoldDrag(from: ControlTarget, to: ControlTarget): Boolean {
    if (requiresPerson() || from.node == to.node || from.sensitive() || to.sensitive() || from.slider() ||
        from.caption != null) return false
    return resolve(ControlStep.Tap(from.label, hold = true)) == from && resolve(ControlStep.Point(to.label)) == to
}

// Android sends a gesture to the topmost touchable window at its coordinates.
private fun ControlService.surface(source: SelectionSource, strip: Rect): Region? = try {
    val magnifier = magnificationController
    @Suppress("DEPRECATION")
    val normal = when {
        Build.VERSION.SDK_INT >= 34 -> magnifier.magnificationConfig?.isActivated == false
        Build.VERSION.SDK_INT >= 33 -> magnifier.magnificationConfig?.scale == 1f
        else -> magnifier.scale == 1f
    }
    if (!normal || keyboardVisible() || strip.isEmpty || tree.activeWindowId() != source.windowId) null
    else withWindows { windows ->
        val app = windows.singleOrNull { it.id == source.windowId } ?: return@withWindows null
        if (!app.isActive || !app.isFocused || app.displayId != Display.DEFAULT_DISPLAY ||
            app.type != AccessibilityWindowInfo.TYPE_APPLICATION || app.isInPictureInPictureMode) return@withWindows null
        val region = Region().also(app::getRegionInScreen)
        region.op(area, Region.Op.INTERSECT)
        region.op(strip, Region.Op.DIFFERENCE)
        for (other in windows) {
            if (other.id != app.id && other.displayId == app.displayId && other.layer >= app.layer) {
                region.op(Region().also(other::getRegionInScreen), Region.Op.DIFFERENCE)
            }
        }
        region.takeUnless { it.isEmpty }
    }
} catch (_: RuntimeException) {
    null
}

private fun Region.covers(rect: Rect) = !rect.isEmpty && !Region(rect).op(this, Region.Op.DIFFERENCE)
private fun ControlTarget.box() = Rect(left, top, right, bottom)
private fun PointF.square(margin: Int) = Rect(x.toInt() - margin / 2, y.toInt() - margin / 2,
    x.toInt() + margin / 2, y.toInt() + margin / 2)

private data class Swipe(val start: PointF, val end: PointF, val corridor: Rect)

private fun Region.avoid(screen: ControlScreen, scope: ControlTarget?) {
    for (target in screen.targets) {
        if (target == scope) continue
        val intercepts = scope != null && target.actionable && !scope.node.path.startsWith(target.node.path + ".")
        if (intercepts || target.blocksSwipe()) op(target.box(), Region.Op.DIFFERENCE)
    }
}

// A scoped swipe never falls back to the rest of the screen.
private fun Region.route(direction: ScrollDirection, screen: ControlScreen, margin: Int, scope: ControlTarget?): Swipe? {
    if (scope != null && !op(scope.box(), Region.Op.INTERSECT)) return null
    val area = bounds.apply { inset(margin, margin) }
    val horizontal = direction == ScrollDirection.LEFT || direction == ScrollDirection.RIGHT
    val length = if (horizontal) area.width() else area.height()
    val breadth = if (horizontal) area.height() else area.width()
    if (area.isEmpty || length < 4 * margin || scope == null && breadth < 4 * margin) return null
    avoid(screen, scope)
    for (lane in listOf(0, -1, 1)) {
        val cx = area.centerX() + if (horizontal) 0 else lane * area.width() / 4
        val cy = area.centerY() + if (horizontal) lane * area.height() / 4 else 0
        val dx = if (horizontal) area.width() / 4 else 0
        val dy = if (horizontal) 0 else area.height() / 4
        val path = Rect(cx - dx, cy - dy, cx + dx, cy + dy)
        val corridor = Rect(path).apply { inset(-margin / 2, -margin / 2) }
        if (!covers(corridor)) continue
        val low = PointF(path.left.toFloat(), path.top.toFloat())
        val high = PointF(path.right.toFloat(), path.bottom.toFloat())
        return when (direction) {
            ScrollDirection.UP, ScrollDirection.LEFT -> Swipe(high, low, corridor)
            ScrollDirection.DOWN, ScrollDirection.RIGHT -> Swipe(low, high, corridor)
        }
    }
    return null
}

// Two fingers move apart to zoom in or together to zoom out along the longer side of the target.
private fun Region.pinch(screen: ControlScreen, margin: Int, scope: ControlTarget, zoomIn: Boolean): List<Swipe>? {
    if (!op(scope.box(), Region.Op.INTERSECT)) return null
    val area = bounds.apply { inset(margin / 2, margin / 2) }
    avoid(screen, scope)
    val horizontal = area.width() >= area.height()
    val reach = (if (horizontal) area.width() else area.height()) * 3 / 8
    if (area.isEmpty || reach - margin < margin) return null
    for (lane in listOf(0, -1, 1)) {
        val cx = area.centerX() + if (horizontal) 0 else lane * area.width() / 4
        val cy = area.centerY() + if (horizontal) lane * area.height() / 4 else 0
        val dx = if (horizontal) reach else 0
        val dy = if (horizontal) 0 else reach
        val corridor = Rect(cx - dx, cy - dy, cx + dx, cy + dy).apply { inset(-margin / 2, -margin / 2) }
        if (!covers(corridor)) continue
        return listOf(-1, 1).map { side ->
            val near = PointF(cx + side * dx * margin / reach.toFloat(), cy + side * dy * margin / reach.toFloat())
            val far = PointF(cx + side * dx.toFloat(), cy + side * dy.toFloat())
            if (zoomIn) Swipe(near, far, corridor) else Swipe(far, near, corridor)
        }
    }
    return null
}

private fun Region.spot(screen: ControlScreen, margin: Int, scope: ControlTarget): PointF? {
    if (!op(scope.box(), Region.Op.INTERSECT)) return null
    val area = bounds
    avoid(screen, scope)
    for ((x, y) in listOf(0 to 0, 0 to -1, 0 to 1, -1 to 0, 1 to 0)) {
        val point = PointF(area.centerX() + x * area.width() / 4f, area.centerY() + y * area.height() / 4f)
        if (covers(point.square(margin))) return point
    }
    return null
}

private fun ControlService.checkedGesture(work: () -> Boolean, reply: (Boolean) -> Unit) {
    try {
        reads.execute {
            val ok = try { work() } catch (_: RuntimeException) { false }
            mainExecutor.execute { reply(ok) }
        }
    } catch (_: RejectedExecutionException) {
        reply(false)
    }
}

private fun line(start: PointF, end: PointF? = null) = Path().apply {
    moveTo(start.x, start.y)
    if (end != null) lineTo(end.x, end.y)
}

// Succeed only if Android finished the gesture while the run is still active.
private fun ControlService.send(
    running: () -> Boolean, vararg strokes: GestureDescription.StrokeDescription, done: (Boolean) -> Unit
) {
    val gesture = GestureDescription.Builder().apply { strokes.forEach(::addStroke) }.build()
    val listener = object : AccessibilityService.GestureResultCallback() {
        override fun onCompleted(gestureDescription: GestureDescription) = done(running())
        override fun onCancelled(gestureDescription: GestureDescription) = done(false)
    }
    val sent = try { running() && dispatchGesture(gesture, listener, null) } catch (_: RuntimeException) { false }
    if (!sent) done(false)
}

// Recheck the observed screen and every touched area right before dispatch.
private fun ControlService.recheck(
    source: SelectionSource, screen: ControlScreen, fresh: () -> ControlScreen?, strip: () -> Rect,
    running: () -> Boolean, areas: List<Rect>, complete: (Boolean) -> Unit, dispatch: () -> Unit
) = checkedGesture({ screen.stillMatches(fresh()) }) { same ->
    val region = if (same && running()) surface(source, strip()) else null
    if (region != null && areas.all(region::covers)) dispatch() else complete(false)
}

internal fun ControlService.agentSwipe(
    source: SelectionSource, screen: ControlScreen, direction: ScrollDirection, strip: () -> Rect,
    running: () -> Boolean, complete: (Boolean) -> Unit, target: ControlTarget? = null, fast: Boolean = false
) {
    if (!running() || !screen.canAgentSwipe(target)) return complete(false)
    val swipe = surface(source, strip())?.route(direction, screen, size / 3, target) ?: return complete(false)
    flySwipe(swipe.start, swipe.end) {
        recheck(source, screen, { tree.agentSnapshot(source, running) }, strip, running, listOf(swipe.corridor), complete) {
            val stroke = GestureDescription.StrokeDescription(line(swipe.start, swipe.end), 0, if (fast) 90L else 300L)
            send(running, stroke, done = complete)
        }
    }
}

internal fun ControlService.agentPinch(
    source: SelectionSource, screen: ControlScreen, target: ControlTarget, zoomIn: Boolean, strip: () -> Rect,
    running: () -> Boolean, complete: (Boolean) -> Unit, fresh: () -> ControlScreen? = { tree.agentSnapshot(source, running) }
) {
    if (!running() || !screen.canAgentZoom(target) || GestureDescription.getMaxStrokeCount() < 2) return complete(false)
    val fingers = surface(source, strip())?.pinch(screen, size / 3, target, zoomIn) ?: return complete(false)
    flySwipe(fingers[1].start, fingers[1].end) {
        recheck(source, screen, fresh, strip, running, listOf(fingers[0].corridor), complete) {
            val strokes = fingers.map { GestureDescription.StrokeDescription(line(it.start, it.end), 0, 400L) }
            send(running, *strokes.toTypedArray(), done = complete)
        }
    }
}

internal fun ControlService.agentDoubleTap(
    source: SelectionSource, screen: ControlScreen, target: ControlTarget, strip: () -> Rect,
    running: () -> Boolean, complete: (Boolean) -> Unit, fresh: () -> ControlScreen? = { tree.agentSnapshot(source, running) }
) {
    if (!running() || !screen.canAgentZoom(target)) return complete(false)
    val point = surface(source, strip())?.spot(screen, size / 3, target) ?: return complete(false)
    flySwipe(point, null) {
        recheck(source, screen, fresh, strip, running, listOf(point.square(size / 3)), complete) {
            send(running, GestureDescription.StrokeDescription(line(point), 0, 50L),
                GestureDescription.StrokeDescription(line(point), 150L, 50L), done = complete)
        }
    }
}

// Hold in place until Android reports a long press, then continue the same touch to the destination.
internal fun ControlService.agentHoldDrag(
    source: SelectionSource, screen: ControlScreen, from: ControlTarget, to: ControlTarget,
    strip: () -> Rect, running: () -> Boolean, complete: (Boolean) -> Unit
) {
    if (!running() || !screen.canAgentHoldDrag(from, to)) return complete(false)
    val margin = size / 3
    val start = surface(source, strip())?.spot(screen, margin, from) ?: return complete(false)
    val end = PointF(to.box().exactCenterX(), to.box().exactCenterY())
    val path = (0..8).map {
        PointF(start.x + (end.x - start.x) * it / 8, start.y + (end.y - start.y) * it / 8).square(margin)
    } + to.box()
    flySwipe(start, end) {
        recheck(source, screen, { tree.agentSnapshot(source, running) }, strip, running, path, complete) {
            val press = ViewConfiguration.getLongPressTimeout() + 300L
            val began = SystemClock.uptimeMillis()
            val hold = GestureDescription.StrokeDescription(line(start), 0, press, true)
            // Android reports a still stroke as finished at once. Keep the finger down until the long press fires.
            send({ true }, hold) { held ->
                if (!held) return@send complete(false)
                Handler(mainLooper).postDelayed({
                    val region = if (running()) surface(source, strip()) else null
                    if (region != null && path.all(region::covers)) {
                        send({ true }, hold.continueStroke(line(start, end), 0, 700L, false)) { complete(it && running()) }
                    } else {
                        // A popup, another window or Stop after the long press lifts the finger where it began.
                        send({ true }, hold.continueStroke(line(start), 0, 50L, false)) { complete(false) }
                    }
                }, (began + press - SystemClock.uptimeMillis()).coerceAtLeast(0))
            }
        }
    }
}

internal fun ControlService.agentDrag(
    source: SelectionSource, screen: ControlScreen, from: ControlTarget, to: ControlTarget,
    strip: () -> Rect, running: () -> Boolean, complete: (Boolean) -> Unit
) {
    fun visible(bar: Rect) = surface(source, bar)?.let { it.covers(from.box()) && it.covers(to.box()) } == true
    if (!running() || !screen.canAgentDrag(from, to) || !visible(strip())) return complete(false)
    fly(from, ControlStep.Drag(from.label, to.label), to) {
        val bar = strip()
        checkedGesture({ tree.agentDrag(source, screen, from, to, running) { visible(bar) } }) {
            complete(it && running())
        }
    }
}
