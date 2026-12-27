package dev.freedive

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class LiveSettings : PipSettingsPage() {
    internal companion object {
        const val CHOOSE_PLANNER = "dev.freedive.control.CHOOSE_LIVE_PLANNER"
        const val CHOOSE_GEMINI = "dev.freedive.control.CHOOSE_GEMINI_LIVE"
        private const val MIC = 1
        private const val SCREEN = 2
    }

    private val ui by lazy { ControlViews(this) }
    private lateinit var provider: TextView
    private lateinit var disclosure: TextView
    private lateinit var billing: TextView
    private lateinit var gemini: Button
    private lateinit var notice: TextView
    private lateinit var problem: TextView
    private lateinit var action: Button
    private val onStateChanged = { refresh() }

    // Bind both permission results to this tap. Never restore a grant after recreation.
    private class Request(val model: ModelSession, val service: ControlService) {
        private val ticket = LiveCallService.beginConsent()
        val access = model.access
        val quick = service.quickNavigation

        fun valid() = LiveCallService.currentConsent(ticket) &&
            ModelSession.current === model && ControlService.connected === service &&
            model.access == access && access != ScreenAccess.GOAL && service.quickNavigation == quick &&
            model.config.supportsLiveVideo && !LiveCallService.active
    }

    private var pending: Request? = null
    private var micBlocked = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        with(ui) {
            notice = label(size = 15, color = primaryText).apply { id = R.id.live_notice }
            problem = label(size = 15, color = rose).apply {
                id = R.id.live_problem
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                visibility = View.GONE
            }
            action = button(R.string.live_start, R.id.live_action, primaryText)
            provider = title(R.string.live_overview, 20)
            disclosure = label(size = 15).apply { id = R.id.live_disclosure }
            billing = label(size = 15)
            gemini = button(R.string.gemini_choose, R.id.gemini_choose)
            val native = card {
                line(provider, 0)
                line(disclosure)
                line(billing)
                line(notice, 14)
                line(problem)
                line(action, 14)
                line(gemini, 8)
            }
            setContentView(page {
                header(R.string.live_sessions) { finish() }
                line(native, 22)
            })
        }
    }

    private fun ControlViews.card(body: LinearLayout.() -> Unit) = column().apply {
        val inset = dp(if (compact) 14 else 18)
        setPadding(inset, inset, inset, inset)
        background = shape(card, 22)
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
        val choose = model?.config?.supportsLiveVideo != true
        val google = !choose && model?.config?.provider == ModelProvider.GEMINI
        provider.setText(when {
            choose -> R.string.live_overview
            google -> R.string.gemini_native
            else -> R.string.live_native
        })
        disclosure.setText(when {
            choose -> R.string.live_comparison
            google -> R.string.gemini_disclosure
            else -> R.string.live_disclosure
        })
        billing.setText(when {
            choose -> R.string.live_keys
            google -> R.string.gemini_billing
            else -> R.string.live_billing
        })
        gemini.visibility = if (choose && !active) View.VISIBLE else View.GONE
        gemini.setOnClickListener {
            if (choose && !LiveCallService.active && pending == null && hasWindowFocus() && model === ModelSession.current) {
                startActivity(Intent(this, ModelSettings::class.java).setAction(CHOOSE_GEMINI))
            }
        }
        fun offer(label: Int, detail: String, run: () -> Unit) {
            notice.text = detail
            notice.visibility = if (detail.isBlank()) View.GONE else View.VISIBLE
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
            model == null || !model.config.supportsLiveVideo -> {
                val hint = if (model?.config?.provider == ModelProvider.CHATGPT) R.string.live_plan_limit
                    else null
                offer(R.string.live_choose_planner, hint?.let { getString(it) }.orEmpty()) {
                    startActivity(Intent(this, ModelSettings::class.java).setAction(CHOOSE_PLANNER))
                }
            }
            !agentScreenAccess -> offer(R.string.pip_privacy,
                getString(if (google) R.string.gemini_needs_agent else R.string.live_needs_agent)) {
                startActivity(Intent(this, ScreenSharing::class.java))
            }
            controls == null -> offer(R.string.control_open_settings,
                getString(if (google) R.string.gemini_needs_access else R.string.live_needs_access)) {
                accessSettings()
            }
            micBlocked && !hasMic() -> offer(R.string.live_open_settings, getString(R.string.pip_mic_off)) {
                microphoneSettings()
            }
            else -> offer(if (google) R.string.gemini_start else R.string.live_start,
                if (google) getString(R.string.gemini_ready) else getString(R.string.live_ready, model.config.model)) {
                begin(Request(model, controls))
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
