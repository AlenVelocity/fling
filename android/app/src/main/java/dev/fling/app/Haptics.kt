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

    /** The paper leaves your hand: one sharp click. */
    fun thrown() = play(VibrationEffect.EFFECT_HEAVY_CLICK)

    /** It touches down on the PC: a softer thud, a moment later. */
    fun landed() = thud(0.7f, VibrationEffect.EFFECT_CLICK)

    /** A pull was recognised: two quick clicks, like a tug on a line. */
    fun pulled() = play(VibrationEffect.EFFECT_DOUBLE_CLICK)

    /** Something from the PC fell into your hand: the heaviest of them. */
    fun caught() = thud(1f, VibrationEffect.EFFECT_HEAVY_CLICK)

    /** A light tick for small confirmations, such as a calibration tap. */
    fun tick() = play(VibrationEffect.EFFECT_TICK)

    /** The lip of the slit was pulled and let go: barely there. */
    fun pluck() {
        val tick = VibrationEffect.Composition.PRIMITIVE_LOW_TICK
        if (vibrator.areAllPrimitivesSupported(tick)) {
            vibrator.vibrate(VibrationEffect.startComposition().addPrimitive(tick, 0.8f).compose())
        } else {
            tick()
        }
    }

    /** Something went wrong: two short buzzes. */
    fun refused() {
        vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 40, 70, 40), -1))
    }

    /** A thud, or [instead] on a phone that cannot make one. */
    private fun thud(strength: Float, instead: Int) {
        val thud = VibrationEffect.Composition.PRIMITIVE_THUD
        if (vibrator.areAllPrimitivesSupported(thud)) {
            vibrator.vibrate(VibrationEffect.startComposition().addPrimitive(thud, strength).compose())
        } else {
            play(instead)
        }
    }

    private fun play(effect: Int) {
        vibrator.vibrate(VibrationEffect.createPredefined(effect))
    }
}
