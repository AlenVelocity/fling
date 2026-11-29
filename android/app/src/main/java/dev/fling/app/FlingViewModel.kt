package dev.fling.app

import android.app.Application
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import dev.fling.app.motion.AimLog
import dev.fling.app.motion.Angles
import dev.fling.app.motion.Calibration
import dev.fling.app.motion.CalibrationResult
import dev.fling.app.motion.DeskPoint
import dev.fling.app.motion.GrabAimer
import dev.fling.app.motion.MotionSensors
import dev.fling.app.motion.Pointing
import dev.fling.app.motion.isNearDesk
import dev.fling.app.motion.nearestOnDesk
import dev.fling.app.net.Discovery
import dev.fling.app.net.FoundPc
import dev.fling.app.net.LinkState
import dev.fling.app.net.PcDisplay
import dev.fling.app.net.Protocol
import dev.fling.app.net.Store
import dev.fling.app.share.Keeper
import dev.fling.app.share.ShareIntake
import java.io.File

/**
 * A card on its way off the top of the screen. [startOffset] is how far it
 * had already been dragged, in pixels, so a swiped card leaves from under
 * the finger instead of jumping back to the middle first.
 */
data class Departure(val id: Long, val item: Held, val strength: Float, val startOffset: Float = 0f)

/**
 * What letting go of the Grab button would take, as the computer reports
 * it. [kind] is one of PROTOCOL.md's words: link, file, image, window,
 * screen or region.
 */
data class GrabTarget(val kind: String, val label: String)

/**
 * The app's brain. It owns the connections, the sensors and the cards in
 * hand, and exposes plain values the screen redraws from.
 *
 * The phone is linked with every computer it has paired with at the same
 * time (see [Computer]). One of them is the [target]: where a throw lands
 * and where a pull or a grab comes from. With motion on, the target is the
 * computer the phone points at; a tap on a computer's name chooses it too.
 *
 * It outlives the screen: folding the phone or rotating it rebuilds the
 * screen but keeps this object, so nothing held is lost.
 *
 * Everything here runs on the main thread.
 */
class FlingViewModel(app: Application) : AndroidViewModel(app), Computer.Owner {

    private val store = Store(app)
    private val haptics = Haptics(app)
    private val discovery = Discovery(app, ::onPcsFound)
    private val main = Handler(Looper.getMainLooper())

    val sensors = MotionSensors(app, ::onPointing, ::onFlick, ::onPullGesture).also {
        it.onAnchored = ::onAnchored
    }

    /** The aim diary. Null when FlingConfig.RECORD_AIM_LOG is off. */
    private val aimLog: AimLog? = if (FlingConfig.RECORD_AIM_LOG) AimLog(app) else null

    // ---- what the screen draws (changing any of these redraws it) -------------

    /** Every computer the phone is connected to or trying to reach. */
    val computers = mutableStateListOf<Computer>()

    /** The computer a throw goes to and a pull comes from. Always a linked one, or null. */
    var target: Computer? by mutableStateOf(null)
        private set

    /**
     * The computers worth showing by name: linked ones, and ones that can
     * be paired with. In name order, so each keeps its place on the screen
     * whichever happened to answer first.
     */
    val listed: List<Computer>
        get() = computers.filter { it.isLinked || it.state is LinkState.NeedsPairing }.sortedBy { it.name.lowercase() }

    /** The computer showing a pairing code that is waiting to be typed here. */
    val pairing: Computer? get() = computers.firstOrNull { it.state is LinkState.EnteringCode }

    /** A computer that is being connected to right now, for the status line. */
    val reachingOutTo: String? get() = computers.firstOrNull { it.state is LinkState.Connecting }?.name

    /** True when there is more than one computer to choose between. */
    val severalLinked: Boolean get() = computers.count { it.isLinked } > 1

    /** The target's name, for sentences. */
    val targetName: String get() = target?.name ?: "your computer"

    /** The monitors of the computer being calibrated, or else of the target. */
    val displays: List<PcDisplay> get() = (calibrating ?: target)?.displays ?: emptyList()

    val calibrated: Boolean get() = target?.calibrated == true

    /** The cards in hand. The first one is on top. */
    val hand = mutableStateListOf<Held>()

    /** Cards that were just thrown and are still animating away. */
    val departing = mutableStateListOf<Departure>()

    /**
     * True: flick to throw, yank to pull, point to aim.
     * False: buttons do all three, and the phone can lie on the desk.
     */
    var motionOn: Boolean by mutableStateOf(store.motionGestures)
        private set

