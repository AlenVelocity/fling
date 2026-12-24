package dev.fling.app

/**
 * Every number you might want to tune lives in this one file.
 *
 * Change a value, then rebuild and reinstall:
 *
 *     gradlew installDebug
 *
 * To see what your own movements measure, set [SHOW_TUNING_READOUT] to true.
 * Each movement is then a line in the log: how fast the phone moved toward
 * the screen and back, how hard it was pushed, and what the detector decided.
 * Read along with
 *
 *     adb logcat -s Fling
 *
 * Units: acceleration in m/s² (gravity is 9.8), speed in m/s, turning in
 * radians per second (1 rad/s is 57 degrees a second), time in milliseconds
 * unless the name says otherwise.
 *
 * "Toward the screen" always means toward the monitor you are aiming at,
 * measured in the room. GestureDetector.kt explains how.
 */
object FlingConfig {

    // ---- Throw: a flick toward the screen -----------------------------------

    /**
     * How fast the phone must be moving toward the screen for a throw.
     * Recorded flicks on the Fold peaked between 1.4 and 3.0. The gentle
     * push forward that often comes before a yank reaches about 1.0, so do
     * not go much below 1.2.
     */
    const val FLICK_MIN_SPEED = 1.3f

    /**
     * A flick that reaches this speed counts as full strength. The strength
     * (0 to 1) only changes how fast the card flies on both screens.
     */
    const val FLICK_FULL_SPEED = 3.0f

    /**
     * A flick is a burst: at least this much of its speed must have been
     * gained within the last BURST_MS. Recorded flicks gained 1.0 to 2.4;
     * the hand drifting forward after a yank gains about 0.6.
     */
    const val FLICK_BURST = 0.8f

    /** How long a flick is watched to find its top speed before it fires. */
    const val FLICK_WINDOW_MS = 160L

    // ---- Pull: a sharp yank toward you --------------------------------------

    /** How fast the phone must be moving toward you. Recorded yanks: 1.7 to 2.4. */
    const val PULL_MIN_SPEED = 1.4f

    /** A pull is a burst too. Recorded yanks gained 1.5 to 1.9 within BURST_MS. */
    const val PULL_BURST = 1.0f

    /**
     * A hard wind-up before a flick looks like the start of a pull. So a
     * pull is only announced if no flick follows within this long. Raise it
     * if winding up slowly for a flick pulls instead; lower it to make pulls
     * respond sooner.
     */
    const val PULL_CONFIRM_MS = 350L

    // ---- Both gestures ------------------------------------------------------

    /** The stretch of time a burst is measured over. */
    const val BURST_MS = 120L

    /**
     * After a gesture fires, movement is ignored for this long. It covers
     * the stop and the first part of the hand coming back. Flicks made in
     * quick succession were about 700 apart, so keep it under that.
     */
    const val GESTURE_COOLDOWN_MS = 500L

    /**
     * Speed is worked out by adding up acceleration, which drifts. The
     * running total is allowed to fade with this time constant, in seconds.
     * Shorter forgets drift faster but under-reads long movements.
     */
    const val SPEED_MEMORY_SECONDS = 0.6f

    // ---- Aiming --------------------------------------------------------------

    /**
     * The phone counts as held still when it turns slower than this and is
     * pushed less than STEADY_ACCEL. A throw lands where the phone pointed
     * the last time it was still, because the flick itself swings it away.
     */
    const val STEADY_TURN_RATE = 0.8f
    const val STEADY_ACCEL = 1.5f

    /**
     * If the phone has not been still for this long, the throw uses where it
     * points right now instead.
     */
    const val STEADY_AIM_MAX_AGE_MS = 2500L

    /**
     * How quickly the aim follows the sensor, as a time constant in seconds.
     * Longer is steadier but lags behind your hand.
     */
    const val AIM_SMOOTHING_SECONDS = 0.045f

    /** How often the aim is sent to the PC while you hold something. */
    const val AIM_UPDATES_PER_SECOND = 30

    /**
     * false: aim with the game rotation vector (gyroscope and
     *        accelerometer), which is smooth, and let COMPASS_ANCHOR below
     *        take care of its drift. This is the setting to use.
     * true:  aim with Android's own rotation vector, which mixes the compass
     *        in directly. No drift, but it can jump around near a desk full
     *        of electronics.
     */
    const val USE_MAGNETOMETER = false

    /**
     * Keeps the aim from going stale. The gyroscope's sense of direction
     * creeps, and starts somewhere new each time the app comes to the
     * front. With this on, the compass is used to measure that and take it
     * out, slowly enough that its own twitching never shows. A calibration
     * then lasts across app restarts, and is remembered per monitor layout.
     *
     * Turn it off if the marker wanders by itself: that means something
     * magnetic near the desk is bending the compass.
     */
    const val COMPASS_ANCHOR = true

