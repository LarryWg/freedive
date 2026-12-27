package dev.freedive

private val ScrollDirection.vertical get() = this == ScrollDirection.DOWN || this == ScrollDirection.UP

private fun ControlTarget.below(pane: ControlTarget) =
    node.path.startsWith(pane.node.path) && node.path.getOrNull(pane.node.path.length) == '.'

private fun ControlTarget.inside(pane: ControlTarget) =
    below(pane) && left >= pane.left && top >= pane.top &&
        right <= pane.right && bottom <= pane.bottom && left < right && top < bottom

private fun ControlTarget.overlaps(pane: ControlTarget) =
    left < pane.right && right > pane.left && top < pane.bottom && bottom > pane.top

internal fun ControlTarget.separateFrom(pane: ControlTarget) =
    node.source != pane.node.source && node.path != pane.node.path &&
        (node.uniqueId.isNullOrBlank() || node.uniqueId != pane.node.uniqueId) &&
        !below(pane) && !pane.below(this) && left < right && top < bottom && !overlaps(pane)

private fun AgentItem.anchor() = target.available && !target.editor && !target.scrollable &&
    target.caption == null && target.mediaDescription == null && label.isNotBlank() && label == target.label

// An inner list at the end still owns its axis. Never fall through to the outer list.
private fun List<ControlTarget>.owner(child: ControlTarget, direction: ScrollDirection): ControlTarget? =
    asSequence().filter { pane ->
        child.below(pane) && pane.scrollActions.keys.any { it.vertical == direction.vertical }
    }.maxByOrNull { it.node.path.length }?.takeIf {
        it.available && !it.editor && child.inside(it) && direction in it.scrollActions
    }

internal fun AgentScreen.paneAt(named: ControlTarget, direction: ScrollDirection): ControlTarget? {
    if (source.requiresPerson()) return null
    if (named.scrollable) return named.takeIf { it.available && !it.editor && direction in it.scrollActions }
    if (items.none { it.target == named && it.anchor() }) return null
    return source.targets.filter { it.scrollable }.owner(named, direction)
}

// The first ID is the list. All other IDs already occur in this turn's visible rows.
internal fun AgentScreen.scrollPanes(): List<List<Int>> {
    val lists = items.filter { it.target.scrollable && !it.target.editor }
    if (lists.size < 2 || source.requiresPerson()) return emptyList()
    val panes = source.targets.filter { it.scrollable }
    val children = items.filter { it.anchor() }
    return lists.asSequence().mapNotNull { list ->
        val ids = children.asSequence().filter { row ->
            row.target.inside(list.target) && list.target.scrollActions.keys.any { panes.owner(row.target, it) == list.target }
        }.take(4).map { it.id }.toList()
        if (ids.isEmpty()) null else listOf(list.id) + ids
    }.take(6).toList()
}

// Track a nested list's position, never its independently changing contents.
private fun AgentScreen.rowsIn(pane: ControlTarget): List<ControlTarget> {
    val nested = source.targets.filter { it.scrollable && it.below(pane) }
    return allRows.mapNotNull { item -> item.target.takeIf { !it.editor && it.inside(pane) && nested.none(it::below) } }
}

internal fun AgentScreen.scrollContext(action: AgentAction.Scroll): ScrollContext? {
    val pane = scrollItem(action)?.target ?: return null
    if (action.direction !in pane.scrollActions) return null
    if (source.targets.none { it.below(pane) }) return null
    return ScrollContext(source, pane, action.direction, rowsIn(pane))
}

// New rows can enter the viewport. Retained layers must stay in the same order.
internal fun ControlScreen.sameScrollWindow(fresh: ControlScreen): Boolean {
    if (!canRefresh(fresh) || copy(targets = fresh.targets, drawingOrder = fresh.drawingOrder) != fresh) return false
    if (drawingOrder == fresh.drawingOrder) return true
    val oldPaths = targets.mapTo(mutableSetOf()) { it.node.path }
    val newPaths = fresh.targets.mapTo(mutableSetOf()) { it.node.path }
    return drawingOrder.all { (path, order) ->
        fresh.drawingOrder[path]?.let { it == order } ?: (path in oldPaths && path !in newPaths)
    } && fresh.drawingOrder.keys.all { path ->
        path in drawingOrder || (path in newPaths && path !in oldPaths)
    }
}

