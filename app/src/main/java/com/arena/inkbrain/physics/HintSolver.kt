package com.arena.inkbrain.physics

import com.arena.inkbrain.model.GoalType
import com.arena.inkbrain.model.Level
import com.arena.inkbrain.model.ObjType
import com.arena.inkbrain.session.LevelSession
import com.arena.inkbrain.session.PlayState
import org.jbox2d.common.Vec2
import kotlin.math.abs

/**
 * Finds a *working* hint by actually playing the level.
 *
 * A candidate stroke is dropped into a fresh copy of the level and simulated; only
 * strokes that make the level win are kept. That is what makes the bulb button
 * trustworthy: the ghost line it shows is a proven solution, and because it was
 * validated against the real geometry it can never pass through a ball or a cup.
 */
object HintSolver {

    /** Returns a proven polyline (x0,y0,x1,y1,…) or null when search gave up. */
    fun solve(level: Level, maxSimSeconds: Float = 6f): FloatArray? {
        val candidates = candidates(level)
        for (c in candidates) {
            if (wins(level, c, maxSimSeconds)) return toFlat(c)
        }
        return null
    }

    /** Cheap validation only: the polyline lies in free space. */
    fun isFree(level: Level, flat: FloatArray): Boolean {
        val s = LevelSession(level)
        s.start(0f)
        val pts = toPoints(flat)
        if (pts.size < 2) return false
        return s.engine.isFreeSpace(pts, 0.09f)
    }

    private fun toFlat(pts: List<Vec2>): FloatArray {
        val out = FloatArray(pts.size * 2)
        for (i in pts.indices) {
            out[i * 2] = pts[i].x
            out[i * 2 + 1] = pts[i].y
        }
        return out
    }

    private fun toPoints(flat: FloatArray): List<Vec2> {
        val out = ArrayList<Vec2>(flat.size / 2)
        var i = 0
        while (i + 1 < flat.size) {
            out.add(Vec2(flat[i], flat[i + 1]))
            i += 2
        }
        return out
    }

    /**
     * Candidates are ramps around the moving objects, aimed at the goal: the shape a
     * player would actually draw.
     */
    private fun candidates(level: Level): List<List<Vec2>> {
        val out = ArrayList<List<Vec2>>(48)
        val goal = level.objects.firstOrNull { it.type == ObjType.GOAL }
        val gx = goal?.x ?: 5.4f
        val gy = (goal?.y ?: 1.5f) + 0.4f
        val movers = level.objects.filter {
            it.type == ObjType.BALL || it.type == ObjType.CRATE || it.type == ObjType.BALLOON
        }
        val anchors = if (movers.isEmpty()) listOf(Triple(5.4f, 6f, 0f)) else
            movers.map { Triple(it.x, it.y, 0f) }

        for ((ax, ay, _) in anchors) {
            val dx = gx - ax
            val dy = gy - ay
            val base = kotlin.math.atan2(dy, dx)
            val dist = kotlin.math.sqrt(dx * dx + dy * dy)
            val angles = floatArrayOf(-0.9f, -0.7f, -0.5f, -0.32f, -0.16f, 0f, 0.16f, 0.32f, 0.5f, 0.7f, 0.9f)
            val lengths = floatArrayOf(1.4f, 2.0f, 2.6f)
            val starts = floatArrayOf(0.55f, 0.9f)
            for (ang in angles) {
                for (len in lengths) {
                    for (startOff in starts) {
                        val a = base + ang
                        val sx = ax + kotlin.math.cos(a) * startOff
                        val sy = ay + kotlin.math.sin(a) * startOff - 0.35f
                        // a low ramp that catches the falling object reads best
                        if (sy < 0.5f) continue
                        val pts = listOf(
                            Vec2(sx, sy),
                            Vec2(sx + kotlin.math.cos(a) * len * 0.5f, sy + kotlin.math.sin(a) * len * 0.5f),
                            Vec2(sx + kotlin.math.cos(a) * len, sy + kotlin.math.sin(a) * len)
                        )
                        out.add(pts)
                    }
                }
            }
            // a short vertical wall right next to the object (deflection)
            for (h in floatArrayOf(0.7f, 1.1f)) {
                for (side in floatArrayOf(-1f, 1f)) {
                    val sx = ax + side * (0.9f + dist * 0.05f)
                    if (sx < 0.4f || sx > 10.4f) continue
                    out.add(listOf(Vec2(sx, ay - 0.3f), Vec2(sx, ay - 0.3f + h)))
                }
            }
        }
        return out
    }

    private fun wins(level: Level, pts: List<Vec2>, maxSeconds: Float): Boolean {
        val session = LevelSession(level)
        session.start(0f)
        session.skipIntro()
        if (!session.engine.isFreeSpace(pts, 0.08f)) return false
        session.forceStroke(pts)
        val step = 1f / 60f
        var t = 0f
        while (t < maxSeconds) {
            session.update(step)
            if (session.state == PlayState.WON) return true
            if (session.state == PlayState.LOST) return false
            t += step
        }
        return false
    }

    /** Level ids for which the level is about breaking things (no good ramp solution). */
    fun wantsBreakGoal(level: Level): Boolean = level.goalType == GoalType.BREAK

    fun hasMovers(level: Level): Boolean =
        level.objects.any { abs(it.speed) > 0.01f } || level.objects.any { it.type == ObjType.BALL }
}
