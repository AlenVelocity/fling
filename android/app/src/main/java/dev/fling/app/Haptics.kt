package dev.fling.app

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * The taps you feel. Each moment has its own, so a throw, a landing and a
 * catch can be told apart without looking.
 */
class Haptics(context: Context) {
    private val vibrator: Vibrator = context.getSystemService(VibratorManager::class.java).defaultVibrator

    /** The card leaves your hand: one sharp click. */
    fun thrown() = play(VibrationEffect.EFFECT_HEAVY_CLICK)

    /** The card touches down on the PC: a softer thud, a moment later. */
    fun landed() {
        val thud = VibrationEffect.Composition.PRIMITIVE_THUD
        if (vibrator.areAllPrimitivesSupported(thud)) {
            vibrator.vibrate(VibrationEffect.startComposition().addPrimitive(thud, 0.7f).compose())
        } else {
            play(VibrationEffect.EFFECT_CLICK)
        }
    }

    /** A pull was recognised: two quick clicks, like a tug on a line. */
    fun pulled() = play(VibrationEffect.EFFECT_DOUBLE_CLICK)

    /** Something from the PC arrived in your hand. */
    fun caught() = play(VibrationEffect.EFFECT_CLICK)

    /** A light tick for small confirmations, such as a calibration tap. */
    fun tick() = play(VibrationEffect.EFFECT_TICK)

    /** Something went wrong: two short buzzes. */
    fun refused() {
        vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 40, 70, 40), -1))
    }

    private fun play(effect: Int) {
        vibrator.vibrate(VibrationEffect.createPredefined(effect))
    }
}
