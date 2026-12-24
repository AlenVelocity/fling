package dev.fling.app.ui.home

import dev.fling.app.ui.line.LineScript
import dev.fling.app.ui.line.LineWorld
import dev.fling.app.ui.line.Grip
import dev.fling.app.ui.line.Look
import dev.fling.app.ui.line.Pose
import dev.fling.app.ui.line.Sheet
import dev.fling.app.ui.line.Spring
import dev.fling.app.ui.line.smooth
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/** Something that can stand in the pocket. Its [look] is [PRINT_W] by [PRINT_H]. */
class Print(
    val key: String,
    val look: Look,
    /** There is mostly writing on it, which is left out where another one covers half of it. */
    val wordy: Boolean = false,
    /** For a folder: how many things are in it. It stands a little higher, and weighs more. */
    val inside: Int = 0,
)

/** What there is to leaf through, in order. A print is only made of the few that stand there. [from] is for whoever made it. */
class Rack(val keys: List<String>, val from: Any? = null, private val make: (Int) -> Print) {
    private val places by lazy { HashMap<String, Int>().also { for (i in keys.indices.reversed()) it[keys[i]] = i } }
    val size get() = keys.size

    fun print(place: Int) = make(place)
    fun place(key: String?): Int = places[key] ?: -1
    fun around(place: Int) = if (size == 0) 0 else Math.floorMod(place, size)

    companion object {
        val Empty = Rack(emptyList()) { error("nothing in it") }
    }
}

/** A place on the screen that a print flies to or comes from: a tile of the library. dp. */
class Spot(val x: Float, val y: Float, val w: Float, val h: Float)

/** What the pocket has to say to the rest of the app. */
sealed interface News {
    /** Another one is in front, because somebody [leafed] on or for any other reason. Null when there is nothing. */
    data class Front(val key: String?, val place: Int, val leafed: Boolean = false) : News

    /** These go together now, in this order. */
    data class Chosen(val keys: List<String>) : News

    /** These have been thrown, this hard from 0 to 1. They stood in the rack that was made [from] this. */
    data class Thrown(val keys: List<String>, val strength: Float, val from: Any? = null) : News

    /** Somebody wants to throw, and [Pocket.reach] says that nobody would catch it. */
    data class Refused(val keys: List<String>) : News

    /** The lip is being pulled down. [far] says that letting go would get the clipboard. Null when it is over. */
    data class Pulling(val far: Boolean?) : News
    data object Pulled : News

    /** A print is in the hand: past this height it is thrown. Null when it is not any more. */
    data class Holding(val mark: Float?) : News

    /** The lip was dragged back to where it is at home. */
    data object Shut : News

    /** The prints are on their tiles. */
    data object Spread : News

    /** Something fell into the pocket. */
    data object Landed : News
}

/** How new prints come. */
enum class Entry { Rise, Fall }

/**
 * The pocket at home, and what one can do with it: leaf through the prints,
 * choose several, take hold of them and throw them, pull at the lip, and drag
 * it out of the way. Runs on the line's thread. Everything goes on from where it
 * is, whenever something is asked of it, and nothing has to be over first.
 */
class Pocket(private val say: (News) -> Unit) : LineScript {
    private lateinit var world: LineWorld
    var plan = Plan(390f, 844f)
        private set
    private var fitted = false

    /** Somebody is there to catch what is thrown. */
    var reach = false

    /** Tapping a print chooses it. What is in the hand goes together anyway. */
    var choosing = true

    /** Something large is on its way: what stands there is that, and stays. */
    var locked = false

    private enum class At { Home, Up, Down }

    private var at = At.Home
    private var rack = Rack.Empty
    private var place = 0
    private val chosen = ArrayList<String>()

    /** So many from the first one on are one lot, and go together. The others go one by one. */
    private var together = 0

    private val level = Spring(0f, 310f, 26f)
    private val load = Spring(0f, 310f, 26f)

    /** How far the prints are leafed, from one place to the next. */
    private val leaf = Spring(0f, 372f, 32f)
    private val press = Spring(0f, 380f, 33f)

    /** What a throw does to the others. */
    private val wind = Spring(0f, 345f, 19f)

    /** How much deeper all of them stand, right after a page has closed. */
    private val under = Spring(0f, 345f, 28f)
    private var nudged = -1f

    private enum class Does { Stands, Falls, Sinks, Flies, Spreads, Gathers }

    private inner class Piece(var print: Print, val sheet: Sheet) {
        var does = Does.Stands

        /** Its place beside the front one, which is 0. */
        var slot = 0

        /** How far below its place it still is, and how far it is lifted out of it. */
        val rise = Spring(0f, 364f, 29f)
        val lift = Spring(0f, 380f, 33f)

        /** How far it is from its place for any other reason. All of that goes away by itself. */
        val dx = Spring(0f, 420f, 30f)
        val dy = Spring(0f, 420f, 30f)
        val turn = Spring(0f, 420f, 30f)
        val off = listOf(dx, dy, turn)

        /** It is to go on from where it is, whatever its place is now. */
        var stay = false

        /** It was only made for a throw, and is behind the front of the pocket until then. */
        var hidden = false

        /** It has said that it is where it was to go. */
        var told = false

        /** Seconds since it began to do what it does, or until it does, when below 0. */
        var t = 0f
        var from = Pose()
        var spot: Spot? = null

        // Its throw.
        var speed = 0f
        var slant = 0f
        var spin = 0f

        fun now(what: Does, wait: Float = 0f) {
            does = what
            t = -wait
            from.set(sheet.pose)
        }
    }

