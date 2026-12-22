package dev.freedive

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asExecutor
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

internal const val PLANNER_MAX_TOKENS = 512
internal const val AGENT_MAX_TOKENS = 1024
internal const val DRAW_MAX_TOKENS = 4096
internal const val PHONE_DRAW_MAX_TOKENS = 1536
internal fun outputBudget(turn: AgentTurn?, phone: Boolean = false): Int = when {
    turn == null -> PLANNER_MAX_TOKENS
    turn.standalone -> AGENT_MAX_TOKENS
    phone -> PHONE_DRAW_MAX_TOKENS
    else -> DRAW_MAX_TOKENS
}

// A model on this phone or computer can be slow to start. Elsewhere only a turn that can draw,
// or a reply that starts drawing, gets the long budget.
internal fun replyBudget(turn: AgentTurn?, local: Boolean = false): Int = when {
    turn == null || turn.standalone -> TIMEOUT_MS
    local || turn.screen == null || turn.screen.items.any { it.canvas } -> DRAW_TIMEOUT_MS
    else -> TIMEOUT_MS
}

internal fun startsDrawing(reply: CharSequence) = reply.contains("\"draw\"")

internal const val PLANNER_MAX_LABELS = 40
private const val MAX_CATALOG_BYTES = 4 * 1024 * 1024
private const val MAX_REPLY_BYTES = 64 * 1024
internal const val TIMEOUT_MS = 30_000
internal const val DRAW_TIMEOUT_MS = 120_000

internal enum class ModelProvider(val title: Int, val url: String = "") {
    PHONE(R.string.provider_phone),
    CHATGPT(R.string.provider_chatgpt, "https://api.openai.com/v1"),
    OPENAI(R.string.provider_openai, "https://api.openai.com/v1"),
    ANTHROPIC(R.string.provider_anthropic, "https://api.anthropic.com/v1"),
    GEMINI(R.string.provider_gemini, "https://generativelanguage.googleapis.com/v1beta/openai"),
    OPENROUTER(R.string.provider_openrouter, "https://openrouter.ai/api/v1"),
    DEEPSEEK(R.string.provider_deepseek, "https://api.deepseek.com"),
    OLLAMA(R.string.provider_ollama, "http://127.0.0.1:11434/v1"),
    LM_STUDIO(R.string.provider_lm_studio, "http://127.0.0.1:1234/v1"),
    CUSTOM(R.string.provider_custom)
}

internal val ModelProvider.requiresKey get() = this != ModelProvider.CHATGPT && url.startsWith("https://")

// Keep the bearer token out of generated string representations.
internal class PlannerConfig(
    val baseUrl: String,
    val model: String,
    val token: String = "",
    val noThinking: Boolean = false,
    val provider: ModelProvider = ModelProvider.CUSTOM,
    val account: ProviderAccount? = null,
    val effort: String? = null
) {
    val phone get() = provider == ModelProvider.PHONE
    private val base = validatedBase()
    val modelsEndpoint = base?.let { URL("$it/models") }
    val endpoint = base?.takeIf { model.validModelId() && provider.acceptsPlanner(model) }?.let {
        URL(if (provider == ModelProvider.CHATGPT) "$it/responses" else "$it/chat/completions")
    }
    val isValid get() = if (phone) baseUrl.isEmpty() && token.isEmpty() && account == null && model == PHONE_MODEL else endpoint != null

    private fun validatedBase(): String? {
        if (phone || account != null && (account.provider != provider || token.isNotEmpty())) return null
        if (account == null && (provider == ModelProvider.CHATGPT || provider.requiresKey && token.isBlank())) return null
        if (provider != ModelProvider.CUSTOM && baseUrl != provider.url) return null
        if (token.length > 4096 || !token.all { it in '!'..'~' }) return null
        if (baseUrl.length !in 1..512) return null
        val uri = try {
            URI(baseUrl)
        } catch (_: URISyntaxException) {
            return null
        }
        val host = uri.host ?: return null
        if (uri.scheme != "https" && !(uri.scheme == "http" && host == "127.0.0.1" && token.isEmpty())) return null
        if (uri.port != -1 && uri.port !in 1..65535) return null
        val authority = if (uri.port == -1) host else "$host:${uri.port}"
        if (uri.rawAuthority != authority || uri.rawQuery != null || uri.rawFragment != null) return null
        if (provider == ModelProvider.CUSTOM && !Regex("""(?:/[A-Za-z0-9._~-]+)*/v1/?""").matches(uri.rawPath)) return null
        if (uri.rawPath.split('/').any { it == "." || it == ".." }) return null
        return baseUrl.removeSuffix("/")
    }

    companion object {
        const val PHONE_MODEL = "Gemini Nano"
        fun phone() = PlannerConfig("", PHONE_MODEL, provider = ModelProvider.PHONE)
    }
}

