package com.arena.inkbrain.session

import com.arena.inkbrain.model.GoalType
import com.arena.inkbrain.model.Level
import com.arena.inkbrain.model.Mat
import com.arena.inkbrain.physics.Engine
import com.arena.inkbrain.physics.GObj
import com.arena.inkbrain.render.Fx
import com.arena.inkbrain.util.clamp
import com.arena.inkbrain.util.dist
import com.arena.inkbrain.util.wrapAngle
import org.jbox2d.common.Vec2
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

enum class PlayState { INTRO, PLAYING, WON, LOST }

class LevelSession(val level: Level) {

    val engine = Engine()
    val fx = Fx()

    var state: PlayState = PlayState.INTRO
        private set
    var introTime = 0f
    var playTime = 0f
    var timeLeft = level.time
    var strokesUsed = 0
    var stars = 0
    var shake = 0f
    var winTimer = 0f
    var loseTimer = 0f
    var failReason: Int = 0        // 0 = none, 1 = broken, 2 = out of ink
    var drawLimitReached = false
    var hintTime = 0f

    /** Camera height for this level: content top + a little headroom. */
    var viewHeight = 13f
        private set
    var lastStrokeError = 0f
    var totalSolveTime = 0f
    var onImpactSound: ((Float) -> Unit)? = null
    var onBreakSound: (() -> Unit)? = null

    val currentPoints = ArrayList<Vec2>(64)
    var drawing = false
        private set

    private var insideTimer = 0f
    private var trailTick = 0
    private var cachedGoalRect: FloatArray? = null
    private val targets = ArrayList<GObj>(4)
    private val touchTimers = HashMap<GObj, Float>()

    init {
        engine.onImpact = { _, x, y, strength ->
            fx.dust(x, y, (2 + (strength * 5).toInt()), 0.7f + strength)
            if (strength > 0.55f) shake = max(shake, strength * 0.5f)
            onImpactSound?.invoke(strength)
        }
        engine.onBreak = { obj ->
            fx.sparks(obj.posX(), obj.posY(), 18, 0xBFE9FF, 1.4f)
            fx.dust(obj.posX(), obj.posY(), 10, 1.2f, 0xE6F4FF)
            shake = max(shake, 0.8f)
            onBreakSound?.invoke()
        }
    }

    fun start(worldHeight: Float) {
        engine.load(level)
        viewHeight = computeViewHeight()
        engine.worldHeight = max(worldHeight, viewHeight)
        fx.clear()
        state = PlayState.INTRO
        introTime = 0f
        playTime = 0f
        timeLeft = level.time
        strokesUsed = 0
        stars = 0
        shake = 0f
        winTimer = 0f
        loseTimer = 0f
        failReason = 0
        drawLimitReached = false
        hintTime = 0f
        insideTimer = 0f
        touchTimers.clear()
        cachedGoalRect = engine.zoneRect(level.zoneTag)
        targets.clear()
        for (o in engine.objects) {
            if (o.tag == level.goalTag && o.type != com.arena.inkbrain.model.ObjType.PIVOT) targets.add(o)
        }
    }

    private fun computeViewHeight(): Float {
        var top = 7.5f
        for (o in engine.objects) {
            when (o.type) {
                com.arena.inkbrain.model.ObjType.GROUND,
                com.arena.inkbrain.model.ObjType.WALL -> continue
                else -> {}
            }
            var h = 0f
            val c = o.circles.firstOrNull()
            if (c != null) {
                h = c[2]
            } else {
                for (b in o.boxes) if (b[3] > h) h = b[3]
            }
            val t = o.posY() + h
            if (t > top) top = t
        }
        return (top + 1.6f).coerceIn(9f, 19.2f)
    }

    val maxTotalStrokes: Int get() = level.maxShapes + 4

    // ------------------------------------------------------------------ input

    fun canDrawAt(x: Float, y: Float): Boolean {
        if (state != PlayState.PLAYING) return false
        if (x < 0.2f || x > 10.6f || y < 0.2f || y > engine.worldHeight - 0.2f) return false
        for (z in engine.objects) {
            if (z.type != com.arena.inkbrain.model.ObjType.NODRAW) continue
            if (x > z.zx - z.zw / 2f && x < z.zx + z.zw / 2f &&
                y > z.zy - z.zh / 2f && y < z.zy + z.zh / 2f
            ) return false
        }
        return true
    }

    fun beginStroke(x: Float, y: Float): Boolean {
        if (state == PlayState.INTRO) state = PlayState.PLAYING
        if (state != PlayState.PLAYING) return false
        if (strokesUsed >= maxTotalStrokes) {
            drawLimitReached = true
            lastStrokeError = 0.7f
            return false
        }
        // don't even start inside solid geometry
        if (!engine.isFreeSpace(listOf(Vec2(x, y)), 0.02f)) {
            lastStrokeError = 0.5f
            return false
        }
        currentPoints.clear()
        currentPoints.add(Vec2(x, y))
        drawing = true
        return true
    }

