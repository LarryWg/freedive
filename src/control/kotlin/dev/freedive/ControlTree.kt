package dev.freedive

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.appwidget.AppWidgetHostView
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.Spanned
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo as Node
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction as Action
import android.view.accessibility.AccessibilityWindowInfo as Window
import java.text.DateFormatSymbols
import java.util.Locale

internal inline fun <T> AccessibilityService.withWindows(read: (List<Window>) -> T): T {
    val current = windows
    return try {
        read(current)
    } finally {
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 33) current.forEach { it.recycle() }
    }
}

internal sealed interface AgentDispatch {
    data object Sent : AgentDispatch
    data object Rejected : AgentDispatch
    data class Changed(val screen: ControlScreen) : AgentDispatch
}

internal data class AgentObservation(val screen: ControlScreen, val retried: Boolean)

private class StaleRead : RuntimeException()

internal class ControlTree(private val service: AccessibilityService) {
    private val lock = service.getSystemService(KeyguardManager::class.java)
    private val power = service.getSystemService(PowerManager::class.java)

    fun snapshot(): ControlScreen? = snapshot(null)

    fun snapshot(entry: VerifiedEntry?): ControlScreen? = inspect { screen, scan ->
        screen.takeIf { entry == null || scan.matches(entry.target, entry.text) }
    }

    fun agentSnapshot(source: SelectionSource, running: () -> Boolean): ControlScreen? =
        inspect(expectedSource = source, agent = true, running = running) { screen, _ -> screen }

    // Only observation can retry. Each check and each dispatch gets one complete scan.
    fun agentObservation(source: SelectionSource, running: () -> Boolean): AgentObservation? {
        var interrupted = false
        val first = inspect(expectedSource = source, agent = true, running = running, stale = { interrupted = true }) {
            screen, _ -> screen
        }
        if (first != null) return AgentObservation(first, false)
        if (!interrupted || !running() || selectionSource() != source) return null
        return agentSnapshot(source, running)?.let { AgentObservation(it, true) }
    }

    fun agentPerform(
        source: SelectionSource, target: ControlTarget, step: ControlStep, observed: ControlScreen, running: () -> Boolean
    ): AgentDispatch = inspect(expectedSource = source, agent = true, running = running) { current, scan ->
        if (!observed.stillMatches(current)) return@inspect AgentDispatch.Changed(current)
        if (current.targets.singleOrNull { it.node == target.node } != target) return@inspect AgentDispatch.Rejected
        if (step is ControlStep.Tap && !(if (step.hold) target.longClickable else target.clickable) ||
            step is ControlStep.Type && !target.editable ||
            step is ControlStep.Scroll && step.direction !in target.scrollActions) return@inspect AgentDispatch.Rejected
        val sent = scan.perform(target, step, running) { running() && selectionSource() == source && running() }
        if (sent) AgentDispatch.Sent else AgentDispatch.Rejected
    } ?: AgentDispatch.Rejected

    fun agentMatches(source: SelectionSource, entry: VerifiedEntry, running: () -> Boolean): Boolean =
        inspect(expectedSource = source, agent = true, running = running) { screen, scan ->
            !screen.requiresPerson() && scan.matches(entry.target, entry.text, screen.searchField)
        } == true

    fun agentSubmitSearch(source: SelectionSource, entry: VerifiedEntry, running: () -> Boolean): Boolean =
        inspect(expectedSource = source, agent = true, running = running) { screen, scan ->
            val field = screen.searchField ?: return@inspect false
            !screen.requiresPerson() && field.node == entry.target.node && scan.matches(entry.target, entry.text, field) &&
                scan.submit(field) { running() && selectionSource() == source && running() }
        } == true

    fun agentSubmitFocusedSearch(source: SelectionSource, observed: ControlScreen, running: () -> Boolean): Boolean =
        inspect(expectedSource = source, agent = true, running = running) { screen, scan ->
            val field = observed.searchField ?: return@inspect false
            observed.stillMatches(screen) && scan.submit(field) {
                running() && selectionSource() == source && running()
            }
        } == true