private val numbers = Regex("""\p{N}+""")
private fun ControlTarget.rowName() = if (scrollable) "" else numbers.replace(label, "#")

// Compare a pane to itself. A sibling's new text cannot complete or unlock a scroll.
internal class ScrollContext(
    private val source: ControlScreen, private val pane: ControlTarget,
    private val direction: ScrollDirection, private val rows: List<ControlTarget>
) {
    private val forward = direction == ScrollDirection.DOWN || direction == ScrollDirection.RIGHT
    private fun position(row: ControlTarget) = if (direction.vertical) row.top - pane.top else row.left - pane.left

    fun fingerprint() = rows.map { Triple(it.rowName(), it.listRow?.index, position(it)) }.hashCode()
    fun contains(row: ControlTarget) = row.inside(pane)

    // Compare post-action samples only. An unrelated read-only counter may keep ticking.
    fun stable(previous: ControlScreen?, fresh: ControlScreen): Boolean {
        if (previous == null || previous.targets.size != fresh.targets.size ||
            previous.copy(targets = fresh.targets) != fresh) return false
        return previous.targets.indices.all { index ->
            val old = previous.targets[index]
            val now = fresh.targets[index]
            old == now || old.separateFrom(pane) && old.available && !old.actionable && !old.editor &&
                !old.checkable && !old.selected && old.caption == null && old.mediaDescription == null &&
                old.copy(label = now.label) == now && numbers.split(old.label) == numbers.split(now.label)
        }
    }

    fun moved(after: AgentScreen): Boolean {
        val current = after.source.targets.singleOrNull { it.node == pane.node } ?: return false
        if (current.copy(scrollActions = pane.scrollActions) != pane ||
            current.scrollActions.keys.none { it.vertical == direction.vertical }) return false
        if (after.source.targets.any { peer ->
                peer != current && peer.overlaps(pane) && !peer.below(pane) && !pane.below(peer) && peer !in source.targets
            }) return false
        val fresh = after.rowsIn(current)
        if (fresh.isEmpty() || rows.isEmpty()) return false
        // Android's collection row index describes the vertical axis only.
        fun firstIndex(items: List<ControlTarget>) = items.mapNotNull { row ->
            row.listRow?.takeIf { row.node.path.substringBeforeLast('.') == pane.node.path }
        }.minByOrNull { it.index }
        val oldIndex = firstIndex(rows)
        val newIndex = firstIndex(fresh)
        val indexChange = if (direction.vertical && oldIndex != null && newIndex != null && oldIndex.count == newIndex.count)
            newIndex.index - oldIndex.index else 0
        if (indexChange != 0 && (indexChange > 0) != forward) return false

        val previous = rows.associateBy { it.node }
        var shifted = 0
        for (row in fresh) {
            val old = previous[row.node] ?: continue
            if (old.label != row.label || old.right - old.left != row.right - row.left ||
                old.bottom - old.top != row.bottom - row.top) continue
            if (if (direction.vertical) old.left != row.left else old.top != row.top) continue
            val delta = position(old) - position(row)
            if (delta == 0) continue
            if ((delta > 0) != forward) return false
            shifted++
        }
        if (indexChange != 0 || shifted >= 2) return true
        val changed = rows.map { it.rowName() } != fresh.map { it.rowName() }
        val reverse = direction.opposite()
        val edge = reverse in current.scrollActions &&
            (reverse !in pane.scrollActions || direction !in current.scrollActions)
        return shifted == 1 && (changed || edge) || changed && edge
    }
}
