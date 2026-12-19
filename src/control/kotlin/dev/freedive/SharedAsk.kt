package dev.freedive

internal const val SHARED_TEXT_LIMIT = 4_000

internal data class SharedText(val text: String, val trimmed: Boolean)

// Hidden characters could carry text the user never saw. Keep only what the quote shows.
internal fun sharedText(raw: CharSequence?): SharedText? {
    if (raw == null) return null
    val visible = buildString {
        raw.toString().replace("\r\n", "\n").codePoints().forEach { cp ->
            val hidden = cp != '\n'.code && cp != '\t'.code && Character.isISOControl(cp) ||
                Character.getType(cp) == Character.FORMAT.toInt() ||
                Character.getType(cp) == Character.SURROGATE.toInt() || cp == 0x2028 || cp == 0x2029
            if (!hidden) appendCodePoint(cp)
        }
    }.trim()
    if (visible.isEmpty()) return null
    if (visible.length <= SHARED_TEXT_LIMIT) return SharedText(visible, false)
    val end = if (visible[SHARED_TEXT_LIMIT - 1].isHighSurrogate()) SHARED_TEXT_LIMIT - 1 else SHARED_TEXT_LIMIT
    return SharedText(visible.substring(0, end).trimEnd(), true)
}

internal fun sharedImageAllowed(config: PlannerConfig) = config.acceptsImages && !config.isRealtime

// The question is the only instruction. Shared text and the picture travel as quoted data.
internal fun shareTurn(question: String, shared: SharedText?, image: String?): AgentTurn? {
    if (!standaloneMessage(question) || shared == null && image == null) return null
    return AgentTurn(question, null, emptyList(), emptyList(), image = image, standalone = true,
        shared = shared?.text.orEmpty())
}
