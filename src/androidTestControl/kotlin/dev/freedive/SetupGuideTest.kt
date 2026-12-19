package dev.freedive

import android.app.Activity
import android.content.Intent
import android.view.View
import android.view.WindowManager
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class SetupGuideTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val seen = context.setupSeen
    private val before = ModelSession.current
    private val opened = mutableListOf<Activity>()

    @After fun restore() {
        instrumentation.runOnMainSync {
            opened.forEach(Activity::finish)
            ModelSession.current = before
        }
        context.setupSeen = seen
    }

    private fun launch(intent: Intent) = instrumentation.startActivitySync(
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    ).also(opened::add)

    @Test fun aFreshInstallShowsTheWelcomeAndSkipLandsOnHome() {
        context.setupSeen = false
        val monitor = instrumentation.addMonitor(SetupGuide::class.java.name, null, false)
        val home = try {
            launch(requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))).also {
                val guide = requireNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 5000))
                opened.add(guide)
                guide.awaitCommandFocus()
                instrumentation.runOnMainSync {
                    assertTrue(guide.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                    assertTrue(guide.findViewById<View>(R.id.setup_welcome).isShown)
                    assertTrue(guide.findViewById<View>(R.id.setup_back) == null)
                    guide.findViewById<View>(R.id.setup_skip).performClick()
                    assertTrue(guide.isFinishing)
                }
            }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
        assertTrue(context.setupSeen)
        home.awaitCommandFocus()
        instrumentation.runOnMainSync { assertTrue(home.findViewById<View>(R.id.model_prompt).isShown) }
    }

    @Test fun accessibilityOpensOnlyAfterTheDisclosureIsAccepted() {
        assumeTrue(ControlService.connected == null)
        context.setupSeen = true
        ModelSession.current = ModelSession(PlannerConfig("https://one.example/v1", "material"), null)
        val guide = launch(Intent(context, SetupGuide::class.java))
        guide.awaitCommandFocus()
        instrumentation.runOnMainSync {
            val open = guide.findViewById<View>(R.id.control_access)
            assertTrue(guide.findViewById<View>(R.id.setup_understand).isShown)
            assertFalse(open.isEnabled)
            guide.findViewById<View>(R.id.setup_understand).performClick()
            assertTrue(open.isEnabled)
        }
    }

    @Test fun tryItWaitsForAModel() {
        context.setupSeen = true
        ModelSession.current = null
        val guide = launch(Intent(context, SetupGuide::class.java))
        guide.awaitCommandFocus()
        instrumentation.runOnMainSync {
            guide.findViewById<View>(R.id.setup_next).performClick()
            guide.findViewById<View>(R.id.setup_next).performClick()
            assertTrue(guide.findViewById<View>(R.id.setup_finish).isShown)
            guide.findViewById<View>(R.id.setup_finish).performClick()
            assertTrue(guide.findViewById<View>(R.id.setup_local).isShown)
        }
    }

    @Test fun aServerCardOpensTheServerChoices() {
        ModelSession.current = null
        val settings = launch(Intent(context, ModelSettings::class.java).putExtra(ModelSettings.GROUP, R.id.model_servers))
        settings.awaitCommandFocus()
        instrumentation.runOnMainSync { assertTrue(settings.findViewById<View>(R.id.model_custom).isShown) }
    }
}
