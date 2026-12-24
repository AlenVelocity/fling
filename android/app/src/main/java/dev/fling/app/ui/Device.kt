package dev.fling.app.ui

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import dev.fling.app.R

// The few things the screen needs from Android itself. Everything else in
// this package is common Compose and can be drawn on a computer too.

/**
 * Gabarito is a variable font: one file holds every weight. Each entry
 * below asks that file for one weight. Compose still marks choosing a
 * weight this way as experimental, hence the opt-in.
 */
@OptIn(ExperimentalTextApi::class)
private fun gabarito(weight: Int) = Font(
    resId = R.font.gabarito,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val Gabarito = FontFamily(gabarito(400), gabarito(500), gabarito(600), gabarito(700), gabarito(800))

/**
 * True when the person has switched animations off in Android's settings.
 * Things then fade in where they belong, and nothing flies.
 */
@Composable
fun reducedMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    fun off() = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    var still by remember { mutableStateOf(off()) }
    // It may be switched while the app is open.
    DisposableEffect(resolver) {
        val watcher = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                still = off()
            }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, watcher)
        onDispose { resolver.unregisterContentObserver(watcher) }
    }
    return still
}

/** Keeps the screen from going to sleep while [on]. */
@Composable
fun KeepAwake(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}
