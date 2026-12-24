package dev.fling.app.ui.line

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.view.Choreographer
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What a screen does with the pocket. All of it runs on the line's thread, in
 * step with the cloth, and may touch the [LineWorld] directly. To say
 * something to the rest of the app it uses [Line.tell].
 *
 * Places are dp from the top left of the line's surface.
 */
interface LineScript {
    /** It has the pocket now. */
    fun start(world: LineWorld) {}

    /** The surface has another size, and so has the world. */
    fun resized(world: LineWorld) {}

    /** Runs before each slice of [dt] seconds. */
    fun step(world: LineWorld, dt: Float) {}

    fun down(world: LineWorld, x: Float, y: Float) {}

    /** At most once a frame, with where the finger is at the moment the frame stands for. */
    fun move(world: LineWorld, x: Float, y: Float) {}

    /** [vx] and [vy] are its speed, dp a second. [cancelled] if the system took the touch away. */
    fun up(world: LineWorld, x: Float, y: Float, vx: Float, vy: Float, cancelled: Boolean) {}

    /** Something of its own is still moving, so frames are wanted. */
    val busy: Boolean get() = false
}

/**
 * Where the lip is, for whatever is printed on the front of the pocket or lies
 * inside it. dp, from the surface's top left.
 */
class LipLine(private val width: Float, private val points: FloatArray, /** See [Lip.load]. */ val load: Float = 0f) {
    /** The height of its middle. */
    val y get() = points[points.size / 2]

    /** The same with nothing in the pocket. This says where it is on its way, whatever hangs from it. */
    val bare get() = y - load

    fun at(x: Float): Float {
        val q = (x / width * (points.size - 1)).coerceIn(0f, points.size - 1.001f)
        val i = q.toInt()
        return points[i] + (points[i + 1] - points[i]) * (q - i)
    }

    override fun equals(other: Any?) = other is LipLine && width == other.width && load == other.load && points.contentEquals(other.points)
    override fun hashCode() = points.contentHashCode()

    companion object {
        const val POINTS = 33
    }
}

/** How drawing has gone since the last time somebody asked. Times are milliseconds. */
class FrameTimes(
    val frames: Int,
    /** All of a frame's work, which is the three after it together. */
    val work: FloatArray,
    val gaps: FloatArray,
    /** Moving everything, bringing points and pictures to the GPU, and asking it to draw. */
    val physics: FloatArray,
    val upload: FloatArray,
    val drawing: FloatArray,
)

/**
 * The pocket on the screen: a [LineWorld], the thread it lives on and the
 * surface it is drawn into. Make it with [rememberLine] and show it with
 * [LineSurface].
 *
 * It works from the display's own clock and stops by itself: once everything
 * is still there is no frame until something is asked of it.
 */
