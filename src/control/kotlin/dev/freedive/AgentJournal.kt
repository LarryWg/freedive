package dev.freedive

internal const val AGENT_CONTINUE_LIMIT = 3
internal const val AGENT_TAKEN_OVER = "User took over the screen → Pip stopped, check the current screen"

// Continuing after a takeover keeps the record but starts turns, retries and approvals again.
internal data class Continuation(val history: List<String>, val count: Int)

// History distinguishes an accepted gesture from a verified result.
internal class AgentJournal(earlier: List<String> = emptyList()) {
    private val events = earlier.takeLast(AGENT_HISTORY_LIMIT).toMutableList()
    private val attempts = mutableSetOf<Pair<Int, AgentAction>>()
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
        return attempts.add((screen?.fingerprint() ?: 0) to step)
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

    fun handover(count: Int) = if (count >= AGENT_CONTINUE_LIMIT) null
        else Continuation((events + AGENT_TAKEN_OVER).takeLast(AGENT_HISTORY_LIMIT), count + 1)

    fun retry(issue: String): Boolean {
        feedback = issue
        return ++failures <= 2
    }
}
