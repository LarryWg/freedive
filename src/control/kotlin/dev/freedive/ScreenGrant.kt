package dev.freedive

// Screen text for one run while Agent mode is off. Never stored. Never enables screenshots or Live.
internal class ScreenGrant(private val agentMode: Boolean, private val draft: Boolean, private val call: Boolean) {
    var allowed = false
        private set

    fun canAsk(sameModel: Boolean, agentModeNow: Boolean) =
        !agentMode && !agentModeNow && !draft && !call && sameModel && !allowed

    fun allow(sameModel: Boolean, agentModeNow: Boolean): Boolean {
        if (!canAsk(sameModel, agentModeNow)) return false
        allowed = true
        return true
    }

    // Changing the model or Agent mode ends it.
    fun shares(sameModel: Boolean, agentModeNow: Boolean) = allowed && sameModel && agentModeNow == agentMode
}