    fun selectedState(source: SelectionSource, label: String, running: () -> Boolean): Boolean? {
        if (!selectableLabel(label) || !running()) return null
        fun observe(): SelectionAnswer? {
            if (!running()) return null
            val probe = SelectionProbe(label)
            return inspect(expectedSource = source, selection = probe, running = running) { _, _ -> probe.answer() }
        }
        val first = observe() ?: return null
        return first.takeIf { running() && it == observe() }?.target?.selected
    }

    private val settingsPackage by lazy {
        val flags = android.content.pm.PackageManager.MATCH_SYSTEM_ONLY or android.content.pm.PackageManager.MATCH_DEFAULT_ONLY
        service.packageManager.resolveActivity(Intent(Settings.ACTION_SETTINGS), flags)
            ?.activityInfo?.packageName?.takeUnless { it == "android" }
    }

    fun isSettings(source: SelectionSource) = source.packageName == settingsPackage

    fun selectionSource() = source(allowSettings = false)

    // A user can leave Android Settings without granting any access to its controls.
    fun sessionSource() = source(allowSettings = true)

    fun launchWindow(): LaunchWindow {
        var inaccessible: Int? = null
        var waitingForRoot = false
        val destination = source(allowSettings = true) { id, missing ->
            inaccessible = id
            waitingForRoot = missing
        }
        return LaunchWindow(destination, inaccessible, waitingForRoot)
    }

    data class LaunchWindow(val destination: SelectionSource?, val inaccessible: Int?, val waitingForRoot: Boolean)

    private fun source(allowSettings: Boolean, blocked: ((Int, Boolean) -> Unit)? = null): SelectionSource? = try {
        active { window ->
            val root = window.root
            try {
                val pkg = root?.packageName?.toString()
                if (pkg != null && (if (pkg == settingsPackage) allowSettings else controlApp(pkg, service.packageName))) {
                    SelectionSource(window.id, pkg)
                } else {
                    blocked?.invoke(window.id, root == null)
                    null
                }
            } finally {
                @Suppress("DEPRECATION")
                if (Build.VERSION.SDK_INT < 33) root?.recycle()
            }
        }
    } catch (_: RuntimeException) {
        null
    }

    fun activeWindowId(): Int? = try {
        active { it.id }
    } catch (_: RuntimeException) {
        null
    }

    fun initialScreen(windowId: Int): ControlScreen? {
        // The overlay can invalidate Android's first read while it attaches.
        val screen = snapshot() ?: snapshot()
        return screen?.takeIf { it.windowId == windowId }
    }

    fun perform(
        screen: ControlScreen, step: ControlStep, entries: List<VerifiedEntry>, running: () -> Boolean
    ): Boolean {
        val target = screen.resolve(step) ?: return false
        return inspect { current, scan ->
            if (current != screen || !running() || !entries.all { scan.matches(it.target, it.text) }) return@inspect false
            if (step is ControlStep.Drag) drag(screen, scan, target, step, running)
            else scan.perform(target, step, running)
        } == true
    }

    fun agentDrag(
        origin: SelectionSource, screen: ControlScreen, from: ControlTarget, to: ControlTarget,
        running: () -> Boolean, unobscured: () -> Boolean
    ): Boolean = inspect(expectedSource = origin, agent = true, running = running) { current, scan ->
        screen.stillMatches(current) && current.canAgentDrag(from, to) &&
            drag(current, scan, from, ControlStep.Drag(from.label, to.label), running, origin, unobscured)
    } == true