class Line(numeral: (Int) -> Bitmap?, private var colours: LineColours) {
    private val thread = HandlerThread("line", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val back = Handler(thread.looper)
    // Async, so that what the line reports is not kept until after a frame that is due.
    private val main = Handler.createAsync(Looper.getMainLooper())
    private val asked = ConcurrentLinkedQueue<(LineWorld) -> Unit>()
    private val touches = ConcurrentLinkedQueue<Touch>()

    // Everything from here to the public part belongs to the thread.
    private val world = LineWorld(390f, 844f)
    private val shelf = PictureShelf(back)
    private val renderer = LineRenderer(shelf, numeral)
    private val egl = Egl()
    private var clockwork: Choreographer? = null
    private var script: LineScript? = null
    private var pw = 0
    private var ph = 0
    private var last = 0L
    private var waiting = false
    private var restedAt = 0L
    private var running = true
    private val finger = Finger()
    private var down = false
    private var moved = false
    private val speed = FloatArray(2)

    @Volatile
    private var awake = false

    private class Touch(val kind: Int, val at: Double, val x: Float, val y: Float)

    /** Where the lip is. It changes with every frame while it moves: read it only where something is placed or drawn. */
    var lip by mutableStateOf<LipLine?>(null)
        private set
    private var toldLip: LipLine? = null

    init {
        renderer.onPicture = ::wake
        back.post { clockwork = Choreographer.getInstance() }
    }

    /**
     * Runs [block] on the line's thread before the next frame, and starts
     * the frames if they had stopped. From any thread.
     */
    fun run(block: (LineWorld) -> Unit) {
        asked += block
        wake()
    }

    /** Runs [block] on the main thread. For a [LineScript] to report something. */
    fun tell(block: () -> Unit) {
        main.post(block)
    }

    /** Hands the pocket to [next]. What stands in it stays. */
    fun play(next: LineScript?) = run {
        script = next
        next?.start(it)
    }

    /**
     * Has [pictures] made now that may be wanted next. They would come plain
     * otherwise, and fade in on the way.
     */
    fun prepare(pictures: List<LinePicture>) = run { shelf.prepare(pictures) }

    fun paint(with: LineColours) = run { colours = with }

    /** Motion off, for phones set that way: see [LineWorld.flat]. */
    fun lieFlat(flat: Boolean) = run { it.flat = flat }

    // Touch, from the main thread. Times are the event's own, in milliseconds.

    internal fun touchDown(at: Long, x: Float, y: Float) = touch(DOWN, at, x, y)
    internal fun touchMove(at: Long, x: Float, y: Float) = touch(MOVE, at, x, y)
    internal fun touchUp(at: Long, x: Float, y: Float) = touch(UP, at, x, y)
    internal fun touchCancel(at: Long, x: Float, y: Float) = touch(CANCEL, at, x, y)

    private fun touch(kind: Int, at: Long, x: Float, y: Float) {
        touches += Touch(kind, at / 1000.0, x, y)
        wake()
    }

    // The surface, from the main thread.

    internal fun attach(surface: Surface, w: Int, h: Int, density: Float) {
        back.post {
            if (egl.attach(surface)) renderer.forget()
            size(w, h, density)
        }
    }

    internal fun resize(w: Int, h: Int, density: Float) {
        back.post { size(w, h, density) }
    }

    /** Comes back once nothing draws into the surface any more. */
    internal fun detach() {
        val done = CountDownLatch(1)
        back.post {
            egl.detach()
            done.countDown()
        }
        done.await(500, TimeUnit.MILLISECONDS)
    }

    /** Stops everything while the app is out of sight. */
    internal fun pause(paused: Boolean) {
        back.post {
            running = !paused
            if (running) wakeHere()
        }
    }

    fun end() {
        shelf.close()
        back.post {
            egl.end()
            thread.quitSafely()
        }
    }

    private fun size(w: Int, h: Int, density: Float) {
        pw = w
        ph = h
        val dw = w / density
        val dh = h / density
        if (dw != world.width || dh != world.height) {
            world.resize(dw, dh)
            script?.resized(world)
        }
        wakeHere()
    }

    // Frames

    private fun wake() {
        if (awake) return
        back.post(::wakeHere)
    }

    private fun wakeHere() {
        awake = true
        if (waiting || !running) return
        val clockwork = clockwork ?: Choreographer.getInstance().also { clockwork = it }
        waiting = true
        back.removeCallbacks(alarm)
        clockwork.postFrameCallback(onFrame)
    }

    private val onFrame = Choreographer.FrameCallback { frame(it) }
    private val alarm = Runnable { wakeHere() }

    private fun frame(at: Long) {
        waiting = false
        if (running && egl.lost) {
            // Everything stands where it stood. Only the drawing begins anew.
            if (egl.again()) renderer.forget() else back.postDelayed(alarm, AGAIN)
        }
        if (!running || !egl.hasSurface) {
            awake = false
            last = 0
            restedAt = at
            return
        }
        val began = System.nanoTime()
        if (last == 0L) {
            // Timers go on while nothing moves.
            if (restedAt != 0L) world.wait((at - restedAt).coerceAtLeast(0) / 1e9)
            last = at - 1_000_000_000L / 120
        }
        val passed = ((at - last) / 1e9f).coerceIn(0f, LONGEST)
        if (measuring) gaps.add((at - last) / 1e6f)
        last = at
        while (true) (asked.poll() ?: break)(world)
        feel(at / 1e9)
        world.step(passed) { script?.step(world, it) }
        val stepped = System.nanoTime()
        val more = renderer.draw(world, colours, pw, ph, !egl.smooths, passed)
        drawn++
        if (measuring) {
            val done = System.nanoTime()
            works.add((done - began) / 1e6f)
            parts[0].add((stepped - began) / 1e6f)
            parts[1].add((renderer.uploaded - stepped) / 1e6f)
            parts[2].add((done - renderer.uploaded) / 1e6f)
        }
        // Before the picture, so that what rides the lip is moved together with it.
        sayLip()
        if (!egl.show()) renderer.forget()

        val moving = more || world.moving || script?.busy == true || down || egl.lost
        // Asked again after giving up the flag, or a request in between would be lost.
        awake = moving
        if (moving || asked.isNotEmpty() || touches.isNotEmpty()) {
            wakeHere()
        } else {
            restedAt = at
            last = 0
            world.nextTimer?.let { back.postDelayed(alarm, (it * 1000).toLong().coerceAtLeast(1)) }
        }
    }

    /** Hands the touches to the script, as they were at the moment the frame stands for. */
    private fun feel(at: Double) {
        while (true) {
            val t = touches.poll() ?: break
            when (t.kind) {
                DOWN -> {
                    finger.down(t.at, t.x, t.y)
                    down = true
                    moved = false
                    script?.down(world, t.x, t.y)
                }
                MOVE -> if (down) {
                    finger.add(t.at, t.x, t.y)
                    moved = true
                }
                else -> if (down) {
                    down = false
                    if (t.kind == UP) finger.add(t.at, t.x, t.y)
                    finger.end()
                    if (moved) script?.move(world, finger.x, finger.y)
                    finger.speed(speed)
                    script?.up(world, finger.x, finger.y, speed[0], speed[1], t.kind == CANCEL)
                }
            }
        }
        if (down && moved) {
            finger.look(at - BEHIND)
            script?.move(world, finger.x, finger.y)
        }
    }

    private fun sayLip() {
        val now = LipLine(world.width, FloatArray(LipLine.POINTS) { world.lip.at(world.width * it / (LipLine.POINTS - 1)) }, world.lip.load)
        if (now == toldLip) return
        toldLip = now
        main.post { lip = now }
    }

    // Measuring

    /** Frames drawn since the start. It stands still while the pocket does. */
    @Volatile
    var drawn = 0L
        private set

    @Volatile
    private var measuring = false
    private val works = ArrayList<Float>()
    private val gaps = ArrayList<Float>()
    private val parts = List(3) { ArrayList<Float>() }

    /** Starts measuring how long frames take, and gives what was measured since the last call. */
    fun measure(then: (FrameTimes) -> Unit) {
        back.post {
            val (physics, upload, drawing) = parts.map { it.toFloatArray() }
            val was = FrameTimes(works.size, works.toFloatArray(), gaps.toFloatArray(), physics, upload, drawing)
            parts.forEach { it.clear() }
            works.clear()
            gaps.clear()
            measuring = true
            main.post { then(was) }
        }
    }

    private companion object {
        const val DOWN = 0
        const val MOVE = 1
        const val UP = 2
        const val CANCEL = 3

        /** A frame that took longer than this is not caught up with. */
        const val LONGEST = .05f

        /** Milliseconds until the next try, when there is no context to be had. */
        const val AGAIN = 250L

        /** How far behind the frame the finger is read, so that there is a sample on both sides. */
        const val BEHIND = .004
    }
}
