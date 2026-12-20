package com.arena.inkbrain.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathEffect
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import com.arena.inkbrain.model.Mat
import com.arena.inkbrain.model.ObjType
import com.arena.inkbrain.physics.Engine
import com.arena.inkbrain.physics.GObj
import com.arena.inkbrain.session.LevelSession
import org.jbox2d.common.Vec2
import kotlin.math.cos
import kotlin.math.sin

/**
 * World renderer.
 *
 * Performance rules used here (target: 60 fps on cheap phones):
 *  - the static backdrop is rasterised once into a half-resolution bitmap;
 *  - body shadows are a single pre-rendered bitmap, not per-frame radial gradients;
 *  - every gradient is cached by (kind, size) key;
 *  - no allocation in the hot path (paths / rects / paints are reused);
 *  - objects outside the view are skipped.
 */
class Painter {

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var dash: PathEffect? = null
    private val dashOutline: PathEffect = DashPathEffect(floatArrayOf(0.22f, 0.16f), 0f)
    private var dashPhase = 1e9f
    private val gradCache = HashMap<Int, Shader>(64)
    private val path = Path()
    private val strokePath = Path()
    private val rect = RectF()

    private var background: Bitmap? = null
    private var backgroundW = 0
    private var backgroundH = 0
    private var shadowBitmap: Bitmap? = null

    private val bgTop = 0xFFFFF7EA.toInt()
    private val bgBottom = 0xFFDBE8FA.toInt()
    private val ink = 0xFF151B26.toInt()
    private val gold = 0xFFFFB43D.toInt()

    companion object {
        private const val DEG = 57.29578f
    }

    fun release() {
        background?.recycle()
        background = null
        backgroundW = 0
        backgroundH = 0
        shadowBitmap?.recycle()
        shadowBitmap = null
        gradCache.clear()
    }

    private fun cachedLinear(key: Int, x0: Float, y0: Float, x1: Float, y1: Float, c0: Int, c1: Int): Shader {
        gradCache[key]?.let { return it }
        if (gradCache.size > 96) gradCache.clear()
        val s = LinearGradient(x0, y0, x1, y1, c0, c1, Shader.TileMode.CLAMP)
        gradCache[key] = s
        return s
    }

    private fun cachedRadial(key: Int, cx: Float, cy: Float, r: Float, c0: Int, c1: Int): Shader {
        gradCache[key]?.let { return it }
        if (gradCache.size > 96) gradCache.clear()
        val s = RadialGradient(cx, cy, r, c0, c1, Shader.TileMode.CLAMP)
        gradCache[key] = s
        return s
    }

    private fun key(base: Int, a: Float, b: Float = 0f): Int =
        (base * 100000 + (a * 40f).toInt() * 400 + (b * 40f).toInt())

    // ---------------------------------------------------------------- background

    fun drawBackground(canvas: Canvas, w: Float, h: Float, t: Float) {
        val iw = w.toInt()
        val ih = h.toInt()
        if (background == null || backgroundW != iw || backgroundH != ih) {
            buildBackground(iw, ih)
        }
        val bmp = background ?: return
        rect.set(0f, 0f, w, h)
        canvas.drawBitmap(bmp, null, rect, bitmapPaint)

        // only the drifting blobs are animated: 4 translucent circles per frame
        fill.shader = null
        fill.color = 0x2EFFFFFF
        var i = 0
        while (i < 4) {
            val bx = w * (0.15f + 0.24f * i) + sin(t * 0.31f + i * 1.7f) * w * 0.035f
            val by = h * (0.18f + 0.2f * (i % 3)) + sin(t * 0.5f + i * 3f) * h * 0.02f
            canvas.drawCircle(bx, by, w * (0.12f + 0.05f * (i % 2)), fill)
            i++
        }
    }

    private fun buildBackground(w: Int, h: Int) {
        background?.recycle()
        val downscale = 2
        val bw = (w / downscale).coerceAtLeast(1)
        val bh = (h / downscale).coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.RGB_565)
        val c = Canvas(bmp)
        val fw = bw.toFloat()
        val fh = bh.toFloat()

        fill.shader = LinearGradient(0f, 0f, 0f, fh, bgTop, bgBottom, Shader.TileMode.CLAMP)
        fill.alpha = 255
        c.drawRect(0f, 0f, fw, fh, fill)

