package dev.fling.app.ui.browse

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.fling.app.Held
import dev.fling.app.library.Access
import dev.fling.app.library.Place
import dev.fling.app.library.Recent
import dev.fling.app.library.Room
import dev.fling.app.library.Side
import dev.fling.app.share.ShareIntake
import dev.fling.app.ui.colors
import dev.fling.app.ui.page.Fitted
import dev.fling.app.ui.page.Gap
import dev.fling.app.ui.page.Mild
import dev.fling.app.ui.page.Quiet
import dev.fling.app.ui.page.Signs
import dev.fling.app.ui.page.Strong
import dev.fling.app.ui.page.Type
import dev.fling.app.ui.page.Way
import dev.fling.app.ui.page.allowWords
import dev.fling.app.ui.page.rememberAsking
import dev.fling.app.ui.pressable
import dev.fling.app.ui.reducedMotion
import kotlin.math.pow

/**
 * What is in the pocket: the last things on this phone, its photos and
 * albums, its files and folders, and words. It goes from below the header to
 * the bottom edge, behind the lowered lip. What is picked goes to [onDone].
 */
@Composable
fun Library(state: LibraryState, onDone: (List<Held>) -> Unit, onClose: () -> Unit, onWrite: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val asking = rememberAsking(state.side)
    LifecycleResumeEffect(state.shelf) {
        state.look(context)
        onPauseOrDispose { }
    }
    val still = reducedMotion()
    // What is there after another tab or another folder was opened comes up out of the pocket.
    val come = remember { Animatable(1f) }
    LaunchedEffect(state.turned) {
        if (state.turned == 0 || still) return@LaunchedEffect
        come.snapTo(0f)
        come.animateTo(1f, tween(300, easing = { 1 - (1 - it).pow(3.7f) }))
    }
    BackHandler { if (!state.back()) onClose() }

    BoxWithConstraints(modifier.clipToBounds()) {
        val plan = remember(maxWidth, density.fontScale) { LibraryPlan(maxWidth.value, density.fontScale) }
        SideEffect {
            state.plan = plan
            state.density = density.density
        }
        val shut = state.room as? Room.Shut
        val closed = shut != null && state.shelf != Shelves.Text && (state.shelf != Shelves.Recent || state.tiles.isEmpty())
        if (closed) Shut(state, asking.inSettings, asking.ask, onDone, onClose, Modifier.fillMaxSize().padding(top = plan.head.dp, bottom = state.covered.dp))
        else Tiles(state, plan, asking.ask, onWrite, { come.value }, Modifier.fillMaxSize().padding(top = plan.head.dp))
        Head(state, plan, Modifier.graphicsLayer {
            // They come down from under the header, which is in front of nothing else.
            translationY = -(1 - state.open) * size.height * 1.4f
        })
    }
}

// ---- the heading, and the four pages ----

@Composable
private fun Head(state: LibraryState, plan: LibraryPlan, modifier: Modifier) {
    val place = state.place
    Column(modifier.fillMaxWidth().height(plan.head.dp).padding(horizontal = plan.side.dp)) {
        Row(Modifier.fillMaxWidth().height(LibraryPlan.HEADING.dp), verticalAlignment = Alignment.CenterVertically) {
            if (place != null) Way(Signs.Back, "Back", { state.back() }, Modifier.offset(x = (-12).dp))
            Fitted(
                place?.name ?: "Library", if (plan.width < 360) 30f else 36f, 24f,
                Modifier.weight(1f).offset(x = if (place != null) (-8).dp else 0.dp).semantics { heading() },
            )
        }
        if (place != null) TakeAll(state, place) else Tabs(state, plan)
    }
}

