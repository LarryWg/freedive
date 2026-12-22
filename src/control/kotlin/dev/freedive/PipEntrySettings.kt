package dev.freedive

import android.app.Activity
import android.app.StatusBarManager
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.Toast
import androidx.core.view.isVisible

class PipEntrySettings : Activity() {
    private val roles by lazy { getSystemService(RoleManager::class.java) }
    private lateinit var access: Button
    private lateinit var assistant: Button

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        preparePipWindow()
        with(ControlViews(this)) {
            setContentView(page {
                header(R.string.pip_entries) { finish() }
                line(label(R.string.pip_entries_intro), 20)
                access = button(R.string.pip_setup, R.id.control_access, primaryText).apply {
                    setOnClickListener { accessSettings() }
                }
                line(access, 14)
                section(R.string.pip_tile)
                line(label(R.string.pip_tile_help))
                if (Build.VERSION.SDK_INT >= 33) {
                    line(button(R.string.pip_tile_add, R.id.pip_tile_add).apply {
                        setOnClickListener { addTile(this) }
                    }, 12)
                }
                if (roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
                    section(R.string.pip_gesture)
                    line(label(R.string.pip_gesture_help))
                    assistant = button(R.string.pip_choose_assistant, R.id.pip_choose_assistant).apply {
                        setOnClickListener { chooseAssistant() }
                    }
                    line(assistant, 12)
                }
                section(R.string.pip_shortcuts)
                line(label(R.string.pip_shortcuts_help))
                line(button(R.string.goal_shortcut, R.id.pip_goal_shortcut).apply {
                    setOnClickListener { startActivity(Intent(context, GoalShortcut::class.java)) }
                }, 12)
            })
        }
    }

    override fun onResume() {
        super.onResume()
        access.isVisible = ControlService.connected == null
        if (::assistant.isInitialized) {
            assistant.setText(if (roles.isRoleHeld(RoleManager.ROLE_ASSISTANT)) {
                R.string.pip_change_assistant
            } else R.string.pip_choose_assistant)
        }
    }

    private fun chooseAssistant() {
        // Android can offer the assistant role but reject direct role requests.
        for (action in listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) {
            try {
                startActivity(Intent(action))
                return
            } catch (_: ActivityNotFoundException) {
                continue
            } catch (_: SecurityException) {
                continue
            }
        }
        Toast.makeText(this, R.string.assistant_unavailable, Toast.LENGTH_LONG).show()
    }

    private fun addTile(button: Button) {
        if (Build.VERSION.SDK_INT < 33) return
        fun guide() = Toast.makeText(this, R.string.pip_tile_help, Toast.LENGTH_LONG).show()
        try {
            getSystemService(StatusBarManager::class.java).requestAddTileService(
                ComponentName(this, CommandTile::class.java), getString(R.string.quick_tile),
                Icon.createWithResource(this, R.drawable.quick_tile), mainExecutor
            ) { result ->
                if (isFinishing || isDestroyed) return@requestAddTileService
                when (result) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED,
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> {
                        button.setText(R.string.pip_tile_added)
                        button.isEnabled = false
                    }
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> Unit
                    else -> guide()
                }
            }
        } catch (_: SecurityException) {
            guide()
        }
    }
}
