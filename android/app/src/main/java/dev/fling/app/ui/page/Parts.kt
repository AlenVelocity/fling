package dev.fling.app.ui.page

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.fling.app.ui.Gabarito
import dev.fling.app.ui.Palette
import dev.fling.app.ui.colors
import dev.fling.app.ui.pressable
import dev.fling.app.ui.reducedMotion
import kotlin.math.floor
import kotlin.math.roundToInt

// What every page is made of: letters, one strong button, and words.

internal val Palette.isDark get() = field.luminance() < .5f

/** The front with a little ink in it, under something that is not the one button. */
internal val Palette.wash get() = ink.copy(alpha = if (isDark) .1f else .09f)

/** Ink on [Palette.paper], which is as light at night. */
internal val PRINT = Color(0xFF1A1209)

/** Letters [size] sp high on lines of [line]. */
internal fun type(size: Float, line: Float, weight: Int, color: Color, tight: Float = 0f) = TextStyle(
    fontFamily = Gabarito, fontWeight = FontWeight(weight), fontSize = size.sp, lineHeight = line.sp,
    letterSpacing = tight.em, color = color,
    // No word is left alone on the last line.
    lineBreak = LineBreak.Heading,
)

internal object Type {
    @Composable fun heading(fit: Fit) = type(fit.heading, fit.heading * 1.03f, 800, colors.ink, -.035f)
    @Composable fun name() = type(21f, 23f, 800, colors.ink, -.02f)
    @Composable fun large() = type(28f, 31f, 800, colors.ink, -.03f)
    @Composable fun copy() = type(17f, 23f, 500, colors.ink)
    @Composable fun note() = type(16f, 20f, 500, colors.soft)
    @Composable fun word() = type(18f, 22f, 700, colors.ink, -.005f)
}

/**
 * One page: its heading with the way out, what it is about, and at the bottom
 * what can be done. Whatever does not fit is scrolled to.
 */
@Composable
internal fun Sheet(
    fit: Fit,
    title: String,
    close: () -> Unit,
    back: (() -> Unit)? = null,
    /** The heading is somebody's name, and stays on one line. */
    name: Boolean = false,
    middle: (@Composable ColumnScope.() -> Unit)? = null,
    foot: (@Composable ColumnScope.() -> Unit)? = null,
    top: @Composable ColumnScope.() -> Unit = {},
) {
    BoxWithConstraints(Modifier.fillMaxSize().navigationBarsPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
        val scroll = rememberScrollState()
        Column(
            Modifier
                .verticalScroll(scroll, enabled = scroll.maxValue > 0)
                .heightIn(min = maxHeight)
                .padding(top = Fit.TOP.dp, bottom = if (fit.small) 14.dp else 18.dp)
                .requiredWidth(fit.wide.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Said in fewer words, what is in the middle would jump.
            Column(if (middle != null) Modifier.keepHeight(fit) else Modifier) {
                Head(fit, title, name, close, back)
                top()
            }
            if (middle != null) Column(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally, content = middle)
            if (foot != null) Column(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, content = foot)
        }
    }
}

/** Grows with what is in it, and does not shrink again. */
@Composable
private fun Modifier.keepHeight(fit: Fit): Modifier {
    val most = remember(fit) { intArrayOf(0) }
    return layout { measurable, constraints ->
        val all = measurable.measure(constraints)
        most[0] = maxOf(most[0], all.height)
        layout(all.width, most[0]) { all.place(0, 0) }
    }
}

/** There is one way out: back to the page before, or closed. */
@Composable
private fun Head(fit: Fit, title: String, name: Boolean, close: () -> Unit, back: (() -> Unit)?) {
    // The way out is beside the first line, however many there are.
    Row(Modifier.fillMaxWidth()) {
        // What is touched goes to the edge of the page, and what is seen begins where everything else does.
        if (back != null) Way(Signs.Back, "Back", back, Modifier.hang(start = 12.dp))
        Box(Modifier.weight(1f).padding(start = if (back != null) 4.dp else 0.dp).heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
            if (name) Fitted(title, fit.heading, 22f, Modifier.semantics { heading() })
            else BasicText(title, Modifier.semantics { heading() }, style = Type.heading(fit))
        }
        if (back == null) Way(Signs.Close, "Close", close, Modifier.hang(end = 12.dp))
    }
}

/** Reaches over the edge of its place, which is as much smaller for it. */
internal fun Modifier.hang(start: Dp = 0.dp, end: Dp = 0.dp) = layout { measurable, constraints ->
    val all = measurable.measure(constraints)
    layout(all.width - (start + end).roundToPx(), all.height) { all.place(-start.roundToPx(), 0) }
}

@Composable
internal fun Way(sign: Signs, says: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.size(48.dp).pressable(onClick = onClick).semantics { contentDescription = says },
        contentAlignment = Alignment.Center,
    ) { Sign(sign, 24.dp, colors.ink) }
}

