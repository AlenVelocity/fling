package dev.fling.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.fling.app.motion.AimMapping
import dev.fling.app.motion.Angles
import dev.fling.app.motion.DeskPoint
import dev.fling.app.motion.Pointing
import dev.fling.app.net.FoundPc
import dev.fling.app.net.LinkEvents
import dev.fling.app.net.LinkState
import dev.fling.app.net.PcDisplay
import dev.fling.app.net.PcLink
import dev.fling.app.net.Progress
import dev.fling.app.net.Protocol
import dev.fling.app.net.Store

/**
 * One computer this phone can throw at: a Windows PC or a Mac running
 * Fling. It holds that computer's connection, its screens, and how to aim
 * at them.
 *
 * The phone keeps one of these for every computer it finds, all connected
 * at the same time. That is what lets something pulled from one computer be
 * thrown at another: the card never leaves the hand in between.
 *
 * Everything here runs on the main thread. The values the screen draws
 * from ([state], [displays], [calibrated], [name]) redraw it when they
 * change.
 */
class Computer(
    address: FoundPc,
    context: Context,
    private val store: Store,
    private val owner: Owner,
) : LinkEvents {

    /** The view model, told what happens on each computer. */
    interface Owner {
        fun onState(computer: Computer, state: LinkState)
        fun onDisplays(computer: Computer)
        fun onSending(computer: Computer, throwId: String, progress: Progress)
        fun onLanded(computer: Computer, throwId: String)
        fun onThrowResult(computer: Computer, throwId: String, ok: Boolean, error: String?)
        fun onPulled(computer: Computer, items: List<Held>, grabbed: Boolean)
        fun onPullFailed(computer: Computer, busy: Boolean)
        fun onGrabTarget(computer: Computer, kind: String, label: String)
    }

    val link = PcLink(context, store, this)

    /** Where to reach it. Replaced when the network search finds it elsewhere. */
    var address: FoundPc = address

    /**
     * The computer's own id (PROTOCOL.md `server_id`). Empty for an address
     * typed by hand, until the computer has said hello.
     */
    var id: String by mutableStateOf(address.id)
        private set

    var name: String by mutableStateOf(address.name)
        private set

    var state: LinkState by mutableStateOf(LinkState.Searching)
        private set

    /**
     * Why it could not be paired. It hangs up after saying so, and this stays
     * until the person does something about it.
     */
    var refusal: String? by mutableStateOf(null)

    /** Its monitors, left to right. Empty until linked. */
    var displays: List<PcDisplay> by mutableStateOf(emptyList())
        private set

    /** True when pointing at this computer's screens means something. */
    var calibrated: Boolean by mutableStateOf(false)
        private set

    /** What it can do beyond the first version of Fling: "folder", "landing". */
    var features: Set<String> by mutableStateOf(emptySet())
        private set

    /** How throws arrive on its screen: "silk", "flock"... Null when it has only the one way. */
    var landing: String? by mutableStateOf(null)
        private set

    /** Whether whole folders and albums can be thrown at it. */
    val takesFolders: Boolean get() = Protocol.FOLDER in features

    val isLinked: Boolean get() = state is LinkState.Linked

    /** Connection attempts that failed in a row, for pacing the next one. */
    var failures by mutableIntStateOf(0)

    /** True while this computer is drawing the aim marker for this phone. */
    var markerShown = false

    /** With motion off: the spot tapped on the map. Null means the middle of the main monitor. */
    var chosenSpot: DeskPoint? = null

    /** Thrown items by throw id, kept until the computer says how each ended. */
    val inFlight = HashMap<String, Held>()

    // ---- connecting -------------------------------------------------------------

    fun connect() = link.connect(address)

    /** Closes the connection without it counting as a failure. */
    fun disconnect() {
        if (link.isLinked) link.aimOff()
        link.disconnect()
        markerShown = false
        state = LinkState.Searching
    }

    // ---- the landing -------------------------------------------------------------

    /** Chooses how throws arrive on it. It is a setting of the computer, for every phone. */
    fun chooseLanding(id: String) {
        if (landing == null || id == landing) return
        // Shown at once. The computer says it again, or says otherwise.
        if (link.setLanding(id)) landing = id
    }

    /** Chooses it too, and plays it once on its screen. Nothing is sent, saved or opened. */
    fun tryLanding(id: String, aim: Pair<Float, Float>?, speed: Float) {
        if (landing != null && link.tryLanding(id, aim, speed)) landing = id
    }

    // ---- aiming -----------------------------------------------------------------

    private var mapping: AimMapping? = null

    /**
     * True when [mapping] is expressed against the compass anchor, so it
     * stays right across app restarts and can be kept. False for one made
     * before the anchor was measured, which is only good until the sensors
     * are next switched off.
     */
    private var mappingAnchored = false

    /** True when a kept calibration is waiting for the compass to settle. */
    val waitsForCompass: Boolean get() = mapping != null && mappingAnchored

    /**
     * A name for the arrangement of monitors: every position and size. Two
     * arrangements with the same name can share a calibration.
     */
    val layout: String get() = displays.joinToString("|") { "${it.x},${it.y},${it.width},${it.height}" }

    /**
     * Where the phone points on this computer's desk, or null when that is
     * not known: no calibration, or one that is waiting for the compass.
     * [anchored] is whether the compass anchor has been measured.
     */
    fun pointAt(angles: Angles?, anchored: Boolean): DeskPoint? {
        val usable = calibration(anchored) ?: return null
        return angles?.let { usable.toDesk(it) }
    }

    /** The calibration, when it means something now. */
    fun calibration(anchored: Boolean): AimMapping? = mapping?.takeIf { !mappingAnchored || anchored }

    /** How far off this computer's screens the phone points, in radians. Null when not known. */
    fun offBy(angles: Angles?, anchored: Boolean): Float? {
        val usable = calibration(anchored) ?: return null
        val point = angles?.let { usable.toDesk(it) } ?: return null
        return Pointing.offBy(point, displays, usable.pixelsPerRadian)
    }

    /** A calibration was just made. With [anchored] it is kept for next time. */
    fun calibrate(made: AimMapping, anchored: Boolean) {
        mapping = made
        mappingAnchored = anchored
        calibrated = true
        if (anchored) store.saveCalibration(id, layout, made.store())
    }

    /**
     * The compass anchor was just measured and every yaw jumped by [shift].
     * A calibration made before that moment is moved along with it and from
     * now on can be kept. Returns what happened, for the aim diary.
     */
    fun onAnchored(shift: Float): String? {
        val made = mapping
        if (made == null) {
            // The kept calibration was set aside because the compass took
            // too long to settle. It has settled now.
            return if (restoreCalibration()) "restored late" else null
        }
        if (mappingAnchored) return null
        calibrate(made.shifted(shift), anchored = true)
        return "moved with the anchor"
    }

    /** Sets a kept calibration aside. It stays stored for next time. */
    fun dropCalibration() {
        mapping = null
        mappingAnchored = false
        calibrated = false
    }

    /** Brings back the calibration kept for this arrangement of monitors, if there is one. */
    private fun restoreCalibration(): Boolean {
        mapping = if (displays.isEmpty() || id.isEmpty()) null else AimMapping.restore(store.calibrationFor(id, layout))
        mappingAnchored = mapping != null
        calibrated = mapping != null
        return calibrated
    }

    /** The spot things go to with motion off: the one tapped, or the middle of the main monitor. */
    fun spot(): DeskPoint? =
        chosenSpot ?: (displays.firstOrNull { it.primary } ?: displays.firstOrNull())?.let { DeskPoint(it.centerX, it.centerY) }

    // ---- LinkEvents: news from the connection ---------------------------------------

    override fun onLinkState(state: LinkState) {
        // Past hello the computer has told us who it is.
        if (state is LinkState.Linked || state is LinkState.NeedsPairing || state is LinkState.Outdated) {
            if (link.serverId.isNotEmpty()) id = link.serverId
        }
        when (state) {
            is LinkState.Linked -> {
                name = state.pcName
                refusal = null
            }
            is LinkState.NeedsPairing -> {
                name = state.pcName
                if (state.message != null) refusal = state.message
            }
            is LinkState.EnteringCode -> refusal = null
            is LinkState.Outdated -> name = state.pcName
            else -> {}
        }
        if (state is LinkState.Searching) markerShown = false
        this.state = state
        owner.onState(this, state)
    }

    override fun onDisplays(displays: List<PcDisplay>) {
        if (link.serverId.isNotEmpty()) id = link.serverId
        if (displays == this.displays) return
        this.displays = displays
        // A different desk makes the calibration in use meaningless. But
        // this arrangement may have been calibrated before: a monitor that
        // went to sleep and woke up, or simply the last time the app ran.
        restoreCalibration()
        chosenSpot = null
        owner.onDisplays(this)
    }

    override fun onFeatures(features: Set<String>, landing: String?) {
        this.features = features
        this.landing = if (Protocol.LANDING in features) landing ?: "silk" else null
    }

    override fun onLanding(landing: String) {
        if (Protocol.LANDING in features && landing.isNotEmpty()) this.landing = landing
    }

    override fun onSending(throwId: String, progress: Progress) = owner.onSending(this, throwId, progress)

    override fun onLanded(throwId: String) = owner.onLanded(this, throwId)

    override fun onThrowResult(throwId: String, ok: Boolean, error: String?) = owner.onThrowResult(this, throwId, ok, error)

    override fun onPulled(items: List<Held>, grabbed: Boolean) = owner.onPulled(this, items, grabbed)

    override fun onPullFailed(busy: Boolean) = owner.onPullFailed(this, busy)

    override fun onGrabTarget(kind: String, label: String) = owner.onGrabTarget(this, kind, label)
}