    private fun drag(
        screen: ControlScreen, scan: ControlScan, source: ControlTarget, step: ControlStep.Drag,
        running: () -> Boolean, origin: SelectionSource? = null, unobscured: () -> Boolean = { true }
    ): Boolean {
        fun ready() = running() && (origin == null || selectionSource() == origin) && unobscured() && running()
        if (Build.VERSION.SDK_INT < 32 || screen.decision(step, false, false) != Decision.REVIEW) return false
        val target = screen.resolve(ControlStep.Point(step.destination)) ?: return false
        val node = scan.ready(source, running) ?: return false
        if (node.actionList.none { it.id == Action.ACTION_DRAG_START.id } ||
            node.actionList.any { it.id == Action.ACTION_DRAG_CANCEL.id }) return false
        if (!ready() || !node.performAction(Action.ACTION_DRAG_START.id)) return false
        var dropped = false
        try {
            // Android reveals drop actions only after the drag starts.
            dropped = inspect(expectedSource = origin, agent = origin != null, running = running) { current, fresh ->
                if (current != screen || !running()) return@inspect false
                val from = fresh.ready(source, running) ?: return@inspect false
                val to = fresh.ready(target, running) ?: return@inspect false
                from.actionList.any { it.id == Action.ACTION_DRAG_CANCEL.id } &&
                    to.actionList.any { it.id == Action.ACTION_DRAG_DROP.id } &&
                    ready() && to.performAction(Action.ACTION_DRAG_DROP.id)
            } == true
            return dropped
        } finally {
            if (!dropped && node.refresh() && node.windowId == screen.windowId &&
                node.key(source.node.path) == source.node && node.actionList.any { it.id == Action.ACTION_DRAG_CANCEL.id }) {
                node.performAction(Action.ACTION_DRAG_CANCEL.id)
            }
        }
    }

    fun observedAfter(before: ControlScreen, step: ControlStep, next: ControlStep?): ControlScreen? =
        inspect { current, scan ->
            when {
                !before.sameApp(current) -> current
                step is ControlStep.Type -> {
                    val field = before.resolve(step) ?: return@inspect null
                    current.takeIf { scan.matches(field, step.text) }
                }
                next != null -> current.takeIf { before.canContinue(step, next, it) }
                else -> current.takeUnless { it == before }
            }
        }

    private fun <T> inspect(
        expectedSource: SelectionSource? = null, selection: SelectionProbe? = null,
        agent: Boolean = false, running: () -> Boolean = { true }, stale: (() -> Unit)? = null,
        read: (ControlScreen, ControlScan) -> T
    ): T? {
        if (!running()) return null
        val nodes = mutableListOf<Node>()
        return try {
            val fresh = Build.VERSION.SDK_INT >= 33 && service.clearCache()
            val scan = active { window ->
                if (!running() || expectedSource != null && window.id != expectedSource.windowId) return@active null
                val root = window.root ?: return@active null
                nodes.add(root)
                val pkg = root.packageName?.toString() ?: return@active null
                if (pkg == settingsPackage || !controlApp(pkg, service.packageName) ||
                    expectedSource != null && pkg != expectedSource.packageName) return@active null
                val bounds = Rect().also(window::getBoundsInScreen)
                ControlScan(pkg, window.id, nodes, fresh, selection, running, agent, service,
                    personal = agent && FormProfile.current.inUse) {
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                        .resolveActivity(service.packageManager)?.packageName == pkg
                }.apply { visit(root, "0", bounds, true) }
            } ?: return null
            val screen = scan.screen()
            if (Build.VERSION.SDK_INT >= 33) service.clearCache()
            if (!running()) return null
            if (expectedSource != null) {
                if (selectionSource() != expectedSource) return null
            } else if (active { it.id } != screen.windowId) return null
            if (!running()) return null
            read(screen, scan)
        } catch (_: StaleRead) {
            stale?.invoke()
            null
        } catch (_: RuntimeException) {
            // Android can invalidate a window at any point during a read.
            null
        } finally {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 33) nodes.forEach { it.recycle() }
        }
    }

    private fun <T> active(read: (Window) -> T): T? {
        if (!power.isInteractive || lock.isKeyguardLocked || lock.isDeviceLocked) return null
        return service.withWindows { windows ->
            val window = windows.singleOrNull {
                it.displayId == Display.DEFAULT_DISPLAY && (it.isActive || it.isFocused) &&
                    it.type != Window.TYPE_ACCESSIBILITY_OVERLAY && it.type != Window.TYPE_INPUT_METHOD
            } ?: return null
            if (window.type != Window.TYPE_APPLICATION || window.isInPictureInPictureMode) return null
            read(window)
        }
    }
}

