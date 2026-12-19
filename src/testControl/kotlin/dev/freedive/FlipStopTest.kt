package dev.freedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class FlipStopTest {
    private val g = 9.80665f
    private val up = Triple(0f, 0f, g)
    private val down = Triple(0f, 0f, -g)

    // Samples at 50 Hz. Returns the times at which the detector fired.
    private fun FaceDownDetector.run(from: Long, until: Long, at: (Long) -> Triple<Float, Float, Float>): List<Long> {
        val fired = mutableListOf<Long>()
        var t = from
        while (t < until) {
            val (x, y, z) = at(t)
            if (sample(t, x, y, z)) fired += t
            t += 20
        }
        return fired
    }

    @Test fun faceDownLongEnoughStopsOnce() {
        val detector = FaceDownDetector()
        val fired = detector.run(0, 3_000) { if (it < 500) up else down }
        assertEquals(1, fired.size)
        assertTrue(fired[0] - 500 >= FaceDownDetector.HOLD_MS)
        assertTrue(fired[0] - 500 < FaceDownDetector.HOLD_MS + 60)
    }

    @Test fun aBriefFlipDoesNotStop() {
        val detector = FaceDownDetector()
        assertEquals(emptyList<Long>(), detector.run(0, 4_000) { if (it in 500 until 1_000) down else up })
        assertEquals(emptyList<Long>(), detector.run(4_000, 8_000) { if ((it / 400) % 2 == 0L) down else up })
    }

    @Test fun faceUpNeverStops() {
        val detector = FaceDownDetector()
        val wobble = detector.run(0, 20_000) { t ->
            Triple(0.4f * sin(t / 300f), 0.3f * cos(t / 170f), g + 0.2f * sin(t / 90f))
        }
        assertEquals(emptyList<Long>(), wobble)
    }

    @Test fun uprightOrUpsideDownInAPocketNeverStops() {
        val detector = FaceDownDetector()
        assertEquals(emptyList<Long>(), detector.run(0, 5_000) { Triple(0f, g, 0f) })
        assertEquals(emptyList<Long>(), detector.run(5_000, 10_000) { Triple(0f, -g, 0f) })
        assertEquals(emptyList<Long>(), detector.run(10_000, 15_000) { Triple(-g, 0f, 0f) })
    }

    @Test fun aSlightTiltStillCounts() {
        val angle = (20 * PI / 180).toFloat()
        val detector = FaceDownDetector()
        assertEquals(1, detector.run(0, 2_000) { if (it < 200) up else Triple(g * sin(angle), 0f, -g * cos(angle)) }.size)
    }

    @Test fun aPhoneAlreadyFaceDownMustBeLiftedFirst() {
        val detector = FaceDownDetector()
        assertEquals(emptyList<Long>(), detector.run(0, 3_000) { down })
        assertEquals(1, detector.run(3_000, 6_000) { if (it < 3_400) up else down }.size)
    }

    @Test fun movingWhileFaceDownRestartsTheWait() {
        val detector = FaceDownDetector()
        // Swinging around while upside down keeps the phone from looking still.
        val swinging = detector.run(0, 4_000) { t ->
            if (t < 200) up else Triple(3f * sin(t / 40f), 3f * cos(t / 40f), -g)
        }
        assertEquals(emptyList<Long>(), swinging)
    }

    @Test fun aJoltOnTheTableRestartsTheWait() {
        val detector = FaceDownDetector()
        val fired = detector.run(0, 3_000) { t ->
            when {
                t < 200 -> up
                t in 600..640 -> Triple(0f, 0f, -2.5f * g)
                else -> down
            }
        }
        assertEquals(1, fired.size)
        assertTrue(fired[0] >= 660 + FaceDownDetector.HOLD_MS)
    }

    @Test fun eachFlipStopsAgainAfterLifting() {
        val detector = FaceDownDetector()
        assertEquals(1, detector.run(0, 2_000) { if (it < 200) up else down }.size)
        assertEquals(1, detector.run(2_000, 4_000) { if (it < 2_300) up else down }.size)
    }

    private class FakeSensor : MotionSensor {
        var listener: ((Long, Float, Float, Float) -> Unit)? = null
        var starts = 0
        var available = true

        override fun start(sample: (Long, Float, Float, Float) -> Unit): Boolean {
            starts++
            if (available) listener = sample
            return available
        }

        override fun stop() {
            listener = null
        }

        fun feed(from: Long, until: Long, value: Triple<Float, Float, Float>) {
            var t = from
            while (t < until) {
                listener?.invoke(t, value.first, value.second, value.third)
                t += 20
            }
        }
    }

    @Test fun theSensorIsOnlyReadWhileARunIsActive() {
        val sensor = FakeSensor()
        var flips = 0
        val watch = FlipWatch(sensor) { flips++ }
        watch.arm(false)
        assertEquals(0, sensor.starts)
        assertEquals(null, sensor.listener)

        watch.arm(true)
        assertTrue(watch.armed)
        assertTrue(sensor.listener != null)
        watch.arm(true)
        assertEquals(1, sensor.starts)

        watch.arm(false)
        assertFalse(watch.armed)
        assertEquals(null, sensor.listener)
        assertEquals(0, flips)
    }

    @Test fun anArmedWatchStopsOnAFlipAndIgnoresSamplesAfterDisarming() {
        val sensor = FakeSensor()
        var flips = 0
        val watch = FlipWatch(sensor) { flips++ }
        watch.arm(true)
        sensor.feed(0, 200, up)
        sensor.feed(200, 1_000, down)
        assertEquals(1, flips)

        val stale = sensor.listener!!
        watch.arm(false)
        for (t in 1_000L until 3_000L step 20) stale(t, 0f, 0f, if (t < 1_200) g else -g)
        assertEquals(1, flips)
    }

    @Test fun rearmingNeedsAFreshFlip() {
        val sensor = FakeSensor()
        var flips = 0
        val watch = FlipWatch(sensor) { flips++ }
        watch.arm(true)
        sensor.feed(0, 200, up)
        sensor.feed(200, 500, down)
        watch.arm(false)
        watch.arm(true)
        sensor.feed(500, 1_000, down)
        assertEquals(0, flips)
    }

    @Test fun aMissingSensorLeavesTheWatchUnarmed() {
        val sensor = FakeSensor().apply { available = false }
        val watch = FlipWatch(sensor) {}
        watch.arm(true)
        assertFalse(watch.armed)
        assertEquals(null, sensor.listener)
    }
}