    /** While calibrating: which display is being pointed at. Null otherwise. */
    var calibrationStep: Int? by mutableStateOf(null)
        private set

    /** While calibrating: the computer whose screens are being pointed at. */
    var calibrating: Computer? by mutableStateOf(null)
        private set

    var calibrationError: String? by mutableStateOf(null)
        private set

    /**
     * Where a throw would land, for the little map: where the phone points,
     * or with motion off the spot that was tapped on the map.
     */
    var aimOnDesk: DeskPoint? by mutableStateOf(null)
        private set

    /** How the phone is tilted, each part -1 to 1. The card leans with it. */
    var tiltRight: Float by mutableStateOf(0f)
        private set
    var tiltBack: Float by mutableStateOf(0f)
        private set

    /** A short line that shows for a couple of seconds, e.g. "Landed on ALEN-PC". */
    var notice: String? by mutableStateOf(null)
        private set

    /** True between a pull or a grab and the computer's answer. */
    var reaching: Boolean by mutableStateOf(false)
        private set

    /** True when what is being waited for is a grab, not the clipboard. */
    var reachingForGrab: Boolean by mutableStateOf(false)
        private set

    /** The name of the computer that was asked, for "Asking ALEN-PC for its clipboard." */
    var reachingName: String by mutableStateOf("")
        private set

    /** True while the Grab button is held. */
    var grabbing: Boolean by mutableStateOf(false)
        private set

    /** While grabbing: what the computer has outlined. Null until it says. */
    var grabTarget: GrabTarget? by mutableStateOf(null)
        private set

    /** While grabbing: a box is being drawn with the thumb. */
    var grabDrawingBox: Boolean by mutableStateOf(false)
        private set

    /** While grabbing: the phone points away from the desk, so letting go cancels. */
    var grabOffDesk: Boolean by mutableStateOf(false)
        private set

    /** Counts refused throws, so the card can shake its head each time. */
    var refusals: Int by mutableStateOf(0)
        private set

    /** Live sensor numbers, shown only with FlingConfig.SHOW_TUNING_READOUT. */
    var tuning: String by mutableStateOf("")
        private set

    val sensorsAvailable: Boolean get() = sensors.available

    /** Whether a grab is steered by pointing the phone (true) or by the thumb alone. */
    val grabByPointing: Boolean get() = motionOn && calibrated && sensors.available

    // ---- private bookkeeping ----------------------------------------------------

    private val samples = mutableListOf<Pair<PcDisplay, Angles>>()

    /** When the sensors were last switched on, on the uptime clock. */
    private var sensorsOnAtMs = 0L

    /** Until this moment (uptime clock) the target shows the aim marker even with an empty hand. */
    private var showAimUntilMs = 0L
    private var lastDiaryMs = 0L

    /** Computers found on the network, and one typed by hand, if any. */
    private var discovered: List<FoundPc> = emptyList()
    private var typed: FoundPc? = null

    /**
     * True once the target was chosen on purpose, by a tap or by pointing.
     * Until then it is only the first computer that happened to answer, and
     * gives way to the one used last time when that one links.
     */
    private var targetChosen = false

    /** The computer the phone was last seen pointing at. See [followPointing]. */
    private var pointedAt: Computer? = null

    private var foreground = false
    private var tiltBackResting = 0.5f
    private var nextDeparture = 0L
    private var loggedMovement = 0L

    /** The grab in progress, from the button going down to the thumb lifting, and the computer it is on. */
    private var aimer: GrabAimer? = null
    private var grabOn: Computer? = null

    /** The computer a pull or a grab is waiting on. */
    private var reachingFrom: Computer? = null

    init {
        // Files pulled in an earlier run are of no use once their cards are gone.
        File(app.cacheDir, "pulled").deleteRecursively()
    }

    // ---- app in front / in the background -----------------------------------------

    fun onForeground() {
        foreground = true
        sensors.start()
        sensorsOnAtMs = SystemClock.uptimeMillis()
        aimLog?.write('S', "start")
        discovery.start()
        typed = store.manualAddress?.let { parseAddress(it) }
        syncComputers()
        for (computer in computers) {
            computer.failures = 0
            if (!computer.link.isConnectedOrConnecting) computer.connect()
        }
        main.removeCallbacks(tick)
        main.post(tick)
    }

    fun onBackground() {
        foreground = false
        sensors.stop()
        aimLog?.write('S', "stop")
        discovery.stop()
        discovered = emptyList()
        main.removeCallbacksAndMessages(null)
        if (calibrationStep != null) cancelCalibration()
        grabCancel()
        for (computer in computers) computer.disconnect()
        reaching = false
        target = null
        targetChosen = false
        pointedAt = null
    }

