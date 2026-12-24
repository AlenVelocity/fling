package dev.fling.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.content.edit
import dev.fling.app.FlingViewModel
import dev.fling.app.sending
import kotlinx.coroutines.delay

/** Keeps the screen on while something large is on its way. Shows nothing itself. */
@Composable
fun WhileSending(vm: FlingViewModel) {
    val busy = vm.sending != null
    val view = LocalView.current
    DisposableEffect(busy) {
        view.keepScreenOn = busy
        onDispose { view.keepScreenOn = false }
    }

    // Asked for once, when there is something to show in a notification, and
    // after the throw itself has been seen.
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(busy) {
        if (!busy || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return@LaunchedEffect
        val memory = context.getSharedPreferences("sending", Context.MODE_PRIVATE)
        if (memory.getBoolean("asked", false)) return@LaunchedEffect
        delay(2500)
        memory.edit { putBoolean("asked", true) }
        ask.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
