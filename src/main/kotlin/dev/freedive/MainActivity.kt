package dev.freedive

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import java.util.concurrent.Executors
import java.util.concurrent.Future

private const val DIRECT_REQUESTS = "direct_requests"
private const val PHRASE_EXPORT = 3
private const val PHRASE_IMPORT = 4
private const val PHRASE_MIME = "application/json"

open class MainActivity : Activity() {
    private val chinese get() = resources.configuration.locales[0].language == "zh"
    protected fun previewDestination(destination: Destination) = submit(destination.example(this))
    protected fun previewTimer(timer: Command.Timer) = submit(timer.example(chinese))

    protected fun previewSearch(command: String) {
        val search = (parseCommand(command) as? Command.Launch)?.destination as? WebSearch
        if (search?.command == command) submit(command) else finish()
    }

    protected fun previewPlace(place: String) {
        val command = if (chinese) "在地图上搜索$place" else "Search maps for $place"
        val target = (parseCommand(command) as? Command.Launch)?.destination
        if (target is MapSearch && target.place == place) submit(command)
    }

    protected fun previewCalendarDay(date: String) {
        val command = if (chinese) "打开日历 $date" else "Open calendar on $date"
        val target = (parseCommand(command) as? Command.Launch)?.destination
        if (target is CalendarDay && target.date.toString() == date) submit(command)
    }

    protected fun previewInstalledApp(name: String) {
        val command = getString(R.string.launch_app, name)
        if (requestedApp(command) != name) return finish()
        submit(command)
    }

    private val session = Session(SystemClock::elapsedRealtime)
    private val phrases by lazy { PersonalPhrases(this) }
    private val controlSettings by lazy { getSharedPreferences("control_options", MODE_PRIVATE) }
    // The assistant can open a second command window.
    private val onDirectRequestsChanged = SharedPreferences.OnSharedPreferenceChangeListener { settings, key ->
        if (key == DIRECT_REQUESTS) home.quick.isChecked = settings.getBoolean(key, true)
    }
    internal open val voice by lazy { LocalVoice(this) }
    private var microphoneNeedsReview = false
    private val dialogs by lazy {
        CommandDialogs(this, ::submit, { countdown != null }, { stop(R.string.stopped) }, ::transferPhrases)
    }
    private val directory by lazy { AppDirectory(applicationContext) }
    private val reader = Executors.newSingleThreadExecutor()
    private var lookup: Future<*>? = null
    private var requestId = 0L
    private val items = listOf(Item(1, "Tide"), Item(2, "Reef"))
    private val withDuplicate = items + Item(3, "Tide")
    private var screen = Screen(0, items)
    private lateinit var home: HomeScreen
    private var verifying: ViewTreeObserver.OnPreDrawListener? = null
    private var filling = false
    private val assistant = BuildConfig.FLAVOR != "typed"
    private var countdown: Countdown? = null
    private val tick = Runnable { renderTime() }
    private val expire = Runnable {
        if (hasPendingRequest()) clearPreview(R.string.preview_expired)
    }

