package dev.fling.app.ui.line

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The colours the pocket is drawn in, each as red, green and blue from 0 to 1. */
class LineColours(
    val field: FloatArray,
    val front: FloatArray,
    val hem: FloatArray,
    val stitch: FloatArray,
    /** What a shadow is made of, and how dark one is. */
    val shadow: FloatArray,
    val shade: Float,
)

/**
 * Draws a [LineWorld]: what stands in the pocket, the seam under the header if
 * there is one, and the front of the pocket over all of it. The line's own GL
 * context has to be current for everything here. After [forget] it starts over
 * in a new one.
 */
internal class LineRenderer(private val shelf: PictureShelf, private val numeral: (Int) -> Bitmap?) {
    private var ready = false
    private lateinit var cast: Program
    private lateinit var blur: Program
    private lateinit var wall: Program
    private lateinit var shade: Program
    private lateinit var front: Program
    private lateinit var sheet: Program
    private var near: Target? = null
    private var spareTarget: Target? = null
    private var smoothed: SmoothTarget? = null
    private var empty = 0
    private var blank = 0
    private var sharpest = 0f

    private var bandArray = 0
    private var bandBuffer = 0
    private val bandData = floats(BAND_POINTS * 2 * 4)

    private val meshes = object : LinkedHashMap<Int, Mesh>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Mesh>): Boolean {
            if (size <= MESHES) return false
            eldest.value.delete()
            return true
        }
    }

    /** The points of one sheet's cloth, on the GPU. */
    private class Points(val texture: Int, val w: Int, val h: Int) {
        var used = false
        var fresh = true
    }

    private val points = HashMap<Int, Points>()
    private val sparePoints = ArrayList<Points>()
    private var pack = FloatArray(0)
    private var packed: FloatBuffer = floats(0)

    private class Texture(val name: Int, val w: Int, val h: Int) {
        val bytes = w * h * 5
    }

    /** A picture on its way to the GPU, or there. */
    private class Shown {
        var texture: Texture? = null
        var waiting: Bitmap? = null
        var asked = false

        /** Read by the threads that draw: nobody is waiting for it any more. */
        @Volatile var dropped = false

        /** Somebody saw the sheet without it, so it comes up slowly. */
        var seenPlain = false
        var mix = 0f
        var mixed = 0L
        var used = 0L
    }

    private data class Numeral(val n: Int)

    private val shown = HashMap<Any, Shown>()
    private val spare = ArrayList<Texture>()
    private val unwanted = ArrayList<Any>()
    private var turn = 0L
    private val visible = ArrayList<Sheet>()
    private val proj = FloatArray(16)

    /** A picture has come: there is something new to draw. */
    var onPicture: () -> Unit = {}

    /** When the last frame had everything on the GPU and began to draw. */
    var uploaded = 0L
        private set

    private fun setUp() {
        cast = Program(LineShaders.CAST_V, LineShaders.CAST_F)
        blur = Program(LineShaders.BLUR_V, LineShaders.BLUR_F)
        wall = Program(LineShaders.WALL_V, LineShaders.WALL_F)
        shade = Program(LineShaders.BAND_V, LineShaders.SHADE_F)
        front = Program(LineShaders.BAND_V, LineShaders.FRONT_F)
        sheet = Program(LineShaders.SHEET_V, LineShaders.SHEET_F)
        blank = newTexture(GLES30.GL_NEAREST, GLES30.GL_NEAREST)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, 1, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE,
            ByteBuffer.allocateDirect(4),
        )
        if ("GL_EXT_texture_filter_anisotropic" in GLES30.glGetString(GLES30.GL_EXTENSIONS).orEmpty()) {
            val most = FloatArray(1)
            GLES30.glGetFloatv(MAX_ANISOTROPY, most, 0)
            sharpest = minOf(8f, most[0])
        }
        val arrays = IntArray(2)
        val buffer = IntArray(1)
        GLES30.glGenVertexArrays(2, arrays, 0)
        GLES30.glGenBuffers(1, buffer, 0)
        empty = arrays[0]
        bandArray = arrays[1]
        bandBuffer = buffer[0]
        GLES30.glBindVertexArray(bandArray)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, bandBuffer)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, BAND_POINTS * 2 * 16, null, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 4, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glBindVertexArray(0)
        ready = true
    }

    /** The context is gone, and everything in it. */
    fun forget() {
        ready = false
        smoothed = null
        near = null
        spareTarget = null
        meshes.clear()
        points.clear()
        sparePoints.clear()
        shown.clear()
        spare.clear()
    }

    /**
     * Draws one frame into a surface of [pw] by [ph] pixels. [passed] is the
     * time since the last one, in seconds. [smooth] if the surface does not
     * smooth edges itself. True if a picture is still coming up and another
     * frame is wanted.
     */
    fun draw(world: LineWorld, colours: LineColours, pw: Int, ph: Int, smooth: Boolean, passed: Float): Boolean {
        if (!ready) setUp()
        turn++
        val w = world.width
        val h = world.height
        visible.clear()
        for (s in world.sheets) if (inView(s, world)) visible += s
        visible.sortBy { it.rank }
        val more = pictures(world, passed)
        upload()
        uploaded = System.nanoTime()

        val target = if (smooth) smoothTarget(pw, ph) else null
        fun toScreen() {
            if (target != null) target.use() else GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, pw, ph)
        }
        project(w, h)
        // Those in front throw their shadow on the others, so it has to be made after those are drawn.
        val behind = visible.any { !it.over }
        val ahead = visible.any { it.over }
        val first = if (behind) drawShadow(false, w, h) else null
        toScreen()
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        if (first != null) drawAll(false, first, colours)
        if (ahead) {
            val second = drawShadow(true, w, h)
            toScreen()
            drawAll(true, second, colours)
        }
        over()
        if (world.mouth.open.x > .003f) drawMouth(world, colours)
        drawFront(world, colours)
        target?.toScreen()
        tidy()
        return more || shown.values.any { it.waiting != null }
    }

    private fun drawAll(over: Boolean, shadow: Target, colours: LineColours) {
        over()
        wall.use()
        wall.texture("uT", 0, shadow.texture)
        wall.set("uTint", colours.shadow)
        wall.set("uA", colours.shade)
        fill()
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        for (s in visible) if (s.over == over) {
            GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
            drawSheet(s)
        }
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
    }

    private fun over() {
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendEquation(GLES30.GL_FUNC_ADD)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
    }

    private fun smoothTarget(pw: Int, ph: Int): SmoothTarget {
        smoothed?.let {
            if (it.fits(pw, ph)) return it
            it.delete()
        }
        return SmoothTarget(pw, ph).also { smoothed = it }
    }

    /** What is behind the front of the pocket all over need not be drawn. */
    private fun inView(s: Sheet, world: LineWorld): Boolean {
        if (s.gone) return false
        val c = s.cloth
        val x = c.x[c.nx / 2]
        val y = c.y[0]
        val reach = (s.look.w * s.pose.kx + s.look.h * s.pose.ky)
        if (x < -reach || x > world.width + reach) return false
        val top = minOf(y, c.y[c.nx], minOf(c.y[c.n - 1], c.y[c.n - c.row]))
        return top < world.lip.level + 40 && maxOf(y, c.y[c.n - 1], c.y[c.n - c.row]) > -40
    }

    // Pictures

    private fun pictures(world: LineWorld, passed: Float): Boolean {
        var more = false
        var copied = 0
        for (s in world.sheets) {
            val picture = s.look as? LinePicture ?: continue
            val it = want(picture.key, picture.draw)
            // Copying to the GPU takes a while, so not two in one frame, or a
            // handful of small ones. What is in view from the first frame on is
            // copied at once: nobody sees that this frame is late, but everybody
            // that a sheet is plain.
            it.waiting?.let { from ->
                if (copied == 0 || copied + from.byteCount <= COPY_BYTES || s in visible && !it.seenPlain) {
                    copied += from.byteCount
                    put(it)
                }
            }
            (s.before as? LinePicture)?.let { old ->
                val was = shown[old.key]
                if (it.texture != null || was?.texture == null) s.before = null else was.used = turn
                // One picture for another, and not a picture for plain paper.
                it.mix = 1f
            }
            if (s in visible) {
                if (it.texture == null) it.seenPlain = true else if (!it.seenPlain) it.mix = 1f
            }
            if (it.texture != null && it.mix < 1 && it.mixed != turn) {
                it.mixed = turn
                it.mix = minOf(1f, it.mix + passed / COME_UP)
                if (it.mix < 1) more = true
            }
            if (s.badge.x > .001f && s.number > 0) {
                val n = s.number
                val badge = want(Numeral(n)) { numeral(n) }
                if (badge.waiting != null) put(badge)
            }
        }
        // One that may be wanted soon is copied when there is nothing else to copy.
        for (look in world.soon) {
            val picture = look as? LinePicture ?: continue
            val it = want(picture.key, picture.draw)
            if (it.waiting != null && copied == 0) {
                copied += it.waiting?.byteCount ?: 0
                put(it)
            }
        }
        return more
    }

    private fun want(key: Any, draw: () -> Bitmap?): Shown {
        val it = shown.getOrPut(key) { Shown() }
        it.used = turn
        if (!it.asked) {
            it.asked = true
            shelf.fetch(key, draw, { it.dropped }) { made ->
                // It may have been let go of meanwhile.
                if (made != null && shown[key] === it) {
                    it.waiting = made
                    onPicture()
                }
            }
        }
        return it
    }

    private fun put(it: Shown) {
        val from = it.waiting ?: return
        it.waiting = null
        val at = spare.indexOfFirst { t -> t.w == from.width && t.h == from.height }
        val t = if (at >= 0) spare.removeAt(at) else {
            val name = newTexture(GLES30.GL_LINEAR_MIPMAP_LINEAR, GLES30.GL_LINEAR)
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, levels(from.width, from.height), GLES30.GL_RGBA8, from.width, from.height)
            if (sharpest > 1) GLES30.glTexParameterf(GLES30.GL_TEXTURE_2D, ANISOTROPY, sharpest)
            Texture(name, from.width, from.height)
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t.name)
        GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, from)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        it.texture = t
    }

    /** Textures nothing near the screen wants any more are kept to be reused, up to a point. */
    private fun tidy() {
        unwanted.clear()
        for ((key, it) in shown) {
            // What was passed before its picture was drawn need not be.
            val patience = if (it.texture == null && it.waiting == null) 6 else 60
            if (turn - it.used > patience) {
                it.dropped = true
                unwanted += key
            }
        }
        for (key in unwanted) shown.remove(key)?.texture?.let { spare += it }
        var bytes = spare.sumOf { it.bytes }
        while (bytes > SPARE_BYTES) {
            val t = spare.removeAt(0)
            bytes -= t.bytes
            GLES30.glDeleteTextures(1, intArrayOf(t.name), 0)
        }
    }

    private fun upload() {
        for (p in points.values) p.used = false
        for (s in visible) {
            val c = s.cloth
            val p = points.getOrPut(s.id) { pointsFor(c) }
            p.used = true
            if (!s.dirty && !p.fresh) continue
            val size = c.packWidth * c.packHeight * 4
            if (pack.size < size) {
                pack = FloatArray(size)
                packed = floats(size)
            }
            c.pack(pack)
            packed.clear()
            packed.put(pack, 0, size).flip()
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, p.texture)
            GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, p.w, p.h, GLES30.GL_RGBA, GLES30.GL_FLOAT, packed)
            s.dirty = false
            p.fresh = false
        }
        val each = points.values.iterator()
        while (each.hasNext()) {
            val p = each.next()
            if (p.used) continue
            each.remove()
            if (sparePoints.size < 12) sparePoints += p
            else GLES30.glDeleteTextures(1, intArrayOf(p.texture), 0)
        }
    }

    private fun pointsFor(c: Cloth): Points {
        val at = sparePoints.indexOfFirst { it.w == c.packWidth && it.h == c.packHeight }
        if (at >= 0) return sparePoints.removeAt(at).also { it.fresh = true }
        val name = newTexture(GLES30.GL_NEAREST, GLES30.GL_NEAREST)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA32F, c.packWidth, c.packHeight)
        return Points(name, c.packWidth, c.packHeight)
    }

    // Drawing

    /** The shadow of those that are [over] the others, or of the others. */
    private fun drawShadow(over: Boolean, w: Float, h: Float): Target {
        // In the shape of the screen, or the blur would step over some of it one way.
        val part = minOf(2 / 3f, 640 / maxOf(w, h))
        val sw = (w * part).roundToInt().coerceAtLeast(16)
        val sh = (h * part).roundToInt().coerceAtLeast(16)
        fun fitting(was: Target?) = was?.takeIf { it.w == sw && it.h == sh } ?: Target(sw, sh).also { was?.delete() }
        val near = fitting(near).also { near = it }
        val spareTarget = fitting(spareTarget).also { spareTarget = it }
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, near.frame)
        GLES30.glViewport(0, 0, sw, sh)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE)
        GLES30.glBlendEquation(GLES30.GL_MAX)
        cast.use()
        cast.set("uRes", w, h)
        cast.set("uFloor", Sheet.FLOOR)
        for (s in visible) if (s.over == over) {
            val c = s.cloth
            cast.texture("uP", 0, points.getValue(s.id).texture)
            cast.set("uN", c.nx.toFloat(), c.ny.toFloat())
            cast.set("uCrop", s.crop[0], s.crop[1], s.crop[2], s.crop[3])
            cast.set("uA", s.shadow.coerceIn(0f, 1f))
            mesh(c, 1).draw()
        }
        GLES30.glBlendEquation(GLES30.GL_FUNC_ADD)
        GLES30.glDisable(GLES30.GL_BLEND)
        soften(near, spareTarget, 1 / w, 0f)
        soften(spareTarget, near, 0f, 1 / h)
        return near
    }

    private fun soften(from: Target, to: Target, dx: Float, dy: Float) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, from.texture)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, to.frame)
        blur.use()
        blur.texture("uT", 0, from.texture)
        blur.set("uDir", dx, dy)
        blur.set("uSig", 7f, 26f)
        fill()
    }

    /**
     * A band along a seam, from [above] over it to [below] under it. [at] is
     * the seam's height, [gap] from point to point.
     */
    private fun band(n: Int, x0: Float, gap: Float, above: Float, below: Float, at: (Int) -> Float) {
        // How far along the seam is counted from its middle, so that the stitches stay where they are while it moves.
        var along = 0f
        for (i in 1..n / 2) {
            val dy = at(i) - at(i - 1)
            along -= sqrt(gap * gap + dy * dy)
        }
        bandData.clear()
        for (i in 0 until n) {
            val x = x0 + i * gap
            val y = at(i)
            if (i > 0) {
                val dy = y - at(i - 1)
                along += sqrt(gap * gap + dy * dy)
            }
            // The seam may be steep, and what is so far below it is nearer to it then.
            val slope = (at(minOf(n - 1, i + 1)) - at(maxOf(0, i - 1))) / (2 * gap)
            val cos = 1 / sqrt(1 + slope * slope)
            bandData.put(x).put(y - above).put(-above * cos).put(along)
            bandData.put(x).put(y + below).put(below * cos).put(along)
        }
        bandData.flip()
        GLES30.glBindVertexArray(bandArray)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, bandBuffer)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, bandData.remaining() * 4, bandData)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, n * 2)
    }

    private fun drawFront(world: LineWorld, colours: LineColours) {
        val lip = world.lip
        val at = lip::point
        shade.use()
        shade.set("uRes", world.width, world.height)
        shade.set("uTint", colours.shadow)
        shade.set("uCast", 5f, 6f, colours.shade)
        band(lip.n, lip.x0, lip.dx, 32f, 0f, at)
        front.use()
        front.set("uRes", world.width, world.height)
        front.set("uC", colours.front)
        front.set("uHem", colours.hem)
        front.set("uStitch", colours.stitch)
        front.set("uSew", 9f, 1.55f)
        front.set("uEdge", 1f)
        front.set("uA", 1f)
        band(lip.n, lip.x0, lip.dx, 2f, 14f, at)
        // The rest of it is one colour, down to the bottom.
        band(lip.n, lip.x0, lip.dx, -13f, maxOf(14f, world.height - lip.level + lip.bend + 60), at)
    }

    private fun drawMouth(world: LineWorld, colours: LineColours) {
        val mouth = world.mouth
        val open = mouth.open.x.coerceIn(0f, 1f)
        val gap = world.width / (MOUTH_POINTS - 1)
        val at = { i: Int -> mouth.at(i * gap, world.width) }
        shade.use()
        shade.set("uRes", world.width, world.height)
        shade.set("uTint", colours.shadow)
        shade.set("uCast", 4 * open, 6 * open + .1f, colours.shade * 1.3f * open)
        band(MOUTH_POINTS, 0f, gap, 0f, 30f, at)
        front.use()
        front.set("uRes", world.width, world.height)
        front.set("uC", colours.field)
        front.set("uHem", colours.field)
        front.set("uStitch", FloatArray(3) { colours.field[it] + (colours.stitch[it] - colours.field[it]) * open })
        front.set("uSew", 8f, 1.35f)
        front.set("uEdge", 0f)
        front.set("uA", -1f)
        band(MOUTH_POINTS, 0f, gap, mouth.y + 30, 1f, at)
    }

    private fun drawSheet(s: Sheet) {
        val picture = s.look as? LinePicture
        val it = picture?.let { p -> shown[p.key]?.takeIf { it.texture != null } ?: (s.before as? LinePicture)?.let { b -> shown[b.key] } }
        val number = if (s.badge.x > .001f) shown[Numeral(s.number)]?.texture else null
        val c = s.cloth
        val w = s.look.w * s.pose.kx
        val h = s.look.h * s.pose.ky
        val p = sheet
        p.use()
        p.texture("uP", 0, points.getValue(s.id).texture)
        p.texture("uItem", 1, it?.texture?.name ?: blank)
        p.texture("uNum", 2, number?.name ?: blank)
        p.set("uN", c.nx.toFloat(), c.ny.toFloat())
        p.set("uCell", w / c.nx, h / c.ny)
        p.matrix("uProj", proj)
        p.set("uSize", w, h)
        p.set("uCrop", s.crop[0], s.crop[1], s.crop[2], s.crop[3])
        p.set("uRound", s.round)
        p.set("uBadge", if (number == null) 0f else s.badge.x)
        p.set("uInk", INK)
        p.set("uMark", MARK)
        val tone = s.look.tone
        p.set("uPlain", (tone shr 16 and 255) / 255f, (tone shr 8 and 255) / 255f, (tone and 255) / 255f)
        p.set("uMix", if (it?.texture == null) 0f else smooth(0f, 1f, it.mix))
        p.set("uHush", s.hush.coerceIn(0f, 1f))
        mesh(c, 3).draw()
    }

    /** The eye is [EYE] in front of everything that stands, and there a dp is a dp. */
    private fun project(w: Float, h: Float) {
        val n = 400f
        val f = EYE + 60
        val eye = EYE + Sheet.FLOOR
        proj.fill(0f)
        proj[0] = 2 * EYE / w
        proj[5] = -2 * EYE / h
        proj[10] = -(f + n) / (f - n)
        proj[11] = -1f
        proj[12] = -EYE
        proj[13] = EYE
        proj[14] = eye * (f + n) / (f - n) - 2 * f * n / (f - n)
        proj[15] = eye
    }

    private fun mesh(c: Cloth, fine: Int) =
        meshes.getOrPut((c.nx * 1000 + c.ny) * 10 + fine) { Mesh(c.nx, c.ny, fine) }

    private fun fill() {
        GLES30.glBindVertexArray(empty)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private companion object {
        const val EYE = 1300f
        const val BAND_POINTS = 71
        const val MOUTH_POINTS = 41
        const val MESHES = 12

        /** Seconds a picture takes to come up on a sheet that was seen plain. */
        const val COME_UP = .22f
        const val COPY_BYTES = 700 * 1024
        const val SPARE_BYTES = 24 * 1024 * 1024
        const val ANISOTROPY = 0x84FE
        const val MAX_ANISOTROPY = 0x84FF

        /** The badge, which is the same by day and by night: paper is. */
        val INK = floatArrayOf(.102f, .071f, .035f)
        val MARK = floatArrayOf(1f, .824f, .122f)
    }
}
