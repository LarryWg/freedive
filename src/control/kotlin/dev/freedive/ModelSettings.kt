package dev.freedive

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
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.view.doOnLayout
import androidx.core.view.isGone
import androidx.core.view.isVisible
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
    @Volatile var access = if (config.phone && config.isValid) ScreenAccess.CONTROLS else ScreenAccess.GOAL
        set(value) {
            if (field != value) {
                PipLibrary.revoke()
                recognizeText = false
                LiveCallService.revoke(this)
                ControlService.connected?.revokeSession(this)
            }
            field = value
        }
    @Volatile var recognizeText = false
        set(value) {
            val enabled = value && current === this && access == ScreenAccess.IMAGES && config.supportsVision
            if (field != enabled) ControlService.connected?.revokeSession(this)
            field = enabled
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

    fun geminiLiveCreateRequest(): okhttp3.Call {
        check(current === this && access != ScreenAccess.GOAL)
        return transport.call(GeminiLive.create(config), ModelProvider.GEMINI)
    }

    fun geminiLiveOfferRequest(id: String, offer: String): okhttp3.Call {
        check(current === this && access != ScreenAccess.GOAL)
        return transport.call(GeminiLive.offer(config, id, offer), ModelProvider.GEMINI)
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
                PipLibrary.revoke()
                field = value
                if (previous != null) {
                    LiveCallService.revoke(previous)
                    ControlService.connected?.revokeSession(previous)
                }
                previous?.earlyPlanning = false
                previous?.recognizeText = false
                previous?.cancelRealtime()
                previous?.transport?.close()
            }
    }

    fun recipient(context: Context): String {
        if (config.provider == ModelProvider.CUSTOM) config.endpoint?.authority?.let { return it }
        return context.getString(config.provider.title)
    }

    fun description(context: Context) = when {
        config.phone -> context.getString(R.string.provider_phone)
        config.account != null -> context.getString(config.provider.title) + " · " + config.model
        else -> context.getString(R.string.control_model_ready, config.model, recipient(context))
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
    PlannerError.EXPIRED_IMAGE -> R.string.agent_focus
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
}

internal fun EditText.onEdit(changed: () -> Unit) {
    addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) = changed()
    })
}

