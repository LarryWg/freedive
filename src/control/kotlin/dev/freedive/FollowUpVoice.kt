package dev.freedive

/** A single, explicitly started sequence, owned by the main thread. */
internal class FollowUpVoice(val conversation: Boolean = false, private val now: () -> Long) {
    companion object {
        const val LIMIT_MS = 120_000L
        // Room for the speaker's echo to fade before the mic opens.
        const val ECHO_MS = 300L
    }

    private enum class Stage { LISTENING, RUNNING, REVIEW, WAITING, SPEAKING, STOPPED }

    private var deadline = now() + LIMIT_MS
    private var stage = Stage.LISTENING
    private val busy get() = conversation && (stage == Stage.RUNNING || stage == Stage.REVIEW)

    val listening get() = live && stage == Stage.LISTENING
    // A conversation ends after two idle minutes. Tasks and approvals keep their own limits.
    val live get() = stage != Stage.STOPPED && (busy || now() < deadline)
    val remaining get() = if (busy) LIMIT_MS else (deadline - now()).coerceAtLeast(1)

    fun submit() = move(Stage.LISTENING, Stage.RUNNING)

    // Only a tap on Allow continues. The mic stays off meanwhile.
    fun review() = move(Stage.RUNNING, Stage.REVIEW)

    fun approved() = move(Stage.REVIEW, Stage.RUNNING)

    fun complete() = move(Stage.RUNNING, Stage.WAITING)

    fun speak() = move(Stage.WAITING, Stage.SPEAKING)

    fun quiet() = move(Stage.SPEAKING, Stage.WAITING)

    fun resume() = move(Stage.WAITING, Stage.LISTENING)

    fun stop() {
        stage = Stage.STOPPED
    }

    private fun move(from: Stage, to: Stage): Boolean {
        if (!live || stage != from) return false
        stage = to
        if (conversation) deadline = now() + LIMIT_MS
        return true
    }
}

internal fun isVoiceFollowUpStop(text: String): Boolean {
    val words = text.trim().trimEnd('.', '!', '?', '。', '！', '？').trim()
    return words.equals("stop listening", ignoreCase = true) ||
        words.equals("stop hands-free", ignoreCase = true) || words == "停止聆听" ||
        parseCommand(words) == Command.Stop
}
