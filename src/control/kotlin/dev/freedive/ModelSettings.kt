package dev.freedive

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.Toast
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.view.doOnLayout
import androidx.core.view.isGone
import androidx.core.view.isVisible
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

internal data class TokenRates(val input: BigDecimal, val output: BigDecimal) {
    fun estimate(context: Context) = context.getString(
        R.string.model_estimate, price(PlannerUsage(1000, 250)), PLANNER_MAX_TOKENS, AGENT_MAX_TOKENS, DRAW_MAX_TOKENS
    )

    fun price(usage: PlannerUsage): String {
        val value = (input * usage.promptTokens.toBigDecimal() + output * usage.completionTokens.toBigDecimal())
            .movePointLeft(6)
        return when {
            value.signum() == 0 -> "USD 0"
            value < BigDecimal("0.000001") -> "< USD 0.000001"
            else -> "USD " + value.setScale(6, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        }
    }

    companion object {
        private val rate = Regex("""[0-9]{1,7}(?:[.,][0-9]{1,6})?""")
        fun parse(input: String, output: String): TokenRates? {
            fun number(text: String) = text.trim().takeIf(rate::matches)?.replace(',', '.')?.toBigDecimal()
            return TokenRates(number(input) ?: return null, number(output) ?: return null)
        }
    }
}

internal class ModelSession(
    val config: PlannerConfig,
    val rates: TokenRates?,
    private val transport: ModelTransport = ModelTransport()
) {
    @Volatile var access = ScreenAccess.GOAL
        set(value) {
            if (field != value) LiveCallService.revoke(this)
            field = value
        }
    @Volatile var live = false
    private var realtime: RealtimeChannel? = null
    private var prediction: PlannerClient? = null

    @Volatile var earlyPlanning = false
        @Synchronized set(value) {
            field = value && current === this && access != ScreenAccess.GOAL && config.supportsEarlyPlanning
            if (!field) {
                prediction?.cancel()
                prediction = null
            }
        }

    @Volatile var requests = 0
        private set

    fun newRequest() = PlannerClient(config, transport).also { requests++ }

    fun liveRequest(offer: String): okhttp3.Call {
        check(current === this && access != ScreenAccess.GOAL)
        return transport.call(config.liveOffer(offer), ModelProvider.OPENAI)
    }

    @Synchronized fun predictionClient(): PlannerClient? {
        if (current !== this || !earlyPlanning || access == ScreenAccess.GOAL) return null
        prediction?.cancel()
        return newRequest().also { prediction = it }
    }

    @Synchronized fun connectRealtime(): RealtimeChannel {
        check(current === this && config.isRealtime && config.isValid)
        realtime?.close()
        return RealtimeChannel(config).also { realtime = it }
    }

    @Synchronized fun cancelRealtime() {
        realtime?.close()
        realtime = null
    }

    companion object {
        @Volatile var current: ModelSession? = null
            @Synchronized set(value) {
                val previous = field
                if (previous === value) return
                field = value
                if (previous != null) LiveCallService.revoke(previous)
                previous?.earlyPlanning = false
                previous?.cancelRealtime()
                previous?.transport?.close()
            }
    }

    fun description(context: Context) = when {
        config.phone -> context.getString(R.string.provider_phone)
        config.account != null -> context.getString(config.provider.title) + " · " + config.model
        else -> context.getString(R.string.control_model_ready, config.model, config.baseUrl)
    }

    fun quote(context: Context) = when {
        config.phone -> context.getString(R.string.phone_usage)
        config.provider == ModelProvider.CHATGPT -> context.getString(R.string.chatgpt_usage)
        rates == null -> context.getString(R.string.model_unknown)
        else -> rates.estimate(context)
    }

    fun usage(context: Context, usage: PlannerUsage?): String {
        if (config.provider == ModelProvider.CHATGPT) return context.getString(R.string.chatgpt_usage)
        if (config.phone) return context.getString(R.string.phone_usage)
        if (usage == null) return context.getString(R.string.model_no_usage)
        val cost = if (rates == null) context.getString(R.string.model_unknown)
            else context.getString(R.string.model_cost_result, rates.price(usage))
        return context.getString(R.string.model_usage, usage.promptTokens, usage.completionTokens, cost)
    }
}

internal fun PlannerResult.problem(): Int? =
    error?.messageId() ?: if (steps.isEmpty() && action == null) R.string.model_declined else null

private fun PlannerError.messageId(): Int = when (this) {
    PlannerError.REFUSED -> R.string.model_refused
    PlannerError.INVALID_INPUT -> R.string.model_invalid
    PlannerError.CANCELLED -> R.string.model_cancelled
    PlannerError.TIMEOUT -> R.string.model_timeout
    PlannerError.NETWORK -> R.string.model_connection
    PlannerError.PHONE_UNAVAILABLE -> R.string.phone_unavailable
    PlannerError.HTTP -> R.string.model_http
    PlannerError.INVALID_REPLY -> R.string.model_format
    PlannerError.SIGN_IN -> R.string.sign_in_again
    PlannerError.KEY -> R.string.model_key_invalid
    PlannerError.LIMIT -> R.string.sign_in_limit
    PlannerError.TEMPORARY -> R.string.model_busy
    PlannerError.RESTRICTED -> R.string.model_restricted
    PlannerError.PROVIDER_REFUSED -> R.string.model_provider_refused
    PlannerError.INPUT_LIMIT -> R.string.model_input_limit
    PlannerError.OUTPUT_LIMIT -> R.string.model_output_limit
    PlannerError.CERTIFICATE -> R.string.model_pin_changed
}

internal fun EditText.onEdit(changed: () -> Unit) {
    addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) = changed()
    })
}