    private val pieces = ArrayList<Piece>()

    /** Until the next ones come after a throw. */
    private var refill = 0f

    /** Until what has just come by itself has been seen. Before that it is not thrown. */
    private var fresh = 0f

    /** What came while a print was in the hand waits until it is put back. */
    private var later: (() -> Unit)? = null

    // The finger.
    private enum class Way { None, Side, Throw, Pull, Lip }

    private var held = false
    private var way = Way.None
    private var piece: Piece? = null
    private var x0 = 0f
    private var y0 = 0f
    private var fx = 0f
    private var fy = 0f

    /** Where it was when it was clear what it wants, so that nothing jumps by the way it took until then. */
    private var bx = 0f
    private var by = 0f
    private var began = 0f
    private var leafed = 0f
    private var lipFrom = 0f

    /** Something else than the finger here moves the lip: see [drag]. */
    private var dragging = false
    private var far: Boolean? = null
    private var time = 0f

    override val busy: Boolean
        get() = held || hasty || nudged >= 0 || pieces.any { it.does != Does.Stands || !it.calm } ||
            !(level.still && load.still && leaf.still && press.still && wind.still && under.still)

    private val Piece.calm get() = rise.still && lift.still && dx.still && dy.still && turn.still

    override fun start(world: LineWorld) {
        this.world = world
    }

    // ---- what the app asks for --------------------------------------------------------

    fun fit(to: Plan) {
        val first = !fitted
        if (plan == to && !first) return
        fitted = true
        plan = to
        level.to = rest(at)
        level.jump(level.to)
        world.mouth.y = to.up - 6
        for (p in pieces) p.sheet.wake()
        if (first) lay()
    }

    private fun rest(at: At) = when (at) {
        At.Home -> plan.home
        At.Up -> plan.up
        At.Down -> plan.down
    }

    /**
     * These are to stand in the pocket, with [front] in front, or whatever
     * is there now. The ones that go sink, and the ones that come rise, or the
     * front one falls in from above.
     */
    fun show(next: Rack, front: String? = null, entry: Entry = Entry.Rise, lot: Int = 0) {
        // Also when it is not clear yet what the finger wants: it is on something that somebody has chosen to touch.
        if (held && (way == Way.Throw || way == Way.None && piece != null)) {
            later = { show(next, front, entry, lot) }
            return
        }
        val was = rack.keys.getOrNull(place)
        val went = lot()
        rack = next
        together = min(lot, next.size)
        val to = next.place(front ?: was)
        place = if (to >= 0) to else min(place, max(0, next.size - 1))
        // What goes together was chosen elsewhere. Something chosen here before that has nothing to do with it.
        if (chosen.retainAll { together == 0 && next.place(it) >= 0 }) say(News.Chosen(chosen.toList()))
        val now = next.keys.getOrNull(place)
        if (now != was) {
            leaf.jump(0f)
            if (was != null) fresh = SEEN
        }
        // The same is in front, and more would go along with it than a moment ago.
        if (went.isNotEmpty() && !went.containsAll(lot())) fresh = SEEN
        // After a throw they come by themselves, a moment later.
        if (refill > 0) {
            if (entry == Entry.Fall) refill = 0f else return
        }
        say(News.Front(now, place))
        sync(entry)
    }

    /** A page is on the front of the pocket. */
    fun raise() {
        val was = at
        go(At.Up)
        if (was == At.Down) sync(Entry.Rise)
    }

    /** Back home, from wherever it is. */
    fun home() {
        val was = at
        go(At.Home)
        if (was == At.Up && level.x < plan.up + 60) {
            under.x = 72f
            under.v = -1100f
            under.to = 0f
        }
        if (was == At.Down) sync(Entry.Rise)
    }

    /** The library opens. The prints that have a tile fly there, and the others go under. */
    fun spread(spots: Map<String, Spot>) {
        go(At.Down)
        for (p in pieces.toList()) {
            if (p.does == Does.Flies) continue
            val spot = spots[p.print.key]?.takeIf { p.does == Does.Stands && abs(p.slot) < 2 }
            p.spot = spot
            p.now(if (spot != null) Does.Spreads else Does.Sinks)
        }
        if (pieces.none { it.does == Does.Spreads }) world.after(1) { say(News.Spread) }
    }

    /** These are likely to be taken there, so their pictures had better be ready. */
    fun expect(prints: List<Print>) {
        if (at == At.Down) world.soon = prints.map { it.look }
    }