    override fun onCleared() {
        for (computer in computers) computer.link.disconnect()
    }

    // ---- finding and connecting to computers ------------------------------------------

    private fun onPcsFound(pcs: List<FoundPc>) {
        discovered = pcs
        syncComputers()
    }

    /**
     * Every computer worth a connection: the ones this phone has linked
     * with before, the ones on the network right now, and an address typed
     * by hand.
     */
    private fun wanted(): List<FoundPc> {
        val byId = LinkedHashMap<String, FoundPc>()
        for (pc in store.knownPcs()) byId[pc.id] = pc
        val unnamed = ArrayList<FoundPc>()
        for (pc in discovered) {
            if (pc.id.isEmpty()) {
                unnamed += pc
                continue
            }
            // The addresses just found come first; the one remembered from
            // last time is kept as a second try.
            val known = byId[pc.id]
            byId[pc.id] = if (known == null) pc else pc.copy(hosts = (pc.hosts + known.hosts).distinct())
        }
        val all = byId.values + unnamed
        val extra = typed?.takeIf { t -> all.none { it.port == t.port && t.hosts.first() in it.hosts } }
        return all + listOfNotNull(extra)
    }

    /** Whether [pc] is a way of reaching [computer]. */
    private fun isSame(computer: Computer, pc: FoundPc): Boolean =
        (pc.id.isNotEmpty() && pc.id == computer.id) ||
            (computer.address.port == pc.port && computer.address.hosts.any { it in pc.hosts })

    /** Makes a [Computer] for each one that is wanted, and lets go of those that are gone. */
    private fun syncComputers() {
        val want = wanted()
        for (pc in want) {
            val existing = computers.firstOrNull { isSame(it, pc) }
            if (existing != null) {
                existing.address = pc
            } else {
                val made = Computer(pc, getApplication(), store, this)
                computers += made
                if (foreground) made.connect()
            }
        }
        // The network search loses sight of computers now and then. One
        // that is still connected is plainly still there.
        for (gone in computers.filter { c -> !c.link.isConnectedOrConnecting && want.none { isSame(c, it) } }) forget(gone)
        retarget()
    }

    /** Drops a computer and everything that was waiting on it. */
    private fun forget(computer: Computer) {
        if (computer === grabOn) endGrab()
        if (computer === reachingFrom) reaching = false
        if (computer === calibrating) endCalibration()
        if (computer === pointedAt) pointedAt = null
        computer.disconnect()
        computers.remove(computer)
        if (computer === target) {
            target = null
            targetChosen = false
        }
    }

    private fun reconnect(computer: Computer) {
        if (foreground && computer in computers && !computer.link.isConnectedOrConnecting) computer.connect()
    }

    /** Connects to an address typed by hand, like "192.168.1.24:47800". */
    fun connectTo(address: String): Boolean {
        val pc = parseAddress(address) ?: return false
        store.manualAddress = address.trim()
        typed = pc
        syncComputers()
        computers.firstOrNull { isSame(it, pc) }?.let {
            it.failures = 0
            if (!it.link.isConnectedOrConnecting) it.connect()
        }
        return true
    }

    private fun parseAddress(text: String): FoundPc? {
        val trimmed = text.trim().removePrefix("ws://").trimEnd('/')
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
        val host = trimmed.substringBeforeLast(':', trimmed)
        val port = if (trimmed.contains(':')) trimmed.substringAfterLast(':').toIntOrNull() ?: return null else Protocol.DEFAULT_PORT
        if (host.isEmpty() || port !in 1..65535) return null
        return FoundPc(id = "", name = host, hosts = listOf(host), port = port)
    }

    // ---- which computer things go to ---------------------------------------------------

    /** A tap on a computer's name: aim everything at it, or start pairing with it. */
    fun choose(computer: Computer) {
        when (computer.state) {
            is LinkState.Linked -> {
                if (grabbing || calibrationStep != null || computer === target) return
                aimAt(computer)
                haptics.tick()
            }
            is LinkState.NeedsPairing -> computer.link.requestPairing()
            else -> {}
        }
    }

    /** Makes [computer] the target, on purpose. */
    private fun aimAt(computer: Computer) {
        moveTarget(computer)
        targetChosen = true
        if (computer.id.isNotEmpty()) store.lastTarget = computer.id
    }

    private fun moveTarget(next: Computer?) {
        val before = target
        if (next === before) return
        if (before != null && before.markerShown) {
            before.link.aimOff()
            before.markerShown = false
        }
        target = next
        aimOnDesk = null
    }