/** Four words, and a line under the one that is open. It goes to the next one along the row. */
@Composable
private fun Tabs(state: LibraryState, plan: LibraryPlan) {
    val lefts = remember { mutableStateListOf(0f, 0f, 0f, 0f) }
    val wides = remember { mutableStateListOf(0f, 0f, 0f, 0f) }
    val still = reducedMotion()
    val at by animateFloatAsState(state.shelf.ordinal.toFloat(), if (still) snap() else spring(.84f, 480f, .002f), label = "tab")
    val ink = colors.ink
    Row(
        Modifier.fillMaxWidth().height((plan.head - LibraryPlan.HEADING).dp).drawBehind {
            val from = at.toInt().coerceIn(0, 2)
            val part = at - from
            val x = lefts[from] + (lefts[from + 1] - lefts[from]) * part
            val wide = wides[from] + (wides[from + 1] - wides[from]) * part
            val thick = 3.5f * density
            drawRoundRect(ink, Offset(x, size.height - 6 * density), Size(wide, thick), CornerRadius(thick / 2))
        },
        // On an unfolded phone they stay together.
        horizontalArrangement = if (plan.columns > 3) Arrangement.spacedBy(36.dp) else Arrangement.SpaceBetween,
    ) {
        for (one in Shelves.entries) {
            val on = one == state.shelf
            Box(
                Modifier.height((plan.head - LibraryPlan.HEADING).dp)
                    .onPlaced { lefts[one.ordinal] = it.positionInParent().x + (it.size.width - wides[one.ordinal]) / 2 }
                    .pressable(role = Role.Tab) { state.go(one) }.semantics { selected = on }
                    .widthIn(min = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                // As wide as it is when it is open, or the others would move.
                BasicText(one.title, Modifier.onSizeChanged { wides[one.ordinal] = it.width.toFloat() }.graphicsLayer { alpha = 0f }, style = Type.word().copy(fontWeight = FontWeight(800)), maxLines = 1, softWrap = false)
                BasicText(
                    one.title, maxLines = 1, softWrap = false,
                    style = Type.word().copy(fontWeight = FontWeight(if (on) 800 else 600), color = if (on) colors.ink else colors.soft),
                )
            }
        }
    }
}

@Composable
private fun TakeAll(state: LibraryState, place: Place) {
    if (place.count == 0) return
    val haptic = LocalHapticFeedback.current
    Mild(allWords(state.picks.within(place), place.count)) {
        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
        state.toggle(place)
    }
}

// ---- the tiles ----

@Composable
private fun Tiles(state: LibraryState, plan: LibraryPlan, onAllow: () -> Unit, onWrite: () -> Unit, come: () -> Float, modifier: Modifier) {
    val pockets = state.pockets
    val tiles = state.tiles
    val finger = remember(state) { Painting(state) }
    val still = reducedMotion()
    LaunchedEffect(finger, still) { finger.run(still) }
    val inside = state.place != null
    val nothing = tiles.isEmpty() && pockets.isEmpty()
    // Each grid begins at its own place, and one that is come back to is where it was.
    key(state.grid) {
        // Come back to, it is where it was, and all there at once.
        var step by remember { mutableIntStateOf(if (state.grid.firstVisibleItemIndex > 0) LibraryPlan.STEPS else 0) }
        LaunchedEffect(Unit) { while (step < LibraryPlan.STEPS) withFrameNanos { step++ } }
        val (open, made) = plan.made(step, pockets.size, tiles.size, inside)
        SideEffect {
            state.whole = step >= LibraryPlan.STEPS
        }
        LazyVerticalGrid(
            GridCells.Fixed(plan.columns),
            modifier.padding(horizontal = plan.side.dp).paint(finger),
            state = state.grid,
            contentPadding = PaddingValues(top = LibraryPlan.ABOVE.dp, bottom = (state.covered + 20).dp),
            horizontalArrangement = Arrangement.spacedBy(LibraryPlan.GAP.dp),
            verticalArrangement = Arrangement.spacedBy(LibraryPlan.GAP.dp),
        ) {
            when {
                state.shelf == Shelves.Text -> item("write", { GridItemSpan(maxLineSpan) }) {
                    Strong("Write text or paste a link", Modifier.widthIn(max = 470.dp).padding(bottom = 8.dp), onClick = onWrite)
                }
                inside -> {}
                (state.room as? Room.Open)?.access == Access.Some && state.shelf != Shelves.Files ->
                    item("more", { GridItemSpan(maxLineSpan) }) { Partly("Only selected photos", "Choose more", onAllow) }
                state.room is Room.Shut && state.shelf == Shelves.Recent ->
                    item("more", { GridItemSpan(maxLineSpan) }) { Partly("Your photos are not in here", allowWords(Side.Photos, false), onAllow) }
            }
            if (pockets.isNotEmpty()) {
                // On a page they are above the newest things. In a folder they are what there is.
                if (!inside) item("pockets", { GridItemSpan(maxLineSpan) }) {
                    LazyRow(
                        Modifier.layoutWider(plan.side).graphicsLayer { translationY = (1 - come()) * 44 * density }, contentPadding = PaddingValues(horizontal = plan.side.dp),
                        horizontalArrangement = Arrangement.spacedBy(LibraryPlan.GAP.dp),
                    ) { items(open, key = { pockets[it].key }) { Pouch(state, pockets[it], Modifier.width(plan.pouch.dp)) } }
                } else {
                    items(open, key = { pockets[it].key }, contentType = { "pocket" }) { at ->
                        Pouch(state, pockets[at], Modifier.graphicsLayer { translationY = (1 - come()) * (44 + at / plan.columns % 8 * 26) * density })
                    }
                    // What lies loose in the folder begins on a line of its own.
                    if (made > 0) items((plan.columns - pockets.size % plan.columns) % plan.columns, key = { "air $it" }, contentType = { "air" }) {}
                }
            }
            items(made, key = { tiles[it].key }, contentType = { "tile" }) { at ->
                Tile(state, finger, tiles[at], at, plan, come)
            }
            if (nothing && state.room !is Room.Loading) item("nothing", { GridItemSpan(maxLineSpan) }) { Nothing(state.shelf, inside) }
        }
    }
}

@Composable
private fun Partly(what: String, more: String, onMore: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicText(what, Modifier.weight(1f), style = Type.note())
        Quiet(more, onClick = onMore)
    }
}