    /** Back from the library with what was taken there. What had a tile comes from it. */
    fun gather(next: Rack, front: String?, spots: Map<String, Spot>, lot: Int) {
        go(At.Home)
        for (p in pieces) if (p.does == Does.Spreads) p.sheet.gone = true
        pieces.removeAll { it.sheet.gone }
        chosen.clear()
        say(News.Chosen(emptyList()))
        show(next, front, Entry.Rise, lot)
        for (p in pieces) {
            val spot = spots[p.print.key] ?: continue
            tile(p, spot, p.sheet.pose, p.sheet)
            p.sheet.lay()
            // Two frames later, by when the tile itself has made room.
            p.now(Does.Gathers, .034f)
            p.spot = spot
        }
    }

    /** Throws what a flick would throw. [strength] is 0 to 1, or below that for the button. */
    fun throwUp(strength: Float = -1f, slant: Float = 0f): Boolean {
        if (locked || hasty || at != At.Home) return false
        val lot = lot()
        if (lot.isEmpty()) return false
        if (!reach) {
            say(News.Refused(lot))
            return false
        }
        launch(lot, if (strength < 0) 2150f else 950 + strength.coerceIn(0f, 1f) * 3150, slant, 0f)
        return true
    }

    fun turn(by: Int) = shift(by)

    fun choose(key: String) {
        if (!chosen.remove(key)) chosen += key
        say(News.Chosen(chosen.toList()))
    }

    fun clear() {
        chosen.clear()
        say(News.Chosen(emptyList()))
    }

    /** The front one shows once that it can be taken out. */
    fun nudge() {
        if (!world.flat && at == At.Home && !held && refill <= 0 && nudged < 0) nudged = 0f
    }

    /** The lip answers something that was found on the computer. */
    fun twitch() {
        if (!world.flat) world.lip.hit(plan.width / 2, 90f, 210f)
    }

    /** A page that is scrolled as far as it goes takes the lip along. */
    fun drag(by: Float) {
        if (at != At.Up) return
        dragging = true
        level.x = (level.x + by).coerceIn(plan.up, plan.down)
        level.v = 0f
    }

    fun drop(speed: Float) {
        if (dragging && at == At.Up) release(level.x - plan.up, speed)
        dragging = false
    }

    private fun go(to: At) {
        at = to
        level.to = rest(to)
        nudged = -1f
        if (to != At.Home && held && way != Way.Lip) let()
    }

    // ---- who stands where --------------------------------------------------------------

    /** What goes with the next throw. */
    private fun lot(): List<String> = when {
        chosen.isNotEmpty() -> chosen.toList()
        place < together -> rack.keys.take(together)
        else -> listOfNotNull(rack.keys.getOrNull(place))
    }

    /** What would go has not stood in front yet, or only just. */
    private val hasty get() = refill > 0 || fresh > 0

    /** The ones to be seen: each once, with its place beside the front one. */
    private fun seats(): List<Pair<Int, Int>> {
        val n = rack.size
        if (n == 0) return emptyList()
        if (n == 1) return listOf(0 to 0)
        if (n == 2) return listOf(0 to place, (if (place == 0) 1 else -1) to 1 - place)
        val out = if (n <= 4) 1 else 2
        return (-out..out).map { it to rack.around(place + it) }
    }

    /** Has the right ones stand there. What goes sinks, and what comes rises behind the lip. */
    private fun sync(entry: Entry, leafed: Boolean = false) {
        val seats = if (at == At.Down) emptyList() else seats()
        val soon = ArrayList<Look>()
        if (rack.size > 4) for (j in listOf(3, -3, 4)) soon += rack.print(rack.around(place + j)).look
        world.soon = soon
        val wanted = seats.associate { (slot, i) -> rack.keys[i] to slot }
        var sank = false
        for (p in pieces) {
            if (p.does == Does.Flies || p.does == Does.Spreads || p.print.key in wanted) continue
            if (p.does != Does.Sinks) {
                sank = sank || abs(p.slot - leaf.x) < 1.6f
                p.now(Does.Sinks)
            }
        }
        for ((slot, i) in seats) {
            val key = rack.keys[i]
            val there = pieces.firstOrNull { it.print.key == key }
            if (there?.does == Does.Flies && entry == Entry.Fall) {
                // Nobody has caught it. It turns round where it is.
                there.slot = slot
                there.now(Does.Falls)
                continue
            }
            // It comes when it is through with that: see step.
            if (there != null && (there.does == Does.Flies || there.does == Does.Spreads)) continue
            if (there != null) {
                val print = rack.print(i)
                if (print.look !== there.print.look) there.sheet.look = print.look
                there.print = print
                if (there.does == Does.Sinks) there.does = Does.Stands
                there.hidden = false
                // Leafing moves them by itself. Anything else would have them jump.
                if (!leafed) there.stay = true
                there.slot = slot
                continue
            }
            val p = Piece(rack.print(i), world.add(rack.print(i).look, stance(slot, 0f)))
            p.slot = slot
            pieces += p
            if (entry == Entry.Fall && slot == 0) fall(p) else rise(p, if (sank) .13f else 0f)
        }
    }