class ModelSettings : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val phoneToken = Any()
    private var phoneWatch: PhoneSetupWatch? = null
    private var phonePage: (() -> Unit)? = null
    private var lookup: PlannerClient? = null
    private var picker: AlertDialog? = null
    private var login: ProviderLogin? = null
    private val loginService by lazy { Intent(this, SignInService::class.java) }
    @Volatile private var listener: BrowserSignIn? = null
    private var onReturn: (() -> Unit)? = null
    private var resumed = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        ControlService.connected?.hide()
        preparePipWindow()
        restoreModel()
        val previous = ModelSession.current
        val saved = modelMemory.savedModel()
        if (intent.action == LiveSettings.CHOOSE_PLANNER) {
            val openAi = previous?.takeIf { it.config.provider == ModelProvider.OPENAI }
            val remembered = saved?.takeIf { previous == null && it.provider == ModelProvider.OPENAI }
            return configure(ModelProvider.OPENAI, openAi?.config ?: remembered?.config(),
                openAi?.rates ?: remembered?.rates)
        }
        val account = previous?.config?.account
        when {
            account != null -> connected(account, previous.config.model)
            previous != null -> configure(previous.config.provider, previous.config, previous.rates)
            saved == null -> providers()
            saved.resume == ModelResume.SIGN_IN -> signInAgain(saved)
            else -> configure(saved.provider, saved.config(), saved.rates)
        }
    }

    private fun ControlViews.forgetButton() = button(R.string.model_forget, R.id.model_reset).apply {
        setTextColor(rose)
        background = ripple(ink)
        isGone = ModelSession.current == null && modelMemory.savedModel() == null
        setOnClickListener {
            agentScreenAccess = false
            ModelSession.current = null
            forgetRememberedModel()
            finish()
        }
    }

    private fun signInAgain(saved: SavedModel): Unit = with(ControlViews(this)) {
        val chat = saved.provider == ModelProvider.CHATGPT
        setContentView(page {
            header(saved.provider.title) { finish() }
            line(label(size = 16).apply { text = getString(R.string.model_sign_in_again, saved.model) }, 24)
            line(button(if (chat) R.string.sign_in_chatgpt else R.string.sign_in_openrouter,
                if (chat) R.id.login_chatgpt else R.id.login_openrouter, primaryText).apply {
                setOnClickListener { signIn(saved.provider) }
            })
            line(button(R.string.model_change, R.id.model_provider).apply { setOnClickListener { providers() } })
            line(forgetButton())
        })
    }

    private fun providers(problem: Int? = null): Unit = with(ControlViews(this)) {
        cancelLookup()
        leavePhonePage()
        setContentView(page {
            header(R.string.model_title) { finish() }
            if (problem != null) line(label(problem, 15, rose))
            section(R.string.sign_in_title)
            line(option(R.string.sign_in_chatgpt, R.string.sign_in_plan, R.drawable.model_chat,
                R.drawable.model_external, R.id.login_chatgpt).apply {
                setOnClickListener { signIn(ModelProvider.CHATGPT) }
            }, 12)
            val registrations = getSharedPreferences("model_registration", MODE_PRIVATE)
            if (registrations.contains("client") || registrations.contains("pending_client")) {
                line(button(R.string.sign_in_another).apply {
                    setOnClickListener { signIn(ModelProvider.CHATGPT, true) }
                })
            }
            line(option(R.string.sign_in_openrouter, R.string.sign_in_credits, R.drawable.model_route,
                R.drawable.model_external, R.id.login_openrouter).apply {
                setOnClickListener { signIn(ModelProvider.OPENROUTER) }
            })
            section(R.string.model_other_options)
            line(option(R.string.provider_phone, R.string.model_on_phone, R.drawable.model_device,
                R.drawable.model_next).apply {
                setOnClickListener { configure(ModelProvider.PHONE, null) }
            }, 12)
            fun group(name: Int, detail: Int, icon: Int, id: Int, vararg providers: ModelProvider) {
                val heading = option(name, detail, icon, R.drawable.model_expand, id)
                val choices = column().apply {
                    visibility = View.GONE
                    for (provider in providers) {
                        line(button(provider.title).apply {
                            if (provider == ModelProvider.CUSTOM) this.id = R.id.model_custom
                            if (provider == ModelProvider.PAIRED) this.id = R.id.model_paired
                            gravity = Gravity.START or Gravity.CENTER_VERTICAL
                            setPadding(dp(if (compact) 44 else 54), dp(10), dp(16), dp(10))
                            setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.model_next, 0)
                            setOnClickListener { configure(provider, null) }
                        }, 4)
                    }
                }
                heading.stateDescription = getString(R.string.model_collapsed)
                heading.setOnClickListener {
                    val expand = choices.isGone
                    choices.isGone = !expand
                    heading.stateDescription = getString(if (expand) R.string.model_expanded else R.string.model_collapsed)
                    val arrow = if (expand) R.drawable.model_collapse else R.drawable.model_expand
                    heading.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, arrow, 0)
                    if (expand) choices.doOnLayout {
                        val bottom = it.rootWindowInsets.getInsets(WindowInsets.Type.systemBars()).bottom
                        it.requestRectangleOnScreen(Rect(0, -heading.height, it.width, it.height + bottom + dp(12)))
                    }
                }
                line(heading)
                line(choices, 0)
            }
            group(R.string.model_key_choice, R.string.model_key_options, R.drawable.model_key, R.id.model_keys,
                ModelProvider.OPENAI, ModelProvider.ANTHROPIC, ModelProvider.GEMINI, ModelProvider.OPENROUTER,
                ModelProvider.DEEPSEEK)
            group(R.string.model_server, R.string.model_server_hint, R.drawable.model_server, R.id.model_servers,
                ModelProvider.OLLAMA, ModelProvider.LM_STUDIO, ModelProvider.PAIRED, ModelProvider.CUSTOM)
            line(label(R.string.model_disclosure, 14).apply { gravity = Gravity.CENTER }, 20)
        })
    }

    private fun configure(provider: ModelProvider, previous: PlannerConfig?, previousRates: TokenRates? = null) {
        leavePhonePage()
        with(ControlViews(this)) {
            val change = button(R.string.model_change, R.id.model_provider).apply {
                setOnClickListener { providers() }
            }
            val forget = forgetButton()
            if (provider == ModelProvider.PHONE) {
                val status = label(R.string.phone_checking).apply {
                    id = R.id.model_status
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                }
                val use = button(R.string.model_use, R.id.model_apply, mint).apply {
                    visibility = View.GONE
                    setOnClickListener {
                        ModelSession.current = ModelSession(PlannerConfig.phone(), null)
                        rememberModel(PlannerConfig.phone(), null)
                        finish()
                    }
                }
                val download = button(R.string.phone_download, R.id.model_download, mint).apply {
                    visibility = View.GONE
                }
                fun show(setup: PhoneSetup, failed: Boolean = false) {
                    if (isDestroyed || findViewById<View>(R.id.model_status) !== status) return
                    status.setText(when (setup) {
                        PhoneSetup.READY -> R.string.phone_ready
                        PhoneSetup.DOWNLOAD -> if (failed) R.string.phone_download_failed else R.string.phone_downloadable
                        PhoneSetup.DOWNLOADING -> R.string.phone_downloading
                        PhoneSetup.UNAVAILABLE -> R.string.phone_unavailable
                    })
                    use.isVisible = setup == PhoneSetup.READY
                    download.isVisible = setup == PhoneSetup.DOWNLOAD
                }
                fun watch() {
                    stopPhoneWatch()
                    val watch = PhoneSetupWatch(
                        check = ::phoneModelSetup,
                        download = PhoneDownload.shared,
                        later = { delay, task -> main.postDelayed({ checkPhone(task) }, phoneToken, delay) },
                        shown = { setup, failed -> runOnUiThread { show(setup, failed) } },
                    )
                    phoneWatch = watch
                    checkPhone(watch::refresh)
                }
                download.setOnClickListener {
                    download.isVisible = false
                    status.setText(R.string.phone_downloading)
                    PhoneDownload.shared.start()
                    watch()
                }
                setContentView(page {
                    header(provider.title) { finish() }
                    line(label(R.string.phone_disclosure), 24)
                    line(status, 20)
                    line(use)
                    line(download)
                    line(change)
                    line(forget)
                })
                phonePage = ::watch
                watch()
                return
            }

            val custom = provider == ModelProvider.CUSTOM
            val paired = provider == ModelProvider.PAIRED
            val code = field(R.string.pair_hint, R.id.pair_code).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                typeface = font
                setText(previous?.let(PairingCode::of)?.text().orEmpty())
            }
            val pairStatus = label(size = 14).apply {
                id = R.id.pair_status
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            fun pairing() = PairingCode.read(code.text.toString())
            fun showPairing() {
                val result = pairing()
                pairStatus.setTextColor(if (result is PairingCode.Paired) mint else rose)
                pairStatus.text = when {
                    code.text.isBlank() -> ""
                    result is PairingCode.Paired -> getString(R.string.pair_ready, result.code.host, result.code.port)
                    result == PairingCode.PublicAddress -> getString(R.string.pair_public)
                    else -> getString(R.string.pair_malformed)
                }
            }
            val url = field(R.string.model_url_hint, R.id.model_url).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                setText(previous?.baseUrl ?: provider.url)
            }
            val name = field(R.string.model_id_hint, R.id.model_id).apply {
                setText(previous?.model.orEmpty())
            }
            val noThinking = check(R.string.model_no_thinking, R.id.model_short).apply {
                isChecked = previous?.noThinking == true
            }
            val key = field(R.string.model_key_hint, R.id.model_token).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                typeface = font
                setText(previous?.token.orEmpty())
            }
            val keyAgain = ModelSession.current == null && previous != null &&
                modelMemory.savedModel()?.resume == ModelResume.KEY
            val keyLost = keyAgain && modelMemory.getBoolean(KEY_LOST, false)
            val keyNote = label(R.string.model_memory, 14)
            val remember = check(R.string.model_key_remember, R.id.model_key_remember).apply {
                isChecked = modelMemory.getBoolean(KEY_REMEMBER, true)
                setOnCheckedChangeListener { _, on ->
                    modelMemory.edit { putBoolean(KEY_REMEMBER, on) }
                    if (!on && keyVault.exists) {
                        keyVault.forget()
                        keyNote.setText(R.string.model_key_forgotten)
                    } else keyNote.setText(R.string.model_memory)
                }
            }
            fun price(hint: Int, id: Int, default: BigDecimal?) = field(hint, id).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setText(default?.toPlainString().orEmpty())
            }
            val input = price(R.string.model_in, R.id.model_input_rate, previousRates?.input)
            val output = price(R.string.model_out, R.id.model_output_rate, previousRates?.output)
            val note = label(size = 14).apply {
                id = R.id.model_quote
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            fun rates() = TokenRates.parse(input.text.toString(), output.text.toString())
            fun blank() = input.text.isBlank() && output.text.isBlank()
            fun preview() {
                val rates = rates()
                note.text = when {
                    blank() -> getString(R.string.model_unknown)
                    rates == null -> getString(R.string.model_bad_rates)
                    else -> rates.estimate(this@ModelSettings)
                }
            }
            fun configuration() = if (paired) {
                val model = name.text.toString().trim()
                (pairing() as? PairingCode.Paired)?.code?.config(model, noThinking.isChecked)
                    ?: PlannerConfig("", model, provider = provider)
            } else PlannerConfig(url.text.toString().trim(), name.text.toString().trim(),
                key.text.toString(), noThinking.isChecked, provider)
            val liveHint = if (custom || provider == ModelProvider.OPENAI) label(size = 14) else null
            fun updateLiveHint() {
                if (liveHint == null) return
                val realtime = provider.isRealtime(name.text.toString().trim())
                noThinking.isGone = realtime
                liveHint.setText(when {
                    provider == ModelProvider.OPENAI && intent.action == LiveSettings.CHOOSE_PLANNER ->
                        R.string.live_planner_hint
                    realtime -> R.string.model_live_ready
                    custom -> R.string.model_live_server
                    else -> R.string.model_live_key
                })
            }
            fun validServer(config: PlannerConfig): Boolean {
                if (paired && (config.modelsEndpoint == null || code.text.hasAmbiguousFormatting())) {
                    showPairing()
                    if (code.text.isBlank()) pairStatus.setText(R.string.pair_malformed)
                    code.requestFocus()
                    return false
                }
                if (provider.requiresKey && config.token.isEmpty()) {
                    key.error = getString(R.string.model_key_required)
                    key.requestFocus()
                    return false
                }
                if (config.modelsEndpoint == null || url.text.hasAmbiguousFormatting() || key.text.hasAmbiguousFormatting()) {
                    note.setText(R.string.model_bad_config)
                    return false
                }
                return true
            }
            val list = button(R.string.model_list, R.id.model_list).apply {
                setOnClickListener {
                    if (lookup != null) {
                        cancelLookup()
                        return@setOnClickListener
                    }
                    val config = configuration()
                    if (!validServer(config)) return@setOnClickListener
                    val client = PlannerClient(config)
                    lookup = client
                    setText(R.string.model_list_stop)
                    worker.execute {
                        val catalog = client.listModels()
                        runOnUiThread {
                            if (lookup !== client) return@runOnUiThread
                            lookup = null
                            setText(R.string.model_list)
                            if (catalog.models.isEmpty()) {
                                val field = if (catalog.error == PlannerError.KEY && key.isAttachedToWindow) key else name
                                val expired = paired && catalog.error == PlannerError.KEY
                                field.error = getString(if (expired) R.string.pair_expired
                                    else catalog.error?.messageId() ?: R.string.model_list_failed)
                                field.requestFocus()
                            } else showModels(catalog.models) {
                                name.setText(it.id)
                                name.error = null
                            }
                        }
                    }
                }
            }
            fun resetModelOptions() {
                cancelLookup()
                noThinking.isChecked = false
                input.text.clear()
                output.text.clear()
                preview()
            }
            url.onEdit {
                key.text.clear()
                resetModelOptions()
            }
            key.onEdit { cancelLookup() }
            code.onEdit {
                resetModelOptions()
                showPairing()
            }
            name.onEdit {
                resetModelOptions()
                updateLiveHint()
            }
            input.onEdit(::preview)
            output.onEdit(::preview)
            preview()
            updateLiveHint()
            showPairing()
            val apply = button(R.string.model_use, R.id.model_apply, primaryText).apply {
                setOnClickListener {
                    val config = configuration()
                    if (!validServer(config)) return@setOnClickListener
                    val rates = rates()
                    if (!provider.acceptsPlanner(config.model)) {
                        name.error = getString(R.string.live_planner_hint)
                        name.requestFocus()
                    } else if (!config.isValid || name.text.hasAmbiguousFormatting()) {
                        name.error = getString(R.string.model_bad_id)
                        name.requestFocus()
                    } else if (provider == ModelProvider.OPENAI && intent.action == LiveSettings.CHOOSE_PLANNER &&
                        !config.supportsLiveVideo) {
                        name.error = getString(R.string.live_planner_hint)
                        name.requestFocus()
                    } else if (!blank() && rates == null) {
                        note.setText(R.string.model_bad_rates)
                    } else {
                        ModelSession.current = ModelSession(config, rates)
                        if (!rememberModel(config, rates, remember.isChecked)) {
                            Toast.makeText(applicationContext, R.string.model_key_not_saved, Toast.LENGTH_LONG).show()
                        }
                        key.text.clear()
                        code.text.clear()
                        finish()
                    }
                }
            }
            val options = column().apply {
                visibility = View.GONE
                line(title(R.string.model_rates, 16), 12)
                line(label(R.string.model_rate_hint, 14))
                row(input, output, stack = compact)
                if (!provider.requiresKey) line(noThinking, 2)
            }
            val more = button(R.string.pip_options, R.id.model_options).apply {
                stateDescription = getString(R.string.model_collapsed)
                setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.model_expand, 0)
                setOnClickListener {
                    val expand = options.isGone
                    options.isGone = !expand
                    stateDescription = getString(if (expand) R.string.model_expanded else R.string.model_collapsed)
                    val arrow = if (expand) R.drawable.model_collapse else R.drawable.model_expand
                    setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, arrow, 0)
                    if (expand) options.doOnLayout {
                        val bottom = it.rootWindowInsets.getInsets(WindowInsets.Type.systemBars()).bottom
                        it.requestRectangleOnScreen(Rect(0, -height, it.width, it.height + bottom + dp(12)))
                    }
                }
            }
            setContentView(page {
                header(provider.title) { finish() }
                if (custom) {
                    section(R.string.model_address)
                    line(url)
                    line(label(R.string.model_url_local, 14))
                } else if (paired) {
                    line(label(R.string.pair_intro), 16)
                    section(R.string.pair_code)
                    line(code)
                    line(pairStatus, 6)
                    line(button(R.string.pair_scan, R.id.pair_scan).apply {
                        setOnClickListener {
                            scanPairing(code) {
                                pairStatus.setTextColor(rose)
                                pairStatus.setText(it)
                            }
                        }
                    })
                    line(label(R.string.pair_memory, 14))
                } else {
                    line(label(size = 14).apply { text = provider.url }, 16)
                }
                if (provider.requiresKey || custom) {
                    section(if (custom) R.string.model_key else R.string.model_with_key)
                    if (keyLost) line(label(R.string.model_key_lost, 15, rose), 8)
                    else if (keyAgain) line(label(R.string.model_key_again, 15, mint), 8)
                    line(key)
                    line(remember, 2)
                    line(keyNote, 2)
                }
                section(R.string.model_identifier)
                line(name)
                liveHint?.let { line(it, 6) }
                line(list)
                line(note, 12)
                line(apply, 16)
                row(change, more, stack = compact)
                line(options, 0)
                line(forget)
            })
            if (keyAgain) key.requestFocus()
        }
    }

    // Google Play services scans without the camera permission and returns only the text.
    private fun scanPairing(code: EditText, problem: (Int) -> Unit) {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        val scanner = GmsBarcodeScanning.getClient(this, options)
        ModuleInstall.getClient(this).installModules(ModuleInstallRequest.newBuilder().addApi(scanner).build())
            .addOnSuccessListener { response ->
                if (isDestroyed) return@addOnSuccessListener
                if (!response.areModulesAlreadyInstalled()) return@addOnSuccessListener problem(R.string.pair_scan_downloading)
                scanner.startScan()
                    .addOnSuccessListener { if (!isDestroyed) code.setText(it.rawValue.orEmpty()) }
                    .addOnFailureListener { if (!isDestroyed) problem(R.string.pair_scan_failed) }
            }
            .addOnFailureListener { if (!isDestroyed) problem(R.string.pair_scan_failed) }
    }

    private fun showModels(
        models: List<ListedModel>, onDismiss: () -> Unit = {}, select: (ListedModel) -> Unit
    ) = with(ControlViews(this)) {
        val filter = field(R.string.model_filter, R.id.model_filter)
        val adapter = ArrayAdapter(this@ModelSettings, android.R.layout.simple_list_item_1, models.toMutableList())
        val list = ListView(this@ModelSettings).apply {
            this.adapter = adapter
            filterTouchesWhenObscured = true
            setOnItemClickListener { _, _, position, _ ->
                adapter.getItem(position)?.let(select)
                picker?.dismiss()
            }
        }
        filter.onEdit {
            adapter.clear()
            adapter.addAll(models.filter { it.name.contains(filter.text, true) || it.id.contains(filter.text, true) })
        }
        val empty = label(R.string.model_no_match).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(20))
        }
        val content = column().apply {
            setPadding(dp(20), dp(22), dp(20), 0)
            line(title(R.string.model_title, 23), 0)
            line(filter, 16)
            line(empty)
            line(list)
            list.emptyView = empty
        }
        picker = AlertDialog.Builder(this@ModelSettings)
            .setView(content)
            .setNegativeButton(android.R.string.cancel, null)
            .create().apply {
                window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                window?.setBackgroundDrawable(shape(ink, 22))
                setOnDismissListener {
                    picker = null
                    onDismiss()
                }
                show()
            }
    }

    private fun cancelLogin() {
        if (login == null) return
        login = null
        listener?.close()
        listener = null
        stopService(loginService)
    }

    private fun loginFailed(message: Int) {
        cancelLogin()
        providers(message)
    }

    private fun signIn(provider: ModelProvider, newAccount: Boolean = false): Unit = with(ControlViews(this)) {
        val attempt = ProviderLogin(provider, this@ModelSettings, newAccount)
        login = attempt
        setContentView(page {
            header(provider.title) {
                cancelLogin()
                providers()
            }
            line(label(R.string.sign_in_waiting), 24)
            line(button(android.R.string.cancel, R.id.login_cancel).apply {
                setOnClickListener {
                    cancelLogin()
                    providers()
                }
            })
        })
        worker.execute {
            try {
                val account = BrowserSignIn(provider).use { browser ->
                    val uri = attempt.authorize(browser.callback)
                    runOnUiThread {
                        if (login !== attempt || !resumed) {
                            browser.close()
                            return@runOnUiThread
                        }
                        listener = browser
                        try {
                            startForegroundService(loginService)
                            startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
                        } catch (_: RuntimeException) {
                            loginFailed(R.string.sign_in_failed)
                        }
                    }
                    val result = browser.await(attempt.state, getString(R.string.sign_in_return))
                    browser.close()
                    if (result == null || listener !== browser) null else attempt.exchange(browser.callback, result)
                }
                runOnUiThread {
                    if (login !== attempt) return@runOnUiThread
                    cancelLogin()
                    if (account == null) return@runOnUiThread loginFailed(R.string.sign_in_denied)
                    attempt.rememberRegistration()
                    connected(account, null)
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (login === attempt) loginFailed(when (error) {
                        is PlanPermissionMissing -> R.string.sign_in_scope
                        is ProviderFailure -> error.reason.messageId()
                        is java.net.SocketTimeoutException -> R.string.sign_in_timeout
                        else -> R.string.sign_in_failed
                    })
                }
            }
        }
    }

    private fun connected(account: ProviderAccount, currentModel: String?): Unit = with(ControlViews(this)) {
        val provider = account.provider
        val chat = provider == ModelProvider.CHATGPT
        val ready = currentModel ?: getString(R.string.sign_in_ready)
        val status = label(size = 16, color = mint).apply {
            id = R.id.model_status
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            text = ready
        }
        fun config(id: String, effort: String? = null) =
            PlannerConfig(provider.url, id, provider = provider, account = account, effort = effort)
        val reconnect = button(if (chat) R.string.sign_in_chatgpt else R.string.sign_in_openrouter).apply {
            id = if (chat) R.id.login_chatgpt else R.id.login_openrouter
            isGone = true
            setOnClickListener {
                cancelLookup()
                signIn(provider)
            }
        }
        val list = button(R.string.model_list, R.id.model_list, mint).apply {
            setOnClickListener {
                if (lookup != null) {
                    cancelLookup()
                    return@setOnClickListener
                }
                // Keep the authenticated catalog connection for the first turn on this account.
                val transport = ModelTransport()
                val request = PlannerClient(config(""), transport)
                lookup = request
                setText(R.string.model_list_stop)
                worker.execute {
                    val catalog = request.listModels()
                    runOnUiThread {
                        if (lookup !== request) return@runOnUiThread transport.close()
                        cancelLookup()
                        reconnect.isGone = catalog.error != PlannerError.SIGN_IN
                        if (catalog.models.isEmpty()) {
                            transport.close()
                            status.setTextColor(rose)
                            status.setText(catalog.error?.messageId() ?: R.string.sign_in_no_models)
                            return@runOnUiThread
                        }
                        status.setTextColor(mint)
                        status.text = ready
                        var pending: ModelTransport? = transport
                        val remembered = modelMemory.savedModel()
                            ?.takeIf { it.provider == provider && it.resume == ModelResume.SIGN_IN }
                        val models = catalog.models.sortedByDescending {
                            when {
                                remembered == null || it.id != remembered.model -> 0
                                it.effort == remembered.effort -> 2
                                else -> 1
                            }
                        }
                        showModels(models, onDismiss = { pending?.close() }) { selected ->
                            val connection = pending ?: return@showModels
                            pending = null
                            val chosen = config(selected.id, selected.effort)
                            ModelSession.current = ModelSession(chosen, null, connection)
                            rememberModel(chosen, null)
                            finish()
                        }
                    }
                }
            }
        }
        setContentView(page {
            header(provider.title) { finish() }
            line(label(if (chat) R.string.chatgpt_usage else R.string.openrouter_usage), 24)
            line(status, 18)
            line(reconnect)
            line(list)
            line(button(R.string.sign_in_manage).apply {
                setOnClickListener {
                    val url = if (chat) "https://chatgpt.com/settings/usage" else "https://openrouter.ai/settings/keys"
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
                    } catch (_: android.content.ActivityNotFoundException) {
                        status.text = url
                    }
                }
            })
            line(button(R.string.model_change, R.id.model_provider).apply {
                setOnClickListener { providers() }
            })
            line(button(R.string.sign_in_out, R.id.model_reset, rose).apply {
                setOnClickListener {
                    cancelLookup()
                    if (ModelSession.current?.config?.account === account) {
                        agentScreenAccess = false
                        ModelSession.current = null
                    }
                    modelMemory.savedModel()?.takeIf { it.provider == provider && it.resume == ModelResume.SIGN_IN }
                        ?.let { forgetRememberedModel() }
                    worker.execute {
                        val message = try {
                            account.signOut()
                            if (chat) R.string.sign_in_signed_out else R.string.openrouter_signed_out
                        } catch (_: Exception) {
                            R.string.sign_in_revoke_failed
                        }
                        runOnUiThread { Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show() }
                    }
                    providers()
                }
            })
        })
        if (currentModel == null) {
            val prefs = getSharedPreferences("model_registration", MODE_PRIVATE)
            onReturn = {
                if (chat && !prefs.getBoolean("welcomed", false)) {
                    prefs.edit { putBoolean("welcomed", true) }
                    AlertDialog.Builder(this@ModelSettings).setTitle(R.string.provider_chatgpt)
                        .setMessage(R.string.chatgpt_welcome)
                        .setPositiveButton(android.R.string.ok) { _, _ -> list.performClick() }.show()
                } else list.performClick()
            }
            if (resumed) returned()
        }
    }

    private fun returned() {
        val action = onReturn
        onReturn = null
        action?.invoke()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        returned()
        if (phoneWatch == null && findViewById<View>(R.id.model_status) != null) phonePage?.invoke()
    }

    private fun checkPhone(task: () -> Unit) {
        if (isDestroyed || isFinishing) return
        try {
            worker.execute(task)
        } catch (_: RejectedExecutionException) {
        }
    }

    private fun stopPhoneWatch() {
        phoneWatch?.stop()
        phoneWatch = null
        main.removeCallbacksAndMessages(phoneToken)
    }

    private fun leavePhonePage() {
        stopPhoneWatch()
        phonePage = null
    }

    private fun cancelLookup() {
        lookup?.cancel()
        lookup = null
        findViewById<Button>(R.id.model_list)?.setText(R.string.model_list)
    }

    override fun onPause() {
        resumed = false
        stopPhoneWatch()
        cancelLookup()
        picker?.dismiss()
        super.onPause()
    }

    override fun onDestroy() {
        leavePhonePage()
        cancelLogin()
        worker.shutdown()
        super.onDestroy()
    }
}
