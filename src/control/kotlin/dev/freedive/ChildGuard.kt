package dev.freedive

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo as Window
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.edit
import java.util.Base64

internal class ChildPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("child_mode", Context.MODE_PRIVATE)

    val active get() = prefs.getBoolean("active", false)
    val apps: List<String> get() = prefs.getString("apps", "").orEmpty().split(',').filter { it.isNotBlank() }
    val limitMinutes get() = prefs.getInt("limit", 30)
    val started get() = prefs.getLong("started", 0L)
    val consent get() = ChildConsent(
        phone = prefs.getString("model", null) == "phone",
        cloud = prefs.getString("cloud", null)?.takeIf { prefs.getString("model", null) == "cloud" },
        screen = prefs.getBoolean("screen", false)
    )

    fun start(apps: List<String>, pin: String, limit: Int, consent: ChildConsent, now: Long) {
        val salt = ChildPin.salt()
        val encoder = Base64.getEncoder()
        prefs.edit(commit = true) {
            putString("apps", apps.joinToString(","))
            putString("salt", encoder.encodeToString(salt))
            putString("hash", encoder.encodeToString(ChildPin.hash(pin, salt)))
            putInt("limit", limit)
            putString("model", if (consent.phone) "phone" else if (consent.cloud != null) "cloud" else "none")
            putString("cloud", consent.cloud)
            putBoolean("screen", consent.screen)
            putLong("started", now)
            putBoolean("active", true)
        }
    }

    fun matches(pin: String): Boolean {
        val decoder = Base64.getDecoder()
        val salt = prefs.getString("salt", null) ?: return false
        val hash = prefs.getString("hash", null) ?: return false
        return ChildPin.matches(pin, decoder.decode(salt), decoder.decode(hash))
    }

    fun finish() = prefs.edit(commit = true) {
        putBoolean("active", false)
        remove("salt")
        remove("hash")
    }
}

internal val PlannerConfig.childTag get() = "${provider.name}:$model"

// Keeps a child in approved apps, covers risky controls and ends with the parent's PIN.
internal class ChildGuard(private val service: ControlService, private val manager: WindowManager) {
    private val prefs = ChildPrefs(service)
    private val approved = prefs.apps.toSet()
    val labels = prefs.apps.map(service::appLabel)
    val consent = prefs.consent
    private val ui = ControlViews(service)
    private val main = Handler(Looper.getMainLooper())
    private val gate = PinGate(SystemClock::elapsedRealtime)
    private val clock = ChildClock(prefs.limitMinutes.takeIf { it > 0 }?.let { it * 60_000L }, prefs.started)
    private val pool = mutableListOf<TextView>()
    private var shown = emptyList<Box>()
    private var keyboard = emptyList<Box>()
    private var current: String? = null
    private var last: String? = prefs.apps.firstOrNull()
    private var modelLabels = emptySet<String>()
    private var guarded: Int? = null
    private var guarding: PlannerClient? = null
    private var guardedAt = 0L
    private var bounced = 0L
    private var scans = 0
    private var note: View? = null
    private var lock: View? = null
    private var resting = false
    private var active = false
    private var previousModel: ModelSession? = null
    private var swapped = false
    private var previousAccess: ScreenAccess? = null

    private val check = Runnable { checkWindow() }
    private val refresh = Runnable { scan() }
    private val ask = Runnable { askModel() }
    private val tick = Runnable { tick() }

    fun approves(pkg: String) = pkg in approved

    fun permits(model: ModelSession) =
        consent.permits(model.config.phone, model.config.childTag, model.config.isRealtime, model.access)

    val canTalk get() = ModelSession.current?.let(::permits) == true

    fun start(launch: Boolean) {
        active = true
        val session = if (consent.phone && ModelSession.current?.config?.phone != true) {
            previousModel = ModelSession.current
            swapped = true
            ModelSession(PlannerConfig.phone(), null).also { ModelSession.current = it }
        } else ModelSession.current
        session?.let {
            previousAccess = it.access
            it.earlyPlanning = false
            it.live = false
            it.access = consent.access
        }
        repeat(12) { pool += cover() }
        service.watchContent(true)
        tick()
        if (launch) {
            bounced = SystemClock.elapsedRealtime()
            launchApp(R.string.child_on)
        }
        windowChanged()
    }

    fun close(finished: Boolean) {
        active = false
        main.removeCallbacksAndMessages(null)
        guarding?.cancel()
        guarding = null
        (pool + listOfNotNull(note, lock)).forEach { if (it.parent != null) manager.removeViewImmediate(it) }
        pool.clear()
        note = null
        lock = null
        if (!finished) return
        val session = ModelSession.current
        if (swapped && session?.config?.phone == true) ModelSession.current = previousModel
        else if (session != null) previousAccess?.let { session.access = it }
    }