    private fun rise(p: Piece, wait: Float) {
        p.does = Does.Stands
        p.t = -wait
        // Under the front, wherever that is just now.
        p.rise.x = if (at == At.Up && level.x < plan.home) 0f else max(plan.tall + 20, level.x - plan.home + plan.tall + 20)
        p.rise.v = -400f
        p.rise.to = 0f
        if (world.flat) p.rise.jump(0f)
        seat(p)
        p.sheet.lay()
    }

    private fun fall(p: Piece) {
        if (world.flat) return
        p.sheet.pose.set(stance(0, 0f))
        p.sheet.pose.y = -plan.tall - 40
        p.sheet.pose.lean = .07f
        p.sheet.lay()
        p.slot = 0
        p.stay = false
        for (s in listOf(p.dx, p.dy, p.turn, p.rise)) s.jump(0f)
        p.now(Does.Falls)
    }

    /** Lets everybody stand at once where they are to be, for the very first time. */
    private fun lay() {
        for (p in pieces) {
            p.rise.jump(0f)
            seat(p)
            p.sheet.lay()
        }
    }

    private fun shift(by: Int) {
        val n = rack.size
        if (n < 2 || by == 0 || locked) return
        // Of two there is only one to go to.
        if (n == 2 && place + by !in 0..1) return
        place = rack.around(place + by)
        leaf.x -= by
        leaf.to = 0f
        val seats = seats().associate { (slot, i) -> rack.keys[i] to slot }
        for (p in pieces) {
            if (p.does != Does.Stands) continue
            val slot = seats[p.print.key] ?: continue
            if (slot == p.slot - by) continue
            // Of a few, the one that goes out on one side comes in on the other.
            val side = sign(slot - leaf.x)
            val there = stance(slot, 0f).x
            p.dx.jump(max(0f, (plan.width / 2 + plan.print * .62f) - (there - plan.width / 2) * side) * side)
            p.dx.to = 0f
        }
        sync(Entry.Rise, leafed = true)
        say(News.Front(rack.keys[place], place, leafed = true))
    }

    // ---- the finger -------------------------------------------------------------------

    override fun down(world: LineWorld, x: Float, y: Float) {
        held = true
        way = Way.None
        x0 = x
        y0 = y
        fx = x
        fy = y
        began = time
        far = null
        nudged = -1f
        piece = null
        if (at != At.Home || locked) return
        if (y < world.lip.at(x)) {
            piece = pieces.filter { it.does == Does.Stands && abs(it.slot) < 2 && it.sheet.covers(x, y) }.maxByOrNull { it.sheet.rank }
            if (piece != null) world.lip.tug(x, -7f)
        }
        leafed = leaf.x
    }

    override fun move(world: LineWorld, x: Float, y: Float) {
        if (!held) return
        fx = x
        fy = y
        val dx = x - x0
        val dy = y - y0
        if (way == Way.None) {
            if (hypot(dx, dy) < SLOP) return
            way = decide(dx, dy)
            bx = x
            by = y
            if (way == Way.Throw) take()
            if (way == Way.Lip) lipFrom = level.x
            world.lip.letGo()
        }
        when (way) {
            Way.Side -> {
                var to = leafed - (x - bx) / plan.apart
                if (rack.size == 2) to = to.coerceIn(-place - .12f, 1 - place + .12f)
                leaf.jump(to.coerceIn(-1f, 1f))
                leaf.to = leaf.x
            }
            Way.Throw -> world.lip.tug(x, ((y - by) * .16f).coerceIn(-24f, 10f))
            Way.Pull -> {
                val pulled = max(0f, dy)
                // It gives way less and less.
                level.x = plan.home + 150 * (1 - exp(-pulled * .57f / 150))
                level.v = 0f
                world.lip.tug(x, min(13f, pulled * .1f))
                val now = pulled > PULL
                if (now != far) {
                    far = now
                    say(News.Pulling(now))
                }
            }
            Way.Lip -> {
                level.x = (lipFrom + y - by).coerceIn(plan.up - 12, plan.down + 20)
                level.v = 0f
            }
            Way.None -> {}
        }
    }

    private fun decide(dx: Float, dy: Float): Way = when (at) {
        At.Up -> Way.Lip
        At.Down -> if (y0 > level.x - 29) Way.Lip else Way.None.also { held = false }
        At.Home -> when {
            abs(dx) > abs(dy) -> if (rack.size > 1 && !locked) Way.Side else Way.None.also { held = false }
            dy > 0 -> if (locked) Way.None.also { held = false } else Way.Pull
            else -> if (lot().isNotEmpty() && !locked && !hasty) Way.Throw else Way.None.also { held = false }
        }
    }

