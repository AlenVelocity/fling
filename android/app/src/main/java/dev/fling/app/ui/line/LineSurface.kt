package dev.fling.app.ui.line

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.view.InputDevice
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect

/** A [Line] for as long as this is on the screen. [numeral] draws the number on a chosen print, on a clear square. */
@Composable
fun rememberLine(colours: LineColours, numeral: (Int) -> Bitmap?): Line {
    val line = remember { Line(numeral, colours) }
    DisposableEffect(line) { onDispose { line.end() } }
    LifecycleStartEffect(line) {
        line.pause(false)
        onStopOrDispose { line.pause(true) }
    }
    return line
}

/**
 * Where the pocket is drawn. It is clear wherever there is nothing of it. It
 * takes no touches: put [touchesLine] on whatever is around all of it.
 */
@Composable
fun LineSurface(line: Line, modifier: Modifier = Modifier) {
    AndroidView(factory = { LineTexture(it, line) }, modifier = modifier)
}

@SuppressLint("ViewConstructor")
private class LineTexture(context: Context, private val line: Line) : TextureView(context), TextureView.SurfaceTextureListener {
    private var surface: Surface? = null

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        surface = Surface(texture).also { line.attach(it, width, height, resources.displayMetrics.density) }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        line.resize(width, height, resources.displayMetrics.density)
    }

    /** Somebody may make everything on the screen larger, and the screen itself stays as large as it was. */
    override fun onConfigurationChanged(now: Configuration) {
        super.onConfigurationChanged(now)
        if (surface != null) line.resize(width, height, resources.displayMetrics.density)
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        line.detach()
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
}

/**
 * Gives the line the first finger that comes down in here and is not taken
 * by anything on top, such as a button. It goes straight to the line's
 * thread, without a recomposition and without waiting for the next frame.
 * [top] is how far down on the line's surface this begins, in dp.
 */
fun Modifier.touchesLine(line: Line, top: Float = 0f): Modifier = composed {
    val view = LocalView.current
    DisposableEffect(view) {
        // Every sample as it comes, not all of them once a frame.
        view.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_POINTER)
        onDispose { view.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_NONE) }
    }
    pointerInput(line, top) {
        awaitEachGesture {
            val first = awaitFirstDown()
            line.touchDown(first.uptimeMillis, first.position.x / density, first.position.y / density + top)
            var x = first.position.x
            var y = first.position.y
            var at = first.uptimeMillis
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == first.id } ?: break
                    at = change.uptimeMillis
                    x = change.position.x
                    y = change.position.y
                    // Something on top has made it its own after all.
                    if (change.isConsumed) break
                    if (!change.pressed) {
                        line.touchUp(at, x / density, y / density + top)
                        at = -1
                        break
                    }
                    for (h in change.historical) line.touchMove(h.uptimeMillis, h.position.x / density, h.position.y / density + top)
                    line.touchMove(at, x / density, y / density + top)
                    change.consume()
                }
            } finally {
                if (at >= 0) line.touchCancel(at, x / density, y / density + top)
            }
        }
    }
}