    fun moveStroke(x: Float, y: Float) {
        if (!drawing) return
        val last = currentPoints.last()
        if (dist(last.x, last.y, x, y) < 0.055f) return
        if (currentPoints.size > 140) return
        currentPoints.add(Vec2(x, y))
    }

    /** true when a solid shape was created */
    fun endStroke(): Boolean {
        if (!drawing) return false
        drawing = false
        val raw = ArrayList(currentPoints)
        currentPoints.clear()
        if (raw.size < 2) return false

        var length = 0f
        for (i in 0 until raw.size - 1) length += dist(raw[i].x, raw[i].y, raw[i + 1].x, raw[i + 1].y)
        if (length < 0.16f) return false

        val simplified = simplify(raw, 0.045f)
        // trim the parts that overlap solid stuff / forbidden zones
        val allowed = ArrayList<Vec2>(simplified.size)
        for (p in simplified) {
            if (canDrawAt(p.x, p.y) && engine.isFreeSpace(listOf(p), 0.05f)) {
                allowed.add(p)
            }
        }
        if (allowed.size < 2) {
            lastStrokeError = 0.5f
            return false
        }
        if (!engine.isFreeSpace(allowed, 0.02f)) {
            lastStrokeError = 0.5f
            return false
        }

        val obj = engine.addStroke(allowed, Mat.INK, strokesUsed + 1) ?: return false
        strokesUsed++
        fx.inkDrop(allowed.first().x, allowed.first().y, 4)
        fx.inkDrop(allowed.last().x, allowed.last().y, 4)
        shake = max(shake, 0.12f)
        if (strokesUsed > level.maxShapes) drawLimitReached = true
        return obj.alive
    }

    fun cancelStroke() {
        drawing = false
        currentPoints.clear()
    }

    private fun simplify(pts: List<Vec2>, eps: Float): List<Vec2> {
        if (pts.size < 3) return pts
        val keep = BooleanArray(pts.size)
        keep[0] = true
        keep[pts.size - 1] = true
        rdp(pts, 0, pts.size - 1, eps, keep)
        val out = ArrayList<Vec2>(pts.size)
        for (i in pts.indices) if (keep[i]) out.add(pts[i])
        return if (out.size < 2) listOf(pts.first(), pts.last()) else out
    }

    private fun rdp(pts: List<Vec2>, start: Int, end: Int, eps: Float, keep: BooleanArray) {
        if (end <= start + 1) return
        var maxD = -1f
        var idx = -1
        val ax = pts[start].x
        val ay = pts[start].y
        val bx = pts[end].x
        val by = pts[end].y
        val dx = bx - ax
        val dy = by - ay
        val len = sqrt(dx * dx + dy * dy).coerceAtLeast(1e-5f)
        for (i in start + 1 until end) {
            val px = pts[i].x - ax
            val py = pts[i].y - ay
            val d = abs(px * dy - py * dx) / len
            if (d > maxD) {
                maxD = d
                idx = i
            }
        }
        if (maxD > eps && idx > 0) {
            keep[idx] = true
            rdp(pts, start, idx, eps, keep)
            rdp(pts, idx, end, eps, keep)
        }
    }

    // ------------------------------------------------------------------ update

    fun update(dt: Float) {
        when (state) {
            PlayState.INTRO -> {
                introTime += dt
                engine.step(dt * 0.4f)
                if (introTime > 0.65f && !drawing) state = PlayState.PLAYING
            }

            PlayState.PLAYING -> {
                playTime += dt
                timeLeft = max(0f, timeLeft - dt)
                engine.step(dt)
                if (checkFail()) {
                    state = PlayState.LOST
                    failReason = 1
                    loseTimer = 0f
                    fx.dust(5.4f, 3f, 0, 0f)
                    return
                }
                if (checkGoal()) {
                    state = PlayState.WON
                    winTimer = 0f
                    totalSolveTime = playTime
                    stars = 1
                    if (timeLeft > 0f) stars++
                    if (strokesUsed <= level.maxShapes) stars++
                    val gx = engine.zoneRect(level.zoneTag)?.let { it[0] + it[2] / 2f } ?: 5.4f
                    val gy = engine.zoneRect(level.zoneTag)?.let { it[1] + it[3] / 2f } ?: 3f
                    fx.confetti(gx, gy, 36)
                    fx.stars(gx, gy, 22)
                    fx.sparks(gx, gy, 14, 0xFFFFFF, 1.2f)
                    shake = max(shake, 0.55f)
                }
            }

            PlayState.WON -> {
                winTimer += dt
                engine.step(dt)
            }

            PlayState.LOST -> {
                loseTimer += dt
                engine.step(dt)
            }
        }

        fx.update(dt)
        shake = max(0f, shake - dt * 2.4f)
        hintTime = max(0f, hintTime - dt)
        lastStrokeError = max(0f, lastStrokeError - dt)
        for (o in engine.objects) if (o.hitFlash > 0f) o.hitFlash -= dt
        if (drawing) {
            // subtle particle trail while inking (throttled: every 3rd frame)
            trailTick++
            if (trailTick >= 3) {
                trailTick = 0
                val p = currentPoints.lastOrNull()
                if (p != null) fx.inkDrop(p.x, p.y, 1)
            }
        }
    }

