package dev.fling.app.ui

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.Window
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/**
 * Draws [content] yellow or dark. When that changes, the other one comes up
 * from the bottom edge as the front of another pocket. What is over its lip is
 * a picture of how it was, so that nothing has to be drawn twice. [after] is
 * told once all of it is there.
 */
@Composable
fun Dyed(dark: Boolean, after: (Boolean) -> Unit, content: @Composable (Boolean) -> Unit) {
    var shown by remember { mutableStateOf(dark) }
    var before by remember { mutableStateOf<ImageBitmap?>(null) }
    var u by remember { mutableFloatStateOf(0f) }
    var hurry by remember { mutableStateOf(false) }
    val still = reducedMotion()
    val window = LocalActivity.current?.window
    val view = LocalView.current
    LaunchedEffect(dark) {
        // Also while the last wave is still under way: that is in the picture then.
        if (dark == shown) return@LaunchedEffect
        val photo = if (window == null) null else photograph(window, view)
        u = 0f
        hurry = false
        before = photo
        shown = dark
        if (photo != null) {
            // The pocket is drawn elsewhere, and has the new colours a moment later.
            var last = 0L
            repeat(3) { last = withFrameNanos { it } }
            // Without motion that is all the picture is for.
            while (u < 1 && !still) withFrameNanos {
                u = (u + (it - last) / 1e6f / if (hurry) HURRIED else TIME).coerceAtMost(1f)
                last = it
            }
            before = null
        }
        after(dark)
    }
    Box(Modifier.fillMaxSize().pointerInput(Unit) {
        // Nobody waits for it.
        awaitPointerEventScope { while (true) if (awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed && !it.previousPressed }) hurry = true }
    }) {
        content(shown)
        before?.let { Wave(it, { u }, if (shown) DarkPalette else LightPalette) }
    }
}

/** Milliseconds it takes, and what all of it would take once somebody has touched the screen. */
private const val TIME = 410f
private const val HURRIED = 80f

@Composable
private fun Wave(before: ImageBitmap, at: () -> Float, colors: Palette) {
    val lip = remember { Path() }
    val under = remember { Path() }
    Box(Modifier.fillMaxSize().drawBehind {
        val u = at()
        val a = 1 - (1 - u).pow(3.4f) * (1 + 2.3f * u)
        val y = (1 - a) * (size.height + 66 * density) - 55 * density
        val bulge = 33 * density * sin(PI.toFloat() * u)
        lip.reset()
        lip.moveTo(0f, y)
        lip.quadraticTo(size.width / 2, y + 2 * bulge, size.width, y)
        under.reset()
        under.addPath(lip)
        under.lineTo(size.width, size.height + 99 * density)
        under.lineTo(0f, size.height + 99 * density)
        under.close()
        clipPath(under, ClipOp.Difference) { drawImage(before) }
        drawPath(lip, colors.hem, style = Stroke(2 * density))
        translate(0f, 9 * density) {
            drawPath(lip, colors.stitch, style = Stroke(1.55f * density, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6 * density, 5 * density))))
        }
    })
}

/** What is on the screen now, the pocket too. Null if Android would not say. */
private suspend fun photograph(window: Window, view: View): ImageBitmap? = suspendCancellableCoroutine { waiting ->
    val place = IntArray(2).also(view::getLocationInWindow)
    if (view.width <= 0 || view.height <= 0) return@suspendCancellableCoroutine waiting.resume(null)
    val photo = createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    val from = Rect(place[0], place[1], place[0] + view.width, place[1] + view.height)
    runCatching {
        PixelCopy.request(window, from, photo, { waiting.resume(if (it == PixelCopy.SUCCESS) photo.asImageBitmap() else null) }, Handler(Looper.getMainLooper()))
    }.onFailure { waiting.resume(null) }
}