    /**
     * How slowly the aim follows the compass once it has settled, as a
     * time constant in seconds. Longer hides more of the compass's wobble
     * but takes longer to cancel drift. Gyroscope drift is about a degree a
     * minute, so this leaves well under a degree of it. Right after the app
     * opens it follows faster and slows down to this.
     */
    const val COMPASS_FOLLOW_SECONDS = 30f

    /** How long the compass is averaged for when the app comes to the front. */
    const val COMPASS_SEED_MS = 300L

    /**
     * The compass is only believed while the magnetic field it measures is
     * this strong, in microtesla. The earth's is 25 to 65; a speaker magnet
     * nearby pushes it far outside.
     */
    const val COMPASS_FIELD_MIN = 18f
    const val COMPASS_FIELD_MAX = 80f

    /**
     * After calibrating, the PC shows the aim marker for this long even
     * with nothing in hand, so you can see at once whether it is right.
     */
    const val SHOW_AIM_AFTER_CALIBRATION_MS = 6000L

    /**
     * With a single monitor there is nothing to measure the angle between,
     * so the monitor is assumed to fill this many degrees of your view.
     */
    const val SINGLE_SCREEN_SPAN_DEGREES = 40f

    /**
     * The aim marker is hidden once you point this far outside the desk,
     * as a fraction of the desk's width (0.25 means a quarter of it).
     */
    const val AIM_OFF_DESK_MARGIN = 0.25f

    // ---- Several computers: which one is being pointed at ---------------------

    /**
     * With two or more calibrated computers, the one you point at is the
     * one things go to. It changes over only when another computer is this
     * many degrees closer to where the phone points. Raise it if the choice
     * flips while you aim near the edge between two screens.
     */
    const val TARGET_SWITCH_DEGREES = 3f

    /**
     * Pointing further than this from every computer's screens (at the
     * ceiling, at your lap) changes nothing: the last choice stands.
     */
    const val TARGET_REACH_DEGREES = 25f

    /**
     * When pointing moves the choice to another computer, that computer
     * shows the aim marker for this long even with nothing in hand, so you
     * can see on its screen that it is the one now.
     */
    const val SHOW_AIM_AFTER_SWITCH_MS = 1500L

    // ---- Grab: hold the button, point, let go --------------------------------

    /**
     * How much the marker is steadied while the phone hardly turns, in
     * hertz: whatever is quicker than this is taken for trembling. Lower is
     * steadier and trails your hand more. In a quick turn it steadies much
     * less by itself.
     */
    const val GRAB_STEADY_HERTZ = 1.8f

    /**
     * How far the marker moves for a slow, careful turn, as a part of how
     * far it moves for a quick one. Lower makes small things easier to hit
     * and takes more turning.
     */
    const val GRAB_SLOW_GAIN = 0.4f

    /**
     * Swinging the phone this many degrees past the edge of the screens
     * calls the grab off. Pushing slowly against an edge does not.
     */
    const val GRAB_AWAY_DEGREES = 11f

    /** How often the marker's place is sent to the PC during a grab. */
    const val GRAB_UPDATES_PER_SECOND = 60

    /**
     * Letting go of the button nudges the phone. The grab is taken from
     * where the marker was this long before the thumb lifted.
     */
    const val GRAB_RELEASE_LOOKBACK_MS = 70L

    /**
     * Sliding the thumb this far (in dp, about 1/160 inch each) in one go
     * starts drawing a box. A thumb that creeps along while the wrist turns
     * does not.
     */
    const val GRAB_BOX_START_DP = 22f

    /**
     * How many PC pixels the box grows for each dp the thumb slides. Higher
     * reaches further but is harder to place. With motion off the marker
     * itself moves about this far, less when the thumb is slow and more when
     * it is quick.
     */
    const val GRAB_PIXELS_PER_DP = 6f

    // ---- Tuning aids -----------------------------------------------------------

    /**
     * Write measurements of each movement to the log (`adb logcat -s Fling`):
     * the top speed toward the screen and toward you, how much of each came
     * as a burst, and what the detector decided. Turn it on when a gesture
     * stops behaving.
     */
    const val SHOW_TUNING_READOUT = false

    /**
     * Keep a small diary of the aim: once a second which way the gyroscope
     * and the compass think the phone points, and at every calibration tap
     * how far off the previous calibration had become. It is what tells
     * drift from a bent compass from a jolted tap when the aim misbehaves.
     * About 3 kB a minute while the app is open, capped at 1.5 MB, and it
     * never leaves the phone unless you copy it out:
     *
     *     adb exec-out run-as dev.fling.app cat files/aim-log.csv
     */
    const val RECORD_AIM_LOG = true

    /**
     * Write every raw sensor reading to a file, so real movements can be
     * studied on the PC and replayed in a test (see TraceRecorder.kt for how
     * to copy it out). Leave it off for normal use: it writes about 30 kB a
     * second while the app is open.
     */
    const val RECORD_TRACE = false
}
