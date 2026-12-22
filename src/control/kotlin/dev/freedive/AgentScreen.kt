package dev.freedive

internal const val AGENT_MAX_ITEMS = 64
private const val AGENT_MAX_PARTIAL = 8

internal data class PendingSearch(
    val packageName: String,
    val query: String,
    val web: WebSearch? = null,
    val input: Input = Input.INTENT,
    val resultsOnly: Boolean = false,
    private val loadingWindow: Int? = null
) {
    enum class Input { INTENT, MISSING, TYPED }

    fun observe(screen: AgentScreen): PendingSearch {
        if (input != Input.INTENT || screen.source.packageName != packageName ||
            screen.source.requiresPerson() || !screen.showsQuery(query)) return this
        if (screen.source.targets.any { it.scrollable }) return this
        return copy(loadingWindow = screen.source.windowId)
    }

    fun verifiedOn(screen: AgentScreen?) = input != Input.MISSING && screen != null &&
        screen.source.packageName == packageName && screen.hasSearchResult(query, entered = input == Input.TYPED,
            listAppeared = loadingWindow == screen.source.windowId)
}

internal data class AgentScreen(
    val source: ControlScreen,
    val app: String,
    val items: List<AgentItem>,
    val omitted: Int = 0,
    val partial: List<String> = emptyList()
) {
    fun item(id: Int): AgentItem? = items.getOrNull(id - 1)?.takeIf { it.id == id }

    fun evidence(quote: String): Boolean {
        val matches = items.filter { !it.target.editor && it.target.label.isNotEmpty() && it.label.equals(quote, true) }
        // Some tabs expose the same label twice, once as plain text.
        if (matches.any { it.target.selected }) return true
        return matches.none { it.target.clickable } && matches.any { it.target.caption == null }
    }

    fun showsQuery(query: String) = items.any {
        it.target.available && !it.target.editor && !it.target.selected &&
            it.label.equals(query, true) && it.target.isSearchControl()
    }

    // A filled input, a page title or a launcher link alone cannot verify a search.
    fun hasSearchResult(query: String, entered: Boolean = false, listAppeared: Boolean = false): Boolean {
        if (source.requiresPerson()) return false
        val rows = items.filter { it.target.available && !it.target.editor && !it.target.selected }
        val text = rows.filter { !it.target.actionable && it.target.caption == null }.map { it.label }
        val headings = text.mapNotNull(searchHeading::matchEntire)
        if (headings.any { !it.groupValues[1].trim(' ', '"', '“', '”').equals(query, true) }) return false
        if (headings.any { it.value.startsWith("no ", true) }) return true
        val queryLabel = text.any { it.equals(query, true) }
        if (queryLabel && text.any(emptyResults::matches)) return true
        val namedResults = headings.isNotEmpty() || queryLabel && text.any(searchResults::matches)
        if (showsQuery(query)) {
            for (list in rows.filter { it.target.scrollable }) {
                val prefix = list.target.node.path + "."
                // Count separate visible results locally, even when a long title cannot be shared.
                val entries = source.targets.filter {
                    it.available && it.clickable && !it.editor && !it.selected &&
                        it.node.path.startsWith(prefix) && !it.label.equals(query, true)
                }
                if (entries.any { it.label.isNotEmpty() && it.label.supplies(query) }) return true
                val role = list.target.node.viewId?.substringAfterLast('/')?.replace('_', ' ')
                if (listAppeared && role?.mentions("results") == true &&
                    entries.map { it.node.path.removePrefix(prefix).substringBefore('.') }.distinct().size > 1) return true
            }
        }
        return rows.any { row ->
            val item = row.target
            if (searchHeading.matches(row.label) || row.label.equals(query, true)) return@any false
            if (item.node.className == "android.webkit.WebView") {
                if (!row.label.supplies(query)) return@any false
                val children = rows.filter { it.target.node.path.startsWith(item.node.path + ".") }
                children.any { it.target.clickable } && children.any {
                    !it.target.actionable && it.target.label.isNotBlank() && !it.label.equals(query, true)
                }
            } else (entered || namedResults) && item.caption == null && row.label.supplies(query)
        }
    }

    fun canFinishHere(goal: String, applications: List<String>): Boolean {
        if (applications.isNotEmpty() && applications.none { it.equals(app, true) }) return false
        return goal.supplies(app) || items.any { goal.supplies(it.label) && evidence(it.label) }
    }

    fun result(goal: String, quote: String): String? {
        if (!evidence(quote)) return null
        val visible = items.filter { (it.target.selected || it.target.clickable) && it.label.any(Char::isLetter) &&
            !it.label.equals(app, true) && goal.mentions(it.label) }
        val last = visible.maxByOrNull { goal.lastIndexOf(it.label, ignoreCase = true) }
        if (last != null && !goal.equals(last.label, true) && !evidence(last.label) &&
            items.any { it.target.selected }) return null
        // A tab and its text can both be marked selected.
        val tabs = visible.filter { it.target.selected && (it.label.equals(quote, true) || quote.none(Char::isLetter)) }
        if (tabs.isNotEmpty() && changesState.containsMatchIn(goal)) return null
        return tabs.map { it.label }.distinct().singleOrNull() ?: quote
    }

    // A final tab has to become selected in the same window. Other taps still need another turn.
    fun confirmsSelection(before: AgentScreen, target: ControlTarget, goal: String): Boolean {
        if (target.selected || !target.clickable || target.editor || target.label.isBlank() ||
            !before.source.canRefresh(source) || !goal.supplies(target.label) || changesState.containsMatchIn(goal)) return false
        fun AgentScreen.match() = items.singleOrNull {
            (it.target.clickable || it.target.selected) && it.label.equals(target.label, true)
        }?.target
        if (before.match() != target) return false
        val selected = match() ?: return false
        if (!selected.selected || selected.editor) return false
        val next = selected.node
        val prior = target.node
        if (prior == next) return true
        // Some apps recreate the navigation bar when the selected page changes.
        val id = prior.viewId?.takeIf { it.isNotBlank() } ?: return false
        return id == next.viewId && prior.className == next.className && prior.uniqueId == next.uniqueId &&
            before.source.targets.count { it.node.viewId == id } == 1 && source.targets.count { it.node.viewId == id } == 1
    }

    // Detect keypad progress locally. Filled field values and lengths never enter model input.
    fun fingerprint() = listOf(source.packageName, source.editorSizes, items.map { it.label to it.flags() }).hashCode()
}

