package com.arena.inkbrain.render

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import com.arena.inkbrain.model.Mat
import com.arena.inkbrain.model.ObjType
import com.arena.inkbrain.physics.Engine
import com.arena.inkbrain.physics.GObj
import com.arena.inkbrain.session.LevelSession
import com.arena.inkbrain.util.waveNoise
import org.jbox2d.common.Vec2
import kotlin.math.cos
import kotlin.math.sin

/**
 * All world rendering. Everything is drawn with the canvas already transformed into
 * "level meters" with Y pointing up, so scene code can use physics coordinates directly.
 */
class Painter {

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val gradCache = HashMap<Int, Shader>()
    private val path = Path()
    private val strokePath = Path()

    // ---------------------------------------------------------------- palette
    private val bgTop = 0xFFFFF7EA.toInt()
    private val bgBottom = 0xFFDBE8FA.toInt()
    private val ink = 0xFF151B26.toInt()
    private val gold = 0xFFFFC24B.toInt()
    private val danger = 0xFFE5484D.toInt()

    fun materialPair(mat: Mat, type: ObjType): Pair<Int, Int> = when (mat) {
        Mat.WOOD -> 0xFFD79A5B.toInt() to 0xFF9A6432.toInt()
        Mat.STONE -> 0xFF8E9BB0.toInt() to 0xFF5A677D.toInt()
        Mat.ICE -> 0xFFD7F3FF.toInt() to 0xFF8BCBE8.toInt()
        Mat.RUBBER -> 0xFFFF9BB0.toInt() to 0xFFE05373.toInt()
        Mat.GLASS -> 0xFFE8F8FF.toInt() to 0xFFB0DDF2.toInt()
        Mat.METAL -> 0xFFC7D3E3.toInt() to 0xFF7C8CA6.toInt()
        Mat.BALLOON -> 0xFFFFB3C6.toInt() to 0xFFEE4F73.toInt()
        Mat.INK -> 0xFF2C3546.toInt() to 0xFF11161F.toInt()
    }.let { (a, b) ->
        if (type == ObjType.CRATE) a to b else a to b
    }

    private fun linear(key: Int, x0: Float, y0: Float, x1: Float, y1: Float, c0: Int, c1: Int): Shader {
        gradCache[key]?.let { return it }
        if (gradCache.size > 160) gradCache.clear()
        return LinearGradient(x0, y0, x1, y1, c0, c1, Shader.TileMode.CLAMP).also { gradCache[key] = it }
    }

    private fun radial(key: Int, cx: Float, cy: Float, r: Float, c0: Int, c1: Int): Shader {
        gradCache[key]?.let { return it }
        if (gradCache.size > 160) gradCache.clear()
        return RadialGradient(cx, cy, r, c0, c1, Shader.TileMode.CLAMP).also { gradCache[key] = it }
    }

    // ---------------------------------------------------------------- background

    fun drawBackground(canvas: Canvas, w: Float, h: Float, t: Float, scale: Float) {
        fill.shader = linear(1, 0f, 0f, 0f, h, bgTop, bgBottom)
        canvas.drawRect(0f, 0f, w, h, fill)

        // warm sun glow
        fill.shader = radial(2, w * 0.18f, h * 0.12f, w * 1.1f, 0x88FFD9A0.toInt(), 0x00FFFFFF)
        canvas.drawCircle(w * 0.18f, h * 0.12f, w * 1.1f, fill)

        // cool glow bottom right
        fill.shader = radial(3, w * 0.9f, h * 0.95f, w * 0.9f, 0x559CC6FF.toInt(), 0x00000000)
        canvas.drawCircle(w * 0.9f, h * 0.95f, w * 0.9f, fill)

        // floating soft blobs
        fill.shader = null
        fill.color = 0x33FFFFFF
        for (i in 0 until 4) {
            val bx = w * (0.15f + 0.24f * i) + waveNoise(t * 0.35f, i.toFloat()) * w * 0.05f
            val by = h * (0.18f + 0.2f * (i % 3)) + waveNoise(t * 0.5f, i + 3f) * h * 0.03f
            canvas.drawCircle(bx, by, w * (0.12f + 0.05f * (i % 2)), fill)
        }

        // dot grid
        fill.color = 0x162F4159
        val step = w / 18f
        var y = step
        while (y < h - step * 0.2f) {
            var x = step
            while (x < w - step * 0.2f) {
                canvas.drawCircle(x, y, 1.6f, fill)
                x += step
            }
            y += step
        }

        // bottom vignette so the ground sits nicely
        fill.shader = linear(4, 0f, h * 0.6f, 0f, h, 0x00000000, 0x22000000)
        canvas.drawRect(0f, h * 0.6f, w, h, fill)
        fill.shader = null
    }

