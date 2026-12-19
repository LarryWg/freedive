package dev.freedive

private val dated = Regex("""(?:[-@]\d{8}|-\d{4}-\d{2}-\d{2}|(?<=preview)-\d{2}-\d{2}|[-:]latest)$""")

// Drop routing prefixes and release dates so a narrow heading shows the model family.
internal fun shortModelName(model: String): String {
    val name = model.trim().substringAfterLast('/')
    return dated.replace(name, "").ifEmpty { name.ifEmpty { model } }
}