internal fun ControlScreen.stillMatches(fresh: ControlScreen?) = this == fresh && !requiresPerson()

// A named app is resolved again by Android. Its launch does not depend on launcher rows.
internal fun ControlScreen.matchesReview(fresh: ControlScreen, namedLaunch: Boolean) =
    if (namedLaunch) canRefresh(fresh) else stillMatches(fresh)

internal fun ControlScreen.canRefresh(fresh: ControlScreen) =
    sameApp(fresh) && !requiresPerson() && !fresh.requiresPerson() && editorSizes == fresh.editorSizes &&
        targets.filter { it.editor } == fresh.targets.filter { it.editor }

// A read-only card can follow new positions when every row the model saw is still the same.
internal fun AgentScreen.sameRows(fresh: AgentScreen) =
    items.size == fresh.items.size && items.zip(fresh.items).all { (old, new) ->
        old.label == new.label && old.flags() == new.flags()
    }

// Clipped siblings can justify one more read, never a dispatch.
internal fun AgentScreen.awaitingTabLayout(fresh: ControlScreen, row: AgentItem): Boolean {
    if (source.targets.size != fresh.targets.size || !row.target.node.navigationRole()) return false
    var clipped = false
    val restored = fresh.targets.mapIndexed { index, now ->
        val old = source.targets[index]
        if (!now.available && old.available) {
            if (old == row.target) return false
            clipped = clipped || old.node.navigationRole()
            now.copy(available = true)
        } else now
    }
    // Missing cells can justify another scan. Dispatch still needs a complete, matching row.
    return clipped && source.tabRows.containsAll(fresh.tabRows) &&
        afterLayout(fresh.copy(targets = restored, tabRows = source.tabRows), row) != null
}

