package com.arena.inkbrain.render

import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Lightweight particle system living in world coordinates (meters).
 */
class Fx {

    class P(
        var x: Float = 0f,
        var y: Float = 0f,
        var vx: Float = 0f,
        var vy: Float = 0f,
        var life: Float = 1f,
        var maxLife: Float = 1f,
        var size: Float = 0.1f,
        var color: Int = 0xFF334155.toInt(),
        var kind: Int = 0,          // 0 dust, 1 confetti, 2 spark, 3 star
        var rot: Float = 0f,
        var vr: Float = 0f,
        var drag: Float = 0.98f,
        var gravity: Float = 9.8f
    )

    val parts = ArrayList<P>(256)
    private val rnd = Random(1234)
    private val starPath = android.graphics.Path().apply {
        for (i in 0 until 5) {
            val a = -Math.PI / 2 + i * 2 * Math.PI / 5
            val a2 = a + Math.PI / 5
            val x1 = cos(a).toFloat()
            val y1 = sin(a).toFloat()
            val x2 = (cos(a2) * 0.42f).toFloat()
            val y2 = (sin(a2) * 0.42f).toFloat()
            if (i == 0) moveTo(x1, y1) else lineTo(x1, y1)
            lineTo(x2, y2)
        }
        close()
    }

    val count: Int get() = parts.size

    fun clear() = parts.clear()

    fun dust(x: Float, y: Float, n: Int, strength: Float = 1f, color: Int = 0xFF8C97AC.toInt()) {
        for (i in 0 until n) {
            val a = rnd.nextFloat() * 6.283f
            val sp = 0.6f + rnd.nextFloat() * 2.6f
            parts.add(
                P(
                    x = x + cos(a) * 0.05f,
                    y = y + sin(a) * 0.05f,
                    vx = cos(a) * sp * strength,
                    vy = sin(a) * sp * strength * 0.7f + 0.4f,
                    life = 0.35f + rnd.nextFloat() * 0.35f,
                    maxLife = 0.7f,
                    size = 0.035f + rnd.nextFloat() * 0.07f,
                    color = color,
                    kind = 0,
                    drag = 0.90f,
                    gravity = 1.2f
                )
            )
        }
    }

    fun sparks(x: Float, y: Float, n: Int, color: Int = 0xFFFFB84D.toInt(), power: Float = 1f) {
        for (i in 0 until n) {
            val a = rnd.nextFloat() * 6.283f
            val sp = 1.5f + rnd.nextFloat() * 4.5f * power
            parts.add(
                P(
                    x = x,
                    y = y,
                    vx = cos(a) * sp,
                    vy = sin(a) * sp,
                    life = 0.4f + rnd.nextFloat() * 0.5f,
                    maxLife = 0.9f,
                    size = 0.03f + rnd.nextFloat() * 0.05f,
                    color = color,
                    kind = 2,
                    drag = 0.93f,
                    gravity = 4.5f
                )
            )
        }
    }

    fun inkDrop(x: Float, y: Float, n: Int = 5) {
        for (i in 0 until n) {
            val a = rnd.nextFloat() * 6.283f
            parts.add(
                P(
                    x = x,
                    y = y,
                    vx = cos(a) * rnd.nextFloat() * 1.4f,
                    vy = sin(a) * rnd.nextFloat() * 1.4f + 0.6f,
                    life = 0.5f + rnd.nextFloat() * 0.4f,
                    maxLife = 0.9f,
                    size = 0.03f + rnd.nextFloat() * 0.05f,
                    color = 0xFF1B2430.toInt(),
                    kind = 0,
                    drag = 0.9f,
                    gravity = 12f
                )
            )
        }
    }

    fun confetti(x: Float, y: Float, n: Int) {
        val colors = intArrayOf(
            0xFFFF8A3D.toInt(), 0xFF4FC3F7.toInt(), 0xFFFFD54F.toInt(),
            0xFF81C784.toInt(), 0xFFF06292.toInt()
        )
        for (i in 0 until n) {
            val a = -1.2f + rnd.nextFloat() * 2.4f
            val sp = 3.5f + rnd.nextFloat() * 6f
            parts.add(
                P(
                    x = x + (rnd.nextFloat() - 0.5f) * 1.2f,
                    y = y + rnd.nextFloat() * 0.4f,
                    vx = sin(a) * sp,
                    vy = cos(a) * sp * 0.8f + 2f,
                    life = 1.6f + rnd.nextFloat() * 1.2f,
                    maxLife = 2.8f,
                    size = 0.06f + rnd.nextFloat() * 0.07f,
                    color = colors[i % colors.size],
                    kind = 1,
                    rot = rnd.nextFloat() * 6.28f,
                    vr = (rnd.nextFloat() - 0.5f) * 12f,
                    drag = 0.985f,
                    gravity = 5.5f
                )
            )
        }
    }

    fun stars(x: Float, y: Float, n: Int) {
        for (i in 0 until n) {
            val a = rnd.nextFloat() * 6.283f
            val sp = 1.2f + rnd.nextFloat() * 3.5f
            parts.add(
                P(
                    x = x,
                    y = y,
                    vx = cos(a) * sp,
                    vy = sin(a) * sp + 1.6f,
                    life = 0.8f + rnd.nextFloat() * 0.7f,
                    maxLife = 1.5f,
                    size = 0.07f + rnd.nextFloat() * 0.08f,
                    color = 0xFFFFC94D.toInt(),
                    kind = 3,
                    rot = rnd.nextFloat() * 6.28f,
                    vr = (rnd.nextFloat() - 0.5f) * 6f,
                    drag = 0.94f,
                    gravity = 1.5f
                )
            )
        }
    }

    fun update(dt: Float) {
        if (parts.size > 320) {
            val drop = parts.size - 320
            for (k in 0 until drop) parts.removeAt(0)
        }
        var i = 0
        while (i < parts.size) {
            val p = parts[i]
            p.life -= dt
            if (p.life <= 0f) {
                parts.removeAt(i)
                continue
            }
            p.vy -= p.gravity * dt
            val dragK = Math.pow(p.drag.toDouble(), (dt * 60f).toDouble()).toFloat()
            p.vx *= dragK
            p.vy *= dragK
            p.x += p.vx * dt
            p.y += p.vy * dt
            p.rot += p.vr * dt
            i++
        }
    }

    fun draw(canvas: Canvas, paint: Paint) {
        for (p in parts) {
            val k = (p.life / p.maxLife).coerceIn(0f, 1f)
            paint.color = p.color
            paint.alpha = (255 * k * if (p.kind == 0) 0.75f else 1f).toInt().coerceIn(0, 255)
            val s = p.size * (0.6f + 0.4f * k)
            when (p.kind) {
                1 -> {
                    canvas.save()
                    canvas.rotate(Math.toDegrees(p.rot.toDouble()).toFloat(), p.x, p.y)
                    canvas.drawRect(
                        p.x - s, p.y - s * 0.45f,
                        p.x + s, p.y + s * 0.45f, paint
                    )
                    canvas.restore()
                }
                3 -> {
                    canvas.save()
                    canvas.translate(p.x, p.y)
                    canvas.rotate(Math.toDegrees(p.rot.toDouble()).toFloat())
                    canvas.scale(s, s)
                    canvas.drawPath(starPath, paint)
                    canvas.restore()
                }
                else -> canvas.drawCircle(p.x, p.y, s, paint)
            }
        }
        paint.alpha = 255
    }
}
