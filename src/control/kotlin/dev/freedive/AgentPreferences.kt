package dev.freedive

import android.content.Context
import android.os.Build
import androidx.core.content.edit

internal var Context.followUpVoiceEnabled: Boolean
    get() = getSharedPreferences("control_options", Context.MODE_PRIVATE).getBoolean("follow_up_voice", false)
    set(value) = getSharedPreferences("control_options", Context.MODE_PRIVATE).edit {
        putBoolean("follow_up_voice", value)
    }

internal var Context.speakAnswers: Boolean
    get() = getSharedPreferences("control_options", Context.MODE_PRIVATE).getBoolean("speak_answers", false)
    set(value) = getSharedPreferences("control_options", Context.MODE_PRIVATE).edit {
        putBoolean("speak_answers", value)
    }

// Needs both halves: spoken answers and listening again.
internal var Context.conversationMode: Boolean
    get() = getSharedPreferences("control_options", Context.MODE_PRIVATE).getBoolean("conversation", false) &&
        speakAnswers && followUpVoiceEnabled
    set(value) = getSharedPreferences("control_options", Context.MODE_PRIVATE).edit {
        putBoolean("conversation", value)
    }

internal var Context.offlineVoiceMissing: Boolean
    get() = getSharedPreferences("control_options", Context.MODE_PRIVATE).getBoolean("offline_voice_missing", false)
    set(value) = getSharedPreferences("control_options", Context.MODE_PRIVATE).edit {
        putBoolean("offline_voice_missing", value)
    }

internal val PlannerConfig.supportsVision: Boolean
    get() = Build.VERSION.SDK_INT >= 34 && !phone && provider != ModelProvider.DEEPSEEK

internal val PlannerConfig.isRealtime: Boolean
    get() = account == null && provider.isRealtime(model)

internal val PlannerConfig.supportsLiveVideo: Boolean
    get() = provider == ModelProvider.OPENAI && account == null && isValid && !isRealtime

internal val PlannerConfig.supportsEarlyPlanning: Boolean
    get() = provider == ModelProvider.CHATGPT && account != null && isValid

internal fun ModelProvider.isRealtime(model: String) = when (this) {
    ModelProvider.OPENAI -> model.startsWith("gpt-realtime")
    ModelProvider.CUSTOM -> model.startsWith("gpt-realtime") ||
        model.startsWith("realtime/") && model.removePrefix("realtime/").validModelId()
    else -> false
}

// A different account can use the same model ID. Keep consent in this session.
internal enum class ScreenAccess { GOAL, CONTROLS, IMAGES }

internal var Context.agentScreenAccess: Boolean
    get() = (ModelSession.current?.access ?: ScreenAccess.GOAL) != ScreenAccess.GOAL
    set(value) {
        val session = ModelSession.current ?: return
        session.access = if (value) ScreenAccess.CONTROLS else ScreenAccess.GOAL
        if (!value) {
            session.earlyPlanning = false
            session.live = false
            session.cancelRealtime()
        }
    }

internal var Context.earlyPlanning: Boolean
    get() = ModelSession.current?.earlyPlanning == true && quickNavigation
    set(value) {
        ModelSession.current?.earlyPlanning = value && quickNavigation
    }

internal var Context.agentLive: Boolean
    get() = ModelSession.current?.let { it.live && it.access != ScreenAccess.GOAL && it.config.isRealtime } == true
    set(value) {
        val session = ModelSession.current ?: return
        if (!value && session.live) session.cancelRealtime()
        session.live = value && session.access != ScreenAccess.GOAL && session.config.isRealtime
    }

internal var Context.agentVision: Boolean
    get() = ModelSession.current?.access == ScreenAccess.IMAGES
    set(value) {
        val session = ModelSession.current ?: return
        if (session.access == ScreenAccess.GOAL) return
        if (!value && session.access == ScreenAccess.IMAGES) session.cancelRealtime()
        session.access = if (value && session.config.supportsVision) ScreenAccess.IMAGES else ScreenAccess.CONTROLS
    }
