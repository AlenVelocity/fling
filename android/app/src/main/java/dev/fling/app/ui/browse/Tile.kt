package dev.fling.app.ui.browse

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.fling.app.Held
import dev.fling.app.humanSize
import dev.fling.app.library.FileSheet
import dev.fling.app.library.Item
import dev.fling.app.library.Place
import dev.fling.app.library.Recent
import dev.fling.app.library.Tab
import dev.fling.app.library.Tones
import dev.fling.app.library.clockLength
import dev.fling.app.library.dyeOf
import dev.fling.app.library.extensionOf
import dev.fling.app.library.spoken
import dev.fling.app.splitUrl
import dev.fling.app.ui.colors
import dev.fling.app.ui.page.Fitted
import dev.fling.app.ui.page.PRINT
import dev.fling.app.ui.page.Signs
import dev.fling.app.ui.page.isDark
import dev.fling.app.ui.page.sign
import dev.fling.app.ui.page.stitched
import dev.fling.app.ui.page.type
import dev.fling.app.ui.reducedMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

// ---- a photo, a video, a file, or words ----

@Composable
internal fun Tile(state: LibraryState, finger: Painting, one: Recent, at: Int, plan: LibraryPlan, come: () -> Float) {
    val on by remember(one.key) { derivedStateOf { state.has(one) } }
    val away by remember(one.key) { derivedStateOf { one.key in state.flying } }
    val still = reducedMotion()
    // A page of tiles is built in one frame. So a tile only gets what moves it once it has to move.
    val check = remember(one.key) { Animatable(if (on) 1f else 0f) }
    val picked by check.asState()
    val changed = remember(one.key) { booleanArrayOf(on, away) }
    changed[0] = changed[0] || on
    changed[1] = changed[1] || away
    if (changed[0]) LaunchedEffect(on) { check.animateTo(if (on) 1f else 0f, if (still) snap() else spring(.55f, 900f)) }
    // The print that flew here lies under it a little longer.
    val there = if (changed[1]) animateFloatAsState(if (away) 0f else 1f, if (away || still) snap() else tween(90), label = "there") else null
    val item = (one as? Recent.Saved)?.item
    val picture = if (item != null && item.tab != Tab.Files) rememberPicture(state, item, plan) else null
    val paper = colors.paper
    val yellow = if (colors.isDark) colors.ink else colors.field
    val wash = colors.ink.copy(alpha = .1f)
    val tone = remember(one.key) { item?.let { state.tones.of(it) }?.let { Color(0xFF000000 or it.toLong()) } }
    val hole = remember { Path() }

    Box(
        Modifier.fillMaxWidth().aspectRatio(1f)
            .graphicsLayer {
                val shut = 1 - state.open
                val late = 1 - come()
                var k = 1 - .05f * finger.press(one.key)
                if (shut > 0) {
                    // Up from below the screen, in the order they lie in. Those that stand in the pocket fly by themselves.
                    val y = state.placeOf(one.key)?.let { it.top - state.area.top } ?: 0f
                    translationY = shut * (state.area.height + (130 + at.coerceAtMost(30) * 8) * density - y)
                    k *= 1 - .23f * shut
                } else if (late > 0) {
                    translationY = late * (70 + at / plan.columns.coerceAtLeast(1) % 8 * 26) * density
                }
                scaleX = k
                scaleY = k
                alpha = there?.value ?: 1f
            }
            .drawWithContent {
                val inset = 5 * density * picked
                val round = LibraryPlan.ROUND * density
                if (picked > 0) drawRoundRect(paper, cornerRadius = CornerRadius(round))
                hole.reset()
                hole.addRoundRect(RoundRect(Rect(Offset(inset, inset), Size(size.width - 2 * inset, size.height - 2 * inset)), CornerRadius(maxOf(0f, round - inset * .7f))))
                clipPath(hole) {
                    val shown = picture?.value
                    if (item?.tab == Tab.Files || item == null) this@drawWithContent.drawContent()
                    else if (shown == null) drawRect(tone ?: wash)
                    else middle(shown, inset)
                    if (item != null && item.tab != Tab.Files) this@drawWithContent.drawContent()
                }
                if (picked > 0) badge(picked, yellow)
            }
            .clearAndSetSemantics {
                contentDescription = when (one) {
                    is Recent.Saved -> spoken(one.item, humanSize(one.item.size))
                    is Recent.Said -> one.past.item.words.orEmpty()
                }
                stateDescription = if (on) "Picked" else "Not picked"
                toggleableState = ToggleableState(on)
                role = Role.Checkbox
                onClick(if (on) "Let go" else "Pick") {
                    state.toggle(one)
                    true
                }
            },
    ) {
        when {
            item == null -> Said((one as Recent.Said).past.item)
            item.tab == Tab.Files -> FileFace(item)
            item.tab == Tab.Videos && item.length > 0 -> BasicText(
                clockLength(item.length),
                Modifier.align(Alignment.BottomStart).padding(8.dp).background(PRINT, RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
                style = type(13f, 17f, 700, paper),
            )
        }
    }
}

/** The picture itself, as soon as it is there. */
@Composable
private fun rememberPicture(state: LibraryState, item: Item, plan: LibraryPlan): State<ImageBitmap?> {
    val ready = remember(item.key, item.size) { mutableStateOf(state.phone.thumbs.ready(item)) }
    if (remember(ready) { ready.value == null }) LaunchedEffect(ready) {
        val px = (plan.tile * state.density).roundToInt()
        ready.value = state.phone.thumbs.load(item, px)
        ready.value?.let { withContext(Dispatchers.Default) { state.toned(item, it) } }
    }
    return ready
}

/** Remembers its colour, for the next time it is not there yet. */
private fun LibraryState.toned(item: Item, picture: ImageBitmap) {
    if (tones.has(item)) return
    val soft = picture.asAndroidBitmap().run { if (config == Bitmap.Config.HARDWARE) copy(Bitmap.Config.ARGB_8888, false) else this } ?: return
    tones.put(item, Tones.average(soft))
}

/** Fills the tile but for [inset] with the middle of [picture]. */
private fun DrawScope.middle(picture: ImageBitmap, inset: Float) {
    val side = minOf(picture.width, picture.height)
    val room = (size.width - 2 * inset).roundToInt()
    drawImage(
        picture, IntOffset((picture.width - side) / 2, (picture.height - side) / 2), IntSize(side, side),
        IntOffset(inset.roundToInt(), inset.roundToInt()), IntSize(room, room), filterQuality = FilterQuality.Low,
    )
}

/** The check mark on something that is picked. */
private fun DrawScope.badge(picked: Float, yellow: Color) {
    val r = 13 * density * picked
    val at = Offset(size.width - 14 * density, 14 * density)
    drawCircle(PRINT, r, at)
    drawCircle(yellow, r - 2 * density * picked, at)
    val mark = 15 * density * picked
    sign(Signs.Check, mark, PRINT, at.x - mark / 2, at.y - mark / 2, thick = 3.4f)
}

/** What a file looks like: its ending, large, on the cloth of its kind, and its name. */
@Composable
private fun FileFace(item: Item) {
    val dye = dyeOf(item.name)
    val print = Color(dye.print)
    val ending = extensionOf(item.name)
    Column(Modifier.fillMaxSize().background(Color(FileSheet.cloth(dye, colors.isDark))).padding(horizontal = 10.dp, vertical = 9.dp)) {
        Fitted(ending.uppercase(), 34f, 12f, Modifier.fillMaxWidth(), type(34f, 36f, 800, print, -.035f))
        Spacer(Modifier.weight(1f))
        val name = if (ending == "File") item.name else item.name.substringBeforeLast('.')
        // Two lines are enough for what most of them are called.
        BasicText(name, style = type(13f, 15f, 600, print), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Said(item: Held) {
    Column(Modifier.fillMaxSize().background(colors.paper).padding(horizontal = 11.dp, vertical = 10.dp)) {
        if (item is Held.Link) {
            val (host, rest) = splitUrl(item.url)
            Fitted(host, 18f, 13f, Modifier.fillMaxWidth(), type(18f, 21f, 800, PRINT, -.02f))
            BasicText(rest, Modifier.padding(top = 3.dp), style = type(13f, 16f, 500, PRINT.copy(alpha = .68f)), maxLines = 3, overflow = TextOverflow.Ellipsis)
        } else BasicText(item.words.orEmpty(), style = type(15f, 18f, 700, PRINT, -.01f), maxLines = 5, overflow = TextOverflow.Ellipsis)
    }
}

// ---- an album or a folder ----

/** A pocket with some of what is in it looking out. It opens, or is taken whole. */
@Composable
internal fun Pouch(state: LibraryState, place: Place, modifier: Modifier) {
    val on by remember(place) { derivedStateOf { state.picks.has(place) } }
    val part by remember(place) { derivedStateOf { state.picks.within(place) } }
    val still = reducedMotion()
    val haptic = LocalHapticFeedback.current
    val picked by animateFloatAsState(if (on) 1f else 0f, if (still) snap() else spring(.55f, 900f), label = "picked")
    var held by remember { mutableStateOf(false) }
    val press by animateFloatAsState(if (held) 1f else 0f, if (still) snap() else spring(.7f, 1400f), label = "press")
    val peeks = place.peek.map { it to rememberPeek(state, it) }
    val cloth = colors.ink
    val print = colors.front
    val back = if (colors.isDark) Color(0xFFB08C12) to Color(0xFF7A6000) else Color(0xFF33271A) to Color(0xFF0C0804)
    val yellow = if (colors.isDark) colors.ink else colors.field
    val paper = colors.paper
    val hem = if (colors.isDark) Color(0x8CFFFFFF) else Color(0x61FFE296)
    val album = place.kind == Place.Kind.Album
    fun all() {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        state.toggle(place)
    }
    val room = LocalDensity.current
    val lip = with(room) { 74.dp.toPx() }
    val mouth = remember { Path() }

    Column(
        modifier
            .graphicsLayer {
                val k = 1 - .04f * press
                scaleX = k
                scaleY = k
            }
            .pointerInput(place) {
                detectTapGestures(
                    onPress = {
                        held = true
                        tryAwaitRelease()
                        held = false
                    },
                    onLongPress = { if (place.count > 0) all() },
                ) { state.enter(place) }
            }
            .clearAndSetSemantics {
                contentDescription = "${place.name}, ${if (album) "album" else "folder"}, " + if (place.count == 0) "empty" else counted(place.count, if (album) "photo" else "file")
                stateDescription = if (on) "All of it picked" else if (part > 0) "${digits(part)} picked" else "Not picked"
                role = Role.Button
                onClick("Open") {
                    state.enter(place)
                    true
                }
                if (place.count > 0) customActions = listOf(CustomAccessibilityAction(if (on) "Put it back" else "Take all ${digits(place.count)}") {
                    all()
                    true
                })
            }
            .drawBehind {
                val round = LibraryPlan.ROUND * density
                val inset = 5 * density * picked
                if (picked > 0) drawRoundRect(paper, cornerRadius = CornerRadius(round))
                mouth.reset()
                mouth.addRoundRect(RoundRect(Rect(Offset(inset, inset), Size(size.width - 2 * inset, size.height - 2 * inset)), CornerRadius(maxOf(0f, round - inset * .7f))))
                clipPath(mouth) {
                    drawRect(Brush.verticalGradient(listOf(back.first, back.second), 0f, lip * 1.1f))
                    peek(peeks.map { (item, shown) -> item to shown.value }, lip, state, paper)
                    front(lip, cloth, hem, print)
                }
            },
    ) {
        Spacer(Modifier.padding(top = 88.dp))
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp)) {
            // As high for a long name in small letters, or it would not stand level with the others.
            Box(Modifier.height(with(room) { 24.sp.toDp() }), contentAlignment = Alignment.CenterStart) {
                Fitted(place.name, 19f, 15f, Modifier.padding(end = 8.dp), type(19f, 22f, 800, print, -.025f))
            }
            Box(Modifier.fillMaxWidth()) {
                BasicText(
                    if (place.count == 0) "Empty" else digits(place.count),
                    Modifier.align(Alignment.CenterStart), style = type(15f, 18f, 500, print.copy(alpha = .82f)),
                )
                // All of it, without opening it.
                if (place.count > 0) Box(
                    Modifier.align(Alignment.CenterEnd).pointerInput(place) { detectTapGestures { all() } }
                        .padding(start = 14.dp, end = 10.dp, top = 11.dp, bottom = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        if (part > 0 && !on) digits(part) else "All",
                        Modifier.graphicsLayer { alpha = 1 - picked.coerceIn(0f, 1f) }.stitched(print.copy(alpha = .7f)), style = type(16f, 19f, 700, print),
                    )
                    Spacer(Modifier.drawBehind {
                        if (picked > 0) {
                            drawCircle(yellowOn(yellow, cloth), 13 * density * picked)
                            val mark = 15 * density * picked
                            sign(Signs.Check, mark, PRINT, center.x - mark / 2, center.y - mark / 2, thick = 3.4f)
                        }
                    })
                }
            }
        }
    }
}

/** On a yellow pocket, at night, the mark is on paper. */
private fun yellowOn(yellow: Color, cloth: Color) = if (yellow == cloth) Color(0xFFFFF7E6) else yellow

@Composable
private fun rememberPeek(state: LibraryState, item: Item): State<ImageBitmap?> {
    val ready = remember(item.key) { mutableStateOf(if (item.tab == Tab.Files) null else state.phone.thumbs.ready(item)) }
    if (remember(ready) { ready.value == null && item.tab != Tab.Files }) LaunchedEffect(ready) { ready.value = state.phone.thumbs.load(item, (113 * state.density).roundToInt()) }
    return ready
}

private val LEANS = listOf(Triple(.5f, .06f, -1.5f), Triple(.24f, .2f, -8f), Triple(.76f, .17f, 7f))

/** Up to three things, the first one in front. */
private fun DrawScope.peek(things: List<Pair<Item, ImageBitmap?>>, lip: Float, state: LibraryState, paper: Color) {
    val wide = size.width * .46f
    for (i in things.indices.reversed()) {
        val (item, picture) = things[i]
        val (x, y, turn) = LEANS[i]
        val left = size.width * x - wide / 2
        val top = lip * y + 4 * density
        rotate(turn, Offset(size.width * x, top + wide / 2)) {
            // A little shade, or they would all be one picture.
            drawRect(Color(0x55000000), Offset(left + 2 * density, top + 2 * density), Size(wide, wide * 1.3f))
            val dye = dyeOf(item.name)
            if (item.tab == Tab.Files) {
                drawRect(Color(dye.cloth), Offset(left, top), Size(wide, wide * 1.3f))
            } else if (picture == null) {
                drawRect(state.tones.of(item)?.let { Color(0xFF000000 or it.toLong()) } ?: paper.copy(alpha = .4f), Offset(left, top), Size(wide, wide * 1.3f))
            } else {
                val w = minOf(picture.width.toFloat(), picture.height / 1.3f)
                val h = w * 1.3f
                drawImage(
                    picture, IntOffset(((picture.width - w) / 2).toInt(), ((picture.height - h) / 2).toInt()), IntSize(w.toInt(), h.toInt()),
                    IntOffset(left.roundToInt(), top.roundToInt()), IntSize(wide.roundToInt(), (wide * 1.3f).roundToInt()), filterQuality = FilterQuality.Low,
                )
            }
        }
    }
}

private val rim = Path()

private fun DrawScope.front(lip: Float, cloth: Color, hem: Color, print: Color) {
    val dip = 7 * density
    fun line(down: Float) = rim.apply {
        reset()
        moveTo(-2f, lip + down - dip)
        quadraticTo(size.width / 2, lip + down + dip, size.width + 2, lip + down - dip)
    }
    line(0f)
    rim.lineTo(size.width + 2, size.height + 2)
    rim.lineTo(-2f, size.height + 2)
    rim.close()
    drawPath(rim, cloth)
    drawPath(line(0f), hem, style = Stroke(1.5f * density))
    drawPath(line(5 * density), print.copy(alpha = .5f), style = Stroke(1.1f * density, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4 * density, 3 * density))))
}