@Composable
private fun Nothing(shelf: Shelves, inside: Boolean) {
    // On the Text page the button above says all there is to say.
    if (shelf == Shelves.Text) return
    BasicText(
        when {
            inside -> "Nothing in here"
            shelf == Shelves.Photos -> "No photos yet"
            shelf == Shelves.Files -> "No files yet"
            else -> "Nothing here yet"
        },
        Modifier.fillMaxWidth().padding(top = 72.dp), style = Type.name().copy(textAlign = TextAlign.Center),
    )
}

/** Fling may not look. There is always a way without letting it. */
@Composable
private fun Shut(state: LibraryState, inSettings: Boolean, onAllow: () -> Unit, onDone: (List<Held>) -> Unit, onClose: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val files = state.side == Side.Files
    val one = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) onDone(ShareIntake.fromUris(context, it)) }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) {
            state.onFolder(tree)
            onClose()
        }
    }
    Column(modifier.padding(horizontal = state.plan.side.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        BasicText(
            "Only ${if (files) "files" else "photos"} you send leave this phone.",
            Modifier.widthIn(max = 280.dp), style = Type.copy().copy(textAlign = TextAlign.Center),
        )
        Gap(22.dp)
        Strong(allowWords(state.side, inSettings), Modifier.widthIn(max = 280.dp), onClick = onAllow)
        Gap(12.dp)
        Row(horizontalArrangement = Arrangement.spacedBy(26.dp)) {
            Quiet("Pick one") { one.launch(if (files) arrayOf("*/*") else arrayOf("image/*", "video/*")) }
            if (files) Quiet("Choose a folder") { folder.launch(null) }
        }
    }
}

// ---- under the lip ----

/** What is on the front of the pocket while its lip is down: the way out, and what was picked. */
@Composable
fun LibraryFoot(state: LibraryState, onDone: (List<Held>) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val some by remember(state) { derivedStateOf { state.count > 0 } }
    val still = reducedMotion()
    val up by animateFloatAsState(if (some) 1f else 0f, if (still) snap() else spring(.62f, 620f), label = "done")
    Row(
        modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = state.plan.side.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
    ) {
        Quiet(if (some) "Clear" else "Cancel") { if (some) state.clear() else onClose() }
        // There is nothing to be done with until something is picked. Then it comes up out of the edge.
        Box(Modifier.graphicsLayer {
            translationY = (1 - up) * (size.height + 60 * density)
            // On a tall edge "out of sight below" would still be in sight.
            alpha = (up * 3).coerceIn(0f, 1f)
        }) {
            // It goes away with the number it had.
            var last by remember { mutableStateOf(1) }
            if (some) last = state.count
            Strong(doneWords(last), Modifier.widthIn(min = 128.dp, max = 190.dp), enabled = some) { onDone(state.taken()) }
        }
    }
}