    // ---------------------------------------------------------------- world

    fun drawWorld(canvas: Canvas, engine: Engine, session: LevelSession, scale: Float, t: Float) {
        drawZones(canvas, engine, scale, t)
        drawFixed(canvas, engine, scale)
        drawBodies(canvas, engine, scale, t)
    }

    private fun drawZones(canvas: Canvas, engine: Engine, scale: Float, t: Float) {
        val pulse = 0.5f + 0.5f * sin(t * 2.4f)
        for (o in engine.objects) {
            when (o.type) {
                ObjType.NODRAW -> {
                    val left = o.zx - o.zw / 2f
                    val bottom = o.zy - o.zh / 2f
                    fill.shader = null
                    fill.color = 0x22E5484D
                    canvas.drawRect(left, bottom, left + o.zw, bottom + o.zh, fill)

                    // hatching
                    line.color = 0x33E5484D
                    line.strokeWidth = 0.05f
                    var x = left - o.zh
                    while (x < left + o.zw) {
                        canvas.drawLine(x, bottom, x + o.zh, bottom + o.zh, line)
                        x += 0.42f
                    }

                    line.color = 0x99E5484D
                    line.strokeWidth = 0.045f
                    canvas.drawRect(left, bottom, left + o.zw, bottom + o.zh, line)
                }

                ObjType.GOAL -> {
                    val left = o.zx - o.zw / 2f
                    val bottom = o.zy - o.zh / 2f
                    val radius = maxOf(o.zw, o.zh) * 0.9f
                    fill.shader = radial(
                        keyFor(21, radius),
                        0f, 0f, radius,
                        Color.argb(86, 255, 200, 90), Color.argb(0, 255, 200, 90)
                    )
                    canvas.save()
                    canvas.translate(o.zx, o.zy)
                    canvas.drawCircle(0f, 0f, radius, fill)
                    canvas.restore()
                    fill.shader = null
                    // pulsing border alpha
                    val glowA = (40 + 50 * pulse).toInt()
                    fill.color = Color.argb(38, 255, 194, 75)
                    canvas.drawRoundRect(left, bottom, left + o.zw, bottom + o.zh, 0.16f, 0.16f, fill)
                    line.color = Color.argb((150 + 90 * pulse).toInt(), 255, 176, 40)
                    line.strokeWidth = 0.055f
                    canvas.drawRoundRect(left, bottom, left + o.zw, bottom + o.zh, 0.16f, 0.16f, line)
                }

                else -> {}
            }
        }
    }

    private fun shadeRect(
        canvas: Canvas, x: Float, y: Float, hx: Float, hy: Float,
        c0: Int, c1: Int, radius: Float, key: Int
    ) {
        fill.shader = linear(key, 0f, -hy, 0f, hy, c0, c1)
        canvas.drawRoundRect(x - hx, y - hy, x + hx, y + hy, radius, radius, fill)
        fill.shader = null
        // top light edge
        line.color = 0x55FFFFFF
        line.strokeWidth = 0.035f
        canvas.drawLine(x - hx + radius, y + hy - 0.02f, x + hx - radius, y + hy - 0.02f, line)
    }