    override fun up(world: LineWorld, x: Float, y: Float, vx: Float, vy: Float, cancelled: Boolean) {
        if (!held) return let()
        val went = way
        val on = piece
        val dx = x - x0
        val dy = y - y0
        val tapped = went == Way.None && !cancelled && time - began < TAP
        when (went) {
            Way.Throw -> {
                val lot = lot()
                if (!cancelled && (dy <= -THROW || dy < -SLOP && vy < -FAST)) {
                    if (reach) {
                        launch(lot, (-vy).coerceIn(950f, 4100f), (vx / max(950f, -vy)).coerceIn(-.7f, .7f), (x0 - plan.width / 2) / plan.width * 1.4f)
                        return
                    }
                    say(News.Refused(lot))
                }
                putBack(vx, vy)
            }
            Way.Pull -> {
                level.v = if (cancelled) 0f else vy * .4f
                say(News.Pulling(null))
                if (!cancelled && dy > PULL) say(News.Pulled)
            }
            Way.Lip -> {
                if (cancelled) level.to = rest(at) else release(level.x - lipFrom, vy)
            }
            Way.Side -> {
                leaf.to = 0f
                leaf.v = -vx / plan.apart
                if (!cancelled && (abs(x - bx) > LEAF || abs(vx) > FLICK && sign(vx) == sign(dx))) shift(-sign(dx).roundToInt())
            }
            Way.None -> {}
        }
        let()
        if (tapped && on != null && at == At.Home) {
            if (on.slot != 0) shift(on.slot) else if (choosing) choose(on.print.key)
        }
    }

    /** The lip was let go of, [moved] from where it was and with [speed]. */
    private fun release(moved: Float, speed: Float) {
        val away = if (at == At.Down) -1 else 1
        // Who pushes it back has thought better of it, however far it was.
        if (moved * away > LIP && speed * away > -LIP_FAST || speed * away > LIP_FAST) {
            level.v = speed
            if (at == At.Up) home()
            say(News.Shut)
        } else {
            level.to = rest(at)
            // Back there it goes as fast as the finger was, but with little way left not so fast that it runs into what is behind.
            level.v = away * max(speed * away, -RUN * max(0f, (level.x - level.to) * away))
        }
    }

    /** The finger has nothing any more. */
    private fun let() {
        held = false
        way = Way.None
        piece = null
        world.lip.letGo()
        later?.let {
            later = null
            it()
        }
    }

    /** Takes hold of what goes together, also of what is not in view. */
    private fun take() {
        val lot = lot()
        say(News.Holding(y0 - THROW))
        for (key in lot.take(MOST)) {
            if (pieces.any { it.print.key == key }) continue
            val i = rack.place(key)
            if (i < 0) continue
            pieces += hidden(rack.print(i))
        }
        if (piece == null) piece = pieces.firstOrNull { it.does == Does.Stands && it.slot == 0 }
    }

    private fun hidden(print: Print): Piece {
        val at = stance(0, 0f)
        at.y = plan.home + 40
        return Piece(print, world.add(print.look, at)).also { it.hidden = true }
    }

    private fun putBack(vx: Float, vy: Float) {
        say(News.Holding(null))
        for (p in pieces) if (p.does == Does.Stands) {
            p.stay = true
            if (p.sheet.grip == Grip.Top) {
                p.dx.v = vx * .5f
                p.dy.v = vy * .5f
            }
        }
        for (p in pieces) if (p.hidden) p.now(Does.Sinks)
    }

    // ---- throwing --------------------------------------------------------------------

    private fun launch(lot: List<String>, speed: Float, slant: Float, spin: Float) {
        say(News.Holding(null))
        // What waited until the finger was off comes now, and is not what was thrown.
        val seen = rack.from
        let()
        val power = ((speed - 850) / 3000).coerceIn(0f, 1f)
        if (world.flat) {
            for (p in pieces) p.sheet.gone = true
            pieces.clear()
        } else {
            for ((i, key) in lot.take(MOST).withIndex()) {
                var p = pieces.firstOrNull { it.print.key == key && it.does != Does.Spreads }
                if (p == null) {
                    val from = rack.place(key)
                    if (from < 0) continue
                    p = hidden(rack.print(from)).also { pieces += it }
                }
                p.now(Does.Flies, i * .043f)
                p.hidden = false
                p.speed = speed
                p.slant = slant
                p.spin = (spin + slant * .55f).coerceIn(-.86f, .86f)
                p.sheet.rank = 420f - i
            }
            for (p in pieces) if (p.does == Does.Stands || p.does == Does.Falls) p.now(Does.Sinks)
            world.lip.hit(world.width / 2, plan.print / 2, -(345 + power * 580))
            wind.v = 400 + power * 650
            world.gust(world.width / 2, plan.home - plan.tall / 2, slant * speed * .3f, -speed * .3f, 220f, .3f)
        }
        leaf.jump(0f)
        press.to = 0f
        // The next one that did not go with them.
        val gone = lot.toHashSet()
        val n = rack.size
        val next = (1..n).map { rack.around(place + it) }.firstOrNull { rack.keys[it] !in gone }
        chosen.clear()
        say(News.Chosen(emptyList()))
        place = next ?: 0
        refill = if (world.flat) .001f else .13f
        say(News.Thrown(lot, power, seen))
    }

