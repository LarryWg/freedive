package dev.freedive

import android.animation.ValueAnimator
import android.app.Activity
import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.ScrollView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// Render only our own test views on a disposable emulator. No display capture or window flag changes.
class PipRenderTest {
    @Test fun floatingMicrophoneExplainsWhereToEnableVoice() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("renderDeniedMic") == "true")
        checkEmulator()
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_DENIED)
        val config = Configurator.getInstance()
        val flags = config.uiAutomationFlags
        val idle = config.waitForIdleTimeout
        config.waitForIdleTimeout = 140
        config.uiAutomationFlags = flags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        val device = UiDevice.getInstance(inst)
        val service = device.awaitControl()
        fun visible(name: String) = checkNotNull(device.wait(Until.findObject(By.res(context.packageName, name)), 5000))
        try {
            device.pressHome()
            device.waitForIdle()
            inst.runOnMainSync { check(service.showHandle()) }
            visible("control_handle")
            visible("screen_voice").click()
            val warning = visible("screen_progress").text
            assertTrue(visible("screen_text").isEnabled)
            renderSyntheticResult(41)
            if (android.speech.SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
                assertTrue(warning, warning.contains(context.getString(R.string.pip_settings)))
                assertTrue(warning, warning.contains(context.getString(R.string.pip_microphone)))
                visible("pip_voice_settings").click()
                assertTrue(visible("pip_mic").isEnabled)
                check(device.wait(Until.gone(By.res(context.packageName, "control_handle")), 4000))
                device.pressBack()
                visible("control_handle")
                visible("pip_redirect_input")
            } else {
                check(warning == context.getString(R.string.voice_error_engine))
                check(!device.hasObject(By.res(context.packageName, "pip_voice_settings")))
            }
            check(context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_DENIED)
        } finally {
            inst.runOnMainSync { service.hide() }
            config.uiAutomationFlags = flags
            config.waitForIdleTimeout = idle
        }
    }

    @Test fun measureFloatingFeedback() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("renderMotion") == "true")
        checkEmulator()
        val inst = InstrumentationRegistry.getInstrumentation()
        val config = Configurator.getInstance()
        val flags = config.uiAutomationFlags
        config.uiAutomationFlags = flags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        val device = UiDevice.getInstance(inst)
        val service = device.awaitControl()
        val stats = "dumpsys gfxinfo " + inst.targetContext.packageName
        var strip: AgentStrip? = null
        try {
            inst.runOnMainSync {
                service.hide()
                check(service.showHandle())
                strip = service.liveStrip()
            }
            val compare = InstrumentationRegistry.getArguments().getString("motionReference") == "true"
            val moods = if (compare) List(6) { if (it % 2 == 0) PipMood.THINKING else PipMood.PAUSED }
                else listOf(PipMood.LISTENING, PipMood.THINKING, PipMood.WORKING, PipMood.SPEAKING,
                    PipMood.PAUSED, PipMood.ERROR, PipMood.DONE, PipMood.IDLE)
            fun sample(index: Int, state: PipMood, reference: Boolean) {
                fun show() = checkNotNull(strip).update(state, "Pip", "Test surface", R.string.stop)
                if (compare) {
                    check(waitUntil(3000) { ValueAnimator.areAnimatorsEnabled() != reference })
                    inst.runOnMainSync { show() }
                    // Compare steady motion after the entrance bounce.
                    SystemClock.sleep(500)
                }
                device.executeShellCommand("$stats reset")
                val start = SystemClock.elapsedRealtime()
                val cpu = Process.getElapsedCpuTime()
                Log.i("PipTiming", "beginMotion=$state reference=$reference")
                inst.runOnMainSync {
                    if (!compare) show()
                    if (reference) {
                        // Redraw the same static button at the thinking animation's cadence.
                        val button = WindowInspector.getGlobalWindowViews().firstNotNullOf {
                            it.findViewById<PipButton>(R.id.control_handle)
                        }
                        button.postOnAnimation(object : Runnable {
                            override fun run() {
                                if (!button.isShown || SystemClock.elapsedRealtime() - start >= 3000) return
                                button.invalidate()
                                button.postOnAnimationDelayed(this, 40)
                            }
                        })
                    }
                }
                SystemClock.sleep(3000)
                val duration = SystemClock.elapsedRealtime() - start
                val spent = Process.getElapsedCpuTime() - cpu
                val report = device.executeShellCommand(stats).lineSequence().filter {
                    it.startsWith("Total frames rendered:") || it.startsWith("Janky frames:") ||
                        it.startsWith("50th percentile:") || it.startsWith("95th percentile:")
                }.joinToString(" ")
                check(report.isNotEmpty())
                Log.i("PipTiming", "motion=$state ms=$duration cpuMs=$spent reference=$reference $report")
                renderSyntheticResult(index + 1)
            }
            for ((index, state) in moods.withIndex()) {
                if (compare && state == PipMood.PAUSED) {
                    device.withPreviewSetting("global animator_duration_scale", "0") {
                        sample(index, state, reference = true)
                    }
                } else sample(index, state, reference = false)
            }
        } finally {
            inst.runOnMainSync {
                strip?.close()
                service.hide()
            }
            config.uiAutomationFlags = flags
        }
    }

    @Test fun renderSetupWithSyntheticData() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("renderPip") == "true")
        checkEmulator()
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        fun page(name: String, type: Class<out Activity>) {
            val intent = Intent(context, type)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            val activity = inst.afterPipSetup(inst.startActivitySync(intent))
            try {
                activity.awaitCommandFocus()
                lateinit var image: Bitmap
                inst.runOnMainSync {
                    assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
                    val content = activity.findViewById<View>(android.R.id.content)
                    if (type == MainActivity::class.java) {
                        val tip = activity.findViewById<View>(R.id.setup_type_tip)
                        val scroll = generateSequence(tip.parent) { it.parent }.filterIsInstance<ScrollView>().first()
                        scroll.scrollTo(0, scroll.getChildAt(0).height)
                    }
                    image = content.render()
                }
                image.save(context, name)
            } finally {
                inst.runOnMainSync { activity.finish() }
            }
        }
        val previous = ModelSession.current
        val access = context.agentScreenAccess
        try {
            inst.runOnMainSync { ModelSession.current = null }
            page("home", ControlActivity::class.java)
            page("models", ModelSettings::class.java)
            page("setup", PipSettings::class.java)
            page("tools", MainActivity::class.java)
            inst.runOnMainSync {
                ModelSession.current = ModelSession(PlannerConfig("https://one.example/v1", "Test model"), null)
                context.agentScreenAccess = true
            }
            page("settings", PipSettings::class.java)
            page("live", LiveSettings::class.java)
            fun live(provider: ModelProvider, name: String) {
                inst.runOnMainSync {
                    val config = PlannerConfig(provider.url, "example", "synthetic", provider = provider)
                    ModelSession.current = ModelSession(config, null)
                    context.agentScreenAccess = true
                }
                page(name, LiveSettings::class.java)
            }
            live(ModelProvider.OPENAI, "openai-live")
            live(ModelProvider.GEMINI, "gemini-live")
        } finally {
            inst.runOnMainSync {
                context.agentScreenAccess = access
                ModelSession.current = previous
            }
        }
    }
}

