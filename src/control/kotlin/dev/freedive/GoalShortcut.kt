package dev.freedive

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Bundle
import android.widget.EditText
import android.widget.TextView

internal fun goalShortcut(context: Context, text: String): ShortcutInfo = ShortcutInfo.Builder(
    context, "goal-" + Integer.toHexString(text.hashCode())
)
    .setShortLabel(text.take(24))
    .setLongLabel(text.take(48))
    .setIcon(Icon.createWithResource(context, R.mipmap.ic_freedive))
    .setIntent(Intent(ACTION_ASK_PIP).setClassName(context, INBOUND_ALIAS).putExtra(EXTRA_GOAL, text))
    .build()

// Saves a goal as a Home screen shortcut. Opening it fills the box like any other app would.
class GoalShortcut : Activity() {
    private lateinit var goal: EditText
    private lateinit var status: TextView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        preparePipWindow()
        with(ControlViews(this)) {
            setContentView(page {
                header(R.string.goal_shortcut) { finish() }
                line(label(R.string.goal_shortcut_help), 12)
                goal = field(R.string.pip_prompt, R.id.goal_shortcut_text)
                line(goal, 16)
                status = label(size = 15, color = primaryText)
                line(status, 8)
                line(button(R.string.goal_shortcut_add, R.id.goal_shortcut_add, mint).apply {
                    setOnClickListener { add() }
                }, 12)
            })
        }
        goal.requestFocus()
    }

    private fun add() {
        val text = inboundGoal(goal.text) ?: return status.setText(R.string.model_invalid)
        val info = goalShortcut(this, text)
        val shortcuts = getSystemService(ShortcutManager::class.java)
        if (intent.action == Intent.ACTION_CREATE_SHORTCUT) {
            // Launchers read the pin request. Automation apps still read the older extras.
            @Suppress("DEPRECATION")
            val result = (shortcuts.createShortcutResultIntent(info) ?: Intent())
                .putExtra(Intent.EXTRA_SHORTCUT_INTENT, info.intent)
                .putExtra(Intent.EXTRA_SHORTCUT_NAME, text.take(24))
                .putExtra(Intent.EXTRA_SHORTCUT_ICON_RESOURCE,
                    Intent.ShortcutIconResource.fromContext(this, R.mipmap.ic_freedive))
            setResult(RESULT_OK, result)
            finish()
        } else if (shortcuts.isRequestPinShortcutSupported && shortcuts.requestPinShortcut(info, null)) {
            finish()
        } else status.setText(R.string.goal_shortcut_unsupported)
    }
}
