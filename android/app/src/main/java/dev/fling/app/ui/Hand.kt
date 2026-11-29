package dev.fling.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.fling.app.Departure
import dev.fling.app.FlingViewModel
import dev.fling.app.Held
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

// ---- how the card moves on the phone --------------------------------------------
// DESIGN.md gives the reasons for these. The PC's matching numbers are at the
// top of pc/src/overlay/overlay.ts.

/** How far the card leans with the phone, in degrees at full tilt. */
private const val LEAN_DEGREES = 9f

/** A thrown card leaves in this long: gentlest flick, hardest flick. */
private const val LEAVE_SLOWEST_MS = 300
private const val LEAVE_FASTEST_MS = 190

/** How much a thrown card stretches along its travel, and narrows. */
private const val STRETCH_LONG = 0.12f
private const val STRETCH_NARROW = 0.06f

/** Dragging the card: speeds, in pixels per second, that count as a fling. */
private const val SWIPE_FLING_SPEED = 1400f
private const val SWIPE_FULL_SPEED = 6000f

/**
 * The middle of the screen: the card in hand, or the outline where one goes.
 */
@Composable
fun Hand(vm: FlingViewModel, onPick: () -> Unit, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        // One size rule for both screens of a Fold: as wide as the space
        // allows up to 340dp, so the inner screen just has more room around it.
        val cardWidth = min(maxWidth.value - 56f, 340f).dp
        val tallest = maxHeight - 16.dp

        val top = vm.hand.firstOrNull()
        val aspect = top?.let { rememberAspect(it) }
        // A picture's card follows the picture, within sensible limits.
        val wanted = if (aspect != null) cardWidth / aspect.coerceIn(0.7f, 1.6f) else cardWidth * 1.18f
        val cardHeight = if (wanted > tallest) tallest else wanted

        if (top == null && vm.departing.isEmpty()) {
            EmptyHand(vm, onPick, Modifier.size(cardWidth, cardWidth * 1.18f))
        }

        // The cards underneath the top one show as edges peeking out below it.
        val behind = min(vm.hand.size - 1, 2)
        for (depth in behind downTo 1) {
            Box(
                Modifier
                    .size(cardWidth, cardHeight)
                    .graphicsLayer {
                        translationY = depth * 12.dp.toPx()
                        scaleX = 1f - depth * 0.05f
                        scaleY = 1f - depth * 0.05f
                        alpha = 1f - depth * 0.3f
                    }
                    .clip(CardShape)
                    .background(colors.card),
            )
        }

        if (top != null) {
            // key() gives each card its own animation state, so a new card
            // enters fresh instead of inheriting the last one's position.
            key(top.key) {
                HeldCard(vm, top, cardWidth, cardHeight)
            }
        }

        for (departure in vm.departing) {
            key(departure.id) {
                DepartingCard(departure, cardWidth, cardHeight) { vm.departureFinished(departure) }
            }
        }
    }
}

/**
 * The dashed outline shown when nothing is held.
 *
 * Dragging it downward is the touch version of the pull gesture, the same
 * way dragging a card upward is the touch version of a flick. Tapping it
 * opens Android's file picker, so something can be put in hand without
 * leaving the app.
 */
@Composable
private fun EmptyHand(vm: FlingViewModel, onPick: () -> Unit, modifier: Modifier) {
    val reaching = vm.reaching
    val onPull = vm::pull
    val outline = colors.fieldSunk
    val scope = rememberCoroutineScope()
    val drag = remember { Animatable(0f) }
    val pullDistance = with(LocalDensity.current) { 72.dp.toPx() }

    Box(
        modifier
            // It follows the finger at half speed, like something on elastic.
            .graphicsLayer { translationY = drag.value * 0.5f }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = !reaching && !vm.grabbing,
                onClickLabel = "Pick a file to throw",
                onClick = onPick,
            )
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { delta ->
                    scope.launch { drag.snapTo((drag.value + delta).coerceAtLeast(0f)) }
                },
                onDragStopped = { velocity ->
                    if (drag.value > pullDistance || velocity > SWIPE_FLING_SPEED) onPull()
                    drag.animateTo(0f, spring(dampingRatio = 0.6f, stiffness = 300f), initialVelocity = velocity)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRoundRect(
                color = outline,
                cornerRadius = CornerRadius(28.dp.toPx()),
                style = Stroke(width = 2.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(), 9.dp.toPx()))),
            )
        }
        Column(Modifier.padding(horizontal = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Label(if (reaching) "Reaching…" else "Nothing in hand.", Type.heading, colors.ink, align = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Label(
                when {
                    reaching && vm.reachingForGrab -> "Bringing it over from ${vm.reachingName}."
                    reaching -> "Asking ${vm.reachingName} for its clipboard."
                    else -> "Tap here to pick a file, or share to Fling from any app."
                },
                Type.small, colors.inkSoft, align = TextAlign.Center,
            )
        }
    }
}

/**
 * The top card. It leans with the phone, can be dragged, and drops or
 * fades in when it first appears.
 */