// Native nodes live only for the duration of one read.
internal class ControlScan(
    private val pkg: String,
    private val windowId: Int,
    private val nodes: MutableList<Node>,
    private val fresh: Boolean,
    private val selection: SelectionProbe? = null,
    private val running: () -> Boolean = { true },
    private val agent: Boolean = false,
    private val service: AccessibilityService? = null,
    private val personal: Boolean = false,
    isHome: () -> Boolean
) {
    private val home by lazy(LazyThreadSafetyMode.NONE, isHome)
    private val opaqueRegions = mutableListOf<ControlTarget>()
    private var visionSafe = agent
    private var needsUser = false
    private val editorSizes = mutableListOf<Int>()
    private val deadline = SystemClock.elapsedRealtime() + 2_000
    private val targets = mutableListOf<ControlTarget>()
    private val byId = mutableMapOf<ControlNode, Node>()
    private val linkedLabels = mutableSetOf<Node>()
    private var visibleNodes: Set<Node>? = null
    private val tabGroups = mutableMapOf<SelectionCollection, MutableList<SelectionEvidence?>>()
    private val maskedRows = mutableSetOf<SelectionCollection>()
    private val maskedTabs = mutableListOf<Node>()

    fun screen(): ControlScreen {
        val uncovered = targets.outsideRegions(opaqueRegions)
        val visible = if (maskedTabs.isEmpty()) uncovered else {
            // Compare names locally. A hidden tab must not make a duplicate look unique.
            val names = maskedTabs.flatMap { listOf(it.text, it.hintText, it.contentDescription) }
                .mapNotNull(::controlLabel)
            uncovered.map { row ->
                if (names.any { it.equals(row.label, true) }) row.copy(available = false) else row
            }
        }
        if (agent) {
            // A clipped subtree can still be referenced by a visible control.
            val readable = visible.filter { it.available }.mapNotNullTo(mutableSetOf()) { byId[it.node] }
            require(readable.containsAll(linkedLabels))
            visibleNodes = readable
        }
        val search = if (agent && !needsUser && service != null && Build.VERSION.SDK_INT >= 33) {
            visible.singleOrNull { it.editor && it.available && !it.editable && byId[it.node]?.isFocused == true }
                ?.let { target -> service.searchField(byId.getValue(target.node), target.node) }
        } else null
        val tabs = tabGroups.mapNotNull { (group, cells) ->
            val peers = group.complete(cells)
            if (group in maskedRows && peers == null) throw StaleRead()
            peers?.map { it.node }
        }
        return ControlScreen(pkg, windowId, visible, visionSafe, editorSizes.toList(), needsUser, search, tabs)
    }

    fun visit(node: Node, path: String, clip: Rect, enabled: Boolean, collection: SelectionCollection? = null) {
        // A truncated tree could hide another match.
        require(running() && nodes.size <= 512 && path.length <= 96)
        if (SystemClock.elapsedRealtime() >= deadline) throw StaleRead()
        // Android 16 can mark a visible row hidden even after clearing the cache.
        if ((!fresh || !node.isVisibleToUser) && !node.refresh()) throw StaleRead()
        if (!node.isVisibleToUser) return
        val widget = agent && isAgentWidget(pkg, node.packageName?.toString(), node.className) { home }
        val id = node.key(path)
        val tabRow = collection?.takeIf {
            agent && selection == null && it.rows == 1 && it.columns > 1
        }
        val tab = tabRow != null && !widget && id.navigationRole()
        val opaque = checkPrivacy(node, widget, if (tab) id else null) || widget
        if (opaque) visionSafe = false
        val bounds = Rect().also(node::getBoundsInScreen)
        val visible = Rect(bounds)
        if (!visible.intersect(clip)) {
            if (opaque && !widget) throw StaleRead()
            return
        }
        val active = enabled && node.isEnabled
        val available = active && clip.contains(bounds)
        val region = if (opaque) id.opaqueRegion(visible.left, visible.top, visible.right, visible.bottom) else null
        if (tabRow != null) {
            // Only the anonymous cell position of a masked tab counts toward the row.
            if (opaque && !widget) {
                maskedRows.add(tabRow)
                maskedTabs.add(node)
                if (verificationCue(node.text) || verificationCue(node.hintText) ||
                    verificationCue(node.contentDescription)) needsUser = true
            }
            val cell = if (tab && node.actionLabel(Node.ACTION_CLICK)?.safeActionLabel() != false) {
                selectionCell(node, region?.node ?: id, bounds, available, tabRow)
            } else null
            tabGroups.getOrPut(tabRow) { mutableListOf() }.add(cell)
        }
        if (region != null) {
            require(targets.size < 160)
            opaqueRegions.add(region)
            targets.add(region)
            return
        }
        if (selection != null) {
            // An observation creates no actionable targets and does not change the normal scan.
            if (node.isEditor()) {
                checkEditorLabels(node.hintText, node.contentDescription, associatedLabel(node), personal)
                return
            }
            if (node.collectionItemInfo != null) {
                selection.record(listOf(node.text, node.contentDescription, node.hintText, associatedLabel(node)),
                    collection, selectionCell(node, id, bounds, available, collection))
            }
            val children = if (node.collectionInfo == null) collection else singleChoice(node, id)
            visitChildren(node, path, visible, active, children)
            return
        }
        val row = describe(node, id, bounds, available)
        byId[id] = node
        val index = targets.size
        // Keep unreadable siblings in the count when evaluating a container.
        val named = row.editor || !node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank() ||
            !node.hintText.isNullOrBlank() || row.label.isNotEmpty()
        if (named || row.actionable || row.checked != null) {
            require(index < 160)
            targets.add(row)
        }
        if (row.editor) return
        visitChildren(node, path, visible, active, if (agent) singleChoice(node, id) else null)

        // Many Android rows expose a title inside an otherwise unnamed button.
        if (!named && (row.clickable || row.longClickable)) {
            val children = targets.subList(index + 1, targets.size)
            val title = controlCaption(children) ?: return
            targets[index] = row.copy(label = title.label, caption = title.node)
            children.removeAt(0)
        }
    }

    private fun visitChildren(
        node: Node, path: String, clip: Rect, active: Boolean, collection: SelectionCollection? = null
    ) {
        for (i in 0 until node.childCount) {
            require(running())
            val child = node.getChild(i) ?: throw StaleRead()
            nodes.add(child)
            visit(child, "$path.$i", clip, active, collection)
        }
    }

    private fun singleChoice(node: Node, id: ControlNode): SelectionCollection? {
        val info = node.collectionInfo ?: return null
        if (info.selectionMode != Node.CollectionInfo.SELECTION_MODE_SINGLE || info.rowCount < 1 ||
            info.columnCount < 1) return null
        return SelectionCollection(id, info.rowCount, info.columnCount)
    }

    private fun selectionCell(
        node: Node, id: ControlNode, bounds: Rect, available: Boolean, collection: SelectionCollection?
    ): SelectionEvidence? {
        if (collection == null) return null
        val item = node.collectionItemInfo ?: return null
        val valid = available && !node.isHeading && item.rowSpan == 1 && item.columnSpan == 1 &&
            item.rowIndex in 0 until collection.rows && item.columnIndex in 0 until collection.columns &&
            item.isSelected == node.isSelected
        return if (valid) SelectionEvidence(
            id, collection, item.rowIndex, item.columnIndex,
            listOf(bounds.left, bounds.top, bounds.right, bounds.bottom), node.isSelected
        ) else null
    }

    // Return true only for a region whose contents and controls must be omitted.
    private fun checkPrivacy(node: Node, widget: Boolean = false, item: ControlNode? = null): Boolean {
        require(node.windowId == windowId && (widget || node.packageName?.toString() == pkg))
        require(!node.isPassword && !privateInput(node.inputType, personal) &&
            !privateControl(node.className?.toString()))
        if (Build.VERSION.SDK_INT >= 34) require(!node.isAccessibilityDataSensitive)
        // Contact fields keep their names but never appear in an image.
        if (personalInput(node.inputType)) visionSafe = false
        val name = node.viewIdResourceName?.substringAfterLast('/')
        if (!privateControl(name)) return false
        if (item != null && node.collectionItemInfo != null && !node.isEditor() && item.canMaskNavigationId()) return true
        require(personal && !secretControl(name))
        visionSafe = false
        return false
    }

    private fun describe(node: Node, id: ControlNode, bounds: Rect, available: Boolean): ControlTarget {
        val actions = node.actionList.map { it.id }
        val editor = node.isEditor(actions)
        val empty = editor && emptyEditor(node.text, node.hintText, node.isShowingHintText)
        val associated = associatedLabel(node)
        // A filtered or ambiguous label can still be a verification prompt.
        if (agent && (!editor && verificationCue(node.text) || verificationCue(node.contentDescription) ||
                verificationCue(node.hintText) || verificationCue(associated))) {
            needsUser = true
        }
        val label = if (!agent || editor) {
            node.controlName(editor, empty, associated, personal)
        } else {
            val names = listOfNotNull(node.text, node.contentDescription, node.hintText, associated)
                .filter { it.isNotBlank() }
            val safe = names.map { controlLabel(it, personal) }
            // Keep ambiguous controls out of the action list, without losing the whole screen.
            if (safe.any { it == null } && !node.hasOnlyImageTimestamp(names)) visionSafe = false
            safe.firstOrNull()?.takeIf { first -> safe.all { first.equals(it, true) } }
        }
        if (needsUser || editor && (!empty || label == null) || privateControl(label)) visionSafe = false
        if (agent && editor) editorSizes += if (empty) 0 else node.text?.length ?: 0
        val click = node.actionLabel(Node.ACTION_CLICK)
        val hold = node.actionLabel(Node.ACTION_LONG_CLICK)
        val safeClick = click?.safeActionLabel() != false
        val safeHold = hold?.safeActionLabel() != false
        return ControlTarget(
            label.orEmpty(), id, bounds.left, bounds.top, bounds.right, bounds.bottom,
            available = available && safeClick,
            clickable = !editor && node.isClickable && Node.ACTION_CLICK in actions,
            longClickable = !editor && node.isLongClickable && Node.ACTION_LONG_CLICK in actions && safeHold,
            clickAction = click?.takeIf { safeClick },
            holdAction = hold?.takeIf { safeHold },
            editor = editor,
            editorFocused = editor && node.isFocused,
            editable = empty && node.isEditable && (node.isFocused || Node.ACTION_FOCUS in actions) &&
                (Node.ACTION_SET_TEXT in actions || agent && Build.VERSION.SDK_INT >= 33),
            checked = node.isChecked.takeIf { node.isCheckable },
            selected = node.isSelected,
            draggable = Build.VERSION.SDK_INT >= 32 && !editor &&
                (Action.ACTION_DRAG_START.id in actions || Action.ACTION_DRAG_CANCEL.id in actions),
            scrollActions = if (!editor && node.isScrollable) scrollActions(actions) else emptyMap()
        )
    }

    private fun associatedLabel(node: Node): CharSequence? {
        val label = node.labeledBy ?: return null
        nodes.add(label)
        if (!label.refresh()) throw StaleRead()
        checkPrivacy(label)
        require(!agent || !isWidgetHost(label.className))
        require(label.isVisibleToUser && !label.isEditor())
        if (agent) {
            require(visibleNodes?.contains(label) != false)
            linkedLabels.add(label)
        }
        return requireNotNull(controlName(label.text, label.hintText, label.contentDescription, null, personal = personal))
    }

    private fun refreshed(id: ControlNode): Node {
        val node = byId.getValue(id)
        require(node.refresh() && node.key(id.path) == id)
        require(node.isVisibleToUser && node.isEnabled)
        checkPrivacy(node)
        return node
    }

    fun ready(target: ControlTarget, running: () -> Boolean): Node? {
        if (!target.available) return null
        val node = refreshed(target.node)
        val bounds = Rect().also(node::getBoundsInScreen)
        val current = if (target.caption == null) {
            describe(node, target.node, bounds, true)
        } else {
            // A newly added sibling can make the previous caption ambiguous.
            val subtree = ControlScan(pkg, windowId, nodes, fresh = false, agent = agent, running = running,
                personal = personal) { home }
            subtree.visit(node, target.node.path, bounds, true)
            subtree.targets.firstOrNull()
        }
        return node.takeIf { current == target && SystemClock.elapsedRealtime() < deadline && running() }
    }

    fun perform(
        target: ControlTarget, step: ControlStep, running: () -> Boolean, focused: () -> Boolean = running
    ): Boolean {
        val node = ready(target, running) ?: return false
        if (needsUser || !focused()) return false
        return when (step) {
            is ControlStep.Tap -> node.performAction(if (step.hold) Node.ACTION_LONG_CLICK else Node.ACTION_CLICK)
            is ControlStep.TapAt -> node.performAction(Node.ACTION_CLICK)
            is ControlStep.Numbered -> !step.point && node.performAction(Node.ACTION_CLICK)
            is ControlStep.Type -> enter(node, target, step.text, focused)
            is ControlStep.Scroll -> node.performAction(target.scrollActions.getValue(step.direction))
            else -> false
        }
    }

    private fun enter(node: Node, target: ControlTarget, text: String, focused: () -> Boolean): Boolean {
        if (!target.editable || !text.isVisibleValue(MAX_ENTRY) || privateControl(text, personal)) return false
        if (node.maxTextLength >= 0 && text.length > node.maxTextLength) return false
        if (service == null) return false
        return service.enterText(node, text, agent, personal, focused) {
            val current = refreshed(target.node)
            val empty = emptyEditor(current.text, current.hintText, current.isShowingHintText)
            val name = current.controlName(true, empty, associatedLabel(current), personal)
            if ((empty || name != null) && name.orEmpty() != target.label) return@enterText false
            if (!current.hintText.isNullOrBlank() && name == null) return@enterText false
            current.isEditable && (current.maxTextLength < 0 || text.length <= current.maxTextLength) &&
                !needsUser && running()
        }
    }

    fun submit(field: SearchField, focused: () -> Boolean): Boolean {
        if (service == null || Build.VERSION.SDK_INT < 33 || !focused()) return false
        return service.submitSearch(byId.getValue(field.node), field, focused) {
            val node = refreshed(field.node)
            checkEditorLabels(node.hintText, node.contentDescription, associatedLabel(node), personal)
        }
    }

    fun matches(target: ControlTarget, expected: String, search: SearchField? = null): Boolean {
        val current = targets.singleOrNull { it.node == target.node } ?: return false
        val focusedSearch = target.editor && current.editor && current.available && search?.node == target.node
        if (!focusedSearch && !target.matchesAfterEntry(current)) return false
        val node = refreshed(target.node)
        val bounds = Rect().also(node::getBoundsInScreen)
        if (bounds != Rect(current.left, current.top, current.right, current.bottom)) return false
        if (node.hintText?.isNotBlank() == true && controlLabel(node.hintText, personal) != target.label) return false
        return node.isEditable && !node.isShowingHintText && node.text?.toString() == expected
    }
}

