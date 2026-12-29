package dev.fling.app.ui.page

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.fling.app.FlingViewModel
import dev.fling.app.motion.DeskPoint
import dev.fling.app.motion.mainOf
import dev.fling.app.net.PcDisplay
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** The phone is pointed at each computer in turn. All of the page is the button: nobody looks at the phone now. */
@Composable
internal fun Aim(vm: FlingViewModel, fit: Fit, back: (() -> Unit)?, close: () -> Unit) {
    var done by remember { mutableStateOf(false) }
    // The one that is on the page, also after the last tap.
    var on by remember { mutableStateOf(vm.target) }
    vm.aimingAt?.let { on = it }
    LaunchedEffect(Unit) {
        vm.startAiming()
        snapshotFlow { vm.aimingAt }.first { it == null }
        // The monitors were moved about meanwhile, or a computer went away.
        if (!vm.aimingDone) return@LaunchedEffect close()
        done = true
        delay(1600)
        close()
    }
    DisposableEffect(Unit) { onDispose { vm.cancelAiming() } }
    AimPage(
        fit, on?.name.orEmpty(), on?.displays.orEmpty(), done, vm.aimingError,
        onTap = vm::aimingTap,
        onButtons = {
            vm.useMotion(false)
            close()
        },
        back = back, close = close,
    )
}

@Composable
internal fun AimPage(
    fit: Fit,
    /** The computer to aim at. */
    name: String,
    screens: List<PcDisplay>,
    done: Boolean,
    wrong: String? = null,
    onTap: () -> Unit = {},
    onButtons: () -> Unit = {},
    back: (() -> Unit)? = null,
    close: () -> Unit = {},
) {
    val main = mainOf(screens)
    Box(
        Modifier.fillMaxSize().clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null, enabled = !done, onClickLabel = "Aim", onClick = onTap),
    ) {
        Sheet(
            fit, if (done) "Aim set" else "Aim at $name", close, back,
            middle = {
                Screens(
                    screens, on = true, large = true, spot = if (done && main != null) DeskPoint(main.centerX, main.centerY) else null,
                    ring = if (done) null else screens.indexOf(main).takeIf { it >= 0 },
                    modifier = Modifier.desk(screens, minOf(340f, fit.wide), if (fit.low) 150f else 220f).semantics { contentDescription = "" },
                )
            },
            foot = { if (!done) Quiet("Use buttons instead", onClick = onButtons) else Gap(48.dp) },
        ) {
            if (!done) Copy(
                wrong ?: "Point the top of your phone at the ring. Tap when you’re lined up.",
                // What went wrong takes a line more. The screens stay where they are.
                Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite }, minLines = 3,
            )
        }
    }
}
