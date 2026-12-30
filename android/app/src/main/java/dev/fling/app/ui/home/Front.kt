package dev.fling.app.ui.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.fling.app.FlingViewModel
import dev.fling.app.Standing
import dev.fling.app.landing
import dev.fling.app.sending
import dev.fling.app.ui.Landing
import dev.fling.app.ui.colors
import dev.fling.app.ui.line.smooth
import dev.fling.app.ui.page.Fitted
import dev.fling.app.ui.page.Named
import dev.fling.app.ui.page.Page
import dev.fling.app.ui.page.Sign
import dev.fling.app.ui.page.Signs
import dev.fling.app.ui.page.stitched
import dev.fling.app.ui.page.type
import dev.fling.app.ui.page.wash
import dev.fling.app.ui.pressable
import dev.fling.app.ui.reducedMotion
import kotlinx.coroutines.delay

// What is written at home: above the pocket, where things go, and on its
// front, what is in it. What is on the front rides the lip.

// ---- the header --------------------------------------------------------------------

/** Where things go, how they land there, and the night. */
@Composable
fun Header(vm: FlingViewModel, home: Home, plan: Plan, modifier: Modifier = Modifier) {
    // An address that nobody has answered at yet is not a computer.
    val on = vm.facing?.takeIf { vm.isKnown(it) || vm.standing(it) == Standing.Unpaired }
    val name = on?.name ?: "Computer"
    val landing = Landing.of(vm.landing)?.title
    val measurer = rememberTextMeasurer()
    val screen = LocalDensity.current
    val letters = @Composable { size: Float -> type(size, size * 1.1f, 800, colors.ink, -.035f) }
    val ink = letters(22f)
    val side = if (plan.narrow) 16f else 22f
    val fit = remember(name, landing, plan, ink) {
        fun wide(text: String, size: Float) = measurer.measure(text, ink.copy(fontSize = size.sp), maxLines = 1, softWrap = false).size.width / screen.density
        heading(plan.width - side - DISC - if (landing != null) 4 else 0, { wide(name, it) }, { if (landing == null) 0f else wide(landing, it) })
    }
    val style = letters(fit.size)
    val note = type(14f, 19f, 570, colors.soft)
    // Something may still land on one that is not the one that is written here.
    val landed = justLanded(vm) && vm.landed?.on === on
    // With nothing in the hand it stands in the pocket itself, and says how far it is.
    val going = on != null && vm.sending?.on === on && vm.hand.isNotEmpty()
    val dip = remember { Animatable(0f) }
    val still = reducedMotion()
    LaunchedEffect(landed) {
        // It is hit there as well.
        if (landed && !still) dip.animateTo(0f, keyframes {
            durationMillis = 320
            4.5f at 90
        })
    }
    // How things land is only known while the computer answers.
    var lately by remember { mutableStateOf(landing.orEmpty()) }
    if (landing != null) lately = landing
    val known = animateFloatAsState(if (landing != null) 1f else 0f, if (still) snap() else tween(160), label = "landing")
    val lands by remember { derivedStateOf { known.value > 0f } }
    Row(
        modifier.offset(y = plan.head.dp).fillMaxWidth().height(plan.headHeight.dp).padding(start = side.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier.widthIn(max = fit.room.coerceAtLeast(60f).dp).fillMaxHeight()
                .pressable { home.toggle(if (vm.computers.any(vm::isKnown)) Page.Computers else Page.Meet) }
                .graphicsLayer { translationY = dip.value * density }
                .semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.Center,
        ) {
            Named(name, style)
            Replaced(statusOf(on?.let(vm::standing), landed, going), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                BasicText(it, style = note, maxLines = 1, softWrap = false)
            }
        }
        Box(Modifier.weight(1f))
        if (lands) Column(
            Modifier.fillMaxHeight().pressable { home.toggle(Page.Landing) }.graphicsLayer { alpha = known.value }
                .semantics(mergeDescendants = true) { contentDescription = "Landing, $lately" },
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.End,
        ) {
            Replaced(lately, Modifier) { BasicText(it, style = style, maxLines = 1, softWrap = false) }
            // An empty line keeps the two names beside each other.
            BasicText(if (fit.explains) "Landing" else "", style = note, maxLines = 1, softWrap = false)
        }
        Box(
            Modifier.width(DISC.dp).fillMaxHeight().pressable(role = Role.Switch) { vm.goDark(!vm.dark) }
                .semantics {
                    contentDescription = "Dark"
                    stateDescription = if (vm.dark) "On" else "Off"
                },
            contentAlignment = Alignment.CenterStart,
        ) { Sign(Signs.Disc, 22.dp, colors.ink, Modifier.offset(x = 16.dp)) }
    }
}

