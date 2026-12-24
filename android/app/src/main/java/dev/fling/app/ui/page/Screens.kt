package dev.fling.app.ui.page

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.fling.app.motion.DeskPoint
import dev.fling.app.net.PcDisplay
import dev.fling.app.ui.DeskFit
import dev.fling.app.ui.colors
import dev.fling.app.ui.reducedMotion
import dev.fling.app.ui.screenName

/** How wide the box around [screens] is for its height. A monitor nobody has told us about is an ordinary one. */
internal fun shapeOf(screens: List<PcDisplay>): Float {
    if (screens.isEmpty()) return 1.6f
    val w = screens.maxOf { it.x + it.width } - screens.minOf { it.x }
    val h = screens.maxOf { it.y + it.height } - screens.minOf { it.y }
    return w.toFloat() / h
}

/** Whether nothing stands right under the monitor at [at], so that there is room for its foot. */
internal fun hasFoot(screens: List<PcDisplay>, at: Int): Boolean {
    val one = screens[at]
    return screens.none { it !== one && it.y >= one.y + one.height - 8 && it.x < one.x + one.width && one.x < it.x + it.width }
}

private val UNKNOWN = listOf(PcDisplay(0, 0, 0, 1600, 1000, 1.0, true))

/**
 * The monitors of a computer as they stand on the desk: switched [on], or only
 * their frames. The dot is where things land. [ring] is on the one that is
 * being aimed at.
 */
@Composable
internal fun Screens(
    screens: List<PcDisplay>,
    on: Boolean,
    modifier: Modifier = Modifier,
    large: Boolean = false,
    spot: DeskPoint? = null,
    ring: Int? = null,
    /** A finger on them, in desktop pixels. */
    onTouch: ((DeskPoint) -> Unit)? = null,
) {
    val shown = screens.ifEmpty { UNKNOWN }
    val ink = colors.ink
    val soft = colors.soft
    val front = colors.front
    val still = reducedMotion()
    val touched by rememberUpdatedState(onTouch)
    val lit by animateFloatAsState(if (on) 1f else 0f, if (still) snap() else tween(180), label = "on")
    val aim = ring?.let { shown.getOrNull(it) }
    // It goes from one monitor to the next, and to where it was tapped.
    val goal = aim?.let { Offset(it.centerX, it.centerY) } ?: spot?.let { Offset(it.x, it.y) }
    val dot = remember { Animatable(goal ?: Offset.Zero, Offset.VectorConverter) }
    var seen by remember { mutableStateOf(goal != null) }
    LaunchedEffect(goal) {
        // One that was not there before has come from nowhere.
        if (goal != null) if (still || !seen) dot.snapTo(goal) else dot.animateTo(goal, spring(.846f, 380f, Offset.VisibilityThreshold))
        seen = goal != null
    }
    val breath = if (ring != null && !still) rememberInfiniteTransition(label = "ring").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart), label = "ring",
    ) else null

    val foot = if (large) 13f else 7f
    val listens = if (onTouch == null) Modifier else Modifier.pointerInput(shown) {
        val pad = foot.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown()
            val fit = DeskFit(shown, size.width.toFloat(), size.height - pad, 0f)
            down.consume()
            touched?.invoke(fit.toDesk(down.position))
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                if (change.position != change.previousPosition) touched?.invoke(fit.toDesk(change.position))
                change.consume()
            }
        }
    }
    Canvas(modifier.then(listens)) {
        val below = foot * density
        val fit = DeskFit(shown, size.width, size.height - below, 0f)
        val edge = (if (large) 3f else 2f) * density
        val round = CornerRadius((if (large) 6f else 3f) * density)
        // Enough of the page between two that stand side by side, or they are one wide monitor.
        val air = (if (large) 5f else 2f) * density
        shown.forEachIndexed { i, one ->
            val from = fit.place(one.x.toFloat(), one.y.toFloat()) + Offset(air, air)
            val box = Size(one.width * fit.factor - 2 * air, one.height * fit.factor - 2 * air)
            if (lit > 0) drawRoundRect(ink.copy(alpha = ink.alpha * lit), from, box, round)
            if (lit < 1) drawRoundRect(
                soft.copy(alpha = 1 - lit), from + Offset(edge / 2, edge / 2), Size(box.width - edge, box.height - edge), round, Stroke(edge),
            )
            if (hasFoot(shown, i)) {
                val wide = minOf(box.width * .42f, (if (large) 62f else 26f) * density)
                val thick = (if (large) 4f else 2.5f) * density
                val y = from.y + box.height + (if (large) 5f else 3f) * density
                drawRoundRect(if (on) ink else soft, Offset(from.x + (box.width - wide) / 2, y), Size(wide, thick), CornerRadius(thick / 2))
            }
        }
        if (goal == null || !on) return@Canvas
        val at = if (seen) fit.place(dot.value.x, dot.value.y) else fit.place(goal.x, goal.y)
        if (ring == null) {
            // Whole on the monitor it is on: it has the colour of the page, so what hangs over the edge is gone.
            val r = (if (large) 8f else 3.5f) * density
            val under = shown.firstOrNull { dot.value.x.toInt() in it.x..it.x + it.width && dot.value.y.toInt() in it.y..it.y + it.height }
            val inside = if (under == null) at else {
                val a = fit.place(under.x.toFloat(), under.y.toFloat())
                val pad = air + 1.5f * r
                Offset(
                    at.x.coerceIn(a.x + pad, maxOf(a.x + pad, a.x + under.width * fit.factor - pad)),
                    at.y.coerceIn(a.y + pad, maxOf(a.y + pad, a.y + under.height * fit.factor - pad)),
                )
            }
            drawCircle(front, r, inside)
        } else {
            val r = minOf(30 * density, shown.minOf { minOf(it.width, it.height) } * fit.factor * .3f)
            val t = breath?.value ?: 0f
            // It draws together on the point to aim at.
            drawCircle(front.copy(alpha = minOf(1f, t * 3) * (1 - t * t)), r * (1.5f - .5f * t), at, style = Stroke(2 * density))
            drawCircle(front, r, at, style = Stroke(4 * density))
            drawCircle(front, 4 * density, at)
        }
    }
}

/** The desk for somebody who does not see it. The middle of each screen is as good as any place on it. */
internal fun Modifier.spoken(name: String, screens: List<PcDisplay>, action: String, onTouch: (DeskPoint) -> Unit) = semantics {
    contentDescription = "The screens of $name"
    customActions = screens.mapIndexed { i, one ->
        CustomAccessibilityAction("$action ${screenName(i, screens.size)}") {
            onTouch(DeskPoint(one.centerX, one.centerY))
            true
        }
    }
}

/** As large as [most] allows in the shape of the desk. */
internal fun Modifier.desk(screens: List<PcDisplay>, wide: Float, high: Float): Modifier {
    val shape = shapeOf(screens)
    val w = minOf(wide, high * shape)
    return width(w.dp).aspectRatio(w / (w / shape + 13f))
}
