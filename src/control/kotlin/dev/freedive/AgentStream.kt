package dev.freedive

import org.json.JSONObject
import java.io.InputStream

// Consume one assistant choice. Reasoning, metadata and usage never enter the action.
internal fun agentStream(
    stream: InputStream, account: Boolean, delta: ((String) -> Unit)? = null
): PlannerResult = try {
    val text = StringBuilder()
    var finished = false
    var usage: PlannerUsage? = null
    stream.events { data ->
        if (data == "[DONE]") {
            require(finished)
            return@events
        }
        val chunk = checkedObject(data)
        chunk.checkError(account)
        if (!chunk.isNull("usage")) {
            usage = chunk.getJSONObject("usage").usageCounts("prompt_tokens", "completion_tokens")
        }
        val choices = chunk.getJSONArray("choices")
        if (choices.length() == 0) {
            require(!finished || chunk.optJSONObject("usage") != null)
            return@events
        }
        require(!finished && choices.length() == 1)
        val choice = choices.getJSONObject(0)
        choice.checkError(account)
        require(!choice.has("index") || choice.get("index") == 0)
        require(!choice.has("message"))
        val part = choice.getJSONObject("delta")
        require(part.isNull("role") || part.get("role") == "assistant")
        require(part.isNull("function_call") && (part.isNull("tool_calls") || part.getJSONArray("tool_calls").length() == 0))
        if (!part.isNull("refusal")) throw ProviderFailure(PlannerError.PROVIDER_REFUSED)
        if (!part.isNull("content")) {
            val next = part.get("content") as String
            require(text.length + next.length <= AGENT_REPLY_LIMIT)
            text.append(next)
            if (next.isNotEmpty()) delta?.invoke(next)
        }
        if (!choice.isNull("finish_reason")) when (choice.get("finish_reason")) {
            "stop" -> finished = true
            "length" -> throw ProviderFailure(PlannerError.OUTPUT_LIMIT)
            "content_filter" -> throw ProviderFailure(PlannerError.PROVIDER_REFUSED)
            else -> throw ProviderFailure(PlannerError.INVALID_REPLY)
        }
    }
    require(finished)
    PlannerResult(action = parseAgentAction(text.toString()), usage = usage)
} catch (failure: ProviderFailure) {
    PlannerResult(error = failure.reason)
} catch (_: Exception) {
    PlannerResult(error = PlannerError.INVALID_REPLY)
}

internal fun JSONObject.usageCounts(input: String, output: String): PlannerUsage {
    // org.json may deliver Long/Double/String depending on magnitude and provider.
    fun tokens(key: String): Int {
        val raw = get(key)
        val value = (raw as? Number)?.toInt() ?: (raw as? String)?.toIntOrNull()
        require(value != null && value >= 0)
        return value
    }
    return PlannerUsage(tokens(input), tokens(output))
}

private fun JSONObject.checkError(account: Boolean) {
    if (isNull("error")) return
    val error = getJSONObject("error")
    val code = error.optString("code")
    throw ProviderFailure(providerError(code.toIntOrNull() ?: 200, code, account,
        error.optJSONObject("metadata")?.optString("reason")))
}
