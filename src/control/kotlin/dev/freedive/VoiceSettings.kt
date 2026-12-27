package dev.freedive

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.CheckBox
import android.widget.RadioGroup
import androidx.core.view.isNotEmpty
import androidx.core.view.isVisible

private const val MIC = 1

class VoiceSettings : PipSettingsPage() {
    private val ui by lazy { ControlViews(this) }
    private lateinit var mic: Button
    private lateinit var setup: View
    private lateinit var listening: View
    private lateinit var modes: RadioGroup
    private lateinit var early: CheckBox
    private var micBlocked = false
    private var displayedModel: ModelSession? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        with(ui) {
            mic = settingsRow(R.string.pip_microphone, R.drawable.pip_mic, R.id.pip_mic) {
                if (hasMic() || micBlocked) microphoneSettings()
                else requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC)
            }.apply { typeface = font }
            val live = settingsRow(R.string.live_sessions, R.drawable.pip_sharing, R.id.live_sessions,
                getString(R.string.live_sessions_detail)) {
                startActivity(Intent(context, LiveSettings::class.java))
            }
            setup = settingsGroup(settingsRow(R.string.pip_hands_free_setup, R.drawable.pip_model, R.id.control_model,
                getString(R.string.pip_hands_free_model)) {
                startActivity(Intent(context, ModelSettings::class.java))
            })
            modes = RadioGroup(context).apply {
                isSaveEnabled = false
                fun choice(id: Int, name: Int, detail: Int) {
                    val radio = radioChoice(id, name, getString(detail)).apply {
                        setOnClickListener { selectMode(id) }
                    }
                    addView(radio, RadioGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                        if (isNotEmpty()) topMargin = dp(8)
                    })
                }
                choice(R.id.pip_push_to_talk, R.string.pip_push_to_talk, R.string.pip_push_to_talk_detail)
                choice(R.id.pip_follow_up_voice, R.string.pip_follow_up_voice, R.string.pip_voice_after_detail)
                choice(R.id.pip_voice_interrupt, R.string.pip_voice_interrupt, R.string.pip_voice_during_detail)
            }
            early = check(R.string.pip_early, R.id.agent_early_planning).apply {
                minHeight = dp(56)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = ripple(card, 22)
                textSize = if (compact) 15f else 16f
                setTextColor(primaryText)
                setLineSpacing(dp(3).toFloat(), 1f)
            }
            listening = column().apply {
                section(R.string.pip_listening_mode)
                line(modes, 10)
                line(label(R.string.pip_hands_free_limit, 14), 12)
                line(early, 16)
            }
            setContentView(page {
                header(R.string.pip_voice_settings) { finish() }
                if (config.screenHeightDp >= 700) {
                    addView(PipPortrait(context, scene = false, pose = R.drawable.pip_listening),
                        MATCH_PARENT, dp(144))
                }
                line(settingsGroup(mic, live), 12)
                line(setup)
                line(listening, 0)
            })
        }
    }

    private fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode != MIC || results.isEmpty()) return
        micBlocked = !hasMic() && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onPause() {
        displayedModel = null
        super.onPause()
    }

    private val mode get() = when {
        !followUpVoiceEnabled -> R.id.pip_push_to_talk
        interruptibleVoiceEnabled -> R.id.pip_voice_interrupt
        else -> R.id.pip_follow_up_voice
    }

    private fun canChange() = hasWindowFocus() && listening.isVisible &&
        displayedModel != null && displayedModel === ModelSession.current

    private fun selectMode(id: Int) {
        if (canChange() && id != mode) {
            ControlService.connected?.turnOffVoiceFollowUp()
            followUpVoiceEnabled = id != R.id.pip_push_to_talk
            interruptibleVoiceEnabled = id == R.id.pip_voice_interrupt
        }
        refresh()
    }

    private fun refresh(): Unit = with(ui) {
        displayedModel = ModelSession.current
        val model = displayedModel?.config
        mic.text = itemText(R.string.pip_microphone, getString(when {
            hasMic() -> R.string.pip_mic_on
            micBlocked -> R.string.pip_mic_off
            else -> R.string.pip_mic_hint
        }))
        setup.isVisible = model == null
        listening.isVisible = model != null && !model.isRealtime
        modes.check(mode)
        early.isVisible = model?.supportsEarlyPlanning == true
        early.isEnabled = early.isVisible && agentScreenAccess && quickNavigation && !followUpVoiceEnabled
        early.text = itemText(R.string.pip_early, getString(when {
            followUpVoiceEnabled -> R.string.pip_early_tap_required
            early.isEnabled -> R.string.pip_early_detail
            else -> R.string.pip_early_enable
        }))
        early.setOnCheckedChangeListener(null)
        early.isChecked = earlyPlanning
        early.setOnCheckedChangeListener { button, enabled ->
            if (button.isEnabled && canChange()) earlyPlanning = enabled
            refresh()
        }
    }
}
