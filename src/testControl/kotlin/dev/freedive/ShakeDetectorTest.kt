package dev.freedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class ShakeDetectorTest {
    private val g = 9.80665f

    // Phone upright in a hand at 50 Hz, with extra acceleration along x, y and z.
    private fun shakes(ms: Long, extra: (Long) -> Triple<Float, Float, Float>): Int {
        val detector = ShakeDetector()
        var count = 0
        var t = 0L
        while (t <= ms) {
            val (x, y, z) = extra(t)
            if (detector.sample(t, x, g + y, z)) count++
            t += 20
        }
        return count
    }

    private fun wave(t: Long, hz: Double, amplitude: Float) = (amplitude * sin(2 * PI * hz * t / 1000)).toFloat()

    @Test fun holdingStillDoesNotStop() {
        assertEquals(0, shakes(10_000) { t -> Triple(0.05f * (t % 3 - 1), 0.08f * (t % 5 - 2), 0f) })
    }

    @Test fun walkingDoesNotStop() {
        // Steps near 2 Hz with heel strikes around 1.5 g.
        assertEquals(0, shakes(20_000) { t ->
            val step = (t % 500).toFloat()
            val strike = if (step < 60) 1.5f * g * sin(PI * step / 60).toFloat() else 0f
            Triple(wave(t, 1.0, 0.25f * g), strike + wave(t, 2.0, 0.3f * g), wave(t, 2.0, 0.2f * g))
        })
    }

    @Test fun runningStepsInOneDirectionDoNotStop() {
        // Strong jolts that do not reverse direction are not a shake.
        assertEquals(0, shakes(20_000) { t ->
            val step = (t % 340).toFloat()
            Triple(0f, if (step < 60) 3.2f * g * sin(PI * step / 60).toFloat() else 0f, 0f)
        })
    }

    @Test fun turningThePhoneDoesNotStop() {
        assertEquals(0, shakes(6_000) { t ->
            val angle = (PI / 2 * (t.coerceAtMost(1_000)) / 1_000).toFloat()
            Triple(g * sin(angle), g * cos(angle) - g, 0f)
        })
    }

    @Test fun tapsAndAKnockDoNotStop() {
        assertEquals(0, shakes(8_000) { t ->
            val since = t % 400
            val tap = if (since < 40) 1.2f * g * cos(PI * since / 20).toFloat() else 0f
            val knock = if (t in 5_000..5_100) 4f * g * cos(PI * (t - 5_000) / 25).toFloat() *
                (1 - (t - 5_000) / 100f) else 0f
            Triple(0f, 0f, tap + knock)
        })
    }

    @Test fun aShakeStopsOnce() {
        assertEquals(1, shakes(1_600) { t ->
            Triple(if (t in 400..1_200) wave(t - 400, 3.0, 3.5f * g) else 0f, 0f, 0f)
        })
    }

    @Test fun aShakeAlongAnyAxisStops() {
        val axes = listOf<(Float) -> Triple<Float, Float, Float>>(
            { Triple(it, 0f, 0f) }, { Triple(0f, it, 0f) }, { Triple(0f, 0f, it) }, { Triple(it * .7f, 0f, it * .7f) }
        )
        for (axis in axes) {
            assertTrue(shakes(1_400) { t -> axis(if (t in 400..1_200) wave(t - 400, 4.0, 3.5f * g) else 0f) } >= 1)
        }
    }

    @Test fun aGentleShakeIsIgnored() {
        assertEquals(0, shakes(3_000) { t -> Triple(wave(t, 3.0, 1.8f * g), 0f, 0f) })
    }

    @Test fun aShakeRightAfterArmingWaitsForTheGravityEstimate() {
        val detector = ShakeDetector()
        var fired = false
        var t = 0L
        while (t < ShakeDetector.SETTLE_MS) {
            fired = fired || detector.sample(t, wave(t, 4.0, 3.5f * g), g, 0f)
            t += 20
        }
        assertFalse(fired)
    }

    @Test fun longShakingStopsOncePerCooldown() {
        assertEquals(1, shakes(2_000) { t -> Triple(if (t >= 400) wave(t - 400, 3.0, 3.5f * g) else 0f, 0f, 0f) })
        assertEquals(2, shakes(4_000) { t -> Triple(if (t >= 400) wave(t - 400, 3.0, 3.5f * g) else 0f, 0f, 0f) })
    }
}
