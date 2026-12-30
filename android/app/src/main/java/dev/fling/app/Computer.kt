package dev.fling.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.fling.app.motion.DeskPoint
import dev.fling.app.motion.mainOf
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
 * Fling. It holds that computer's connection and its screens. Which way it is
 * from here is in motion/Room.kt.
 *
 * The phone keeps one of these for every computer it finds, all connected
 * at the same time. That is what lets something pulled from one computer be
 * thrown at another: the card never leaves the hand in between.
 *
 * Everything here runs on the main thread. The values the screen draws
 * from ([state], [displays], [name]) redraw it when they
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

    /** With motion off: the spot tapped on the map. */
    var chosenSpot: DeskPoint? by mutableStateOf(null)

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

    // ---- where things land -------------------------------------------------------

    /** The middle of its main monitor. */
    val middle: DeskPoint? get() = mainOf(displays)?.let { DeskPoint(it.centerX, it.centerY) }

    /** Where things land with motion off: the spot tapped, or else the middle. */
    val spot: DeskPoint? get() = chosenSpot ?: middle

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