@Composable
internal fun Copy(text: String, modifier: Modifier = Modifier, center: Boolean = false, minLines: Int = 1) {
    BasicText(text, modifier, style = Type.copy().copy(textAlign = if (center) TextAlign.Center else TextAlign.Start), minLines = minLines)
}

/** The one thing to do here. */
@Composable
internal fun Strong(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Pill(text, colors.ink, colors.front, modifier, enabled, onClick)
}

/** The other thing to do here. */
@Composable
internal fun Mild(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Pill(text, colors.wash, colors.ink, modifier, enabled, onClick)
}

@Composable
private fun Pill(text: String, under: Color, letters: Color, modifier: Modifier, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier.fillMaxWidth().pressable(enabled, onClick = onClick)
            .background(under, RoundedCornerShape(30.dp)).heightIn(min = 54.dp).padding(horizontal = 22.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) { Named(text, Type.word().copy(color = letters)) }
}

/** Words that do something. The stitches under them say so. */
@Composable
internal fun Quiet(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.heightIn(min = 48.dp).pressable(onClick = onClick), contentAlignment = Alignment.Center) {
        BasicText(text, Modifier.stitched(colors.stitch), style = Type.word())
    }
}

/** A seam under the last line. */
internal fun Modifier.stitched(tint: Color, run: () -> Float = { 0f }): Modifier = drawBehind {
    val y = size.height + 2.5f * density
    drawLine(
        tint, Offset(0f, y), Offset(size.width, y), 1.6f * density,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6 * density, 4 * density), run() * 10 * density),
    )
}

/**
 * [text] on one line. When it is too long it is cut in the middle, and
 * TalkBack still has all of it.
 */
@Composable
internal fun Named(text: String, style: TextStyle, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer(0)
    // How wide it may be is only known while it is laid out.
    BoxWithConstraints(modifier.clearAndSetSemantics { contentDescription = text }) {
        val shown = remember(text, style, constraints.maxWidth) {
            shorten(text) { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width <= constraints.maxWidth }
        }
        BasicText(shown, style = style, maxLines = 1, softWrap = false)
    }
}

/** How large something is that is [wide] at [most] and has [room]. A little less than that, for what is lost by rounding. */
internal fun sizeFor(wide: Int, room: Int, most: Float, least: Float) =
    if (wide <= room) most else maxOf(least, floor(most * room / wide * 2 - .3f) / 2)

/** A name as large as it fits between [most] and [least], and only then cut. */
@Composable
internal fun Fitted(text: String, most: Float, least: Float, modifier: Modifier = Modifier, style: TextStyle = type(most, most * 1.03f, 800, colors.ink, -.035f)) {
    val measurer = rememberTextMeasurer(0)
    BoxWithConstraints(modifier) {
        val (shown, size) = remember(text, style, constraints.maxWidth) {
            fun wide(it: String, size: Float) = measurer.measure(it, style.copy(fontSize = size.sp), softWrap = false, maxLines = 1).size.width
            val room = constraints.maxWidth
            // Letters half as large are half as wide. So it is measured once, and not at every size.
            val size = sizeFor(wide(text, most), room, most, least)
            (if (size > least) text else shorten(text) { wide(it, size) <= room }) to size
        }
        BasicText(shown, Modifier.semantics { contentDescription = text }, style = style.copy(fontSize = size.sp), maxLines = 1, softWrap = false)
    }
}

/**
 * A word that can be changed. It is turned over to show the other one, like a tag on a thread:
 * [words] by [at]. It can be turned back while it still turns.
 */
@Composable
internal fun Turning(words: List<String>, at: Int, style: TextStyle, modifier: Modifier = Modifier) {
    val still = reducedMotion()
    val turned by animateFloatAsState(at.toFloat(), if (still) snap() else tween(220), label = "turn")
    val seen = turned.roundToInt().coerceIn(words.indices)
    // As wide as the widest, so that nothing beside it moves.
    Box(
        modifier.graphicsLayer {
            rotationX = (turned - turned.roundToInt()) * 176
            cameraDistance = 9f * density
        },
        contentAlignment = Alignment.CenterEnd,
    ) {
        for ((i, word) in words.withIndex()) BasicText(
            word, Modifier.graphicsLayer { alpha = if (i == seen) 1f else 0f }.stitched(colors.stitch), style = style, maxLines = 1, softWrap = false,
        )
    }
}

/** Air. */
@Composable
internal fun Gap(high: Dp) = Spacer(Modifier.height(high))
