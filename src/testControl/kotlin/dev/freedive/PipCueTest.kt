package dev.freedive

import android.os.VibrationEffect
import android.os.VibrationEffect.Composition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PipCueTest {
    @Test fun aPreviewIsOneShortTick() {
        val preview = PipCue.PREVIEW.pattern
        assertEquals(listOf(Composition.PRIMITIVE_TICK), preview.pulses.map(Pulse::primitive))
        assertEquals(VibrationEffect.EFFECT_TICK, preview.predefined)
        assertTrue(preview.length <= 20)
    }

    @Test fun approvalFeelsDifferentFromEveryOtherCue() {
        val approval = PipCue.APPROVAL.pattern
        assertEquals(listOf(Composition.PRIMITIVE_QUICK_RISE, Composition.PRIMITIVE_CLICK), approval.pulses.map(Pulse::primitive))
        assertEquals(VibrationEffect.EFFECT_HEAVY_CLICK, approval.predefined)
        assertEquals(PipCue.entries.size, PipCue.entries.map { it.pattern }.toSet().size)
        assertEquals(PipCue.entries.size, PipCue.entries.map { it.pattern.predefined }.toSet().size)
        assertEquals(PipCue.entries.size, PipCue.entries.map { it.pattern.timings }.toSet().size)
    }

    @Test fun doneIsADoubleTick() {
        val done = PipCue.DONE.pattern
        assertEquals(List(2) { Composition.PRIMITIVE_TICK }, done.pulses.map(Pulse::primitive))
        assertTrue(done.pulses[1].delay > 0)
        assertEquals(VibrationEffect.EFFECT_DOUBLE_CLICK, done.predefined)
        assertEquals(2, done.amplitudes.count { it > 0 })
    }

    @Test fun stoppingIsTheLongestBuzz() {
        val stop = PipCue.STOPPED.pattern
        assertTrue(stop.pulses.isEmpty())
        assertNull(stop.predefined)
        assertEquals(1, stop.amplitudes.count { it > 0 })
        for (cue in PipCue.entries - PipCue.STOPPED) {
            assertTrue("$cue", cue.pattern.length * 2 < stop.length)
        }
    }

    @Test fun onlyAVerifiedResultSoundsDone() {
        assertEquals(PipCue.DONE, PipMood.DONE.cue())
        assertEquals(PipCue.DONE, PipMood.PAUSED.cue(verifiedLaunch = true))
        assertEquals(PipCue.STOPPED, PipMood.PAUSED.cue())
        assertEquals(PipCue.STOPPED, PipMood.ERROR.cue())
    }

    @Test fun everyWaveformIsPlayable() {
        for (cue in PipCue.entries) {
            val pattern = cue.pattern
            assertEquals("$cue", pattern.timings.size, pattern.amplitudes.size)
            assertEquals("$cue", 0L, pattern.timings[0])
            assertTrue("$cue", pattern.amplitudes.all { it in 0..255 })
            assertTrue("$cue", pattern.pulses.all { it.scale in 0f..1f && it.delay >= 0 })
            // Off and on segments alternate so the waveform works without amplitude control.
            assertTrue("$cue", pattern.amplitudes.withIndex().all { (i, a) -> (a > 0) == (i % 2 == 1) })
        }
    }
}
