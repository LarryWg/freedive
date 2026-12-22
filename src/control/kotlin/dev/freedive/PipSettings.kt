package dev.freedive

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CompoundButton
import android.widget.Switch
import android.widget.Toast

internal fun Activity.microphoneSettings() {
    try {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.pip_mic_off, Toast.LENGTH_LONG).show()
    } catch (_: SecurityException) {
        Toast.makeText(this, R.string.pip_mic_off, Toast.LENGTH_LONG).show()
    }
}

internal fun Activity.accessSettings() {
    fun open() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.control_settings_error, Toast.LENGTH_LONG).show()
        } catch (_: SecurityException) {
            Toast.makeText(this, R.string.control_settings_error, Toast.LENGTH_LONG).show()
        }
    }
    if (ControlService.connected != null) return open()

    with(ControlViews(this)) {
        val dialog = AlertDialog.Builder(this@accessSettings).create()
        dialog.setView(page {
            line(title(R.string.control_heading, 24), 8)
            line(label(R.string.control_disclosure, 15), 14)
            line(label(R.string.control_privacy, 15), 12)
            line(label(R.string.pip_setup_step, 15, primaryText), 16)
            line(button(R.string.control_open_settings, R.id.control_access, primaryText).apply {
                setOnClickListener {
                    dialog.dismiss()
                    open()
                }
            }, 20)
            line(button(android.R.string.cancel).apply { setOnClickListener { dialog.dismiss() } })
        }.apply { background = null })
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.window?.setBackgroundDrawable(shape(ink, 28))
        dialog.show()
    }
}

class PipSettings : Activity() {
    private val ui by lazy { ControlViews(this) }
    private lateinit var model: Button
    private lateinit var access: Button
    private lateinit var mic: Button
    private lateinit var cursor: Button
    private lateinit var agent: CompoundButton
    private lateinit var live: CompoundButton
    private lateinit var early: CompoundButton
    private lateinit var vision: CompoundButton
    private lateinit var quick: CompoundButton
    private lateinit var followUp: CompoundButton
    private var refreshing = false
    private var displayedModel: ModelSession? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        preparePipWindow()
        with(ui) {
            model = option(R.string.pip_model, R.string.control_model_setup, R.drawable.pip_model,
                R.drawable.model_next, R.id.control_model).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setOnClickListener { startActivity(Intent(context, ModelSettings::class.java)) }
            }
            access = option(R.string.pip_access, R.string.control_not_enabled, R.drawable.pip_access,
                R.drawable.model_external, R.id.control_access).apply {
                setOnClickListener { accessSettings() }
            }
            mic = option(R.string.pip_microphone, R.string.pip_mic_hint, R.drawable.pip_mic,
                R.drawable.model_external, R.id.pip_mic).apply {
                setOnClickListener { microphoneSettings() }
            }
            cursor = option(R.string.pip_cursor_speed, R.string.pip_cursor_normal, R.drawable.pip_cursor_speed,
                0, R.id.pip_cursor_speed).apply {
                setOnClickListener { chooseCursorSpeed() }
            }
            agent = preference(R.id.agent_screen_access) { agentScreenAccess = it }
            live = preference(R.id.agent_live) { agentLive = it }
            early = preference(R.id.agent_early_planning) { earlyPlanning = it }
            vision = preference(R.id.agent_vision) { agentVision = it }
            followUp = preference(R.id.pip_follow_up_voice) {
                followUpVoiceEnabled = it
                if (!it) ControlService.connected?.turnOffVoiceFollowUp()
            }.apply {
                text = itemText(R.string.pip_follow_up_voice, getString(R.string.pip_follow_up_detail))
            }
            quick = preference(R.id.screen_quick) { quickNavigation = it }.apply {
                text = itemText(R.string.screen_quick, getString(R.string.pip_quick_detail))
            }
            setContentView(page {
                header(R.string.pip_settings) { finish() }
                section(R.string.pip_privacy)
                line(model, 10)
                line(agent)
                line(live)
                line(early)
                line(vision)
                line(option(R.string.live_sessions, R.string.live_sessions_detail, R.drawable.model_device,
                    R.drawable.model_next, R.id.live_sessions).apply {
                    setOnClickListener { startActivity(Intent(context, LiveSettings::class.java)) }
                })
                section(R.string.pip_assistant)
                line(access, 10)
                line(option(R.string.pip_entries, R.string.pip_entries_detail, R.drawable.pip_entries,
                    R.drawable.model_next, R.id.pip_entries).apply {
                    setOnClickListener { startActivity(Intent(context, PipEntrySettings::class.java)) }
                })
                line(mic)
                line(followUp)
                line(quick)
                line(cursor)
                line(option(R.string.pip_tools, R.string.pip_tools_detail, R.drawable.pip_tools,
                    R.drawable.model_next, R.id.pip_tools).apply {
                    setOnClickListener {
                        startActivity(Intent(context, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                    }
                })
            })
        }
    }