// Some photo viewers expose the capture date in a description, outside the pixels.
private val imageTimestamp = Regex(
    """\b(?:\p{L}{3,12} [0-3]?\d,?|[0-3]?\d \p{L}{3,12}) (?:19|20)\d{2},? (?:[01]?\d|2[0-3]):[0-5]\d:[0-5]\d(?: [AP]M)?$""",
    RegexOption.IGNORE_CASE
)

internal fun Node.hasOnlyImageTimestamp(names: List<CharSequence>): Boolean {
    if (className?.toString() != "android.widget.ImageView" || names.size != 1 || !text.isNullOrBlank()) return false
    val description = contentDescription ?: return false
    if (description is Spanned && description.hasAmbiguousFormatting()) return false
    if (privateControl(description.toString())) return false
    val date = imageTimestamp.find(description) ?: return false
    val month = date.value.dropWhile { !it.isLetter() }.takeWhile(Char::isLetter)
    if (listOf(Locale.getDefault(), Locale.ENGLISH).none { locale ->
            val symbols = DateFormatSymbols.getInstance(locale)
            (symbols.months + symbols.shortMonths).any { it.equals(month, true) }
        }) return false
    // Omit the description from the model. Every other part still passes normal filtering.
    return controlLabel(description.substring(0, date.range.first) + "image") != null
}