    fun windowChanged() {
        if (!active) return
        main.removeCallbacks(check)
        main.postDelayed(check, 150)
    }

    fun contentChanged() {
        if (!active || main.hasCallbacks(refresh)) return
        main.postDelayed(refresh, 300)
    }

    private fun kind(type: Int) = when (type) {
        Window.TYPE_APPLICATION -> ChildWindow.APP
        Window.TYPE_INPUT_METHOD -> ChildWindow.KEYBOARD
        Window.TYPE_ACCESSIBILITY_OVERLAY, Window.TYPE_MAGNIFICATION_OVERLAY -> ChildWindow.OVERLAY
        else -> ChildWindow.SYSTEM
    }

    // Every focused or active window must be allowed. Nodes are read off the main thread.
    private fun checkWindow() {
        // Never block the lock screen. Covers and the PIN screen wait until the phone is unlocked.
        val locked = service.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        lock?.let { view ->
            val params = view.layoutParams as LayoutParams
            val flags = if (locked) params.flags or LayoutParams.FLAG_NOT_TOUCHABLE
                else params.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            if (flags != params.flags) {
                params.flags = flags
                runCatching { manager.updateViewLayout(view, params) }
            }
            view.visibility = if (locked) View.INVISIBLE else View.VISIBLE
        }
        if (locked) return show(emptyList())
        service.reads.execute {
            val windows = runCatching {
                service.withWindows { all ->
                    all.filter { it.displayId == Display.DEFAULT_DISPLAY && (it.isActive || it.isFocused) }.mapNotNull {
                        val type = kind(it.type)
                        if (type != ChildWindow.APP) return@mapNotNull "" to type
                        val root = it.root ?: return@mapNotNull null
                        try {
                            root.packageName?.toString()?.let { pkg -> pkg to type }
                        } finally {
                            @Suppress("DEPRECATION")
                            if (Build.VERSION.SDK_INT < 33) root.recycle()
                        }
                    }
                }
            }.getOrNull()
            main.post { if (active && windows != null) decide(windows) }
        }
    }

    private fun decide(windows: List<Pair<String, ChildWindow>>) {
        if (windows.isEmpty()) return
        if (windows.any { (pkg, kind) -> !childAllows(pkg, kind, service.packageName, approved) }) return bounce()
        val app = windows.firstOrNull { it.second == ChildWindow.APP }?.first
        if (app != null) {
            if (app != current) {
                modelLabels = emptySet()
                guarded = null
            }
            current = app
            last = app
        }
        service.childHandle()
        scan()
    }

    private fun bounce() {
        show(emptyList())
        val now = SystemClock.elapsedRealtime()
        if (now - bounced < 1_200) {
            main.postDelayed(check, 1_200)
            return
        }
        bounced = now
        service.stopChildRun()
        launchApp(R.string.child_back)
    }