/** One word goes, and only then the next one comes. They are never to be seen through each other. */
@Composable
private fun Replaced(text: String, modifier: Modifier, content: @Composable (String) -> Unit) {
    var shown by remember { mutableStateOf(text) }
    val seen = remember { Animatable(1f) }
    val still = reducedMotion()
    LaunchedEffect(text) {
        if (text != shown && !still) seen.animateTo(0f, tween(70))
        shown = text
        if (still) seen.snapTo(1f) else seen.animateTo(1f, tween(90))
    }
    Box(modifier.graphicsLayer { alpha = seen.value }) { content(shown) }
}

/** The disc is 22 wide, 16 from the name beside it and as far from the edge as the other side is. */
private const val DISC = 60f

/** True for as long as it takes to read it. */
@Composable
private fun justLanded(vm: FlingViewModel): Boolean {
    var seen by remember { mutableStateOf(vm.landed) }
    val now = vm.landed
    LaunchedEffect(now) {
        if (now === seen) return@LaunchedEffect
        delay(1620)
        seen = now
    }
    return now !== seen
}

// ---- the front ---------------------------------------------------------------------

/** How far the lip is from where it is at home, in dp, and how much of what is written there is still to be seen. */
private fun Home.moved(plan: Plan) = (line.lip?.bare ?: plan.home) - plan.home

/** How far down it is held by what stands in the pocket. */
private val Home.load get() = line.lip?.load ?: 0f

private fun Home.seen(plan: Plan): Float {
    val moved = moved(plan)
    return when {
        moved < 0 -> 1 - smooth(.05f, .32f, -moved / (plan.home - plan.up))
        libraryThere -> 1 - smooth(.05f, .4f, moved / (plan.down - plan.home))
        else -> 1f
    }
}

@Composable
fun BoxScope.HomeFront(home: Home, vm: FlingViewModel, plan: Plan) {
    // Out of sight it is out of reach. While Receive is held it stays, or nobody would hear that it was let go of.
    val there by remember(home, plan) { derivedStateOf { home.seen(plan) > 0f || home.grab } }
    if (!there) return
    val front = home.front
    PrintNode(home, plan)
    if (home.showsNothing) Empty(home, plan, front)
    val rides = Modifier.graphicsLayer {
        translationY = (home.moved(plan) + home.load) * density
        alpha = home.seen(plan)
    }
    val wide = (plan.width - 32).coerceAtMost(plan.most).dp
    Column(
        Modifier.align(Alignment.TopCenter).offset(y = (plan.home + plan.words).dp).width(if (front.third is Third.Bar) wide else (plan.width - 50).coerceAtMost(560f).dp).then(rides),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val title = type(26f, 31f, 800, colors.ink, -.027f)
        // The print says all of this already, to somebody who listens.
        val thing = home.thing
        fun heard(it: Boolean) = if (it) Modifier.semantics { hideFromAccessibility() } else Modifier
        if (home.showsNothing) Box(Modifier.heightIn(min = 31.dp)) else Row(
            heard(thing != null && front.title == titleOf(thing) && front.percent.isEmpty()), horizontalArrangement = Arrangement.Center,
        ) {
            Named(front.title, title, Modifier.weight(1f, fill = false))
            if (front.percent.isNotEmpty()) BasicText(" ${front.percent}", style = title.copy(fontFeatureSettings = "tnum"), maxLines = 1, softWrap = false)
        }
        val notice = vm.notice ?: vm.end?.words
        val note = if (home.showsNothing && notice == null) "" else front.note
        // With nothing to say about several there is no hole where it would be.
        if (note.isNotEmpty() || home.showsNothing || home.chosen.isEmpty()) BasicText(
            note,
            Modifier.padding(top = 3.dp).then(heard(thing != null && front.note == noteOf(thing))).semantics { if (notice != null) liveRegion = LiveRegionMode.Polite },
            style = type(17f, 23f, 570, colors.soft).copy(textAlign = TextAlign.Center), maxLines = 2, minLines = 1,
        )
        ThirdLine(front.third, home, Modifier.padding(top = (18 - 12).dp))
    }
    val sides = sidesOf(front, plan)
    Row(
        Modifier.align(Alignment.BottomCenter).padding(bottom = plan.foot.dp).width(if (front.right == null) wide else plan.across.dp).height(plan.row.dp).graphicsLayer {
            val moved = home.moved(plan)
            // Pulled at, the lip takes the row along only a little. It would be off the screen.
            translationY = (home.load * .34f + if (moved > 0 && !home.libraryThere) moved * .34f else moved) * density
            alpha = home.seen(plan)
        },
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        front.left?.let { Side(it, sides, home, vm, Modifier.padding(end = AIR.dp), front.busy) } ?: front.right?.let { Spacer(Modifier.weight(1f)) }
        front.main?.let { Main(it, front.mainLabel, plan.button, home, front.busy) }
        front.right?.let { Side(it, sides, home, vm, Modifier.padding(start = AIR.dp)) }
    }
}