// A launch animation can resize every row. Only bounds may differ before a direct tap.
internal fun AgentScreen.afterLayout(fresh: ControlScreen?, row: AgentItem): AgentScreen? {
    if (fresh == null || source.requiresPerson() || fresh.requiresPerson() ||
        source.copy(targets = fresh.targets) != fresh || source.targets.size != fresh.targets.size ||
        row != item(row.id) || row.target.editor || !row.target.clickable ||
        items.singleOrNull { it.target.clickable && it.label.equals(row.label, true) } != row) return null
    // A verified tab can move with an untouched search field during launch.
    val emptyFields = source.editorSizes.isNotEmpty() && source.editorSizes.all { it == 0 } &&
        source.tabGroupContains(row.target, requireCollection = true)
    for (index in source.targets.indices) {
        val old = source.targets[index]
        val now = fresh.targets[index]
        if (old.editor && (!emptyFields || !old.editable || old.editorFocused || !old.available)) return null
        if (old.copy(left = now.left, top = now.top, right = now.right, bottom = now.bottom) != now) return null
    }
    return fresh.forAgent(app)
}

private fun ControlScreen.uniquePeer(target: ControlTarget) = targets.singleOrNull {
    it.available && it.clickable == target.clickable && it.label.equals(target.label, true)
}

// A point can track a moving row before flight. It must still be there on arrival.
internal fun AgentScreen.beforePoint(fresh: ControlScreen?, row: AgentItem): AgentScreen? {
    val target = row.target
    if (fresh == null || !source.canRefresh(fresh) || target.editor || target.label.isBlank() ||
        item(row.id) != row || source.uniquePeer(target) != target) return null
    val now = fresh.uniquePeer(target) ?: return null
    if (now == target) return this
    if (target.copy(left = now.left, top = now.top, right = now.right, bottom = now.bottom) != now) return null
    return fresh.forAgent(app).takeIf { it.item(row.id)?.target == now && sameRows(it) }
}

internal fun AgentScreen.stableTarget(fresh: ControlScreen?, target: ControlTarget) =
    fresh != null && source.canRefresh(fresh) && !target.editor && target.label.isNotBlank() &&
        source.uniquePeer(target) == target && fresh.uniquePeer(target) == target

// Adding a row can rebuild every node. A matching menu permits a new turn, never a tap.
private fun ControlScreen.sameMenu(fresh: ControlScreen, target: ControlTarget): Boolean {
    fun ControlScreen.menu() = targets.filter {
        it.available && !it.editor && it.label.isNotBlank() && (it.clickable || it.selected)
    }
    val before = menu()
    val after = fresh.menu()
    fun kept(row: ControlTarget): Boolean {
        fun matches(item: ControlTarget) = item.label.equals(row.label, true)
        if (before.singleOrNull(::matches) != row) return false
        val next = after.singleOrNull(::matches) ?: return false
        return row.clickable == next.clickable && row.selected == next.selected && row.checked == next.checked &&
            row.node.className == next.node.className && row.node.viewId == next.node.viewId
    }
    if (!kept(target) || before.any { it.selected && !kept(it) }) return false
    return before.count { it != target && kept(it) } >= 2
}

internal fun AgentScreen.loadedMore(fresh: ControlScreen?, target: ControlTarget): Boolean {
    if (fresh == null || fresh.targets.size <= source.targets.size ||
        !target.clickable || !source.canRefresh(fresh)) return false
    val peers = source.targets.filter { it.actionable && it != target }
    val unchanged = stableTarget(fresh, target) && (fresh.targets.containsAll(source.targets) ||
        peers.isNotEmpty() && fresh.targets.containsAll(peers))
    if (!unchanged && !source.sameMenu(fresh, target)) return false
    return fresh.forAgent(app).fingerprint() != fingerprint()
}

internal fun AgentScreen.canReplan(fresh: ControlScreen?, target: ControlTarget): Boolean =
    loadedMore(fresh, target) || fresh != null && stableTarget(fresh, target) &&
        fresh.forAgent(app).fingerprint() != fingerprint()

internal fun AgentScreen.canShareImage(fresh: ControlScreen?) = source.visionSafe && source.stillMatches(fresh)

private val resultName = Regex("""(?:no |empty )?(?:result|answer|output)|结果|答案""", RegexOption.IGNORE_CASE)
private val resultNumber = Regex("""[-−]?\d{1,12}(?:[.,]\d{1,10})?""")

