package dev.freedive

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibrationEffect.Composition
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import androidx.core.content.edit

private const val OPTIONS = "control_options"

// Android 13 also applies this to touch usage vibrations.
@Suppress("DEPRECATION")
internal val Context.systemHaptics: Boolean
    get() = Settings.System.getInt(contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0

internal var Context.pipHaptics: Boolean
    get() = getSharedPreferences(OPTIONS, Context.MODE_PRIVATE).getBoolean("haptics", systemHaptics)
    set(value) = getSharedPreferences(OPTIONS, Context.MODE_PRIVATE).edit { putBoolean("haptics", value) }

internal enum class PipCue { PREVIEW, APPROVAL, DONE, STOPPED }

// A verified launch hands off to the user, but the step itself is done.
internal fun PipMood.cue(verifiedLaunch: Boolean = false) =
    if (this == PipMood.DONE || verifiedLaunch) PipCue.DONE else PipCue.STOPPED

internal data class Pulse(val primitive: Int, val scale: Float, val delay: Int = 0)

// Primitives first, then a predefined effect, then a plain waveform.
internal data class HapticPattern(
    val pulses: List<Pulse>,
    val predefined: Int?,
    val timings: List<Long>,
    val amplitudes: List<Int>
) {
    val length get() = timings.sum()
}

internal val PipCue.pattern get() = when (this) {
    PipCue.PREVIEW -> HapticPattern(
        listOf(Pulse(Composition.PRIMITIVE_TICK, .6f)),
        VibrationEffect.EFFECT_TICK, listOf(0, 12), listOf(0, 110)
    )
    PipCue.APPROVAL -> HapticPattern(
        listOf(Pulse(Composition.PRIMITIVE_QUICK_RISE, .8f), Pulse(Composition.PRIMITIVE_CLICK, 1f, 40)),
        VibrationEffect.EFFECT_HEAVY_CLICK, listOf(0, 50, 60, 30), listOf(0, 90, 0, 255)
    )
    PipCue.DONE -> HapticPattern(
        listOf(Pulse(Composition.PRIMITIVE_TICK, .9f), Pulse(Composition.PRIMITIVE_TICK, .9f, 90)),
        VibrationEffect.EFFECT_DOUBLE_CLICK, listOf(0, 15, 90, 15), listOf(0, 160, 0, 160)
    )
    PipCue.STOPPED -> HapticPattern(emptyList(), null, listOf(0, 320), listOf(0, 200))
}

internal fun interface HapticMotor {
    fun play(pattern: HapticPattern)
}

internal class PipHaptics(private val context: Context) {
    var motor: HapticMotor = VibratorMotor(context)

    fun play(cue: PipCue) {
        if (context.pipHaptics && context.systemHaptics) motor.play(cue.pattern)
    }
}

private class VibratorMotor(context: Context) : HapticMotor {
    private val vibrator = context.getSystemService(VibratorManager::class.java)?.defaultVibrator

    // Pulses only come from PipCue.pattern.
    @SuppressLint("WrongConstant")
    override fun play(pattern: HapticPattern) {
        val vibrator = vibrator?.takeIf(Vibrator::hasVibrator) ?: return
        val primitives = pattern.pulses.map(Pulse::primitive).toIntArray()
        val effect = when {
            primitives.isNotEmpty() && vibrator.areAllPrimitivesSupported(*primitives) ->
                VibrationEffect.startComposition().apply {
                    pattern.pulses.forEach { addPrimitive(it.primitive, it.scale, it.delay) }
                }.compose()
            pattern.predefined != null &&
                vibrator.areAllEffectsSupported(pattern.predefined) ==Vibrator.VIBRATION_EFFECT_SUPPORT_YES ->
                VibrationEffect.createPredefined(pattern.predefined)
            vibrator.hasAmplitudeControl() ->
                VibrationEffect.createWaveform(pattern.timings.toLongArray(), pattern.amplitudes.toIntArray(), -1)
            else -> VibrationEffect.createWaveform(pattern.timings.toLongArray(), -1)
        }
        try {
            // Touch usage follows the system touch feedback strength.
            if (Build.VERSION.SDK_INT >= 33) {
                vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
            } else vibrator.vibrate(effect)
        } catch (_: RuntimeException) {
        }
    }
}