    /**
     * Keeps [target] on a computer that is linked. Called whenever a
     * computer links or goes away.
     */
    private fun retarget() {
        val linked = computers.filter { it.isLinked }
        val now = target?.takeIf { it in linked }
        if (now != null && (targetChosen || now.id == store.lastTarget)) return
        // Nothing was chosen yet: prefer the computer used last time.
        val last = linked.firstOrNull { it.id == store.lastTarget }
        if (now == null) targetChosen = false
        moveTarget(last ?: now ?: linked.firstOrNull())
    }

    /**
     * With motion on, the computer the phone points at becomes the target.
     *
     * Only a change of mind counts: swinging from one computer's screens to
     * another's. Holding the phone still never undoes a tap on a computer's
     * name, so a computer that is not calibrated yet can still be chosen.
     */
    private fun followPointing() {
        if (!motionOn || grabbing || calibrationStep != null) return
        val linked = computers.filter { it.isLinked }
        if (linked.size < 2) return
        // The aim while the hand was last still: a flick or a yank swings
        // the phone about, and that must not pick another computer.
        val aim = sensors.steadyAim ?: sensors.aim ?: return
        val offBy = linked.map { it.offBy(aim, sensors.anchored) }
        val before = pointedAt?.let { linked.indexOf(it) }?.takeIf { it >= 0 }
        val now = Pointing.choose(offBy, before)?.let { linked[it] }
        if (now === pointedAt) return
        pointedAt = now
        if (now == null || now === target) return
        aimAt(now)
        // A tick in the hand and, for a moment, the dot on the screen now
        // aimed at: you are looking at the computers, not at the phone.
        haptics.tick()
        showAimUntilMs = maxOf(showAimUntilMs, SystemClock.uptimeMillis() + FlingConfig.SHOW_AIM_AFTER_SWITCH_MS)
    }

    // ---- Computer.Owner: news from the connections ---------------------------------------

    override fun onState(computer: Computer, state: LinkState) {
        when (state) {
            is LinkState.Searching -> {
                if (computer === grabOn) endGrab()
                if (computer === reachingFrom) reaching = false
                if (computer === calibrating) endCalibration()
                computer.failures++
                if (wanted().none { isSame(computer, it) }) {
                    forget(computer)
                } else {
                    // Try again for as long as the app is in front: soon at
                    // first, then less often for a computer that stays away.
                    val wait = (RETRY_MS * computer.failures).coerceAtMost(RETRY_MAX_MS)
                    main.postDelayed({ reconnect(computer) }, wait)
                }
            }
            is LinkState.Linked, is LinkState.NeedsPairing -> {
                computer.failures = 0
                if (!keepOneOf(computer)) return
                if (state is LinkState.Linked) remember(computer)
            }
            else -> {}
        }
        retarget()
    }

    /**
     * A computer can be reached two ways at once, for example through the
     * network search and through an address typed by hand. Once both have
     * said who they are, one connection is enough. Returns false when
     * [computer] was the one let go.
     */
    private fun keepOneOf(computer: Computer): Boolean {
        val twin = computers.firstOrNull { it !== computer && it.id.isNotEmpty() && it.id == computer.id } ?: return true
        val twinIsFurther = twin.isLinked ||
            (!computer.isLinked && (twin.state is LinkState.NeedsPairing || twin.state is LinkState.EnteringCode))
        val (kept, dropped) = if (twinIsFurther) twin to computer else computer to twin
        kept.address = kept.address.copy(hosts = (kept.address.hosts + dropped.address.hosts).distinct())
        forget(dropped)
        retarget()
        return kept === computer
    }

    /** Notes where a linked computer was reached, so the next launch goes straight there. */
    private fun remember(computer: Computer) {
        val host = computer.link.host ?: return
        store.rememberPc(computer.id, computer.name, host, computer.link.port)
        // An address typed by hand has done its job once the computer is known.
        val byHand = typed
        if (byHand != null && byHand.port == computer.link.port && host in byHand.hosts) {
            typed = null
            store.manualAddress = null
        }
    }

    override fun onDisplays(computer: Computer) {
        aimLog?.write('K', if (computer.calibrated) "restored" else "none for this layout", computer.name, computer.layout)
        if (computer === target) aimOnDesk = null
        if (computer === calibrating) cancelCalibration()
    }

