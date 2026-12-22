package dev.freedive

private fun ControlTarget.matchesControl(name: String) =
    label.equals(name, true) && (actionable || editor || selected && node.navigationRole())

// The model specifies whether to point or select. Bind only one visible target.
internal fun AgentScreen.namedTarget(goal: String, expected: String, point: Boolean = false): AgentAction? {
    if (source.requiresPerson() || !validAgentGoal(goal) || requestedLabel(expected) == null || app == "Current app") return null
    if (!goal.supplies(app) || !goal.supplies(expected)) return null
    // Count controls beyond the model's row limit too. A caption is not another button.
    val target = source.targets.singleOrNull { it.matchesControl(expected) } ?: return null
    if (!target.available || target.editor || target.right <= target.left || target.bottom <= target.top ||
        !target.clickable && !target.selected) return null
    val row = items.singleOrNull { it.target == target && it.label == target.label } ?: return null
    if (point) return AgentAction.Point(row.id)
    if (!source.tabGroupContains(target)) return null
    if (target.clickable && row.tapDecision(goal, screen = source) != Decision.DIRECT) return null
    return AgentAction.Tap(row.id, finishOnSelection = true)
}

internal const val AGENT_CHUNK_LIMIT = 3

// Model follow-ups run without another turn only while each label is the user's and still unambiguous.
internal class AgentChunk(steps: List<FollowUp>) {
    private val steps = ArrayDeque(steps.take(AGENT_CHUNK_LIMIT))
    val remaining get() = steps.size

    fun next(screen: AgentScreen, goal: String, packageName: String, quick: Boolean, keyboard: Boolean): AgentAction? {
        val step = steps.removeFirstOrNull() ?: return null
        return screen.followUp(goal, step, packageName, quick, keyboard, last = steps.isEmpty())
            .also { if (it == null) steps.clear() }
    }
}

internal fun AgentScreen.followUp(
    goal: String, step: FollowUp, packageName: String, quick: Boolean, keyboard: Boolean, last: Boolean
): AgentAction? {
    if (!quick || keyboard || source.packageName != packageName || source.requiresPerson()) return null
    if (source.searchField != null || source.editorSizes.any { it > 0 } || source.targets.any { it.editorFocused }) return null
    // Screen text can name a control the model never saw. Only the user's words can.
    if (requestedLabel(step.label) == null || !goal.mentions(step.label) || step.label.riskyControl()) return null
    val target = source.targets.singleOrNull { it.matchesControl(step.label) } ?: return null
    if (!target.available || target.editor || target.right <= target.left || target.bottom <= target.top) return null
    val row = items.singleOrNull { it.target == target && it.label == target.label } ?: return null
    if (step.point) return AgentAction.Point(row.id)
    if (!target.clickable || row.tapDecision(goal, screen = source) != Decision.DIRECT) return null
    return AgentAction.Tap(row.id, finishOnSelection = last && source.tabGroupContains(target))
}

internal fun AgentScreen.hasLoadingTabs(expected: String? = null): Boolean {
    val tabs = source.targets.filter { it.node.navigationRole() }
    return (expected == null || tabs.any { it.label.equals(expected, true) }) && tabs.any { !it.available }
}

internal fun AgentScreen.sameNamedSelection(before: AgentScreen, goal: String, name: String): Boolean {
    if (!before.source.canRefresh(source)) return false
    fun AgentScreen.selectedTab(): ControlTarget? {
        val action = namedTarget(goal, name) as? AgentAction.Tap ?: return null
        return item(action.id)?.target?.takeIf { it.selected }
    }
    val selected = before.selectedTab() ?: return false
    return selectedTab()?.node == selected.node
}

// A resource name alone cannot turn an ordinary button into a tab.
internal fun ControlScreen.tabGroupContains(target: ControlTarget, requireCollection: Boolean = false): Boolean {
    val type = target.node.className ?: return false
    if (!type.endsWith("TabView") && type !in setOf("android.widget.FrameLayout", "android.widget.LinearLayout",
            "android.view.View")) return false
    val parent = target.node.path.substringBeforeLast('.', "")
    if (parent.isEmpty()) return false
    val tabs = targets.filter {
        it.node.className == type && it.node.path.substringBeforeLast('.', "") == parent && it.node.navigationRole()
    }
    if (requireCollection) {
        val group = tabRows.singleOrNull { target.node in it } ?: return false
        if (group.filter { it.className != null }.toSet() != tabs.map { it.node }.toSet() ||
            targets.singleOrNull { it.matchesControl(target.label) } != target) return false
    }
    return target in tabs && tabs.size >= 2 && tabs.count { it.selected } == 1 && tabs.all {
        it.available && (it.clickable || it.selected) && !it.editor && it.checked == null &&
            !it.scrollable && !it.longClickable && !it.draggable && it.label.isNotBlank()
    }
}
