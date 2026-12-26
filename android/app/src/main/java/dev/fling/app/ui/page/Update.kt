package dev.fling.app.ui.page

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.fling.app.FlingViewModel

/** There is a newer Fling. */
@Composable
internal fun Update(vm: FlingViewModel, fit: Fit, back: (() -> Unit)?, close: () -> Unit) {
    val version = vm.update?.version ?: return
    UpdatePage(
        fit, version, vm.version,
        onLater = {
            vm.putOffUpdate()
            close()
        },
        onGet = { if (vm.getUpdate()) close() },
        back, close,
    )
}

@Composable
internal fun UpdatePage(
    fit: Fit,
    version: String,
    mine: String,
    onLater: () -> Unit = {},
    onGet: () -> Unit = {},
    back: (() -> Unit)? = null,
    close: () -> Unit = {},
) {
    Sheet(
        fit, "Fling $version is out", close, back,
        foot = {
            Quiet("Later", onClick = onLater)
            Gap(10.dp)
            Strong("Download", onClick = onGet)
        },
    ) { Copy("You have $mine. Update Fling on your computer as well.", Modifier.padding(top = 10.dp)) }
}
