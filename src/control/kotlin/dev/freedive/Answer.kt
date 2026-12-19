package dev.freedive

internal const val ANSWER_LIMIT = 480

internal val privateAnswer = Regex("""@|://|\bwww\.|\p{N}(?:[ .()\-]*\p{N}){5}""", RegexOption.IGNORE_CASE)

internal fun validAnswerText(text: String): Boolean {
    if (text.length !in 1..ANSWER_LIMIT || text != text.trim() || text.count { it == '\n' } > 3) return false
    val line = text.replace('\n', ' ')
    return line.isVisibleValue(ANSWER_LIMIT) && safeReplyText(line)
}

internal fun isValidAnswer(action: AgentAction.Answer, screen: AgentScreen?): Boolean {
    if (!validAnswerText(action.text) || action.marks.isNotEmpty() || screen?.source?.requiresPerson() == true) return false
    val anchor = action.anchor ?: return true
    val row = screen?.item(anchor) ?: return false
    val target = row.target
    return target.available && !target.editor && target.label == row.label &&
        target.right > target.left && target.bottom > target.top
}
