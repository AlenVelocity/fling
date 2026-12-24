package dev.fling.app.ui.browse

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import dev.fling.app.Caught
import dev.fling.app.FlingViewModel
import dev.fling.app.Held
import dev.fling.app.Past
import dev.fling.app.library.Item
import dev.fling.app.library.PhoneLibrary
import dev.fling.app.library.PhonePlaces
import dev.fling.app.library.Picks
import dev.fling.app.library.Place
import dev.fling.app.library.Recent
import dev.fling.app.library.Room
import dev.fling.app.library.Side
import dev.fling.app.library.Tones
import dev.fling.app.library.asItem
import dev.fling.app.library.find
import dev.fling.app.library.recent
import dev.fling.app.share.ShareIntake
import dev.fling.app.onFolderChosen
import dev.fling.app.share.held
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The library's pages. */
enum class Shelves(val title: String) { Recent("Recent"), Photos("Photos"), Files("Files"), Text("Text") }

/**
 * What the library shows and what is picked in it. The pocket keeps it, opens
 * it with [begin] and tells it how far the lip has gone.
 */
@Stable
class LibraryState internal constructor(
    private val places: PhonePlaces,
    internal val phone: PhoneLibrary,
    internal val tones: Tones,
    private val past: List<Past>,
    private val caught: List<Caught>,
    /** A folder was chosen in Android's own chooser. */
    internal val onFolder: (Uri) -> Unit,
) {
    // ---- set by the pocket ----

    /** 0 it is shut, 1 it is open. It changes in every frame: read only in layers and while drawing. */
    var open by mutableFloatStateOf(1f)

    /** The library's place in the root, in pixels. */
    var area by mutableStateOf(Rect.Zero)

    /** How much of its bottom the lip is in front of, in dp. */
    var covered by mutableFloatStateOf(99f)

    /** Prints that are still in the air. Their tiles keep their place and show nothing. */
    var flying by mutableStateOf(emptySet<String>())

    // ---- where it is ----

    var shelf by mutableStateOf(Shelves.Recent)
        private set

    /** The keys of the albums and folders that were opened, one in the other. */
    private var inside by mutableStateOf(emptyList<String>())

    internal var plan by mutableStateOf(LibraryPlan(360f))
    internal var density = 1f
    internal var grid by mutableStateOf(LazyGridState())
        private set

    /** The scroll of what was left for an album, to come back to. */
    private val behind = ArrayList<LazyGridState>()

    /** Counts what was changed for something else, for the tiles to come in anew. */
    internal var turned by mutableStateOf(0)
        private set

    /** All that is in sight has been made. */
    internal var whole = false

    internal val side get() = if (shelf == Shelves.Files) Side.Files else Side.Photos

    private fun page(side: Side): Place? = (places.room(side) as? Room.Open)?.place

    /** The album or folder that is open, or null on the pages themselves. */
    val place: Place? by derivedStateOf {
        val page = if (inside.isEmpty()) null else page(side)
        // One that was deleted meanwhile is left for the one around it.
        page?.let { inside.asReversed().firstNotNullOfOrNull(it::find) }
    }

    internal val room: Room get() = places.room(side)

    /** What stands above the tiles as pockets. */
    internal val pockets: List<Place> by derivedStateOf {
        when {
            place != null -> place!!.kids
            shelf == Shelves.Photos || shelf == Shelves.Files -> page(side)?.kids.orEmpty()
            else -> emptyList()
        }
    }

    internal val tiles: List<Recent> by derivedStateOf {
        val here = place
        when {
            here != null -> here.items.map(Recent::Saved)
            shelf == Shelves.Text -> past.filter { it.item.words != null }.map(Recent::Said)
            shelf == Shelves.Recent -> recent(listOfNotNull(page(Side.Photos)?.items, page(Side.Files)?.items, caught.mapNotNull { it.asItem() }), past)
            else -> page(side)?.items.orEmpty().map(Recent::Saved)
        }
    }

    // ---- what is picked ----

    var picks by mutableStateOf(Picks())
        internal set
    internal var said by mutableStateOf(emptyList<Recent.Said>())

    /** How many things would be flung. */
    val count: Int get() = picks.list.sumOf { it.count } + said.size

    private val ones by derivedStateOf { picks.list.mapNotNullTo(HashSet()) { (it as? Picks.One)?.key } }
    private val wholes by derivedStateOf { picks.list.filterIsInstance<Picks.Whole>() }

    private fun has(item: Item) = item.key in ones || wholes.any { it.place.holds(item) && item.key !in it.without }

    internal fun has(one: Recent) = when (one) {
        is Recent.Saved -> has(one.item)
        is Recent.Said -> said.any { it.key == one.key }
    }

    internal fun toggle(one: Recent) {
        when (one) {
            is Recent.Saved -> picks = picks.toggle(one.item)
            is Recent.Said -> said = if (has(one)) said.filterNot { it.key == one.key } else said + one
        }
    }

    internal fun toggle(all: Place) {
        picks = picks.toggle(all)
    }

    /** What was picked when a finger began to draw over the tiles. */
    internal class Before(val picks: Picks, val said: List<Recent.Said>, val on: Boolean, val stroke: Stroke)

    /** Null when the tile with the key [first] has gone from under it. */
    internal fun before(first: String): Before? {
        val one = tiles.firstOrNull { it.key == first } ?: return null
        return Before(picks, said, on = !has(one), Stroke(tiles, first))
    }

    /**
     * A finger went over the tiles as far as [to]. All of them go the way the
     * first one went, and those it has gone back over are as they were.
     */
    internal fun run(before: Before, to: String) {
        val run = before.stroke.upTo(to) ?: return
        picks = before.picks
        said = before.said
        val other = run.filter { has(it) != before.on }
        val items = other.mapNotNull { (it as? Recent.Saved)?.item }
        if (items.isNotEmpty()) picks = before.picks.run(items, 0, items.lastIndex)
        val words = other.filterIsInstance<Recent.Said>()
        if (words.isNotEmpty()) said = if (before.on) said + words else said - words.toSet()
    }

    fun clear() {
        picks = Picks()
        said = emptyList()
    }

    /** Everything that is picked, as things in the hand. */
    fun taken(): List<Held> = picks.held() + said.mapNotNull { ShareIntake.textOrLink(it.past.item.words) }

    // ---- going about ----

    /** The library is opened: at the start, and with nothing picked unless [keep]. */
    fun begin(keep: Boolean = false) {
        if (!keep) clear()
        behind.clear()
        inside = emptyList()
        shelf = Shelves.Recent
        grid = LazyGridState()
    }

    fun go(to: Shelves) {
        if (to == shelf && inside.isEmpty()) return
        behind.clear()
        inside = emptyList()
        shelf = to
        grid = LazyGridState()
        turned++
    }

    internal fun enter(into: Place) {
        behind += grid
        inside = inside + into.key
        grid = LazyGridState()
        turned++
    }

    /** Out of an album or a folder. False when there is none to leave. */
    fun back(): Boolean {
        if (place == null) return false
        inside = inside.dropLast(1)
        grid = behind.removeLastOrNull() ?: LazyGridState()
        turned++
        return true
    }

    /** Reads what the page needs, if that is allowed. */
    internal fun look(context: Context) {
        if (shelf != Shelves.Text) places.want(context, Side.Photos)
        if (shelf == Shelves.Files || shelf == Shelves.Recent) places.want(context, Side.Files)
    }

    internal fun again() {
        picks = picks.refreshed(places.open(), caught.mapNotNull { it.asItem() })
    }

    // ---- where the tiles are ----

    /**
     * The place of the tile for [key], in the root, in pixels. Null when it is
     * not in sight. Before it is drawn it is where it is going to be.
     */
    fun placeOf(key: String): Rect? {
        val info = grid.layoutInfo
        if (info.totalItemsCount > 0) {
            val seen = info.visibleItemsInfo.firstOrNull { it.key == key }
            val top = area.top + plan.head * density - info.viewportStartOffset
            if (seen != null) return Rect(Offset(area.left + seen.offset.x + plan.side * density, top + seen.offset.y), Size(seen.size.width.toFloat(), seen.size.height.toFloat()))
            if (whole || pockets.isNotEmpty()) return null
        }
        val at = tiles.take(60).indexOfFirst { it.key == key }
        if (at < 0) return null
        val (x, y) = plan.place(at)
        return Rect(area.topLeft + Offset(x, y) * density, Size(plan.tile, plan.tile) * density)
    }
}

@Composable
fun rememberLibraryState(vm: FlingViewModel): LibraryState {
    val context = LocalContext.current
    val state = remember {
        val app = context.applicationContext
        LibraryState(PhonePlaces.of(app), PhoneLibrary.of(app), Tones(File(app.cacheDir, "tones")), vm.past, vm.caught, vm::onFolderChosen)
    }
    LaunchedEffect(state) { withContext(Dispatchers.IO) { state.tones.load() } }
    val places = remember { PhonePlaces.of(context) }
    // The phone was read again: what is gone is not picked any more.
    LaunchedEffect(state) { snapshotFlow { places.open() }.collect { state.again() } }
    return state
}
