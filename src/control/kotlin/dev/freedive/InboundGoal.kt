package dev.freedive

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast

internal const val ACTION_ASK_PIP = "dev.freedive.action.ASK_PIP"
internal const val EXTRA_GOAL = "dev.freedive.extra.GOAL"
internal const val INBOUND_ALIAS = "dev.freedive.AskPipGoal"
internal const val OPEN_INBOUND = "dev.freedive.action.OPEN_INBOUND"
private const val DRAFT_MS = 5_000L

// Text from another app is a draft. Control characters become spaces, invisible formatting is dropped.
internal fun inboundGoal(raw: CharSequence?): String? {
    if (raw == null || raw.length > MAX_GOAL) return null
    val text = buildString {
        raw.toString().codePoints().forEach { cp ->
            val type = Character.getType(cp)
            when {
                Character.isISOControl(cp) || Character.isWhitespace(cp) || Character.isSpaceChar(cp) -> append(' ')
                type == Character.FORMAT.toInt() || type == Character.SURROGATE.toInt() -> Unit
                else -> appendCodePoint(cp)
            }
        }
    }.replace(Regex(" {2,}"), " ").trim()
    return text.takeIf { it.isVisibleValue(MAX_GOAL) }
}

internal class InboundGate(private val gapMs: Long = 2_000, private val perMinute: Int = 5) {
    private val accepted = ArrayDeque<Long>()

    fun allow(now: Long): Boolean {
        while (accepted.isNotEmpty() && now - accepted.first() >= 60_000) accepted.removeFirst()
        val last = accepted.lastOrNull()
        if (last != null && now - last < gapMs || accepted.size >= perMinute) return false
        accepted.addLast(now)
        return true
    }
}

internal class InboundDraft(val text: String, val source: String?, val at: Long)

internal object InboundGoals {
    var gate = InboundGate()
    private var draft: InboundDraft? = null

    fun offer(value: InboundDraft) {
        draft = value
    }

    fun take(): InboundDraft? = draft?.takeIf { SystemClock.elapsedRealtime() - it.at in 0 until DRAFT_MS }
        .also { draft = null }
}

internal fun pipBusy() = LiveCallService.active || ControlService.connected?.busy == true

// Only the goal text is read. Pip never starts from here.
class InboundGoal : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        try {
            if (state == null) receive()
        } catch (_: RuntimeException) {
        } finally {
            finish()
        }
    }

    private fun receive() {
        if (intent.component?.className != INBOUND_ALIAS || intent.action != ACTION_ASK_PIP) return
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0 || !promptUnlocked()) return
        if (!InboundGoals.gate.allow(SystemClock.elapsedRealtime())) return
        if (pipBusy()) return toast(R.string.inbound_busy)
        val raw = intent.getCharSequenceExtra(EXTRA_GOAL)
        if (raw != null) {
            val text = inboundGoal(raw) ?: return toast(R.string.model_invalid)
            InboundGoals.offer(InboundDraft(text, source(), SystemClock.elapsedRealtime()))
        }
        startActivity(Intent(this, ControlActivity::class.java).setAction(OPEN_INBOUND)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    // Android names the caller. The referrer extras can be set by anyone, so drop them first.
    private fun source(): String? {
        intent.removeExtra(Intent.EXTRA_REFERRER)
        intent.removeExtra(Intent.EXTRA_REFERRER_NAME)
        val caller = referrer?.takeIf { it.scheme == "android-app" }?.host ?: return null
        if (caller == packageName) return getString(R.string.inbound_shortcut)
        return try {
            val label = packageManager.getApplicationInfo(caller, 0).loadLabel(packageManager)
            inboundGoal(label.take(40))
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }
}