    // ---- every slice -------------------------------------------------------------------

    override fun step(world: LineWorld, dt: Float) {
        time += dt
        val flat = world.flat
        fun run(s: Spring, near: Float): Float {
            if (flat) s.jump(s.to) else s.step(dt)
            s.settle(near)
            return s.x
        }
        val holds = held && at == At.Home && (way == Way.None && piece != null || way == Way.Throw)
        press.to = if (holds) 1f else 0f
        run(press, .002f)
        run(wind, .2f)
        run(under, .1f)
        if (way != Way.Side) run(leaf, .0006f)
        if (!dragging && way != Way.Pull && way != Way.Lip) run(level, .04f)
        load.to = if (at != At.Home) 0f else weight()
        run(load, .04f)
        world.lip.level = level.x + load.x
        world.lip.load = load.x
        world.lip.bend = plan.bend(level.x) + load.x
        if (nudged >= 0) {
            nudged += dt / .42f
            if (nudged >= 1) nudged = -1f
        }

        val flying = pieces.any { it.does == Does.Flies || it.does == Does.Falls }
        world.mouth.open.to = if (at != At.Down && (flying || held && way == Way.Throw)) 1f else 0f
        world.mouth.y = plan.up - 6

        fresh -= dt
        if (refill > 0) {
            refill -= dt
            if (refill <= 0) {
                fresh = SEEN
                say(News.Front(rack.keys.getOrNull(place), place))
                sync(Entry.Rise)
            }
        }
        var again = false
        for (p in pieces) {
            p.t += dt
            when (p.does) {
                Does.Stands -> stand(p, dt, holds)
                Does.Falls -> falls(p)
                Does.Sinks -> sinks(p)
                Does.Flies -> if (flies(p)) again = true
                Does.Spreads -> spreads(p)
                Does.Gathers -> gathers(p)
            }
        }
        pieces.removeAll { it.sheet.gone }
        // What has flown off may still be one of those that are to be seen.
        if (again && refill <= 0) sync(Entry.Rise)
    }

    /** What pulls the lip down: the ones that go together, or a folder. */
    private fun weight(): Float {
        val inside = pieces.firstOrNull { it.does == Does.Stands && it.slot == 0 }?.print?.inside ?: 0
        return if (inside > 0) min(30f, 12 + 4 * sqrt(inside.toFloat())) else min(15f, 3f * many())
    }

    /** Where the one [slot] places beside the front one is, with nothing going on, leafed by [leafed]. */
    private fun stance(slot: Int, leafed: Float): Pose = Pose().also { stance(it, slot, leafed, false) }

    private fun stance(to: Pose, slot: Int, leafed: Float, high: Boolean) {
        val fw = plan.print
        val j = slot - leafed
        val a = abs(j)
        val v = min(a, 1f)
        val k = sign(j)
        // Two that change places make room for each other, so that neither jumps in front of the other.
        val apart = (1 - smooth(.02f, .48f, abs(a - .5f))) * max(0f, (fw - plan.apart) / 2 + 10)
        to.x = plan.width / 2 + j * plan.apart + k * apart + (if (a > 1) k * (a - 1) * (if (plan.wide) 98 else 38) else 0f)
        to.y = plan.home - fw * 1.01f + v * 86 * plan.scale.coerceAtMost(1f) - if (high) min(27f, fw * .09f) else 0f
        to.y = max(to.y, plan.home + sunk())
        to.lean = k * v * .148f
        to.bow = 0f
        to.z = 0f
        to.kx = plan.scale
        to.ky = plan.scale
    }

    /** How far over the lip at home a print may begin at most. Its foot is never to be seen, however far the lip hangs. */
    private fun sunk() = load.x + FOOT - plan.tall

    private fun seat(p: Piece) {
        val to = p.sheet.pose
        stance(to, p.slot, leaf.x, p.print.inside > 0)
        to.y += p.rise.x
    }