    private fun launchApp(message: Int) {
        val target = (listOfNotNull(last) + approved).firstNotNullOfOrNull { pkg ->
            service.packageManager.getLaunchIntentForPackage(pkg)?.let { pkg to it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        } ?: return say(service.getString(R.string.child_no_app))
        try {
            service.startActivity(target.second)
        } catch (_: RuntimeException) {
            return say(service.getString(R.string.child_no_app))
        }
        val name = service.appLabel(target.first).takeUnless { it.isBlank() || it == target.first }
        say(when {
            message != R.string.child_back -> service.getString(message)
            name == null -> service.getString(R.string.child_back_app)
            else -> service.getString(message, name)
        })
    }

    private fun scan() {
        if (!active) return
        main.removeCallbacks(refresh)
        val token = ++scans
        val flagged = modelLabels
        service.reads.execute {
            val found = runCatching { read(flagged) }.getOrNull()
            main.post {
                if (!active || token != scans) return@post
                show(found ?: emptyList())
                if (found != null && consent.screen) {
                    main.removeCallbacks(ask)
                    main.postDelayed(ask, 1_500)
                }
            }
        }
    }

    private fun read(flagged: Set<String>): List<Box> = service.withWindows { windows ->
        keyboard = windows.filter { it.type == Window.TYPE_INPUT_METHOD }.map { Rect().also(it::getBoundsInScreen).box() }
        val window = windows.firstOrNull {
            it.displayId == Display.DEFAULT_DISPLAY && it.type == Window.TYPE_APPLICATION && (it.isActive || it.isFocused)
        } ?: return@withWindows emptyList()
        val root = window.root ?: return@withWindows emptyList()
        val nodes = mutableListOf(root)
        try {
            if (root.packageName?.toString() !in approved) return@withWindows emptyList()
            val screen = Rect().also(window::getBoundsInScreen)
            val area = screen.width().toLong() * screen.height()
            val labelled = mutableListOf<Box>()
            val model = mutableListOf<Box>()
            val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Box?>>()
            stack.add(root to null)
            while (stack.isNotEmpty() && nodes.size <= 600) {
                val (node, parent) = stack.removeLast()
                if (!node.isVisibleToUser) continue
                val rect = Rect().also(node::getBoundsInScreen)
                if (!rect.intersect(screen)) continue
                val bounds = rect.box()
                val tappable = node.isClickable || node.isLongClickable
                val small = rect.width().toLong() * rect.height() <= area * 2 / 5
                val owner = if (tappable) bounds.takeIf { small } else parent
                val names = listOfNotNull(node.text, node.contentDescription, node.hintText,
                    node.viewIdResourceName?.idWords()).map { it.toString() }
                when {
                    names.any { it.childCover() } -> labelled += owner ?: bounds
                    names.any { it.trim() in flagged } -> model += owner ?: bounds
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let {
                    nodes += it
                    stack.add(it to owner)
                }
            }
            childCovers(labelled, model).filter { box -> keyboard.none { it.near(box, 0) } }
        } finally {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 33) nodes.forEach { it.recycle() }
        }
    }

    // The model can only add labels to cover on this app. It never sees or lifts the label rules.
    private fun askModel() {
        val model = ModelSession.current
        if (!active || guarding != null || model == null || !permits(model) || model.access == ScreenAccess.GOAL ||
            service.childRunActive || lock != null) return
        val wait = guardedAt + 15_000 - SystemClock.elapsedRealtime()
        if (wait > 0) {
            main.postDelayed(ask, wait)
            return
        }
        val app = current ?: return
        val client = model.newRequest()
        guarding = client
        guardedAt = SystemClock.elapsedRealtime()
        service.reads.execute {
            val source = service.tree.selectionSource()?.takeIf { it.packageName == app }
            val screen = source?.let { service.tree.agentObservation(it) { active }?.screen }
                ?.takeUnless { it.requiresPerson() }?.forAgent(service.appLabel(app))
            if (screen == null || screen.fingerprint() == guarded) {
                main.post { if (guarding === client) guarding = null }
                return@execute
            }
            service.requests.execute {
                val turn = AgentTurn(CHILD_GUARD_GOAL, screen, emptyList(), emptyList(), child = ChildTurn.GUARD)
                val cover = client.next(turn).action as? AgentAction.Cover
                val names = cover?.ids?.mapNotNull { screen.item(it)?.label }.orEmpty()
                main.post {
                    if (guarding !== client) return@post
                    guarding = null
                    if (!active || current != app || cover == null) return@post
                    guarded = screen.fingerprint()
                    val next = (modelLabels + names).take(64).toSet()
                    if (next != modelLabels) {
                        modelLabels = next
                        scan()
                    }
                }
            }
        }
    }

    private fun Rect.box() = Box(left, top, right, bottom)

    private fun cover() = TextView(service).apply {
        id = R.id.child_cover
        setText(R.string.child_ask)
        gravity = Gravity.CENTER
        typeface = ui.strong
        setTextColor(service.getColor(R.color.pip_iris))
        setAutoSizeTextTypeUniformWithConfiguration(6, 13, 1, TypedValue.COMPLEX_UNIT_SP)
        background = ui.shape(0xF7EFEDFC.toInt(), 10).apply { setStroke(ui.dp(2), service.getColor(R.color.pip_iris)) }
        contentDescription = service.getString(R.string.child_cover)
        visibility = View.GONE
        setOnClickListener { say(service.getString(R.string.child_ask)) }
        manager.addView(this, params(null))
    }

    private fun params(box: Box?) = LayoutParams(
        box?.let { it.right - it.left } ?: 1, box?.let { it.bottom - it.top } ?: 1,
        LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            (if (box == null) LayoutParams.FLAG_NOT_TOUCHABLE else 0),
        PixelFormat.TRANSLUCENT
    ).apply {
        fitInsetsTypes = 0
        layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        gravity = Gravity.TOP or service.horizontalGravity
        x = box?.left ?: 0
        y = box?.top ?: 0
    }

    // The pool is created before Pip's handle and panels, so covers stay below them.
    private fun show(boxes: List<Box>) {
        val next = if (lock != null) emptyList() else childCovers(boxes, limit = pool.size)
        if (next == shown) return
        shown = next
        pool.forEachIndexed { i, view ->
            val box = next.getOrNull(i)
            try {
                manager.updateViewLayout(view, params(box))
            } catch (_: RuntimeException) {
                return@forEachIndexed
            }
            view.visibility = if (box == null) View.GONE else View.VISIBLE
        }
    }

    private fun say(text: String) {
        note?.let { if (it.parent != null) manager.removeViewImmediate(it) }
        val view = TextView(service).apply {
            this.text = text
            typeface = ui.strong
            textSize = 16f
            setTextColor(service.getColor(R.color.pip_paper))
            background = ui.shape(service.getColor(R.color.pip_night), 22)
            setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(12))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val params = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = ui.dp(96)
        }
        try {
            manager.addView(view, params)
        } catch (_: RuntimeException) {
            return
        }
        note = view
        view.postDelayed({
            if (note === view) {
                note = null
                if (view.parent != null) manager.removeViewImmediate(view)
            }
        }, 3_500)
    }

