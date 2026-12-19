package dev.freedive

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.view.View
import android.view.WindowManager
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class CameraPipTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext

    @Test fun cameraStaysOffBehindTheRationaleUntilTheUserContinues() {
        assertFalse(app.packageManager.getActivityInfo(ComponentName(app, CameraPip::class.java), 0).exported)
        assumeTrue(app.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
        val monitor = inst.addMonitor(CameraPip::class.java.name, null, false)
        try {
            app.startActivity(Intent(app, CameraPip::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val screen = checkNotNull(inst.waitForMonitorWithTimeout(monitor, 5000))
            try {
                inst.waitForIdleSync()
                inst.runOnMainSync {
                    assertTrue(screen.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                    assertTrue(screen.findViewById<View>(R.id.camera_rationale).isShown)
                    assertTrue(screen.findViewById<View>(R.id.camera_continue).isShown)
                    assertFalse(screen.findViewById<View>(R.id.camera_read).isShown)
                    assertEquals(View.GONE, screen.findViewById<View>(R.id.camera_pip).visibility)
                }
            } finally {
                inst.runOnMainSync { screen.finish() }
            }
        } finally {
            inst.removeMonitor(monitor)
        }
    }
}