@Composable
private fun ThirdLine(third: Third, home: Home, modifier: Modifier) {
    Box(modifier.fillMaxWidth().height(44.dp), contentAlignment = Alignment.Center) {
        when (third) {
            Third.Nothing -> {}
            is Third.Says -> BasicText(
                third.text, if (third.counts) Modifier.semantics { hideFromAccessibility() } else Modifier,
                style = type(16f, 20f, 520, colors.soft).copy(fontFeatureSettings = "tnum", textAlign = TextAlign.Center),
                maxLines = 1, softWrap = false,
            )
            is Third.Does -> Box(Modifier.heightIn(min = 48.dp).widthIn(min = 72.dp).pressable { home.act(third.act) }, contentAlignment = Alignment.Center) {
                BasicText(third.label, Modifier.stitched(colors.stitch), style = type(17f, 20f, 700, colors.ink), maxLines = 1, softWrap = false)
            }
            is Third.Bar -> {
                val part by animateFloatAsState(third.percent / 100f, if (reducedMotion()) snap() else spring(1f, 120f), label = "sent")
                val ink = colors.ink
                val wash = colors.wash
                Box(Modifier.fillMaxWidth().height(10.dp).drawBehind {
                    val round = CornerRadius(size.height / 2)
                    drawRoundRect(wash, cornerRadius = round)
                    drawRoundRect(ink, size = Size((size.width * part).coerceAtLeast(size.height), size.height), cornerRadius = round)
                }.semantics { contentDescription = "${third.percent} percent" })
            }
        }
    }
}

@Composable
private fun RowScope.Main(act: Act, label: String, weight: Float, home: Home, busy: Boolean) {
    Box(
        Modifier.weight(weight).fillMaxHeight().waits(busy).pressable(enabled = !busy) { home.act(act) }.background(colors.ink, CircleShape).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Fitted(label, 24f, 14f, style = type(24f, 26f, 800, colors.front, -.03f)) }
}

/** It is pale while what it does is being done. */
@Composable
private fun Modifier.waits(busy: Boolean): Modifier {
    val seen = animateFloatAsState(if (busy) .42f else 1f, if (reducedMotion()) snap() else tween(120), label = "waits")
    return graphicsLayer { alpha = seen.value }
}

/** How large the words beside the button are. Both the same, and neither touches it. */
@Composable
private fun sidesOf(front: Front, plan: Plan): Float {
    val measurer = rememberTextMeasurer()
    val style = type(SIDE, 18f, 710, colors.ink)
    val density = LocalDensity.current
    return remember(front.left, front.right, front.main, plan, style, density) {
        val room = (plan.across / (2 + if (front.main == null) 0f else plan.button) - AIR - 14) * density.density
        val words = listOfNotNull(front.left, front.right)
        generateSequence(SIDE) { it - .5f }.first { size ->
            size <= 12f || words.all { measurer.measure(it.label, style.copy(fontSize = size.sp), softWrap = false, maxLines = 1).size.width <= room }
        }
    }
}

private const val SIDE = 17f

/** They stand this much closer to the edge than to the button, which is the heavier neighbour. */
private const val AIR = 4f

@Composable
private fun RowScope.Side(act: Act, size: Float, home: Home, vm: FlingViewModel, modifier: Modifier, busy: Boolean = false) {
    val press = if (act == Act.Receive) Modifier.receives(home, vm) else Modifier.waits(busy).pressable(enabled = !busy) { home.act(act) }
    Box(Modifier.weight(1f).fillMaxHeight().then(press).then(modifier), contentAlignment = Alignment.Center) {
        BasicText(act.label, style = type(size, 20f, 710, colors.ink), maxLines = 1, softWrap = false)
    }
}

/**
 * Tapped, the clipboard of the computer comes. Held, the phone points at
 * something there, or with motion off the thumb, and letting go takes it. A screen reader cannot
 * hold and point at the same time, and has a page for that.
 */
