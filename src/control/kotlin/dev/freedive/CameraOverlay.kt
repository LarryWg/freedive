package dev.freedive

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import kotlin.math.abs
import kotlin.math.roundToInt

// Draws recognized text and Pip's marks over the live view. Boxes use PreviewView coordinates.
internal class CameraOverlay(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x30FFFFFF }
    private val chosen = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66A287FF }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = 0xD9FFFFFF.toInt()
    }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFFFF8B59.toInt()
    }
    private val tag = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6222136.toInt() }
    private val note = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFCFAF7.toInt()
        textSize = 14 * resources.displayMetrics.scaledDensity
        typeface = resources.getFont(R.font.pip_sans)
    }
    private val area = RectF()
    private val path = Path()
    private var downX = 0f
    private var downY = 0f
    private val access = Access()

    var boxes: List<CameraBox> = emptyList()
        private set
    var marks: List<Pair<CameraMark, CameraBox>> = emptyList()
        private set
    var outlined = true
        set(value) {
            field = value
            invalidate()
        }
    var selected: String? = null
        set(value) {
            field = value
            invalidate()
        }
    var onBox: (CameraBox) -> Unit = {}

    init {
        ViewCompat.setAccessibilityDelegate(this, access)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun show(boxes: List<CameraBox>, marks: List<Pair<CameraMark, CameraBox>>) {
        this.boxes = boxes
        this.marks = marks
        access.invalidateRoot()
        invalidate()
    }

    private fun CameraBox.area(pad: Float) = area.apply { set(left - pad, top - pad, right + pad, bottom + pad) }

    override fun onDraw(canvas: Canvas) {
        val corner = 6 * density
        if (outlined) for (box in boxes) {
            val shape = box.area(3 * density)
            canvas.drawRoundRect(shape, corner, corner, if (box.text == selected) chosen else fill)
            canvas.drawRoundRect(shape, corner, corner, edge)
        }
        for ((mark, box) in marks) when (mark.shape) {
            MarkShape.CIRCLE -> canvas.drawOval(box.area(10 * density), ink)
            MarkShape.ARROW -> arrow(canvas, box)
            MarkShape.LABEL -> label(canvas, box, mark.note.orEmpty())
        }
    }

    private fun arrow(canvas: Canvas, box: CameraBox) {
        val reach = 44 * density
        val tipX = box.left
        val tipY = box.bottom
        val fromX = (tipX - reach).coerceAtLeast(8 * density)
        val fromY = (tipY + reach).coerceAtMost(height - 8 * density)
        val head = 10 * density
        path.reset()
        path.moveTo(fromX, fromY)
        path.lineTo(tipX, tipY)
        path.moveTo(tipX, tipY + head)
        path.lineTo(tipX, tipY)
        path.lineTo(tipX - head, tipY)
        canvas.drawPath(path, ink)
    }

    private fun label(canvas: Canvas, box: CameraBox, text: String) {
        val pad = 8 * density
        val width = note.measureText(text) + 2 * pad
        val height = note.textSize + 2 * pad
        val left = box.left.coerceIn(0f, (this.width - width).coerceAtLeast(0f))
        val top = (box.top - height - 6 * density).let { if (it < 0) box.bottom + 6 * density else it }
        area.set(left, top, left + width, top + height)
        canvas.drawRoundRect(area, height / 2, height / 2, tag)
        canvas.drawText(text, left + pad, top + pad - note.ascent() - (note.descent() - note.ascent() - note.textSize) / 2, note)
    }

    private fun boxAt(x: Float, y: Float) =
        boxes.filter { it.contains(x, y, 8 * density) }.minByOrNull { (it.right - it.left) * (it.bottom - it.top) }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                return boxAt(event.x, event.y) != null
            }
            MotionEvent.ACTION_UP -> {
                if (abs(event.x - downX) > slop || abs(event.y - downY) > slop) return false
                val box = boxAt(event.x, event.y) ?: return false
                performClick()
                select(box)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick() = super.performClick()

    private fun select(box: CameraBox) {
        selected = box.text
        onBox(box)
    }

    override fun dispatchHoverEvent(event: MotionEvent) = access.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    private inner class Access : ExploreByTouchHelper(this) {
        override fun getVirtualViewAt(x: Float, y: Float) = boxAt(x, y)?.id ?: INVALID_ID

        override fun getVisibleVirtualViews(ids: MutableList<Int>) {
            boxes.forEach { ids += it.id }
        }

        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
            val box = boxes.find { it.id == id }
            if (box == null) {
                node.contentDescription = ""
                @Suppress("DEPRECATION") node.setBoundsInParent(Rect(0, 0, 1, 1))
                return
            }
            val marked = marks.filter { it.second.text == box.text }
            node.contentDescription = if (marked.isEmpty()) box.text else context.getString(
                R.string.camera_marked, box.text, marked.mapNotNull { it.first.note }.joinToString(", ")
            ).trim()
            @Suppress("DEPRECATION")
            node.setBoundsInParent(Rect(box.left.roundToInt(), box.top.roundToInt(), box.right.roundToInt(), box.bottom.roundToInt()))
            node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
        }

        override fun onPerformActionForVirtualView(id: Int, action: Int, arguments: Bundle?): Boolean {
            if (action != AccessibilityNodeInfoCompat.ACTION_CLICK) return false
            val box = boxes.find { it.id == id } ?: return false
            select(box)
            invalidateVirtualView(id)
            return true
        }
    }
}