        fill.shader = RadialGradient(
            fw * 0.18f, fh * 0.12f, fw * 1.1f,
            0x88FFD9A0.toInt(), 0x00FFFFFF, Shader.TileMode.CLAMP
        )
        fill.alpha = 255
        c.drawCircle(fw * 0.18f, fh * 0.12f, fw * 1.1f, fill)

        fill.shader = RadialGradient(
            fw * 0.9f, fh * 0.95f, fw * 0.9f,
            0x559CC6FF.toInt(), 0x00000000, Shader.TileMode.CLAMP
        )
        fill.alpha = 255
        c.drawCircle(fw * 0.9f, fh * 0.95f, fw * 0.9f, fill)

        // dot grid (once, not per frame)
        fill.shader = null
        fill.color = 0x162F4159
        val step = fw / 18f
        val radius = if (downscale == 2) 1.1f else 1.6f
        var y = step
        while (y < fh - step * 0.2f) {
            var x = step
            while (x < fw - step * 0.2f) {
                c.drawCircle(x, y, radius, fill)
                x += step
            }
            y += step
        }

        fill.shader = LinearGradient(0f, fh * 0.6f, 0f, fh, 0x00000000, 0x22000000, Shader.TileMode.CLAMP)
        fill.alpha = 255
        c.drawRect(0f, fh * 0.6f, fw, fh, fill)
        fill.shader = null

