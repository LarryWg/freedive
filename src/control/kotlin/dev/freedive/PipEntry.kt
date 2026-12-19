package dev.freedive

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutManager
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.widget.Toast

private fun Context.setup() = Intent(this, ControlActivity::class.java)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

// Never replace a running task, an existing draft or a live call.
private fun openPrompt(): Boolean {
    if (LiveCallService.active) return true
    val service = ControlService.connected ?: return false
    if (!service.showing && !service.showHandle()) return false
    val main = Handler(service.mainLooper)
    val deadline = SystemClock.uptimeMillis() + 800

    fun current() = ControlService.connected === service && service.showing &&
        !LiveCallService.active && service.promptUnlocked()

    // Let the shade close. Keep only the handle if the app changes or never takes focus.
    fun attach() {
        if (!current() || SystemClock.uptimeMillis() >= deadline) return
        service.reads.execute {
            val window = service.tree.activeWindowId()
            main.post {
                if (!current() || SystemClock.uptimeMillis() >= deadline) return@post
                if (window == null) main.postDelayed(::attach, 50)
                else if (service.sameWindow(window)) service.open()
            }
        }
    }
    attach()
    return true
}

// The id is looked up again. A deleted routine, a locked phone or a live call runs nothing.
private fun Context.runRoutine(id: Long) {
    val app = applicationContext
    app.loadRoutines { saved ->
        val routine = saved.firstOrNull { it.id == id }
        val service = ControlService.connected
        when {
            routine == null -> Toast.makeText(app, R.string.routine_deleted, Toast.LENGTH_LONG).show()
            !app.promptUnlocked() || LiveCallService.active -> Unit
            service == null -> app.startActivity(app.setup())
            !service.startGoal(routine.goal, routine.steps) ->
                Toast.makeText(app, R.string.control_unavailable, Toast.LENGTH_LONG).show()
            else -> app.getSystemService(ShortcutManager::class.java)?.reportShortcutUsed("routine_$id")
        }
    }
}

// Android launches shortcuts as this app. Keep this activity private. Only a routine id is read.
class PipEntry : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        try {
            if (state != null || !promptUnlocked()) return
            if (intent.data != null || intent.type != null || intent.clipData != null || intent.selector != null) return
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
            when (intent.action) {
                ASK_PIP -> if (!openPrompt()) startActivity(setup())
                "dev.freedive.quick.PIP_SETTINGS" -> startActivity(Intent(this, PipSettings::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                RUN_ROUTINE -> runRoutine(intent.getLongExtra(ROUTINE_ID, 0L))
            }
        } finally {
            finish()
        }
    }
}
