package dev.freedive

import android.app.Activity
import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.isVisible
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.roundToInt

// Shared items are quoted data. Nothing leaves the phone until the user taps Send.
class AskPip : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private var shared: SharedText? = null
    private var stream: Uri? = null
    private var picture: Bitmap? = null
    private var pending: (() -> Unit)? = null
    private lateinit var question: EditText
    private lateinit var send: ImageButton
    private lateinit var stop: ImageButton
    private lateinit var setup: Button
    private lateinit var preview: ImageView
    private lateinit var consent: CheckBox
    private lateinit var imageNote: TextView
    private lateinit var status: TextView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        preparePipWindow()
        val type = intent.type.orEmpty()
        if (intent.action != Intent.ACTION_SEND || !(type == "text/plain" || type.startsWith("image/"))) return finish()
        shared = sharedText(intent.getCharSequenceExtra(Intent.EXTRA_TEXT))
        stream = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM))
            ?.takeIf { type.startsWith("image/") && it.scheme == ContentResolver.SCHEME_CONTENT }
        with(ControlViews(this)) {
            question = field(R.string.share_hint, R.id.share_question).apply {
                // Wrap long questions while Enter still sends.
                setHorizontallyScrolling(false)
                maxLines = 4
                imeOptions = (imeOptions and EditorInfo.IME_MASK_ACTION.inv()) or EditorInfo.IME_ACTION_SEND
                setOnEditorActionListener { _, action, _ ->
                    if (action != EditorInfo.IME_ACTION_SEND) return@setOnEditorActionListener false
                    if (send.isEnabled && send.isVisible) submit()
                    true
                }
                onEdit { if (pending != null) cancel(R.string.model_cancelled) }
            }
            send = iconButton(R.drawable.pip_send, R.string.share_send, mint, Color.WHITE).apply {
                id = R.id.share_send
                setOnClickListener { submit() }
            }
            stop = iconButton(R.drawable.pip_stop, R.string.stop, rose, Color.WHITE).apply {
                id = R.id.share_stop
                visibility = View.GONE
                setOnClickListener { cancel(R.string.model_cancelled) }
            }
            setup = button(R.string.control_model_setup, R.id.control_model, Color.WHITE).apply {
                setTextColor(primaryText)
                setOnClickListener { startActivity(Intent(context, ModelSettings::class.java)) }
            }
            preview = ImageView(context).apply {
                id = R.id.share_picture
                adjustViewBounds = true
                maxHeight = dp(240)
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = shape(surface, 18)
                clipToOutline = true
                contentDescription = getString(R.string.share_picture)
                visibility = View.GONE
            }
            consent = check(R.string.share_picture_consent, R.id.share_picture_consent).apply {
                setTextColor(primaryText)
                setOnCheckedChangeListener { _, _ -> refresh() }
            }
            imageNote = label(size = 14)
            status = label(size = 16, color = primaryText).apply {
                id = R.id.share_status
                setTextIsSelectable(true)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                visibility = View.GONE
            }
            val content = page {
                header(R.string.share_title) { finish() }
                shared?.let { quote ->
                    line(label(size = 15, color = primaryText).apply {
                        id = R.id.share_quote
                        text = quote.text
                        maxLines = 8
                        ellipsize = TextUtils.TruncateAt.END
                        background = shape(surface, 18)
                        setPadding(dp(16), dp(12), dp(16), dp(12))
                        importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
                        setOnClickListener { maxLines = if (maxLines == 8) Int.MAX_VALUE else 8 }
                    }, 16)
                    if (quote.trimmed) line(label(R.string.share_trimmed, 14), 6)
                }
                if (stream != null) {
                    line(preview, 16)
                    line(consent, 6)
                    line(imageNote, 0)
                }
                row(*listOf(R.string.share_explain, R.string.share_translate, R.string.share_summarize).map { chip ->
                    button(chip).apply {
                        textSize = 14f
                        setOnClickListener { ask(getString(chip)) }
                    }
                }.toTypedArray(), gap = 16, stack = compact)
                line(LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                    background = shape(Color.WHITE, 26).apply { setStroke(dp(1), stroke) }
                    addView(question.apply { background = null }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(send)
                    addView(stop)
                }, 12)
                line(setup, 8)
                line(status, 14)
            }
            setContentView(content)
            // The page pads for the keyboard but does not scroll to the question or the answer below it.
            content.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                if (question.hasFocus()) content.post { content.reveal(question.parent as View, status) }
            }
        }
        if (shared == null && stream == null) status(R.string.share_nothing)
        stream?.let(::load)
        question.requestFocus()
    }

    // Scroll down to the lower view while the upper one stays in sight.
    private fun ScrollView.reveal(upper: View, lower: View) {
        fun box(view: View) = Rect().also {
            view.getDrawingRect(it)
            offsetDescendantRectToMyCoords(view, it)
        }
        val end = box(if (lower.isShown) lower else upper).bottom
        val delta = minOf(end - (scrollY + height - paddingBottom), box(upper).top - (scrollY + paddingTop))
        if (delta > 0) smoothScrollBy(0, delta)
    }

    private fun load(uri: Uri) {
        worker.execute {
            val bitmap = try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
                    val side = maxOf(info.size.width, info.size.height)
                    if (side > IMAGE_SIDE) {
                        val ratio = IMAGE_SIDE.toFloat() / side
                        decoder.setTargetSize(maxOf(1, (info.size.width * ratio).roundToInt()),
                            maxOf(1, (info.size.height * ratio).roundToInt()))
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            } catch (_: RuntimeException) {
                null
            }
            runOnUiThread {
                if (isDestroyed) {
                    bitmap?.recycle()
                    return@runOnUiThread
                }
                picture = bitmap
                preview.setImageBitmap(bitmap)
                preview.isVisible = bitmap != null
                if (bitmap == null) status(R.string.share_picture_error)
                refresh()
            }
        }
    }

    private fun ask(text: String) {
        question.setText(text)
        question.setSelection(question.length())
        question.requestFocus()
        getSystemService(InputMethodManager::class.java).showSoftInput(question, 0)
    }

    private fun refresh() {
        val session = ModelSession.current?.takeIf { it.config.isValid }
        val images = session != null && sharedImageAllowed(session.config)
        setup.isVisible = session == null
        consent.isVisible = picture != null && images
        if (!consent.isVisible) consent.isChecked = false
        imageNote.isVisible = picture != null && session != null
        imageNote.setText(if (images) R.string.share_picture_detail else R.string.share_picture_unsupported)
        send.isEnabled = pending == null && session != null && (shared != null || consent.isChecked)
        send.alpha = if (send.isEnabled) 1f else 0.4f
        send.isVisible = pending == null
        stop.isVisible = pending != null
    }

    private fun status(id: Int) = status(getString(id))

    private fun status(text: String) {
        status.text = text
        status.isVisible = text.isNotEmpty()
    }

    private fun cancel(reason: Int?) {
        pending?.invoke()
        pending = null
        refresh()
        if (reason != null) status(reason)
    }

    private fun submit() {
        val session = ModelSession.current?.takeIf { it.config.isValid } ?: return refresh()
        if (pending != null || !hasWindowFocus() || question.text.hasAmbiguousFormatting()) return
        val text = question.text.toString().trim()
        val image = picture?.takeIf { consent.isChecked && consent.isShown && sharedImageAllowed(session.config) }
        if (shared == null && image == null) return status(R.string.share_picture_needed)
        if (!standaloneMessage(text)) return status(R.string.model_refused)
        // Consent covers one request.
        consent.isChecked = false
        val stopRequest: () -> Unit
        val request: (AgentTurn) -> PlannerResult
        if (session.config.isRealtime) {
            val channel = session.connectRealtime()
            stopRequest = channel::close
            request = { turn -> channel.use { it.next(turn) } }
        } else {
            val client = session.newRequest()
            stopRequest = client::cancel
            request = { turn -> client.next(turn) }
        }
        pending = stopRequest
        refresh()
        status(getString(R.string.model_pending, session.config.model))
        worker.execute {
            if (ModelSession.current !== session) stopRequest()
            val data = image?.jpegData()
            val turn = if (image != null && data == null) null else shareTurn(text, shared, data)
            val result = turn?.let(request) ?: PlannerResult(error = PlannerError.INVALID_INPUT)
            runOnUiThread {
                if (pending !== stopRequest) return@runOnUiThread
                pending = null
                refresh()
                if (!hasWindowFocus() || ModelSession.current !== session || question.text.toString().trim() != text) {
                    return@runOnUiThread status(R.string.model_cancelled)
                }
                show(session, result)
            }
        }
    }

    private fun show(session: ModelSession, result: PlannerResult) {
        val action = result.action
        val problem = result.problem()
        status(when {
            problem != null -> getString(R.string.model_with_cost, getString(problem), session.usage(this, result.usage))
            action is AgentAction.Answer && isValidAnswer(action, null) -> action.text
            action == AgentAction.Blocked -> getString(R.string.agent_declined)
            else -> getString(R.string.share_answer_only)
        })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (!focused && pending != null) cancel(R.string.model_cancelled)
    }

    override fun onPause() {
        cancel(null)
        super.onPause()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        picture?.recycle()
        picture = null
        super.onDestroy()
    }
}