    /**
     * The compass anchor was just measured and every yaw jumped by [shift].
     * Each computer's calibration moves along with it.
     */
    private fun onAnchored(shift: Float) {
        aimLog?.write('A', "%.1f".format(Math.toDegrees(shift.toDouble())))
        for (computer in computers) {
            computer.onAnchored(shift)?.let { aimLog?.write('K', it, computer.name) }
        }
    }

    override fun onLanded(computer: Computer, throwId: String) {
        if (throwId !in computer.inFlight) return
        haptics.landed()
        say("Landed on ${computer.name}")
    }

    override fun onThrowResult(computer: Computer, throwId: String, ok: Boolean, error: String?) {
        val item = computer.inFlight.remove(throwId) ?: return
        if (ok) return
        // It never arrived, so it comes back to hand under a new key, which
        // makes the screen treat it as a card dropping in.
        hand.add(0, item.returned())
        haptics.refused()
        say(error ?: "${computer.name} refused it.")
    }

    override fun onPulled(computer: Computer, items: List<Held>, grabbed: Boolean) {
        reaching = false
        if (items.isEmpty()) {
            say(if (grabbed) "Nothing came back from ${computer.name}." else "${computer.name}'s clipboard is empty.")
            return
        }
        // A link that was pointed at is wanted on this phone's screen, not
        // as a card: open it straight away.
        val link = items.singleOrNull() as? Held.Link
        if (grabbed && link != null && Keeper.open(getApplication(), link.url)) {
            haptics.caught()
            say("Opened from ${computer.name}")
            return
        }
        hand.addAll(0, items)
        haptics.caught()
        say(if (grabbed) "Grabbed from ${computer.name}" else "Caught from ${computer.name}")
    }

    override fun onPullFailed(computer: Computer) {
        reaching = false
        haptics.refused()
        say("That did not arrive in one piece. Try again.")
    }

    override fun onGrabTarget(computer: Computer, kind: String, label: String) {
        if (!grabbing || computer !== grabOn) return
        val found = GrabTarget(kind, label)
        if (found == grabTarget) return
        grabTarget = found
        // A light tick when the marker catches on something small, so it
        // can be felt without looking down at the phone.
        if (kind == "link" || kind == "file" || kind == "image") haptics.tick()
    }

    // ---- pairing ----------------------------------------------------------------------

    fun startPairing(computer: Computer) = computer.link.requestPairing()

    fun submitCode(code: String) {
        pairing?.link?.submitCode(code)
    }

    /** Closing the connection is what tells the computer to take its code down. */
    fun cancelPairing() {
        val computer = pairing ?: return
        computer.disconnect()
        main.postDelayed({ reconnect(computer) }, 300)
    }

    // ---- motion on or off ---------------------------------------------------------------

    /** Switches between moving the phone and using buttons. Remembered. */
    fun useMotion(on: Boolean) {
        if (on == motionOn) return
        motionOn = on
        store.motionGestures = on
        if (!on) {
            if (calibrationStep != null) cancelCalibration()
            tiltRight = 0f
            tiltBack = 0f
        }
        say(if (on) "Flick, yank and point are on." else "Buttons only. The phone can stay on the desk.")
    }

    /** With motion off: a tap on the map says where throws land and grabs start. */
    fun chooseSpot(point: DeskPoint) {
        val on = target ?: return
        if (on.displays.isEmpty()) return
        on.chosenSpot = nearestOnDesk(point, on.displays)
        aimOnDesk = on.chosenSpot
    }

    /**
     * Where something thrown at [on] right now would land, in desktop
     * pixels. Null leaves it to the computer, which uses the middle of its
     * main monitor.
     */
    private fun landingPoint(on: Computer, aimedAt: Angles? = sensors.aim): Pair<Float, Float>? {
        val point = if (motionOn) on.pointAt(aimedAt, sensors.anchored) else on.chosenSpot
        return point?.let { it.x to it.y }
    }

    // ---- sensors -----------------------------------------------------------------------

    private fun onPointing(aim: Angles, right: Float, back: Float) {
        if (!motionOn) return
        // The card leans relative to how the phone is usually held, so the
        // resting angle slowly follows the hand.
        tiltBackResting += 0.02f * (back - tiltBackResting)
        tiltRight = right
        tiltBack = back - tiltBackResting

        // A grab steered by pointing wants every reading, for its smoothing.
        if (grabByPointing) grabOn?.pointAt(aim, sensors.anchored)?.let { aimer?.onPointing(it, SystemClock.uptimeMillis()) }
    }

