package com.arena.inkbrain.physics

import com.arena.inkbrain.model.GoalType
import com.arena.inkbrain.model.Level
import com.arena.inkbrain.model.ObjType
import com.arena.inkbrain.session.LevelSession
import com.arena.inkbrain.session.PlayState
import org.jbox2d.common.Vec2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Finds a *working* hint by actually playing the level.
 *
 * A candidate stroke is dropped into a fresh copy of the level and simulated; only
 * strokes that make the level win are kept. That is what makes the bulb button
 * trustworthy: the ghost line it shows is a proven solution, and because it was
 * validated against the real geometry it can never pass through a ball or a cup.
 */
object HintSolver {

    /** Returns a proven polyline (x0,y0,x1,y1,…) or null when the search gave up. */
    fun solve(level: Level, maxSimSeconds: Float = 5f): FloatArray? =
        search(level, maxSimSeconds).hint

    class Result(
        val hint: FloatArray?,
        val candidates: Int,
        val freeCount: Int,
        val authoredWins: Boolean
    )

    fun search(level: Level, maxSimSeconds: Float = 4.5f): Result {
        val list = candidates(level)
        val probe = LevelSession(level)
        probe.start(0f)
        var free = 0
        var authoredOk = false
        var result: FloatArray? = null
        for ((i, c) in list.withIndex()) {
            if (!probe.engine.isFreeSpace(c, 0.07f)) continue
            free++
            val session = LevelSession(level)
            session.start(0f)
            if (wins(session, c, maxSimSeconds)) {
                if (i < level.hints.size) authoredOk = true
                result = toFlat(c)
                break
            }
        }
        return Result(result, list.size, free, authoredOk)
    }

    /** true when the authored hint of the level already solves it */
    fun authoredWorks(level: Level): Boolean {
        for (h in level.hints) {
            val session = LevelSession(level)
            session.start(0f)
            if (!session.engine.isFreeSpace(toPoints(h), 0.07f)) continue
            if (wins(session, toPoints(h), 5f)) return true
        }
        return false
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
     * Candidates, most natural first:
     *  1. the shape the designer wrote for this level (kept when it really works),
     *  2. a slide from the moving object towards the mouth of the cup,
     *  3. short ramps and walls right next to the object.
     */
    private fun candidates(level: Level): List<List<Vec2>> {
        val out = ArrayList<List<Vec2>>(180)
        val seen = HashSet<String>()

        fun add(pts: List<Vec2>) {
            if (pts.size < 2) return
            val key = pts.joinToString("|") { "${(it.x * 10).toInt()},${(it.y * 10).toInt()}" }
            if (seen.add(key)) out.add(pts)
        }

        for (h in level.hints) {
            val pts = toPoints(h)
            if (pts.size >= 2) add(pts)
        }

        val goal = level.objects.firstOrNull { it.type == ObjType.GOAL }
        val gx = goal?.x ?: 5.4f
        val gy = goal?.y ?: 1.5f
        val mouth = Vec2(gx, gy + (goal?.h ?: 1.5f) * 0.5f + 0.55f)

        val movers = level.objects.filter {
            it.type == ObjType.BALL || it.type == ObjType.CRATE || it.type == ObjType.BALLOON
        }
        val anchors = ArrayList<Vec2>()
        if (movers.isEmpty()) anchors.add(Vec2(5.4f, 6f)) else movers.forEach { anchors.add(Vec2(it.x, it.y)) }

        if (goal != null && (level.goalType == GoalType.TIP || level.goalType == GoalType.HOLD)) {
            anchors.add(Vec2(goal.x, goal.y + 0.6f))
        }

        for (a in anchors) {
            // pokes: short strokes right next to the object, they give it a nudge
            for (deg in 0 until 360 step 30) {
                val rad = Math.toRadians(deg.toDouble()).toFloat()
                val px = a.x + cos(rad) * 0.62f
                val py = a.y + sin(rad) * 0.62f
                if (py < 0.5f || py > 18f) continue
                val tx = -sin(rad) * 0.42f
                val ty = cos(rad) * 0.42f
                add(listOf(Vec2(px - tx, py - ty), Vec2(px + tx, py + ty)))
            }
            val dx = mouth.x - a.x
            val dy = mouth.y - a.y
            val len = sqrt(dx * dx + dy * dy).coerceAtLeast(0.2f)
            val dirX = dx / len
            val dirY = dy / len
            // 2. slides towards the cup, started next to/under the object
            for (k in floatArrayOf(1.2f, 2.0f)) {
                for (side in floatArrayOf(-0.4f, 0f, 0.4f)) {
                    for (drop in floatArrayOf(0.6f, 1.4f)) {
                        val sx = a.x + dirX * k - dirY * side
                        val sy = a.y + dirY * k + dirX * side - drop
                        if (sy < 0.5f) continue
                        for (extra in floatArrayOf(3.0f, 5.0f, 7.0f)) {
                            add(listOf(Vec2(sx, sy), Vec2(sx + dirX * extra, sy + dirY * extra)))
                        }
                    }
                }
            }
            // 2b. a slide that ends right above the cup; the second variant curls
            // around the mouth so the object drops straight in
            for (drop in floatArrayOf(0.9f, 1.5f)) {
                for (side in floatArrayOf(-0.5f, 0f, 0.5f)) {
                    val sx = a.x + side
                    val sy = a.y - drop
                    if (sy < 0.5f) continue
                    for (endOff in floatArrayOf(-0.35f, 0f, 0.35f)) {
                        val ex = mouth.x + endOff
                        val ey = mouth.y + 0.45f
                        add(listOf(Vec2(sx, sy), Vec2(ex, ey)))
                        add(
                            listOf(
                                Vec2(sx, sy),
                                Vec2(ex + 0.55f, ey + 0.85f),
                                Vec2(ex - 0.25f, ey + 0.1f)
                            )
                        )
                    }
                }
            }
            // 3. compact ramps under the object
            for (ang in floatArrayOf(-0.35f, -0.18f, 0f, 0.18f, 0.35f)) {
                for (l in floatArrayOf(1.6f, 2.4f)) {
                    val sx = a.x - cos(ang) * 0.8f
                    val sy = a.y - 1.0f
                    if (sy < 0.5f) continue
                    add(
                        listOf(
                            Vec2(sx, sy),
                            Vec2(sx + cos(ang) * l * 0.5f, sy + sin(ang) * l * 0.5f),
                            Vec2(sx + cos(ang) * l, sy + sin(ang) * l)
                        )
                    )
                }
            }
            // 4. a short wall that deflects the object towards the goal
            for (h in floatArrayOf(0.8f, 1.2f)) {
                val sx = (a.x + mouth.x) * 0.5f
                val sy = maxOf(0.7f, minOf(a.y, mouth.y) - 0.2f)
                add(listOf(Vec2(sx, sy), Vec2(sx, sy + h)))
            }
        }
        return out
    }

    private fun winsFn(level: Level, pts: List<Vec2>, maxSeconds: Float): Boolean {
        val session = LevelSession(level)
        session.start(0f)
        if (!session.engine.isFreeSpace(pts, 0.07f)) return false
        return wins(session, pts, maxSeconds)
    }

    private fun wins(level: Level, pts: List<Vec2>, maxSeconds: Float): Boolean =
        winsFn(level, pts, maxSeconds)

    private fun wins(session: LevelSession, pts: List<Vec2>, maxSeconds: Float): Boolean {
        session.skipIntro()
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
}