    private fun stand(p: Piece, dt: Float, holds: Boolean) {
        val s = p.sheet
        val pose = s.pose
        val wasX = pose.x
        val wasY = pose.y
        val wasLean = pose.lean
        if (p.stay) p.rise.jump(0f)
        if (p.t >= 0) p.rise.step(dt)
        p.rise.settle(.05f)
        val picked = chosen.indexOf(p.print.key)
        p.lift.to = if (picked >= 0) 14f else 0f
        p.lift.step(dt)
        p.lift.settle(.05f)
        if (world.flat) {
            p.rise.jump(p.rise.to)
            p.lift.jump(p.lift.to)
        }
        val a = abs(p.slot - leaf.x)
        val k = sign(p.slot - leaf.x)
        val many = if (chosen.isNotEmpty()) chosen.indexOf(p.print.key) else if (many() > 0) rack.place(p.print.key).takeIf { it < together } ?: -1 else -1
        val member = many >= 0
        val lifted = holds && (member || way == Way.None && p === piece || way == Way.Throw && !member && many() == 0 && p === piece)

        if (p.hidden) {
            stance(pose, 0, 0f, false)
            pose.y = plan.home + 40
        } else {
            seat(p)
            pose.y -= min(p.lift.x, max(0f, pose.y - plan.home - sunk()))
        }
        // Pulled down with the lip, but not as far.
        pose.y += (level.x - plan.home).coerceIn(0f, 150f).let { if (at == At.Home) it * .52f else 0f }
        pose.y += under.x
        if (p.slot == 0 && nudged >= 0) pose.y -= 29 * sin(Math.PI.toFloat() * nudged).pow(3)
        val finger = press.x
        if (!lifted) {
            pose.x += k * min(a, 1f) * (finger * 18 + wind.x * .35f)
            pose.lean += k * min(a, 1f) * wind.x * .003f
            pose.y += min(a, 1f) * wind.x * .39f
        }

        if (p.stay) {
            p.stay = false
            p.dx.x = wasX - pose.x
            p.dy.x = wasY - pose.y
            p.turn.x = wasLean - pose.lean
        }
        for (it in p.off) {
            if (world.flat) it.jump(it.to) else it.step(dt)
            it.settle(if (it === p.turn) .0005f else .05f)
        }
        pose.x += p.dx.x
        pose.y += p.dy.x
        pose.lean += p.turn.x

        if (lifted) {
            val tx = if (way == Way.Throw) fx - bx else 0f
            val ty = if (way == Way.Throw) fy - by else 0f
            if (member && many() > 1) {
                // They come together in the middle, one behind the other.
                val by = ((-ty + finger * 12) / 70).coerceIn(0f, 1f)
                val i = min(many, 5)
                pose.x += (plan.width / 2 + i * 10 - pose.x) * by
                pose.y += (plan.home - plan.print * 1.01f - 14 + i * 10 - pose.y) * by
                pose.lean += (i * .075f - pose.lean) * by
            }
            pose.x += tx
            pose.y += if (ty > 0) ty * .3f else ty
            pose.y -= finger * 10
            pose.lean += (tx * .002f + (x0 - plan.width / 2) * .00083f).coerceIn(-.27f, .27f) * finger
            pose.bow = finger * 6 + (-ty * .09f).coerceIn(0f, 14f)
            pose.z = finger * (12 + (-ty * .2f).coerceIn(0f, 30f))
        }
        s.grip = if (lifted) Grip.Top else Grip.Foot
        s.over = lifted || a < .5f
        s.rank = if (lifted) 210f - max(0, many) else 100 - a
        s.hush = if (p.print.wordy && !lifted) smooth(.35f, .75f, a) else 0f
        if (picked >= 0) s.number = picked + 1
        s.badge.to = if (picked >= 0) 1f else 0f
        s.shadow = if (p.hidden) 0f else 1f
    }

    /** How many go together, when it is more than one. */
    private fun many() = if (chosen.isNotEmpty()) chosen.size else if (together > 1 && place < together) together else 0

    private fun falls(p: Piece) {
        val pose = p.sheet.pose
        val y = p.from.y + 500 * p.t + 1650 * p.t * p.t
        stance(pose, 0, leaf.x, p.print.inside > 0)
        val on = ((y - p.from.y) / (pose.y - p.from.y).coerceAtLeast(1f)).coerceIn(0f, 1f)
        pose.x = p.from.x + (pose.x - p.from.x) * on
        pose.bow = p.from.bow * (1 - on)
        p.sheet.rank = 110f
        p.sheet.over = true
        p.sheet.grip = Grip.Foot
        if (y < pose.y) {
            pose.lean = p.from.lean * (1 - on)
            pose.y = y
            return
        }
        // Into the pocket a little too far, and up again.
        p.does = Does.Stands
        p.rise.jump(0f)
        p.rise.v = 620f
        world.lip.hit(pose.x, plan.print / 2, 760f)
        say(News.Landed)
    }

    private fun sinks(p: Piece) {
        val u = part(p, .146f)
        val far = max(plan.tall + 60, world.height - p.from.y + 20)
        p.sheet.pose.y = p.from.y + u * u * far
        p.sheet.pose.x += sign(p.slot.toFloat()) * wind.x * .02f
        p.sheet.badge.to = 0f
        if (u >= 1) p.sheet.gone = true
    }

    /** True when it has flown off. */
    private fun flies(p: Piece): Boolean {
        val s = p.sheet
        val pose = s.pose
        val t = p.t
        s.grip = Grip.Top
        s.over = true
        s.hush = 0f
        s.badge.to = 0f
        if (t < 0) return false
        val way = p.speed * t + 1700 * t * t
        pose.x = p.from.x + p.slant * way * .54f
        pose.y = p.from.y - way
        pose.lean = (p.from.lean + p.spin * (1 - exp(-6 * t)) + .045f * sin(25 * t)).coerceIn(-.54f, .54f)
        val power = ((p.speed - 850) / 3000).coerceIn(0f, 1f)
        pose.bow = p.from.bow + (7 + 18 * power - p.from.bow) * min(1f, t / .05f)
        // It flies away from whoever threw it.
        pose.z = p.from.z * exp(-6 * t)
        if (pose.y + plan.tall + 42 > plan.up) return false
        s.gone = true
        return true
    }

