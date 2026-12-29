package dev.fling.app

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.fling.app.motion.AimLog
import dev.fling.app.motion.Angles
import dev.fling.app.motion.DEGREE
import dev.fling.app.motion.DeskPoint
import dev.fling.app.motion.GrabAimer
import dev.fling.app.motion.MotionSensors
import dev.fling.app.motion.Room
import dev.fling.app.motion.mainOf
import dev.fling.app.motion.nearestOnDesk
import dev.fling.app.net.Discovery
import dev.fling.app.net.FoundPc
import dev.fling.app.net.Heard
import dev.fling.app.net.LinkState
import dev.fling.app.net.PcDisplay
import dev.fling.app.net.Progress
import dev.fling.app.net.Release
import dev.fling.app.net.Store
import dev.fling.app.net.Thumbs
import dev.fling.app.net.addressOf
import dev.fling.app.net.askForLatest
import dev.fling.app.share.CatchBook
import dev.fling.app.share.Keeper
import dev.fling.app.share.ShareIntake
import dev.fling.app.share.caught
import dev.fling.app.share.noted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/** Something thrown or caught since the app was started. */
class Past(val item: Held, val caught: Boolean, val computer: String, val at: Long)

/** What stands between this phone and a computer. */
enum class Standing { Ready, Asleep, Looking, Unpaired, Outdated }

/** The last thing that was thrown has arrived [on] a computer. */
class Landed(val on: Computer)

/** The screen, as far as the view model has something to tell it. */
interface Screen {
    /** The phone was flicked, at the target. */
    fun flicked(strength: Float)

    /** Something that was thrown and never was in the hand did not get there. */
    fun cameBack(item: Held)
}

/**
 * What letting go of Receive would take, as the computer reports it. [kind] is
 * one of PROTOCOL.md's words: link, file, image, window or screen.
 */
data class GrabTarget(val kind: String, val label: String)