    private fun checkFail(): Boolean {
        if (!level.failOnBreak) return false
        for (tag in engine.brokenTags) {
            if (tag == level.goalTag) return true
        }
        return false
    }

    fun requestHint() {
        if (level.hints.isEmpty()) {
            lastStrokeError = 0f
            return
        }
        hintTime = 3.2f
    }

    // ------------------------------------------------------------------ goals

    private fun vlen(o: GObj): Float {
        val v = o.body?.linearVelocity ?: return 0f
        return sqrt(v.x * v.x + v.y * v.y)
    }

    private fun circleInRect(x: Float, y: Float, r: Float, rect: FloatArray): Boolean {
        val left = rect[0]
        val bottom = rect[1]
        val right = rect[0] + rect[2]
        val top = rect[1] + rect[3]
        val cx = clamp(x, left, right)
        val cy = clamp(y, bottom, top)
        val dx = x - cx
        val dy = y - cy
        return dx * dx + dy * dy <= r * r
    }

    private fun checkGoal(): Boolean {
        val e = engine
        when (level.goalType) {
            GoalType.DRAW_ANY -> {
                return strokesUsed >= 1 && playTime > 0.25f
            }

            GoalType.TOUCH_ZONE -> {
                val rect = cachedGoalRect ?: e.zoneRect(level.zoneTag) ?: return false
                val objects = e.objects
                var i = 0
                while (i < objects.size) {
                    val o = objects[i]
                    i++
                    if (!o.alive || o.tag != level.goalTag || o.type == com.arena.inkbrain.model.ObjType.PIVOT) continue
                    val r = max(0.12f, o.boundRadius() * 0.62f)
                    if (circleInRect(o.posX(), o.posY(), r, rect)) return true
                }
                return false
            }

            GoalType.IN_ZONE, GoalType.ALL_IN_ZONE -> {
                val rect = cachedGoalRect ?: e.objectRect(level.zoneTag) ?: return false
                if (targets.isEmpty()) return false
                var allInside = true
                var anyInside = false
                for (o in targets) {
                    val inside = o.posX() > rect[0] + 0.02f && o.posX() < rect[0] + rect[2] - 0.02f &&
                        o.posY() > rect[1] && o.posY() < rect[1] + rect[3]
                    val slow = vlen(o) < 2.6f
                    if (inside && slow) {
                        anyInside = true
                        touchTimers[o] = (touchTimers[o] ?: 0f) + 0.016f
                    } else {
                        allInside = false
                        touchTimers[o] = 0f
                    }
                }
                if (level.goalType == GoalType.ALL_IN_ZONE) {
                    if (allInside && targets.all { (touchTimers[it] ?: 0f) > 0.24f }) return true
                } else {
                    if (anyInside && targets.any { (touchTimers[it] ?: 0f) > 0.24f }) return true
                }
                insideTimer += 0.016f
                return false
            }

            GoalType.TIP -> {
                val limit = Math.toRadians(level.param.toDouble()).toFloat()
                val objects = e.objects
                var i = 0
                while (i < objects.size) {
                    val o = objects[i]
                    i++
                    if (o.alive && o.tag == level.goalTag && abs(wrapAngle(o.angle())) > limit) return true
                }
                return false
            }

            GoalType.LIFT -> {
                val objects = e.objects
                var i = 0
                while (i < objects.size) {
                    val o = objects[i]
                    i++
                    if (o.alive && o.tag == level.goalTag && o.posY() > level.param) return true
                }
                return false
            }

            GoalType.BREAK -> {
                return e.brokenTags.contains(level.goalTag)
            }

            GoalType.HOLD -> {
                val rect = cachedGoalRect ?: e.zoneRect(level.zoneTag) ?: return false
                var held = false
                for (o in targets) {
                    if (o.posX() > rect[0] && o.posX() < rect[0] + rect[2] &&
                        o.posY() > rect[1] && o.posY() < rect[1] + rect[3] && vlen(o) < 1.2f
                    ) held = true
                }
                if (held) insideTimer += 0.016f else insideTimer = 0f
                return insideTimer > 1.2f
            }
        }
    }
}
