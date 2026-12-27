package dev.freedive

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.drawable.InsetDrawable
import androidx.core.content.edit

private const val DENIED = "off_limits"
internal val Context.blockedApps: Set<String> get() = pipOptions.getStringSet(DENIED, emptySet()).orEmpty()
internal fun Context.pipAllows(pkg: String) = pkg !in blockedApps

internal fun Context.setAppBlocked(pkg: String, blocked: Boolean) {
    val saved = blockedApps
    pipOptions.edit { putStringSet(DENIED, if (blocked) saved + pkg else saved - pkg) }
    if (blocked) ControlService.connected?.hide()
}

internal val Context.pipPace: Long get() = when (pipOptions.getInt("pace", 0)) {
    1 -> 350L
    2 -> 900L
    else -> 0L
}

internal fun Activity.pipChoice(title: Int, labels: List<Int>, key: String, done: () -> Unit) {
    val dialog = AlertDialog.Builder(this)
        .setTitle(title)
        .setSingleChoiceItems(labels.map { getString(it) }.toTypedArray(), pipOptions.getInt(key, 0)) { dialog, index ->
            dialog.dismiss()
            if (pipOptions.getInt(key, 0) != index) {
                pipOptions.edit { putInt(key, index) }
                done()
            }
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
    with(ControlViews(this)) {
        dialog.window?.setBackgroundDrawable(InsetDrawable(shape(ink, 26), dp(14)))
    }
}

class PhoneControls : PipSettingsPage() {
    private val ui by lazy { ControlViews(this) }
    private val paces = listOf(R.string.pip_pace_fast, R.string.pip_pace_medium, R.string.pip_pace_slow)

    override fun onResume() {
        super.onResume()
        showControls()
    }

    private fun showControls(): Unit = with(ui) {
        val connected = ControlService.connected != null
        val count = blockedApps.size
        val blocked = if (count == 0) getString(R.string.pip_no_blocks)
            else resources.getQuantityString(R.plurals.pip_block_count, count, count)
        val pace = getString(paces[pipOptions.getInt("pace", 0)])
        val navigation = when {
            !quickNavigation -> R.string.pip_review_steps
            classicPlanner -> R.string.pip_classic
            else -> R.string.screen_quick
        }
        setContentView(page {
            header(R.string.pip_phone_settings) { finish() }
            line(phoneCard(R.string.pip_access,
                if (connected) R.string.control_enabled else R.string.pip_access_hint,
                if (connected) R.string.pip_manage else R.string.pip_connect,
                R.id.control_access, R.drawable.pip_working) { accessSettings() }, 16)
            section(R.string.pip_app_access)
            line(settingsGroup(
                settingsRow(R.string.pip_blocked_apps, R.drawable.pip_tools, R.id.pip_blocked_apps, blocked) {
                    startActivity(Intent(context, BlockedApps::class.java))
                }
            ), 10)
            section(R.string.pip_actions_group)
            line(settingsGroup(
                settingsRow(R.string.pip_places, R.drawable.model_device, R.id.pip_places, pipDisplayLabel) {
                    choosePipDisplay { showControls() }
                },
                settingsRow(R.string.pip_navigation, R.drawable.model_route, R.id.pip_navigation, getString(navigation)) {
                    chooseNavigation(navigation)
                },
                settingsRow(R.string.pip_pace, R.drawable.pip_settings, R.id.pip_pace, pace) {
                    pipChoice(R.string.pip_pace, paces, "pace") { showControls() }
                }
            ), 10)
            line(label(R.string.pip_review_hint, 14), 14)
        })
    }

    private fun chooseNavigation(current: Int) = with(ui) {
        val dialog = AlertDialog.Builder(context).setNegativeButton(android.R.string.cancel, null).create()
        dialog.setView(page {
            line(title(R.string.pip_navigation, 22))
            fun choice(id: Int, name: Int, detail: Int) {
                line(radioChoice(id, name, getString(detail)).apply {
                    isChecked = name == current
                    setOnClickListener {
                        if (dialog.window?.decorView?.hasWindowFocus() == true) {
                            quickNavigation = name != R.string.pip_review_steps
                            classicPlanner = name == R.string.pip_classic
                            dialog.dismiss()
                            showControls()
                        }
                    }
                }, 12)
            }
            choice(R.id.screen_quick, R.string.screen_quick, R.string.pip_quick_detail)
            choice(R.id.pip_review_steps, R.string.pip_review_steps, R.string.pip_review_detail)
            if (classicPlanner || (agentScreenAccess && !agentLive && !earlyPlanning)) {
                choice(R.id.pip_classic, R.string.pip_classic, R.string.pip_classic_detail)
            }
        })
        dialog.window?.setBackgroundDrawable(InsetDrawable(shape(ink, 26), dp(12)))
        dialog.show()
    }
}
