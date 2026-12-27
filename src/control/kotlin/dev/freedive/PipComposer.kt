package dev.freedive

import android.graphics.Rect
import android.os.Build
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.widget.doAfterTextChanged

// Android 16 dispatches Back to the focused overlay instead of delivering a key event.
internal fun View.handleOverlayBack(close: () -> Unit): (() -> Unit)? {
    if (Build.VERSION.SDK_INT < 33) return null
    val dispatcher = findOnBackInvokedDispatcher() ?: return null
    val callback = OnBackInvokedCallback(close)
    dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
    return { dispatcher.unregisterOnBackInvokedCallback(callback) }
}

// Keep the app in focus until a person actually starts writing.
internal class PipComposer(
    private val service: ControlService,
    private val manager: WindowManager,
    val model: ModelSession?,
    private val begin: () -> Unit,
    private val replace: (String) -> Boolean
) : AutoCloseable {
    private val params = service.layout().apply {
        softInputMode = LayoutParams.SOFT_INPUT_ADJUST_NOTHING
    }
    private val requested = Rect()
    private var removeBack: (() -> Unit)? = null
    var bottomLimit = service.area.bottom
        private set
    var editing = false
        private set
    private val root = ControlViews(service).pipBar { service.openConversation() }.apply {
        importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        filterTouchesWhenObscured = true
        options = { service.barOptions() }
        speak.setOnClickListener { service.barMicrophone() }
    }
    private val input = root.input.apply {
        isCursorVisible = false
        isSingleLine = false
        maxLines = 1
        setHorizontallyScrolling(true)
        setRawInputType(inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE.inv())
        imeOptions = (imeOptions and EditorInfo.IME_MASK_ACTION.inv()) or EditorInfo.IME_ACTION_SEND
        onEditorSubmit(EditorInfo.IME_ACTION_SEND) { submit() }
        setOnFocusChangeListener { _, focused ->
            if (focused && !editing && isInTouchMode) edit()
        }
        setOnClickListener { edit() }
        setOnKeyListener { _, key, event ->
            if (key != KeyEvent.KEYCODE_BACK) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) back()
            true
        }
    }
    private val send = root.submit.apply { setOnClickListener { submit() } }
    var followUp: ((String) -> Boolean)? = null
        set(value) {
            field = value
            val reply = value != null
            input.id = if (reply) R.id.pip_follow_up else R.id.pip_redirect_input
            send.id = if (reply) R.id.pip_follow_up_send else R.id.pip_redirect_send
            send.contentDescription = service.getString(if (reply) R.string.pip_follow_up_send else R.string.pip_redirect)
        }

    init {
        followUp = null
        root.setOnApplyWindowInsetsListener { _, insets ->
            if (editing) {
                // The window reports visibility first. Its local insets only describe overlap.
                val ime = WindowInsets.Type.ime()
                val bottom = if (!insets.isVisible(ime)) service.area.bottom else {
                    val metrics = manager.currentWindowMetrics
                    val keyboard = metrics.windowInsets.getInsets(ime).bottom
                    val margin = (8 * service.resources.displayMetrics.density).toInt()
                    (metrics.bounds.bottom - keyboard - margin)
                        .coerceIn(service.area.top + requested.height(), service.area.bottom)
                }
                if (bottom != bottomLimit) {
                    bottomLimit = bottom
                    layout()
                }
            }
            insets
        }
        root.viewTreeObserver.addOnWindowFocusChangeListener { focused ->
            if (focused && editing) input.windowInsetsController?.show(WindowInsets.Type.ime())
            update()
        }
        input.doAfterTextChanged {
            if (!editing && !it.isNullOrEmpty()) edit()
            update()
            if (editing && root.parent != null && !service.taskInput && followUp == null) layout()
        }
        update()
    }

    val bounds get() = Rect(params.x, params.y, params.x + params.width, params.y + params.height)

    fun place(box: Rect, compact: Boolean) {
        requested.set(box)
        root.compact = compact
        layout()
    }

    private fun layout() {
        val box = Rect(requested)
        val wrap = editing && !service.taskInput && followUp == null
        if ((input.maxLines > 1) != wrap) {
            input.maxLines = if (wrap) 3 else 1
            input.setHorizontallyScrolling(!wrap)
        }
        if (wrap && !input.text.isNullOrEmpty()) {
            root.measure(View.MeasureSpec.makeMeasureSpec(box.width(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(bottomLimit - service.area.top, View.MeasureSpec.AT_MOST))
            box.bottom = box.top + root.measuredHeight
        }
        if (box.bottom > bottomLimit) box.offset(0, bottomLimit - box.bottom)
        if (root.parent != null && box == bounds) return
        params.width = box.width()
        params.height = box.height()
        params.x = box.left
        params.y = box.top
        if (root.parent == null) manager.addView(root, params) else manager.updateViewLayout(root, params)
        service.positionHandle()
    }

    fun edit() {
        if (root.parent == null) return
        if (!editing) {
            editing = true
            begin()
            if (root.parent == null) return
            if (root.compact && !service.positionInput(null)) return
            params.flags = params.flags and LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            manager.updateViewLayout(root, params)
            removeBack = root.handleOverlayBack(::back)
        }
        input.isCursorVisible = true
        input.requestFocus()
        if (input.hasWindowFocus()) input.windowInsetsController?.show(WindowInsets.Type.ime())
    }

    private fun back() {
        if (!editing) return
        // Android can deliver the same Back press to both the keyboard and this window.
        if (root.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true ||
            service.keyboardVisible(onFailure = false)) hideKeyboard()
        else service.cancelDraft()
    }

    fun reset() {
        if (!editing) return
        removeBack?.invoke()
        removeBack = null
        hideKeyboard()
        input.isCursorVisible = false
        input.text.clear()
        input.clearFocus()
        editing = false
        bottomLimit = service.area.bottom
        params.flags = params.flags or LayoutParams.FLAG_NOT_FOCUSABLE
        if (root.parent != null) manager.updateViewLayout(root, params)
    }

    private fun update() {
        val empty = input.text.isNullOrBlank()
        root.speak.isEnabled = empty
        root.more.isEnabled = empty
        root.refresh()
        send.isEnabled = editing && root.hasWindowFocus() && input.text.toString().trim().isVisibleValue(MAX_GOAL) &&
            !input.text.hasAmbiguousFormatting()
        send.alpha = if (send.isEnabled) 1f else 0.45f
    }

    private fun submit() {
        if (!root.isAttachedToWindow || !root.hasWindowFocus() || !send.isEnabled ||
            model !== ModelSession.current) return
        val message = input.text.toString().trim()
        if (parseCommand(message) == Command.Stop) {
            service.showHandle()
            return
        }
        val reply = followUp
        if (reply != null && !validAgentGoal(message)) {
            Toast.makeText(service, R.string.model_refused, Toast.LENGTH_SHORT).show()
            return
        }
        // Relinquish keyboard focus without removing the resting bar between turns.
        reset()
        if (!(reply ?: replace)(message)) {
            service.showHandle()
            Toast.makeText(service, R.string.pip_follow_up_expired, Toast.LENGTH_SHORT).show()
        }
    }

    private fun hideKeyboard() {
        if (editing) service.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0)
    }

    override fun close() {
        if (root.parent == null) return
        removeBack?.invoke()
        removeBack = null
        hideKeyboard()
        manager.removeViewImmediate(root)
    }
}
