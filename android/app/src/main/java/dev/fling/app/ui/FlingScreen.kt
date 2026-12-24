package dev.fling.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import dev.fling.app.FlingViewModel
import dev.fling.app.library.PhonePlaces
import dev.fling.app.sending
import dev.fling.app.ui.browse.Library
import dev.fling.app.ui.browse.LibraryFoot
import dev.fling.app.ui.browse.rememberLibraryState
import dev.fling.app.ui.home.GrabPage
import dev.fling.app.ui.home.Header
import dev.fling.app.ui.home.Home
import dev.fling.app.ui.home.HomeFront
import dev.fling.app.ui.home.Marks
import dev.fling.app.ui.home.Plan
import dev.fling.app.ui.home.Prints
import dev.fling.app.ui.line.LineColours
import dev.fling.app.ui.line.LineSurface
import dev.fling.app.ui.line.rememberLine
import dev.fling.app.ui.line.smooth
import dev.fling.app.ui.line.touchesLine
import dev.fling.app.ui.page.Page
import dev.fling.app.ui.page.PageContent
import kotlin.math.min

/**
 * The app's one screen, which is one pocket. Its lip goes across, what can be
 * thrown stands in it, and what is said about that is on its front. With the
 * lip up the front is a page, and with it down one looks into the pocket: that
 * is the library. What it all does is decided in [Home]; here it is put in its
 * place, and moved along with the lip.
 */
@Composable
fun FlingScreen(vm: FlingViewModel) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val palette = colors
    val still = reducedMotion()
    val prints = remember { Prints(context, density.density) }
    val line = rememberLine(palette.forLine(), prints::numeral)
    val library = rememberLibraryState(vm)
    val home = remember(line) {
        Home(vm, line, prints, PhonePlaces.of(context), library, context, scope).also { it.dark = palette === DarkPalette }
    }

    LaunchedEffect(palette) {
        home.dark = palette === DarkPalette
        line.paint(palette.forLine())
    }
    LaunchedEffect(still) { line.lieFlat(still) }
    LaunchedEffect(home) { home.run() }
    LifecycleResumeEffect(home) {
        // Something may have been allowed, or taken, or chosen while it was away.
        home.look()
        onPauseOrDispose {}
    }
    LifecycleStartEffect(home) { onStopOrDispose { home.putAway() } }
    BackHandler(home.canGoBack) { home.back() }
    // Holding something means you are about to throw it. The screen is not to go to sleep over it.
    KeepAwake(vm.hand.isNotEmpty() || vm.grabbing || vm.sending != null)

    BoxWithConstraints(Modifier.fillMaxSize().background(palette.field).pointerInput(home) {
        awaitPointerEventScope { while (true) if (awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed && !it.previousPressed }) home.touched() }
    }) {
        val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
        val plan = with(density) { Plan(maxWidth.value, maxHeight.value, bars.getTop(this).toDp().value, bars.getBottom(this).toDp().value, fontScale) }
        LaunchedEffect(home, plan) { home.fit(plan) }

        if (home.libraryThere) {
            SideEffect { library.covered = plan.height - plan.down }
            LaunchedEffect(plan) {
                snapshotFlow { ((line.lip?.bare ?: plan.down) - plan.home) / (plan.down - plan.home) }.collect { library.open = it.coerceIn(0f, 1f) }
            }
            Library(
                library, onDone = home::closeLibrary, onClose = home::shut, onWrite = { home.open(Page.Write) },
                Modifier.fillMaxSize().padding(top = plan.up.dp).onGloballyPositioned { library.area = it.boundsInRoot() },
            )
        }
        // It lies over the library, and TalkBack leaves out what is covered by something it can see.
        LineSurface(line, Modifier.fillMaxSize().semantics { hideFromAccessibility() })
        // With the library open only its lip is for the line. What is over that is for what lies there.
        val top = if (home.libraryOpen) plan.down - 29 else 0f
        Box(Modifier.fillMaxSize().padding(top = top.dp).touchesLine(line, top))
        Header(vm, home, plan)
        HomeFront(home, vm, plan)
        Raised(home, vm, plan)
        if (home.libraryThere) {
            val seen by remember(plan) { derivedStateOf { library.open > .4f } }
            if (seen) LibraryFoot(
                library, onDone = home::closeLibrary, onClose = home::shut,
                Modifier.align(Alignment.TopCenter).offset(y = (plan.down + 13).dp).graphicsLayer {
                    translationY = ((line.lip?.y ?: plan.down) - plan.down) * this.density
                    alpha = smooth(.45f, .9f, library.open)
                },
            )
        }
        Marks(home)
    }
}

/** What is on the front of the pocket while its lip is up. It rides the lip, and is there from half way on. */
@Composable
private fun Raised(home: Home, vm: FlingViewModel, plan: Plan) {
    val page = home.printed
    if (page == null && !home.grabThere) return
    val line = home.line
    val lip = { line.lip?.y ?: plan.home }
    val up = { ((plan.home - lip()) / (plan.home - plan.up)).coerceIn(0f, 1f) }
    val density = LocalDensity.current.density
    val pulls = remember(home, plan) { PullsLip(home, density) }
    // From the middle of the raised lip to the bottom edge.
    Box(
        Modifier.offset(y = plan.up.dp).fillMaxWidth().height((plan.height - plan.up).dp).graphicsLayer {
            translationY = (lip() - plan.up) * this.density
            alpha = smooth(.34f, .78f, up())
        },
    ) {
        if (home.grabThere) GrabPage(vm, plan, Modifier.fillMaxSize())
        else if (page != null) PageContent(page, vm, { home.open(it) }, Modifier.fillMaxSize().nestedScroll(pulls).pullsLip(home))
    }
}

/** Where a page does not scroll, it can be pulled down anywhere, with its lip. */
private fun Modifier.pullsLip(home: Home) = pointerInput(home) {
    awaitEachGesture {
        val first = awaitFirstDown(requireUnconsumed = false)
        val speed = VelocityTracker()
        val began = awaitVerticalTouchSlopOrCancellation(first.id) { change, over -> if (over > 0) change.consume() } ?: return@awaitEachGesture
        speed.addPointerInputChange(began)
        val ended = verticalDrag(began.id) {
            speed.addPointerInputChange(it)
            home.drag(it.positionChange().y / density)
            it.consume()
        }
        home.drop(if (ended) speed.calculateVelocity().y / density else 0f)
    }
}

/** A page that is pulled down further than it scrolls takes the lip along. */
private class PullsLip(private val home: Home, private val density: Float) : NestedScrollConnection {
    /** How far it has been taken, in pixels. */
    private var pulled = 0f

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (pulled <= 0 || available.y >= 0) return Offset.Zero
        val back = -min(pulled, -available.y)
        pulled += back
        home.drag(back / density)
        return Offset(0f, back)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput || available.y <= 0) return Offset.Zero
        pulled += available.y
        home.drag(available.y / density)
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (pulled <= 0) return Velocity.Zero
        pulled = 0f
        home.drop(available.y / density)
        return available
    }
}

/** The same colours for what draws the pocket. */
private fun Palette.forLine(): LineColours {
    fun Color.parts() = floatArrayOf(red, green, blue)
    val dark = this === DarkPalette
    return LineColours(
        field.parts(), front.parts(), hem.parts(), stitch.parts(),
        shadow = if (dark) floatArrayOf(0f, 0f, 0f) else floatArrayOf(.137f, .078f, .016f),
        shade = if (dark) .55f else .3f,
    )
}
