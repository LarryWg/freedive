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

internal var Context.shakeToStop: Boolean
    get() = getSharedPreferences("control_options", Context.MODE_PRIVATE).getBoolean("shake_to_stop", true)
    set(value) = getSharedPreferences("control_options", Context.MODE_PRIVATE).edit {
        putBoolean("shake_to_stop", value)
    }

// A shake is several strong jolts that reverse direction. Steps, taps and drops do not.
internal class ShakeDetector {
    companion object {
        private const val G = 9.80665f
        const val PEAK = 2.7f * G
        const val QUIET = 1.2f * G
        const val PEAKS = 3
        const val WINDOW_MS = 800L
        const val GAP_MS = 70L
        const val COOLDOWN_MS = 1_500L
        const val SETTLE_MS = 250L
        private const val GRAVITY_MS = 250f
    }

    private val gravity = FloatArray(3)
    private var started = -1L
    private var last = -1L
    private var jolt: FloatArray? = null
    private var joltAt = 0L
    private var previous: FloatArray? = null
    private var first = 0L
    private var lastAt = 0L
    private var count = 0
    private var quietUntil = 0L

    fun reset() {
        started = -1L
        jolt = null
        previous = null
        count = 0
        quietUntil = 0L
    }

    // Returns true once per shake. Values are m/s² including gravity.
    fun sample(timeMs: Long, x: Float, y: Float, z: Float): Boolean {
        if (started < 0 || timeMs < last) {
            gravity[0] = x; gravity[1] = y; gravity[2] = z
            started = timeMs
            last = timeMs
            return false
        }
        // Remove gravity with a slow low-pass so a turned phone is not a jolt.
        val alpha = GRAVITY_MS / (GRAVITY_MS + (timeMs - last).coerceAtLeast(1))
        last = timeMs
        gravity[0] = alpha * gravity[0] + (1 - alpha) * x
        gravity[1] = alpha * gravity[1] + (1 - alpha) * y
        gravity[2] = alpha * gravity[2] + (1 - alpha) * z
        val linear = floatArrayOf(x - gravity[0], y - gravity[1], z - gravity[2])
        val size = sqrt(linear[0] * linear[0] + linear[1] * linear[1] + linear[2] * linear[2])
        if (timeMs - started < SETTLE_MS || timeMs < quietUntil) return false
        val current = jolt
        if (size >= PEAK) {
            if (current == null) joltAt = timeMs
            if (current == null || size > magnitude(current)) jolt = linear
            return false
        }
        if (current == null || size > QUIET) return false
        jolt = null
        return peak(current, joltAt)
    }

    private fun peak(vector: FloatArray, at: Long): Boolean {
        val before = previous
        val reversed = before != null && dot(before, vector) < 0 &&
            at - first <= WINDOW_MS && at - lastAt >= GAP_MS
        if (reversed) count++ else {
            count = 1
            first = at
        }
        previous = vector
        lastAt = at
        if (count < PEAKS) return false
        count = 0
        previous = null
        quietUntil = at + COOLDOWN_MS
        return true
    }

    private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun magnitude(a: FloatArray) = sqrt(dot(a, a))
}

// Listens only while armed. The sensor needs no permission.
internal class ShakeWatch(context: Context, private val shaken: () -> Unit) : SensorEventListener {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val detector = ShakeDetector()
    private val main = Handler(Looper.getMainLooper())
    var armed = false
        private set

    fun arm(on: Boolean) {
        if (on == armed) return
        val sensor = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (on && sensor != null) {
            detector.reset()
            armed = sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME, main)
        } else if (!on) {
            sensors?.unregisterListener(this)
            armed = false
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!armed) return
        val v = event.values
        if (detector.sample(event.timestamp / 1_000_000L, v[0], v[1], v[2])) shaken()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