    private fun drawFixed(canvas: Canvas, engine: Engine, scale: Float) {
        for (o in engine.objects) {
            if (!o.isStatic) continue
            when (o.type) {
                ObjType.GROUND -> {
                    val b = o.boxes.firstOrNull() ?: continue
                    canvas.save()
                    canvas.translate(o.posX(), o.posY())
                    canvas.rotate(Math.toDegrees(o.angle().toDouble()).toFloat())
                    shadeRect(
                        canvas, 0f, 0f, b[2], b[3],
                        0xFF46587A.toInt(), 0xFF2A3550.toInt(), 0.12f,
                        keyFor(10, b[2], b[3])
                    )
                    // soil speckles
                    fill.color = 0x1AFFFFFF
                    var i = 0
                    val stepX = 0.45f
                    var sx = -b[2]
                    while (sx < b[2]) {
                        val sy = -b[3] * 0.35f + (i % 3) * 0.12f
                        canvas.drawCircle(sx, sy, 0.035f, fill)
                        sx += stepX
                        i++
                    }
                    canvas.restore()
                }

                ObjType.WALL, ObjType.PLATFORM -> {
                    val b = o.boxes.firstOrNull() ?: continue
                    val (c0, c1) = materialPair(o.mat, o.type)
                    canvas.save()
                    canvas.translate(o.posX(), o.posY())
                    canvas.rotate(Math.toDegrees(o.angle().toDouble()).toFloat())
                    shadeRect(canvas, 0f, 0f, b[2], b[3], c0, c1, minOf(b[3], 0.14f), keyFor(11, b[2], b[3]))
                    canvas.restore()
                }

                ObjType.MAGNET -> {
                    val b = o.boxes.firstOrNull() ?: continue
                    canvas.save()
                    canvas.translate(o.posX(), o.posY())
                    canvas.rotate(Math.toDegrees(o.angle().toDouble()).toFloat())
                    val pulse = 0.5f + 0.5f * sin(engine.elapsed * 2f + o.seed)
                    fill.shader = radial(
                        keyFor(20, b[2]),
                        0f, 0f, b[2] * 1.7f,
                        Color.argb((60 + 40 * pulse).toInt(), 120, 180, 255), 0x00000000
                    )
                    canvas.drawCircle(0f, 0f, b[2] * 1.7f, fill)
                    fill.shader = null
                    // two poles
                    fill.color = 0xFFE04A56.toInt()
                    canvas.drawRoundRect(-b[2], -b[3], 0f, b[3], 0.08f, 0.08f, fill)
                    fill.color = 0xFF3B6FD1.toInt()
                    canvas.drawRoundRect(0f, -b[3], b[2], b[3], 0.08f, 0.08f, fill)
                    line.color = 0x8890A4C0
                    line.strokeWidth = 0.04f
                    canvas.drawRoundRect(-b[2], -b[3], b[2], b[3], 0.08f, 0.08f, line)
                    canvas.restore()
                }

                ObjType.PIVOT -> {
                    fill.color = 0xFF334055.toInt()
                    canvas.drawCircle(o.posX(), o.posY(), 0.11f, fill)
                    fill.color = 0xFF7C8CA6.toInt()
                    canvas.drawCircle(o.posX(), o.posY(), 0.05f, fill)
                }

                else -> {}
            }
        }
    }

    private fun keyFor(base: Int, a: Float, b: Float = 0f): Int {
        val qa = (a * 40f).toInt()
        val qb = (b * 40f).toInt()
        return base * 100000 + qa * 400 + qb
    }

    private fun shadow(canvas: Canvas, x: Float, y: Float, r: Float, alpha: Int = 42, squash: Float = 0.42f) {
        fill.shader = radial(
            keyFor(30 + alpha / 8, r),
            0f, 0f, r,
            Color.argb(alpha, 20, 26, 40), Color.argb(0, 20, 26, 40)
        )
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(1f, squash)
        canvas.drawCircle(0f, 0f, r, fill)
        canvas.restore()
        fill.shader = null
    }

    private fun drawBodies(canvas: Canvas, engine: Engine, scale: Float, t: Float) {
        for (o in engine.objects) {
            if (o.isStatic || o.body == null) continue
            val br = o.boundRadius()
            shadow(canvas, o.posX(), o.posY() - br * 1.1f, (br * 1.25f).coerceAtLeast(0.3f), 40)
            when (o.type) {
                ObjType.BALL -> drawBall(canvas, o, t)
                ObjType.BALLOON -> drawBalloon(canvas, o, t)
                ObjType.GLASS -> drawGlass(canvas, o)
                ObjType.CRATE, ObjType.PLANK, ObjType.SEESAW, ObjType.SLIDER -> drawBox(canvas, o)
                ObjType.NOTE -> if (o.isStroke) drawStroke(canvas, o) else drawBox(canvas, o)
                else -> drawBox(canvas, o)
            }
        }
    }

