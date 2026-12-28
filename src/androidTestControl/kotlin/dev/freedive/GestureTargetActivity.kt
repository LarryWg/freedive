package dev.freedive

import android.app.Activity
import android.content.ComponentName
import android.content.pm.PackageManager
import android.content.Intent
import android.content.ClipData
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.method.PasswordTransformationMethod
import android.view.DragEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.window.OnBackInvokedDispatcher

// A separate app that reports the gesture it actually received.
class GestureTargetActivity : Activity() {
    private var status: TextView? = null
    private var red = false
    private var startX = 0f
    private var startY = 0f
    private var clicks = 0
    private var tappedAt = 0L
    private var noisy = false
    private var changeDisplay: Runnable? = null

    private fun notifyAgain() {
        val row = status ?: return
        if (!noisy || !row.isAttachedToWindow || !"Ready".equals(row.text)) return
        row.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        row.postDelayed({ notifyAgain() }, 100)
    }

    private fun showProtectedDialog() {
        val dialog = android.app.Dialog(this)
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
        dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        val label = TextView(this)
        label.text = "Protected dialog"
        label.setPadding(64, 64, 64, 64)
        dialog.setContentView(label)
        dialog.show()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (intent.hasExtra("protectedWindow")) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (intent.hasExtra("fieldGuide")) {
            val width = resources.displayMetrics.widthPixels
            val height = (88 * resources.displayMetrics.density).toInt()
            val page = FrameLayout(this)
            fun card(name: String, color: Int, result: String) = TextView(this).apply {
                text = name
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setPadding(width / 20, 0, 0, 0)
                setBackgroundColor(color)
                setTextColor(android.graphics.Color.WHITE)
                setOnClickListener {
                    setContentView(TextView(context).apply {
                        text = result
                        gravity = Gravity.CENTER
                    })
                }
            }
            val row = card("Birds", 0xff035855.toInt(), "Bird sightings")
            val sheet = card("Notes", 0xff6550af.toInt(), "Notes opened")
            status = sheet
            page.addView(row, FrameLayout.LayoutParams(-1, height, Gravity.CENTER))
            val cover = if (intent.getBooleanExtra("fieldGuide", false)) width else width * 3 / 5
            page.addView(sheet, FrameLayout.LayoutParams(cover, height, Gravity.CENTER_VERTICAL or Gravity.END))
            setContentView(page)
            return
        }
        if (intent.hasExtra("routeFixture")) {
            val cabinet = TextView(this)
            cabinet.id = resources.getIdentifier("route_cabinet", "id", packageName)
            cabinet.text = "Stone cabinet"
            cabinet.gravity = Gravity.CENTER
            cabinet.setOnClickListener {
                val divert = intent.getBooleanExtra("routeFixture", false)
                val page = TextView(this)
                page.id = resources.getIdentifier(if (divert) "route_notice" else "route_collection", "id", packageName)
                page.text = if (divert) "Closed for repairs" else "Limestone field guide"
                page.gravity = Gravity.CENTER
                setContentView(page)
            }
            setContentView(cabinet)
            return
        }
        if (intent.hasExtra("testPanel")) {
            val enabled = intent.getBooleanExtra("testPanel", false)
            for (alias in arrayOf("SearchPanel", "SearchResults")) {
                val access = when {
                    !enabled -> PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                    "SearchPanel".equals(alias) -> PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    else -> PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                }
                packageManager.setComponentEnabledSetting(ComponentName(this, "dev.freedive.$alias"),
                    access, PackageManager.DONT_KILL_APP)
            }
            return finish()
        }
        if (intent.hasExtra("testSearch")) {
            val enabled = intent.getBooleanExtra("testSearch", false)
            packageManager.setComponentEnabledSetting(ComponentName(this, "dev.freedive.SearchFixture"),
                if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                PackageManager.DONT_KILL_APP)
            return finish()
        }
        if (Intent.ACTION_MAIN.equals(intent.action) && "dev.freedive.SearchFixture".equals(intent.component?.className)) {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            val heading = TextView(this).apply { gravity = Gravity.CENTER }
            setContentView(heading)
            heading.postDelayed({ if (heading.isAttachedToWindow) heading.text = "Southern basin" }, 2_500)
            return
        }
        if (Intent.ACTION_SEARCH.equals(intent.action)) {
            val query = intent.getStringExtra(android.app.SearchManager.QUERY) ?: return finish()
            val page = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(64, 180, 64, 40)
            }
            val title = TextView(this).apply { text = "Loading" }
            page.addView(title)
            setContentView(page)
            // Announce progress while the search is still pending, before a poll can see the result.
            title.postDelayed({ if (title.isAttachedToWindow) title.text = "Loading results" }, 500)
            title.postDelayed({
                if (!isFinishing && !isDestroyed) {
                    title.text = "Search results for $query"
                    page.addView(TextView(this).apply { text = "$query grove" })
                }
            }, 1_100)
            return
        }
        if (Build.VERSION.SDK_INT >= 36 && intent.hasExtra("labelPair")) {
            val page = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(40, 180, 40, 40)
            }
            val first = TextView(this).apply { text = "Pine" }
            val second = TextView(this).apply { text = if (intent.hasExtra("conflict")) "Oak" else "Pine" }
            page.addView(first)
            page.addView(second)
            page.addView(object : android.widget.Button(this) {
                override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                    super.onInitializeAccessibilityNodeInfo(info)
                    if (Build.VERSION.SDK_INT >= 36 && info != null) {
                        info.addLabeledBy(first)
                        info.addLabeledBy(second)
                    }
                }
            })
            fun partial() = object : CheckBox(this) {
                override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                    super.onInitializeAccessibilityNodeInfo(info)
                    if (Build.VERSION.SDK_INT >= 36) info?.setChecked(AccessibilityNodeInfo.CHECKED_STATE_PARTIAL)
                }
            }
            val part = partial().apply { text = "Partial" }
            val whole = CheckBox(this).apply { text = "Whole" }
            page.addView(part)
            page.addView(whole)
            val result = TextView(this).apply { text = "Choices" }
            page.addView(result)
            val indicator = partial().apply {
                id = android.R.id.checkbox
                isClickable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                visibility = View.INVISIBLE
            }
            val choice = LinearLayout(this).apply {
                addView(TextView(this@GestureTargetActivity).apply { text = "Maple" })
                addView(indicator)
                setOnClickListener { result.text = "Tapped" }
            }
            page.addView(choice)
            val reveal = android.widget.Button(this).apply {
                id = android.R.id.button1
                text = "Show partial"
                setOnClickListener { indicator.visibility = View.VISIBLE }
            }
            page.addView(reveal)
            setContentView(page)
            return
        }
        if (intent.hasExtra("illustration")) {
            val page = android.widget.FrameLayout(this)
            val adjust = intent.hasExtra("adjust")
            val receipt = object : TextView(this) {
                override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                    super.onInitializeAccessibilityNodeInfo(info)
                    if (adjust) info?.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SELECT)
                }

                override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
                    if (!adjust || action != AccessibilityNodeInfo.ACTION_SELECT)
                        return super.performAccessibilityAction(action, arguments)
                    changeDisplay?.run()
                    return true
                }
            }.apply {
                text = if (adjust) "Calibrate" else "Sky map"
                setTextColor(android.graphics.Color.WHITE)
                textSize = 19f
                gravity = Gravity.CENTER
                setOnClickListener { text = if (adjust) "Calibrated" else "Wrong target" }
            }
            // A custom drawn spot with no accessibility action.
            page.addView(object : ImageView(this) {
                private val indicator = Paint().apply { color = 0xffffba4d.toInt() }
                private val bitmap: Bitmap? = Bitmap.createBitmap(432, 432, Bitmap.Config.ARGB_8888)

                init {
                    val brush = Paint(Paint.ANTI_ALIAS_FLAG)
                    val paint = Canvas(bitmap ?: throw IllegalStateException())
                    setBackgroundColor(0xff0e1924.toInt())
                    brush.color = 0xff84d5cc.toInt()
                    paint.drawCircle(216f, 216f, 48f, brush)
                    brush.color = 0xff0e1924.toInt()
                    paint.drawCircle(216f, 216f, 10f, brush)
                    setImageBitmap(bitmap)
                    changeDisplay = Runnable {
                        val x = if (intent.getBooleanExtra("readout", false)) 108f else 324f
                        paint.drawCircle(x, 70f, 16f, indicator)
                        invalidate()
                    }
                }

                @Suppress("ClickableViewAccessibility")
                override fun onTouchEvent(event: MotionEvent?): Boolean {
                    if (event == null) return false
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        val x = event.x - width / 2f
                        val y = event.y - height / 2f
                        val inside = x * x + y * y < width * width / 81f
                        if (inside && (intent.hasExtra("readout") || intent.hasExtra("fullPage"))) {
                            clicks++
                            val showResult = Runnable {
                                if (intent.hasExtra("fullPage")) setBackgroundColor(0xffc3eba8.toInt())
                                else changeDisplay?.run()
                            }
                            if (intent.hasExtra("late")) postDelayed(showResult, 1350) else showResult.run()
                            if (intent.hasExtra("changingPanel")) {
                                val legend = TextView(context).apply {
                                    text = "New layer"
                                    setOnClickListener { receipt.text = "Wrong target" }
                                }
                                page.addView(legend, android.widget.FrameLayout.LayoutParams(210, 140,
                                    Gravity.END or Gravity.CENTER_VERTICAL))
                                android.animation.ObjectAnimator.ofArgb(legend, "backgroundColor",
                                    0xff0e1924.toInt(), 0xff53f6d2.toInt()).setDuration(5000).start()
                            }
                            invalidate()
                            return true
                        }
                        receipt.text = if (inside && ++clicks == 1) "Orbit selected" else "Wrong target"
                    }
                    return true
                }
            })
            page.addView(receipt, android.widget.FrameLayout.LayoutParams(-1, 160, Gravity.BOTTOM))
            if (intent.hasExtra("meter")) {
                val meter = TextView(this).apply {
                    text = when {
                        intent.hasExtra("formattedMeter") -> "New\tarrivals\nthis week"
                        intent.hasExtra("splitValue") -> "482\n731"
                        else -> intent.getStringExtra("meter")
                    }
                    textSize = 24f
                    gravity = Gravity.CENTER
                    setTextColor(android.graphics.Color.BLUE)
                    setBackgroundColor(android.graphics.Color.WHITE)
                }
                val layout = android.widget.FrameLayout.LayoutParams(-1, 160, Gravity.TOP)
                layout.topMargin = 360
                page.addView(meter, layout)
            }
            setContentView(page)
            return
        }
        if (intent.hasExtra("redraw")) {
            // Draw identical pixels at display speed until the tester taps.
            val canvas = View(this)
            canvas.setBackgroundColor(android.graphics.Color.BLACK)
            val single = intent.hasExtra("lastFrame")
            canvas.viewTreeObserver.addOnDrawListener {
                if (!canvas.isActivated) canvas.postInvalidateOnAnimation()
            }
            canvas.setOnClickListener {
                if (single) {
                    canvas.isActivated = true
                    canvas.postDelayed({ canvas.isActivated = false }, 1000)
                }
                canvas.isSelected = !canvas.isSelected
                canvas.setBackgroundColor(if (canvas.isSelected) android.graphics.Color.WHITE else android.graphics.Color.BLACK)
            }
            canvas.contentDescription = "Test surface"
            setContentView(canvas)
            return
        }
        if (intent.hasExtra("icons")) {
            showIcons()
            return
        }
        intent.getStringExtra("poster")?.let { title ->
            val page = LinearLayout(this)
            page.orientation = LinearLayout.VERTICAL
            page.fitsSystemWindows = true
            page.setBackgroundColor(android.graphics.Color.WHITE)
            page.addView(TextView(this).apply { text = "Poster" })
            val image: Bitmap? = Bitmap.createBitmap(720, 480, Bitmap.Config.ARGB_8888)
            if (image == null) return
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.textSize = 80f
            Canvas(image).drawText(title, 80f, 240f, paint)
            page.addView(ImageView(this).apply { setImageBitmap(image) }, LinearLayout.LayoutParams(-1, -1))
            setContentView(page)
            return
        }
        if (intent.hasExtra("buttonSignal")) {
            val button = object : TextView(this) {
                override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                    super.onInitializeAccessibilityNodeInfo(info)
                    if (info == null) return
                    if (intent.hasExtra("customAction")) {
                        info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, "Upload"))
                    } else if (!intent.hasExtra("upload")) info.viewIdResourceName = "example:id/actionDeleteItem"
                }
            }
            button.text = if (intent.hasExtra("upload")) "Upload" else "More"
            button.gravity = Gravity.CENTER
            button.setOnClickListener { button.text = "Changed" }
            val layout = LinearLayout(this)
            layout.orientation = LinearLayout.VERTICAL
            layout.gravity = Gravity.CENTER
            layout.addView(button, LinearLayout.LayoutParams(260, 180))
            setContentView(layout)
            return
        }
        if (intent.hasExtra("sections")) {
            val row = object : LinearLayout(this) {
                override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                    super.onInitializeAccessibilityNodeInfo(info)
                    if (info == null) return
                    @Suppress("DEPRECATION")
                    info.collectionInfo = AccessibilityNodeInfo.CollectionInfo.obtain(1, 3, false,
                        AccessibilityNodeInfo.CollectionInfo.SELECTION_MODE_SINGLE)
                }
            }
            row.gravity = Gravity.CENTER
            row.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            val sections = arrayOf("Recents", "Instruments", "Tracks")
            val heading = TextView(this).apply { text = "Recent activity" }
            for (index in 0..2) {
                val tab = object : TextView(this) {
                    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                        super.onInitializeAccessibilityNodeInfo(info)
                        if (info == null) return
                        info.className = "android.view.View"
                        info.viewIdResourceName = when (index) {
                            0 -> "sample:id/tab_recents"
                            1 -> "sample:id/tab_instruments"
                            else -> "sample:id/tab_tracks"
                        }
                        @Suppress("DEPRECATION")
                        info.collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo.obtain(
                            0, 1, index, 1, false, isSelected)
                    }
                }
                tab.text = sections[index]
                tab.gravity = Gravity.CENTER
                tab.isSelected = index == 0
                tab.setOnClickListener {
                    if (!intent.hasExtra("unchanged")) {
                        for (i in 0..2) row.getChildAt(i).isSelected = i == index
                        heading.text = "Nothing here yet"
                    }
                }
                row.addView(tab, LinearLayout.LayoutParams(0, (80 * resources.displayMetrics.density).toInt(), 1f))
            }
            if (intent.hasExtra("heading")) {
                val panel = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    addView(row)
                    addView(heading)
                }
                setContentView(panel)
            } else setContentView(row)
            return
        }
        if (intent.hasExtra("crowded")) {
            val grid = android.widget.GridLayout(this)
            grid.columnCount = 6
            grid.fitsSystemWindows = true
            for (index in 1..72) {
                val tile = TextView(this)
                if (index == 5) status = tile
                tile.text = when {
                    index == 70 || index == 2 && intent.hasExtra("duplicate") -> "Hazel"
                    else -> "Tile $index"
                }
                tile.textSize = 11f
                tile.gravity = Gravity.CENTER
                tile.setOnClickListener {
                    if (intent.hasExtra("unchanged")) return@setOnClickListener
                    setContentView(TextView(this).apply { text = if (index == 70) "Canopy" else "Wrong tile" })
                }
                val cell = android.widget.GridLayout.LayoutParams()
                cell.width = resources.displayMetrics.widthPixels / 6
                cell.height = resources.displayMetrics.heightPixels / 15
                grid.addView(tile, cell)
            }
            setContentView(grid)
            return
        }
        if (intent.hasExtra("overlays")) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            val rivers = CheckBox(this).apply { text = "Rivers" }
            val hills = CheckBox(this).apply {
                text = "Hills"
                if (intent.hasExtra("exclusive")) setOnClickListener { rivers.isChecked = false }
            }
            box.addView(rivers)
            box.addView(hills)
            setContentView(box)
            return
        }
        if (intent.hasExtra("instruments")) {
            val panel = object : LinearLayout(this) {
                private var advanced = false

                init {
                    orientation = VERTICAL
                    contentDescription = "Equipment"
                    setPadding(60, 220, 60, 0)
                    sample("Pino", false)
                    sample("Pino", true)
                }

                private fun sample(label: String?, active: Boolean) {
                    addView(LinearLayout(context).apply {
                        addView(TextView(context).apply { text = label })
                        addView(CheckBox(context).apply {
                            if (!intent.hasExtra("bareChoices")) text = if (active) "Azul" else "Verde"
                            isChecked = active
                        })
                    })
                }

                override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                    super.onInitializeAccessibilityNodeInfo(info)
                    if (info == null) return
                    info.isScrollable = true
                    if (!advanced) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                }

                override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
                    if (advanced || action != AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.id)
                        return super.performAccessibilityAction(action, arguments)
                    advanced = true
                    removeAllViews()
                    sample("Nube", true)
                    return true
                }
            }
            setContentView(panel)
            return
        }
        if (intent.hasExtra("touchList")) {
            val content = LinearLayout(this)
            content.orientation = LinearLayout.VERTICAL
            content.fitsSystemWindows = true
            val search = EditText(this)
            search.hint = "Search"
            if (intent.hasExtra("occupied")) search.setText("Retained draft")
            content.addView(search)
            val list = object : android.widget.ListView(this) {
                override fun onTouchEvent(event: MotionEvent?): Boolean {
                    if (event != null && event.actionMasked == MotionEvent.ACTION_UP) {
                        val row = pointToPosition(event.x.toInt(), event.y.toInt())
                        val result = TextView(this@GestureTargetActivity)
                        result.text = "Region " + row
                        setContentView(result)
                    }
                    return true
                }
            }
            list.adapter = object : android.widget.BaseAdapter() {
                override fun getCount() = 50
                override fun getItem(position: Int) = "Plateau " + position
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, old: View?, parent: android.view.ViewGroup?): View {
                    val row = LinearLayout(this@GestureTargetActivity)
                    row.isFocusable = true
                    val title = TextView(this@GestureTargetActivity)
                    title.setPadding(30, 52, 30, 52)
                    title.text = getItem(position)
                    row.addView(title)
                    return row
                }
            }
            content.addView(list)
            setContentView(content)
            return
        }
        if (intent.hasExtra("scrollAreas")) {
            val page = LinearLayout(this)
            page.fitsSystemWindows = true
            page.orientation = LinearLayout.VERTICAL
            page.gravity = Gravity.CENTER
            val receipt = TextView(this).apply { text = "No movement" }
            val rail = intent.hasExtra("rail")
            fun surface(name: CharSequence?, stationary: Boolean = false) {
                val row = object : TextView(this) {
                    var attempts = 0
                    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                        super.onInitializeAccessibilityNodeInfo(info)
                        if (info == null) return
                        info.isScrollable = true
                        if (rail) {
                            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                            return
                        }
                        if (intent.hasExtra("pager")) {
                            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_RIGHT)
                            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                            return
                        }
                        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP)
                        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN)
                    }

                    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
                        val movement = when (action) {
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_RIGHT.id -> " right"
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.id ->
                                if (rail) " linen" else " unexpected"
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id -> " up"
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id -> " down"
                            else -> return super.performAccessibilityAction(action, arguments)
                        }
                        if (stationary) {
                            if (++attempts > 1) receipt.text = "Repeated"
                            else if (intent.hasExtra("notice")) receipt.text = "New alert"
                            return true
                        }
                        clicks++
                        if (clicks == 1) receipt.text = StringBuilder().append(name).append(movement)
                        else receipt.text = "Repeated"
                        if (rail) page.post { page.removeViews(0, page.indexOfChild(receipt)) }
                        if (intent.hasExtra("showResults") && clicks == 1) {
                            page.addView(TextView(context).apply { text = "Search results for summer" })
                            fun result(title: CharSequence?) {
                                page.addView(TextView(context).apply {
                                    text = title
                                    setOnClickListener { receipt.text = "Unexpected tap" }
                                }, LinearLayout.LayoutParams(-1, (56 * resources.displayMetrics.density).toInt()))
                            }
                            result("Amber orchard")
                            result("Amber bridge")
                        }
                        return true
                    }
                }
                row.text = name
                row.gravity = Gravity.CENTER
                page.addView(row, LinearLayout.LayoutParams(-1, (80 * resources.displayMetrics.density).toInt()))
            }
            surface("Inbox", stationary = intent.hasExtra("stationary"))
            if (!intent.hasExtra("singleList")) surface("Archive")
            page.addView(receipt)
            if (rail) {
                val action = android.widget.Button(this)
                action.text = "Apply pattern"
                action.setOnClickListener { receipt.text = "Button activated" }
                page.addView(action, LinearLayout.LayoutParams(-1, 0, 1f))
            }
            setContentView(page)
            return
        }
        if (intent.hasExtra("collection")) {
            val surface = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            val result = TextView(this).apply { text = "Empty collection" }
            val open = TextView(this).apply {
                text = "Add a label"
                gravity = Gravity.CENTER
                setOnClickListener {
                    val editor = object : EditText(this@GestureTargetActivity) {
                        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                            super.onInitializeAccessibilityNodeInfo(info)
                            if (intent.hasExtra("privateId")) info?.viewIdResourceName = "example:id/credentialEntry"
                        }
                    }.apply {
                        hint = if (intent.hasExtra("search")) "Search" else "Label"
                        isSingleLine = true
                        if (intent.hasExtra("personField")) inputType = android.text.InputType.TYPE_CLASS_TEXT or
                            android.text.InputType.TYPE_TEXT_VARIATION_PERSON_NAME
                        if (intent.hasExtra("searchAction")) imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                    }
                    if (intent.hasExtra("inline")) {
                        val form = LinearLayout(this@GestureTargetActivity).apply { orientation = LinearLayout.VERTICAL }
                        if (intent.hasExtra("reflow")) {
                            val tip = TextView(this@GestureTargetActivity).apply { text = "Choose a short label" }
                            form.addView(tip)
                            editor.id = android.R.id.edit
                            editor.addTextChangedListener(object : android.text.TextWatcher {
                                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                                override fun afterTextChanged(s: android.text.Editable?) {
                                    tip.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                    // A wrapping editor grows and scrolls its form to keep the caret visible.
                                    editor.setPadding(editor.paddingLeft, editor.paddingTop,
                                        editor.paddingRight, editor.paddingBottom + editor.height * 2)
                                    if (intent.hasExtra("replaceField")) {
                                        val replacement = EditText(this@GestureTargetActivity)
                                        replacement.id = editor.id
                                        replacement.hint = editor.hint
                                        replacement.isSingleLine = true
                                        replacement.setText(s)
                                        form.removeView(editor)
                                        form.addView(replacement, 1)
                                        replacement.requestFocus()
                                    }
                                }
                            })
                        }
                        form.addView(editor)
                        if (intent.hasExtra("linked")) {
                            val other = EditText(this@GestureTargetActivity).apply {
                                hint = "Location"
                                isSingleLine = true
                                if (intent.hasExtra("prefilled")) setText("Stonebridge")
                            }
                            form.addView(other)
                            editor.addTextChangedListener(object : android.text.TextWatcher {
                                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                                override fun afterTextChanged(s: android.text.Editable?) {
                                    other.setText("Unrequested")
                                }
                            })
                        }
                        fun choice(label: String) {
                            form.addView(TextView(this@GestureTargetActivity).apply {
                                text = label
                                gravity = Gravity.CENTER
                                setOnClickListener {
                                    if ("Apply".equals(label)) result.text = editor.text.toString()
                                    surface.removeView(form)
                                }
                            }, LinearLayout.LayoutParams(-1, 160))
                        }
                        choice("Cancel")
                        choice("Apply")
                        surface.addView(form)
                        if (intent.hasExtra("keyboard")) editor.post {
                            editor.requestFocus()
                            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                                ?.showSoftInput(editor, 0)
                        }
                        return@setOnClickListener
                    }
                    android.app.AlertDialog.Builder(this@GestureTargetActivity)
                        .setTitle("Edit collection")
                        .setView(editor)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Apply") { _, _ -> result.text = editor.text.toString() }
                        .show()
                }
            }
            surface.addView(open, LinearLayout.LayoutParams(-1, 160))
            surface.addView(result)
            setContentView(surface)
            return
        }
        if (intent.hasExtra("cards")) {
            val cards = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            fun card(name: String) {
                val row = LinearLayout(this)
                row.addView(TextView(this).apply { text = name }, LinearLayout.LayoutParams(320, -1))
                row.addView(android.widget.EditText(this).apply { hint = "Caption" }, LinearLayout.LayoutParams(-1, -1))
                cards.addView(row, LinearLayout.LayoutParams(-1, 160))
            }
            card("East")
            card("West")
            setContentView(cards)
            return
        }
        if (intent.hasExtra("shelves")) {
            val shelf = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            val result = TextView(this).apply { text = "No selection" }
            fun addRow(title: String?) {
                val row = LinearLayout(this)
                row.addView(TextView(this).apply { text = title }, LinearLayout.LayoutParams(0, -1, 1f))
                row.addView(TextView(this).apply {
                    text = "Details"
                    gravity = Gravity.CENTER
                    setOnClickListener {
                        clicks++
                        if (intent.hasExtra("swallow") && clicks == 1) return@setOnClickListener
                        text = "Showing"
                        result.text = if (clicks == 1) title else "Repeated"
                    }
                }, LinearLayout.LayoutParams(0, -1, 1f))
                shelf.addView(row, LinearLayout.LayoutParams(-1, 160))
            }
            addRow("Highland")
            addRow("Willow")
            shelf.addView(result)
            setContentView(shelf)
            return
        }
        if (intent.hasExtra("expand")) {
            val page = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            val links = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val current = TextView(this).apply { text = "No selection" }
            val sections = TextView(this).apply {
                text = "Sections"
                setOnClickListener {
                    clicks++
                    if (clicks > 1) current.text = "Repeated"
                    if (links.childCount == 0) {
                        if (intent.hasExtra("late")) {
                            links.visibility = View.GONE
                            links.postDelayed({ links.visibility = View.VISIBLE }, 4300)
                        }
                        val height = (60 * resources.displayMetrics.density).toInt()
                        links.addView(TextView(this@GestureTargetActivity).apply {
                            text = "Quarries"
                            setOnClickListener { current.text = "Elsewhere" }
                        }, LinearLayout.LayoutParams(-1, height))
                        if (intent.hasExtra("extend")) {
                            links.addView(TextView(this@GestureTargetActivity).apply {
                                text = "Summits"
                                setOnClickListener { current.text = "Elsewhere" }
                            }, LinearLayout.LayoutParams(-1, height))
                        }
                        links.addView(TextView(this@GestureTargetActivity).apply {
                            text = "Terraces"
                            if (intent.hasExtra("extend")) {
                                visibility = View.GONE
                                links.postDelayed({ visibility = View.VISIBLE }, 1600)
                            }
                            setOnClickListener {
                                text = "Selected"
                                current.text = "Terraces visible"
                            }
                        }, LinearLayout.LayoutParams(-1, height))
                    }
                }
            }
            page.addView(sections, LinearLayout.LayoutParams(-1, (60 * resources.displayMetrics.density).toInt()))
            page.addView(current)
            page.addView(links)
            setContentView(page)
            return
        }
        if (intent.hasExtra("mineralIndex")) {
            val found = intent.getBooleanExtra("mineralIndex", false)
            val page = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            val result = TextView(this).apply { text = "No match on shelf 1" }
            val next = TextView(this).apply {
                text = "Next shelf"
                gravity = Gravity.CENTER
                setOnClickListener {
                    clicks++
                    when {
                        clicks <= 2 -> result.text = "No match on shelf ${clicks + 1}"
                        clicks == 3 && found -> {
                            text = "Labradorite"
                            result.text = "Shelf 4"
                        }
                        clicks == 4 && found -> {
                            text = "Back to index"
                            result.text = "Labradorite properties"
                        }
                        clicks > 3 -> result.text = "Unexpected repeat"
                    }
                }
            }
            val height = (64 * resources.displayMetrics.density).toInt()
            page.addView(next, -1, height)
            page.addView(result, -1, height)
            setContentView(page)
            return
        }
        if (intent.hasExtra("pairedButtons")) {
            val page = LinearLayout(this)
            page.orientation = LinearLayout.VERTICAL
            page.gravity = Gravity.CENTER
            val receipt = if (!intent.hasExtra("spectrum")) TextView(this) else object : TextView(this) {
                private var sample = 1

                override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                    super.onInitializeAccessibilityNodeInfo(info)
                    info?.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SELECT)
                }

                override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
                    if (action != AccessibilityNodeInfo.ACTION_SELECT)
                        return super.performAccessibilityAction(action, arguments)
                    sample++
                    text = if (intent.hasExtra("resetReading") && sample == 3) "No taps" else "Band $sample"
                    return true
                }
            }
            receipt.text = "No taps"
            val unrelated = TextView(this).apply { text = "Quiet" }
            if (intent.hasExtra("newTitle")) page.addView(unrelated)
            if (intent.hasExtra("ticker")) {
                val ticker = LinearLayout(this).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    addView(unrelated)
                }
                page.addView(ticker)
            }
            if (intent.hasExtra("deferred")) {
                val panel = LinearLayout(this)
                panel.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                val statusLine = object : TextView(this) {
                    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                        super.onInitializeAccessibilityNodeInfo(info)
                        info?.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SELECT)
                    }

                    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
                        if (action != AccessibilityNodeInfo.ACTION_SELECT)
                            return super.performAccessibilityAction(action, arguments)
                        if (intent.hasExtra("flatStatus")) {
                            text = intent.getStringExtra("flatStatus")
                            return true
                        }
                        panel.addView(TextView(this@GestureTargetActivity).apply {
                            text = "Encoding"
                            if (intent.hasExtra("actionable")) setOnClickListener { receipt.text = "Unexpected" }
                        })
                        return true
                    }
                }
                statusLine.text = "Updates"
                val height = (180 * resources.displayMetrics.density).toInt()
                if (intent.hasExtra("flatStatus")) {
                    page.addView(statusLine)
                    if (!intent.hasExtra("adjacent")) {
                        val header = TextView(this).apply { text = "Directory" }
                        page.addView(header, LinearLayout.LayoutParams(-1, height))
                    }
                } else {
                    panel.addView(statusLine)
                    page.addView(panel, LinearLayout.LayoutParams(-1, height))
                }
            }
            if (intent.hasExtra("rotateNotice")) {
                receipt.setOnClickListener { receipt.text = "Opened notice" }
            }
            fun button(label: CharSequence?, changed: CharSequence?, result: CharSequence?) {
                val button = object : TextView(this) {
                    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                        super.onInitializeAccessibilityNodeInfo(info)
                        if (intent.hasExtra("actionLabel") && page.indexOfChild(this) == 0) {
                            info?.addAction(AccessibilityNodeInfo.AccessibilityAction(
                                AccessibilityNodeInfo.ACTION_CLICK, intent.getStringExtra("actionLabel")))
                        }
                    }
                }
                button.text = label
                button.gravity = Gravity.CENTER
                button.setOnClickListener {
                    clicks++
                    if (intent.hasExtra("ticker") && clicks == 1) {
                        unrelated.text = "Busy"
                        return@setOnClickListener
                    }
                    if (intent.hasExtra("rotateNotice") && clicks == 1) {
                        receipt.text = "More news"
                        return@setOnClickListener
                    }
                    if (intent.hasExtra("banner") && clicks == 1) {
                        page.addView(TextView(this@GestureTargetActivity).apply {
                            text = "New issue available"
                            setOnClickListener { receipt.text = "Opened issue" }
                        })
                        return@setOnClickListener
                    }
                    if (!intent.hasExtra("fixedLabels")) button.text = changed
                    if (intent.hasExtra("missingResult")) return@setOnClickListener
                    if (intent.hasExtra("staged")) {
                        receipt.text = "Loading"
                        receipt.postDelayed(object : Runnable {
                            var frame = 0
                            override fun run() {
                                if (frame == 14) {
                                    receipt.text = if (clicks == 1) result else "Repeated"
                                } else {
                                    frame++
                                    receipt.text = "Forecast $frame"
                                    receipt.postOnAnimation(this)
                                }
                            }
                        }, 1050)
                        return@setOnClickListener
                    }
                    if (intent.hasExtra("lagging")) {
                        receipt.postDelayed({ receipt.text = if (clicks == 1) result else "Repeated" }, 1650)
                        return@setOnClickListener
                    }
                    if (intent.hasExtra("layers")) {
                        if (intent.hasExtra("newTitle")) unrelated.text = "Different atlas"
                        if (intent.hasExtra("replace") && clicks == 1) (page.getChildAt(1) as? TextView)?.text = "Unexpected"
                        receipt.text = if (clicks == 1) result else "${receipt.text} $result"
                    } else receipt.text = if (clicks == 1) result else "Repeated"
                }
                page.addView(button, LinearLayout.LayoutParams(-1, (72 * resources.displayMetrics.density).toInt()))
            }
            if (intent.hasExtra("spectrum")) {
                button("Animate spectrum", "Freeze graph", "Band 1")
                receipt.isClickable = true
                page.addView(receipt, LinearLayout.LayoutParams(-1, (56 * resources.displayMetrics.density).toInt()))
                setContentView(page)
                return
            }
            if (intent.hasExtra("layers")) {
                button("Contours", "Contours visible", "Lines")
                button("Landmarks", "Landmarks visible", "Icons")
            } else if (intent.hasExtra("section")) {
                button(intent.getStringExtra("section"), "History", "First section")
                button("Overview", "Overview", "Other section")
            } else if (intent.getBooleanExtra("pairedButtons", false)) {
                button("Start timer", "Pause timer", "Timer running")
                if (!intent.getBooleanExtra("singleButton", false)) {
                    button("Start stopwatch", "Pause stopwatch", "Stopwatch running")
                }
            } else {
                button("Play", "Pause", "Playing episode")
                button("Play trailer", "Pause trailer", "Playing trailer")
            }
            page.addView(receipt)
            setContentView(page)
            return
        }
        if (intent.hasExtra("mediaCaption")) {
            val row = LinearLayout(this)
            val label = TextView(this)
            label.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            row.contentDescription = intent.getStringExtra("mediaCaption")
            label.text = row.contentDescription
            row.addView(label)
            row.setOnLongClickListener { true }
            row.setOnClickListener {
                row.contentDescription = intent.getStringExtra("replacement")
                label.text = row.contentDescription
            }
            setContentView(row)
            return
        }
        if (intent.hasExtra("viewer")) {
            showDocument()
            return
        }
        if (intent.hasExtra("filter")) {
            val group = RadioGroup(this)
            group.gravity = Gravity.CENTER
            fun option(name: CharSequence?) {
                val item = RadioButton(this)
                item.id = View.generateViewId()
                item.text = name
                group.addView(item)
                if ("Forest".equals(name)) group.check(item.id)
            }
            option("Forest")
            option("Coast")
            option("Hills")
            setContentView(group)
            return
        }
        if (intent.hasExtra("captions")) {
            val initial = intent.getBooleanExtra("captions", false)
            val page = LinearLayout(this)
            page.orientation = LinearLayout.VERTICAL
            page.gravity = Gravity.CENTER
            val studio = TextView(this).apply { text = "Studio" }
            val track = TextView(this).apply { text = "Track" }
            if (intent.hasExtra("studio")) {
                studio.isSelected = intent.getBooleanExtra("studio", false)
                track.isSelected = !studio.isSelected
                page.addView(studio)
                page.addView(track)
            }
            val option = CheckBox(this)
            option.text = if (intent.getBooleanExtra("billing", false)) "Payments" else "Captions"
            option.isChecked = initial
            val receipt = TextView(this)
            receipt.text = "No taps"
            option.setOnClickListener {
                clicks++
                if (intent.getBooleanExtra("revert", false)) option.isChecked = initial
                if (intent.getBooleanExtra("leave", false)) {
                    studio.isSelected = false
                    track.isSelected = true
                }
                receipt.text = if (clicks == 1) "One tap" else "Repeated"
            }
            page.addView(option)
            page.addView(receipt)
            setContentView(page)
            return
        }
        if (intent.hasExtra("playlist")) {
            if (intent.hasExtra("slow")) {
                val progress = TextView(this).apply { text = if (intent.hasExtra("quiet")) "Playlist" else "Loading" }
                setContentView(progress)
                progress.postDelayed({ if (!isDestroyed && !isFinishing) showPlaylist() }, 2_800)
                return
            }
            showPlaylist()
            return
        }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            fitsSystemWindows = true
            gravity = Gravity.CENTER
        }
        val stateLabel = object : TextView(this) {
            var rows: AccessibilityNodeProvider? = null
            override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider? = rows

            override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                super.onInitializeAccessibilityNodeInfo(info)
                if (info != null && intent.hasExtra("movingList")) {
                    info.isScrollable = true
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN)
                }
            }

            override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
                if (intent.hasExtra("movingList") && action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id) {
                    if (!"Ready".equals(text)) {
                        text = "Repeated"
                        return true
                    }
                    text = "Aspen"
                    postDelayed({ text = "Elm" }, 65)
                    postDelayed({ text = "Pine" }, 130)
                    postDelayed({ text = "Birch" }, 195)
                    return true
                }
                return super.performAccessibilityAction(action, arguments)
            }
        }.apply { text = "Ready" }
        status = stateLabel
        if (intent.hasExtra("strokes")) {
            page.addView(stateLabel)
            setContentView(page)
            return
        }
        val source = object : TextView(this) {
            override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                super.onInitializeAccessibilityNodeInfo(info)
                if (Build.VERSION.SDK_INT >= 32) info?.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_DRAG_START)
                if (intent.hasExtra("observation") || intent.hasExtra("evaluation")) {
                    info?.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SELECT)
                }
            }

            override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
                // Reveal the receipt only after the evaluator has stopped Pip.
                if (action == AccessibilityNodeInfo.ACTION_SELECT && intent.hasExtra("evaluation")) {
                    status?.text = StringBuilder("Taps ").append(clicks).append(" at ").append(tappedAt)
                    return true
                }
                if (action == AccessibilityNodeInfo.ACTION_SELECT && intent.hasExtra("observation")) {
                    if (intent.hasExtra("meter")) {
                        status?.text = "Reading ${++clicks}"
                    } else if (intent.hasExtra("noisy") && !noisy) {
                        noisy = true
                        notifyAgain()
                    } else if (noisy && red) {
                        noisy = false
                        status?.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
                    } else if (intent.hasExtra("picker")) {
                        android.app.AlertDialog.Builder(this@GestureTargetActivity)
                            .setTitle("Choose a palette")
                            .setPositiveButton("Dusk") { _, _ -> status?.text = "Dusk selected" }
                            .setNegativeButton("Cancel", null)
                            .show()
                    } else if (intent.hasExtra("protectedPair")) showProtectedDialog()
                    else if (intent.getBooleanExtra("observation", false)) {
                        red = !red
                        status?.setBackgroundColor(if (red) android.graphics.Color.RED else android.graphics.Color.BLUE)
                        if (!red && intent.hasExtra("anotherRegion")) setBackgroundColor(android.graphics.Color.GREEN)
                    } else status?.text = "Held"
                    return true
                }
                if (Build.VERSION.SDK_INT >= 32 && action == AccessibilityNodeInfo.AccessibilityAction.ACTION_DRAG_START.id) {
                    if (intent.hasExtra("observation")) status?.text = "Drag started"
                    return startDragAndDrop(ClipData.newPlainText("label", text), DragShadowBuilder(this),
                        null, View.DRAG_FLAG_ACCESSIBILITY_ACTION)
                }
                return super.performAccessibilityAction(action, arguments)
            }
        }.apply {
            text = "Draft"
            if (intent.hasExtra("sensitive")) transformationMethod = PasswordTransformationMethod.getInstance()
        }
        val destination = TextView(this).apply {
            text = "Folder"
            setOnLongClickListener {
                status?.text = "Held"
                true
            }
            setOnDragListener { _, event ->
                if (event.action == DragEvent.ACTION_DROP) status?.text = "Moved"
                true
            }
        }
        if (intent.hasExtra("actionOutcome")) {
            val outcome = intent.getStringExtra("actionOutcome")
            if ("ticker".equals(outcome)) source.text = "Time 01:22"
            destination.text = when {
                "delayed".equals(outcome) || "stalled".equals(outcome) || "ticker".equals(outcome) -> "Browse"
                "refuse".equals(outcome) -> "Delete"
                "session".equals(outcome) -> "Start"
                else -> "Play"
            }
            destination.setOnClickListener {
                clicks++
                tappedAt = SystemClock.elapsedRealtime()
                when {
                    "toggle".equals(outcome) && clicks <= 2 -> destination.text = if (clicks == 1) "Pause" else "Play"
                    clicks > 1 -> stateLabel.text = "Repeated"
                    "refuse".equals(outcome) -> stateLabel.text = "Unexpected"
                    "stalled".equals(outcome) -> stateLabel.text = "Loading"
                    "delayed".equals(outcome) -> {
                        stateLabel.text = "Loading"
                        stateLabel.postDelayed({ stateLabel.text = "Birch" }, 2_000)
                    }
                    "changed".equals(outcome) || "session".equals(outcome) -> destination.text = "Pause"
                    "ticker".equals(outcome) -> source.text = "Time 01:23"
                }
            }
        } else if (intent.hasExtra("row")) {
            stateLabel.text = intent.getStringExtra("row")
            source.contentDescription = intent.getStringExtra("alternateLabel")
            stateLabel.setOnClickListener { source.text = "Opened" }
        } else if (intent.hasExtra("slowBack")) {
            stateLabel.rows = ChangingList(stateLabel, true, this)
            if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT) { stateLabel.text = "Refreshing" }
        } else if (intent.hasExtra("persistent")) {
            stateLabel.rows = ChangingList(stateLabel, intent.getBooleanExtra("persistent", false), null)
            source.text = "Refresh"
            source.setOnClickListener { stateLabel.text = "Refreshing" }
            destination.text = "Open"
            destination.setOnClickListener { stateLabel.text = "Opened" }
        }
        val topDrop = intent.hasExtra("topDrop")
        if (intent.hasExtra("simpleButton")) destination.isLongClickable = false
        val rows = if (topDrop) arrayOf(source, destination, stateLabel) else arrayOf(source, stateLabel, destination)
        for (row in rows) {
            row.gravity = Gravity.CENTER
            val params = LinearLayout.LayoutParams(0, (60 * resources.displayMetrics.density).toInt(), 1f)
            if (topDrop && row === destination) params.gravity = Gravity.TOP
            if (intent.hasExtra("meter") && row === stateLabel) params.gravity = Gravity.BOTTOM
            page.addView(row, params)
        }
        setContentView(page)
    }

    override fun onNewIntent(intent: Intent?) {
        if (intent == null) return
        super.onNewIntent(intent)
        if (intent.hasExtra("nudge")) status?.translationX = 2f
        if (intent.hasExtra("row")) status?.text = intent.getStringExtra("row")
        if (intent.hasExtra("coverRow")) status?.let { sheet ->
            sheet.layoutParams = sheet.layoutParams.apply { width = FrameLayout.LayoutParams.MATCH_PARENT }
        }
    }

    private fun showIcons() {
        val layout = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
        }
        val size = (resources.displayMetrics.density * 80).toInt()
        val button = object : ImageButton(this) {
            override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                super.onInitializeAccessibilityNodeInfo(info)
                if (intent.hasExtra("purpose")) {
                    info?.viewIdResourceName = "sample:id/" + intent.getStringExtra("purpose")
                }
            }
        }.apply {
            id = android.R.id.icon
            setImageResource(android.R.drawable.ic_menu_search)
            setBackgroundColor(0xff204668.toInt())
        }
        val banner = object : TextView(this) {
            override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                super.onInitializeAccessibilityNodeInfo(info)
                info?.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SELECT)
            }

            override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
                if (action != AccessibilityNodeInfo.ACTION_SELECT) return super.performAccessibilityAction(action, arguments)
                if (intent.hasExtra("replaceIcon")) {
                    button.setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
                    button.setBackgroundColor(0xff913a32.toInt())
                } else setBackgroundColor(0xffceecf9.toInt())
                return true
            }
        }.apply {
            text = "Index"
            gravity = Gravity.CENTER
            setBackgroundColor(0xffffdfa1.toInt())
        }
        val receipt = TextView(this).apply { text = "Waiting" }
        button.setOnClickListener {
            clicks++
            receipt.text = if (clicks == 1) "Lookup" else "Repeated"
            if (intent.hasExtra("floating") || intent.hasExtra("embedded")) button.contentDescription = "Lookup active"
        }
        layout.addView(banner, LinearLayout.LayoutParams(-1, size))
        layout.addView(View(this), LinearLayout.LayoutParams(size, size))
        if (intent.hasExtra("embedded")) {
            val entries = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val row = LinearLayout(this).apply {
                if (intent.hasExtra("card")) {
                    setOnClickListener {
                        receipt.text = "Opened parent"
                        if (intent.hasExtra("captionsOnly")) {
                            removeAllViews()
                            val details = TextView(this@GestureTargetActivity)
                            details.text = "Details shown"
                            addView(details, LinearLayout.LayoutParams(-1, size))
                        }
                    }
                    setOnLongClickListener {
                        receipt.text = "Held parent"
                        true
                    }
                }
            }
            val titles = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@GestureTargetActivity).apply { text = "Mallow" })
                addView(TextView(this@GestureTargetActivity).apply { text = "Highlights" })
            }
            row.addView(titles, LinearLayout.LayoutParams(0, size, 1f))
            if (!intent.hasExtra("captionsOnly")) row.addView(button, LinearLayout.LayoutParams(size, size))
            entries.addView(row)
            entries.addView(View(this), LinearLayout.LayoutParams(-1, size * 3))
            val pane = android.widget.ScrollView(this).apply { addView(entries) }
            layout.addView(pane, LinearLayout.LayoutParams(-1, size * 2))
        } else if (intent.hasExtra("floating")) {
            val stack = android.widget.FrameLayout(this)
            if (intent.hasExtra("nested")) {
                stack.contentDescription = "Open card"
                stack.setOnClickListener { receipt.text = "Opened parent" }
            }
            val background = TextView(this).apply {
                text = "Map"
                setOnClickListener { receipt.text = "Wrong target" }
            }
            stack.addView(background, android.widget.FrameLayout.LayoutParams(-1, -1))
            if (intent.hasExtra("edgeMask")) {
                val meter = TextView(this).apply {
                    text = "49.50"
                    textSize = 9f
                    if (intent.getBooleanExtra("edgeMask", false)) translationX = -size * 0.5f
                }
                stack.addView(meter, android.widget.FrameLayout.LayoutParams(size / 3, size / 4, Gravity.CENTER))
            }
            stack.addView(button, android.widget.FrameLayout.LayoutParams(size, size, Gravity.CENTER))
            layout.addView(stack, LinearLayout.LayoutParams(-1, size * 2))
        } else layout.addView(button, LinearLayout.LayoutParams(size, size))
        layout.addView(receipt)
        setContentView(layout)
    }

    private fun showDocument() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            fitsSystemWindows = true
        }
        val heading = TextView(this)
        heading.text = if (intent.getBooleanExtra("viewer", false)) "Alpine calendar.txt" else "Second calendar.txt"
        val body = object : TextView(this) {
            override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                super.onInitializeAccessibilityNodeInfo(info)
                info?.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SELECT)
            }

            override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
                // Swap the page without changing windows or touching Pip.
                if (action == AccessibilityNodeInfo.ACTION_SELECT) {
                    heading.text = "Second calendar.txt"
                    text = "June"
                    return true
                }
                return super.performAccessibilityAction(action, arguments)
            }
        }
        body.text = when {
            intent.hasExtra("wrappedDocument") -> "Activity schedule\n\nMarch\nFriday    Climbing wall"
            intent.hasExtra("sensitiveDocument") -> "Account num\nber 45\n67"
            else -> "March"
        }
        val next = TextView(this).apply {
            text = "Next"
            setOnClickListener { body.text = "Unexpected tap" }
        }
        if (intent.hasExtra("emptyViewer")) body.visibility = View.GONE
        if (intent.hasExtra("slow")) {
            body.text = "Loading"
            body.postDelayed({ body.text = "March" }, 2_800)
        }
        for (row in arrayOf(heading, body, next)) {
            row.gravity = Gravity.CENTER
            page.addView(row, LinearLayout.LayoutParams(-1, (60 * resources.displayMetrics.density).toInt()))
        }
        setContentView(page)
    }

    @Suppress("DEPRECATION")
    private fun showPlaylist() {
        val page = object : LinearLayout(this) {
            override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                super.onInitializeAccessibilityNodeInfo(info)
                info?.collectionInfo = AccessibilityNodeInfo.CollectionInfo.obtain(3, 1, false)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            fitsSystemWindows = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        val height = (64 * resources.displayMetrics.density).toInt()
        fun add(name: String, index: Int) {
            val item: View
            if (intent.hasExtra("nestedTitle")) {
                val container = object : LinearLayout(this) {
                    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                        super.onInitializeAccessibilityNodeInfo(info)
                        info?.collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo.obtain(index, 1, 0, 1, false)
                    }
                }
                val title = TextView(this)
                title.gravity = Gravity.CENTER
                title.text = name
                container.addView(title, LinearLayout.LayoutParams(-1, height))
                item = container
            } else {
                val title = object : TextView(this) {
                    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo?) {
                        super.onInitializeAccessibilityNodeInfo(info)
                        if (intent.getBooleanExtra("playlist", false)) {
                            info?.collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo.obtain(index, 1, 0, 1, false)
                        }
                    }
                }
                title.gravity = Gravity.CENTER
                title.text = name
                item = title
            }
            item.setOnClickListener {
                if (intent.hasExtra("selectOnly")) {
                    item.isSelected = true
                    return@setOnClickListener
                }
                val player = LinearLayout(this)
                player.orientation = LinearLayout.VERTICAL
                player.gravity = Gravity.CENTER
                player.addView(TextView(this).apply { text = name })
                val pause = TextView(this)
                pause.text = "Pause"
                pause.setOnClickListener { pause.text = "Repeated" }
                player.addView(pause, LinearLayout.LayoutParams(-2, height))
                setContentView(player)
            }
            page.addView(item, LinearLayout.LayoutParams(-1, height))
        }
        add("Willow", 0)
        add(if (intent.hasExtra("ordinalTitle")) "First Light" else "Birch", 1)
        add("Maple", 2)
        setContentView(page)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (intent.hasExtra("slowBack")) status?.text = "Refreshing" else super.onBackPressed()
    }

    private class ChangingList(
        private val target: TextView?, private val persistent: Boolean, private val closing: Activity?
    ) : AccessibilityNodeProvider() {
        // Keep the missing row beyond Android's automatic prefetch batch.
        private val lastRow = 64

        override fun createAccessibilityNodeInfo(id: Int): AccessibilityNodeInfo? {
            val host = target ?: return null
            if (id == HOST_VIEW_ID) return AccessibilityNodeInfo().apply {
                setSource(host)
                host.onInitializeAccessibilityNodeInfo(this)
                if ("Refreshing".equals(host.text)) for (row in 1..lastRow) addChild(host, row)
            }
            if (id == lastRow && closing != null) {
                // Let Back finish while the accessibility read is still blocked.
                closing.finish()
                SystemClock.sleep(250)
            }
            if (id == lastRow && !persistent) host.text = "Refreshed"
            if (id !in 1 until lastRow) return null
            return AccessibilityNodeInfo().apply {
                setSource(host, id)
                setParent(host)
                packageName = host.context.packageName
                className = View::class.java.name
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean {
        if (event == null) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
            }
            MotionEvent.ACTION_UP -> {
                val row = Rect()
                status?.getGlobalVisibleRect(row)
                val direction = when {
                    !intent.hasExtra("strokes") && event.x - startX > 16 && row.contains(startX.toInt(), startY.toInt()) &&
                        row.contains(event.x.toInt(), event.y.toInt()) -> "Across"
                    event.x - startX > 50 -> "Right"
                    startX - event.x > 50 -> "Left"
                    event.y - startY > 50 -> "Down"
                    startY - event.y > 50 -> "Up"
                    else -> "Tap"
                }
                if (intent.hasExtra("strokes")) {
                    status?.text = StringBuilder().append(status?.text).append(' ').append(direction)
                } else status?.text = direction
            }
        }
        return true
    }
}