internal fun isTestEmulator() = Build.FINGERPRINT.contains("emu") || Build.MODEL.startsWith("sdk", true)
internal fun checkEmulator() = check(isTestEmulator())

private fun View.render() = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }

private fun Bitmap.save(context: Context, name: String) {
    val file = File(context.cacheDir, "pip-$name.png")
    file.outputStream().use { check(compress(Bitmap.CompressFormat.PNG, 100, it)) }
    recycle()
}

internal fun renderSyntheticResult(index: Int) {
    val inst = InstrumentationRegistry.getInstrumentation()
    if (InstrumentationRegistry.getArguments().getString("renderPip") != "true") return
    checkEmulator()
    val frames = mutableMapOf<String, Bitmap>()
    inst.runOnMainSync {
        for (view in WindowInspector.getGlobalWindowViews()) {
            if (!view.isShown || view.width == 0 || view.height == 0) continue
            val name = when {
                view is PipInkView -> "paper"
                view is PipCursor -> "cursor"
                view.id == R.id.agent_panel -> "status"
                view.findViewById<View>(R.id.pill_message)?.isShown == true -> "voice"
                view.id == R.id.screen_panel -> "panel"
                view.findViewById<View>(R.id.pip_answer_text) != null -> "answer"
                else -> continue
            }
            frames[name] = view.render()
        }
    }
    frames.forEach { (name, image) -> image.save(inst.targetContext, "$index-$name") }
}
