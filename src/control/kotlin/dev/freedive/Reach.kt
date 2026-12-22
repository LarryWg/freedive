package dev.freedive

import android.content.Context
import androidx.core.content.edit

internal const val REACH_MAX = 12

internal var Context.reachLeft: Boolean
    get() = getSharedPreferences("control_options", Context.MODE_PRIVATE).getBoolean("reach_left", false)
    set(value) = getSharedPreferences("control_options", Context.MODE_PRIVATE).edit {
        putBoolean("reach_left", value)
    }

private val reachPhrases = setOf(
    "bring it down", "bring it closer", "bring the top down", "bring controls down", "within reach",
    "one handed", "one handed mode", "reach mode", "单手", "单手模式", "单手操作", "够不着"
)

internal fun isReachRequest(text: String) = text.trim().trimEnd('.', '!', '?', '。', '！', '？')
    .lowercase().replace('-', ' ').replace(Regex("""\s+"""), " ") in reachPhrases

// The top of the screen, plus the middle band on the side away from the thumb.
internal data class ReachZone(val left: Int, val top: Int, val right: Int, val bottom: Int, val leftHanded: Boolean) {
    fun far(target: ControlTarget): Boolean {
        val x = (target.left + target.right) / 2
        val y = (target.top + target.bottom) / 2
        if (x !in left until right || y !in top until bottom) return false
        val height = bottom - top
        if (y < top + height * 45 / 100) return true
        val middle = (left + right) / 2
        return (if (leftHanded) x >= middle else x < middle) && y < top + height * 65 / 100
    }
}

// Only controls that Quick navigation could tap directly. Anything else stays on the screen.
internal fun ControlScreen.reachItems(zone: ReachZone, row: Int): List<AgentItem> {
    if (requiresPerson()) return emptyList()
    val counts = targets.groupingBy { it.label.lowercase() }.eachCount()
    return targets.filter { target ->
        target.available && target.clickable && !target.editor && !target.selected && target.checked == null &&
            target.caption == null && controlLabel(target.label) == target.label &&
            counts[target.label.lowercase()] == 1 && zone.far(target) && !target.label.riskyControl() &&
            AgentItem(0, target.label, target).tapDecision("", screen = this) == Decision.DIRECT
    }.sortedWith(compareBy({ (it.top + it.bottom) / 2 / row.coerceAtLeast(1) }, { it.left }))
        .take(REACH_MAX)
        .mapIndexed { index, target -> AgentItem(index + 1, target.label, target) }
}

internal enum class ReachCheck { TAP, REFRESH, CLOSE }

internal fun ControlScreen.reachCheck(fresh: ControlScreen?, target: ControlTarget) = when {
    fresh != null && !sameApp(fresh) -> ReachCheck.CLOSE
    !stillMatches(fresh) || fresh?.targets?.singleOrNull { it.node == target.node } != target -> ReachCheck.REFRESH
    else -> ReachCheck.TAP
}
