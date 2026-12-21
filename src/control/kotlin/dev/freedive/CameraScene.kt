package dev.freedive

import kotlin.math.hypot

internal const val CAMERA_MAX_BOXES = 40
internal const val CAMERA_MAX_MARKS = 6
internal const val CAMERA_TEXT_LIMIT = 120
internal const val CAMERA_NOTE_LIMIT = 40
internal const val CAMERA_STALE_MS = 1500L
internal const val CAMERA_FRAME_MS = 334L

internal data class CameraBox(
    val id: Int, val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float
) {
    val x get() = (left + right) / 2
    val y get() = (top + bottom) / 2
    fun contains(px: Float, py: Float, slop: Float = 0f) =
        px in left - slop..right + slop && py in top - slop..bottom + slop
}

internal enum class MarkShape(val tool: String) { CIRCLE("circle"), ARROW("arrow"), LABEL("label") }

internal data class CameraMark(val id: Int, val shape: MarkShape, val note: String? = null)

// Recognized text is data. Keep one visible line and number boxes in reading order.
internal fun cameraText(raw: String): String? {
    val text = buildString {
        raw.codePoints().forEach { cp ->
            val hidden = Character.isWhitespace(cp) || Character.isISOControl(cp) ||
                Character.getType(cp) == Character.FORMAT.toInt() || cp == 0x2028 || cp == 0x2029
            if (hidden) append(' ') else appendCodePoint(cp)
        }
    }.replace(Regex("""\s+"""), " ").trim().take(CAMERA_TEXT_LIMIT)
    val whole = if (text.isNotEmpty() && Character.isHighSurrogate(text.last())) text.dropLast(1) else text
    return whole.trim().takeIf { it.isVisibleValue(CAMERA_TEXT_LIMIT) }
}

internal fun cameraBoxes(lines: List<CameraBox>): List<CameraBox> = lines
    .mapNotNull { line ->
        if (line.right <= line.left || line.bottom <= line.top) null
        else cameraText(line.text)?.let { line.copy(text = it) }
    }
    .sortedWith(compareBy({ it.top }, { it.left }))
    .take(CAMERA_MAX_BOXES)
    .mapIndexed { index, box -> box.copy(id = index + 1) }

private fun String.anchorKey() = lowercase().filter(Char::isLetterOrDigit)

// Marks follow their text between frames and disappear once it has been out of view for a while.
internal class MarkTracker {
    private class Anchor(val mark: CameraMark, val key: String, var box: CameraBox, var seen: Long)
    private val anchors = mutableListOf<Anchor>()

    val placed get() = anchors.map { it.mark to it.box }

    fun attach(marks: List<CameraMark>, boxes: List<CameraBox>, now: Long) {
        anchors.clear()
        for (mark in marks) {
            val box = boxes.firstOrNull { it.id == mark.id } ?: continue
            anchors += Anchor(mark, box.text.anchorKey(), box, now)
        }
    }

    fun update(boxes: List<CameraBox>, now: Long) {
        for (anchor in anchors) {
            val next = boxes.filter { it.text.anchorKey() == anchor.key }
                .minByOrNull { hypot(it.x - anchor.box.x, it.y - anchor.box.y) } ?: continue
            anchor.box = next
            anchor.seen = now
        }
        anchors.removeAll { now - it.seen > CAMERA_STALE_MS }
    }

    fun keep(now: Long) = anchors.forEach { it.seen = now }

    fun clear() = anchors.clear()
}

internal class CameraThrottle(private val interval: Long = CAMERA_FRAME_MS) {
    private var last: Long? = null

    fun ready(now: Long): Boolean {
        val previous = last
        if (previous != null && now - previous < interval) return false
        last = now
        return true
    }
}

internal enum class TextReader { CHECKING, DOWNLOADING, READY, FAILED, UNSUPPORTED }

internal enum class AskBlock { NONE, NO_MODEL, NEEDS_PHOTO, NO_READER }

// Without recognized text, a question needs a photo the user chose to send.
internal fun askBlock(reader: TextReader, model: Boolean, vision: Boolean, includePhoto: Boolean) = when {
    !model -> AskBlock.NO_MODEL
    reader == TextReader.READY || includePhoto && vision -> AskBlock.NONE
    vision -> AskBlock.NEEDS_PHOTO
    else -> AskBlock.NO_READER
}

internal fun readerMessage(reader: TextReader) = when (reader) {
    TextReader.CHECKING, TextReader.DOWNLOADING -> R.string.camera_ocr_preparing
    TextReader.FAILED -> R.string.camera_ocr_failed
    TextReader.UNSUPPORTED -> R.string.camera_ocr_unsupported
    TextReader.READY -> null
}

internal enum class CameraGate { READY, RATIONALE, BLOCKED }

// Ask only after the user continues. A second denial leaves the choice to app settings.
internal fun cameraGate(granted: Boolean, asked: Boolean, rationale: Boolean) = when {
    granted -> CameraGate.READY
    !asked || rationale -> CameraGate.RATIONALE
    else -> CameraGate.BLOCKED
}

private val cameraPhrase = Regex(
    """^(?:(?:hey )?pip,? )?(?:please )?(?:look|see|read) (?:through|with|using) (?:the |my )?camera(?: please)?[.!]?$|""" +
        """^(?:用|通过)(?:相机|摄像头)(?:帮我)?(?:看看|看一下|看|读一下)[。！]?$""",
    RegexOption.IGNORE_CASE
)

internal fun wantsCamera(goal: String) = cameraPhrase.matches(goal.trim().replace(Regex("""\s+"""), " "))

internal class CameraRequest(val question: String, val input: String, val image: String?, val shared: List<CameraBox>)

// Send recognized text as quoted data. The photo leaves the phone only when chosen for this question.
internal fun cameraRequest(
    question: String, boxes: List<CameraBox>, photo: String?, includePhoto: Boolean, vision: Boolean
): CameraRequest? {
    if (!validAgentGoal(question)) return null
    val image = photo?.takeIf { includePhoto && vision }
    val shared = boxes.filter { safeReplyText(it.text) }
    // Saved form details stay on the phone, even when the camera reads them.
    val profile = FormProfile.current
    val input = buildString {
        append("{\"question\":").append(jsonQuote(profile.redact(question)))
        append(",\"cameraText\":[")
        shared.forEachIndexed { index, box ->
            if (index > 0) append(',')
            append('[').append(box.id).append(',').append(jsonQuote(profile.redact(box.text))).append(']')
        }
        append(']')
        if (image != null) append(",\"photo\":true")
        append('}')
    }
    return CameraRequest(question, input, image, shared)
}

internal fun jsonQuote(text: String) = buildString {
    append('"')
    for (char in text) when {
        char == '"' -> append("\\\"")
        char == '\\' -> append("\\\\")
        char < ' ' || char == '\u2028' || char == '\u2029' -> append("\\u%04x".format(char.code))
        else -> append(char)
    }
    append('"')
}

internal fun cameraAnswer(action: AgentAction?, shared: List<CameraBox>): AgentAction.Answer? {
    val answer = action as? AgentAction.Answer ?: return null
    if (answer.anchor != null || !validAnswerText(answer.text)) return null
    val ids = shared.mapTo(mutableSetOf()) { it.id }
    val valid = answer.marks.all { mark ->
        mark.id in ids && mark.note.let { it == null || it.isVisibleValue(CAMERA_NOTE_LIMIT) && safeReplyText(it) }
    }
    return answer.takeIf { valid }
}
