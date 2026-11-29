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
 * A fourth, the magnetometer, only keeps the aim from going stale (see
 * "the compass anchor" in MotionModel).
 *
 * "Pointing" means along the screen's up direction, out through the top edge,
 * the way you would point a TV remote. That stays true on both screens of a
 * Fold and when the screen is rotated, because [screenRotation] says which
 * way is up right now.
 */
class MotionSensors(
    context: Context,
    /** Smoothed aim, plus how the phone is tilted (each -1 to 1) for the card's lean. */
    private val onPointing: (aim: Angles, tiltRight: Float, tiltBack: Float) -> Unit,
    onFlick: (strength: Float, aimedAt: Angles?) -> Unit,
    onPull: () -> Unit,
) : SensorEventListener {

    private val manager = context.getSystemService(SensorManager::class.java)

    private val rotationSensor: Sensor? =
        if (FlingConfig.USE_MAGNETOMETER) manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        else manager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    /** The compass, when the main rotation sensor does not already include it. */
    private val fieldSensor: Sensor? =
        manager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
            ?.takeIf { FlingConfig.COMPASS_ANCHOR && rotationSensor?.type == Sensor.TYPE_GAME_ROTATION_VECTOR }

    private val accelSensor: Sensor? = manager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val gyroSensor: Sensor? = manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    /** False on a device without the sensors Fling needs. */
    val available: Boolean get() = rotationSensor != null && accelSensor != null && gyroSensor != null

    private val model = MotionModel(onFlick, onPull).also {
        it.compassBuiltIn = rotationSensor?.type == Sensor.TYPE_ROTATION_VECTOR
    }

    /** Called when the compass anchor is first measured, with how far yaw jumped. */
    var onAnchored: ((shift: Float) -> Unit)?
        get() = model.onAnchored
        set(value) {
            model.onAnchored = value
        }

    /** True once yaw means the same thing it meant the last time the app ran. */
    val anchored: Boolean get() = model.anchored

    /** False on a phone with no compass to anchor to: calibrations then last one session. */
    val canAnchor: Boolean get() = model.compassBuiltIn || fieldSensor != null

    /** Holds the anchor still, for while a marker is being placed with care. */
    var anchorFrozen: Boolean
        get() = model.anchorFrozen
        set(value) {
            model.anchorFrozen = value
        }

    /**
     * Where the phone pointed the last time it was held still. A flick or a
     * yank swings it about, and this does not follow.
     */
    val steadyAim: Angles? get() = model.steadyAim

    /** Where the phone pointed just before a tap on its screen jolted it. */
    fun aimBeforeTap(): Angles? = model.aimBeforeTap()

    // The compass's state, for the aim diary.
    private var fieldAccuracy = -1
    private var fieldStrength = 0f

    /** One line of numbers describing the aim right now. See AimLog. */
    fun describeAim(): String {
        val aim = model.aim
        fun deg(radians: Float) = if (radians.isNaN()) "" else "%.1f".format(Math.toDegrees(radians.toDouble()))
        return listOf(
            deg(aim?.yaw ?: Float.NaN),
            deg(aim?.pitch ?: Float.NaN),
            deg(model.compassYaw),
            deg(model.yawOffset),
            if (model.anchored) "1" else "0",
            if (model.compassTrusted) "1" else "0",
            fieldAccuracy.toString(),
            "%.0f".format(fieldStrength),
        ).joinToString(",")
    }

    /** One of Surface.ROTATION_0, _90, _180, _270. Set by the activity. */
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

    /** Writes raw readings to a file while FlingConfig.RECORD_TRACE is on. */
    private val recorder: TraceRecorder? = if (FlingConfig.RECORD_TRACE) TraceRecorder(context) else null

    /** When the screen was last told about the aim, so it hears 60 times a second, not 200. */
    private var lastToldMs = 0L

    fun start() {
        // All three run at 200 readings a second. A flick is over in a tenth
        // of a second, and to follow it the orientation has to be as fresh
        // as the acceleration. 200 is the most an app may ask for:
        // SENSOR_DELAY_FASTEST asks for more, and Android answers with a
        // SecurityException unless the app declares the
        // HIGH_SAMPLING_RATE_SENSORS permission.
        rotationSensor?.let { manager.registerListener(this, it, FAST_SAMPLING_MICROSECONDS) }
        accelSensor?.let { manager.registerListener(this, it, FAST_SAMPLING_MICROSECONDS) }
        gyroSensor?.let { manager.registerListener(this, it, FAST_SAMPLING_MICROSECONDS) }
        // The anchor moves over seconds, so 50 readings a second is plenty.
        fieldSensor?.let { manager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        recorder?.start(screenRotation, SystemClock.elapsedRealtimeNanos())
    }

    fun stop() {
        manager.unregisterListener(this)
        recorder?.stop()
        model.reset()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (sensor?.type == Sensor.TYPE_MAGNETIC_FIELD) fieldAccuracy = accuracy
    }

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
            Sensor.TYPE_MAGNETIC_FIELD -> {
                val v = event.values
                fieldStrength = kotlin.math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
                fieldAccuracy = event.accuracy
                model.onMagneticField(v, event.accuracy, timeMs)
            }
            else -> {
                recorder?.record('R', event.timestamp, event.values, minOf(4, event.values.size))
                model.onRotation(event.values, timeMs)
                val aim = model.aim
                if (aim != null && timeMs - lastToldMs >= 16) {
                    lastToldMs = timeMs
                    onPointing(aim, model.tiltRight, model.tiltBack)
                }
            }
        }
    }

    private companion object {
        /** 5000 microseconds between readings is 200 readings a second. */
        const val FAST_SAMPLING_MICROSECONDS = 5_000
    }
}
