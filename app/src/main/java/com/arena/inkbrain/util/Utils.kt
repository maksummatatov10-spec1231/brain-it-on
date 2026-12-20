package com.arena.inkbrain.util

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt
import java.util.Locale

fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

fun clamp01(v: Float): Float = if (v < 0f) 0f else if (v > 1f) 1f else v

fun clamp(v: Float, lo: Float, hi: Float): Float = if (v < lo) lo else if (v > hi) hi else v

fun smoothstep(e0: Float, e1: Float, x: Float): Float {
    if (e0 == e1) return if (x < e0) 0f else 1f
    val t = clamp01((x - e0) / (e1 - e0))
    return t * t * (3f - 2f * t)
}

fun easeOutCubic(t: Float): Float {
    val u = 1f - clamp01(t)
    return 1f - u * u * u
}

fun easeInCubic(t: Float): Float {
    val u = clamp01(t)
    return u * u * u
}

fun easeOutBack(t: Float): Float {
    val u = clamp01(t) - 1f
    return 1f + 2.4f * u.pow(3) + 1.4f * u.pow(2)
}

fun easeInOutSine(t: Float): Float = -(kotlin.math.cos(Math.PI * clamp01(t).toDouble()).toFloat() - 1f) / 2f

/** Wrap an angle to [-PI, PI]. */
fun wrapAngle(a: Float): Float {
    var x = a
    while (x > Math.PI) x -= (2 * Math.PI).toFloat()
    while (x < -Math.PI) x += (2 * Math.PI).toFloat()
    return x
}

fun dist(x1: Float, y1: Float, x2: Float, y2: Float): Float {
    val dx = x2 - x1
    val dy = y2 - y1
    return sqrt(dx * dx + dy * dy)
}

/** Seconds -> "12.4" (used for best-time labels). */
fun fmtSeconds(s: Float): String = String.format(Locale.US, "%.1f\"", s)

/** Smooth deterministic pseudo noise for background motion. */
fun waveNoise(t: Float, seed: Float): Float {
    val a = kotlin.math.sin(t * 0.31f + seed * 1.7f) * 0.5f
    val b = kotlin.math.sin(t * 0.17f + seed * 4.3f) * 0.3f
    val c = kotlin.math.sin(t * 0.53f + seed * 2.1f) * 0.2f
    return a + b + c
}

fun segLen(x1: Float, y1: Float, x2: Float, y2: Float): Float = abs(dist(x1, y1, x2, y2))
