package dev.freedive

import android.content.Context
import androidx.core.content.edit

internal data class AgentLimits(val turns: Int, val runMs: Long, val reviewMs: Long)

// Presets instead of free numbers. Waits and retries stay fixed.
internal enum class TaskLength(val limits: AgentLimits, val title: Int, val detail: Int, val viewId: Int) {
    SHORT(AgentLimits(AGENT_TURN_LIMIT, 240_000L, 25_000L), R.string.task_short, R.string.task_short_detail, R.id.task_short),
    LONG(AgentLimits(40, 480_000L, 60_000L), R.string.task_long, R.string.task_long_detail, R.id.task_long),
    EXTENDED(AgentLimits(60, 900_000L, 120_000L), R.string.task_extended, R.string.task_extended_detail,
        R.id.task_extended);

    companion object {
        fun saved(name: String?) = entries.firstOrNull { it.name == name } ?: SHORT
    }
}

internal var Context.taskLength: TaskLength
    get() = TaskLength.saved(getSharedPreferences("control_options", Context.MODE_PRIVATE).getString("task_length", null))
    set(value) = getSharedPreferences("control_options", Context.MODE_PRIVATE).edit {
        putString("task_length", value.name)
    }
