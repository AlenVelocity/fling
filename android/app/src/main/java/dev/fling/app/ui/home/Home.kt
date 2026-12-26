package dev.fling.app.ui.home

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.core.content.edit
import dev.fling.app.Computer
import dev.fling.app.FlingViewModel
import dev.fling.app.Held
import dev.fling.app.Screen
import dev.fling.app.Standing
import dev.fling.app.library.FolderSource
import dev.fling.app.library.Item
import dev.fling.app.library.PhonePlaces
import dev.fling.app.library.Recent
import dev.fling.app.library.Room
import dev.fling.app.library.Side
import dev.fling.app.library.Tab
import dev.fling.app.library.albumKey
import dev.fling.app.library.asItem
import dev.fling.app.library.folderKey
import dev.fling.app.library.recent
import dev.fling.app.motion.Angles
import dev.fling.app.Sending
import dev.fling.app.sending
import dev.fling.app.stopSending
import dev.fling.app.ui.browse.LibraryState
import dev.fling.app.ui.line.Line
import dev.fling.app.ui.page.Page
import dev.fling.app.whyNot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What stands in the pocket, and why. */
private class Stock(
    val why: Why,
    val things: List<Thing>,
    /** Another one is another lot, also with the same things. */
    val lot: Long = 0,
    /** So many of them, from the first one on, go together. After those comes what was caught before. */
    val together: Int = 0,
) {
    val keys = things.map { it.key }
}

/**
 * The home screen's own state and what each touch of it does. It runs on the
 * main thread, between the view model, which knows computers and things, and
 * [Pocket], which moves them. It also knows what the lip is up or down for.
 */
