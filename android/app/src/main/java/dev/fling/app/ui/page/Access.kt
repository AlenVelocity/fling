package dev.fling.app.ui.page

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.fling.app.library.Access
import dev.fling.app.library.PhoneLibrary
import dev.fling.app.library.PhonePlaces
import dev.fling.app.library.Room
import dev.fling.app.library.Side
import dev.fling.app.library.Tab

/** What Android lets Fling see of one side of the phone, and the way to be let see more. */
internal class Asking(val room: Room, val ask: () -> Unit) {
    /** Android does not ask any more. Only its settings can change it. */
    val inSettings get() = (room as? Room.Shut)?.access == Access.Refused
}

@Composable
internal fun rememberAsking(side: Side): Asking {
    val context = LocalContext.current
    val library = remember { PhoneLibrary.of(context) }
    val places = remember { PhonePlaces.of(context) }
    var askedAt by remember { mutableLongStateOf(0L) }
    val question = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        library.answered(context, tookMs = System.currentTimeMillis() - askedAt)
        places.want(context, side)
    }
    // It may have been changed in the settings meanwhile.
    LifecycleResumeEffect(side) {
        places.want(context, side)
        onPauseOrDispose { }
    }
    val room = places.room(side)
    return Asking(room) {
        if (side == Side.Files) library.openSettings(context, Tab.Files)
        else if ((room as? Room.Shut)?.access == Access.Refused) library.openSettings(context, Tab.Photos)
        else {
            askedAt = System.currentTimeMillis()
            question.launch(PhoneLibrary.MEDIA)
        }
    }
}

@Composable
internal fun AccessPage(side: Side, fit: Fit, back: (() -> Unit)?, close: () -> Unit) {
    val asking = rememberAsking(side)
    LaunchedEffect(asking.room is Room.Shut) { if (asking.room !is Room.Shut) close() }
    AccessSheet(fit, side, asking.inSettings, asking.ask, back, close)
}

@Composable
internal fun AccessSheet(fit: Fit, side: Side, inSettings: Boolean, onAllow: () -> Unit = {}, back: (() -> Unit)? = null, close: () -> Unit = {}) {
    val photos = side == Side.Photos
    Sheet(
        fit, if (photos) "Photo access" else "File access", close, back,
        foot = { Strong(allowWords(side, inSettings), onClick = onAllow) },
    ) { Copy("Only ${if (photos) "photos" else "files"} you send leave this phone.", Modifier.padding(top = 10.dp)) }
}

internal fun allowWords(side: Side, inSettings: Boolean) = when {
    inSettings -> "Open settings"
    side == Side.Photos -> "Allow photos"
    else -> "Allow files"
}