// ---- a finger on the tiles ----

/** Which tile is under the finger, and what it does there. */
@Stable
internal class Painting(val state: LibraryState) {
    /** The tile that is pressed. */
    var on by mutableStateOf<String?>(null)

    /** The last one that was, and how far down it still is. */
    private var last by mutableStateOf<String?>(null)
    private val down = Animatable(0f)

    fun press(key: String) = if (key == last) down.value else 0f

    /** One for all the tiles: there is one finger. */
    suspend fun run(still: Boolean) = snapshotFlow { on }.collectLatest { now ->
        if (now != null && now != last) {
            down.snapTo(0f)
            last = now
        }
        down.animateTo(if (now != null) 1f else 0f, if (still) snap() else spring(.7f, 1400f))
    }

    /** The key of the tile at [at], in the grid's own pixels, or null between them. */
    fun hit(at: Offset): String? {
        val info = state.grid.layoutInfo
        val y = at.y + info.viewportStartOffset
        val seen = info.visibleItemsInfo.firstOrNull {
            at.x >= it.offset.x && at.x <= it.offset.x + it.size.width && y >= it.offset.y && y <= it.offset.y + it.size.height
        } ?: return null
        return seen.key.takeIf { seen.contentType == "tile" } as String?
    }

    /** The tile that is meant while drawing over them, also from between two or from below the last. */
    fun nearest(at: Offset): String? {
        val info = state.grid.layoutInfo
        val y = at.y + info.viewportStartOffset
        val row = info.visibleItemsInfo.filter { it.contentType == "tile" }
        val seen = row.minByOrNull {
            val dy = maxOf(it.offset.y - y, y - it.offset.y - it.size.height, 0f)
            val dx = maxOf(it.offset.x - at.x, at.x - it.offset.x - it.size.width, 0f)
            dy * 1000 + dx
        }
        return seen?.key as String?
    }
}