    /**
     * Runs about 30 times a second while the app is in front. It works out
     * which computer is pointed at and tells it where the marker is: the
     * throw marker while something is held, the grab marker while the Grab
     * button is.
     */
    private val tick = object : Runnable {
        override fun run() {
            main.postDelayed(this, 1000L / FlingConfig.AIM_UPDATES_PER_SECOND)
            if (FlingConfig.SHOW_TUNING_READOUT) showTuning()

            followPointing()
            val on = target
            val point = on?.let { if (motionOn) it.pointAt(sensors.aim, sensors.anchored) else it.spot() }
            aimOnDesk = point
            keepAimHonest()

            val grab = aimer
            if (grab != null) {
                sendGrabMarker(grab)
                return
            }
            if (on == null) return

            // The computer draws the marker only while something is held
            // and, when pointing, only while the phone points at or near
            // its desk.
            val show = point != null &&
                (hand.isNotEmpty() || SystemClock.uptimeMillis() < showAimUntilMs) &&
                calibrationStep == null &&
                on.isLinked &&
                (!motionOn || isNearDesk(point, on.displays, FlingConfig.AIM_OFF_DESK_MARGIN))
            if (show) {
                on.link.sendAim(point.x, point.y)
                on.markerShown = true
            } else if (on.markerShown) {
                on.link.aimOff()
                on.markerShown = false
            }
        }
    }

    /**
     * Once a second: a line in the aim diary, and a check that a restored
     * calibration is not left waiting for a compass that never settles.
     */
    private fun keepAimHonest() {
        val now = SystemClock.uptimeMillis()
        if (now - lastDiaryMs < 1000) return
        lastDiaryMs = now
        if (motionOn && sensors.available) aimLog?.write('T', sensors.describeAim())

        if (!motionOn || sensors.anchored || now - sensorsOnAtMs <= COMPASS_PATIENCE_MS) return
        val waiting = computers.filter { it.waitsForCompass }
        if (waiting.isEmpty()) return
        // The kept calibrations need the compass, and the compass is not to
        // be trusted here right now. Better to say so than to throw at the
        // wrong place. They stay stored for next time.
        for (computer in waiting) computer.dropCalibration()
        aimLog?.write('K', "dropped, compass not trusted")
        say("The compass is unsure here. Calibrate once more.")
    }

    private fun sendGrabMarker(grab: GrabAimer) {
        val on = grabOn ?: return
        // Pointing well away from the desk is how a grab is called off.
        val off = grabByPointing && grab.box == null && !isNearDesk(grab.marker, on.displays, GRAB_OFF_DESK_MARGIN)
        if (off) {
            if (!grabOffDesk) {
                grabOffDesk = true
                grabTarget = null
                on.link.grabOff()
            }
            return
        }
        grabOffDesk = false
        on.link.sendGrabAim(grab.marker.x, grab.marker.y, grab.box)
    }

    /**
     * The tuning readout: how fast the latest movement went toward the
     * screen and toward you, how much of that came as a burst, and what the
     * detector made of it. Each finished movement is also written to the
     * log, where `adb logcat -s Fling` shows it.
     */
    private fun showTuning() {
        val d = sensors.detector
        val readings = "to screen %.1f (burst %.1f) · to you %.1f (burst %.1f) m/s".format(
            d.peakForwardSpeed, d.peakForwardBurst, d.peakBackwardSpeed, d.peakBackwardBurst,
        )
        tuning = "$readings\n${d.verdict}"
        if (d.settled && d.movement != loggedMovement) {
            loggedMovement = d.movement
            Log.i("Fling", "movement ${d.movement}: $readings -> ${d.verdict}")
        }
    }

    private fun onFlick(strength: Float, aimedAt: Angles?) {
        if (!motionOn || grabbing || calibrationStep != null || hand.isEmpty()) return
        throwHand(strength, aimedAt)
    }

    private fun onPullGesture() {
        if (!motionOn || grabbing || calibrationStep != null) return
        pull()
    }

    // ---- throwing -----------------------------------------------------------------------

    /** Dragging the card off the top of the screen throws it too. */
    fun throwBySwipe(strength: Float, startOffset: Float) = throwHand(strength, sensors.aim, startOffset)

    /** The Send button: a throw of middling strength, with no movement at all. */
    fun throwByButton() = throwHand(0.5f, sensors.aim)

    private fun throwHand(strength: Float, aimedAt: Angles?, startOffset: Float = 0f) {
        if (hand.isEmpty()) return
        val on = target
        if (on == null) {
            refuse("Not linked to a computer yet.")
            return
        }
        val items = hand.toList()
        val ids = on.link.throwItems(items, landingPoint(on, aimedAt), strength)
        if (ids.size != items.size) {
            refuse("Not linked to ${on.name} right now.")
            return
        }
        items.forEachIndexed { index, item -> on.inFlight[ids[index]] = item }
        hand.clear()
        // One card is drawn flying away, even when a stack was thrown.
        departing.add(Departure(++nextDeparture, items.first(), strength, startOffset))
        on.markerShown = false
        haptics.thrown()
    }