    private fun spreads(p: Piece) {
        val spot = p.spot ?: return
        val u = part(p, SPREAD)
        blend(p, spot, 1 - (1 - u).pow(3.7f))
        if (u >= 1 && !p.told) {
            p.told = true
            say(News.Spread)
        }
        // It lies under its tile until that shows the same.
        if (p.t > SPREAD + .25f) p.sheet.gone = true
    }

    private fun gathers(p: Piece) {
        val spot = p.spot ?: return
        if (p.t < 0) return
        val u = part(p, SPREAD)
        stance(p.from, p.slot, leaf.x, p.print.inside > 0)
        blend(p, spot, (1 - u).pow(3.7f))
        if (u < 1) return
        p.does = Does.Stands
        p.rise.jump(0f)
        p.sheet.round = 0f
    }

    /** How much of what takes it so many [seconds] is over. */
    private fun part(p: Piece, seconds: Float) = if (world.flat) 1f else (p.t / seconds).coerceIn(0f, 1f)

    /** Where it is [f] of the way from [Piece.from] to its tile. */
    private fun blend(p: Piece, spot: Spot, f: Float) {
        val s = p.sheet
        val pose = s.pose
        val to = Pose()
        tile(p, spot, to, null)
        fun mix(a: Float, b: Float) = a + (b - a) * f
        pose.x = mix(p.from.x, to.x)
        pose.y = mix(p.from.y, to.y)
        pose.lean = mix(p.from.lean, 0f)
        pose.kx = mix(p.from.kx, to.kx)
        pose.ky = mix(p.from.ky, to.ky)
        pose.bow = 0f
        pose.z = 0f
        val crop = cropOf(spot)
        s.crop[0] = mix(0f, crop[0])
        s.crop[1] = mix(0f, crop[1])
        s.crop[2] = mix(1f, crop[2])
        s.crop[3] = mix(1f, crop[3])
        s.round = ROUND * f
        s.shadow = 1 - f
        s.grip = Grip.Foot
        // Its tile has the same words, but smaller and elsewhere. So they go on the way.
        s.hush = if (p.print.wordy) smooth(.35f, .85f, f) else 0f
        s.over = p.slot == 0
        s.rank = 100f - abs(p.slot)
        s.badge.to = 0f
    }

    /** Puts [to] so that what is to be seen of the print covers its tile. */
    private fun tile(p: Piece, spot: Spot, to: Pose, sheet: Sheet?) {
        val crop = cropOf(spot)
        to.kx = spot.w / (crop[2] * PRINT_W)
        to.ky = spot.h / (crop[3] * PRINT_H)
        to.x = spot.x + spot.w / 2 + (.5f - crop[0] - crop[2] / 2) * PRINT_W * to.kx
        to.y = spot.y - crop[1] * PRINT_H * to.ky
        to.lean = 0f
        to.bow = 0f
        to.z = 0f
        if (sheet != null) {
            crop.copyInto(sheet.crop)
            sheet.round = ROUND
            sheet.shadow = 0f
        }
    }

    /** The part of a print that has the shape of its tile: the picture without its white border. */
    private fun cropOf(spot: Spot): FloatArray {
        val shape = spot.w / spot.h
        var w = 250f
        var h = 265f
        if (w / h > shape) w = h * shape else h = w / shape
        return floatArrayOf((PRINT_W - w) / 2 / PRINT_W, (9 + (265 - h) / 2) / PRINT_H, w / PRINT_W, h / PRINT_H)
    }

    companion object {
        /** dp a finger moves before it is clear what it wants. */
        const val SLOP = 6f

        /** So far up, or so fast, and it is thrown. */
        const val THROW = 180f
        const val FAST = 620f

        /** So far down, and the clipboard comes. */
        const val PULL = 86f

        /** So far to the side, or so fast, and the next one comes. */
        const val LEAF = 57f
        const val FLICK = 540f

        /** So far, or so fast, and the lip does not go back. */
        const val LIP = 46f
        const val LIP_FAST = 480f

        /** The most speed the lip is let go with, for each dp of its way. */
        const val RUN = 14f

        /** Longer than this is not a tap. */
        const val TAP = .37f

        /** Seconds something has to stand in front before it can be thrown, when nobody has leafed to it. */
        const val SEEN = .22f

        /** More than this many are not seen to fly. */
        const val MOST = 7

        /** So much of a print at least is behind the lip. */
        const val FOOT = 4f

        /** Seconds from the pocket to the tiles of the library, and how round those are. */
        const val SPREAD = .358f
        const val ROUND = 6f
    }
}