internal fun String.validModelId() = isVisibleValue(200) && trim() == this

// A Live session uses a separate chat model to plan actions.
internal fun ModelProvider.acceptsPlanner(id: String) =
    this != ModelProvider.OPENAI || !id.startsWith("gpt-live", ignoreCase = true)

internal enum class PlannerError {
    INVALID_INPUT, REFUSED, CANCELLED, TIMEOUT, NETWORK, HTTP, INVALID_REPLY, PHONE_UNAVAILABLE,
    SIGN_IN, KEY, LIMIT, TEMPORARY, RESTRICTED, PROVIDER_REFUSED, INPUT_LIMIT, OUTPUT_LIMIT
}
internal class ProviderFailure(val reason: PlannerError) : IllegalStateException()
internal data class ModelCatalog(val models: List<ListedModel> = emptyList(), val error: PlannerError? = null)
internal data class PlannerUsage(val promptTokens: Int, val completionTokens: Int)

internal fun providerError(
    status: Int, code: String?, account: Boolean, budgetReason: String? = null
): PlannerError {
    if (status == 402) return when (budgetReason) {
        "in_flight_budget_exhausted" -> PlannerError.TEMPORARY
        "weight_exceeds_budget" -> PlannerError.INPUT_LIMIT
        else -> PlannerError.LIMIT
    }
    return when (code) {
        "subscription_sharing_usage_limit_exceeded", "rate_limit_exceeded", "insufficient_quota" -> PlannerError.LIMIT
        "subscription_sharing_usage_unavailable", "subscription_sharing_user_unavailable",
        "server_error", "overloaded_error" -> PlannerError.TEMPORARY
        "subscription_sharing_invalid_user", "invalid_grant", "invalid_refresh_token",
        "refresh_token_expired", "refresh_token_invalidated", "refresh_token_reused" -> PlannerError.SIGN_IN
        "subscription_sharing_user_not_eligible", "subscription_sharing_route_not_supported",
        "subscription_sharing_unsupported_capability", "chatpass_v2_scope_not_authorized",
        "chatpass_v2_invalid_authorization_context" -> PlannerError.RESTRICTED
        "context_length_exceeded", "input_too_long", "prompt_too_long" -> PlannerError.INPUT_LIMIT
        "max_output_tokens", "length" -> PlannerError.OUTPUT_LIMIT
        "content_filter", "content_policy_violation" -> PlannerError.PROVIDER_REFUSED
        else -> when (status) {
            401 -> if (account) PlannerError.SIGN_IN else PlannerError.KEY
            403 -> PlannerError.RESTRICTED
            408, 504 -> PlannerError.TIMEOUT
            413 -> PlannerError.INPUT_LIMIT
            429 -> PlannerError.LIMIT
            500, 502, 503, 529 -> PlannerError.TEMPORARY
            else -> PlannerError.HTTP
        }
    }
}

// Errors are diagnostic data. Only stable codes may influence the recovery message.
internal fun HttpURLConnection.providerError(account: Boolean): PlannerError {
    val status = responseCode
    return providerError(status, errorStream, account)
}