    fun departureFinished(departure: Departure) {
        departing.remove(departure)
    }

    private fun refuse(why: String) {
        refusals++
        haptics.refused()
        say(why)
    }

    // ---- pulling ---------------------------------------------------------------------------

    /** Asks the target for its clipboard, or the text selected there. */
    fun pull() {
        if (reaching) return
        val on = target
        if (on == null) {
            refuse("Not linked to a computer yet.")
            return
        }
        if (!on.link.pull(landingPoint(on))) return
        waitForAnswer(on, grab = false)
    }

    private fun waitForAnswer(from: Computer, grab: Boolean) {
        reaching = true
        reachingForGrab = grab
        reachingFrom = from
        reachingName = from.name
        haptics.pulled()
        // If the answer never comes, stop waiting.
        main.removeCallbacks(stopReaching)
        main.postDelayed(stopReaching, 20_000)
    }

    private val stopReaching = Runnable { reaching = false }

    // ---- grabbing: hold the button, pick something on the screen, let go ----------------------

    /** The Grab button went down. Returns false when a grab cannot start now. */
    fun grabStart(): Boolean {
        if (grabbing || reaching || calibrationStep != null) return false
        val on = target
        if (on == null) {
            refuse("Not linked to a computer yet.")
            return false
        }
        val pointing = grabByPointing
        val start = (if (pointing) on.pointAt(sensors.aim, sensors.anchored) else on.spot()) ?: return false
        aimer = GrabAimer(pointing, start, on.displays)
        grabOn = on
        // Nothing may shift under a marker that is being placed with care.
        sensors.anchorFrozen = true
        grabbing = true
        grabTarget = null
        grabDrawingBox = false
        grabOffDesk = false
        if (on.markerShown) {
            on.link.aimOff()
            on.markerShown = false
        }
        haptics.tick()
        return true
    }

    /** The thumb slid while holding. [dxDp] and [dyDp] are from where it pressed. */
    fun grabDrag(dxDp: Float, dyDp: Float) {
        val grab = aimer ?: return
        grab.onThumb(dxDp, dyDp, SystemClock.uptimeMillis())
        if (grab.box != null && !grabDrawingBox) {
            grabDrawingBox = true
            haptics.tick()
        }
        // Steered by the thumb, the marker's place is remembered: the next
        // grab, and the next throw, start from there.
        if (!grabByPointing) {
            grabOn?.chosenSpot = grab.marker
            aimOnDesk = grab.marker
        }
    }

    /** The thumb lifted: take what is outlined. */
    fun grabRelease() {
        val grab = aimer ?: return
        val on = grabOn ?: return
        if (grabOffDesk) {
            grabCancel()
            return
        }
        val (point, box) = grab.release(SystemClock.uptimeMillis())
        endGrab()
        if (!on.link.grab(point.x to point.y, box)) {
            on.link.grabOff()
            return
        }
        waitForAnswer(on, grab = true)
    }

    /** The hold ended without a release, or the app left the screen. */
    fun grabCancel() {
        if (aimer == null) return
        val on = grabOn
        endGrab()
        on?.link?.grabOff()
    }

    private fun endGrab() {
        aimer = null
        grabOn = null
        sensors.anchorFrozen = false
        grabbing = false
        grabTarget = null
        grabDrawingBox = false
        grabOffDesk = false
    }

    // ---- what you can do with a card ---------------------------------------------------------

    fun putDown(item: Held) {
        hand.remove(item)
    }

    fun save(item: Held) {
        val result = Keeper.save(getApplication(), item)
        if (result == null) haptics.refused() else haptics.tick()
        say(result ?: "Could not save it.")
    }

    fun share(item: Held) = Keeper.share(getApplication(), item)

    /** Opens a link card in this phone's browser. The card has then done its job. */
    fun open(item: Held.Link) {
        if (Keeper.open(getApplication(), item.url)) hand.remove(item) else say("No app here can open that link.")
    }

    /** Adds cards that were shared into the app. */
    fun onShared(items: List<Held>) {
        if (items.isNotEmpty()) hand.addAll(0, items)
    }

    /** Files chosen in Android's own picker become cards. */
    fun onPicked(uris: List<Uri>) = onShared(ShareIntake.fromUris(getApplication(), uris))

