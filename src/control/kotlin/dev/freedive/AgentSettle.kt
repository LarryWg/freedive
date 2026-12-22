package dev.freedive

internal const val QUIET_TAP_MS = 900L
internal const val QUIET_EVENTS_MS = 600L

// Two equal reads a full interval apart confirm a settled screen. An early wake cannot shorten it.
internal class Steady {
    private var since = 0L

    fun wait(changed: Boolean, interval: Long, now: Long): Long {
        if (changed) since = now
        return if (changed) interval else (since + interval - now).coerceAtLeast(0)
    }
}

private val loadingClass = Regex("""ProgressBar|ProgressIndicator|WebView""")
private val stateClass = Regex("""Switch|CheckBox|ToggleButton|RadioButton|CheckedTextView|Chip""")

// A web page or spinner can still change without reporting it.
internal fun loadingView(className: CharSequence?) = className != null && loadingClass.containsMatchIn(className)

// A plain tap that changed no label can end before the full wait. Toggles, tabs and loading screens keep it.
internal fun canEndEarly(target: ControlTarget, screen: ControlScreen, sinceDispatch: Long, sinceEvent: Long) =
    sinceDispatch >= QUIET_TAP_MS && sinceEvent >= QUIET_EVENTS_MS && screen.idle &&
        target.checked == null && !target.selected && !target.node.navigationRole() &&
        target.node.className?.let(stateClass::containsMatchIn) != true && !screen.tabGroupContains(target) &&
        screen.tabRows.none { target.node in it }
