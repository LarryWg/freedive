package dev.freedive

internal const val MAX_STEPS = 6
internal const val MAX_GOAL = 512
internal const val MAX_LABEL = 96
internal const val MAX_ENTRY = 200

internal enum class ScrollDirection { UP, DOWN, LEFT, RIGHT }

internal sealed interface ControlStep {
    data class Tap(val label: String, val hold: Boolean = false) : ControlStep
    data class TapAt(val x: Int, val y: Int) : ControlStep
    data class Numbered(val number: Int, val point: Boolean, val inspection: ControlScreen?) : ControlStep
    data class Drag(val source: String, val destination: String) : ControlStep
    data class Pinch(val label: String, val zoomIn: Boolean) : ControlStep
    data class DoubleTap(val label: String) : ControlStep
    data class Type(val label: String?, val text: String) : ControlStep
    data class Scroll(val direction: ScrollDirection) : ControlStep
    data class ScrollUntil(val direction: ScrollDirection, val label: String) : ControlStep
    data class Point(val label: String) : ControlStep
    data class ReadSelection(val label: String) : ControlStep
    data class ReadRow(val label: String, val durationOnly: Boolean = false) : ControlStep
    data class Search(val text: String) : ControlStep
    data class WaitFor(val label: String) : ControlStep
    data class Open(val destination: PhoneTask) : ControlStep
    data object Back : ControlStep
    data object Home : ControlStep
    data object Recents : ControlStep
    data object Inspect : ControlStep
    data object Stop : ControlStep
}

internal val ControlStep.isPoint get() = this is ControlStep.Point || this is ControlStep.Numbered && point

// An observation can finish a local plan but cannot trigger another step.
internal fun List<ControlStep>.validSequence(model: Boolean): Boolean {
    // One local lookup may finish by reading its own query, never another label or an action.
    val search = firstOrNull() as? ControlStep.Search
    if (search != null && size > 1) {
        return !model && size == 2 && get(1) == ControlStep.ReadRow(search.text) &&
            controlLabel(search.text) == search.text
    }
    return size in 1..MAX_STEPS && indices.all { index ->
        when (val step = get(index)) {
            is ControlStep.WaitFor -> !model && index == lastIndex && controlLabel(step.label) == step.label
            is ControlStep.ScrollUntil -> !model && size == 1 && controlLabel(step.label) == step.label
            is ControlStep.Numbered, is ControlStep.ReadRow, is ControlStep.ReadSelection, is ControlStep.Search -> !model && size == 1
            is ControlStep.Drag, is ControlStep.Pinch, is ControlStep.DoubleTap -> !model && size == 1
            is ControlStep.Type -> step.label != null || !model && size == 1
            is ControlStep.Tap, is ControlStep.Scroll, is ControlStep.TapAt -> true
            else -> size == 1
        }
    }
}