    private fun drawBox(canvas: Canvas, o: GObj) {
        val b = o.boxes.firstOrNull() ?: return
        val (c0, c1) = materialPair(o.mat, o.type)
        canvas.save()
        canvas.translate(o.posX(), o.posY())
        canvas.rotate(Math.toDegrees(o.angle().toDouble()).toFloat())
        shadeRect(canvas, 0f, 0f, b[2], b[3], c0, c1, minOf(b[2], b[3]) * 0.35f, keyFor(12, b[2], b[3]))

        if (o.mat == Mat.WOOD) {
            line.color = 0x40FFFFFF
            line.strokeWidth = 0.03f
            var yy = -b[3] + 0.14f
            while (yy < b[3] - 0.06f) {
                canvas.drawLine(-b[2] * 0.85f, yy, b[2] * 0.85f, yy, line)
                yy += 0.22f
            }
        }
        if (o.mat == Mat.ICE) {
            line.color = 0x99FFFFFF
            line.strokeWidth = 0.025f
            canvas.drawLine(-b[2] * 0.7f, -b[3] * 0.2f, b[2] * 0.1f, b[3] * 0.55f, line)
            canvas.drawLine(-b[2] * 0.2f, -b[3] * 0.55f, b[2] * 0.5f, b[3] * 0.1f, line)
        }
        line.color = 0x33202A3A
        line.strokeWidth = 0.028f
        canvas.drawRoundRect(-b[2], -b[3], b[2], b[3], minOf(b[2], b[3]) * 0.35f, minOf(b[2], b[3]) * 0.35f, line)
        canvas.restore()
    }

    private fun drawBall(canvas: Canvas, o: GObj, t: Float) {
        val c = o.circles.firstOrNull() ?: return
        val r = c[2]
        val (light, dark) = when (o.mat) {
            Mat.RUBBER -> 0xFFFFB264.toInt() to 0xFFE0640F.toInt()
            Mat.METAL -> 0xFFDCE6F2.toInt() to 0xFF7E8FA8.toInt()
            Mat.ICE -> 0xFFE7FAFF.toInt() to 0xFF86CBE8.toInt()
            Mat.STONE -> 0xFF9FAABC.toInt() to 0xFF5E6B80.toInt()
            else -> 0xFFFFC979.toInt() to 0xFFD97B1A.toInt()
        }
        canvas.save()
        canvas.translate(o.posX() + c[0], o.posY() + c[1])
        canvas.rotate(Math.toDegrees(o.angle().toDouble()).toFloat())
        fill.shader = radial(
            keyFor(40 + o.mat.ordinal, r),
            -r * 0.3f, r * 0.32f, r * 1.35f,
            light, dark
        )
        canvas.drawCircle(0f, 0f, r, fill)
        fill.shader = null
        // highlight
        fill.color = 0xBBFFFFFF
        canvas.drawCircle(-r * 0.34f, r * 0.36f, r * 0.30f, fill)
        fill.color = 0x66FFFFFF
        canvas.drawCircle(-r * 0.12f, r * 0.5f, r * 0.12f, fill)
        line.color = 0x55202A3A
        line.strokeWidth = 0.035f
        canvas.drawCircle(0f, 0f, r - 0.01f, line)
        canvas.restore()
    }

    private fun drawBalloon(canvas: Canvas, o: GObj, t: Float) {
        val c = o.circles.firstOrNull() ?: return
        val r = c[2]
        val x = o.posX()
        val y = o.posY()
        // string
        line.color = 0x88202A3A
        line.strokeWidth = 0.02f
        strokePath.reset()
        strokePath.moveTo(x, y - r)
        var yy = y - r
        var i = 0
        while (yy > y - r - 1.1f) {
            yy -= 0.12f
            val xx = x + sin(t * 3f + i * 0.9f) * 0.03f
            strokePath.lineTo(xx, yy)
            i++
        }
        canvas.drawPath(strokePath, line)

        canvas.save()
        canvas.translate(x, y)
        fill.shader = radial(keyFor(41, r), -r * 0.3f, r * 0.3f, r * 1.3f, 0xFFFF9FB8.toInt(), 0xFFE23A63.toInt())
        canvas.drawCircle(0f, 0f, r, fill)
        fill.shader = null
        fill.color = 0xCCFFFFFF
        canvas.drawCircle(-r * 0.35f, r * 0.38f, r * 0.22f, fill)
        // knot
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
        canvas.rotate(Math.toDegrees(o.angle().toDouble()).toFloat())
        fill.color = 0x66CDEDFF
        line.color = 0xCCEAF9FF
        line.strokeWidth = 0.03f
        for (b in o.boxes) {
            canvas.drawRoundRect(b[0] - b[2], b[1] - b[3], b[0] + b[2], b[1] + b[3], 0.03f, 0.03f, fill)
            canvas.drawRoundRect(b[0] - b[2], b[1] - b[3], b[0] + b[2], b[1] + b[3], 0.03f, 0.03f, line)
        }
        // glossy streak on the left wall
        val b = o.boxes.getOrNull(1)
        if (b != null) {
            line.color = 0x99FFFFFF
            line.strokeWidth = 0.045f
            canvas.drawLine(b[0], b[1] - b[3] * 0.55f, b[0], b[1] + b[3] * 0.2f, line)
        }
        canvas.restore()
    }

