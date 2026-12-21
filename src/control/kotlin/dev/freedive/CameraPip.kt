package dev.freedive

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.mlkit.vision.MlKitAnalyzer
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.moduleinstall.InstallStatusListener
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallClient
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executors

internal fun Context.openCamera(fromPip: Boolean) {
    val intent = Intent(this, CameraPip::class.java).putExtra(CameraPip.RESTORE, fromPip)
    if (this !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    startActivity(intent)
}

// Frames stay in memory. Only recognized text, or a photo chosen for one question, can reach the model.
class CameraPip : Activity(), LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    private lateinit var preview: PreviewView
    private lateinit var still: ImageView
    private lateinit var scene: CameraOverlay
    private lateinit var pip: PipButton
    private lateinit var gate: LinearLayout
    private lateinit var gateText: TextView
    private lateinit var allow: Button
    private lateinit var settings: Button
    private lateinit var controls: LinearLayout
    private lateinit var card: LinearLayout
    private lateinit var cardText: TextView
    private lateinit var status: TextView
    private lateinit var read: Button
    private lateinit var ask: Button
    private lateinit var freeze: Button
    private lateinit var askPanel: LinearLayout
    private lateinit var photo: CheckBox
    private lateinit var disclosure: TextView
    private lateinit var entry: CommandPill
    private lateinit var stop: Button
    private lateinit var retry: Button
    private var reader = TextReader.CHECKING
    private var ocr: ImageAnalysis.Analyzer? = null
    private var controller: LifecycleCameraController? = null
    private var recognizer: TextRecognizer? = null
    private val analysis = Executors.newSingleThreadExecutor()
    private val worker = Executors.newSingleThreadExecutor()
    private val files = Executors.newSingleThreadExecutor()
    private val throttle = CameraThrottle()
    private val tracker = MarkTracker()
    private var boxes = emptyList<CameraBox>()
    private var frozen: Bitmap? = null
    private var asking = false
    private var pending: (() -> Unit)? = null
    private var speech: TextToSpeech? = null
    private var speechReady: Boolean? = null
    private var queued: String? = null
    private val voice by lazy { LocalVoice(this) }

    override fun getLifecycle(): Lifecycle = registry

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        registry.currentState = Lifecycle.State.CREATED
        preparePipWindow()
        setContentView(layout())
        refreshGate()
    }

    override fun onStart() {
        super.onStart()
        registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
    }

    override fun onResume() {
        super.onResume()
        registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        refreshGate()
        refreshAsk()
    }

    override fun onPause() {
        cancelAsk(null)
        voice.cancel()
        speech?.stop()
        registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        super.onPause()
    }

    override fun onStop() {
        registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onStop()
    }

    override fun onDestroy() {
        registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        controller?.clearImageAnalysisAnalyzer()
        recognizer?.close()
        analysis.shutdown()
        worker.shutdownNow()
        files.shutdown()
        speech?.shutdown()
        still.setImageDrawable(null)
        frozen?.recycle()
        frozen = null
        if (isFinishing && intent.getBooleanExtra(RESTORE, false)) ControlService.connected?.showHandle()
        super.onDestroy()
    }

    private fun layout(): View = with(ControlViews(this)) {
        val glass = 0xCC222136.toInt()
        fun chip(title: Int, id: Int) = button(title, id, glass).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
        }
        preview = PreviewView(context).apply {
            id = R.id.camera_preview
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        still = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        scene = CameraOverlay(context).apply {
            id = R.id.camera_overlay
            contentDescription = getString(R.string.camera_view)
            onBox = ::chosen
        }
        val close = iconButton(R.drawable.answer_close, R.string.camera_close, glass, Color.WHITE).apply {
            id = R.id.camera_close
            setOnClickListener { finish() }
        }
        pip = PipButton(context).apply {
            id = R.id.camera_pip
            contentDescription = getString(R.string.camera_pip)
            setOnClickListener { listen() }
        }
        cardText = label(size = 16, color = Color.WHITE).apply {
            id = R.id.camera_answer
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setTextIsSelectable(true)
        }
        val speak = chip(R.string.camera_speak, R.id.camera_speak).apply { setOnClickListener { speak(cardText.text.toString()) } }
        val copy = chip(R.string.camera_copy, R.id.camera_copy).apply { setOnClickListener { copy(cardText.text.toString()) } }
        val dismiss = chip(R.string.camera_dismiss, R.id.camera_dismiss).apply { setOnClickListener { clearCard() } }
        card = column().apply {
            background = shape(0xD9222136.toInt(), 22)
            setPadding(dp(14), dp(12), dp(14), dp(8))
            visibility = View.GONE
            line(cardText, 0)
            row(speak, copy, dismiss, gap = 6)
        }
        val top = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(close)
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(pip, dp(64), dp(64))
        }
        status = label(size = 14, color = Color.WHITE).apply {
            id = R.id.camera_status
            gravity = Gravity.CENTER
            background = shape(0xB3222136.toInt(), 16)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        read = chip(R.string.camera_read, R.id.camera_read).apply { setOnClickListener { mode(false) } }
        ask = chip(R.string.camera_ask, R.id.camera_ask).apply { setOnClickListener { mode(true) } }
        freeze = chip(R.string.camera_freeze, R.id.camera_freeze).apply { setOnClickListener { toggleFreeze() } }
        val save = chip(R.string.camera_save, R.id.camera_save).apply { setOnClickListener { save() } }
        photo = CheckBox(context).apply {
            id = R.id.camera_photo
            setText(R.string.camera_photo)
            setTextColor(Color.WHITE)
            buttonTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            minHeight = dp(48)
            isSaveEnabled = false
            setOnCheckedChangeListener { _, _ -> refreshAsk() }
        }
        disclosure = label(size = 13, color = 0xE6FFFFFF.toInt())
        entry = CommandPill(context).apply {
            submit.contentDescription = getString(R.string.camera_send)
            speak.setOnClickListener { listen() }
            submit.setOnClickListener { submitQuestion() }
        }
        entry.input.apply {
            id = R.id.camera_prompt
            setHint(R.string.camera_hint)
            imeOptions = (imeOptions and EditorInfo.IME_MASK_ACTION.inv()) or EditorInfo.IME_ACTION_SEND
            onEditorSubmit(EditorInfo.IME_ACTION_SEND) { submitQuestion() }
            onEdit { entry.refresh() }
        }
        stop = chip(R.string.stop, R.id.camera_stop).apply {
            visibility = View.GONE
            setOnClickListener { cancelAsk(R.string.model_cancelled) }
        }
        askPanel = column().apply {
            visibility = View.GONE
            background = shape(0xB3222136.toInt(), 22)
            setPadding(dp(10), dp(4), dp(10), dp(10))
            line(photo, 0)
            line(disclosure, 0)
            line(entry, 6)
            line(stop, 6)
        }
        retry = chip(R.string.camera_retry, R.id.camera_retry).apply {
            visibility = View.GONE
            setOnClickListener { prepareReader() }
        }
        controls = column().apply {
            line(status, 0)
            line(retry, 6)
            line(askPanel, 8)
            row(read, ask, freeze, save, gap = 6, stack = config.fontScale > 1.6f)
        }
        gateText = label(R.string.camera_rationale, 16, Color.WHITE).apply { id = R.id.camera_rationale }
        allow = button(R.string.camera_continue, R.id.camera_continue, mint).apply {
            setOnClickListener {
                getSharedPreferences("control_options", MODE_PRIVATE).edit { putBoolean("camera_asked", true) }
                requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA)
            }
        }
        settings = button(R.string.camera_settings, R.id.camera_settings, mint).apply {
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
            }
        }
        gate = column().apply {
            background = shape(0xF2222136.toInt(), 26)
            setPadding(dp(20), dp(20), dp(20), dp(16))
            line(title(R.string.camera_title, 22).apply { setTextColor(Color.WHITE) }, 0)
            line(gateText, 8)
            line(allow, 16)
            line(settings, 8)
        }
        val chrome = column().apply {
            line(top, 0)
            line(card, 8)
            addView(View(context), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            line(controls, 8)
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or
                    WindowInsets.Type.displayCutout())
                view.setPadding(bars.left + dp(12), bars.top + dp(8), bars.right + dp(12), bars.bottom + dp(12))
                insets
            }
        }
        FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            addView(preview, MATCH_PARENT, MATCH_PARENT)
            addView(still, MATCH_PARENT, MATCH_PARENT)
            addView(scene, MATCH_PARENT, MATCH_PARENT)
            addView(chrome, MATCH_PARENT, MATCH_PARENT)
            addView(gate, FrameLayout.LayoutParams(minOf(dp(420), dp(config.screenWidthDp) - dp(32)), WRAP_CONTENT, Gravity.CENTER))
            mode(false)
        }
    }

    private fun refreshGate() {
        val granted = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val asked = getSharedPreferences("control_options", MODE_PRIVATE).getBoolean("camera_asked", false)
        val state = cameraGate(granted, asked, shouldShowRequestPermissionRationale(Manifest.permission.CAMERA))
        gate.isVisible = state != CameraGate.READY
        gateText.setText(if (state == CameraGate.BLOCKED) R.string.camera_blocked else R.string.camera_rationale)
        allow.isVisible = state == CameraGate.RATIONALE
        settings.isVisible = state == CameraGate.BLOCKED
        controls.isVisible = state == CameraGate.READY
        pip.isVisible = state == CameraGate.READY
        if (state == CameraGate.READY) startCamera()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        when (requestCode) {
            CAMERA -> refreshGate()
            MICROPHONE -> if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) listen()
                else say(R.string.pip_mic_off)
        }
    }

    private fun startCamera() {
        if (controller != null) return
        val client = TextRecognition.getClient(
            if (resources.configuration.locales[0].language == "zh") ChineseTextRecognizerOptions.Builder().build()
            else TextRecognizerOptions.DEFAULT_OPTIONS
        )
        recognizer = client
        val camera = LifecycleCameraController(this).apply {
            setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
            imageAnalysisBackpressureStrategy = ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
        }
        ocr = Throttled(MlKitAnalyzer(listOf(client), ImageAnalysis.COORDINATE_SYSTEM_VIEW_REFERENCED, mainExecutor) { result ->
            if (controller !== camera || frozen != null || isFinishing) return@MlKitAnalyzer
            recognized(result.getValue(client) ?: return@MlKitAnalyzer)
        }, throttle)
        controller = camera
        preview.controller = camera
        camera.initializationFuture.addListener({
            if (isDestroyed) return@addListener
            val ready = try {
                camera.initializationFuture.get()
                when {
                    camera.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> true
                    camera.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> {
                        camera.cameraSelector = CameraSelector.DEFAULT_FRONT_CAMERA
                        true
                    }
                    else -> false
                }
            } catch (_: Exception) {
                false
            }
            if (!ready) say(R.string.camera_unavailable) else if (frozen == null) camera.bindToLifecycle(this)
        }, mainExecutor)
        prepareReader()
    }

    // Google Play services downloads the recognizer once. Until then only a chosen photo can describe the view.
    private fun prepareReader() {
        val api = recognizer ?: return
        if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this) != ConnectionResult.SUCCESS) {
            return readerState(TextReader.UNSUPPORTED)
        }
        readerState(TextReader.CHECKING)
        val modules = ModuleInstall.getClient(this)
        modules.areModulesAvailable(api)
            .addOnSuccessListener(mainExecutor) { if (it.areModulesAvailable()) readerState(TextReader.READY) else install(modules) }
            .addOnFailureListener(mainExecutor) { readerState(TextReader.FAILED) }
    }

    private fun install(modules: ModuleInstallClient) {
        val api = recognizer ?: return
        readerState(TextReader.DOWNLOADING)
        val listener = object : InstallStatusListener {
            override fun onInstallStatusUpdated(update: ModuleInstallStatusUpdate) {
                val state = when (update.installState) {
                    ModuleInstallStatusUpdate.InstallState.STATE_COMPLETED -> TextReader.READY
                    ModuleInstallStatusUpdate.InstallState.STATE_FAILED,
                    ModuleInstallStatusUpdate.InstallState.STATE_CANCELED -> TextReader.FAILED
                    else -> return
                }
                modules.unregisterListener(this)
                readerState(state)
            }
        }
        modules.installModules(ModuleInstallRequest.newBuilder().addApi(api).setListener(listener, mainExecutor).build())
            .addOnSuccessListener(mainExecutor) {
                if (it.areModulesAlreadyInstalled()) {
                    modules.unregisterListener(listener)
                    readerState(TextReader.READY)
                }
            }
            .addOnFailureListener(mainExecutor) {
                modules.unregisterListener(listener)
                readerState(TextReader.FAILED)
            }
    }

    private fun readerState(state: TextReader) {
        if (isDestroyed || recognizer == null) return
        reader = state
        retry.isVisible = state == TextReader.FAILED
        val analyzer = ocr
        if (state == TextReader.READY && analyzer != null) {
            controller?.setImageAnalysisAnalyzer(analysis, analyzer)
            ocr = null
            say(R.string.camera_looking)
        }
        readerMessage(state)?.let(::say)
        refreshAsk()
    }

    private fun recognized(text: Text) {
        val lines = text.textBlocks.flatMap { it.lines }.mapNotNull { line ->
            val bounds = line.boundingBox ?: return@mapNotNull null
            CameraBox(0, line.text, bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat())
        }
        boxes = cameraBoxes(lines)
        tracker.update(boxes, SystemClock.uptimeMillis())
        scene.show(boxes, tracker.placed)
        if (pending == null && !card.isVisible) say(if (boxes.isEmpty()) R.string.camera_no_text else
            if (asking) R.string.camera_ask_hint else R.string.camera_tap_hint)
    }

    private fun mode(question: Boolean) {
        asking = question
        read.isSelected = !question
        ask.isSelected = question
        read.alpha = if (question) 0.7f else 1f
        ask.alpha = if (question) 1f else 0.7f
        askPanel.isVisible = question
        scene.outlined = !question || tracker.placed.isEmpty()
        if (!question) {
            hideKeyboard()
            voice.cancel()
        }
        refreshAsk()
    }

    private fun refreshAsk() {
        if (!::photo.isInitialized) return
        val session = ModelSession.current
        val vision = session != null && session.config.supportsVision && !session.config.isRealtime
        photo.isVisible = vision
        if (!vision) photo.isChecked = false
        val block = askBlock(reader, session != null, vision, photo.isChecked)
        val usable = session != null && block != AskBlock.NO_READER && pending == null
        entry.input.isEnabled = usable
        disclosure.text = when {
            session == null -> getString(R.string.camera_no_model)
            block == AskBlock.NO_READER -> getString(R.string.camera_no_reader, session.config.model)
            block == AskBlock.NEEDS_PHOTO -> getString(R.string.camera_needs_photo)
            photo.isChecked -> getString(R.string.camera_sends_photo, session.config.model)
            else -> getString(R.string.camera_sends, session.config.model)
        }
        entry.refresh(showActions = usable)
        stop.isVisible = pending != null
    }

    private fun chosen(box: CameraBox) {
        showCard(box.text)
        speak(box.text)
    }

    private fun showCard(text: String) {
        cardText.text = text
        card.isVisible = true
        status.isVisible = false
    }

    private fun clearCard() {
        card.isVisible = false
        scene.selected = null
        tracker.clear()
        scene.show(boxes, tracker.placed)
        scene.outlined = true
        speech?.stop()
    }

    private fun say(message: Int) = say(getString(message))

    private fun say(message: String) {
        if (status.text.toString() == message) return
        status.text = message
        status.isVisible = message.isNotEmpty()
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(entry.input.windowToken, 0)
    }

    private fun listen() {
        if (controller == null) return
        if (!asking) mode(true)
        if (ModelSession.current == null) return say(R.string.camera_no_model)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MICROPHONE)
        }
        if (voice.isListening) {
            voice.cancel()
            pip.mood = PipMood.IDLE
            return say("")
        }
        hideKeyboard()
        voice.language = VoicePreference.language
        pip.mood = PipMood.LISTENING
        say(R.string.camera_listening)
        voice.start({ partial -> say(partial) }, { final ->
            pip.mood = PipMood.IDLE
            entry.input.setText(final)
            submitQuestion()
        }, { message ->
            pip.mood = PipMood.ERROR
            say(message)
        })
    }

    private fun submitQuestion() {
        val session = ModelSession.current ?: return say(R.string.camera_no_model)
        if (pending != null || !hasWindowFocus() || entry.input.text.hasAmbiguousFormatting()) return
        val question = entry.input.text.toString().trim()
        if (question.isEmpty()) return
        if (parseCommand(question) == Command.Stop) {
            entry.input.text.clear()
            return say(R.string.stopped)
        }
        if (!validAgentGoal(question)) return say(R.string.model_refused)
        hideKeyboard()
        val vision = session.config.supportsVision && !session.config.isRealtime
        if (askBlock(reader, true, vision, photo.isChecked) != AskBlock.NONE) return say(disclosure.text.toString())
        val include = photo.isChecked && vision
        photo.isChecked = false
        val shot = if (include) frozen?.let { it.copy(it.config ?: Bitmap.Config.ARGB_8888, false) } ?: preview.bitmap else null
        if (include && shot == null) return say(R.string.camera_photo_failed)
        val shown = boxes
        val stopRequest: () -> Unit
        val send: (AgentTurn) -> PlannerResult
        if (session.config.isRealtime) {
            if (!session.config.isValid) return say(R.string.model_invalid)
            val channel = session.connectRealtime()
            stopRequest = channel::close
            send = { turn -> channel.use { it.next(turn) } }
        } else {
            val client = session.newRequest()
            stopRequest = client::cancel
            send = client::next
        }
        pending = stopRequest
        pip.mood = PipMood.THINKING
        say(getString(R.string.model_pending, session.config.model))
        refreshAsk()
        worker.execute {
            val image = shot?.jpegThumbnail()
            val request = cameraRequest(question, shown, image, include, vision)
            val result = if (request == null || include && request.image == null) null else {
                if (ModelSession.current !== session) stopRequest()
                send(AgentTurn(question, null, emptyList(), emptyList(), image = request.image,
                    standalone = true, camera = request.input))
            }
            runOnUiThread {
                if (pending !== stopRequest) return@runOnUiThread
                pending = null
                refreshAsk()
                when {
                    !hasWindowFocus() || ModelSession.current !== session -> cancelAsk(R.string.model_cancelled)
                    request == null -> failed(getString(R.string.model_refused))
                    result == null -> failed(getString(R.string.camera_photo_failed))
                    else -> answered(session, request, result)
                }
            }
        }
    }

    private fun answered(session: ModelSession, request: CameraRequest, result: PlannerResult) {
        val cost = session.usage(this, result.usage)
        val problem = result.problem()
        if (problem != null) return failed(getString(R.string.model_with_cost, getString(problem), cost))
        if (result.action == AgentAction.Blocked) return failed(getString(R.string.agent_declined))
        val answer = cameraAnswer(result.action, request.shared)
            ?: return failed(getString(R.string.model_with_cost, getString(R.string.model_format), cost))
        val now = SystemClock.uptimeMillis()
        tracker.attach(answer.marks, request.shared, now)
        if (frozen == null) tracker.update(boxes, now)
        scene.outlined = tracker.placed.isEmpty()
        scene.show(boxes, tracker.placed)
        entry.input.text.clear()
        pip.mood = PipMood.DONE
        showCard(answer.text)
    }

    private fun failed(message: String) {
        pip.mood = PipMood.ERROR
        say(message)
    }

    private fun cancelAsk(reason: Int?) {
        val request = pending ?: return
        pending = null
        request()
        pip.mood = PipMood.IDLE
        reason?.let(::say)
        refreshAsk()
    }

    private fun toggleFreeze() {
        val camera = controller ?: return
        val frame = frozen
        if (frame != null) {
            still.setImageDrawable(null)
            still.isVisible = false
            frame.recycle()
            frozen = null
            tracker.keep(SystemClock.uptimeMillis())
            camera.bindToLifecycle(this)
            freeze.setText(R.string.camera_freeze)
            return
        }
        val shot = preview.bitmap ?: return say(R.string.camera_unavailable)
        frozen = shot
        still.setImageBitmap(shot)
        still.isVisible = true
        camera.unbind()
        freeze.setText(R.string.camera_resume)
        say(R.string.camera_frozen)
    }

    private fun save() {
        val frame = frozen?.copy(Bitmap.Config.ARGB_8888, true)
            ?: preview.bitmap?.let { it.copy(Bitmap.Config.ARGB_8888, true).also { _ -> it.recycle() } }
            ?: return say(R.string.camera_save_failed)
        val selected = scene.selected
        scene.selected = null
        if (scene.width == frame.width && scene.height == frame.height) scene.draw(Canvas(frame))
        scene.selected = selected
        files.execute {
            val saved = savePicture { frame.compress(Bitmap.CompressFormat.PNG, 100, it) }
            frame.recycle()
            runOnUiThread { if (!isDestroyed) say(if (saved) R.string.camera_saved else R.string.camera_save_failed) }
        }
    }

    private fun copy(text: String) {
        if (text.isEmpty()) return
        try {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(getString(R.string.camera_title), text))
            say(R.string.camera_copied)
        } catch (_: RuntimeException) {
            say(R.string.pip_draft_copy_failed)
        }
    }

    // Speak only with a voice installed on the phone.
    private fun speak(text: String) {
        if (text.isEmpty()) return
        val engine = speech
        when {
            engine == null -> {
                queued = text
                speech = TextToSpeech(this) { code -> runOnUiThread { voiceReady(code) } }
            }
            speechReady == true -> engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "camera")
            speechReady == false -> say(R.string.camera_no_voice)
            else -> queued = text
        }
    }

    private fun voiceReady(code: Int) {
        val engine = speech ?: return
        val choice = if (code == TextToSpeech.SUCCESS) offlineVoice(engine) else null
        speechReady = choice != null
        val text = queued
        queued = null
        if (choice == null) return say(R.string.camera_no_voice)
        engine.voice = choice
        if (text != null && !isFinishing) engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "camera")
    }

    private fun offlineVoice(engine: TextToSpeech): Voice? {
        val language = resources.configuration.locales[0].language
        return try {
            engine.voices?.filter {
                !it.isNetworkConnectionRequired && it.locale.language == language &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features
            }?.minByOrNull { it.latency }
        } catch (_: RuntimeException) {
            null
        }
    }

    // Keep OCR at a few frames per second.
    private class Throttled(private val inner: ImageAnalysis.Analyzer, private val gate: CameraThrottle) : ImageAnalysis.Analyzer {
        override fun analyze(image: ImageProxy) {
            if (gate.ready(SystemClock.uptimeMillis())) inner.analyze(image) else image.close()
        }

        override fun getDefaultTargetResolution(): Size? = inner.defaultTargetResolution
        override fun getTargetCoordinateSystem() = inner.targetCoordinateSystem
        override fun updateTransform(matrix: Matrix?) = inner.updateTransform(matrix)
    }

    companion object {
        const val RESTORE = "dev.freedive.camera.RESTORE"
        private const val CAMERA = 1
        private const val MICROPHONE = 2
    }
}