// Pixel Launcher reports its own host class above another app's widget content.
internal fun isWidgetHost(className: CharSequence?) = when (className?.toString()) {
    AppWidgetHostView::class.java.name, "com.android.launcher3.widget.LauncherAppWidgetHostView" -> true
    else -> false
}

// Some launchers expose a widget provider's first child without the host view.
internal inline fun isAgentWidget(pkg: String, owner: String?, className: CharSequence?, home: () -> Boolean) =
    if (owner == pkg) isWidgetHost(className) else !owner.isNullOrBlank() && home()

internal fun List<ControlTarget>.outsideRegions(regions: List<ControlTarget>): List<ControlTarget> {
    if (regions.isEmpty()) return toList()
    return map { row ->
        val covered = row.available && regions.any {
            it.left < row.right && it.right > row.left && it.top < row.bottom && it.bottom > row.top
        }
        if (covered) row.copy(available = false) else row
    }
}

// A hidden region can intercept touches and invalidate a sibling caption.
internal fun ControlNode.opaqueRegion(left: Int, top: Int, right: Int, bottom: Int) =
    ControlTarget("", ControlNode(path, source, null, null, null), left, top, right, bottom, available = false, clickable = true)

private fun Node.key(path: String) = ControlNode(
    path, hashCode(), className?.toString(), viewIdResourceName,
    if (Build.VERSION.SDK_INT >= 33) uniqueId else null
)

