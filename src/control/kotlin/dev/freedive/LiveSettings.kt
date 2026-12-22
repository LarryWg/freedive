package dev.freedive

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.net.toUri

class LiveSettings : Activity() {
    internal companion object {
        const val CHOOSE_PLANNER = "dev.freedive.control.CHOOSE_LIVE_PLANNER"
        private const val JOYRIDE = "inc.fun.joyride"
        private const val MIC = 1
        private const val SCREEN = 2
    }

    private val ui by lazy { ControlViews(this) }
    private lateinit var notice: TextView
    private lateinit var problem: TextView
    private lateinit var action: Button
    private lateinit var joyride: Button
    private val onStateChanged = { refresh() }

    // Bind both permission results to this tap. Never restore a grant after recreation.
    private class Request(val model: ModelSession, val service: ControlService) {
        val access = model.access
        val quick = service.quickNavigation

        fun valid() = ModelSession.current === model && ControlService.connected === service &&
            model.access == access && access != ScreenAccess.GOAL && service.quickNavigation == quick &&
            model.config.supportsLiveVideo && !LiveCallService.active
    }

    private var pending: Request? = null
    private var micBlocked = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        preparePipWindow()
        restoreModel()
        with(ui) {
            notice = label(size = 15, color = primaryText).apply { id = R.id.live_notice }
            problem = label(size = 15, color = rose).apply {
                id = R.id.live_problem
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                visibility = View.GONE
            }
            action = button(R.string.live_start, R.id.live_action, primaryText)
            joyride = button(R.string.live_joyride_open, R.id.live_joyride).apply {
                setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.model_external, 0)
            }
            val native = card {
                line(title(R.string.live_native, 20), 0)
                line(label(R.string.live_disclosure, 15))
                line(label(R.string.live_billing, 15))
                line(notice, 14)
                line(problem)
                line(action, 14)
            }
            val external = card {
                line(title(R.string.live_joyride, 20), 0)
                line(label(R.string.live_joyride_detail, 15))
                line(joyride, 14)
            }
            val chatGpt = ModelSession.current?.config?.provider == ModelProvider.CHATGPT
            setContentView(page {
                header(R.string.live_sessions) { finish() }
                line(if (chatGpt) external else native, 22)
                line(if (chatGpt) native else external, 12)
            })
        }
    }

    private fun ControlViews.card(body: LinearLayout.() -> Unit) = column().apply {
        val inset = dp(if (compact) 14 else 18)
        setPadding(inset, inset, inset, inset)
        background = shape(Color.WHITE, 22)
        body()
    }

    override fun onResume() {
        super.onResume()
        LiveCallService.onStateChanged = onStateChanged
        refresh()
    }

    override fun onPause() {
        if (LiveCallService.onStateChanged === onStateChanged) LiveCallService.onStateChanged = null
        super.onPause()
    }

    private fun refresh() {
        val model = ModelSession.current
        val controls = ControlService.connected
        val active = LiveCallService.active
        fun offer(label: Int, detail: String, run: () -> Unit) {
            notice.text = detail
            action.setText(label)
            action.setOnClickListener {
                if (!hasWindowFocus() || pending != null) return@setOnClickListener
                problem.visibility = View.GONE
                if (active == LiveCallService.active && model === ModelSession.current) run() else refresh()
            }
        }
        action.background = ui.ripple(if (active) ui.rose else ui.primaryText, 22)
        action.isEnabled = pending == null
        when {
            active -> offer(R.string.live_end, getString(R.string.live_running)) { LiveCallService.stop() }
            model == null || !model.config.supportsLiveVideo ->
                offer(R.string.live_choose_planner, getString(R.string.live_planner_hint)) {
                    startActivity(Intent(this, ModelSettings::class.java).setAction(CHOOSE_PLANNER))
                }
            !agentScreenAccess -> offer(R.string.pip_settings, getString(R.string.live_needs_agent)) { finish() }
            controls == null -> offer(R.string.control_open_settings, getString(R.string.live_needs_access)) {
                accessSettings()
            }
            micBlocked && !hasMic() -> offer(R.string.live_open_settings, getString(R.string.pip_mic_off)) {
                microphoneSettings()
            }
            else -> {
                val request = Request(model, controls)
                offer(R.string.live_start, getString(R.string.live_ready, model.config.model)) { begin(request) }
            }
        }

        joyride.isEnabled = !active && pending == null
        joyride.alpha = if (joyride.isEnabled) 1f else 0.5f
        val app = packageManager.getLaunchIntentForPackage(JOYRIDE)
        joyride.setText(if (app != null) R.string.live_joyride_open else R.string.live_joyride_github)
        joyride.setOnClickListener {
            if (!hasWindowFocus() || LiveCallService.active || pending != null) return@setOnClickListener
            try {
                startActivity(app ?: Intent(Intent.ACTION_VIEW, "https://github.com/fundotinc/joyride".toUri()))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, R.string.live_joyride_error, Toast.LENGTH_LONG).show()
            } catch (_: SecurityException) {
                Toast.makeText(this, R.string.live_joyride_error, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun begin(request: Request) {
        if (!request.valid()) return cancel(R.string.live_cannot_start)
        pending = request
        refresh()
        if (hasMic()) askForScreen() else requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode != MIC || pending == null) return
        when {
            results.singleOrNull() == PackageManager.PERMISSION_GRANTED && hasMic() -> askForScreen()
            results.isEmpty() || shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) ->
                cancel(R.string.live_needs_mic)
            else -> {
                pending = null
                micBlocked = true
                refresh()
            }
        }
    }

    private fun askForScreen() {
        if (pending?.valid() != true) return cancel(R.string.live_cannot_start)
        try {
            val manager = getSystemService(MediaProjectionManager::class.java)
            val consent = if (Build.VERSION.SDK_INT >= 34) {
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else manager.createScreenCaptureIntent()
            startActivityForResult(consent, SCREEN)
        } catch (_: ActivityNotFoundException) {
            cancel(R.string.live_cannot_start)
        } catch (_: SecurityException) {
            cancel(R.string.live_cannot_start)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != SCREEN) return
        val request = pending ?: return
        pending = null
        if (resultCode != RESULT_OK || data == null) return cancel(R.string.live_cancelled)
        if (!request.valid() || !hasMic() || !LiveCallService.start(this, request.model, data)) {
            return cancel(R.string.live_cannot_start)
        }
        moveTaskToBack(true)
    }

    private fun cancel(message: Int) {
        pending = null
        problem.setText(message)
        problem.visibility = View.VISIBLE
        refresh()
    }
}
