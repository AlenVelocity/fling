package dev.fling.app

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import dev.fling.app.share.ShareIntake
import dev.fling.app.ui.FlingScreen
import dev.fling.app.ui.FlingTheme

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
        // Draw behind the status and navigation bars.
        enableEdgeToEdge()

        // savedInstanceState is null only on a real first start. After the
        // system has recreated the screen, the same share must not be added
        // a second time.
        if (savedInstanceState == null) {
            vm.onShared(ShareIntake.itemsFrom(this, intent))
        }

        setContent {
            FlingTheme { FlingScreen(vm) }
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

    /** Tells the sensors which edge of the phone is "up" on screen right now. */
    private fun updateScreenRotation() {
        vm.sensors.screenRotation = display?.rotation ?: Surface.ROTATION_0
    }
}
