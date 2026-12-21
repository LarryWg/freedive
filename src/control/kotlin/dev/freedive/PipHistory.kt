package dev.freedive

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.text.TextUtils
import android.text.format.DateUtils
import android.text.style.TypefaceSpan
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.text.inSpans
import androidx.core.text.scale

class PipHistory : Activity() {
    private val ui by lazy { ControlViews(this) }
    private lateinit var keep: Switch
    private lateinit var list: LinearLayout
    private lateinit var empty: TextView
    private lateinit var clear: Button
    private var refreshing = false
    internal var details: AlertDialog? = null
        private set

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        preparePipWindow()
        with(ui) {
            keep = Switch(context).apply {
                id = R.id.history_keep
                minHeight = dp(56)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                switchPadding = dp(16)
                background = ripple(Color.WHITE, 22)
                textSize = if (compact) 15f else 16f
                typeface = font
                setTextColor(primaryText)
                setLineSpacing(dp(3).toFloat(), 1f)
                text = itemText(R.string.history_keep, getString(R.string.history_keep_detail))
                isSaveEnabled = false
                filterTouchesWhenObscured = true
                setOnCheckedChangeListener { _, checked ->
                    if (refreshing) return@setOnCheckedChangeListener
                    keepTaskHistory = checked
                    refresh()
                }
            }
            empty = label(R.string.history_empty)
            list = column().apply { id = R.id.history_list }
            clear = button(R.string.history_clear, R.id.history_clear).apply {
                setTextColor(rose)
                setOnClickListener { confirmClear() }
            }
            setContentView(page {
                header(R.string.history_title) { finish() }
                line(keep, 14)
                line(empty, 20)
                line(list, 12)
                line(clear, 20)
            })
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        details?.dismiss()
        details = null
        super.onDestroy()
    }

    private fun refresh() {
        refreshing = true
        keep.isChecked = keepTaskHistory
        refreshing = false
        loadTaskHistory { if (!isDestroyed) show(it) }
    }

    private fun show(records: List<TaskRecord>) = with(ui) {
        list.removeAllViews()
        empty.setText(if (keepTaskHistory) R.string.history_empty else R.string.history_off)
        empty.visibility = if (records.isEmpty()) View.VISIBLE else View.GONE
        clear.visibility = if (records.isEmpty()) View.GONE else View.VISIBLE
        val now = System.currentTimeMillis()
        for (record in records) {
            list.line(option(R.string.history_title, R.string.history_detail, 0, R.drawable.model_next).apply {
                maxLines = 4
                ellipsize = TextUtils.TruncateAt.END
                text = buildSpannedString {
                    inSpans(TypefaceSpan(strong)) { append(record.goal) }
                    append('\n')
                    color(tone(record.outcome)) {
                        scale(0.88f) {
                            append(getString(R.string.history_item, outcome(record.outcome),
                                DateUtils.getRelativeTimeSpanString(record.started, now, DateUtils.MINUTE_IN_MILLIS)))
                        }
                    }
                }
                setOnClickListener { open(record) }
            }, 8)
        }
    }

    private fun ControlViews.tone(outcome: TaskOutcome) = when (outcome) {
        TaskOutcome.DONE -> mint
        TaskOutcome.FAILED -> rose
        else -> muted
    }

    private fun outcome(outcome: TaskOutcome) = getString(when (outcome) {
        TaskOutcome.DONE -> R.string.agent_done
        TaskOutcome.CHECK -> R.string.agent_handed_off
        TaskOutcome.ANSWERED -> R.string.history_answered
        TaskOutcome.STOPPED -> R.string.history_stopped
        TaskOutcome.FAILED -> R.string.agent_stopped
    })

    // The name was written by AgentRun. An app update may have removed it.
    @SuppressLint("DiscouragedApi")
    private fun reason(name: String?) = name?.let { resources.getIdentifier(it, "string", packageName) }
        ?.takeIf { it != 0 }?.let(::getString)

    private fun open(record: TaskRecord) = with(ui) {
        details?.dismiss()
        val dialog = AlertDialog.Builder(this@PipHistory).create()
        val meta = listOf(
            DateUtils.formatDateTime(this@PipHistory, record.started,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH),
            DateUtils.formatElapsedTime(record.duration / 1000),
            resources.getQuantityString(R.plurals.history_steps, record.stepCount, record.stepCount),
            record.model
        ).filter { it.isNotBlank() }.joinToString("\n")
        dialog.setView(page {
            line(label(0, 20, primaryText).apply {
                text = record.goal
                typeface = strong
            }, 8)
            line(label(0, 15, tone(record.outcome)).apply {
                text = listOfNotNull(outcome(record.outcome), reason(record.reason)).joinToString("\n")
            }, 8)
            line(label(0, 14).apply { text = meta }, 6)
            if (record.steps.isEmpty()) line(label(R.string.history_no_steps, 15), 16)
            record.steps.forEachIndexed { i, step ->
                line(label(0, 15, primaryText).apply { text = getString(R.string.history_step, i + 1, step) }, if (i == 0) 16 else 6)
            }
            if (record.stepCount > record.steps.size) line(label(0, 15).apply { text = "…" }, 6)
            line(label(R.string.history_run_again_detail, 14), 20)
            line(button(R.string.history_run_again, R.id.history_run_again, primaryText).apply {
                setOnClickListener { runAgain(record.goal) }
            }, 10)
            if (record.outcome == TaskOutcome.DONE) {
                line(button(R.string.routine_save, R.id.history_save_routine).apply {
                    setOnClickListener { saveRoutine(record) }
                }, 10)
            }
            line(button(R.string.close).apply { setOnClickListener { dialog.dismiss() } })
        }.apply { background = null })
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.window?.setBackgroundDrawable(shape(ink, 28))
        dialog.setOnDismissListener { if (details === dialog) details = null }
        details = dialog
        dialog.show()
    }

    // A new run with fresh screen consent and approvals. Nothing from the old run is replayed.
    private fun runAgain(goal: String) {
        details?.dismiss()
        when (startGoal(goal)) {
            null -> accessSettings()
            true -> moveTaskToBack(true)
            false -> Toast.makeText(this, R.string.control_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    // Clearing history keeps saved routines.
    private fun saveRoutine(record: TaskRecord) {
        details?.dismiss()
        askRoutineName(record.goal.take(60), R.string.routine_save) { name ->
            val routine = record.toRoutine(name, System.currentTimeMillis())
                ?: return@askRoutineName Toast.makeText(this, R.string.routine_invalid, Toast.LENGTH_LONG).show()
            changeRoutines({ add(routine) }) { added, _ ->
                val message = when {
                    !added -> R.string.routine_full
                    routine.steps.isEmpty() -> R.string.routine_saved_goal
                    else -> R.string.routine_saved
                }
                Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setMessage(R.string.history_clear_confirm)
            .setPositiveButton(R.string.history_clear) { _, _ -> clearTaskHistory { if (!isDestroyed) refresh() } }
            .setNegativeButton(android.R.string.cancel, null)
            .create().apply {
                window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                show()
            }
    }

    internal companion object {
        var startGoal: (String) -> Boolean? = { ControlService.connected?.startGoal(it) }
    }
}
