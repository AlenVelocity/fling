package dev.fling.app.ui.page

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.fling.app.FlingViewModel
import dev.fling.app.GrabTarget
import dev.fling.app.motion.DeskPoint
import dev.fling.app.net.PcDisplay

/**
 * What the computer has, for a phone that lies on the table. Its clipboard, or
 * whatever is where a finger points: the computer draws a line around that and
 * says what it is, the same as when Grab is held.
 */
@Composable
internal fun Receive(vm: FlingViewModel, fit: Fit, close: () -> Unit) {
    DisposableEffect(Unit) { onDispose { vm.grabCancel() } }
    val on = vm.target
    ReceivePage(
        fit, on?.name ?: vm.facing?.name ?: "Your computer", on?.displays.orEmpty(), on != null,
        spot = if (vm.grabbing) vm.aimOnDesk else null,
        found = vm.grabTarget, taking = vm.grabbing,
        onTouch = vm::grabAt,
        onTake = {
            vm.grabRelease()
            close()
        },
        onLeave = vm::grabCancel,
        onPull = {
            vm.pull()
            close()
        },
        close = close,
    )
}

@Composable
internal fun ReceivePage(
    fit: Fit,
    name: String,
    screens: List<PcDisplay>,
    ready: Boolean,
    spot: DeskPoint?,
    found: GrabTarget?,
    taking: Boolean,
    onTouch: (DeskPoint) -> Unit = {},
    onTake: () -> Unit = {},
    onLeave: () -> Unit = {},
    onPull: () -> Unit = {},
    close: () -> Unit = {},
) {
    if (!ready) return Sheet(
        fit, "Receive", close,
        middle = { Screens(screens, on = false, large = true, modifier = Modifier.desk(screens, minOf(300f, fit.wide), if (fit.low) 130f else 190f)) },
        foot = { Gap(48.dp) },
    ) { Copy("$name is asleep.", Modifier.padding(top = 10.dp)) }
    Sheet(
        fit, "Receive", close,
        middle = {
            if (screens.isNotEmpty()) Screens(
                screens, on = true, large = true, spot = spot, onTouch = onTouch,
                modifier = Modifier.desk(screens, minOf(360f, fit.wide), if (fit.low) 130f else 210f).spoken(name, screens, "Point at", onTouch),
            )
            // It keeps its place while there is nothing to say.
            Column(
                Modifier.fillMaxWidth().padding(top = 18.dp).heightIn(min = 48.dp).semantics { liveRegion = LiveRegionMode.Polite },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (taking && found != null) {
                    val (what, kind) = foundWords(found)
                    Named(what, Type.name())
                    BasicText(kind, style = Type.note().copy(textAlign = TextAlign.Center))
                }
            }
        },
        foot = {
            // The screens stay where they are under the finger.
            Box(Modifier.heightIn(min = 48.dp)) { if (taking) Quiet("Cancel", onClick = onLeave) }
            Gap(10.dp)
            if (taking) Strong("Take it", onClick = onTake) else Strong("Pull the clipboard", onClick = onPull)
        },
    ) {
        if (screens.isNotEmpty()) Copy("Tap a screen to take what is there.", Modifier.padding(top = 10.dp))
    }
}

/** What the computer has a line around, and what sort of thing that is. */
internal fun foundWords(found: GrabTarget): Pair<String, String> {
    val label = found.label.trim()
    val (any, kind) = when (found.kind) {
        "link" -> "A link" to "Link"
        "file" -> "A file" to "File"
        "image" -> "A picture" to "Picture"
        "window" -> "A window" to "Window"
        "screen" -> "The whole screen" to ""
        else -> "Something" to ""
    }
    return if (label.isEmpty()) any to "" else label to kind
}
