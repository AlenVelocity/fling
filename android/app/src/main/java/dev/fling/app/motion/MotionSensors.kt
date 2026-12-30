package dev.fling.app.motion

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.view.Surface
import dev.fling.app.FlingConfig

/**
 * The Android side of motion: it switches the phone's sensors on and off
 * and hands every reading to [MotionModel], which does the thinking.
 *
 * Three sensors do the work:
 *  - a rotation vector, which gives the phone's orientation in space,
 *  - linear acceleration, which is acceleration with gravity taken out, and
 *  - the gyroscope, which gives how fast the phone is turning.
 *
 * The compass is left alone: see Room.kt for what it was good for, and what does
 * that now. Only a phone that has no other rotation vector gets the one that
 * Android mixes the compass into. That is better than no pointing at all.
 *
 * "Pointing" means along the screen's up direction, out through the top edge,
 * the way you would point a TV remote. That stays true on both screens of a
 * Fold and when the screen is rotated, because [screenRotation] says which
 * way is up right now.
 */
class MotionSensors(
    context: Context,
    onFlick: (strength: Float) -> Unit,
    onPull: () -> Unit,
    onBegin: () -> Unit,
) : SensorEventListener {

    private val manager = context.getSystemService(SensorManager::class.java)

    private val rotationSensor: Sensor? =
        manager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    private val accelSensor: Sensor? = manager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val gyroSensor: Sensor? = manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    /** False on a device without the sensors Fling needs. */
    val available: Boolean get() = rotationSensor != null && accelSensor != null && gyroSensor != null

    private val model = MotionModel(onFlick, onPull, onBegin)

    /** Called when the sensors were off, so that every yaw may mean something else now. */
    var onLost: (() -> Unit)?
        get() = model.onLost
        set(value) {
            model.onLost = value
        }

    /** The phone hardly turns. */
    val still: Boolean get() = model.still

    /** How fast the phone turns, in degrees a second. */
    val turning: Float get() = model.turning

    /** Where the phone was last held out to. A flick or a yank swings it about, and this does not follow. */
    val heldAim: Angles? get() = model.heldAim

    /** Where the phone pointed just before a tap on its screen jolted it. */
    fun aimBeforeTap(): Angles? = model.aimBeforeTap()

    /** One of Surface.ROTATION_0, _90, _180, _270. */
    var screenRotation: Int = Surface.ROTATION_0
        set(value) {
            field = value
            // Surface.ROTATION_0..270 are the numbers 0..3, which is what the model counts in.
            model.screenRotation = value
        }

    /** The flick and pull detector, for the tuning readout. */
    val detector: GestureDetector get() = model.detector

    /** The latest smoothed aim, or null before the first reading. */
    val aim: Angles? get() = model.aim

    /** The latest aim as it was measured, or null before the first reading. */
    val rawAim: Angles? get() = model.rawAim

    /**
     * Hears every single reading of where the phone points, 200 a second,
     * with nothing smoothed. Only set while a grab wants them.
     */
    var onReading: ((aim: Angles, timeMs: Long) -> Unit)? = null

    /** Writes raw readings to a file while FlingConfig.RECORD_TRACE is on. */
    private val recorder: TraceRecorder? = if (FlingConfig.RECORD_TRACE) TraceRecorder(context) else null

    private var running = false

    /** Switches them on. Those that are on already go on as they were, and with them what is known of the room. */
    fun start() {
        if (running) return
        running = true
        // All three run at 200 readings a second. A flick is over in a tenth
        // of a second, and to follow it the orientation has to be as fresh
        // as the acceleration. 200 is the most an app may ask for:
        // SENSOR_DELAY_FASTEST asks for more, and Android answers with a
        // SecurityException unless the app declares the
        // HIGH_SAMPLING_RATE_SENSORS permission.
        rotationSensor?.let { manager.registerListener(this, it, FAST_SAMPLING_MICROSECONDS) }
        accelSensor?.let { manager.registerListener(this, it, FAST_SAMPLING_MICROSECONDS) }
        gyroSensor?.let { manager.registerListener(this, it, FAST_SAMPLING_MICROSECONDS) }
        recorder?.start(screenRotation, SystemClock.elapsedRealtimeNanos())
    }

    fun stop() {
        if (!running) return
        running = false
        manager.unregisterListener(this)
        recorder?.stop()
        model.reset()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onSensorChanged(event: SensorEvent) {
        val timeMs = event.timestamp / 1_000_000 // the sensor reports nanoseconds
        when (event.sensor.type) {
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                recorder?.record('A', event.timestamp, event.values, 3)
                model.onAccel(event.values, timeMs)
            }
            Sensor.TYPE_GYROSCOPE -> {
                recorder?.record('G', event.timestamp, event.values, 3)
                model.onGyro(event.values)
            }
            else -> {
                recorder?.record('R', event.timestamp, event.values, minOf(4, event.values.size))
                model.onRotation(event.values, timeMs)
                model.rawAim?.let { onReading?.invoke(it, timeMs) }
            }
        }
    }

    private companion object {
        /** 5000 microseconds between readings is 200 readings a second. */
        const val FAST_SAMPLING_MICROSECONDS = 5_000
    }
}