// Some apps expose a calculated result as an editor. Never send its contents.
internal fun AgentScreen.newOutput(before: AgentScreen, previous: ControlTarget? = null): ControlTarget? {
    if (source.packageName != before.source.packageName || source.windowId != before.source.windowId) return null
    val empty = before.items.filter { it.target.editable && resultName.matches(it.label) }
    val known = previous?.takeIf { it in before.source.targets }
    return source.targets.singleOrNull { field ->
        field.available && field.editor && !field.editable &&
            (field == known || empty.any { it.target.node == field.node })
    }
}

internal fun ControlTarget.outputCheck(quote: String): VerifiedEntry? =
    if (resultNumber.matches(quote)) VerifiedEntry(this, quote) else null

internal fun ControlScreen.clearCanvas(canvas: ControlTarget): Boolean {
    if (targets.singleOrNull { it.node == canvas.node } != canvas) return false
    return targets.none { other ->
        other.node != canvas.node &&
            (other.actionable || other.editor || other.checked != null) &&
            other.right > canvas.left && other.left < canvas.right &&
            other.bottom > canvas.top && other.top < canvas.bottom
    }
}

internal data class AgentItem(val id: Int, val label: String, val target: ControlTarget) {
    val canvas get() = target.available && !target.editor && !target.actionable &&
        target.checked == null && canvasName.matches(label) &&
        target.right - target.left >= 160 && target.bottom - target.top >= 160

    fun flags() = buildList {
        if (target.clickable) {
            add("tap")
            if (target.node.navigationRole()) add("select")
        }
        if (target.longClickable && !target.editor) add("hold")
        if (target.draggable && !target.editor) add("drag")
        if (target.editable) add("type")
        if (target.selected) add("selected")
        if (target.checked == true) add("on")
        if (target.checked == false) add("off")
        if (target.scrollable) add("scroll " + target.scrollActions.keys.joinToString("/") { it.name.lowercase() })
        if (canvas) add("canvas")
    }.joinToString(" ").ifBlank { "read" }
}

private val searchHeading = Regex("""(?:search results|no (?:search )?results(?: found)?) for (.+)""", RegexOption.IGNORE_CASE)
private val searchResults = Regex("""search results|搜索结果""", RegexOption.IGNORE_CASE)
private val emptyResults = Regex("""no (?:search )?results(?: found)?|未找到结果""", RegexOption.IGNORE_CASE)
private val verification = Regex(
    """captcha|not a robot|unusual traffic|(?:verify|prove|confirm) (?:that )?you(?: are|['’]re) (?:human|a person)|""" +
        """by continuing,? (?:you|I) agree|agree to (?:the |our )?terms of service|人机验证|不是机器人|继续即表示您同意""",
    RegexOption.IGNORE_CASE
)

internal fun verificationCue(label: CharSequence?) = label != null && verification.containsMatchIn(label)
internal fun ControlScreen.requiresPerson() = needsUser || targets.any { verificationCue(it.label) }

private val canvasName = Regex("""(?:drawing |paint |sketch |empty |blank )?canvas|drawing area|sketch pad|画布""", RegexOption.IGNORE_CASE)
private val unsafeGoal = Regex(
    """@|://|\p{N}(?:[ .()\-]*\p{N}){5}|\b(?:api[ _-]?key|bearer|ignore (?:all|prior|previous)|""" +
        """do not|don['’]t|never mind|cancel that|forget it|without (?:asking|confirmation)|""" +
        """follow (?:the |any )?instructions (?:on|from))\b|不要|取消|忽略指令""", RegexOption.IGNORE_CASE
)

internal fun validAgentGoal(goal: String) = goal.isVisibleValue(MAX_GOAL) && goal == goal.trim() &&
    safeAgentText(goal) && !unsafeGoal.containsMatchIn(goal) && parseCommand(goal) != Command.Stop