private fun providerError(status: Int, stream: InputStream?, account: Boolean): PlannerError {
    val json = try {
        stream?.use {
            stream.boundedBytes(16 * 1024)?.let { checkedObject(it.decodeToString(throwOnInvalidSequence = true)) }
        }
    } catch (_: Exception) {
        null
    }
    val error = json?.optJSONObject("error")
    val code = error?.optString("code") ?: json?.opt("error") as? String
    return providerError(status, code, account, error?.optJSONObject("metadata")?.optString("reason"))
}

internal fun InputStream.boundedBytes(limit: Int, cancelled: () -> Boolean = { false }): ByteArray? {
    val buffer = ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    while (!cancelled()) {
        val count = read(chunk)
        if (count == -1) return buffer.toByteArray()
        if (buffer.size() + count > limit) return null
        buffer.write(chunk, 0, count)
    }
    return null
}

internal class PlannerResult(
    val steps: List<ControlStep> = emptyList(),
    val usage: PlannerUsage? = null,
    val error: PlannerError? = null,
    val action: AgentAction? = null
)

internal fun String.isVisibleValue(limit: Int): Boolean {
    if (length !in 1..limit || isBlank()) return false
    return codePoints().noneMatch { cp ->
        Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT.toInt() ||
            Character.getType(cp) == Character.SURROGATE.toInt() || cp == 0x2028 || cp == 0x2029
    }
}

internal fun plannerInputError(goal: String, labels: List<String>): PlannerError? {
    if (!goal.isVisibleValue(MAX_GOAL) || labels.size > PLANNER_MAX_LABELS) return PlannerError.INVALID_INPUT
    val unique = sortedSetOf(String.CASE_INSENSITIVE_ORDER)
    if (labels.any { !it.isVisibleValue(MAX_LABEL) || it.trim() != it || !unique.add(it) }) {
        return PlannerError.INVALID_INPUT
    }
    val request = ParsedRequest(goal)
    if (request.command == Command.Stop) return PlannerError.INVALID_INPUT
    if (labels.any { controlLabel(it) == null } || !request.canShare(labels)) return PlannerError.REFUSED
    return null
}

internal fun validPlannerInput(goal: String, labels: List<String>) = plannerInputError(goal, labels) == null

internal fun plannerStep(
    fields: Map<String, String>, goal: String, labels: List<String>, later: ControlStep? = null
): ControlStep? {
    // A future screen can only add a target the user already named at this step.
    fun label(name: String) = fields[name]?.takeIf { candidate ->
        candidate in labels || when (later) {
            is ControlStep.Tap -> name == "tap" && !later.hold && candidate == later.label
            is ControlStep.Type -> name == "type" && candidate == later.label
            else -> false
        }
    }
    if (fields.size == 2) {
        fields["search"]?.let { site ->
            val target = SearchSite.entries.find { it.name == site } ?: return null
            val query = fields["query"] ?: return null
            if (labels.isNotEmpty()) return null
            return ControlStep.Open(WebSearch(target, query))
        }
        val field = label("type") ?: return null
        val text = fields["text"]?.takeIf { it.isVisibleValue(MAX_ENTRY) } ?: return null
        if (!containsPlannerLiteral(goal, text)) return null
        return ControlStep.Type(field, text)
    }
    if (fields.size != 1) return null
    label("tap")?.let { return ControlStep.Tap(it) }
    label("point")?.let { return ControlStep.Point(it) }
    fields["scroll"]?.let { direction ->
        return ScrollDirection.entries.find { it.name.lowercase() == direction }?.let(ControlStep::Scroll)
    }
    fields["open"]?.let { id ->
        return Destination.entries.find { it.name == id }?.let(ControlStep::Open)
    }
    return null
}

