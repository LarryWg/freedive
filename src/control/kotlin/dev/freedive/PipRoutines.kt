package dev.freedive

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.text.TextUtils
import android.text.style.TypefaceSpan
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.text.inSpans
import androidx.core.text.scale

internal fun Activity.askRoutineName(initial: String, action: Int, done: (String) -> Unit) = with(ControlViews(this)) {
    val name = field(R.string.routine_name, R.id.routine_name).apply {
        setText(initial)
        setSelection(text.length)
    }
    AlertDialog.Builder(this@askRoutineName)
        .setTitle(R.string.routine_name)
        .setView(column().apply {
            setPadding(dp(22), dp(8), dp(22), 0)
            line(name, 0)
        })
        .setPositiveButton(action) { _, _ -> name.text.toString().trim().takeIf { it.isNotEmpty() }?.let(done) }
        .setNegativeButton(android.R.string.cancel, null)
        .create().apply {
            window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            show()
        }
}

class PipRoutines : Activity() {
    private val ui by lazy { ControlViews(this) }
    private lateinit var shortcuts: Switch
    private lateinit var list: LinearLayout
    private lateinit var empty: TextView
    private var refreshing = false
    internal var details: AlertDialog? = null
        private set

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        preparePipWindow()
        with(ui) {
            shortcuts = Switch(context).apply {
                id = R.id.routine_shortcuts
                minHeight = dp(56)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                switchPadding = dp(16)
                background = ripple(Color.WHITE, 22)
                textSize = if (compact) 15f else 16f
                typeface = font
                setTextColor(primaryText)
                setLineSpacing(dp(3).toFloat(), 1f)
                text = itemText(R.string.routine_shortcuts, getString(R.string.routine_shortcuts_detail))
                isSaveEnabled = false
                filterTouchesWhenObscured = true
                setOnCheckedChangeListener { _, checked ->
                    if (refreshing) return@setOnCheckedChangeListener
                    routineShortcuts = checked
                    changeRoutines({ true }) { _, saved -> if (!isDestroyed) show(saved) }
                }
            }
            empty = label(R.string.routine_empty)
            list = column().apply { id = R.id.routine_list }
            setContentView(page {
                header(R.string.routine_title) { finish() }
                line(label(R.string.routine_intro, 15), 14)
                line(shortcuts, 14)
                line(empty, 20)
                line(list, 12)
            })
        }
    }

    override fun onResume() {
        super.onResume()
        refreshing = true
        shortcuts.isChecked = routineShortcuts
        refreshing = false
        loadRoutines { if (!isDestroyed) show(it) }
    }

    override fun onDestroy() {
        details?.dismiss()
        details = null
        super.onDestroy()
    }

    private fun steps(routine: Routine) = if (routine.steps.isEmpty()) getString(R.string.routine_goal_only)
        else resources.getQuantityString(R.plurals.routine_steps, routine.steps.size, routine.steps.size)

    private fun show(saved: List<Routine>): Unit = with(ui) {
        list.removeAllViews()
        empty.visibility = if (saved.isEmpty()) View.VISIBLE else View.GONE
        for (routine in saved) {
            list.line(option(R.string.routine_title, R.string.routine_title, 0, R.drawable.model_next).apply {
                maxLines = 4
                ellipsize = TextUtils.TruncateAt.END
                text = buildSpannedString {
                    inSpans(TypefaceSpan(strong)) { append(routine.name) }
                    append('\n')
                    val detail = if (routine.name == routine.goal) steps(routine) else routine.goal + "\n" + steps(routine)
                    color(muted) { scale(0.88f) { append(detail) } }
                }
                setOnClickListener { open(routine) }
            }, 8)
        }
    }

    private fun open(routine: Routine) = with(ui) {
        details?.dismiss()
        val dialog = AlertDialog.Builder(this@PipRoutines).create()
        dialog.setView(page {
            line(label(0, 20, primaryText).apply {
                text = routine.name
                typeface = strong
            }, 8)
            if (routine.goal != routine.name) line(label(0, 15).apply { text = routine.goal }, 8)
            if (routine.steps.isEmpty()) line(label(R.string.routine_goal_only_detail, 15), 16)
            routine.steps.forEachIndexed { i, step ->
                line(label(0, 15, primaryText).apply {
                    text = getString(R.string.history_step, i + 1, routineStep(step))
                }, if (i == 0) 16 else 6)
            }
            line(label(R.string.routine_run_detail, 14), 20)
            line(button(R.string.routine_run, R.id.routine_run, primaryText).apply {
                setOnClickListener { run(routine) }
            }, 10)
            row(button(R.string.routine_rename, R.id.routine_rename).apply {
                setOnClickListener {
                    dialog.dismiss()
                    askRoutineName(routine.name, R.string.routine_rename) { name ->
                        changeRoutines({ rename(routine.id, name) }) { _, saved -> if (!isDestroyed) show(saved) }
                    }
                }
            }, button(R.string.routine_delete, R.id.routine_delete).apply {
                setTextColor(rose)
                setOnClickListener { confirmDelete(routine) }
            }, gap = 10)
            line(button(R.string.close).apply { setOnClickListener { dialog.dismiss() } })
        }.apply { background = null })
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.window?.setBackgroundDrawable(shape(ink, 28))
        dialog.setOnDismissListener { if (details === dialog) details = null }
        details = dialog
        dialog.show()
    }

    // Steps run again only after Pip checks each one on the current screen.
    private fun run(routine: Routine) {
        details?.dismiss()
        when (startRoutine(routine)) {
            null -> accessSettings()
            true -> moveTaskToBack(true)
            false -> Toast.makeText(this, R.string.control_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmDelete(routine: Routine) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.routine_delete_confirm, routine.name))
            .setPositiveButton(R.string.routine_delete) { _, _ ->
                details?.dismiss()
                changeRoutines({ delete(routine.id) }) { _, saved -> if (!isDestroyed) show(saved) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create().apply {
                window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                show()
            }
    }

    internal companion object {
        var startRoutine: (Routine) -> Boolean? = { ControlService.connected?.startGoal(it.goal, it.steps) }
    }
}
