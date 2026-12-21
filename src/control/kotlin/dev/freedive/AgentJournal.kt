package dev.freedive

// History distinguishes an accepted gesture from a verified result.
internal class AgentJournal {
    private val events = mutableListOf<String>()
    private val actions = mutableListOf<String>()
    private val replays = mutableListOf<RoutineStep?>()
    // A run that starts from an earlier record was partly done by hand, so none of its steps can be replayed.
    private val replayable = events.isEmpty()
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
    // What the person approved or saw, without results read from the screen.
    val steps: List<String> get() = actions
    val moves: List<RoutineStep?> get() = replays

    fun step(summary: String, move: RoutineStep? = null) {
        actions.add(summary)
        replays.add(move?.takeIf { replayable })
    }

    fun note(event: String) {
        events.add(event)
    }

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
            is AgentAction.Point -> AgentAction.Point(action.id)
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

    fun retry(issue: String): Boolean {
        feedback = issue
        return ++failures <= 2
    }
}
