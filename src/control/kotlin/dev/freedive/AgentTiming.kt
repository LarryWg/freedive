package dev.freedive

// Debug builds only. Milliseconds from run start, never screen text, goals or model output.
internal class AgentTiming(private val clock: () -> Long) {
    enum class Mark { SENT, TEXT, REPLY, PREVIEW, APPROVED, DISPATCH, CHANGED, ACCEPTED }

    private val began = clock()
    private val turns = mutableListOf<LongArray>()
    private var calls = 0
    private var retries = 0
    private var ended = false
    var reason: String? = null

    fun turn(model: Boolean) {
        turns += LongArray(Mark.entries.size) { -1 }
        if (model) {
            calls++
            mark(Mark.SENT)
        }
    }

    fun mark(mark: Mark, at: Long = clock()) {
        val row = turns.lastOrNull() ?: return
        if (at >= 0 && row[mark.ordinal] < 0) row[mark.ordinal] = (at - began).coerceAtLeast(0)
    }

    fun retried() {
        retries++
    }

    fun end(outcome: String): String? {
        if (ended) return null
        ended = true
        return buildString {
            append("{\"end\":\"").append(outcome).append('"')
            reason?.let { append(",\"reason\":\"").append(it).append('"') }
            append(",\"ms\":").append(clock() - began)
            append(",\"turns\":").append(turns.size).append(",\"calls\":").append(calls)
            append(",\"retries\":").append(retries)
            for (mark in Mark.entries) {
                append(",\"").append(mark.name.lowercase()).append("\":")
                turns.joinTo(this, ",", "[", "]") { it[mark.ordinal].toString() }
            }
            append(",\"spent\":{")
            SPANS.entries.joinTo(this, ",") { (name, span) ->
                val total = turns.sumOf { row ->
                    val from = row[span.first.ordinal]
                    val to = row[span.second.ordinal]
                    if (from >= 0 && to >= from) to - from else 0L
                }
                "\"$name\":$total"
            }
            append("}}")
        }
    }

    companion object {
        private val SPANS = linkedMapOf(
            "model" to (Mark.SENT to Mark.REPLY),
            "prepare" to (Mark.REPLY to Mark.PREVIEW),
            "review" to (Mark.PREVIEW to Mark.APPROVED),
            "act" to (Mark.APPROVED to Mark.DISPATCH),
            "settle" to (Mark.DISPATCH to Mark.ACCEPTED)
        )
        @Volatile var last: String? = null
    }
}