/**
 * The app's brain. It owns the connections, the sensors and what was shared
 * in or caught, and exposes plain values the screen redraws from.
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
    private val thumbs = Thumbs(app)
    private val discovery = Discovery(app, ::onPcsFound)
    private val main = Handler(Looper.getMainLooper())

    /** Everything on its way. What the screen needs of it is in SendControls.kt. */
    internal val sends: Sends = Sends(SendService.Keeper(app) { number -> sends.find(number).forEach(::stopSending) })

    val sensors = MotionSensors(app, ::onFlick, ::onPullGesture, ::onMovement).also {
        it.onLost = ::onRoomLost
    }

    /** Which way each computer is from here. */
    private val room = Room().also { it.ways = store.ways }

    /** The aim diary. Null when FlingConfig.RECORD_AIM_LOG is off. */
    private val aimLog: AimLog? = if (FlingConfig.RECORD_AIM_LOG) AimLog(app) else null

    // ---- what the screen draws (changing any of these redraws it) -------------

    /** Every computer the phone is connected to or trying to reach. */
    val computers = mutableStateListOf<Computer>()

    /** The computer a throw goes to and a pull comes from. Always a linked one, or null. */
    var target: Computer? by mutableStateOf(null)
        private set

    /**
     * Every computer, in name order, so each keeps its place on the screen
     * whichever happened to answer first.
     */
    val listed: List<Computer> get() = computers.sortedBy { it.name.lowercase() }

    /** The one chosen by hand, even while it cannot be reached. */
    private var wished: Computer? by mutableStateOf(null)

    /**
     * The computer the screen is about: where things go, or else the one that
     * is being waited for. A computer this phone knows comes before one that
     * only happens to be on the network.
     */
    val facing: Computer?
        get() = wished?.takeIf { it in computers } ?: target
            ?: listed.filter { isKnown(it) }.let { known -> known.firstOrNull { it.id == store.lastTarget } ?: known.firstOrNull() }
            ?: listed.firstOrNull { it.state is LinkState.NeedsPairing || it.state is LinkState.EnteringCode }
            ?: listed.firstOrNull { typed?.let { t -> isSame(it, t) } == true }

    fun isKnown(computer: Computer) = computer.id.isNotEmpty() && store.tokenFor(computer.id) != null

    fun standing(computer: Computer): Standing = when {
        computer.isLinked -> Standing.Ready
        computer.state is LinkState.NeedsPairing || computer.state is LinkState.EnteringCode -> Standing.Unpaired
        computer.state is LinkState.Outdated -> Standing.Outdated
        // It was tried more than once and did not answer.
        computer.failures >= 2 -> Standing.Asleep
        else -> Standing.Looking
    }

    /** The computer showing a pairing code that is waiting to be typed here. */
    val pairing: Computer? get() = computers.firstOrNull { it.state is LinkState.EnteringCode }

    private val hands = Hand(changed = ::noteCaught, gone = ::letGo)

    /** What was shared into Fling, or caught from a computer. It stands in the pocket until it is thrown or put down. */
    val hand: List<Held> get() = hands.held

    /** Counts what comes into the hand, so that the screen can tell one lot from the next. */
    val handful: Long get() = hands.lot

    /** Everything that was caught and not saved or put down yet, in the hand or not. */
    val caught: List<Caught> get() = hands.caught

    /** The computer that [item] came from, for as long as it is still to be saved. */
    fun fromOf(item: Held): String? = hands.of(item)?.from

    /** Something is being written to this phone, or was a moment ago. */
    var keeping: Boolean by mutableStateOf(false)
        private set

    /** What was thrown and caught since the start, the latest first. */
    val past = mutableStateListOf<Past>()

    /** Set by the screen while it is there. */
    var screen: Screen? = null

    /**
     * There is something a flick of the phone would throw, so the computer
     * shows where it would land. The screen decides.
     */
    var ready = false

    /** Somebody is picking from the whole phone. Nothing is pulled by a movement meanwhile. */
    var browsing = false

    /**
     * True: flick to throw, yank to pull, point to aim.
     * False: buttons do all three, and the phone can lie on the desk.
     */
    var motionOn: Boolean by mutableStateOf(store.motionGestures)
        private set

    /** The dark look instead of the yellow one. Everything drawn follows this and never the phone's own setting. */
    var dark: Boolean by mutableStateOf(store.dark)
        private set

    /** The Fling this is, like "0.2.1". */
    val version: String = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()

    private var heard by mutableStateOf(store.heard)
    private var asking = false

    /** A newer Fling that this phone can get. */
    val update: Release? get() = heard.newer(version)

    /** "Later" was tapped for that one. It is only told to somebody who looks for it. */
    val updatePutOff: Boolean get() = heard.later == update?.version

    /** The page for aiming is open: the computer to point at now. Null once all of them were. */
    var aimingAt: Computer? by mutableStateOf(null)
        private set

    /** All of them were pointed at, and that came out right. */
    var aimingDone: Boolean by mutableStateOf(false)
        private set

    var aimingError: String? by mutableStateOf(null)
        private set

    /**
     * Whether pointing tells the computers that are here apart. Null when there
     * is nothing to tell apart, or nothing to point with.
     */
    val placed: Boolean?
        get() {
            if (!motionOn || !sensors.available) return null
            val here = pointable()
            return if (here.size < 2) null else here.all { it.id in ways }
        }

    /** The same as in [room], for the screen. */
    private var ways: Set<String> by mutableStateOf(room.ways.keys)

    /** While grabbing: where the marker is. */
    var aimOnDesk: DeskPoint? by mutableStateOf(null)
        private set

    var landed: Landed? by mutableStateOf(null)
        private set

    /** A short line that shows for a couple of seconds, e.g. "Saved to Download / Fling". */
    var notice: String? by mutableStateOf(null)
        private set

    /** True between a pull or a grab and the computer's answer. */
    var reaching: Boolean by mutableStateOf(false)
        private set

    /** True when what is being waited for is a grab, not the clipboard. */
    var reachingForGrab: Boolean by mutableStateOf(false)
        private set

    /** The name of the computer that was asked. */
    var reachingName: String by mutableStateOf("")
        private set

    /** True while the Grab button is held. */
    var grabbing: Boolean by mutableStateOf(false)
        private set

    /** While grabbing: what the computer has outlined. Null until it says. */
    var grabTarget: GrabTarget? by mutableStateOf(null)
        private set

    /** While grabbing: the phone points away from the desk, so letting go cancels. */
    var grabOffDesk: Boolean by mutableStateOf(false)
        private set

    val sensorsAvailable: Boolean get() = sensors.available

    /** Whether a grab is steered by turning the phone (true) or by the thumb alone. */
    val grabByPointing: Boolean get() = motionOn && sensors.available

    // ---- private bookkeeping ----------------------------------------------------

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

    /** The one it has just begun to point at, and since when. */
    private var turningTo: Computer? = null
    private var turningSinceMs = 0L

    /** Until then (uptime clock) a flick is on its way, and swings the phone about. */
    private var holdTargetUntilMs = 0L

    /** What looks like a flick or a yank just now: whom it is for, and where the phone pointed as it began. */
    private class Movement(val on: Computer?, val aim: Angles?)

    private var movement: Movement? = null

    /** When the app came to the front (uptime clock). */
    private var frontSinceMs = 0L

    /** Whom the page for aiming is about, and where the phone pointed for each. */
    private var aimingAll: List<Computer> = emptyList()
    private val taps = LinkedHashMap<String, Angles>()

    /** The app is on the screen. */
    var foreground: Boolean by mutableStateOf(false)
        private set

    /** What there was to say while nobody was looking. */
    private var saidAway: String? = null

    /** Things thrown out of the hand, which is where they come back to. */
    private val fromHand = HashSet<Long>()
    private var loggedMovement = 0L

    /** The grab in progress, from the button going down to the thumb lifting, and the computer it is on. */
    private var aimer: GrabAimer? = null
    private var grabSteered = false
    private var grabSentMs = 0L
    private var grabOn: Computer? = null
    private var leaningSinceMs = 0L

    /** Where the phone pointed for the middle of the screen that the last grab was on. */
    private var grabbedFrom: Angles? = null

    /** The computer a pull or a grab is waiting on. */
    private var reachingFrom: Computer? = null

    private val book = CatchBook(File(app.filesDir, "pulled"), File(app.filesDir, "caught.json"))

    /** Writes down what was caught, one after the other and never in the way of a frame. */
    private val scribe = Executors.newSingleThreadExecutor()

    init {
        val now = System.currentTimeMillis()
        val before = book.read(now).mapNotNull { it.caught(app, book.files) }
        hands.restore(before)
        // The library has a page for words.
        for (one in before.distinctBy { it.item.words ?: it }) if (one.item.words != null) past += Past(one.item, caught = true, one.from, one.at)
        scribe.execute {
            book.sweep(now)
            // Where they were kept before 0.2.
            File(app.cacheDir, "pulled").deleteRecursively()
        }
    }

    // ---- app in front / in the background -----------------------------------------

    fun onForeground() {
        foreground = true
        frontSinceMs = SystemClock.uptimeMillis()
        main.removeCallbacks(restSensors)
        sensors.start()
        aimLog?.write('S', "start")
        discovery.start()
        typed = store.manualAddress?.let(::addressOf)
        // One from before they were looked at.
        if (typed == null) store.manualAddress = null
        syncComputers()
        for (computer in computers) {
            computer.failures = 0
            if (!computer.link.isConnectedOrConnecting) computer.connect()
        }
        main.removeCallbacks(tick)
        main.post(tick)
        saidAway?.let(::say)
        saidAway = null
        lookForUpdate()
    }

    fun onBackground() {
        foreground = false
        discovery.stop()
        discovered = emptyList()
        main.removeCallbacksAndMessages(null)
        // Somebody who only looked at something else and comes back finds that
        // the phone still knows which way the computers are.
        main.postDelayed(restSensors, SENSORS_REST_MS)
        // What would have cleared it is gone too.
        notice = null
        cancelAiming()
        grabCancel()
        // What is being sent goes on. The rest is connected again on return.
        for (computer in computers) if (!sends.isSendingTo(computer)) computer.disconnect()
        reaching = false
        target = null
        targetChosen = false
        wished = null
        pointedAt = null
        movement = null
    }

    private val restSensors = Runnable { sensors.stop() }

    // ---- a newer Fling (net/Update.kt) ------------------------------------------------

    private fun lookForUpdate() {
        if (asking || !heard.isDue(System.currentTimeMillis())) return
        asking = true
        viewModelScope.launch {
            val answer = askForLatest()
            asking = false
            hear(heard.hear(answer, System.currentTimeMillis()))
        }
    }

    private fun hear(now: Heard) {
        heard = now
        store.heard = now
    }

    /** It is not said again at home, until there is an even newer one. */
    fun putOffUpdate() = hear(heard.copy(later = update?.version))

    /** Has the browser download it. */
    fun getUpdate(): Boolean {
        val opened = update?.link?.let { Keeper.open(getApplication(), it) } ?: false
        if (!opened) say("No app here can open that.")
        return opened
    }

    override fun onCleared() {
        main.removeCallbacks(restSensors)
        sensors.stop()
        for (computer in computers) {
            lost(computer)
            computer.link.disconnect()
        }
        scribe.shutdown()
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
        if (computer in aimingAll) cancelAiming()
        if (computer === pointedAt) pointedAt = null
        if (computer === wished) wished = null
        lost(computer)
        computer.disconnect()
        computers.remove(computer)
        if (computer === target) {
            target = null
            targetChosen = false
        }
    }

    /**
     * Forgets [computer] for good, pairing and all. If it is on the network it
     * is soon found again, as one that this phone does not know.
     */
    fun forgetForGood(computer: Computer) {
        store.forgetPc(computer.id)
        knowWays(store.ways)
        if (typed?.let { isSame(computer, it) } == true) {
            typed = null
            store.manualAddress = null
        }
        forget(computer)
        syncComputers()
        retarget()
    }

    private fun reconnect(computer: Computer) {
        if (foreground && computer in computers && !computer.link.isConnectedOrConnecting) computer.connect()
    }

    /** Somebody wants one now. Those that stay away are tried at once, and not only when their wait is over. */
    fun lookAgain() {
        for (computer in computers) if (computer.state is LinkState.Searching || computer.state is LinkState.Outdated) {
            computer.failures = 0
            reconnect(computer)
        }
    }

    /** Connects to an address typed by hand, like "192.168.1.24:47800". Null when it is none. */
    fun connectTo(address: String): Computer? {
        val pc = addressOf(address) ?: return null
        store.manualAddress = address.trim()
        typed = pc
        syncComputers()
        return computers.firstOrNull { isSame(it, pc) }?.also {
            it.failures = 0
            if (!it.link.isConnectedOrConnecting) it.connect()
        }
    }

    // ---- which computer things go to ---------------------------------------------------

    /** Everything goes to [computer] from now on, or does as soon as it answers. */
    fun choose(computer: Computer) {
        if (grabbing || aimingAt != null) return
        // Whoever taps a name is going to point there.
        room.told(computer.id)
        aimLog?.write('N', computer.name)
        wished = computer
        if (computer.isLinked) aimAt(computer) else moveTarget(null)
    }

    /** Makes [computer] the target, on purpose. */
    private fun aimAt(computer: Computer) {
        wished = computer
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
    }

    /**
     * Keeps [target] on a computer that is linked. Called whenever a
     * computer links or goes away.
     */
    private fun retarget() {
        val linked = computers.filter { it.isLinked }
        wished?.let {
            moveTarget(it.takeIf { it in linked })
            return
        }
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
     * Only a change of mind counts: turning from one computer to another.
     * Holding the phone still never undoes a tap on a computer's name, so one
     * that nobody has pointed at yet can still be chosen.
     */
    private fun followPointing() {
        if (!motionOn || grabbing || aimingAt != null) return
        val now = SystemClock.uptimeMillis()
        if (!room.sure) {
            // The first thing it is pointed at is the target, and that shows
            // itself. If it is the wrong one, that can be seen at once.
            val on = target ?: return
            // Another one only answered first. The one used last has a moment too.
            if (!targetChosen && on.id != store.lastTarget && now - frontSinceMs < LAST_ONE_MS &&
                computers.any { it.id == store.lastTarget }
            ) return
            val aim = sensors.aim ?: return
            room.look(aim, sensors.still, now, on.id)
            if (!room.sure) return
            pointedAt = on
            // Whoever answers later does not take its place.
            aimAt(on)
            showAimUntilMs = maxOf(showAimUntilMs, now + FlingConfig.SHOW_AIM_AFTER_SWITCH_MS)
            aimLog?.write('L', describe(aim), on.name)
            return
        }
        if (now < holdTargetUntilMs) return
        val next = pointed(sensors.heldAim ?: return)
        if (next == null || next === pointedAt) {
            turningTo = null
            return
        }
        if (next !== turningTo) {
            turningTo = next
            turningSinceMs = now
        }
        if (now - turningSinceMs < FlingConfig.TARGET_DWELL_MS) return
        // A tick in the hand and, for a moment, the dot on the screen now
        // aimed at: you are looking at the computers, not at the phone.
        if (turnTo(next)) haptics.tick()
        showAimUntilMs = maxOf(showAimUntilMs, now + FlingConfig.SHOW_AIM_AFTER_SWITCH_MS)
    }

    /** Those the phone could point at. */
    private fun pointable() = computers.filter { it.isLinked && it.displays.isNotEmpty() }

    /**
     * Whom a movement or a hold is for that begins with the phone pointing at
     * [aim]: another computer than before if it has just turned there, or else
     * the target, which may have been chosen by its name.
     */
    private fun meant(aim: Angles?): Computer? {
        if (!room.sure || aim == null) return target
        return pointed(aim)?.takeIf { it !== pointedAt } ?: target
    }

    /** Something is done to [on], with the phone pointing at [aim]. That makes it the target for good. */
    private fun settle(on: Computer, aim: Angles?) {
        if (!room.sure) {
            room.acted(on.id, aim)
            pointedAt = on
        }
        if (on !== target) turnTo(on) else aimAt(on)
    }

    /** The one it points at with [aim], which is the one from before unless another is clearly nearer. */
    private fun pointed(aim: Angles): Computer? {
        val here = pointable()
        val id = room.pointsAt(aim, here.associate { it.id to it.displays }, pointedAt?.id)
        return here.firstOrNull { it.id == id }
    }

    /** The phone was turned to [next]. True if things went to another one until now. */
    private fun turnTo(next: Computer): Boolean {
        turningTo = null
        pointedAt = next
        if (next === target) return false
        aimAt(next)
        aimLog?.write('W', describe(sensors.heldAim), next.name)
        return true
    }

    /** The sensors were off. What is pointed at next is where things go, as after opening the app. */
    private fun onRoomLost() {
        room.lost()
        aimer?.startOver()
        grabbedFrom = null
        movement = null
        // The taps so far were measured from another north.
        if (taps.isNotEmpty()) aimOver("The phone lost its way there. Once more, from this ring.")
        aimLog?.write('S', "lost")
    }

    private fun knowWays(all: Map<String, Angles>) {
        room.ways = all
        ways = all.keys
        if (store.ways != all) store.ways = all
    }

    // ---- Computer.Owner: news from the connections ---------------------------------------

    override fun onState(computer: Computer, state: LinkState) {
        when (state) {
            is LinkState.Searching -> {
                if (computer === grabOn) endGrab()
                if (computer === reachingFrom) reaching = false
                if (computer in aimingAll) cancelAiming()
                lost(computer)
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
                if (state is LinkState.Linked) {
                    remember(computer)
                    sayAimAnew()
                }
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
        if (computer in aimingAll) cancelAiming()
        // The marker was on screens that are not there any more, or not there.
        if (computer === grabOn) grabCancel()
        sayAimAnew()
    }

    /** Once, to somebody whose directions are from before 0.2.2. */
    private fun sayAimAnew() {
        if (placed == false && store.dropCalibrations()) say("Pointing is steadier now. Aim at your screens once more.")
    }

    override fun onLanded(computer: Computer, throwId: String) {
        if (throwId !in computer.inFlight) return
        haptics.landed()
    }

    override fun onSending(computer: Computer, throwId: String, progress: Progress) = sends.moved(computer, throwId, progress)

    override fun onThrowResult(computer: Computer, throwId: String, ok: Boolean, error: String?) {
        if (!ok) return notThrown(computer, throwId, error ?: "${computer.name} refused it.")
        val short = sends.ended(computer, throwId, null)
        val item = computer.inFlight.remove(throwId) ?: return
        fromHand.remove(item.key)
        hands.landed(item)
        tidy()
        // Of several, the last one says it. Until then something is still going, and may come back.
        if (!sends.isSendingTo(computer) && sends.whole) landed = Landed(computer)
        if (!tellEnd() && short != null) say(short)
        rest(computer)
    }

    /** [throwId] did not get there, or was stopped on the way. */
    internal fun notThrown(computer: Computer, throwId: String, why: String, stopped: Boolean = false) {
        sends.ended(computer, throwId, why, stopped)
        val item = computer.inFlight.remove(throwId) ?: return
        val hadIt = fromHand.remove(item.key)
        if (stopped) haptics.tick() else haptics.refused()
        if (hadIt) {
            // It comes back to hand under a new key, which makes the screen
            // treat it as something new coming down.
            val again = item.returned()
            hands.returned(item, again)
            thumbs.prepare(listOf(again))
        } else {
            hands.returned(item, null)
            screen?.cameBack(item)
        }
        tidy()
        if (!tellEnd()) say(why)
        rest(computer)
    }

    /** Off the screen a connection is only kept for as long as something goes over it. */
    private fun rest(computer: Computer) {
        if (!foreground && !sends.isSendingTo(computer)) computer.disconnect()
    }

    override fun onPulled(computer: Computer, items: List<Held>, grabbed: Boolean) {
        reaching = false
        if (items.isEmpty()) {
            say(if (grabbed) "Nothing came back" else "${computer.name}'s clipboard is empty.")
            return
        }
        if (grabbed) {
            val by = room.nudge(computer.id, grabbedFrom)
            if (by != 0f) aimLog?.write('D', "%.1f".format(by / DEGREE), computer.name)
        }
        // A link that was pointed at is wanted on this phone's screen, not
        // in the hand: open it straight away.
        val link = items.singleOrNull() as? Held.Link
        if (grabbed && foreground && link != null && Keeper.open(getApplication(), link.url)) {
            haptics.caught()
            remember(items, caught = true, computer.name)
            say("Opened from ${computer.name}")
            return
        }
        // It is felt when it falls into the pocket: see [fell].
        remember(items, caught = true, computer.name)
        // A new lot, also when something is still standing there.
        hands.catch(items, computer.name, System.currentTimeMillis())
        thumbs.prepare(items)
        tidy()
    }

    override fun onPullFailed(computer: Computer, busy: Boolean) {
        if (computer !== reachingFrom) return
        reaching = false
        haptics.refused()
        say(if (busy) "${computer.name} is still sending the last one." else "That did not arrive in one piece. Try again.")
    }

    override fun onGrabTarget(computer: Computer, kind: String, label: String) {
        if (!grabbing || computer !== grabOn) return
        val found = GrabTarget(kind, label)
        if (found == grabTarget) return
        grabTarget = found
        // A light tick when the marker catches on something small, so it
        // can be felt without looking down at the phone.
        val small = kind == "link" || kind == "file" || kind == "image"
        if (small) haptics.tick()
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

    // ---- yellow or dark ---------------------------------------------------------------

    /** Switches the look, at once and for good. */
    fun goDark(on: Boolean) {
        if (on == dark) return
        dark = on
        store.dark = on
    }

    // ---- motion on or off ---------------------------------------------------------------

    /** Switches between moving the phone and using buttons. Remembered. */
    fun useMotion(on: Boolean) {
        if (on == motionOn) return
        motionOn = on
        store.motionGestures = on
        if (!on) cancelAiming()
        say(if (on) "Flick, yank and point are on." else "Buttons only. The phone can stay on the desk.")
    }

    /** With motion off: a tap on the map says where throws land and grabs start. */
    fun chooseSpot(point: DeskPoint) {
        val on = target ?: return
        if (on.displays.isEmpty()) return
        on.chosenSpot = nearestOnDesk(point, on.displays)
    }

    /**
     * Where something thrown at [on] lands: the middle of its main monitor, or
     * with motion off the spot that was tapped.
     */
    fun landsOn(on: Computer): DeskPoint? = if (motionOn) on.middle else on.spot

    /**
     * The same, as the computer is told. Null leaves it to the computer, which
     * takes the same middle, and knows best where that is if its screens have
     * just changed.
     */
    internal fun landingPoint(on: Computer): Pair<Float, Float>? = if (motionOn) null else on.chosenSpot?.let { it.x to it.y }

    // ---- sensors -----------------------------------------------------------------------

    /** Which edge of the phone is up now, one of Surface.ROTATION_0 to _270. */
    fun onScreenTurned(rotation: Int) {
        if (rotation == sensors.screenRotation) return
        sensors.screenRotation = rotation
        aimer?.startOver()
    }

    /** While a grab is steered by the phone: every reading of where it points. */
    private fun onGrabReading(aim: Angles, timeMs: Long) {
        val grab = aimer ?: return
        val on = grabOn ?: return
        grab.onAim(aim, timeMs)
        if (grab.pointing) room.acted(on.id, grab.from)
        if (!goOver(grab, on, aim, timeMs)) sendGrabMarker(grab)
    }

    /**
     * Turned past the edge of one computer's screens and to another's, the
     * marker goes on over there, and begins in the middle again. So it does
     * when the phone was still being read or turned as Receive was pressed, and
     * ends up at another one than before. True if it did.
     */
    private fun goOver(grab: GrabAimer, on: Computer, aim: Angles, timeMs: Long): Boolean {
        val next = if (on.id in room.ways && (grab.arrived || grab.leaning || grab.atEdge)) pointed(aim) else null
        if (next == null || next === on || !room.isAcross(next.id, aim, next.displays)) {
            leaningSinceMs = 0L
            return false
        }
        if (leaningSinceMs == 0L) leaningSinceMs = timeMs
        val wait = if (grab.leaning) FlingConfig.GRAB_OVER_MS else FlingConfig.GRAB_EDGE_MS
        if (!grab.arrived && timeMs - leaningSinceMs < wait) return false
        leaningSinceMs = 0L
        aimer = GrabAimer.byHand(aim, next.displays, sensors.turning) ?: return false
        on.link.grabOff()
        grabOn = next
        grabTarget = null
        grabOffDesk = false
        grabSentMs = 0L
        turnTo(next)
        haptics.tick()
        aimLog?.write('G', "over", describe(aim), next.name)
        return true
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
            if (FlingConfig.SHOW_TUNING_READOUT) logTuning()

            followPointing()
            keepDiary()

            val grab = aimer
            if (grab != null) {
                aimOnDesk = grab.marker
                sendGrabMarker(grab)
                return
            }
            val on = target ?: return
            val point = landsOn(on)

            // The computer draws the marker only while there is something to
            // throw and, when pointing, only while the phone points there.
            val show = point != null &&
                (ready || SystemClock.uptimeMillis() < showAimUntilMs) &&
                aimingAt == null &&
                on.isLinked &&
                (!motionOn || pointsTo(on))
            if (show) {
                on.link.sendAim(point.x, point.y)
                on.markerShown = true
            } else if (on.markerShown) {
                on.link.aimOff()
                on.markerShown = false
            }
        }
    }

    /** The phone is held out to [on], and not just being read or lying there. */
    private fun pointsTo(on: Computer): Boolean {
        val aim = sensors.aim ?: return false
        return aim.pitch / DEGREE in FlingConfig.SHOW_AIM_PITCH && !room.isTurnedAway(on.id, aim, on.displays)
    }

    /** Once a second: a line in the aim diary. */
    private fun keepDiary() {
        val now = SystemClock.uptimeMillis()
        if (aimLog == null || now - lastDiaryMs < 1000 || !motionOn || !sensors.available) return
        lastDiaryMs = now
        aimLog.write('T', describe(sensors.aim), if (room.sure) 1 else 0, target?.name)
    }

    private fun describe(aim: Angles?): String = if (aim == null) "," else "%.1f,%.1f".format(aim.yaw / DEGREE, aim.pitch / DEGREE)

    private fun sendGrabMarker(grab: GrabAimer) {
        val on = grabOn ?: return
        if (grab.away) {
            if (!grabOffDesk) {
                grabOffDesk = true
                grabTarget = null
                on.link.grabOff()
            }
            return
        }
        grabOffDesk = false
        val now = SystemClock.uptimeMillis()
        if (now - grabSentMs < 1000L / FlingConfig.GRAB_UPDATES_PER_SECOND) return
        grabSentMs = now
        on.link.sendGrabAim(grab.marker.x, grab.marker.y)
    }

    /**
     * The tuning readout: how fast the latest movement went toward the
     * screen and toward you, how much of that came as a burst, and what the
     * detector made of it. Each finished movement is a line in the log,
     * where `adb logcat -s Fling` shows it.
     */
    private fun logTuning() {
        val d = sensors.detector
        if (!d.settled || d.movement == loggedMovement) return
        loggedMovement = d.movement
        val readings = "to screen %.1f (burst %.1f) · to you %.1f (burst %.1f) m/s".format(
            d.peakForwardSpeed, d.peakForwardBurst, d.peakBackwardSpeed, d.peakBackwardBurst,
        )
        Log.i("Fling", "movement ${d.movement}: $readings -> ${d.verdict}")
    }

    /** Whether moving the phone does anything now. */
    private val listens get() = foreground && motionOn && !grabbing && aimingAt == null

    /**
     * Something begins that may be a flick or a yank. It is for whom the phone
     * points at now, also if it had turned there only a moment before, and
     * also if it is somewhere else by the time that it is known.
     */
    private fun onMovement() {
        movement = if (listens) sensors.heldAim.let { Movement(meant(it), it) } else null
    }

    private fun onFlick(strength: Float) {
        val begun = movement ?: return
        movement = null
        if (!listens || !ready) return
        val on = begun.on
        // It went away in that moment. No other one gets it instead.
        if (on != null && !on.isLinked) return haptics.refused()
        if (on != null) settle(on, begun.aim)
        // From here on, until it has left, nothing changes that.
        holdTargetUntilMs = SystemClock.uptimeMillis() + HOLD_TARGET_MS
        aimLog?.write('F', describe(begun.aim), on?.name, "%.2f".format(strength))
        screen?.flicked(strength)
    }

    private fun onPullGesture() {
        val begun = movement ?: return
        movement = null
        if (!listens || hand.isNotEmpty() || browsing) return
        pull(begun.on)
    }

    // ---- throwing -----------------------------------------------------------------------

    /**
     * Throws [items] at the target. [strength] is 0 to 1. Null when they are on
     * their way. Otherwise everything is still here, and this is why: [NOBODY],
     * or something to read.
     */
    fun throwThese(items: List<Held>, strength: Float): String? {
        val on = target
        val why = if (on == null) NOBODY else whyNot(items, on)
        if (on == null || why != null) {
            haptics.refused()
            return why
        }
        val ids = on.link.throwItems(items, landingPoint(on), strength, thumbs)
        if (ids.size != items.size) {
            haptics.refused()
            return NOBODY
        }
        items.forEachIndexed { index, item ->
            on.inFlight[ids[index]] = item
        }
        for (item in hands.fling(items)) fromHand += item.key
        sends.began(on, on.name, loadsOf(items, ids))
        remember(items, caught = false, on.name)
        on.markerShown = false
        haptics.thrown()
        return null
    }

    private fun remember(items: List<Held>, caught: Boolean, computer: String) {
        for (item in items) {
            val same = { it: Past -> it.item.words != null && it.item.words == item.words }
            if (item.words != null) past.removeAll(same)
            past.add(0, Past(item, caught, computer, System.currentTimeMillis()))
        }
        while (past.size > 60) past.removeAt(past.size - 1)
    }

    /** Something fell into the pocket: that is felt. */
    fun fell() = haptics.caught()

    /** Another one is in front, or one was chosen. */
    fun ticked() = haptics.tick()

    /** The lip was pulled far enough. */
    fun plucked() = haptics.pluck()

    /** It was to be thrown, and there is nobody to catch it. */
    fun refused() = haptics.refused()

    /** Small pictures of what may be thrown next, so they are there in time. */
    fun prepare(items: List<Held>) {
        thumbs.prepare(items)
        tidy(items)
    }

    private fun refuse(why: String) {
        haptics.refused()
        say(why)
    }

    // ---- pulling ---------------------------------------------------------------------------

    /** Asks the target for its clipboard, or the text selected there. */
    fun pull() = pull(target)

    private fun pull(on: Computer?) {
        if (reaching) return
        if (on == null) {
            refuse("Not linked to a computer yet.")
            return
        }
        if (!on.link.pull(landingPoint(on))) return
        waitForAnswer(on, grab = false)
    }

    private fun waitForAnswer(from: Computer, grab: Boolean) {
        // Of two computers the one that was asked last is listened to.
        if (reachingFrom !== from) reachingFrom?.link?.forgetAnswer()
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

    /** Receive is held. Returns false when a grab cannot start now. [byHand]: the phone may steer it. */
    fun grabStart(byHand: Boolean = true): Boolean {
        if (grabbing || reaching || aimingAt != null) return false
        val steered = byHand && grabByPointing
        // It may have turned to another one only just now.
        val on = if (steered && SystemClock.uptimeMillis() >= holdTargetUntilMs) meant(sensors.heldAim) else target
        if (on == null) {
            refuse("Not linked to a computer yet.")
            return false
        }
        val aim = sensors.rawAim
        val grab = if (steered) GrabAimer.byHand(aim, on.displays, sensors.turning) else on.spot?.let { GrabAimer.byThumb(it, on.displays) }
        aimer = grab ?: return false
        grabSteered = steered
        if (steered) sensors.onReading = ::onGrabReading
        // Nobody who answers during the hold becomes the target instead.
        if (on !== target) turnTo(on) else aimAt(on)
        grabOn = on
        leaningSinceMs = 0L
        grabbing = true
        grabTarget = null
        grabOffDesk = false
        aimOnDesk = grab.marker
        aimLog?.write('G', "start", describe(aim), on.name)
        if (on.markerShown) {
            on.link.aimOff()
            on.markerShown = false
        }
        haptics.tick()
        return true
    }

    /** With motion off: the thumb slid while holding. [dxDp] and [dyDp] are from where it pressed. */
    fun grabDrag(dxDp: Float, dyDp: Float) {
        val grab = aimer ?: return
        if (grabSteered) return
        grab.onThumb(dxDp, dyDp, SystemClock.uptimeMillis())
        // The marker's place is remembered: the next grab, and the next throw,
        // start from there.
        grabOn?.chosenSpot = grab.marker
        aimOnDesk = grab.marker
        sendGrabMarker(grab)
    }

    /** A finger on the drawing of the screens, at [point]. A grab begins there, or goes there, however the phone is held. */
    fun grabAt(point: DeskPoint) {
        if (!grabbing && !grabStart(byHand = false)) return
        val grab = aimer ?: return
        grab.put(point)
        aimOnDesk = grab.marker
        sendGrabMarker(grab)
    }

    /** The thumb lifted: take what is outlined. */
    fun grabRelease() {
        val grab = aimer ?: return
        val on = grabOn ?: return
        if (grabOffDesk) {
            grabCancel()
            return
        }
        val point = grab.release()
        grabbedFrom = grab.from
        aimLog?.write('G', "take", describe(sensors.aim), on.name)
        endGrab()
        if (!on.link.grab(point.x to point.y)) {
            on.link.grabOff()
            return
        }
        waitForAnswer(on, grab = true)
    }

    /** The hold ended without a release, or the app left the screen. */
    fun grabCancel() {
        if (aimer == null) return
        val on = grabOn
        aimLog?.write('G', "leave", describe(sensors.aim), on?.name)
        endGrab()
        on?.link?.grabOff()
    }

    private fun endGrab() {
        aimer = null
        sensors.onReading = null
        grabOn = null
        grabbing = false
        grabTarget = null
        grabOffDesk = false
        aimOnDesk = null
    }

    // ---- what you can do with what is held --------------------------------------------------

    fun putDown(items: List<Held> = hand.toList()) {
        // Its bytes are still being read.
        if (keeping && items.any { hands.of(it) != null }) return
        hands.putDown(items)
        tidy()
    }

    /** Words that are not to be offered again. */
    fun forget(items: List<Held>) {
        past.removeAll { old -> old.item.words != null && items.any { it.words == old.item.words } }
    }

    /** Back to the last things on this phone. What was caught is not put down by that, and stays in the pocket. */
    fun leaveHand() {
        if (hand.any { it.fromPc }) hands.leave() else hands.putDown(hand.toList())
        tidy()
    }

    /**
     * Keeps [items] on this phone, and takes them out of the pocket once it
     * was read where they went. Those that could not be written stay.
     */
    fun keep(items: List<Held>) {
        if (keeping || items.isEmpty()) return
        keeping = true
        viewModelScope.launch {
            val went = items.associateWith { item ->
                // The clipboard is at once. A file may be large.
                if (item.words != null) Keeper.save(getApplication(), item) else withContext(Dispatchers.IO) { Keeper.save(getApplication(), item) }
            }
            val kept = went.filterValues { it != null }.keys.toList()
            if (kept.size < items.size) haptics.refused() else haptics.tick()
            say(keptWords(items.size, kept.size, went.values.firstOrNull { it != null }))
            // Long enough to read it.
            if (kept.isNotEmpty()) delay(1100)
            keeping = false
            putDown(kept)
        }
    }

    fun share(items: List<Held>) {
        hands.lend(items)
        Keeper.share(getApplication(), items)
    }

    /** Opens [item] in another app. False when no app here can. */
    fun open(item: Held): Boolean {
        val opened = when (item) {
            is Held.Link -> Keeper.open(getApplication(), item.url)
            is Held.File -> Keeper.view(getApplication(), item)
            is Held.Text, is Held.Folder -> false
        }
        if (!opened) say("No app here can open that.")
        return opened
    }

    /** Adds what was shared into the app. */
    fun onShared(items: List<Held>) {
        if (items.isEmpty()) return
        hands.add(items)
        thumbs.prepare(items)
        tidy()
    }

    /** A chosen folder has been looked through, unless it was thrown before that. Null when it cannot be read. */
    internal fun onLooked(before: Held.Folder, now: Held.Folder?) {
        val at = hand.indexOfFirst { it.key == before.key }
        if (at < 0) return
        if (now == null) {
            hands.change(at, null)
            return refuse("The phone could not read anything in ${before.name}.")
        }
        hands.change(at, now)
        thumbs.prepare(listOf(now))
    }

    /**
     * Lets go of the small pictures of what is gone for good. What was thrown
     * keeps its own until it has landed: it may not be sent yet, or come back.
     */
    private fun tidy(next: List<Held> = emptyList()) {
        if (next.isNotEmpty()) upNext = next
        val flying = computers.filter { it.isLinked }.flatMap { it.inFlight.values }
        thumbs.keep(hand + upNext + flying)
    }

    private var upNext: List<Held> = emptyList()

    /** What is on this phone's clipboard. Android tells the person that it was read. */
    fun clipboard(): Held? = ShareIntake.fromClipboard(getApplication()).firstOrNull()

    /** Everything that was caught is to outlive the app, until somebody has decided about it. */
    private fun noteCaught() {
        val all = hands.kept.map { it.noted() }
        if (!scribe.isShutdown) scribe.execute { book.write(all) }
    }

    /** It was put down, saved, or flung on. */
    private fun letGo(one: Caught) {
        val path = one.noted().path ?: return
        // Whoever was given it may read it later, and it may be on its way into
        // the phone's own files right now. It goes by itself after some days.
        if (!one.lent && !keeping && !scribe.isShutdown) scribe.execute { book.delete(path) }
    }

    // ---- aiming once at each computer --------------------------------------------------------------

    /**
     * Has somebody point at each computer in turn, so that the phone knows how
     * far it turns from one to the next. With only one there is nothing to know.
     */
    fun startAiming() {
        val all = pointable().sortedBy { it.name.lowercase() }.sortedByDescending { it === target }
        aimingDone = false
        aimingError = null
        taps.clear()
        if (all.size < 2) return
        aimingAll = all
        ringOn(all.first())
    }

    /** Draws the ring on [next], and takes it away where it was. */
    private fun ringOn(next: Computer?) {
        aimingAt?.link?.calibrate(null)
        aimingAt = next
        val ring = mainOf(next?.displays.orEmpty()) ?: return
        if (next?.markerShown == true) {
            next.link.aimOff()
            next.markerShown = false
        }
        next?.link?.calibrate(ring.id)
    }

    /** The person says: "I am pointing at the ring now." */
    fun aimingTap() {
        val on = aimingAt ?: return
        // Not where the phone points now: the tap has just knocked it. Where
        // it pointed in the moment before.
        val aim = sensors.aimBeforeTap() ?: return
        aimLog?.write('P', describe(aim), on.name)
        taps[on.id] = aim
        haptics.tick()
        aimingAll.firstOrNull { it.id !in taps }?.let { return ringOn(it) }

        val wrong = room.place(taps)
        if (wrong != null) {
            aimOver(wrong)
            return
        }
        knowWays(room.ways)
        store.dropCalibrations()
        aimingDone = true
        cancelAiming()
        // The phone is pointing at this one right now.
        pointedAt = on
        aimAt(on)
        haptics.caught()
        showAimUntilMs = SystemClock.uptimeMillis() + FlingConfig.SHOW_AIM_AFTER_AIMING_MS
        say("Aim set. Point at a computer to choose it.")
    }

    /** Over again from the first one, saying why. */
    private fun aimOver(why: String) {
        taps.clear()
        aimingError = why
        ringOn(aimingAll.first())
        haptics.refused()
    }

    fun cancelAiming() {
        if (aimingAt != null) ringOn(null)
        aimingAll = emptyList()
        aimingError = null
        taps.clear()
    }

    // ---- notices ------------------------------------------------------------------------------------

    /** How large throws have ended, for as long as nobody has read it. */
    private val ends = mutableStateListOf<SendEnd>()
    private var endsTold = 0

    /** The next of those to be read. */
    val end: SendEnd? get() = ends.firstOrNull()

    fun endRead(end: SendEnd) {
        ends.remove(end)
    }

    /** False if nothing large has just ended. */
    private fun tellEnd(): Boolean {
        val last = sends.last?.takeIf { it.number > endsTold } ?: return false
        endsTold = last.number
        ends += last
        return true
    }

    private val clearNotice = Runnable { notice = null }

    private fun say(text: String) {
        notice = text
        if (!foreground) saidAway = text
        main.removeCallbacks(clearNotice)
        main.postDelayed(clearNotice, 2800)
    }

    companion object {
        /** There is no computer to throw it at. */
        const val NOBODY = ""

        /** From a flick until what was thrown has left. */
        private const val HOLD_TARGET_MS = 700L

        /** So long after opening the app, the computer used last may still answer before another one is taken for it. */
        private const val LAST_ONE_MS = 5000L

        /**
         * The sensors stay on for so long after the app has left the screen.
         * Soon after that Android stops them by itself.
         */
        private const val SENSORS_REST_MS = 45_000L

        /** The wait before trying a computer again, times the failures so far. */
        private const val RETRY_MS = 1500L
        private const val RETRY_MAX_MS = 12_000L
    }
}

/** What there is to say about [kept] of [all] things having been written to this phone. [where] is what one of them says. */
internal fun keptWords(all: Int, kept: Int, where: String?): String = when {
    kept == 0 || where == null -> "Could not save it."
    kept < all -> "Saved $kept of $all"
    else -> where
}

/** The same item under a new key, for one that comes back after a failed throw. */
private fun Held.returned(): Held = when (this) {
    is Held.Text -> copy(key = Held.newKey())
    is Held.Link -> copy(key = Held.newKey())
    is Held.File -> copy(key = Held.newKey())
    is Held.Folder -> copy(key = Held.newKey())
}