@Stable
class Home(
    private val vm: FlingViewModel,
    val line: Line,
    private val prints: Prints,
    private val places: PhonePlaces,
    val library: LibraryState,
    private val context: Context,
    private val scope: CoroutineScope,
) : Screen {
    private val pocket = Pocket { news -> line.tell { hear(news) } }
    var plan by mutableStateOf(Plan(390f, 844f))
        private set
    var dark by mutableStateOf(false)

    // ---- what stands in the pocket ----

    /** The last things on this phone. Null until it has been read. */
    private var recents: List<Thing>? by mutableStateOf(null)

    private val underway = LinkedHashMap<String, Held>()
    private var underwayIn: Sending? = null

    private val stock: Stock by derivedStateOf {
        val sending = vm.sending
        when {
            vm.hand.isNotEmpty() -> {
                val mine = vm.hand.mapTo(HashSet(), ::keyOf)
                val before = vm.caught.map { it.item }.filter { keyOf(it) !in mine }
                Stock(if (vm.hand.any { it.fromPc }) Why.Caught else Why.Hand, given(vm.hand + before), vm.handful, vm.hand.size)
            }
            sending != null -> onTheWay(sending).let { Stock(Why.Sending, it, together = it.size) }
            // What was put down just now is not read again for that.
            else -> Stock(Why.Recent, recents.orEmpty().filterNot { it is Thing.Given && it.held is Held.File && !isCaught(it) })
        }
    }

    /** It came from a computer, and nobody has saved it or put it down yet. */
    private fun isCaught(thing: Thing?) = thing is Thing.Given && vm.caught.any { it.item.key == thing.held.key }

    /** What is in [sending] stands there until all of it has arrived, except for what came back. */
    private fun onTheWay(sending: Sending): List<Thing> {
        val on = sending.on as? Computer ?: return emptyList()
        if (underwayIn !== sending) underway.clear()
        underwayIn = sending
        for (id in vm.sends.idsOn(on)) on.inFlight[id]?.let { underway[id] = it }
        underway.keys.removeAll(sending::cameBack)
        return given(underway.values.toList())
    }

    private fun given(all: List<Held>): List<Thing> {
        val had = HashMap<String, Int>()
        return all.map { held ->
            val key = keyOf(held)
            val n = had.merge(key, 1, Int::plus)!!
            Thing.Given(if (n > 1) "$key again $n" else key, held)
        }
    }

    /** The key it has in the library, or would have. */
    private fun keyOf(held: Held): String = when (held) {
        is Held.File -> held.uri.toString()
        is Held.Text, is Held.Link -> "past ${held.words}"
        is Held.Folder -> when (val from = held.source) {
            is FolderSource.Album -> albumKey(from.items.firstOrNull()?.album ?: held.name)
            is FolderSource.Storage -> folderKey(from.volume, from.path)
            is FolderSource.Chosen -> from.tree
        }
    }

    private val made = LruCache<Any, Print>(48)

    /** Called on the line's thread as well. Drawing it comes later. */
    private fun printOf(thing: Thing, dark: Boolean): Print {
        val id = thing to dark
        return made[id] ?: Print(thing.key, lookOf(thing, dark), wordy = isWordy(thing), inside = insideOf(thing)).also { made.put(id, it) }
    }

    private fun lookOf(thing: Thing, dark: Boolean) = when (thing) {
        is Thing.Found -> if (thing.item.tab == Tab.Files) prints.file(thing.item.name, thing.item.size, dark) else prints.photo(thing.item)
        is Thing.Given -> when (val held = thing.held) {
            is Held.Text -> prints.words(held.text)
            is Held.Link -> prints.link(held.url)
            is Held.File -> if (held.isImage || held.isVideo) prints.picture(held) else prints.file(held.name, held.size, dark)
            is Held.Folder -> prints.folder(held, dark)
        }
    }

    private fun isWordy(thing: Thing) = when (thing) {
        is Thing.Found -> thing.item.tab == Tab.Files
        is Thing.Given -> (thing.held as? Held.File)?.let { !it.isImage && !it.isVideo } ?: (thing.held !is Held.Folder)
    }

    private fun insideOf(thing: Thing) = ((thing as? Thing.Given)?.held as? Held.Folder)?.count?.coerceAtLeast(1) ?: 0

    private val helds = HashMap<String, Held.File>()

    private fun heldOf(thing: Thing): Held = when (thing) {
        is Thing.Given -> thing.held
        is Thing.Found -> heldOf(thing.item)
    }

    private fun heldOf(item: Item) = helds.getOrPut("${item.key} ${item.size}") {
        Held.File(Held.newKey(), Uri.parse(item.key), item.name, item.mime, item.size)
    }

    // ---- what is in front ----

    var thing: Thing? by mutableStateOf(null)
        private set
    private var place by mutableIntStateOf(0)

    /** What it stands among. What is written belongs to that, until the pocket has the next ones. */
    private var among: Stock? by mutableStateOf(null)
    private val written get() = among ?: stock
    var chosen by mutableStateOf(emptyList<String>())
        private set

    /** The one of the recent ones that was in front, to come back to. */
    private var left: String? = null
    private var shown: Stock? = null
    private var shownDark = false

    /** Something was thrown, and the pocket has not said yet what is in front after that. */
    private var leaving = false

    /** This one was thrown and comes back. */
    private var falling: String? = null

    /** Where the tiles are that were taken in the library. */
    private var gathering: Map<String, Spot>? = null

    private fun lot(): List<Thing> {
        val now = stock
        val at = now.keys.indexOf(thing?.key)
        return when {
            now.why == Why.Recent && chosen.isNotEmpty() -> chosen.mapNotNull { key -> now.things.firstOrNull { it.key == key } }
            // Nobody has leafed on yet to one that goes by itself.
            now.why != Why.Recent && at < now.together -> now.things.take(now.together)
            else -> listOfNotNull(now.things.getOrNull(at))
        }
    }

    /** The same, as things in the hand. */
    private fun mine() = lot().map(::heldOf)

    private fun stand(next: Stock) {
        val was = shown
        val night = dark
        shown = next
        shownDark = night
        val rack = Rack(next.keys, next) { printOf(next.things[it], night) }
        val anew = was == null || was.why != next.why || was.lot != next.lot
        val back = falling?.takeIf { it in next.keys }
        falling = null
        val front = when {
            back != null -> back
            leaving && !anew -> null
            // The one that stood behind what is gone now.
            next.why == Why.Recent && was != null && was.together > 0 && was.why != Why.Sending && was.things.size > was.together ->
                was.keys.drop(was.together).firstOrNull { it in next.keys }
            // The newest one, until somebody has leafed on.
            next.why == Why.Recent -> if (place == 0 && !anew && chosen.isEmpty()) next.keys.firstOrNull() else left
            // What was added to the hand is what one wants to see.
            anew -> (next.keys - (if (was?.why == next.why) was.keys else emptyList()).toSet()).ifEmpty { next.keys }.firstOrNull()
            else -> null
        }
        val comes = back != null || anew && (next.why == Why.Hand || next.why == Why.Caught) && front !in was?.keys.orEmpty()
        thing?.let { old -> next.things.firstOrNull { it.key == old.key }?.let { thing = it } }
        val from = gathering
        gathering = null
        line.run {
            pocket.choosing = next.why == Why.Recent
            pocket.locked = next.why == Why.Sending
            if (from != null) pocket.gather(rack, front, from, next.together)
            else pocket.show(rack, front, if (comes) Entry.Fall else Entry.Rise, next.together)
        }
    }

    /** Keeps the pocket up to date with all of the above, for as long as the screen is there. */
    suspend fun run() {
        vm.screen = this
        line.play(pocket)
        try {
            coroutineScope {
                launch { read() }
                launch { snapshotFlow { stock to dark }.collect { (now, dark) -> if ((shown == null || now !== shown || dark != shownDark) && !(recents == null && now.why == Why.Recent)) stand(now) } }
                launch {
                    var first = true
                    snapshotFlow { vm.handful }.collect {
                        if (vm.hand.isNotEmpty()) {
                            // Whatever was open: this is what it is about now.
                            armed = true
                            if (!first && gathering == null) shut()
                        }
                        first = false
                    }
                }
                launch { snapshotFlow { vm.target?.let { on -> whyNot(mine(), on) == null } ?: false }.collect { line.run { _ -> pocket.reach = it } } }
                launch { snapshotFlow { armed && atHome && stock.why != Why.Sending && lot().isNotEmpty() }.collect { vm.ready = it } }
                launch { snapshotFlow { libraryOpen }.collect { vm.browsing = it } }
                launch { snapshotFlow { if (vm.target != null) false else if (vm.facing?.let(vm::standing) == Standing.Asleep) true else null }.collect { if (it != null) asleep = it } }
                launch {
                    snapshotFlow { mine() }.collectLatest {
                        // Not each one that somebody leafs past.
                        delay(180)
                        vm.prepare(it)
                    }
                }
                launch { snapshotFlow { vm.pairing != null }.collect { if (it) open(Page.Pair) } }
                launch { snapshotFlow { vm.grabbing }.collect { if (!it && grab) letGoOfGrab() } }
                // Something small was caught. The phone ticks, and the lip answers once.
                launch { snapshotFlow { vm.grabTarget }.collect { if (it?.kind in SMALL && grab) line.run { pocket.twitch() } } }
                launch {
                    snapshotFlow { if (libraryOpen) library.picks to library.said else null }.collectLatest {
                        if (it == null) return@collectLatest
                        // Not for each tile that a finger draws over.
                        delay(60)
                        val night = dark
                        val things = given(library.taken().take(5))
                        line.run { pocket.expect(things.map { one -> printOf(one, night) }) }
                    }
                }
                launch {
                    // Long enough to read it, on a home screen that somebody can see.
                    snapshotFlow { vm.end?.takeIf { vm.foreground && atHome && vm.notice == null } }.collectLatest {
                        if (it == null) return@collectLatest
                        delay(3200)
                        vm.endRead(it)
                    }
                }
                launch { watchLip() }
                launch { greet() }
                launch { warm() }
            }
        } finally {
            vm.screen = null
            vm.ready = false
            vm.browsing = false
        }
    }

    private suspend fun read() {
        fun items(side: Side) = (places.room(side) as? Room.Open)?.place?.items
        // Both together, or the files would push in between what stands there already.
        withTimeoutOrNull(900) { snapshotFlow { Side.entries.none { places.room(it) is Room.Loading } }.first { it } }
        snapshotFlow { Triple(listOfNotNull(items(Side.Photos), items(Side.Files)), vm.past.toList(), vm.caught.toList()) }.collectLatest { (found, past, caught) ->
            recents = withContext(Dispatchers.Default) {
                val still = caught.associateBy { keyOf(it.item) }
                recent(found + listOf(caught.mapNotNull { it.asItem() }), past).map {
                    when (it) {
                        is Recent.Saved -> still[it.key]?.let { one -> Thing.Given(it.key, one.item) } ?: Thing.Found(it.item)
                        is Recent.Said -> Thing.Given(it.key, still[it.key]?.item ?: it.past.item)
                    }
                }
            }
        }
    }

    /** Has the phone read, again if something may have changed. */
    fun look() {
        for (side in Side.entries) places.want(context, side)
    }

    // ---- the lip: a page, the library, or neither ----

    /** What the lip is up for, and what is printed there, which it still is on the way down. */
    private var page: Page? by mutableStateOf(null)
    var printed: Page? by mutableStateOf(null)
        private set
    var libraryOpen by mutableStateOf(false)
        private set

    /** It is still to be seen, or already. */
    var libraryThere by mutableStateOf(false)
        private set

    /** Receive is held, and what is let go of on the computer comes. */
    var grab by mutableStateOf(false)
        private set
    var grabThere by mutableStateOf(false)
        private set

    val atHome get() = page == null && !libraryOpen && !grab

    fun fit(to: Plan) {
        plan = to
        line.run { pocket.fit(to) }
    }

    /** Prints [next] on the front of the pocket and pulls that up, or lets it down again. */
    fun open(next: Page?) {
        if (next == null) return shut()
        pulling = null
        libraryOpen = false
        val first = printed == null
        page = next
        printed = next
        if (!first) return line.run { pocket.raise() }
        // The page is there before the lip goes, or it would come up without it.
        scope.launch {
            repeat(2) { withFrameNanos {} }
            if (page != null) line.run { pocket.raise() }
        }
    }

    /** Back home from wherever it is. */
    fun shut() {
        if (libraryOpen) return closeLibrary()
        if (page == null) return
        page = null
        line.run { pocket.home() }
    }

    fun toggle(which: Page) = if (page == which) shut() else open(which)

    fun openLibrary() {
        if (libraryOpen || grab) return
        page = null
        library.begin()
        // Their tiles stay empty until they are there.
        val keys = around()
        library.flying = keys.toSet()
        for (one in chosen) when (val thing = stock.things.firstOrNull { it.key == one }) {
            is Thing.Found -> library.toggle(Recent.Saved(thing.item))
            is Thing.Given -> vm.caught.firstOrNull { it.item.key == thing.held.key }?.asItem()?.let { library.toggle(Recent.Saved(it)) }
            null -> {}
        }
        libraryOpen = true
        libraryThere = true
        library.open = 0f
        scope.launch {
            // Where its tiles are is known once it has been laid out.
            repeat(2) { withFrameNanos {} }
            if (!libraryOpen) return@launch
            val spots = spots(keys)
            library.flying = spots.keys
            line.run { pocket.spread(spots) }
        }
    }

    /** Down there, [taken] was picked. Without anything it is as it was before. */
    fun closeLibrary(taken: List<Held> = emptyList()) {
        if (!libraryOpen) return
        libraryOpen = false
        // What is in the hand already is not there twice.
        val new = taken.filter { one -> vm.hand.none { keyOf(it) == keyOf(one) } }
        val keys = if (new.isEmpty()) around() else given(new).map { it.key }.take(5)
        val spots = spots(keys)
        library.flying = spots.keys
        gathering = spots
        if (new.isEmpty()) stand(stock) else vm.onShared(new)
    }

    /**
     * Sets up the library once behind the pocket, out of sight, while nobody
     * waits for it. The first time it opens is as smooth as any other then.
     */
    private suspend fun warm() {
        snapshotFlow { recents != null && atHome }.first { it }
        delay(700)
        if (!atHome || libraryThere) return
        library.begin()
        library.open = 0f
        libraryThere = true
        delay(300)
        if (!libraryOpen) libraryThere = false
    }

    /** The front one and those beside it. */
    private fun around(): List<String> {
        val keys = stock.keys
        val at = keys.indexOf(thing?.key).coerceAtLeast(0)
        return listOf(0, 1, -1).mapNotNull { keys.getOrNull(if (keys.size > 2) Math.floorMod(at + it, keys.size) else at + it) }.distinct()
    }

    private fun spots(keys: List<String>): Map<String, Spot> {
        val k = context.resources.displayMetrics.density
        return buildMap {
            for (key in keys) library.placeOf(key)?.let { put(key, Spot(it.left / k, it.top / k, it.width / k, it.height / k)) }
        }
    }

    /** Takes away what was opened once the lip is back where it is at home. */
    private suspend fun watchLip() = snapshotFlow {
        // What stands in the pocket may hold it down by more than that.
        val y = line.lip?.bare ?: return@snapshotFlow 0
        (if (y > plan.home - 3) 1 else 0) + if (y < plan.home + 1) 2 else 0
    }.collect { where ->
        if (where and 1 != 0) {
            if (page == null) printed = null
            if (!grab) grabThere = false
        }
        if (where and 2 != 0 && !libraryOpen) libraryThere = false
    }

    // ---- what it says ----

    /** It was given up on, and has not answered since. */
    private var asleep by mutableStateOf(false)
    private val alone by derivedStateOf { vm.computers.none(vm::isKnown) }

    private var pulling: Boolean? by mutableStateOf(null)
    private var hint by mutableStateOf(false)

    /** Over this height a print in the hand is thrown. Null while there is none. */
    var mark: Float? by mutableStateOf(null)
        private set

    /** What was caught before stands there by itself, among whatever else there is. */
    private val alsoCaught by derivedStateOf { place >= written.together && isCaught(thing) && (written.why != Why.Recent || chosen.isEmpty()) }

    val front: Front by derivedStateOf {
        val now = written
        front(
            Facts(
                why = if (alsoCaught) Why.Caught else now.why, thing = thing, place = place,
                count = if (alsoCaught) 1 else if (now.why == Why.Recent) now.things.size else now.together,
                chosen = if (now.why == Why.Recent) chosen.size else 0,
                caughtFrom = (thing as? Thing.Given)?.let { vm.fromOf(it.held) }.orEmpty(),
                percent = vm.sending?.percent ?: 0, elsewhere = vm.sending?.takeIf { it.on !== vm.facing }?.to, notice = vm.notice, ended = vm.end?.words, pulling = pulling, keeping = vm.keeping,
                // What came is still to be put in front.
                reaching = vm.reaching || stock.why == Why.Caught && now.why != Why.Caught && !alsoCaught, hint = hint, loading = recents == null,
                shut = places.room(Side.Photos) is Room.Shut, asleep = asleep, alone = alone,
                update = vm.update?.version?.takeIf { !vm.updatePutOff },
            ),
        )
    }

    /** What TalkBack says of what is in front. */
    val spoken: String by derivedStateOf {
        val n = written.things.size
        listOf(thing?.let(::spokenOf).orEmpty(), if (n > 1) "${place + 1} of $n" else "").filter { it.isNotEmpty() }.joinToString(", ")
    }
    val isChosen by derivedStateOf { thing?.key in chosen }
    val canChoose by derivedStateOf { written.why == Why.Recent }
    val several by derivedStateOf { written.things.size > 1 }
    val showsNothing by derivedStateOf { recents != null && stock.things.isEmpty() && thing == null }

    /** Says once, the very first time that there is something to fling at somebody, what cannot be seen. */
    private suspend fun greet() {
        val memory = context.getSharedPreferences("home", Context.MODE_PRIVATE)
        if (memory.getBoolean("greeted", false)) return
        snapshotFlow { atHome && vm.target != null && stock.why == Why.Recent && thing != null }.collectLatest { now ->
            if (!now || hint || memory.getBoolean("greeted", false)) return@collectLatest
            delay(1600)
            memory.edit { putBoolean("greeted", true) }
            line.run { pocket.nudge() }
            if (!vm.motionOn) return@collectLatest
            hint = true
            try {
                delay(3400)
            } finally {
                hint = false
            }
        }
    }

    // ---- what is pressed ----

    fun act(what: Act) {
        when (what) {
            Act.Library -> openLibrary()
            Act.Receive -> receive()
            Act.Fling -> fling()
            Act.PutDown -> mine().let {
                vm.putDown(it)
                // Out of the hand it goes to the last words. From among those it goes for good.
                if (stock.why == Why.Recent) vm.forget(it)
            }
            Act.Open, Act.Copy, Act.Save -> keep()
            Act.Share -> vm.share(mine())
            Act.Stop -> vm.stopSending()
            Act.Clear -> line.run { pocket.clear() }
            Act.Allow -> open(Page.Access(Side.Photos))
            Act.Again -> tryAgain()
            Act.Add -> open(Page.Meet)
            Act.Update -> open(Page.Update)
        }
    }

    private var trying: Job? = null

    /** Looks for the computer now, and says so if it still does not answer. */
    private fun tryAgain() {
        if (trying?.isActive == true) return
        vm.lookAgain()
        trying = scope.launch {
            val there = withTimeoutOrNull(2600) { snapshotFlow { vm.target }.first { it != null } }
            if (there != null) vm.ticked() else if (atHome) nobody(Wanted.Answer)
        }
    }

    fun fling() = line.run { pocket.throwUp() }
    fun turn(by: Int) = line.run { pocket.turn(by) }
    fun choose() {
        val key = thing?.key ?: return
        line.run { pocket.choose(key) }
    }

    /** True if there was something to go back from. */
    val canGoBack get() = atHome && (chosen.isNotEmpty() || vm.hand.isNotEmpty())

    fun back() = if (chosen.isNotEmpty()) act(Act.Clear) else vm.leaveHand()

    private fun receive(): Unit = when {
        vm.target == null -> nobody(Wanted.Clipboard)
        // Without moving the phone it is picked from a page.
        !vm.motionOn || !vm.sensorsAvailable -> open(Page.Receive)
        else -> vm.pull()
    }

    private fun keep() {
        val lot = mine()
        val link = lot.singleOrNull() as? Held.Link
        if (link == null) vm.keep(lot) else if (vm.open(link)) vm.putDown(lot)
    }

    // ---- Receive, held ----

    fun grabDown(): Boolean {
        if (!atHome) return false
        if (vm.target == null) {
            nobody(Wanted.Grab)
            return false
        }
        if (!vm.grabStart()) return false
        pulling = null
        grab = true
        grabThere = true
        printed = null
        line.run { pocket.raise() }
        return true
    }

    fun grabUp(taken: Boolean) {
        if (taken) vm.grabRelease() else vm.grabCancel()
        letGoOfGrab()
    }

    private fun letGoOfGrab() {
        if (!grab) return
        grab = false
        line.run { pocket.home() }
    }

    // ---- a page that is pulled down with its lip ----

    fun drag(by: Float) = line.run { pocket.drag(by) }
    fun drop(speed: Float) = line.run { pocket.drop(speed) }

    // ---- what the pocket says ----

    /** Nothing is thrown by a movement of the phone before somebody has touched it. */
    private var armed by mutableStateOf(false)

    fun touched() {
        armed = true
        hint = false
    }

    /** The app went out of sight. What is new when it comes back stands in front then. */
    fun putAway() {
        armed = false
        if (stock.why == Why.Recent && chosen.isEmpty() && atHome) {
            place = 0
            left = null
        }
    }

    private fun hear(news: News) {
        when (news) {
            is News.Front -> {
                thing = shown?.things?.getOrNull(news.place)?.takeIf { it.key == news.key } ?: shown?.things?.firstOrNull { it.key == news.key }
                place = news.place
                among = shown
                leaving = false
                if (shown?.why == Why.Recent) left = news.key
                if (news.leafed) vm.ticked()
            }
            is News.Chosen -> {
                if (news.keys.isNotEmpty()) vm.ticked()
                chosen = news.keys
            }
            is News.Thrown -> thrown(news.keys, news.strength, news.from as? Stock)
            is News.Refused -> refused(news.keys)
            is News.Pulling -> {
                if (news.far == true) vm.plucked()
                pulling = news.far
            }
            News.Pulled -> if (vm.target == null) nobody(Wanted.Clipboard) else vm.pull()
            is News.Holding -> mark = news.mark
            News.Shut -> if (libraryOpen) closeLibrary() else {
                if (grab) vm.grabCancel()
                page = null
                grab = false
            }
            News.Spread -> library.flying = emptySet()
            News.Landed -> vm.fell()
        }
    }

    private var aim: Pair<Angles?, Long>? = null

    /** Trying again is for the computer that was there when it was tapped, and for no other. */
    private var meant: Pair<Computer, Long>? = null

    /** [seen] is what stood there. The phone may have been read again while a finger was on it. */
    private fun thrown(keys: List<String>, strength: Float, seen: Stock?) {
        val from = seen ?: shown ?: return
        val all = keys.mapNotNull { key -> from.things.firstOrNull { it.key == key } }.map(::heldOf)
        // All of it or nothing.
        if (all.size < keys.size) return
        // Where the phone pointed, if it was a movement of the phone that threw them.
        val aimed = aim?.takeIf { SystemClock.uptimeMillis() - it.second < 600 }
        aim = null
        val to = meant?.takeIf { SystemClock.uptimeMillis() - it.second < 600 }?.first
        meant = null
        val other = to != null && vm.target !== to
        leaving = true
        val why = if (other) FlingViewModel.NOBODY else if (aimed != null) vm.throwThese(all, strength, aimed.first) else vm.throwThese(all, strength)
        if (why == null) return
        leaving = false
        falling = keys.first()
        stand(shown ?: from)
        // Those that were chosen are chosen again.
        if (from.why == Why.Recent && keys.size > 1) line.run { for (key in keys) pocket.choose(key) }
        // Now that it points at another one it is only here again.
        if (other) vm.refused() else fail(why, Wanted.Throw(keys))
    }

    /** It was to be thrown, and nobody would catch it. */
    private fun refused(keys: List<String>) {
        vm.refused()
        fail(vm.target?.let { whyNot(mine(), it) } ?: FlingViewModel.NOBODY, Wanted.Throw(keys))
    }

    /** There is no computer that would answer. */
    private fun nobody(wanted: Wanted) {
        vm.refused()
        fail(FlingViewModel.NOBODY, wanted)
    }

    private fun fail(why: String, wanted: Wanted) {
        if (vm.computers.none(vm::isKnown)) return open(Page.Meet)
        open(Page.Failed(why, failedWords(wanted)) { again(wanted) })
    }

    /** True if there is nothing more to read on that page. */
    private fun again(wanted: Wanted): Boolean {
        val on = vm.target
        if (on == null || wanted is Wanted.Throw && whyNot(mine(), on) != null) {
            vm.lookAgain()
            vm.refused()
            return false
        }
        when (wanted.again(lot().map { it.key }, vm.motionOn && vm.sensorsAvailable)) {
            Again.Throw -> scope.launch {
                // It is seen how it leaves.
                delay(330)
                // The phone may point at another one by now.
                if (atHome && vm.target === on && wanted.again(lot().map { it.key }, true) == Again.Throw) {
                    meant = on to SystemClock.uptimeMillis()
                    fling()
                }
            }
            Again.Pull -> scope.launch {
                delay(330)
                if (atHome && vm.target === on) vm.pull()
            }
            Again.Pick -> {
                // From one page to the next, without the lip going down in between.
                open(Page.Receive)
                return false
            }
            Again.Home -> {}
        }
        return true
    }

    // ---- Screen: what the view model has to say ----

    override fun flicked(strength: Float, aimedAt: Angles?) {
        aim = aimedAt to SystemClock.uptimeMillis()
        line.run { pocket.throwUp(strength) }
    }

    override fun cameBack(item: Held) {
        val key = keyOf(item)
        left = key
        falling = key
        val now = stock
        if (now.why == Why.Recent && now === shown) stand(now)
    }

    private companion object {
        val SMALL = setOf("link", "file", "image")
    }
}
