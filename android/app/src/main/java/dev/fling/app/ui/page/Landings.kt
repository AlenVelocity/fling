package dev.fling.app.ui.page

import android.graphics.BitmapFactory
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.fling.app.FlingViewModel
import dev.fling.app.landing
import dev.fling.app.setLanding
import dev.fling.app.tryLanding
import dev.fling.app.ui.Landing
import dev.fling.app.ui.colors
import dev.fling.app.ui.reducedMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun Landings(vm: FlingViewModel, fit: Fit, close: () -> Unit) {
    val name = (vm.target ?: vm.facing)?.name ?: "your computer"
    val now = Landing.of(vm.landing)
    // While it is away, the one it had last can still be looked at.
    var seen by remember { mutableStateOf(now ?: Landing.Silk) }
    LaunchedEffect(now) { if (now != null) seen = now }
    LandingsPage(
        fit, seen,
        wanting = when {
            vm.target == null -> "$name is asleep"
            now == null -> "Get the new Fling on $name to choose"
            else -> null
        },
        tryOn = name,
        onSee = {
            seen = it
            vm.ticked()
        },
        onChoose = { vm.setLanding(it.id) },
        onTry = { vm.tryLanding(seen.id) },
        close = close,
    )
}

@Composable
internal fun LandingsPage(
    fit: Fit,
    seen: Landing,
    /** Why there is nothing to choose, or null. */
    wanting: String?,
    tryOn: String,
    onSee: (Landing) -> Unit = {},
    onChoose: (Landing) -> Unit = {},
    onTry: () -> Unit = {},
    close: () -> Unit = {},
) {
    Sheet(
        fit, "Landing", close,
        middle = { Film(seen, fit.monitor) },
        foot = {
            Five(seen, fit, onSee, onChoose)
            Gap(18.dp)
            if (wanting == null) Strong("Try on $tryOn", onClick = onTry)
            else Box(Modifier.fillMaxWidth().heightIn(min = 54.dp), contentAlignment = Alignment.Center) {
                BasicText(wanting, style = Type.note().copy(textAlign = TextAlign.Center))
            }
        },
    )
}

/**
 * The five, chosen as soon as they are touched, and by sliding along them. The
 * block of ink goes from one to the next, and what it passes changes colour.
 */
@Composable
private fun Five(seen: Landing, fit: Fit, onSee: (Landing) -> Unit, onChoose: (Landing) -> Unit) {
    val still = reducedMotion()
    val at by animateFloatAsState(seen.ordinal.toFloat(), if (still) snap() else spring(.85f, 520f, .002f), label = "chosen")
    val now by rememberUpdatedState(seen)
    val see by rememberUpdatedState(onSee)
    val choose by rememberUpdatedState(onChoose)
    val hole = remember { Path() }
    fun block(size: Size, density: Float): Path {
        val w = size.width / Landing.entries.size
        hole.reset()
        hole.addRoundRect(RoundRect(Rect(Offset(at * w, 0f), Size(w, size.height)), CornerRadius(16 * density)))
        return hole
    }
    Box(
        Modifier.fillMaxWidth().pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val before = now
                // Kept here: a short tap is over before the page has been drawn with it.
                var touched = before
                fun touch(x: Float) {
                    val one = Landing.entries[(x / size.width * Landing.entries.size).toInt().coerceIn(Landing.entries.indices)]
                    if (one != touched) see(one)
                    touched = one
                }
                touch(down.position.x)
                val slid = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                if (slid != null) horizontalDrag(slid.id) {
                    touch(it.position.x)
                    it.consume()
                } else if (currentEvent.changes.any { it.pressed }) {
                    // The finger went up or down instead, to move the lip.
                    if (touched != before) see(before)
                    return@awaitEachGesture
                }
                choose(touched)
            }
        },
    ) {
        Row(Modifier.fillMaxWidth().drawWithContent {
            clipPath(block(size, density), ClipOp.Difference) { this@drawWithContent.drawContent() }
        }) {
            for (one in Landing.entries) Choice(one, fit, colors.ink, Modifier.weight(1f).clearAndSetSemantics {
                contentDescription = one.title
                role = Role.RadioButton
                selected = one == seen
                onClick {
                    see(one)
                    choose(one)
                    true
                }
            })
        }
        val ink = colors.ink
        Row(Modifier.matchParentSize().clearAndSetSemantics { }.drawWithContent {
            clipPath(block(size, density)) {
                drawRect(ink)
                this@drawWithContent.drawContent()
            }
        }) { for (one in Landing.entries) Choice(one, fit, colors.front, Modifier.weight(1f)) }
    }
}

@Composable
private fun Choice(one: Landing, fit: Fit, tint: Color, modifier: Modifier) {
    Column(
        modifier.heightIn(min = 84.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Sign(Signs.of(one), 32.dp, tint)
        BasicText(one.title, style = type(fit.choice, fit.choice + 2, 700, tint), maxLines = 1, softWrap = false)
    }
}

/** A monitor on which the landing is played, over and over. */
@Composable
private fun Film(landing: Landing, wide: Float) {
    val ink = colors.ink
    val still = reducedMotion()
    val context = LocalContext.current
    val film by produceState<Pair<Landing, ImageBitmap>?>(null, landing) {
        value = withContext(Dispatchers.IO) {
            landing to context.assets.open("landings/${landing.id}.jpg").use(BitmapFactory::decodeStream).asImageBitmap()
        }
    }
    var frame by remember { mutableIntStateOf(0) }
    LaunchedEffect(film?.first, still) {
        if (still) {
            frame = STILL
            return@LaunchedEffect
        }
        val began = withFrameMillis { it }
        while (true) withFrameMillis { frame = frameAt(it - began) }
    }
    Canvas(Modifier.size(wide.dp, (wide / 1.6f + 21).dp)) {
        val w = size.width
        val h = w / 1.6f
        val edge = 7 * density
        drawRoundRect(ink, size = Size(w, h), cornerRadius = CornerRadius(14 * density))
        drawRect(ink, Offset(w / 2 - 10 * density, h), Size(20 * density, 14 * density))
        drawRoundRect(ink, Offset(w / 2 - 52 * density, h + 13 * density), Size(104 * density, 8 * density), CornerRadius(4 * density))
        val sheet = film?.second ?: return@Canvas
        val cell = IntSize(sheet.width / COLUMNS, sheet.height / ROWS)
        hole.reset()
        hole.addRoundRect(RoundRect(Rect(edge, edge, w - edge, h - edge), CornerRadius(8 * density)))
        clipPath(hole) {
            drawImage(
                // The very edge of a frame has some of the next one in it.
                sheet, IntOffset(frame % COLUMNS * cell.width + 1, frame / COLUMNS * cell.height + 1), IntSize(cell.width - 2, cell.height - 2),
                IntOffset(edge.toInt(), edge.toInt()), IntSize((w - 2 * edge).toInt() + 1, (h - 2 * edge).toInt() + 1),
                filterQuality = FilterQuality.Medium,
            )
        }
    }
}

private val hole = Path()
private const val COLUMNS = 6
private const val ROWS = 4

/** The one that shows best what it is about, for a phone on which nothing moves. */
private const val STILL = 9

/** Which of the 24 pictures is shown [ms] after the start: 13 in a second, and then the last one for a while. */
internal fun frameAt(ms: Long): Int = (ms * 13 / 1000 % (24 + 16)).toInt().coerceAtMost(23)