class ModelSettings : PipSettingsPage() {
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
        val previous = ModelSession.current
        val liveProvider = when (intent.action) {
            LiveSettings.CHOOSE_PLANNER -> ModelProvider.OPENAI
            LiveSettings.CHOOSE_GEMINI -> ModelProvider.GEMINI
            else -> null
        }
        if (liveProvider != null) return configure(liveProvider, previous?.takeIf { it.config.provider == liveProvider })
        val account = previous?.config?.account
        if (account != null) connected(account, previous.config.model)
        else if (previous == null) providers() else configure(previous.config.provider, previous)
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
                ModelProvider.OLLAMA, ModelProvider.LM_STUDIO, ModelProvider.CUSTOM)
            line(label(R.string.model_disclosure, 14).apply { gravity = Gravity.CENTER }, 20)
        })
    }

    private fun configure(provider: ModelProvider, previous: ModelSession?) {
        leavePhonePage()
        with(ControlViews(this)) {
            val change = button(R.string.model_change, R.id.model_provider).apply {
                setOnClickListener { providers() }
            }
            val forget = button(R.string.model_forget, R.id.model_reset).apply {
                setTextColor(rose)
                background = ripple(ink)
                visibility = if (ModelSession.current == null) View.GONE else View.VISIBLE
                setOnClickListener {
                    agentScreenAccess = false
                    ModelSession.current = null
                    finish()
                }
            }
            if (provider == ModelProvider.PHONE) {
                val status = label(R.string.phone_checking).apply {
                    id = R.id.model_status
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                }
                val use = button(R.string.model_use, R.id.model_apply, mint).apply {
                    visibility = View.GONE
                    setOnClickListener {
                        ModelSession.current = ModelSession(PlannerConfig.phone(), null)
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
            val livePlanner = provider == ModelProvider.OPENAI && intent.action == LiveSettings.CHOOSE_PLANNER
            val initial = previous?.takeUnless { livePlanner && it.config.isRealtime }
            val url = field(R.string.model_url_hint, R.id.model_url).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                setText(previous?.config?.baseUrl ?: provider.url)
            }
            val name = field(R.string.model_id_hint, R.id.model_id).apply {
                setText(initial?.config?.model.orEmpty())
            }
            val noThinking = check(R.string.model_no_thinking, R.id.model_short).apply {
                isChecked = initial?.config?.noThinking == true
            }
            val key = field(R.string.model_key_hint, R.id.model_token).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                typeface = font
                setText(previous?.config?.token.orEmpty())
            }
            fun price(hint: Int, id: Int, default: BigDecimal?) = field(hint, id).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setText(default?.toPlainString().orEmpty())
            }
            val input = price(R.string.model_in, R.id.model_input_rate, initial?.rates?.input)
            val output = price(R.string.model_out, R.id.model_output_rate, initial?.rates?.output)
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
            var catalogImages = initial?.config?.catalogImages ?: ImageSupport.UNKNOWN
            val advice = label(size = 14, color = mint).apply { id = R.id.model_advice }
            fun updateAdvice() {
                val model = name.text.toString().trim()
                advice.isVisible = model.validModelId() && provider.acceptsPlanner(model, allowRealtime = !livePlanner)
                if (advice.isVisible) advice.text = modelHint(provider, model, catalogImages)
            }
            fun configuration() = PlannerConfig(url.text.toString().trim(), name.text.toString().trim(),
                key.text.toString(), noThinking.isChecked, provider, catalogImages = catalogImages)
            val geminiLive = provider == ModelProvider.GEMINI && intent.action == LiveSettings.CHOOSE_GEMINI
            val liveHint = if (custom || provider == ModelProvider.OPENAI || geminiLive) label(size = 14) else null
            fun updateLiveHint() {
                if (liveHint == null) return
                val realtime = provider.isRealtime(name.text.toString().trim())
                noThinking.isGone = realtime
                liveHint.setText(when {
                    geminiLive -> R.string.gemini_planner_hint
                    livePlanner -> R.string.live_planner_hint
                    realtime -> R.string.model_live_ready
                    custom -> R.string.model_live_server
                    else -> R.string.model_live_key
                })
            }
            fun validServer(config: PlannerConfig): Boolean {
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
                        val choices = if (livePlanner) catalog.models.filter {
                            provider.acceptsPlanner(it.id, allowRealtime = false)
                        } else catalog.models
                        runOnUiThread {
                            if (lookup !== client) return@runOnUiThread
                            lookup = null
                            setText(R.string.model_list)
                            if (choices.isEmpty()) {
                                val field = if (catalog.error == PlannerError.KEY && key.isAttachedToWindow) key else name
                                val hint = if (livePlanner) R.string.live_planner_hint else R.string.model_list_failed
                                field.error = getString(catalog.error?.messageId() ?: hint)
                                field.requestFocus()
                            } else showModels(provider, choices) {
                                name.setText(it.id)
                                catalogImages = it.images
                                updateAdvice()
                                name.error = null
                            }
                        }
                    }
                }
            }
            fun resetModelOptions() {
                cancelLookup()
                catalogImages = ImageSupport.UNKNOWN
                updateAdvice()
                noThinking.isChecked = false
                input.text.clear()
                output.text.clear()
                preview()
            }
            url.onEdit {
                key.text.clear()
                resetModelOptions()
            }
            key.onEdit {
                cancelLookup()
                catalogImages = ImageSupport.UNKNOWN
                updateAdvice()
            }
            name.onEdit {
                resetModelOptions()
                updateLiveHint()
            }
            input.onEdit(::preview)
            output.onEdit(::preview)
            preview()
            updateLiveHint()
            updateAdvice()
            val apply = button(R.string.model_use, R.id.model_apply, primaryText).apply {
                setOnClickListener {
                    val config = configuration()
                    if (!validServer(config)) return@setOnClickListener
                    val rates = rates()
                    if (!provider.acceptsPlanner(config.model, allowRealtime = !livePlanner)) {
                        name.error = getString(if (provider == ModelProvider.GEMINI) R.string.gemini_planner_hint
                            else R.string.live_planner_hint)
                        name.requestFocus()
                    } else if (!config.isValid || name.text.hasAmbiguousFormatting()) {
                        name.error = getString(R.string.model_bad_id)
                        name.requestFocus()
                    } else if (!blank() && rates == null) {
                        note.setText(R.string.model_bad_rates)
                    } else {
                        ModelSession.current = ModelSession(config, rates)
                        key.text.clear()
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
                } else {
                    line(label(size = 14).apply { text = provider.url }, 16)
                }
                if (provider.requiresKey || custom) {
                    section(if (custom) R.string.model_key else R.string.model_with_key)
                    line(key)
                    line(label(R.string.model_memory, 14))
                }
                section(R.string.model_identifier)
                line(name)
                line(advice, 6)
                liveHint?.let { line(it, 6) }
                line(list)
                line(note, 12)
                line(apply, 16)
                row(change, more, stack = compact)
                line(options, 0)
                line(forget)
            })
        }
    }

    private fun showModels(
        provider: ModelProvider, models: List<ListedModel>, onDismiss: () -> Unit = {}, select: (ListedModel) -> Unit
    ) = with(ControlViews(this)) {
        val filter = field(R.string.model_filter, R.id.model_filter)
        val adapter = object : ArrayAdapter<ListedModel>(
            this@ModelSettings, android.R.layout.simple_list_item_2, android.R.id.text1, models.toMutableList()
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = super.getView(position, convertView, parent)
                val model = requireNotNull(getItem(position))
                row.findViewById<TextView>(android.R.id.text1).apply {
                    typeface = strong
                    setTextColor(primaryText)
                }
                row.findViewById<TextView>(android.R.id.text2).apply {
                    typeface = font
                    setTextColor(muted)
                    text = modelHint(provider, model.id, model.images)
                }
                return row
            }
        }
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
        fun config(model: ListedModel? = null) =
            PlannerConfig(provider.url, model?.id.orEmpty(), provider = provider, account = account,
                effort = model?.effort, catalogImages = model?.images ?: ImageSupport.UNKNOWN)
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
                val request = PlannerClient(config(), transport)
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
                        showModels(provider, catalog.models, onDismiss = { pending?.close() }) { selected ->
                            val connection = pending ?: return@showModels
                            pending = null
                            ModelSession.current = ModelSession(config(selected), null, connection)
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