@Composable
private fun HeldCard(vm: FlingViewModel, item: Held, width: Dp, height: Dp) {
    val scope = rememberCoroutineScope()
    val still = reducedMotion()
    val screenHeight = LocalWindowInfo.current.containerSize.height.toFloat()
    val heightPx = with(LocalDensity.current) { height.toPx() }

    // 0 while arriving, 1 at rest. A spring, so it settles with a small bounce.
    val arrival = remember { Animatable(if (still) 1f else 0f) }
    LaunchedEffect(Unit) {
        arrival.animateTo(1f, spring(dampingRatio = 0.68f, stiffness = 300f))
    }

    // How far the finger has dragged it up or down.
    val drag = remember { Animatable(0f) }

    // A refused throw makes the card shake its head.
    val shake = remember { Animatable(0f) }
    LaunchedEffect(vm.refusals) {
        if (vm.refusals > 0 && !still) {
            shake.animateTo(0f, keyframes {
                durationMillis = 320
                -14f at 50
                12f at 120
                -8f at 190
                5f at 250
            })
        }
    }

    // The lean follows the sensors through a soft spring, which also hides
    // the steps between sensor readings.
    val leanSide by animateFloatAsState((-vm.tiltRight * 1.6f).coerceIn(-1f, 1f) * LEAN_DEGREES, spring(stiffness = 120f), label = "lean side")
    val leanBack by animateFloatAsState((vm.tiltBack * 2.2f).coerceIn(-1f, 1f) * LEAN_DEGREES, spring(stiffness = 120f), label = "lean back")

    Box(
        Modifier
            .size(width, height)
            .graphicsLayer {
                val a = arrival.value
                if (item.fromPc) {
                    // Pulled from the PC: it drops in from above the screen.
                    translationY = (a - 1f) * (screenHeight * 0.75f) + drag.value
                } else {
                    // Shared from an app: it is set down, rising a little into place.
                    translationY = (1f - a) * 28.dp.toPx() + drag.value
                    alpha = a.coerceIn(0f, 1f)
                    scaleX = 0.94f + 0.06f * a
                    scaleY = 0.94f + 0.06f * a
                }
                translationX = shake.value
                if (!still) {
                    rotationY = leanSide
                    rotationX = leanBack
                    cameraDistance = 14f * density
                }
            }
            .shadow(elevation = 18.dp, shape = CardShape, clip = false)
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { delta ->
                    // The card tracks the finger one to one.
                    scope.launch { drag.snapTo(drag.value + delta) }
                },
                onDragStopped = { velocity ->
                    val thrown = drag.value < -heightPx * 0.3f || velocity < -SWIPE_FLING_SPEED
                    val putDown = drag.value > heightPx * 0.3f || velocity > SWIPE_FLING_SPEED
                    when {
                        thrown -> {
                            // A fast release is a hard throw. Speed, not
                            // distance: a quick short flick should count.
                            val strength = ((-velocity - SWIPE_FLING_SPEED) / (SWIPE_FULL_SPEED - SWIPE_FLING_SPEED)).coerceIn(0f, 1f)
                            vm.throwBySwipe(strength, startOffset = drag.value)
                            // Still here means the throw was refused.
                            drag.animateTo(0f, spring(dampingRatio = 0.7f, stiffness = 380f), initialVelocity = velocity)
                        }
                        putDown -> {
                            drag.animateTo(screenHeight, tween(220, easing = EaseOut))
                            vm.putDown(item)
                        }
                        // Not far or fast enough: back to the middle, keeping
                        // the speed it was let go with.
                        else -> drag.animateTo(0f, spring(dampingRatio = 0.7f, stiffness = 380f), initialVelocity = velocity)
                    }
                },
            )
            .semantics { contentDescription = "Held item. Swipe up to throw, down to put away, or use the buttons below." },
    ) {
        CardFace(item, Modifier.fillMaxSize())
    }
}

/** A thrown card on its way off the top of the screen. */
@Composable
private fun DepartingCard(departure: Departure, width: Dp, height: Dp, onGone: () -> Unit) {
    val still = reducedMotion()
    val screenHeight = LocalWindowInfo.current.containerSize.height.toFloat()
    val progress = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        if (!still) {
            val duration = (LEAVE_SLOWEST_MS + (LEAVE_FASTEST_MS - LEAVE_SLOWEST_MS) * departure.strength).toInt()
            // Linear: a thrown thing is at full speed the moment it leaves
            // the hand, and it is off the screen before it could slow down.
            progress.animateTo(1f, tween(duration, easing = LinearEasing))
        }
        onGone()
    }

    Box(
        Modifier
            .size(width, height)
            .graphicsLayer {
                val t = progress.value
                translationY = departure.startOffset - t * screenHeight * 1.15f
                // The stretch builds over the first third of the flight.
                val stretch = sin(min(1f, t * 3f) * PI.toFloat() / 2f) * (0.6f + 0.4f * departure.strength)
                scaleY = 1f + STRETCH_LONG * stretch
                scaleX = 1f - STRETCH_NARROW * stretch
                if (still) alpha = 0f
            }
            .shadow(elevation = 18.dp, shape = CardShape, clip = false),
    ) {
        CardFace(departure.item, Modifier.fillMaxSize())
    }
}