    /** Whatever is on this phone's clipboard becomes a card. */
    fun pasteFromPhone() {
        val items = ShareIntake.fromClipboard(getApplication())
        if (items.isEmpty()) say("This phone's clipboard is empty.") else onShared(items)
    }

    // ---- calibration ----------------------------------------------------------------------------

    /** Calibrates the aim at the target's screens. Each computer is calibrated by itself. */
    fun startCalibration() {
        val on = target ?: return
        if (on.displays.isEmpty()) return
        samples.clear()
        calibrationError = null
        calibrating = on
        calibrationStep = 0
        on.link.aimOff()
        on.markerShown = false
        on.link.calibrate(on.displays[0].id)
    }

    /** The person says: "I am pointing at the middle of this display now." */
    fun calibrationTap() {
        val step = calibrationStep ?: return
        val on = calibrating ?: return
        // Not where the phone points now: the tap has just knocked it. Where
        // it pointed in the moment before.
        val aim = sensors.aimBeforeTap() ?: return
        val display = on.displays.getOrNull(step) ?: return

        // How far the calibration in use until now would have put this tap
        // from the middle it was aimed at. That is the error that had built
        // up, and the diary is the only place it is ever seen.
        val miss = on.pointAt(aim, sensors.anchored)
            ?.let { "%.0f,%.0f".format(it.x - display.centerX, it.y - display.centerY) } ?: ","
        aimLog?.write('C', display.id, sensors.describeAim(), miss, on.name)

        samples += display to aim
        haptics.tick()

        if (step + 1 < on.displays.size) {
            calibrationStep = step + 1
            on.link.calibrate(on.displays[step + 1].id)
            return
        }

        when (val result = Calibration.solve(samples)) {
            is CalibrationResult.Ok -> {
                // Made against the compass anchor, it is good for as long
                // as the monitors stay where they are, so it is kept.
                val kept = sensors.anchored
                on.calibrate(result.mapping, kept)
                aimLog?.write(
                    'K', if (kept) "calibrated, kept" else "calibrated, this session only",
                    "%.0f".format(result.mapping.pixelsPerRadian), "%.0f".format(result.mapping.slantY), on.name,
                )
                endCalibration()
                on.link.calibrate(null)
                // The phone is pointing at this computer right now.
                pointedAt = on
                haptics.caught()
                // Show the marker for a few seconds so the result can be
                // checked by eye, without having to hold something first.
                showAimUntilMs = SystemClock.uptimeMillis() + FlingConfig.SHOW_AIM_AFTER_CALIBRATION_MS
                // With a second computer calibrated, pointing starts to
                // choose between them. This is the moment to say so.
                val choosable = computers.count { it.isLinked && it.calibrated } > 1
                say(if (choosable) "Calibrated. Point at a computer to choose it." else "Calibrated. The dot on ${on.name} is your aim.")
            }
            is CalibrationResult.Failed -> {
                aimLog?.write('K', "failed", result.reason)
                // Start over from the first display, saying why.
                samples.clear()
                calibrationError = result.reason
                calibrationStep = 0
                on.link.calibrate(on.displays[0].id)
                haptics.refused()
            }
        }
    }

    fun cancelCalibration() {
        val on = calibrating
        endCalibration()
        on?.link?.calibrate(null)
    }

    private fun endCalibration() {
        calibrationStep = null
        calibrating = null
        calibrationError = null
        samples.clear()
    }

    // ---- notices ------------------------------------------------------------------------------------

    private val clearNotice = Runnable { notice = null }

    private fun say(text: String) {
        notice = text
        main.removeCallbacks(clearNotice)
        main.postDelayed(clearNotice, 2800)
    }

    private companion object {
        /**
         * While grabbing, pointing this far outside the desk (as a fraction
         * of its width) means "never mind". Tighter than the throw marker's
         * margin, so the way out is easy to find.
         */
        const val GRAB_OFF_DESK_MARGIN = 0.12f

        /** How long a kept calibration waits for the compass before giving up. */
        const val COMPASS_PATIENCE_MS = 4000L

        /** The wait before trying a computer again, times the failures so far. */
        const val RETRY_MS = 1500L
        const val RETRY_MAX_MS = 12_000L
    }
}

/** The same item under a new key, for a card that comes back after a failed throw. */
private fun Held.returned(): Held = when (this) {
    is Held.Text -> copy(key = Held.newKey())
    is Held.Link -> copy(key = Held.newKey())
    is Held.File -> copy(key = Held.newKey())
}
