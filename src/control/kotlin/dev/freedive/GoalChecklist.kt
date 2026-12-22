package dev.freedive

internal const val GOAL_PARTS = 4

internal data class GoalPart(val text: String, val manual: Boolean = false, val proof: Pair<String, String>? = null) {
    val open get() = !manual && proof == null
}

// The model can split a goal into parts. They track progress and never authorize a step.
internal class GoalChecklist(private val goal: String) {
    var parts = emptyList<GoalPart>()
        private set
    private var adopted = false
    private var extra = false

    val active get() = parts.size > 1
    val open get() = if (active) parts.filter { it.open } else emptyList()
    val complete get() = active && open.isEmpty()
    var lastQuote = ""
        private set
    val step get() = minOf(parts.count { it.proof != null } + 1, parts.size)

    // The first list counts. A later screen cannot rewrite it.
    fun adopt(proposed: List<String>) {
        if (adopted) return
        adopted = true
        if (proposed.size < 2) return
        val (asked, invented) = proposed.distinctBy { it.lowercase() }.partition(goal::asksFor)
        extra = invented.any { it.isRiskyPart() }
        parts = asked.map { GoalPart(it, manual = it.isRiskyPart()) }
    }

    fun about(label: String) = open.singleOrNull { it.text.supplies(label) && !changesState.containsMatchIn(it.text) }

    fun claimed(number: Int?) = number?.let { parts.getOrNull(it - 1) }?.takeIf { it in open }

    // A vague part cannot hide that the goal changes something.
    fun scope(part: GoalPart) =
        if (changesState.containsMatchIn(goal) && parts.none { changesState.containsMatchIn(it.text) }) goal else part.text

    fun accepts(part: GoalPart, app: String, quote: String, apps: List<String>): Boolean {
        val named = apps.filter(part.text::supplies)
        return (named.isEmpty() || named.any { it.equals(app, true) }) && parts.none { it.proof == proof(app, quote) }
    }

    fun verify(part: GoalPart, app: String, quote: String) {
        parts = parts.map { if (it == part && it.open) it.copy(proof = proof(app, quote)) else it }
        lastQuote = quote
    }

    fun opened(app: String) {
        val part = open.singleOrNull { opening.matchEntire(it.text)?.groupValues?.get(1).equals(app, true) }
        if (part != null) verify(part, app, app)
    }

    fun typed(app: String, text: String, apps: List<String>) {
        val part = open.singleOrNull { typing.containsMatchIn(it.text) } ?: return
        if (about(text) == part && accepts(part, app, text, apps)) verify(part, app, text)
    }

    fun navigated(key: SystemNavigation) {
        val name = when (key) {
            SystemNavigation.HOME -> goingHome
            SystemNavigation.BACK -> goingBack
            SystemNavigation.HIDE_KEYBOARD -> hidingKeyboard
            else -> return
        }
        open.singleOrNull { name.matches(it.text) }?.let { verify(it, "", key.tool) }
    }

    // One step may still end the run when it is the last open part.
    fun continuing(action: AgentAction): AgentAction = when {
        !active -> action
        action is AgentAction.Open && action.launchOnly -> action.copy(launchOnly = false)
        action is AgentAction.DefaultApp && action.launchOnly -> action.copy(launchOnly = false)
        action is AgentAction.Search && action.resultsOnly && !isLast(action.request.query) -> action.copy(resultsOnly = false)
        action is AgentAction.AppSearch && action.resultsOnly && !isLast(action.query) -> action.copy(resultsOnly = false)
        action is AgentAction.Navigate && !action.key.panel && !action.follow -> action.copy(follow = true)
        else -> action
    }

    private fun isLast(label: String) = open.size == 1 && about(label) != null
    private val lastResult get() = open.singleOrNull()?.let { !changesState.containsMatchIn(it.text) } == true

    fun leavesParts(action: AgentAction) = active && when (action) {
        is AgentAction.Done -> claimed(action.part) == null
        is AgentAction.Answer, is AgentAction.Draft, is AgentAction.Draw,
        is AgentAction.Point, is AgentAction.LocateApp -> !lastResult
        is AgentAction.Settings -> open.size > 1
        is AgentAction.Navigate -> action.key.panel && open.size > 1
        else -> false
    }

    fun unfinished() = open.takeIf { it.size > 1 }?.first() ?: parts.firstOrNull { it.manual }
        ?: if (extra) GoalPart("", manual = true) else null

    private fun proof(app: String, quote: String) = app.lowercase() to quote.lowercase()
}

private val SystemNavigation.panel get() = when (this) {
    SystemNavigation.HOME, SystemNavigation.BACK, SystemNavigation.HIDE_KEYBOARD -> false
    else -> true
}

private val opening = Regex(
    """(?:open|launch|go to|switch to|abre|abrir|ouvre|ouvrir|öffne|打开|启动)\s*(?:the |my )?(.+?)(?: app)?""",
    RegexOption.IGNORE_CASE
)
private val typing = Regex("""^(?:type|enter|write|fill in)\b|^(?:输入|填写)""", RegexOption.IGNORE_CASE)
private val goingHome = Regex(
    """(?:go|return|get|take me)(?: back)?(?: to)?(?: the| my)? home(?: ?screen)?|(?:回到|返回)主屏幕""", RegexOption.IGNORE_CASE
)
private val goingBack = Regex("""(?:go|navigate) back|返回""", RegexOption.IGNORE_CASE)
private val hidingKeyboard = Regex("""(?:hide|close|dismiss|put away)(?: the)? keyboard|收起键盘""", RegexOption.IGNORE_CASE)

private const val UNSPACED = """\p{script=Han}\p{script=Hiragana}\p{script=Katakana}"""
private val word = Regex("""[$UNSPACED]|[[\p{L}\p{M}\p{N}]&&[^$UNSPACED]]+""")
private val filler = setOf(
    "the", "an", "to", "in", "on", "of", "at", "by", "for", "and", "then", "with", "from", "my", "me", "it", "is", "app"
)

private fun String.words() = word.findAll(lowercase()).map { it.value }.toList()

// More than half of the part has to come from the user's own words.
private fun String.asksFor(part: String): Boolean {
    val own = words()
    val wanted = part.words().filter {
        it !in filler && (it.length > 1 || !it[0].isLetter() || Character.isIdeographic(it.codePointAt(0)))
    }
    val known = wanted.count { term ->
        own.any { it == term || minOf(it.length, term.length) >= 4 && it.commonPrefixWith(term).length >= 4 }
    }
    return known * 2 > wanted.size
}

private val lead = setOf(
    "tap", "press", "click", "hit", "use", "place", "make", "please", "then", "and", "finally", "a", "an", "the"
)
private val checking = Regex("""\bconfirm\b|确认""", RegexOption.IGNORE_CASE)

// "Read the first post" is a look. "Post the photo" is the user's to do.
internal fun String.isRiskyPart(): Boolean {
    val text = replace(checking, " ").trim()
    if (text.firstOrNull()?.let { it in 'a'..'z' || it in 'A'..'Z' } != true) return text.riskyControl()
    val rest = text.split(' ').dropWhile { it.lowercase() in lead }
    val verb = rest.firstOrNull() ?: return false
    if (verb.riskyControl()) return true
    val next = rest.getOrNull(1) ?: return false
    return !next.riskyControl() && "$verb $next".riskyControl()
}