    private fun tick() {
        if (!active) return
        val now = System.currentTimeMillis()
        when (clock.advance(now)) {
            ChildClock.Phase.WARNING -> say(service.getString(R.string.child_warning))
            ChildClock.Phase.BREAK -> rest()
            else -> Unit
        }
        clock.nextCheck(now)?.let { main.postDelayed(tick, minOf(it, 60_000L)) }
    }

    private fun rest() {
        resting = true
        service.stopChildRun()
        lockScreen(R.string.child_break, R.string.child_break_detail, cancel = false)
    }

    fun unlock() {
        if (!active || lock != null) return
        lockScreen(R.string.child_unlock, R.string.child_unlock_detail, cancel = true)
    }

    // A full screen of Pip's own: secure, touchable and dismissed only by the PIN or Cancel.
    private fun lockScreen(heading: Int, detail: Int, cancel: Boolean) {
        lock?.let { if (it.parent != null) manager.removeViewImmediate(it) }
        show(emptyList())
        val entered = StringBuilder()
        lateinit var view: View
        with(ui) {
            val dots = label(size = 30, color = primaryText).apply {
                id = R.id.child_pin_dots
                gravity = Gravity.CENTER
            }
            val status = label(size = 15).apply {
                gravity = Gravity.CENTER
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            fun redraw() {
                dots.text = if (entered.isEmpty()) "–" else "●".repeat(entered.length)
                dots.contentDescription = service.resources.getQuantityString(R.plurals.child_digits,
                    entered.length, entered.length)
            }
            fun submit() {
                val pin = entered.toString()
                entered.clear()
                redraw()
                when (gate.attempt { prefs.matches(pin) }) {
                    PinResult.OPEN -> return service.endChildMode()
                    PinResult.WRONG -> status.setText(if (gate.waitMs() > 0) R.string.child_cooldown else R.string.child_wrong)
                    PinResult.WAIT -> status.text = service.getString(R.string.child_wait, (gate.waitMs() + 999) / 1000)
                }
            }
            fun key(text: String, description: Int = 0, press: () -> Unit) = Button(service).apply {
                this.text = text
                if (description != 0) contentDescription = service.getString(description)
                isAllCaps = false
                typeface = strong
                textSize = 24f
                minHeight = dp(64)
                stateListAnimator = null
                background = ripple(surface, 28)
                setTextColor(primaryText)
                filterTouchesWhenObscured = true
                setOnClickListener { press() }
            }
            fun digit(n: Int) = key(n.toString()) {
                if (entered.length < 6) entered.append(n)
                redraw()
            }
            redraw()
            view = page(420) {
                gravity = Gravity.CENTER_HORIZONTAL
                addView(PipButton(service).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    isClickable = false
                    mood = if (resting) PipMood.DONE else PipMood.PAUSED
                }, LinearLayout.LayoutParams(dp(72), dp(72)).apply { topMargin = dp(24) })
                line(title(heading, 26).apply { gravity = Gravity.CENTER }, 12)
                line(label(detail, 16).apply { gravity = Gravity.CENTER }, 8)
                line(dots, 20)
                line(status, 4)
                for (row in listOf(1..3, 4..6, 7..9)) row(*row.map(::digit).toTypedArray(), gap = 10)
                val clear = key("⌫", R.string.child_delete) {
                    if (entered.isNotEmpty()) entered.deleteCharAt(entered.length - 1)
                    redraw()
                }
                val done = key("✓", R.string.child_done) { submit() }
                row(clear, digit(0), done, gap = 10)
                if (cancel) line(button(android.R.string.cancel, R.id.child_cancel).apply {
                    setOnClickListener { closeLock() }
                }, 16)
            }
            view.id = R.id.child_lock
        }
        val params = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT,
            LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_SECURE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT).apply {
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            gravity = Gravity.TOP or service.horizontalGravity
        }
        try {
            manager.addView(view, params)
            lock = view
            windowChanged()
        } catch (_: RuntimeException) {
            lock = null
        }
    }

    private fun closeLock() {
        lock?.let { if (it.parent != null) manager.removeViewImmediate(it) }
        lock = null
        scan()
    }
}