// Each worker owns one request. Stop invalidates the result before closing the socket.
internal class PlannerClient(
    private val config: PlannerConfig,
    private val session: ModelTransport? = null
) {
    private val transport = session ?: ModelTransport()
    private val started = AtomicBoolean()
    private val stopped = AtomicReference<PlannerError?>()
    private val active = AtomicReference<Call?>()
    private val timer = AtomicReference<ScheduledFuture<*>?>()
    private var began = 0L
    @Volatile var retryAfter: Long? = null
        private set
    private val phoneJob = if (config.phone) Job() else null

    fun cancel() {
        if (stopped.compareAndSet(null, PlannerError.CANCELLED)) {
            phoneJob?.cancel()
            active.get()?.let { call -> Dispatchers.IO.asExecutor().execute(call::cancel) }
        }
    }

    private fun claim(): PlannerError? {
        stopped.get()?.let { return it }
        return if (started.compareAndSet(false, true) && config.isValid) null else PlannerError.INVALID_INPUT
    }

    fun plan(goal: String, labels: List<String> = emptyList()): PlannerResult {
        claim()?.let { return PlannerResult(error = it) }
        if (labels.size > PLANNER_MAX_LABELS) return PlannerResult(error = PlannerError.INVALID_INPUT)
        val shared = labels.toList()
        plannerInputError(goal, shared)?.let { return PlannerResult(error = it) }
        return complete(goal, shared, null)
    }

    fun next(turn: AgentTurn, delta: ((String) -> Unit)? = null): PlannerResult {
        claim()?.let { return PlannerResult(error = it) }
        if (!validAgentGoal(turn.goal) || turn.image != null && (!config.supportsVision || turn.screen == null)) {
            return PlannerResult(error = PlannerError.REFUSED)
        }
        return complete(turn.goal, emptyList(), turn, delta)
    }

    private fun complete(
        goal: String, shared: List<String>, turn: AgentTurn?, delta: ((String) -> Unit)? = null
    ): PlannerResult {
        val budget = replyBudget(turn, config.phone || config.endpoint?.protocol == "http")
        val watched = if (turn == null || turn.standalone || budget == DRAW_TIMEOUT_MS) delta else watchForDrawing(delta)
        return execute(budget, { PlannerResult(error = it) }) {
            if (phoneJob != null) phonePlan(transport, phoneJob, goal, shared, turn, delta)
            else request(requireNotNull(config.endpoint), goal, shared, turn, watched)
        }
    }

    private fun watchForDrawing(delta: ((String) -> Unit)?): (String) -> Unit {
        val start = StringBuilder()
        return { part ->
            if (start.length < 64) {
                start.append(part)
                if (startsDrawing(start)) {
                    start.setLength(64)
                    extend(DRAW_TIMEOUT_MS)
                }
            }
            delta?.invoke(part)
        }
    }

    private fun <T> execute(budget: Int, failed: (PlannerError) -> T, work: () -> T): T {
        stopped.get()?.let { return failed(it) }
        if (!transport.begin(this)) return failed(PlannerError.CANCELLED)
        began = System.nanoTime()
        timer.set(deadline(budget))
        val result = try {
            work()
        } catch (_: PlanPermissionMissing) {
            failed(PlannerError.SIGN_IN)
        } catch (failure: ProviderFailure) {
            failed(failure.reason)
        } catch (_: SocketTimeoutException) {
            failed(PlannerError.TIMEOUT)
        } catch (_: IOException) {
            failed(PlannerError.NETWORK)
        } catch (_: org.json.JSONException) {
            failed(PlannerError.INVALID_REPLY)
        } catch (_: RuntimeException) {
            failed(PlannerError.INVALID_REPLY)
        } finally {
            timer.getAndSet(null)?.cancel(false)
            active.set(null)
            transport.end(this)
            if (session == null) transport.close()
        }
        return stopped.get()?.let(failed) ?: result
    }

    @Synchronized private fun extend(ms: Int) {
        val left = ms - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began).toInt()
        val current = timer.get() ?: return
        if (left > 0 && current.cancel(false)) timer.set(deadline(left))
    }

    private fun deadline(ms: Int) = deadlines.schedule({
        if (stopped.compareAndSet(null, PlannerError.TIMEOUT)) {
            phoneJob?.cancel()
            active.get()?.cancel()
        }
    }, ms.toLong(), TimeUnit.MILLISECONDS)

    fun listModels(): ModelCatalog {
        val endpoint = config.modelsEndpoint ?: return ModelCatalog(error = PlannerError.INVALID_INPUT)
        if (!started.compareAndSet(false, true)) return ModelCatalog(error = PlannerError.INVALID_INPUT)
        return execute(TIMEOUT_MS, { ModelCatalog(error = it) }) {
            val request = requestBuilder(endpoint, streaming = false)
            if (config.provider == ModelProvider.ANTHROPIC) request.header("anthropic-version", "2023-06-01")
            fetch(request.build()) { response ->
                val reply = response.bounded(MAX_CATALOG_BYTES)
                val models = if (config.provider == ModelProvider.CHATGPT) chatGptCatalog(reply)
                    else parseModelIds(reply, config.provider).map { ListedModel(it, it) }
                ModelCatalog(models)
            }
        }
    }

    private fun requestBuilder(endpoint: URL, streaming: Boolean): Request.Builder {
        val credential = config.account?.bearer { endpoint, form ->
            val request = Request.Builder().url(endpoint)
                .header("Accept", "application/json")
                .post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                .build()
            fetch(request) { it.bounded(128 * 1024).decodeToString(throwOnInvalidSequence = true) }
        } ?: config.token
        return Request.Builder().url(endpoint)
            .header("Accept", if (streaming) "text/event-stream, application/json" else "application/json")
            .header("Accept-Encoding", "identity")
            .apply { if (credential.isNotEmpty()) header("Authorization", "Bearer $credential") }
    }

    private fun <T> fetch(request: Request, consume: (Response) -> T): T {
        val call = transport.call(request, config.provider)
        active.set(call)
        stopped.get()?.let { throw ProviderFailure(it) }
        return call.execute().use { response ->
            if (response.code != 200) {
                retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.times(1000)
                throw ProviderFailure(providerError(response.code, response.body.byteStream(), config.account != null))
            }
            consume(response)
        }
    }

    private fun Response.bounded(limit: Int): ByteArray {
        if (body.contentLength() > limit) throw ProviderFailure(PlannerError.INVALID_REPLY)
        return body.byteStream().boundedBytes(limit) { stopped.get() != null }
            ?: throw ProviderFailure(PlannerError.INVALID_REPLY)
    }

    private fun request(
        endpoint: URL, goal: String, labels: List<String>, turn: AgentTurn?,
        delta: ((String) -> Unit)?
    ): PlannerResult {
        val body = plannerBody(config.model, goal, labels, config.noThinking, config.provider, turn, config.effort)
        val limit = if (turn?.image != null) 768 else if (turn != null) 64 else 24
        if (body.size > limit * 1024) return PlannerResult(error = PlannerError.INPUT_LIMIT)
        val responses = config.provider == ModelProvider.CHATGPT
        val request = requestBuilder(endpoint, streaming = responses || turn != null)
            .post(body.toRequestBody("application/json".toMediaType())).build()
        val result = fetch(request) { response ->
            when {
                responses -> chatGptReply(response.body.byteStream(), goal, labels, turn != null, delta)
                turn != null && response.body.contentType()?.subtype == "event-stream" ->
                    agentStream(response.body.byteStream(), config.account != null, delta)
                else -> {
                    // Some compatible endpoints always return a single JSON response.
                    val reply = response.bounded(MAX_REPLY_BYTES)
                    parsePlannerReply(reply, reply.size, goal, labels, turn != null, config.account != null)
                }
            }
        }
        return if (turn == null) result.checkedFor(goal, labels) else result
    }

    private companion object {
        val deadlines = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    }
}