    private fun drawStroke(canvas: Canvas, o: GObj) {
        val pts = o.pathLocal ?: return
        if (pts.size < 4) return
        canvas.save()
        canvas.translate(o.posX(), o.posY())
        canvas.rotate(Math.toDegrees(o.angle().toDouble()).toFloat())

        strokePath.reset()
        strokePath.moveTo(pts[0], pts[1])
        var i = 2
        while (i < pts.size - 2) {
            val cx = pts[i]
            val cy = pts[i + 1]
            val nx = pts[i + 2]
            val ny = pts[i + 3]
            strokePath.quadTo(cx, cy, (cx + nx) / 2f, (cy + ny) / 2f)
            i += 2
        }
        strokePath.lineTo(pts[pts.size - 2], pts[pts.size - 1])

        // soft ink shadow
        line.color = 0x22101820
        line.strokeWidth = o.thickness * 1.5f
        canvas.translate(0.02f, -0.05f)
        canvas.drawPath(strokePath, line)
        canvas.translate(-0.02f, 0.05f)

        // body
        line.color = 0xFF151B26.toInt()
        line.strokeWidth = o.thickness
        canvas.drawPath(strokePath, line)
        // subtle gradient sheen
        line.color = 0x33A9C4E8
        line.strokeWidth = o.thickness * 0.42f
        canvas.drawPath(strokePath, line)
        // top highlight
        line.color = 0x445F7AA8
        line.strokeWidth = o.thickness * 0.14f
        canvas.drawPath(strokePath, line)
        canvas.restore()
    }

    /** Wet ink preview of the stroke currently being drawn. */
    fun drawStrokePreview(canvas: Canvas, points: List<Vec2>, t: Float) {
        if (points.size < 2) {
            val p = points.firstOrNull() ?: return
            fill.color = 0xFF151B26.toInt()
            canvas.drawCircle(p.x, p.y, 0.09f + 0.01f * sin(t * 9f), fill)
            return
        }
        strokePath.reset()
        strokePath.moveTo(points[0].x, points[0].y)
        var i = 1
        while (i < points.size - 1) {
            val cx = points[i].x
            val cy = points[i].y
            val nx = points[i + 1].x
            val ny = points[i + 1].y
            strokePath.quadTo(cx, cy, (cx + nx) / 2f, (cy + ny) / 2f)
            i++
        }
        val last = points.last()
        strokePath.lineTo(last.x, last.y)

        line.color = 0x33E8A33D
        line.strokeWidth = 0.30f
        canvas.drawPath(strokePath, line)
        line.color = 0xFF1B2430.toInt()
        line.strokeWidth = 0.15f
        canvas.drawPath(strokePath, line)
        line.color = 0x66DCE9FF
        line.strokeWidth = 0.05f
        canvas.drawPath(strokePath, line)
        fill.color = 0xFF151B26.toInt()
        canvas.drawCircle(last.x, last.y, 0.085f, fill)
    }

    /** Dashed ghost of the level's solution. */
    fun drawHint(canvas: Canvas, hints: List<FloatArray>, alpha: Int) {
        line.color = Color.argb(alpha, 255, 178, 60)
        line.strokeWidth = 0.13f
        for (h in hints) {
            if (h.size < 4) continue
            strokePath.reset()
            strokePath.moveTo(h[0], h[1])
            var i = 2
            while (i < h.size - 1) {
                strokePath.lineTo(h[i], h[i + 1])
                i += 2
            }
            canvas.drawPath(strokePath, line)
        }
    }

    fun clearCache() = gradCache.clear()
}