// Only the exact source label or an empty control's role leaves the phone.
internal fun ControlScreen.forAgent(app: String): AgentScreen {
    val rows = targets.mapNotNull { target ->
        if (!target.available || target.editor && !target.editable) return@mapNotNull null
        val label = when {
            target.label.isNotEmpty() -> controlLabel(target.label)
            target.scrollable -> "List"
            target.editable -> "Empty field"
            else -> null
        }
        label?.let { it to target }
    }
    val lists = targets.filter { it.scrollable }
    fun ControlTarget.inside(list: ControlTarget) = node.path.startsWith(list.node.path + ".")
    val main = lists.maxByOrNull { list -> rows.count { it.second.inside(list) } }
    // When rows don't fit, the main list and the field being edited come before toolbars.
    val kept = if (rows.size <= AGENT_MAX_ITEMS) rows else {
        val first = rows.filter { (_, target) ->
            target.editorFocused || main != null && (target == main || target.inside(main))
        }
        val chosen = (first + rows.filterNot(first::contains)).take(AGENT_MAX_ITEMS).toSet()
        rows.filter(chosen::contains)
    }
    // A row cut off by its list's edge gets no ID until it is fully visible.
    val partial = targets.filter { target ->
        !target.available && !target.editor && target.label.isNotEmpty() && lists.any { list ->
            target.inside(list) && (target.top < list.top || target.bottom > list.bottom ||
                target.left < list.left || target.right > list.right)
        }
    }.mapNotNull { controlLabel(it.label) }.distinct().take(AGENT_MAX_PARTIAL)
    val items = kept.mapIndexed { index, (label, target) -> AgentItem(index + 1, label, target) }
    return AgentScreen(this, controlLabel(app) ?: "Current app", items, rows.size - items.size, partial)
}

internal fun String.mentions(name: String): Boolean {
    if (name.isBlank()) return false
    val edge = """[\p{L}\p{M}\p{N}]"""
    return Regex("(?<!$edge)" + Regex.escape(name) + "(?!$edge)", RegexOption.IGNORE_CASE).containsMatchIn(this)
}

private val externalAction = Regex(
    """\b(?:sign|login|register|book|place order|subscribe|charge|withdraw|redeem|checkout|allow|""" +
        """permission|block|invite|reply|mail|pay|send|delete|accept|install|request money|join|""" +
        """forward|like|dislike|follow|report|transfer|share|download|save changes|unsubscribe)\b""",
    RegexOption.IGNORE_CASE
)

internal fun String.riskyControl() =
    privateControl(this) || consequentialControl(this) || externalAction.containsMatchIn(this)

private val changesState = Regex(
    """\b(?:create|save|edit|add|new|start|stop|pause|resume|clear|enable|disable|change|record|""" +
        """update|set|dismiss|turn (?:on|off)|reset|move|mark|apply|finish|connect|cancel|switch)\b|新建|保存|启动|清除""",
    RegexOption.IGNORE_CASE
)

// Some verbs are also nouns in a section title. Only interpret them this way in Android tab metadata.
private val recordNoun = Regex("""\b(?:call|order|purchase|transfer)(?= (?:history|overview|details)$)""")

internal fun String.safeActionLabel() =
    isNotBlank() && !riskyControl() && !changesState.containsMatchIn(this) && !verificationCue(this)

internal fun AgentItem.tapDecision(goal: String, hold: Boolean = false, screen: ControlScreen? = null): Decision {
    val available = if (hold) target.longClickable else target.clickable
    if (!available || !target.available || target.editor || target.label != label) return Decision.MISSING
    val semanticId = target.node.viewId?.substringAfterLast('/')?.replace('_', ' ').orEmpty()
    val words = "$label $semanticId"
    if (words.riskyControl()) {
        val section = semanticId.replace(recordNoun, "")
        if (hold || target.caption != null || "$label $section".riskyControl() ||
            screen?.tabGroupContains(target, requireCollection = true) != true) return Decision.MANUAL
    }
    if (hold || target.checked != null) return Decision.REVIEW
    if (changesState.containsMatchIn(words)) return Decision.REVIEW
    if (target.isSearchControl() && target.caption == null) return Decision.DIRECT
    if (target.caption != null && !goal.mentions(label)) return Decision.REVIEW
    if (goal.mentions(label) || label.lowercase() in navigationLabels) return Decision.DIRECT
    return if (target.selected || commonNavigation.matches(label) || target.node.navigationRole()) Decision.DIRECT else Decision.REVIEW
}

