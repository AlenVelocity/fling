package dev.fling.app.ui.page

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.fling.app.FlingViewModel
import dev.fling.app.net.LinkState
import kotlinx.coroutines.delay

@Composable
internal fun Failed(vm: FlingViewModel, page: Page.Failed, fit: Fit, go: (Page?) -> Unit, close: () -> Unit) {
    var tried by remember { mutableStateOf(0) }
    var asleep by remember { mutableStateOf(false) }
    if (tried > 0) LaunchedEffect(tried) {
        asleep = true
        delay(1600)
        asleep = false
    }
    val on = vm.facing ?: vm.target
    val name = on?.name ?: "Your computer"
    // One that is awake and does not understand this phone is no better than none, and does not wake up.
    val old = (on?.state as? LinkState.Outdated)?.words?.takeIf { page.why == FlingViewModel.NOBODY }
    FailedPage(
        fit, name, old ?: page.why, asleep, awake = vm.target != null,
        onChange = { go(Page.Computers) },
        onAgain = { if (page.again()) close() else tried++ },
        close = close, what = page.what,
    )
}

@Composable
internal fun FailedPage(
    fit: Fit,
    name: String,
    /** What the computer or the view model said. Empty when there was nobody to throw it at. */
    why: String,
    /** It was tried again just now, and is as it was. */
    asleep: Boolean,
    /** It has come back while this was being read. */
    awake: Boolean = false,
    onChange: () -> Unit = {},
    onAgain: () -> Unit = {},
    close: () -> Unit = {},
    what: String = "Couldn’t send",
) {
    val away = why == FlingViewModel.NOBODY
    Sheet(
        fit, what, close,
        middle = {
            BasicText(
                if (!away) why else if (awake) "$name is awake" else "$name is asleep",
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = Type.large().copy(textAlign = TextAlign.Center),
            )
            if (away && !awake) Copy("Wake it and open Fling, or choose another computer.", Modifier.padding(top = 10.dp), center = true)
        },
        foot = {
            Quiet("Change computer", onClick = onChange)
            Gap(10.dp)
            Strong(if (asleep) (if (away) "Still asleep" else "Not yet") else "Try again", onClick = onAgain)
        },
    )
}