private fun Modifier.receives(home: Home, vm: FlingViewModel): Modifier = composed {
    var down by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (down) .94f else 1f, spring(dampingRatio = .7f, stiffness = 900f), label = "receive")
    // Leaving the screen in the middle of it ends the grab.
    DisposableEffect(home) { onDispose { if (home.grab) home.grabUp(false) } }
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .pointerInput(home) {
            awaitEachGesture {
                val first = awaitFirstDown()
                first.consume()
                down = true
                try {
                    val tapped = try {
                        withTimeout(HOLD) { waitForUpOrCancellation() }?.also { it.consume() }
                    } catch (_: PointerEventTimeoutCancellationException) {
                        null.also { hold(home, vm, first.id) }
                    }
                    if (tapped != null) home.act(Act.Receive)
                } finally {
                    down = false
                }
            }
        }
        .semantics(mergeDescendants = true) {
            role = Role.Button
            onClick("receive the clipboard") {
                home.act(Act.Receive)
                true
            }
            customActions = listOf(CustomAccessibilityAction("Pick from the screen") {
                home.open(Page.Receive)
                true
            })
        }
}

private suspend fun AwaitPointerEventScope.hold(home: Home, vm: FlingViewModel, id: PointerId) {
    if (!home.grabDown()) return
    var lifted = false
    // The button goes up with the lip and out from under the finger. So how far
    // the finger went is added up from step to step, and never measured from
    // where it is on the button.
    var slid = Offset.Zero
    try {
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == id } ?: break
            if (!change.pressed) {
                // Android may take the finger away, which nobody has lifted then.
                lifted = !change.isConsumed
                break
            }
            slid += change.positionChange()
            vm.grabDrag(slid.x / density, slid.y / density)
            change.consume()
        }
    } finally {
        home.grabUp(lifted)
    }
}

/** After so many milliseconds a press on Receive is a hold. */
private const val HOLD = 290L

// ---- nothing, and what cannot be seen ------------------------------------------------

@Composable
private fun BoxScope.Empty(home: Home, plan: Plan, front: Front) {
    val from = plan.head + plan.headHeight
    Column(
        Modifier.align(Alignment.TopCenter).offset(y = from.dp).width((plan.width - 48).dp).height((plan.home - 20 - from).dp)
            .graphicsLayer { alpha = home.seen(plan) },
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BasicText(front.title, style = type(29f, 31f, 800, colors.ink, -.035f).copy(textAlign = TextAlign.Center))
    }
}

/** The print in front, for a screen reader: what it is, and as actions what a finger can do with it. */
@Composable
private fun PrintNode(home: Home, plan: Plan) {
    if (home.thing == null) return
    Box(
        Modifier.offset(((plan.width - plan.print) / 2).dp, (plan.home - plan.print).dp).size(plan.print.dp, plan.print.dp).semantics {
            contentDescription = home.spoken
            if (home.isChosen) stateDescription = "Selected"
            if (home.canChoose) onClick(if (home.isChosen) "leave out" else "select") {
                home.choose()
                true
            }
            customActions = buildList {
                fun can(label: String, what: () -> Unit) = add(CustomAccessibilityAction(label) { what(); true })
                can("Fling") { home.fling() }
                if (home.several) {
                    can("Next") { home.turn(1) }
                    can("Previous") { home.turn(-1) }
                }
            }
        },
    )
}

/** So high a print has to be lifted before it is thrown: a few stitches at each side. */
@Composable
fun Marks(home: Home) {
    var y by remember { mutableStateOf(0f) }
    home.mark?.let { y = it }
    val seen by animateFloatAsState(if (home.mark != null) 1f else 0f, tween(120), label = "marks")
    if (seen == 0f) return
    val stitch = colors.stitch
    Box(Modifier.fillMaxSize().drawBehind {
        val dash = PathEffect.dashPathEffect(floatArrayOf(6 * density, 5 * density))
        for (x in listOf(0f, size.width - 35 * density)) {
            drawLine(stitch, Offset(x, y * density), Offset(x + 35 * density, y * density), 1.8f * density, pathEffect = dash, alpha = seen)
        }
    })
}

// ---- Receive, held --------------------------------------------------------------------

/**
 * While somebody points at the computer they look at that, and not at the
 * phone. So there is one thing here, large enough for the corner of an eye.
 */
@Composable
fun GrabPage(vm: FlingViewModel, plan: Plan, modifier: Modifier = Modifier) {
    // What was let go of stays to be read while the lip comes down.
    var last by remember { mutableStateOf("") }
    val away = vm.grabOffDesk
    if (vm.grabbing) last = if (away) "" else grabWords(vm.grabTarget?.kind, vm.grabTarget?.label)
    Column(
        modifier.padding(horizontal = 24.dp).padding(bottom = plan.foot.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (last.isNotEmpty()) Fitted(last, 44f, 24f)
        BasicText(
            when {
                away -> "Let go to leave it."
                vm.grabByPointing -> "Turn the phone to aim. Let go to take it."
                else -> "Slide to aim. Let go to take it."
            },
            Modifier.padding(top = 12.dp), style = type(17f, 23f, 520, colors.soft).copy(textAlign = TextAlign.Center),
        )
    }
}
