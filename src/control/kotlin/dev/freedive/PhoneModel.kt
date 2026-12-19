package dev.freedive

import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.common.StreamingCallback
import com.google.mlkit.genai.prompt.Candidate
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.concurrent.thread

// Check availability again at use time. Never start a download or switch providers.
private suspend fun <T> withPhoneModel(block: suspend (GenerativeModel) -> T): T? {
    val model = Generation.getClient()
    return try {
        if (model.checkStatus() == FeatureStatus.AVAILABLE) block(model) else null
    } finally {
        model.close()
    }
}

internal enum class PhoneSetup { READY, DOWNLOAD, DOWNLOADING, UNAVAILABLE }

internal fun phoneSetup(status: Int) = when (status) {
    FeatureStatus.AVAILABLE -> PhoneSetup.READY
    FeatureStatus.DOWNLOADABLE -> PhoneSetup.DOWNLOAD
    FeatureStatus.DOWNLOADING -> PhoneSetup.DOWNLOADING
    else -> PhoneSetup.UNAVAILABLE
}

internal fun phoneModelSetup() = try {
    runBlocking {
        withTimeout(5000L) {
            val model = Generation.getClient()
            try {
                phoneSetup(model.checkStatus())
            } finally {
                model.close()
            }
        }
    }
} catch (_: Exception) {
    PhoneSetup.UNAVAILABLE
}

// Start only after the user taps Download. Android may wait for Wi-Fi or charging.
internal fun downloadPhoneModel() = try {
    runBlocking {
        val model = Generation.getClient()
        try {
            val end = model.download().first {
                it is DownloadStatus.DownloadCompleted || it is DownloadStatus.DownloadFailed
            }
            end is DownloadStatus.DownloadCompleted && model.checkStatus() == FeatureStatus.AVAILABLE
        } finally {
            model.close()
        }
    }
} catch (_: Exception) {
    false
}

// The download belongs to the process, not to a page. It holds no Activity or view.
internal class PhoneDownload(
    private val download: () -> Boolean = ::downloadPhoneModel,
    private val start: (() -> Unit) -> Unit = { work -> thread(isDaemon = true, name = "phone-model-download") { work() } },
) {
    @Volatile var running = false
        private set
    @Volatile var failed = false
        private set

    @Synchronized fun start(): Boolean {
        if (running) return false
        running = true
        failed = false
        start {
            failed = !try {
                download()
            } catch (_: Exception) {
                false
            }
            running = false
        }
        return true
    }

    companion object {
        val shared = PhoneDownload()
    }
}

internal const val PHONE_WATCH_MS = 2000L

// Check the status while a page shows it. Never start a download from here.
internal class PhoneSetupWatch(
    private val check: () -> PhoneSetup,
    private val download: PhoneDownload,
    private val later: (Long, () -> Unit) -> Unit,
    shown: (PhoneSetup, Boolean) -> Unit,
) {
    @Volatile private var shown: ((PhoneSetup, Boolean) -> Unit)? = shown

    fun refresh() {
        if (shown == null) return
        val running = download.running
        val checked = check()
        // ML Kit can report DOWNLOADABLE for a short time after the download starts.
        val setup = if (checked == PhoneSetup.DOWNLOAD && running) PhoneSetup.DOWNLOADING else checked
        val failed = setup == PhoneSetup.DOWNLOAD && download.failed
        shown?.invoke(setup, failed) ?: return
        if (setup == PhoneSetup.DOWNLOADING) later(PHONE_WATCH_MS) { refresh() }
    }

    fun stop() {
        shown = null
    }
}

internal fun phoneOutputBudget(limit: Int, inputTokens: Int, turn: AgentTurn?): Int {
    val requested = outputBudget(turn, phone = true)
    val minimum = if (requested == PHONE_DRAW_MAX_TOKENS) PLANNER_MAX_TOKENS else 64
    if (inputTokens < 0 || limit <= inputTokens || limit - inputTokens < minimum) {
        throw ProviderFailure(PlannerError.INPUT_LIMIT)
    }
    return minOf(requested, limit - inputTokens)
}

internal fun phonePlan(
    transport: ModelTransport, job: Job, goal: String, labels: List<String>, turn: AgentTurn?,
    delta: ((String) -> Unit)?
): PlannerResult {
    val messages = turn?.messages(ModelProvider.PHONE) ?: plannerMessages(goal, labels)
    val input = (0 until messages.length()).joinToString("\n") { messages.getJSONObject(it).getString("content") }
    val reply = try {
        runBlocking(job) {
            val model = transport.phone()
            if (model.checkStatus() != FeatureStatus.AVAILABLE) return@runBlocking null
            val prompt = TextPart(input)
            val count = model.countTokens(generateContentRequest(prompt) {}).totalTokens
            val budget = phoneOutputBudget(model.getTokenLimit(), count, turn)
            val request = generateContentRequest(prompt) {
                maxOutputTokens = budget
                enableThinking = false
            }
            if (delta == null) model.generateContent(request)
            else model.generateContent(request, object : StreamingCallback {
                override fun onNewText(additionalText: String) = delta(additionalText)
            })
        }
    } catch (failure: ProviderFailure) {
        return PlannerResult(error = failure.reason)
    } catch (_: CancellationException) {
        return PlannerResult(error = PlannerError.CANCELLED)
    } catch (failure: GenAiException) {
        return PlannerResult(error = when (failure.errorCode) {
            GenAiException.ErrorCode.REQUEST_TOO_LARGE -> PlannerError.INPUT_LIMIT
            GenAiException.ErrorCode.STRUCTURED_OUTPUT_MAX_TOKENS_ERROR -> PlannerError.OUTPUT_LIMIT
            GenAiException.ErrorCode.CANCELLED -> PlannerError.CANCELLED
            GenAiException.ErrorCode.BUSY, GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED,
            GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED -> PlannerError.TEMPORARY
            else -> PlannerError.PHONE_UNAVAILABLE
        })
    } catch (_: Exception) {
        null
    } ?: return PlannerResult(error = PlannerError.PHONE_UNAVAILABLE)
    val candidate = reply.candidates.singleOrNull()
    if (candidate == null || candidate.functionCalls.isNotEmpty()) {
        return PlannerResult(error = PlannerError.INVALID_REPLY)
    }
    return phoneReply(candidate.text, goal, labels, turn != null, candidate.finishReason)
}

internal fun phoneReply(
    text: String, goal: String, labels: List<String>, agent: Boolean = false,
    finishReason: Int? = Candidate.FinishReason.STOP
): PlannerResult {
    if (finishReason == Candidate.FinishReason.MAX_TOKENS) return PlannerResult(error = PlannerError.OUTPUT_LIMIT)
    if (finishReason != Candidate.FinishReason.STOP) return PlannerResult(error = PlannerError.INVALID_REPLY)
    return try {
        if (agent) PlannerResult(action = parseAgentAction(text))
        else PlannerResult(parseSteps(text, goal, labels)).checkedFor(goal, labels)
    } catch (_: Exception) {
        PlannerResult(error = PlannerError.INVALID_REPLY)
    }
}