        background = bmp
        backgroundW = w
        backgroundH = h
    }

    /** Soft board behind the play area, so the level reads as one framed scene. */
    fun drawPlayfield(
        canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, corner: Float
    ) {
        val r = if (corner > 0f) corner else 30f
        fill.shader = null
        fill.alpha = 255
        rect.set(left, top, right, bottom)
        fill.color = 0xFFFFFFFF.toInt()
        canvas.drawRoundRect(rect, r, r, fill)
        line.alpha = 255
        line.color = 0x14101828
        line.strokeWidth = 3f
        canvas.drawRoundRect(rect, r, r, line)
    }

    // ---------------------------------------------------------------- world

    fun drawWorld(canvas: Canvas, engine: Engine, session: LevelSession, scale: Float, t: Float) {
        val top = engine.worldHeight + 2f
        drawZones(canvas, engine, t)
        drawStatic(canvas, engine)
        drawDynamic(canvas, engine, top, t)
    }

    private fun drawZones(canvas: Canvas, engine: Engine, t: Float) {
        val pulse = 0.5f + 0.5f * sin(t * 2.4f)
        val objects = engine.objects
        var i = 0
        while (i < objects.size) {
            val o = objects[i]
            i++
            when (o.type) {
                ObjType.NODRAW -> {
                    val left = o.zx - o.zw / 2f
                    val bottom = o.zy - o.zh / 2f
                    fill.shader = null
                    fill.color = 0x22E5484D
                    canvas.drawRect(left, bottom, left + o.zw, bottom + o.zh, fill)

                    line.color = 0x33E5484D
                    line.strokeWidth = 0.05f
                    var x = left - o.zh
                    while (x < left + o.zw) {
                        canvas.drawLine(x, bottom, x + o.zh, bottom + o.zh, line)
                        x += 0.42f
                    }
                    line.color = 0x99E5484D.toInt()
                    line.strokeWidth = 0.045f
                    canvas.drawRect(left, bottom, left + o.zw, bottom + o.zh, line)
                }

                ObjType.GOAL -> {
                    val left = o.zx - o.zw / 2f
                    val bottom = o.zy - o.zh / 2f
                    // flat 2D target: faint fill + dashed outline that pulses
                    fill.shader = null
                    fill.alpha = 255
                    fill.color = Color.argb(20, 255, 184, 64)
                    rect.set(left, bottom, left + o.zw, bottom + o.zh)
                    canvas.drawRoundRect(rect, 0.16f, 0.16f, fill)
                    line.alpha = 255
                    line.color = Color.argb((170 + 70 * pulse).toInt(), 255, 176, 40)
                    line.strokeWidth = 0.06f
                    line.pathEffect = dashOutline
                    canvas.drawRoundRect(rect, 0.16f, 0.16f, line)
                    line.pathEffect = null
                }

                else -> {}
            }
        }
    }

    private fun shadeRect(
        canvas: Canvas, hx: Float, hy: Float, c0: Int, c1: Int, radius: Float, key: Int
    ) {
        // flat fill: one solid colour, no gradients and no fake lighting
        fill.shader = null
        fill.alpha = 255
        fill.color = c0
        rect.set(-hx, -hy, hx, hy)
        canvas.drawRoundRect(rect, radius, radius, fill)
    }

    private fun drawStatic(canvas: Canvas, engine: Engine) {
        val objects = engine.objects
        var i = 0
        while (i < objects.size) {
            val o = objects[i]
            i++
            if (!o.isStatic) continue
            when (o.type) {
                ObjType.GROUND -> {
                    val b = o.boxes.firstOrNull() ?: continue
                    canvas.save()
                    canvas.translate(o.posX(), o.posY())
                    canvas.rotate(o.angle() * DEG)
                    fill.shader = null
                    fill.alpha = 255
                    fill.color = 0xFF2C3A54.toInt()
                    rect.set(-b[2], -b[3], b[2], b[3])
                    canvas.drawRoundRect(rect, 0.10f, 0.10f, fill)
                    // flat top edge + texture dots, all in 2D
                    fill.color = 0xFF3E4F6E.toInt()
                    canvas.drawRect(-b[2] + 0.08f, b[3] - 0.10f, b[2] - 0.08f, b[3], fill)
                    fill.color = 0x1FFFFFFF
                    var sx = -b[2] + 0.3f
                    var k = 0
                    while (sx < b[2] - 0.2f) {
                        canvas.drawCircle(sx, -b[3] * 0.1f + (k % 3) * 0.12f, 0.032f, fill)
                        sx += 0.45f
                        k++
                    }
                    canvas.restore()
                }

                ObjType.WALL, ObjType.PLATFORM -> {
                    val b = o.boxes.firstOrNull() ?: continue
                    val pair = materialPair(o.mat)
                    canvas.save()
                    canvas.translate(o.posX(), o.posY())
                    canvas.rotate(o.angle() * DEG)
                    shadeRect(canvas, b[2], b[3], pair[0], pair[1], minOf(b[3], 0.14f), key(11, b[2], b[3]))
                    canvas.restore()
                }

                ObjType.MAGNET -> {
                    val b = o.boxes.firstOrNull() ?: continue
                    canvas.save()
                    canvas.translate(o.posX(), o.posY())
                    val pulse = 0.5f + 0.5f * sin(engine.elapsed * 2f + o.seed)
                    fill.shader = cachedRadial(
                        key(20, b[2]), 0f, 0f, b[2] * 1.7f,
                        Color.argb((60 + 40 * pulse).toInt(), 120, 180, 255), 0x00000000
                    )
                    fill.alpha = 255
                    canvas.drawCircle(0f, 0f, b[2] * 1.7f, fill)
                    fill.shader = null
                    fill.color = 0xFFE04A56.toInt()
                    rect.set(-b[2], -b[3], 0f, b[3])
                    canvas.drawRoundRect(rect, 0.08f, 0.08f, fill)
                    fill.color = 0xFF3B6FD1.toInt()
                    rect.set(0f, -b[3], b[2], b[3])
                    canvas.drawRoundRect(rect, 0.08f, 0.08f, fill)
                    line.color = 0x8890A4C0.toInt()
                    line.strokeWidth = 0.04f
                    rect.set(-b[2], -b[3], b[2], b[3])
                    canvas.drawRoundRect(rect, 0.08f, 0.08f, line)
                    canvas.restore()
                }

                ObjType.PIVOT -> {
                    fill.shader = null
                    fill.color = 0xFF334055.toInt()
                    canvas.drawCircle(o.posX(), o.posY(), 0.11f, fill)
                    fill.color = 0xFF7C8CA6.toInt()
                    canvas.drawCircle(o.posX(), o.posY(), 0.05f, fill)
                }

                else -> {}
            }
        }
    }

    /** Reused pair: no allocation per object per frame. */
    private val matPair = IntArray(2)

    private fun materialPair(mat: Mat): IntArray {
        val p = matPair
        when (mat) {
            Mat.WOOD -> { p[0] = 0xFFD79A5B.toInt(); p[1] = 0xFF9A6432.toInt() }
            Mat.STONE -> { p[0] = 0xFF8E9BB0.toInt(); p[1] = 0xFF5A677D.toInt() }
            Mat.ICE -> { p[0] = 0xFFD7F3FF.toInt(); p[1] = 0xFF8BCBE8.toInt() }
            Mat.RUBBER -> { p[0] = 0xFFFF9BB0.toInt(); p[1] = 0xFFE05373.toInt() }
            Mat.GLASS -> { p[0] = 0xFFE8F8FF.toInt(); p[1] = 0xFFB0DDF2.toInt() }
            Mat.METAL -> { p[0] = 0xFFC7D3E3.toInt(); p[1] = 0xFF7C8CA6.toInt() }
            Mat.BALLOON -> { p[0] = 0xFFFFB3C6.toInt(); p[1] = 0xFFEE4F73.toInt() }
            Mat.INK -> { p[0] = 0xFF2C3546.toInt(); p[1] = 0xFF11161F.toInt() }
        }
        return p
    }

    private fun ensureShadowBitmap(): Bitmap {
        shadowBitmap?.let { return it }
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val r = size / 2f
        fill.shader = RadialGradient(
            r, r, r,
            Color.argb(70, 18, 24, 38), Color.argb(0, 18, 24, 38),
            Shader.TileMode.CLAMP
        )
        fill.alpha = 255
        c.drawCircle(r, r, r, fill)
        fill.shader = null
        shadowBitmap = bmp
        return bmp
    }

    private fun drawDynamic(canvas: Canvas, engine: Engine, top: Float, t: Float) {
        val objects = engine.objects
        var i = 0
        while (i < objects.size) {
            val o = objects[i]
            i++
            // ink strokes are static bodies but must still be drawn
            if (o.body == null || (o.isStatic && !o.isStroke)) continue
            val x = o.posX()
            val y = o.posY()
            if (x < -2.5f || x > 13.3f || y < -2f || y > top) continue


            when (o.type) {
                ObjType.BALL -> drawBall(canvas, o)
                ObjType.BALLOON -> drawBalloon(canvas, o, t)
                ObjType.GLASS -> drawGlass(canvas, o)
                ObjType.NOTE -> if (o.isStroke) drawStroke(canvas, o) else drawBox(canvas, o)
                else -> drawBox(canvas, o)
            }
        }
    }

    private fun drawBox(canvas: Canvas, o: GObj) {
        val b = o.boxes.firstOrNull() ?: return
        val pair = materialPair(o.mat)
        canvas.save()
        canvas.translate(o.posX(), o.posY())
        canvas.rotate(o.angle() * DEG)
        val radius = minOf(b[2], b[3]) * 0.35f
        shadeRect(canvas, b[2], b[3], pair[0], pair[1], radius, key(12, b[2], b[3]))

        if (o.mat == Mat.WOOD) {
            line.color = 0x40FFFFFF
            line.strokeWidth = 0.03f
            var yy = -b[3] + 0.14f
            while (yy < b[3] - 0.06f) {
                canvas.drawLine(-b[2] * 0.85f, yy, b[2] * 0.85f, yy, line)
                yy += 0.22f
            }
        } else if (o.mat == Mat.ICE) {
            line.color = 0x99FFFFFF.toInt()
            line.strokeWidth = 0.025f
            canvas.drawLine(-b[2] * 0.7f, -b[3] * 0.2f, b[2] * 0.1f, b[3] * 0.55f, line)
            canvas.drawLine(-b[2] * 0.2f, -b[3] * 0.55f, b[2] * 0.5f, b[3] * 0.1f, line)
        }
        line.color = 0x33202A3A
        line.strokeWidth = 0.028f
        rect.set(-b[2], -b[3], b[2], b[3])
        canvas.drawRoundRect(rect, radius, radius, line)
        canvas.restore()
    }

    private fun drawBall(canvas: Canvas, o: GObj) {
        val c = o.circles.firstOrNull() ?: return
        val r = c[2]
        fill.shader = cachedRadial(key(40 + o.mat.ordinal, r), -r * 0.3f, r * 0.32f, r * 1.35f,
            ballLight(o.mat), ballDark(o.mat))
        fill.alpha = 255
        canvas.save()
        canvas.translate(o.posX(), o.posY())
        canvas.rotate(o.angle() * DEG)
        canvas.drawCircle(0f, 0f, r, fill)
        fill.shader = null
        fill.color = 0xBBFFFFFF.toInt()
        canvas.drawCircle(-r * 0.34f, r * 0.36f, r * 0.30f, fill)
        line.color = 0x55202A3A
        line.strokeWidth = 0.035f
        canvas.drawCircle(0f, 0f, r - 0.01f, line)
        canvas.restore()
    }

    private fun ballLight(mat: Mat): Int = when (mat) {
        Mat.RUBBER -> 0xFFFFB264.toInt()
        Mat.METAL -> 0xFFDCE6F2.toInt()
        Mat.ICE -> 0xFFE7FAFF.toInt()
        Mat.STONE -> 0xFF9FAABC.toInt()
        else -> 0xFFFFC979.toInt()
    }

    private fun ballDark(mat: Mat): Int = when (mat) {
        Mat.RUBBER -> 0xFFE0640F.toInt()
        Mat.METAL -> 0xFF7E8FA8.toInt()
        Mat.ICE -> 0xFF86CBE8.toInt()
        Mat.STONE -> 0xFF5E6B80.toInt()
        else -> 0xFFD97B1A.toInt()
    }

    private fun drawBalloon(canvas: Canvas, o: GObj, t: Float) {
        val c = o.circles.firstOrNull() ?: return
        val r = c[2]
        val x = o.posX()
        val y = o.posY()
        line.color = 0x88202A3A.toInt()
        line.strokeWidth = 0.02f
        strokePath.reset()
        strokePath.moveTo(x, y - r)
        var yy = y - r
        var i = 0
        while (yy > y - r - 1.0f) {
            yy -= 0.14f
            strokePath.lineTo(x + sin(t * 3f + i * 0.9f) * 0.03f, yy)
            i++
        }
        canvas.drawPath(strokePath, line)

        canvas.save()
        canvas.translate(x, y)
        fill.shader = cachedRadial(key(41, r), -r * 0.3f, r * 0.3f, r * 1.3f, 0xFFFF9FB8.toInt(), 0xFFE23A63.toInt())
        fill.alpha = 255
        canvas.drawCircle(0f, 0f, r, fill)
        fill.shader = null
        fill.color = 0xCCFFFFFF.toInt()
        canvas.drawCircle(-r * 0.35f, r * 0.38f, r * 0.22f, fill)
        fill.color = 0xFFC22F53.toInt()
        path.reset()
        path.moveTo(-r * 0.12f, -r)
        path.lineTo(r * 0.12f, -r)
        path.lineTo(0f, -r * 1.22f)
        path.close()
        canvas.drawPath(path, fill)
        canvas.restore()
    }

    private fun drawGlass(canvas: Canvas, o: GObj) {
        canvas.save()
        canvas.translate(o.posX(), o.posY())
        canvas.rotate(o.angle() * DEG)
        fill.color = 0x3DBFE2F7
        line.color = 0xE6386A8C.toInt()
        line.strokeWidth = 0.042f
        val boxes = o.boxes
        var i = 0
        while (i < boxes.size) {
            val b = boxes[i]
            i++
            rect.set(b[0] - b[2], b[1] - b[3], b[0] + b[2], b[1] + b[3])
            canvas.drawRoundRect(rect, 0.03f, 0.03f, fill)
            canvas.drawRoundRect(rect, 0.03f, 0.03f, line)
        }
        canvas.restore()
    }

    private fun drawStroke(canvas: Canvas, o: GObj) {
        val pts = o.pathLocal ?: return
        if (pts.size < 4) return
        canvas.save()
        canvas.translate(o.posX(), o.posY())
        canvas.rotate(o.angle() * DEG)
        // the body rotates around its centre of mass, the path is stored around the
        // original finger origin, so shift the drawing back by the local centre
        canvas.translate(-o.comX, -o.comY)

        // the smoothed outline is cached: a resting stroke must not be re-tessellated
        // sixty times a second
        val cp = o.drawPath ?: Path().also { o.drawPath = it }
        if (o.drawnVersion != o.pathVersion) {
            cp.rewind()
            cp.moveTo(pts[0], pts[1])
            var i = 2
            while (i < pts.size - 2) {
                val cx = pts[i]
                val cy = pts[i + 1]
                cp.quadTo(cx, cy, (cx + pts[i + 2]) / 2f, (cy + pts[i + 3]) / 2f)
                i += 2
            }
            cp.lineTo(pts[pts.size - 2], pts[pts.size - 1])
            o.drawnVersion = o.pathVersion
        }

        line.color = 0xFF171E2B.toInt()
        line.strokeWidth = o.thickness
        canvas.drawPath(cp, line)
        line.color = 0x2EA9C4E8
        line.strokeWidth = o.thickness * 0.5f
        canvas.drawPath(cp, line)
        canvas.restore()
    }

    /** Wet ink preview while the finger is down. */
    fun drawStrokePreview(canvas: Canvas, points: List<Vec2>, t: Float) {
        if (points.size < 2) return
        strokePath.reset()
        strokePath.moveTo(points[0].x, points[0].y)
        var i = 1
        while (i < points.size - 1) {
            strokePath.quadTo(points[i].x, points[i].y, (points[i].x + points[i + 1].x) / 2f, (points[i].y + points[i + 1].y) / 2f)
            i++
        }
        val last = points[points.size - 1]
        strokePath.lineTo(last.x, last.y)

        line.color = 0x33E8A33D
        line.strokeWidth = 0.34f
        canvas.drawPath(strokePath, line)
        line.color = 0xFF1B2430.toInt()
        line.strokeWidth = 0.23f
        canvas.drawPath(strokePath, line)
        line.color = 0x66DCE9FF
        line.strokeWidth = 0.05f
        canvas.drawPath(strokePath, line)
        fill.color = 0xFF151B26.toInt()
        canvas.drawCircle(last.x, last.y, 0.085f, fill)
    }

    /**
     * Ghost preview of the intended shape: a dashed line that keeps marching
     * forward, with a pen dot showing where the stroke starts and where it ends.
     * The player traces over it with a finger.
     */
    fun drawHint(canvas: Canvas, hints: List<FloatArray>, progress: Float, alpha: Int, t: Float) {
        if (hints.isEmpty() || alpha <= 2) return
        val p = progress.coerceIn(0f, 1f)
        for (arr in hints) {
            if (arr.size < 4) continue
            val n = arr.size / 2
            var total = 0f
            for (i in 0 until n - 1) {
                val dx = arr[(i + 1) * 2] - arr[i * 2]
                val dy = arr[(i + 1) * 2 + 1] - arr[i * 2 + 1]
                total += kotlin.math.sqrt(dx * dx + dy * dy)
            }
            if (total < 0.05f) continue
            val reveal = total * p

            strokePath.reset()
            strokePath.moveTo(arr[0], arr[1])
            var walked = 0f
            var tipX = arr[0]
            var tipY = arr[1]
            for (i in 0 until n - 1) {
                val x0 = arr[i * 2]
                val y0 = arr[i * 2 + 1]
                val x1 = arr[(i + 1) * 2]
                val y1 = arr[(i + 1) * 2 + 1]
                val seg = kotlin.math.sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0))
                if (walked + seg <= reveal) {
                    strokePath.lineTo(x1, y1)
                    walked += seg
                    tipX = x1
                    tipY = y1
                } else {
                    val k = ((reveal - walked) / seg).coerceIn(0f, 1f)
                    tipX = x0 + (x1 - x0) * k
                    tipY = y0 + (y1 - y0) * k
                    strokePath.lineTo(tipX, tipY)
                    break
                }
            }

            // flat ghost ink: a wide translucent band with a crisp core
            hintPaint.pathEffect = null
            hintPaint.color = Color.argb((alpha * 0.22f).toInt(), 255, 190, 70)
            hintPaint.strokeWidth = 0.46f
            canvas.drawPath(strokePath, hintPaint)
            hintPaint.color = Color.argb((alpha * 0.95f).toInt(), 255, 168, 42)
            hintPaint.strokeWidth = 0.13f
            canvas.drawPath(strokePath, hintPaint)

            // pencil tip: a small pulsing dot shows where the guide wants the finger
            if (p < 0.999f) {
                hintPaint.color = Color.argb(alpha, 255, 214, 130)
                hintPaint.strokeWidth = 0.1f
                canvas.drawCircle(tipX, tipY, 0.13f + 0.05f * kotlin.math.sin(t * 8f), hintPaint)
            } else {
                // arrow head at the end of the guide
                hintPaint.color = Color.argb((alpha * 0.9f).toInt(), 255, 168, 42)
                hintPaint.strokeWidth = 0.11f
                canvas.drawCircle(arr[(n - 1) * 2], arr[(n - 1) * 2 + 1], 0.14f, hintPaint)
            }
        }
        hintPaint.pathEffect = null
    }
}