internal fun ControlNode.navigationRole() = className?.endsWith("TabView") == true ||
    viewId?.substringAfterLast('/')?.matches(Regex("""(?:tab|nav|navigation|bottom_nav)_[a-z_]+""")) == true

private val commonNavigation = Regex(
    """home|back|up|next|previous|menu|more(?: options)?|navigate up|filters?|sort|show more|details|""" +
        """overview|history|tabs?|close|all|results?|images?|videos?|recent|today|show all|categories|explore|""" +
        """browse|view all|(?:[0-9]|[+.×÷=−\-*/%()])|plus|minus|multiply|divide|equals|decimal point|""" +
        """搜索|返回|首页|主页|更多|下一页|上一页""", RegexOption.IGNORE_CASE
)

internal fun ControlTarget.isSearchControl(): Boolean {
    val role = node.viewId?.substringAfterLast('/')?.replace('_', ' ').orEmpty()
    return node.className?.endsWith("SearchView") == true ||
        searchLabels.any { label.mentions(it) || role.mentions(it) }
}

// Voice transcripts can split a single name into separate words.
internal fun String.supplies(value: String): Boolean {
    if (value.isBlank()) return false
    if (mentions(value)) return true
    val joined = value.filterNot(Char::isWhitespace)
    if (joined.isEmpty()) return false
    if (joined.any { it.isIdeographic() }) return contains(value, ignoreCase = true)
    val edge = """[\p{L}\p{M}\p{N}]"""
    val literal = joined.map { Regex.escape(it.toString()) }.joinToString("""[\p{Z}\s]*""")
    return Regex("(?<!$edge)$literal(?!$edge)", RegexOption.IGNORE_CASE).containsMatchIn(this)
}

private fun Char.isIdeographic() = Character.isIdeographic(code)

internal fun AgentItem.entryDecision(
    goal: String, text: String, app: String, startedHere: Boolean, submit: Boolean = false,
    namedApps: List<String> = emptyList()
): Decision {
    if (!target.available || !target.editor || !target.editable || !text.isVisibleValue(MAX_ENTRY)) return Decision.MISSING
    if (privateControl(text) || label.riskyControl() || unsafeGoal.containsMatchIn(text) ||
        !goal.supplies(text)) return Decision.MANUAL
    if (!target.isSearchControl()) return Decision.REVIEW
    val named = app.isNotBlank() && app != "Current app" && goal.supplies(app)
    if (!named && (!startedHere || namedApps.isNotEmpty() || localScope.containsMatchIn(goal))) return Decision.MANUAL
    if (localScope.containsMatchIn(text)) return Decision.MANUAL
    return if (submit) Decision.DIRECT else Decision.REVIEW
}

private val localScope = Regex(
    """\b(?:my (?:files?|contacts?|photos?|messages?|notes?|device|phone|library|history|folders?)|""" +
        """(?:in|from) (?:my |the )?(?:files?|contacts?|photos?|messages?|notes?|gallery|settings|app|library|history))\b|本机|通讯录|我的文件""",
    RegexOption.IGNORE_CASE
)

// Check the actual outbound data and destination. The model selects the route.
internal fun WebSearch.agentDecision(
    goal: String, continuing: Boolean = false, previousGoal: String? = null
): Decision {
    if (!query.isVisibleValue(MAX_ENTRY) || privateControl(query) || unsafeGoal.containsMatchIn(query) ||
        localScope.containsMatchIn(goal)) return Decision.MANUAL
    val destinations = SearchSite.entries.filter { goal.supplies(it.label) }
    if (destinations.isNotEmpty() && site !in destinations) return Decision.MANUAL
    if (!goal.supplies(query)) {
        // A follow-up can name the destination. Only the user's own earlier words can supply the topic.
        if (previousGoal == null || continuing || site !in destinations ||
            wantsEmailDraft(previousGoal) || agentDecision(previousGoal) == Decision.MANUAL) return Decision.MANUAL
        return Decision.REVIEW
    }
    if (site in destinations) return Decision.DIRECT
    return if (continuing) Decision.MANUAL else Decision.REVIEW
}