    private fun chooseCursorSpeed() {
        val speeds = CursorSpeed.entries
        val names = speeds.map { getString(it.choice) }.toTypedArray()
        AlertDialog.Builder(this).setTitle(R.string.pip_cursor_speed)
            .setSingleChoiceItems(names, speeds.indexOf(cursorSpeed)) { dialog, index ->
                cursorSpeed = speeds[index]
                dialog.dismiss()
                refresh()
            }.setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun ControlViews.preference(viewId: Int, change: (Boolean) -> Unit) = Switch(context).apply {
        id = viewId
        minHeight = dp(56)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        switchPadding = dp(16)
        background = ripple(Color.WHITE, 22)
        textSize = if (compact) 15f else 16f
        typeface = font
        setTextColor(primaryText)
        setLineSpacing(dp(3).toFloat(), 1f)
        isSaveEnabled = false
        filterTouchesWhenObscured = true
        setOnCheckedChangeListener { _, checked ->
            if (!refreshing) {
                if (isEnabled && ModelSession.current === displayedModel) change(checked)
                refresh()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onPause() {
        displayedModel = null
        super.onPause()
    }

    private fun refresh() = with(ui) {
        displayedModel = ModelSession.current
        val config = displayedModel?.config
        model.text = itemText(R.string.pip_model, when {
            config == null -> getString(R.string.control_model_setup)
            config.phone -> getString(R.string.provider_phone)
            else -> getString(config.provider.title) + " · " + config.model
        })
        access.text = itemText(R.string.pip_access, getString(
            if (ControlService.connected == null) R.string.control_not_enabled else R.string.control_enabled
        ))
        cursor.text = itemText(R.string.pip_cursor_speed, getString(cursorSpeed.title))
        mic.text = itemText(R.string.pip_microphone, getString(
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                R.string.pip_mic_on else R.string.pip_mic_hint
        ))
        // Updating the switches must never grant consent.
        refreshing = true
        agent.isChecked = agentScreenAccess
        live.isChecked = agentLive
        early.isChecked = earlyPlanning
        vision.isChecked = agentVision
        quick.isChecked = quickNavigation
        followUp.isChecked = followUpVoiceEnabled
        followUp.isEnabled = config != null && !config.isRealtime
        refreshing = false
        agent.isEnabled = config != null
        agent.text = itemText(R.string.pip_agent, getString(
            if (config == null) R.string.pip_choose_first else R.string.pip_agent_detail
        ))
        live.visibility = if (config?.isRealtime == true) View.VISIBLE else View.GONE
        live.isEnabled = agentScreenAccess && config?.isRealtime == true
        live.text = itemText(R.string.pip_live, getString(when {
            !agentScreenAccess -> R.string.pip_live_enable
            agentVision -> R.string.pip_live_images
            else -> R.string.pip_live_detail
        }))
        early.visibility = if (config?.supportsEarlyPlanning == true) View.VISIBLE else View.GONE
        early.isEnabled = config?.supportsEarlyPlanning == true && agentScreenAccess && quickNavigation
        early.text = itemText(R.string.pip_early, getString(
            if (early.isEnabled) R.string.pip_early_detail else R.string.pip_early_enable
        ))
        vision.isEnabled = agentScreenAccess && config?.supportsVision == true
        vision.text = itemText(R.string.pip_vision, getString(when {
            config != null && !config.supportsVision -> R.string.pip_vision_off
            !agentScreenAccess -> R.string.pip_enable_first
            agentLive -> R.string.pip_vision_live
            else -> R.string.pip_vision_detail
        }))
    }
}

private val CursorSpeed.title get() = when (this) {
    CursorSpeed.CALM -> R.string.pip_cursor_calm
    CursorSpeed.NORMAL -> R.string.pip_cursor_normal
    CursorSpeed.QUICK -> R.string.pip_cursor_quick
}

private val CursorSpeed.choice get() = when (this) {
    CursorSpeed.CALM -> R.string.pip_cursor_calm_detail
    CursorSpeed.NORMAL -> R.string.pip_cursor_normal
    CursorSpeed.QUICK -> R.string.pip_cursor_quick_detail
}
