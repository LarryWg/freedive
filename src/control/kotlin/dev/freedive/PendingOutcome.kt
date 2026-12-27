package dev.freedive

internal const val SETTLE_MS = 4_500L

// Assess one dispatched action. A changed screen by itself is only an observation.
internal class PendingOutcome(
    private val before: AgentScreen,
    action: AgentAction,
    private val progress: AgentProgress,
    private val typed: Boolean = false,
    private val tapped: Boolean = false,
    private val selection: ControlTarget? = null,
    referenced: ControlTarget? = null
) {
    val control = (action as? AgentAction.Tap)?.let { before.button(it.id)?.target }
    val tabRequest = selection?.let { progress.tabRequest(before.app, it.label) }
    val referencedTab = selection?.takeIf { it == referenced && progress.refersTo(before, it) }
    val openingItem = control != null && progress.openingItem
    val playbackChoice = control != null && progress.playbackChoice(before, control)
    private val needsTransition = control != null && !playbackChoice &&
        (progress.needsTransition(control) || referenced == control && control.operation() != null)
    private val option = progress.requestedOption?.takeIf { control?.checked != null }
    private val keypad = control?.isKeypadKey() == true
    private val scrolling = action is AgentAction.Scroll
    private val movesViewport = scrolling || action is AgentAction.Swipe
    private val pane = (action as? AgentAction.Scroll)?.let(before::scrollContext)
    private val old = before.allRows.map { it.label to it.flags() }.toSet()
    private val wasEditing = before.source.targets.any { it.editorFocused }
    private var sample: ControlScreen? = null
    val pinned get() = typed || scrolling || sample != null

    sealed interface Check
    data class Wait(val delay: Long, val onChange: Boolean = true) : Check
    data object Challenge : Check
    data object Edited : Check
    data object Unchanged : Check
    data object Unverified : Check
    data class Option(val requested: CheckedOption, val button: ControlTarget) : Check
    data class Transition(val button: ControlTarget, val replacement: ControlTarget) : Check
    data class Updated(val screen: AgentScreen, val changes: String) : Check

    // A running counter can keep moving after the approved button has changed.
    private fun stableTransition(after: AgentScreen): Transition? {
        val prior = sample ?: return null
        if (!needsTransition || control == null || !prior.canRefresh(after.source)) return null
        val replacement = after.controlTransition(before, control) ?: return null
        val previous = after.refreshed(prior)
        if (after.hasUpdate(previous) || previous.controlTransition(before, control) != replacement) return null
        return Transition(control, replacement)
    }

    fun assess(after: AgentScreen?, elapsed: Long): Check {
        val remaining = elapsed < SETTLE_MS
        // An accessibility event wakes us immediately. Back off only the silent fallback.
        val poll = (elapsed / 3).coerceIn(120L, 600L)
        fun waitForEvidence(delay: Long = poll) =
            if (remaining) Wait(minOf(delay, SETTLE_MS - elapsed)) else Unverified
        if (after?.source?.requiresPerson() == true) return Challenge
        if (!typed && !keypad && after?.source?.editedSince(before.source) == true) return Edited
        val focusChanged = after != null && wasEditing != after.source.targets.any { it.editorFocused }
        if (scrolling && after != null && !before.source.sameScrollWindow(after.source)) return Unverified
        if (after == null || !(pane?.moved(after) ?: (focusChanged || typed || after.hasUpdate(before, keypad)))) {
            if (movesViewport) sample = null
            return if (remaining) waitForEvidence() else Unchanged
        }
        val changes = after.items.asSequence().filter { pane?.contains(it.target) != false && it.label to it.flags() !in old }
            .take(3).joinToString(", ") { it.label }
        // A new viewport can publish intermediate rows before the animation ends.
        if (movesViewport || after.source.windowId != before.source.windowId) {
            if (sample != after.source && pane?.stable(sample, after.source) != true) {
                if (!remaining) return Unverified
                PipTiming.mark("viewport_moving")
                sample = after.source
                return Wait(minOf(90, SETTLE_MS - elapsed), onChange = false)
            }
            PipTiming.mark("viewport_stable")
        } else if (!typed && selection == null && (tapped || wasEditing || focusChanged) && elapsed < 450 &&
            (sample != after.source || changes.isBlank() && !focusChanged)) {
            if (!focusChanged) stableTransition(after)?.let { return it }
            // A menu may disappear before the next screen or keyboard arrives.
            val keyboardTransition = sample == null && focusChanged
            sample = after.source
            return Wait(if (keyboardTransition) 225 else 75, onChange = false)
        }
        if (selection != null && tabRequest != null && !after.confirmsSelection(before, selection, tabRequest)) {
            return waitForEvidence(90)
        }
        if (referencedTab != null && !after.confirmsReferencedTab(before, referencedTab)) return waitForEvidence(90)
        if (control == null) return Updated(after, changes)
        if (option != null) {
            if (!progress.holdsSelection(after)) return Unverified
            if (option.confirmed(before, after, control)) return Option(option, control)
            return if (option.target(after) == control) waitForEvidence() else Unverified
        }
        if (openingItem && !progress.itemEvidence(after, control.label)) return waitForEvidence()
        if (playbackChoice) {
            val pause = after.playbackStarted(before, control.label)
            if (pause == null && (!after.evidence(control.label) || after.items.none {
                    it.target.clickable && !it.target.editor && it.target.operation() == "play"
                })) return waitForEvidence()
            if (!progress.selectedResult(before, after, control)) return Unverified
            if (pause != null) return Transition(control, pause)
        } else {
            progress.selectedResult(before, after, control)
        }
        if (openingItem && progress.openingItem) return Unverified
        if (needsTransition) {
            val replacement = after.controlTransition(before, control) ?: return waitForEvidence()
            return Transition(control, replacement)
        }
        return Updated(after, changes)
    }
}