private fun Node.isEditor(actions: List<Int> = actionList.map { it.id }) =
    isControlEditor(isEditable, inputType, className?.toString(), actions)

// Keep a missing action label distinct from a label rejected by the privacy filter.
private fun Node.actionLabel(action: Int) = actionList.firstOrNull { it.id == action }?.label
    ?.takeUnless { it.isBlank() }?.let { controlLabel(it).orEmpty() }

internal fun isControlEditor(editable: Boolean, inputType: Int, className: String?, actions: List<Int>) =
    editable || inputType != 0 || className?.contains("EditText") == true || Node.ACTION_SET_TEXT in actions

private fun scrollActions(actions: List<Int>): Map<ScrollDirection, Int> = buildMap {
    if (Action.ACTION_SCROLL_UP.id in actions) put(ScrollDirection.UP, Action.ACTION_SCROLL_UP.id)
    if (Action.ACTION_SCROLL_DOWN.id in actions) put(ScrollDirection.DOWN, Action.ACTION_SCROLL_DOWN.id)
    if (Action.ACTION_SCROLL_LEFT.id in actions) put(ScrollDirection.LEFT, Action.ACTION_SCROLL_LEFT.id)
    if (Action.ACTION_SCROLL_RIGHT.id in actions) put(ScrollDirection.RIGHT, Action.ACTION_SCROLL_RIGHT.id)
    if (isEmpty()) {
        if (Node.ACTION_SCROLL_FORWARD in actions) put(ScrollDirection.DOWN, Node.ACTION_SCROLL_FORWARD)
        if (Node.ACTION_SCROLL_BACKWARD in actions) put(ScrollDirection.UP, Node.ACTION_SCROLL_BACKWARD)
    }
}

internal fun Node.controlName(editor: Boolean, empty: Boolean, associated: CharSequence?, personal: Boolean = false) =
    controlName(if (editor) null else text, hintText, contentDescription, associated, editor, empty, personal)