    private fun hasPendingRequest() = session.hasPendingWork || home.suggestion.isShown || home.hasInk || home.hasPoint ||
        voice.isListening || verifying != null || lookup != null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (Build.VERSION.SDK_INT in 30..34) {
            // HomeScreen applies the system bar and keyboard insets.
            @Suppress("DEPRECATION")
            window.setDecorFitsSystemWindows(false)
        }
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        home = HomeScreen(this, withDuplicate, assistant, ::submit)
        with(home) {
            renderList(screen, null)
            input.onEditorSubmit(EditorInfo.IME_ACTION_GO) { preview(direct = quick.isChecked) }
            input.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (filling) return
                    voice.cancel()
                    // Live results use only text. Device questions still wait for Preview.
                    val text = s?.takeIf { it.length <= 120 && !it.hasAmbiguousFormatting() }?.toString()
                    val answer = if (text != null && text.length >= 3) mathAnswer(text) else null
                    val point = session.draft(if (answer == null) text else null, screen,
                        s?.trailingCompositionStart() ?: -1)
                    clearPendingControls(keepHintDeadline = session.hasPendingWork)
                    ready(false)
                    clearDetail(point)
                    when {
                        answer != null -> showAnswer(answer)
                        point != null -> status.text = getString(R.string.draft_match, point.label, preview.text)
                        else -> {
                            val waiting = getString(if (quick.isChecked) R.string.quick_help else R.string.preview_first)
                            if (status.text != waiting) status.text = waiting
                        }
                    }
                }
            })
            speak?.setOnClickListener { listen() }
            language?.text = getString(R.string.voice_choice, dialogs.languageName())
            language?.setOnClickListener {
                clearPreview(R.string.preview_first)
                dialogs.language(voice.isAvailable()) {
                    language.text = getString(R.string.voice_choice, dialogs.languageName())
                    status.setText(if (voice.isAvailable()) R.string.language_changed else R.string.voice_absent)
                }
            }
            catalog.setOnClickListener { openTool(dialogs::catalog) }
            apps.setOnClickListener { browseApps() }
            timer.setOnClickListener { openTool(dialogs::timer) }
            day.setOnClickListener { openTool(dialogs::date) }
            map.setOnClickListener { openTool(dialogs::place) }
            timerControl.setOnClickListener {
                val active = countdown
                active?.toggle(SystemClock.elapsedRealtime())
                if (active != null) {
                    clearPreview(if (active.paused) R.string.timer_on_hold else R.string.timer_started)
                }
                renderTime()
            }
            if (control != null) {
                controlSettings.registerOnSharedPreferenceChangeListener(onDirectRequestsChanged)
                quick.isChecked = controlSettings.getBoolean(DIRECT_REQUESTS, true)
                quick.setOnClickListener {
                    controlSettings.edit().putBoolean(DIRECT_REQUESTS, quick.isChecked).apply()
                }
            }
            preview.setText(if (quick.isChecked) R.string.run_request else R.string.preview)
            quick.setOnCheckedChangeListener { _, checked ->
                clearPreview(if (checked) R.string.quick_help else R.string.preview_first)
                preview.setText(if (checked) R.string.run_request else R.string.preview)
            }
            control?.setOnClickListener {
                clearPreview(R.string.preview_first)
                startActivity(Intent().setClassName(packageName, "dev.freedive.ControlActivity"))
            }
            preview.setOnClickListener { preview(direct = quick.isChecked) }
            confirm.setOnClickListener { dispatch() }
            stop.setOnClickListener { stop(R.string.stopped) }
            change.setOnClickListener {
                val changed = if (screen.visible == items) withDuplicate else items
                screen = Screen(screen.revision + 1, changed)
                clearPreview(R.string.changed)
            }
            choose?.setOnClickListener { chooseAssistant() }
            keepStopVisible { hasPendingRequest() || countdown != null }
            setContentView(surface)
        }
        if (state == null) openEntry(intent)
    }

    override fun onNewIntent(next: Intent) {
        super.onNewIntent(next)
        openEntry(next)
    }

    private fun openEntry(request: Intent) {
        val entry = quickEntry(request) ?: return
        dialogs.dismiss()
        clearPreview(R.string.initial_hint)
        home.root.scrollTo(0, 0)
        when (entry) {
            QuickEntry.CATALOG -> dialogs.catalog()
            QuickEntry.TIMER -> dialogs.timer()
            QuickEntry.PLACE -> dialogs.place()
            QuickEntry.COMPOSE -> {
                home.input.text.clear()
                home.input.requestFocus()
                window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
                home.input.post {
                    if (home.input.hasWindowFocus()) {
                        getSystemService(InputMethodManager::class.java).showSoftInput(home.input, 0)
                    }
                }
            }
        }
    }

    private fun openTool(open: () -> Unit) {
        clearPreview(R.string.preview_first)
        open()
    }

    private fun clearDetail(point: Item? = null) {
        verifying?.let { home.root.viewTreeObserver.removeOnPreDrawListener(it) }
        verifying = null
        home.renderList(screen, point)
    }

    private fun showDetail(item: Item) {
        val detail = home.detail
        detail.text = item.detailText(::getString) ?: return stop(R.string.detail_unavailable)
        home.status.setText(R.string.checking_detail)
        detail.visibility = View.VISIBLE
        // The parent still draws if the detail was removed during layout.
        val check = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                home.root.viewTreeObserver.removeOnPreDrawListener(this)
                if (verifying !== this) return true
                verifying = null
                val bounds = Rect()
                val visible = detail.isShown && detail.alpha > 0f && detail.getGlobalVisibleRect(bounds) &&
                    bounds.width() == detail.width && bounds.height() == detail.height
                home.status.text = if (item.verifiesDetail(detail.text, visible, ::getString))
                    getString(R.string.detail_verified, item.label) else getString(R.string.detail_failed)
                return true
            }
        }
        verifying = check
        home.root.viewTreeObserver.addOnPreDrawListener(check)
    }

    private fun clearPendingControls(keepHintDeadline: Boolean = false) {
        requestId++
        home.clearInk()
        lookup?.cancel(true)
        lookup = null
        home.suggestion.visibility = View.GONE
        home.suggestion.setOnClickListener(null)
        if (!keepHintDeadline) home.root.removeCallbacks(expire)
    }

    private fun clearPreview(reason: Int) {
        voice.cancel()
        session.cancel()
        clearPendingControls()
        home.ready(false)
        clearDetail()
        home.status.setText(reason)
    }

    private fun stop(reason: Int) {
        countdown = null
        renderTime()
        clearPreview(reason)
    }

    private fun renderTime() {
        home.root.removeCallbacks(tick)
        val timer = countdown
        val left = timer?.milliseconds(SystemClock.elapsedRealtime()) ?: 0L
        home.timerStatus.keepScreenOn = timer != null && !timer.paused && left > 0L
        home.timerRow.visibility = if (timer == null) View.GONE else View.VISIBLE
        if (timer == null) return
        if (left == 0L) {
            countdown = null
            if (session.isTimerPreview) clearPreview(R.string.preview_expired)
            // Announce once, from the dialog when it covers the timer.
            val inDialog = dialogs.timerFinished()?.isShown == true
            home.timerStatus.accessibilityLiveRegion =
                if (inDialog) View.ACCESSIBILITY_LIVE_REGION_NONE else View.ACCESSIBILITY_LIVE_REGION_POLITE
            home.timerStatus.setText(R.string.timer_done)
            home.timerControl.setText(R.string.close)
            if (showingTimerStatus()) home.status.setText(R.string.initial_hint)
            return
        }
        val label = durationLabel(((left + 999) / 1000).toInt())
        home.timerStatus.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
        home.timerStatus.text = getString(if (timer.paused) R.string.timer_paused else R.string.timer_left, label)
        home.timerControl.setText(if (timer.paused) R.string.resume else R.string.pause)
        home.timerControl.visibility = View.VISIBLE
        if (!timer.paused) home.root.postDelayed(tick, (left - 1) % 1000 + 1)
    }

    private fun showingTimerStatus() = home.status.text == getString(R.string.timer_started) ||
        home.status.text == getString(R.string.timer_on_hold)

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Android can show the notification shade without pausing this activity.
        if (!hasFocus && ::home.isInitialized && hasPendingRequest()) clearPreview(R.string.paused)
    }

    override fun onPause() {
        dialogs.dismiss()
        if (hasPendingRequest()) {
            stop(R.string.paused)
        } else if (countdown != null) {
            countdown = null
            renderTime()
            if (showingTimerStatus()) home.status.setText(R.string.paused)
        }
        super.onPause()
    }

    override fun onDestroy() {
        if (home.control != null) controlSettings.unregisterOnSharedPreferenceChangeListener(onDirectRequestsChanged)
        reader.shutdownNow()
        super.onDestroy()
    }

    private fun submit(text: String) = fillAndPreview(text, null)

    private fun fillAndPreview(text: String, selected: LaunchableApp?, direct: Boolean = false) {
        // The following preview invalidates any old approval in the same UI event.
        filling = true
        try {
            val editable = home.input.text
            editable.replace(0, editable.length, text)
            home.input.setSelection(editable.length)
        } finally {
            filling = false
        }
        preview(selected, direct)
    }

    private fun preview(selected: LaunchableApp? = null, direct: Boolean = false) {
        if (voice.isListening) return clearPreview(R.string.stopped)
        clearPendingControls()
        val field = home.input
        if (field.hasFocus() && (Build.VERSION.SDK_INT < 30 ||
                field.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true)) {
            getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(field.windowToken, 0)
        }
        // On Android 8, clearFocus can immediately focus the editor again.
        if (field.hasFocus() && !home.preview.requestFocus()) home.surface.requestFocus()
        home.root.scrollTo(0, 0)
        if (field.text.hasAmbiguousFormatting()) return clearPreview(R.string.no_match)
        val command = field.text.toString()
        if (direct && !hasWindowFocus()) return clearPreview(R.string.paused)
        if (isAppRequest(command)) return previewApp(command, selected, direct)
        val request = ParsedRequest(command)
        val phrase = if (request.command == null) phrases[command] else null
        val action = session.preview(request, screen, phrase)
        clearDetail((action as? Action.Point)?.item ?: (action as? Action.Open)?.item)
        if (direct && action != null && action.canRunDirectly(request.command, countdown != null)) {
            dispatch()
            return
        }
        home.ready(action is Action.Open || action is Action.Handoff || action is Action.Timer)
        if (action != null) home.root.postDelayed(expire, Session.LIFETIME_MS)
        home.status.text = when (action) {
            is LaunchApp -> getString(R.string.app_question, action.target.label, action.target.packageName)
            is Action.Point -> getString(R.string.found, action.item.label)
            is Action.Handoff -> when (val target = action.destination) {
                is WebSearch -> getString(R.string.web_search, target.site.label, target.query)
                is MapSearch -> getString(R.string.map_question, target.place)
                is CalendarDay -> getString(R.string.calendar_question, target.date)
                is Destination -> getString(R.string.handoff_question, target.displayName(this))
            }
            is Action.Timer -> getString(if (countdown == null) R.string.timer_question
                else R.string.timer_replace, durationLabel(action.seconds))
            is Action.Open -> getString(R.string.open_question, action.item.label)
            null -> {
                val parsed = request.command
                if (parsed == Command.Stop) return stop(R.string.stopped)
                if (parsed is Command.Open && command.none { it.isISOControl() }) {
                    val suggested = request.suggestCommand { label ->
                        screen.visible.any { it.label.equals(demoLabel(label), true) }
                    }
                    if (suggested != null) return showSuggestion(suggested)
                    val app = lookupSuggestion(parsed)
                    if (app != null && screen.visible.none { it.label.equals(app, true) }) {
                        return offerPreview(getString(R.string.launch_app, app),
                            getString(R.string.app_lookup, app), R.string.app_lookup_help)
                    }
                }
                if (parsed == null) {
                    if (isMapRequest(command)) return clearPreview(R.string.place_error)
                    practiceMark(command)?.let { return home.drawPractice(it, screen) }
                    val answer = builtInAnswer(this, command)
                    if (answer != null) return home.showAnswer(answer)
                    val suggested = request.suggestCommand()
                    if (suggested != null) return showSuggestion(suggested)
                }
                val name = parsed.guideLabelName()?.let(::demoLabel)
                getString(when {
                    parsed == Command.FollowUp -> R.string.find_first
                    name != null && screen.visible.count { it.label.equals(name, true) } > 1 -> R.string.ambiguous
                    else -> R.string.no_match
                })
            }
        }
    }

    // Reading launcher labels can block on the package manager.
    private fun <T> readApps(read: AppDirectory.() -> T, ready: (T) -> Unit) {
        clearPreview(R.string.app_checking)
        home.root.scrollTo(0, 0)
        val id = requestId
        val started = SystemClock.elapsedRealtime()
        home.root.postDelayed(expire, Session.LIFETIME_MS)
        lookup = reader.submit {
            val result = directory.read()
            runOnUiThread {
                if (id != requestId || isFinishing || isDestroyed) return@runOnUiThread
                lookup = null
                home.root.removeCallbacks(expire)
                if (SystemClock.elapsedRealtime() - started >= Session.LIFETIME_MS) {
                    clearPreview(R.string.preview_expired)
                } else ready(result)
            }
        }
    }

    private fun browseApps() {
        readApps(AppDirectory::entries) { entries ->
            if (entries.isEmpty()) return@readApps clearPreview(R.string.app_missing)
            home.status.setText(R.string.initial_hint)
            dialogs.apps(entries) { chosen ->
                fillAndPreview(getString(R.string.launch_app, chosen.label), chosen)
            }
        }
    }

    private fun previewApp(command: String, selected: LaunchableApp?, direct: Boolean) {
        val name = requestedApp(command) ?: return clearPreview(R.string.app_missing)
        readApps(AppDirectory::entries) { entries ->
            val target = resolveApp(name, entries)
            if (target == null) {
                val ambiguous = entries.count { it.label.equals(name, true) } > 1
                return@readApps clearPreview(if (ambiguous) R.string.app_ambiguous else R.string.app_missing)
            }
            if ((selected != null && target != selected) || command != home.input.text.toString() ||
                session.previewApp(command, screen, target) == null) {
                return@readApps clearPreview(R.string.app_changed)
            }
            if (direct && hasWindowFocus()) return@readApps dispatch()
            home.status.text = getString(R.string.app_question, target.label, target.packageName)
            home.root.postDelayed(expire, Session.LIFETIME_MS)
            home.ready(true)
        }
    }

    private fun showSuggestion(suggestion: String) {
        val target = (parseCommand(suggestion) as? Command.Launch)?.destination as? Destination
            ?: return clearPreview(R.string.no_match)
        val example = target.example(this)
        offerPreview(example, getString(R.string.suggestion, example), R.string.suggestion_help)
    }

    private fun offerPreview(example: String, label: String, explanation: Int) {
        val offeredAt = SystemClock.elapsedRealtime()
        val owner = requestId
        home.status.setText(explanation)
        home.suggestion.text = label
        home.suggestion.setOnClickListener {
            if (owner != requestId) return@setOnClickListener
            if (SystemClock.elapsedRealtime() - offeredAt >= Session.LIFETIME_MS) {
                clearPreview(R.string.preview_expired)
            } else submit(example)
        }
        home.suggestion.visibility = View.VISIBLE
        home.root.postDelayed(expire, Session.LIFETIME_MS)
    }

    private fun dispatch() {
        if (home.input.text.hasAmbiguousFormatting()) return clearPreview(R.string.preview_expired)
        clearPendingControls()
        home.ready(false)
        when (val action = session.confirm(home.input.text.toString(), screen)) {
            null, is Action.Point -> clearPreview(R.string.preview_expired)
            is LaunchApp -> {
                val command = home.input.text.toString()
                val revision = screen
                readApps({ checkedIntent(action.target) }) { launch ->
                    if (launch == null || revision != screen || command != home.input.text.toString() ||
                        !hasWindowFocus()) return@readApps clearPreview(R.string.app_changed)
                    handoff(action.target.label) { launch }
                }
            }
            is Action.Timer -> {
                val now = SystemClock.elapsedRealtime()
                if (countdown?.milliseconds(now) == 0L) {
                    renderTime()
                    return clearPreview(R.string.preview_expired)
                }
                countdown = Countdown(action.seconds, now)
                home.status.setText(R.string.timer_started)
                renderTime()
            }
            is Action.Handoff -> handoff(action.destination.displayName(this)) { action.destination.intent(this) }
            is Action.Open -> {
                val item = screen.unique(action.item.label) ?: return stop(R.string.item_unavailable)
                showDetail(item)
            }
        }
    }

    private fun handoff(name: String, intent: () -> Intent) {
        try {
            startActivity(intent())
            home.status.setText(R.string.handoff_result)
        } catch (_: ActivityNotFoundException) {
            home.status.text = getString(R.string.handoff_unavailable, name)
        } catch (_: SecurityException) {
            stop(R.string.handoff_blocked)
        }
    }

    private fun gestureAssigned(): Boolean? = try {
        // The service class exists only in the assistant build.
        VoiceInteractionService.isActiveService(this, ComponentName(this, "dev.freedive.DiveService"))
    } catch (_: SecurityException) {
        null
    }

    private fun hasMicrophonePermission() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun refreshSetup(permissionResult: Boolean = false) {
        if (!assistant) return
        val microphone = hasMicrophonePermission()
        if (microphone) microphoneNeedsReview = false
        home.showSetup(gestureAssigned(), voice.isAvailable(), microphone, microphoneNeedsReview)
        val status = home.status.text
        if (permissionResult || status == getString(R.string.setup_voice_review) ||
            status == getString(R.string.microphone_denied)) {
            home.status.setText(when {
                microphone -> R.string.microphone_allowed
                microphoneNeedsReview -> R.string.setup_voice_review
                else -> R.string.microphone_denied
            })
        }
    }

    override fun onResume() {
        super.onResume()
        refreshSetup()
    }

    private fun chooseAssistant() {
        if (!assistant) return
        stop(R.string.assistant_intro)
        for (action in listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) {
            try {
                startActivityForResult(Intent(action), 2)
                return
            } catch (_: ActivityNotFoundException) {
                continue
            } catch (_: SecurityException) {
                continue
            }
        }
        home.status.setText(R.string.assistant_unavailable)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 2 && assistant) {
            home.status.setText(if (gestureAssigned() == true) R.string.assistant_selected else R.string.assistant_intro)
        }
        if (requestCode == PHRASE_EXPORT || requestCode == PHRASE_IMPORT) {
            val uri = data?.data
            if (resultCode == RESULT_OK && uri != null) {
                reader.execute {
                    val message = if (requestCode == PHRASE_EXPORT) exportPhrases(uri) else importPhrases(uri)
                    runOnUiThread { if (!isFinishing && !isDestroyed) dialogs.phrases(message) }
                }
            }
        }
    }

    // Export and import use the system file picker. No storage permission and no network.
    private fun transferPhrases(export: Boolean) {
        val name = "freedive-phrases.json"
        val intent = if (export) {
            Intent(Intent.ACTION_CREATE_DOCUMENT).setType(PHRASE_MIME).putExtra(Intent.EXTRA_TITLE, name)
        } else {
            Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(PHRASE_MIME, "text/plain", "application/json"))
                .addCategory(Intent.CATEGORY_OPENABLE)
        }
        try {
            startActivityForResult(intent, if (export) PHRASE_EXPORT else PHRASE_IMPORT)
        } catch (_: ActivityNotFoundException) {
            dialogs.phrases(R.string.phrase_transfer_unavailable)
        }
    }

    private fun exportPhrases(uri: android.net.Uri): Int {
        val entries = phrases.export()
        if (entries.isEmpty()) return R.string.phrase_export_empty
        return try {
            val text = PhraseArchive.encode(entries)
            val stream = contentResolver.openOutputStream(uri, "wt") ?: return R.string.phrase_transfer_failed
            stream.use { it.write(text.toByteArray()) }
            R.string.phrase_exported
        } catch (_: Exception) {
            R.string.phrase_transfer_failed
        }
    }

    private fun importPhrases(uri: android.net.Uri): Int {
        val text = try {
            contentResolver.openInputStream(uri)?.use { input ->
                input.readBounded(PHRASE_ARCHIVE_BYTES)?.decodeToString(throwOnInvalidSequence = true)
            }
        } catch (_: Exception) {
            null
        } ?: return R.string.phrase_transfer_failed
        val entries = PhraseArchive.decode(text) ?: return R.string.phrase_import_bad
        val result = phrases.import(entries)
        return when {
            result.added > 0 && result.duplicates > 0 -> R.string.phrase_imported_some
            result.added > 0 -> R.string.phrase_imported
            result.duplicates > 0 -> R.string.phrase_imported_none
            else -> R.string.phrase_import_bad
        }
    }

    internal open fun requestMicrophone() {
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
    }

    private fun listen() {
        if (!voice.isAvailable()) return clearPreview(R.string.voice_absent)
        if (!hasMicrophonePermission()) {
            if (microphoneNeedsReview) return clearPreview(R.string.setup_voice_review)
            clearPreview(R.string.preview_first)
            requestMicrophone()
            return
        }
        if (!voice.cancelForRestart()) return clearPreview(R.string.voice_error_recognition)
        // Only a ready recognizer can continue a hint with “Open it”.
        session.edit()
        clearPendingControls()
        home.ready(false)
        clearDetail()
        voice.language = VoicePreference.language
        home.status.setText(R.string.voice_listening)
        voice.start({
            clearDetail(session.draft(it, screen))
            home.status.text = it
        }, {
            fillAndPreview(it, null, direct = home.quick.isChecked)
        }) {
            session.cancel()
            clearDetail()
            home.status.text = it
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if (code != 1 || !assistant) return
        // Android also returns false before the first request.
        microphoneNeedsReview = permissions.firstOrNull() == Manifest.permission.RECORD_AUDIO &&
            grants.firstOrNull() == PackageManager.PERMISSION_DENIED &&
            !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        refreshSetup(permissionResult = true)
    }
}
