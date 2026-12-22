package dev.freedive

internal const val AGENT_SCROLL_STREAK = 8
internal const val LOOP_FEEDBACK = "You keep returning to screens you have seen or scrolling without new rows. " +
    "Try another route, or return {\"blocked\":true} if the goal cannot be reached."

internal enum class Progress { OK, WARN, STOP }

// History distinguishes an accepted gesture from a verified result.
internal class AgentJournal {
    private val events = mutableListOf<String>()
    private val attempts = mutableSetOf<Pair<Int, AgentAction>>()
    private val screens = mutableSetOf<Int>()
    private val labels = mutableSetOf<String>()
    private var acted: AgentAction? = null
    private var stale = 0
    private var scrolls = 0
    private var warned = false
    private var lastSelection: String? = null
    private var waits = 0
    private var failures = 0
    var feedback: String? = null
        private set
    var progressed = false
        private set
    var turns = 0
        private set

    val history get() = events.takeLast(AGENT_HISTORY_LIMIT)

    // An app can open on a requested tab without needing a tap.
    fun rememberSelection(screen: AgentScreen, goal: String, applications: List<String> = emptyList()) {
        if (!progressed && applications.isNotEmpty() && applications.none { it.equals(screen.app, true) }) return
        val selected = screen.items.filter {
            it.target.selected && !it.target.editor && it.target.label == it.label && goal.mentions(it.label)
        }.map { it.label }.distinct().singleOrNull()
        val state = selected?.let { "Observed ${screen.app} with $it selected" }
        if (state != null && state != lastSelection) events.add(state)
        lastSelection = state
    }

    fun nextTurn(): Boolean {
        if (turns == AGENT_TURN_LIMIT) return false
        turns++
        return true
    }

    fun begin(screen: AgentScreen?, action: AgentAction): Boolean {
        if (action == AgentAction.Wait) return ++waits <= 3
        val step = when (action) {
            is AgentAction.Tap -> AgentAction.Tap(action.id)
            is AgentAction.Open -> AgentAction.Open(action.app)
            is AgentAction.DefaultApp -> AgentAction.DefaultApp(action.handler)
            else -> action
        }
        return attempts.add((screen?.fingerprint() ?: 0) to step).also { if (it) acted = step }
    }

    // Exact repeats are refused in begin. This catches revisits by other routes and scrolling that finds nothing new.
    fun look(screen: AgentScreen?): Progress {
        val action = acted
        acted = null
        if (screen == null) return Progress.OK
        val known = !screens.add(screen.fingerprint())
        val nothingNew = !labels.addAll(screen.items.map { it.label })
        if (action == null) return Progress.OK
        val scrolling = action is AgentAction.Scroll || action is AgentAction.Swipe
        scrolls = if (scrolling) scrolls + 1 else 0
        stale = if (known || scrolling && nothingNew) stale + 1 else 0
        if (stale < 3 && scrolls < AGENT_SCROLL_STREAK) return Progress.OK
        if (warned) return Progress.STOP
        warned = true
        feedback = listOfNotNull(feedback, LOOP_FEEDBACK).joinToString(" ")
        return Progress.WARN
    }

    fun observed(summary: String, result: String) {
        progressed = true
        events.add("$summary → $result")
        feedback = null
        failures = 0
        waits = 0
    }

    fun accepted(summary: String) {
        events.add("$summary → accepted, no visible label changed")
    }

    fun retry(issue: String): Boolean {
        feedback = issue
        return ++failures <= 2
    }
}
