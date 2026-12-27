package dev.freedive

import android.app.Activity
import android.content.Intent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.RadioGroup
import androidx.core.view.isVisible

class ScreenSharing : PipSettingsPage() {
    override fun onResume() {
        super.onResume()
        with(ControlViews(this)) {
            setContentView(page {
                header(R.string.pip_privacy) { finish() }
                if (config.screenHeightDp >= 700) {
                    addView(PipPortrait(context, scene = false, pose = R.drawable.pip_listening), MATCH_PARENT, dp(144))
                }
                line(label(R.string.intro_privacy_detail), 16)
                line(sharingChoices(this@ScreenSharing), 18)
            })
        }
    }
}

// Setup and Settings use the same choices. Only a tap can change a model's access.
internal fun ControlViews.sharingChoices(host: Activity): View {
    val model = ModelSession.current ?: return option(R.string.control_model_setup, R.string.pip_choose_first,
        R.drawable.pip_model, R.drawable.model_next, R.id.control_model).apply {
        setOnClickListener { host.startActivity(Intent(context, ModelSettings::class.java)) }
    }
    val config = model.config
    val recipient = model.recipient(context)
    val modes = RadioGroup(context).apply { isSaveEnabled = false }
    val request = radioChoice(R.id.agent_goal, R.string.pip_share_goal, context.getString(R.string.pip_request_detail))
    val controls = radioChoice(R.id.agent_screen_access, R.string.pip_share_controls,
        context.getString(R.string.pip_agent_detail))
    val images = radioChoice(R.id.agent_vision, R.string.pip_share_images, "")
    val recognize = check(R.string.pip_recognize, R.id.agent_recognize).apply {
        text = itemText(R.string.pip_recognize, context.getString(R.string.pip_recognize_detail))
        setTextColor(primaryText)
    }
    val live = check(R.string.pip_live, R.id.agent_live).apply { setTextColor(primaryText) }
    fun refresh() {
        val current = model === ModelSession.current
        request.isEnabled = current
        controls.isEnabled = current
        images.isEnabled = current && config.supportsVision
        images.text = itemText(R.string.pip_share_images, context.getString(when {
            config.imageSupport == ImageSupport.UNSUPPORTED -> R.string.pip_vision_unsupported
            !config.supportsVision -> R.string.pip_vision_off
            config.imageSupport == ImageSupport.UNKNOWN ->
                if (host.agentLive) R.string.pip_vision_unknown_live else R.string.pip_vision_unknown
            host.agentLive -> R.string.pip_vision_live
            else -> R.string.pip_vision_detail
        }))
        modes.check(when (model.access) {
            ScreenAccess.GOAL -> request.id
            ScreenAccess.CONTROLS -> controls.id
            ScreenAccess.IMAGES -> images.id
        })
        recognize.isVisible = current && host.agentVision && !host.agentLive
        recognize.isChecked = current && model.recognizeText
        live.isVisible = current && config.isRealtime && host.agentScreenAccess
        live.isChecked = current && host.agentLive
        live.text = itemText(R.string.pip_live, context.getString(
            if (host.agentVision) R.string.pip_live_images else R.string.pip_live_detail))
    }
    fun View.choose(change: () -> Unit) {
        setOnClickListener {
            if (host.hasWindowFocus() && isEnabled && isShown && model === ModelSession.current) change()
            refresh()
        }
    }
    request.choose { host.agentScreenAccess = false }
    controls.choose {
        if (host.agentVision) host.agentVision = false else host.agentScreenAccess = true
    }
    images.choose {
        if (!host.agentScreenAccess) host.agentScreenAccess = true
        host.agentVision = true
    }
    recognize.choose { model.recognizeText = recognize.isChecked }
    live.choose { host.agentLive = live.isChecked }
    for (row in listOf(request, controls, images)) {
        modes.addView(row, RadioGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            if (row !== request) topMargin = dp(8)
        })
    }
    refresh()
    return column().apply {
        line(label(size = 15, color = mint).apply {
            id = R.id.pip_recipient
            typeface = strong
            text = context.getString(R.string.pip_recipient, recipient)
        }, 0)
        line(modes, 12)
        line(recognize, 14)
        line(live, 14)
    }
}
