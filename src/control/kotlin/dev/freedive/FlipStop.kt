package dev.freedive

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit
import kotlin.math.sqrt

internal var Context.flipToStop: Boolean
    get() = getSharedPreferences("control_options", Context.MODE_PRIVATE).getBoolean("flip_to_stop", false)
    set(value) = getSharedPreferences("control_options", Context.MODE_PRIVATE).edit {
        putBoolean("flip_to_stop", value)
    }

// Face down means the screen points at the floor and the phone stays still for HOLD_MS.
internal class FaceDownDetector {
    companion object {
        private const val G = 9.80665f
        const val HOLD_MS = 600L
        private const val DOWN = .85f
        private const val UP = -.5f
        private const val STILL = 1.5f
    }

    private var since = -1L
    private val anchor = FloatArray(3)
    private var lifted = false
    private var fired = false

    fun reset() {
        since = -1L
        lifted = false
        fired = false
    }

    // Returns true once per flip. Values are m/s² including gravity.
    fun sample(timeMs: Long, x: Float, y: Float, z: Float): Boolean {
        val size = sqrt(x * x + y * y + z * z)
        val resting = size in .7f * G..1.3f * G
        if (resting && z / size > UP) {
            // A phone that starts face down must be picked up first.
            lifted = true
            fired = false
        }
        if (!resting || z / size > -DOWN || !lifted || fired) {
            since = -1L
            return false
        }
        val dx = x - anchor[0]
        val dy = y - anchor[1]
        val dz = z - anchor[2]
        if (since < 0 || timeMs < since || sqrt(dx * dx + dy * dy + dz * dz) > STILL) {
            since = timeMs
            anchor[0] = x; anchor[1] = y; anchor[2] = z
            return false
        }
        if (timeMs - since < HOLD_MS) return false
        fired = true
        return true
    }
}

internal interface MotionSensor {
    fun start(sample: (timeMs: Long, x: Float, y: Float, z: Float) -> Unit): Boolean
    fun stop()
}

// The raw accelerometer keeps hand motion visible to the stillness check. No permission is needed.
internal class Accelerometer(context: Context) : MotionSensor, SensorEventListener {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var listener: ((Long, Float, Float, Float) -> Unit)? = null

    override fun start(sample: (Long, Float, Float, Float) -> Unit): Boolean {
        val sensor = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return false
        listener = sample
        return sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI, main)
    }

    override fun stop() {
        listener = null
        sensors?.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val v = event.values
        listener?.invoke(event.timestamp / 1_000_000L, v[0], v[1], v[2])
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

// Reads the sensor only while armed.
internal class FlipWatch(sensor: MotionSensor, private val flipped: () -> Unit) {
    private val detector = FaceDownDetector()
    var armed = false
        private set
    var sensor = sensor
        set(value) {
            check(!armed)
            field = value
        }

    fun arm(on: Boolean) {
        if (on == armed) return
        if (on) {
            detector.reset()
            armed = sensor.start { t, x, y, z ->
                if (armed && detector.sample(t, x, y, z)) flipped()
            }
            if (!armed) sensor.stop()
        } else {
            armed = false
            sensor.stop()
        }
    }
}
