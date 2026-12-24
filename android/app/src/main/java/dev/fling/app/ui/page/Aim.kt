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
import dev.fling.app.net.PcDisplay
import dev.fling.app.ui.screenName
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** The phone is pointed at each screen in turn. All of the page is the button: nobody looks at the phone now. */
@Composable
internal fun Aim(vm: FlingViewModel, fit: Fit, back: (() -> Unit)?, close: () -> Unit) {
    var done by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        vm.startCalibration()
        snapshotFlow { vm.calibrationStep }.first { it == null }
        // The monitors were moved about meanwhile, or the computer went away.
        if (!vm.calibrated) return@LaunchedEffect close()
        done = true
        // The dot is where the phone points, for as long as it takes to try it.
        delay(1600)
        close()
    }
    DisposableEffect(Unit) { onDispose { if (vm.calibrationStep != null) vm.cancelCalibration() } }
    AimPage(
        fit, vm.displays, vm.calibrationStep ?: if (done) null else 0, vm.aimOnDesk, vm.calibrationError,
        onTap = vm::calibrationTap,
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
    screens: List<PcDisplay>,
    /** The screen to aim at, or null when it is done. */
    step: Int?,
    spot: DeskPoint? = null,
    wrong: String? = null,
    onTap: () -> Unit = {},
    onButtons: () -> Unit = {},
    back: (() -> Unit)? = null,
    close: () -> Unit = {},
) {
    Box(
        Modifier.fillMaxSize().clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null, enabled = step != null, onClickLabel = "Aim", onClick = onTap),
    ) {
        Sheet(
            fit, if (step == null) "Aim set" else "Aim at ${screenName(step, screens.size)}", close, back,
            middle = {
                Screens(
                    screens, on = true, large = true, spot = spot, ring = step,
                    modifier = Modifier.desk(screens, minOf(340f, fit.wide), if (fit.low) 150f else 220f).semantics { contentDescription = "" },
                )
            },
            foot = { if (step != null) Quiet("Use buttons instead", onClick = onButtons) else Gap(48.dp) },
        ) {
            if (step != null) Copy(
                wrong ?: "Point the top of your phone at the ring. Tap when you’re lined up.",
                // What went wrong takes a line more. The screens stay where they are.
                Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite }, minLines = 3,
            )
        }
    }
}
