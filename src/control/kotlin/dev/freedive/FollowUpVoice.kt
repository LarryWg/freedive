package dev.freedive

/** A single, explicitly started sequence, owned by the main thread. */
internal class FollowUpVoice(private val now: () -> Long) {
    companion object {
        const val LIMIT_MS = 120_000L
    }

    private enum class Stage { LISTENING, RUNNING, WAITING, STOPPED }

    private val deadline = now() + LIMIT_MS
    private var stage = Stage.LISTENING

    val listening get() = live && stage == Stage.LISTENING
    val live get() = stage != Stage.STOPPED && now() < deadline

    fun submit() = move(Stage.LISTENING, Stage.RUNNING)

    fun complete() = move(Stage.RUNNING, Stage.WAITING)

    fun resume() = move(Stage.WAITING, Stage.LISTENING)

    fun stop() {
        stage = Stage.STOPPED
    }

    private fun move(from: Stage, to: Stage): Boolean {
        if (!live || stage != from) return false
        stage = to
        return true
    }
}

internal fun isVoiceFollowUpStop(text: String): Boolean {
    val words = text.trim().trimEnd('.', '!', '?', '。', '！', '？').trim()
    return words.equals("stop listening", ignoreCase = true) ||
        words.equals("stop hands-free", ignoreCase = true) || words == "停止聆听" ||
        parseCommand(words) == Command.Stop
}