/**
 * A tap picks. Holding for a moment and then drawing picks all that the
 * finger goes over, and near the edge the tiles go on by themselves.
 */
internal fun Modifier.paint(finger: Painting): Modifier = composed {
    val scope = rememberCoroutineScope()
    val haptic: HapticFeedback = LocalHapticFeedback.current
    val state = finger.state
    pointerInput(finger) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val first = finger.hit(down.position) ?: return@awaitEachGesture
            finger.on = first
            val slop = viewConfiguration.touchSlop
            var tapped = false
            var gone = false
            val held = withTimeoutOrNull(HOLD) {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull
                    if (!change.pressed) {
                        tapped = !change.isConsumed
                        return@withTimeoutOrNull
                    }
                    if (change.isConsumed || (change.position - down.position).getDistance() > slop) {
                        gone = true
                        return@withTimeoutOrNull
                    }
                }
            } == null
            if (!held || tapped || gone) {
                finger.on = null
                if (tapped) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    state.tiles.firstOrNull { it.key == first }?.let(state::toggle)
                }
                return@awaitEachGesture
            }
            finger.on = null
            val before = state.before(first) ?: return@awaitEachGesture
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            var last = first
            var at = down.position
            // The rest of the way does nothing any more, and does not begin to scroll either.
            var over = false
            state.run(before, first)
            fun reach() {
                over = over || before.stroke.isOver(state.tiles)
                if (over) return
                val now = finger.nearest(at) ?: return
                if (now == last) return
                last = now
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                state.run(before, now)
            }
            // Near the top or the bottom it goes on, the faster the nearer.
            val rolling: Job = scope.launch {
                var then = withFrame()
                while (true) {
                    val now = withFrame()
                    val seconds = ((now - then) / 1e9f).coerceAtMost(.05f)
                    then = now
                    val edge = 72.dp.toPx()
                    val low = size.height - state.covered.dp.toPx()
                    val pull = when {
                        at.y < edge -> -((edge - at.y) / edge).coerceAtMost(1.4f)
                        at.y > low - edge -> ((at.y - low + edge) / edge).coerceAtMost(1.4f)
                        else -> 0f
                    }
                    if (pull != 0f && !over) {
                        state.grid.scrollBy(pull * 1100.dp.toPx() * seconds)
                        reach()
                    }
                }
            }
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    event.changes.forEach { it.consume() }
                    if (!change.pressed) break
                    at = change.position
                    reach()
                }
            } finally {
                rolling.cancel()
            }
        }
    }
}

private suspend fun withFrame() = androidx.compose.runtime.withFrameNanos { it }

/** How long a finger rests on a tile before it draws. */
private const val HOLD = 350L

/** [side] dp wider than it is told to be, on both sides. */
internal fun Modifier.layoutWider(side: Float) = layout { measurable, constraints ->
    val more = side.dp.roundToPx()
    val wide = constraints.maxWidth + 2 * more
    val placeable = measurable.measure(constraints.copy(minWidth = wide, maxWidth = wide))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-more, 0) }
}
