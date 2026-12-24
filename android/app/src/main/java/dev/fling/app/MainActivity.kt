package dev.fling.app

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import dev.fling.app.share.ShareIntake
import dev.fling.app.ui.Dyed
import dev.fling.app.ui.FlingScreen
import dev.fling.app.ui.FlingTheme
import dev.fling.app.ui.WhileSending

/**
 * The app's only screen. Android starts it from the launcher icon, and also
 * whenever something is shared to Fling from another app.
 *
 * It does very little itself: it hands shared items to [FlingViewModel],
 * tells it when the app is visible, and shows [FlingScreen].
 */
class MainActivity : ComponentActivity() {

    private val vm: FlingViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dress()

        // savedInstanceState is null only on a real first start. After the
        // system has recreated the screen, the same share must not be added
        // a second time.
        if (savedInstanceState == null) {
            vm.onShared(ShareIntake.itemsFrom(this, intent))
        }

        setContent {
            Dyed(vm.dark, after = { dress() }) { dark -> FlingTheme(dark) { FlingScreen(vm) } }
            WhileSending(vm)
        }
    }

    /** A share arrived while the app was already open. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        vm.onShared(ShareIntake.itemsFrom(this, intent))
    }

    /** Visible: start the sensors and look for the PC. */
    override fun onStart() {
        super.onStart()
        updateScreenRotation()
        vm.onForeground()
    }

    /** Hidden: stop both, so nothing is thrown from a pocket. */
    override fun onStop() {
        vm.onBackground()
        super.onStop()
    }

    /** Called when the phone is folded, unfolded or turned. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateScreenRotation()
    }

    /**
     * What Android draws around the screen, in the colours that were chosen
     * here and not in those of the phone: the icons in the bars, the window
     * before the first frame, and the splash of the next start. That one is
     * shown before any of this runs, so Android has to remember it.
     */
    private fun dress() {
        val clear = Color.TRANSPARENT
        val bars = if (vm.dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
        // Also has it draw behind them.
        enableEdgeToEdge(bars, bars)
        window.setBackgroundDrawableResource(if (vm.dark) R.color.field_dark else R.color.field)
        splashScreen.setSplashScreenTheme(if (vm.dark) R.style.Theme_Fling_Dark else R.style.Theme_Fling)
    }

    /** Tells the sensors which edge of the phone is "up" on screen right now. */
    private fun updateScreenRotation() {
        vm.onScreenTurned(display?.rotation ?: Surface.ROTATION_0)
    }
}
