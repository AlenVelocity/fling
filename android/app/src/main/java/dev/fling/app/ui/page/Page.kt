package dev.fling.app.ui.page

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import dev.fling.app.FlingViewModel
import dev.fling.app.library.Side
import dev.fling.app.ui.colors
import dev.fling.app.ui.reducedMotion
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** What is printed on the raised front of the pocket. */
sealed interface Page {
    data object Computers : Page

    /** One computer that this phone knows. */
    data class Machine(val id: String) : Page
    data object Landing : Page

    /** Taking something from the computer without moving the phone. */
    data object Receive : Page

    /** Computers that this phone does not know yet. The first page there is on a new phone. */
    data object Meet : Page
    data object Address : Page
    data object Pair : Page
    data object Aim : Page

    /** Text or a link, written here. */
    data object Write : Page

    /** There is a newer Fling. */
    data object Update : Page
    data class Access(val side: Side) : Page

    /**
     * It did not leave the phone. [why] is what the view model said, and
     * [again] throws it once more. False when that did not work either.
     */
    class Failed(val why: String, /** What did not work. */ val what: String = "Couldn’t send", val again: () -> Boolean) : Page
}

private val Page.isMeeting get() = this == Page.Meet || this == Page.Address || this == Page.Pair

/**
 * The pages under and up to [page] once it is opened on top of [path]. What
 * is on it already is gone back to. With a computer paired there is nothing
 * to go back to on the way there.
 */
internal fun step(path: List<Page>, page: Page): List<Page> {
    val at = path.indexOf(page)
    if (at >= 0) return path.take(at + 1)
    return path.filterNot { it == Page.Pair || page == Page.Aim && it.isMeeting } + page
}

/** One page, the one it goes [back] to, and how far down it is: 0 is in its place, 1 is below the screen. */
private class Leaf(val page: Page, val back: Page?, down: Float) {
    val down = Animatable(down)
}

/**
 * Draws [page]. The pocket gives it its place: from the middle of the raised
 * lip to the bottom edge, all of the width, with the front of the pocket behind
 * it. [go] opens another one, and with null the lip comes down.
 *
 * One page after another is another pocket in front of this one. It comes up
 * behind a lip of its own, and going back lets that down again.
 */
@Composable
fun PageContent(page: Page, vm: FlingViewModel, go: (Page?) -> Unit, modifier: Modifier = Modifier) {
    var path by remember { mutableStateOf(listOf(page)) }
    val leaves = remember { mutableStateListOf(Leaf(page, null, 0f)) }
    val still = reducedMotion()

    LaunchedEffect(page) {
        if (leaves.size == 1 && leaves[0].page == page) return@LaunchedEffect
        val back = page in path
        path = step(path, page)
        val leaf = leaves.firstOrNull { it.page == page }
            ?: Leaf(page, path.dropLast(1).lastOrNull(), if (back) 0f else 1f).also { if (back) leaves.add(0, it) else leaves.add(it) }
        val at = leaves.indexOf(leaf)
        if (!still) coroutineScope {
            leaves.forEachIndexed { i, one -> launch { one.down.animateTo(if (i <= at) 0f else 1f, LIP) } }
        }
        leaf.down.snapTo(0f)
        leaves.retainAll { it === leaf }
    }

    BackHandler { go(path.dropLast(1).lastOrNull()) }

    BoxWithConstraints(modifier) {
        val fit = Fit(maxWidth.value, maxHeight.value, LocalDensity.current.fontScale)
        for ((i, leaf) in leaves.withIndex()) key(leaf) {
            Box(Modifier.fillMaxSize().then(if (i == 0) Modifier else Modifier.front(leaf.down))) {
                Printed(leaf.page, vm, fit, go, back = leaf.back?.let { { go(it) } })
            }
        }
    }
}

/** The front of the pocket, up behind its own lip. */
@Composable
private fun Modifier.front(down: Animatable<Float, AnimationVector1D>): Modifier {
    val colors = colors
    val lip = remember(colors) { LipLine(colors) }
    return this
        .graphicsLayer { translationY = down.value * (size.height + LipLine.ENDS * density) }
        .drawBehind { lip.run { draw(below = down.value * size.height) } }
}

/** It stops at the lip in front of it, and does not swing over it. */
private val LIP = spring<Float>(dampingRatio = 1f, stiffness = 400f, visibilityThreshold = .0004f)

@Composable
private fun Printed(page: Page, vm: FlingViewModel, fit: Fit, go: (Page?) -> Unit, back: (() -> Unit)?) {
    val close = { go(null) }
    when (page) {
        Page.Computers -> Computers(vm, fit, go, close)
        is Page.Machine -> Machine(vm, page.id, fit, go, back, close)
        Page.Landing -> Landings(vm, fit, close)
        Page.Receive -> Receive(vm, fit, close)
        Page.Meet -> Meet(vm, fit, go, back, close)
        Page.Address -> Address(vm, fit, go, back, close)
        Page.Pair -> Pair(vm, fit, go, back, close)
        Page.Aim -> Aim(vm, fit, back, close)
        Page.Write -> Write(vm, fit, back, close)
        Page.Update -> Update(vm, fit, back, close)
        is Page.Access -> AccessPage(page.side, fit, back, close)
        is Page.Failed -> Failed(vm, page, fit, go, close)
    }
}
