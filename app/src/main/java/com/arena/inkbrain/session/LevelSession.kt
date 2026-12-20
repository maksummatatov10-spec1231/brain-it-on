package com.arena.inkbrain.session

import com.arena.inkbrain.model.GoalType
import com.arena.inkbrain.model.Level
import com.arena.inkbrain.model.Mat
import com.arena.inkbrain.model.ObjType
import com.arena.inkbrain.physics.Engine
import com.arena.inkbrain.physics.GObj
import com.arena.inkbrain.util.clamp
import com.arena.inkbrain.util.dist
import com.arena.inkbrain.util.wrapAngle
import org.jbox2d.common.Vec2
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

enum class PlayState { INTRO, PLAYING, WON, LOST }

/**
 * One playable level: physics engine, pencil budget and the win / lose rules.
 *
 * Simulation is advanced with a fixed 120 Hz timestep so motion is identical on
 * every device and never jitters when a frame takes a little longer (that was the
 * source of the constant micro-stutter on levels).
 */
class LevelSession(val level: Level) {

    val engine = Engine()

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
    var failReason: Int = 0        // 0 = none, 1 = broken cup, 2 = out of ink / shapes
    var drawLimitReached = false
    var hintTime = 0f

    /** Pencil budget: metres of ink the player may still draw on this level. */
    var inkLeft: Float = level.ink
        private set
    var inkEmpty = false
        private set
    var blocked = false
        private set

    /** Camera height for this level: content top + a little headroom. */
    var viewHeight = 13f
        private set
    var lastStrokeError = 0f
    var totalSolveTime = 0f
    var onImpactSound: ((Float) -> Unit)? = null
    var onBreakSound: (() -> Unit)? = null

    val currentPoints = ArrayList<Vec2>(128)
    var drawing = false
        private set

    /** Ink that is being drawn right now: a real body that objects already collide with. */
    private var liveStroke: GObj? = null
    var inkSpent = 0f
        private set

    private var insideTimer = 0f
    private var accum = 0f
    private var cachedGoalRect: FloatArray? = null
    private val cachedZoneRect = FloatArray(4)
    private var hasCachedZone = false
    private val targets = ArrayList<GObj>(4)
    private val touchTimers = HashMap<GObj, Float>()

    val inkFrac: Float get() = if (level.ink <= 0f) 0f else (inkLeft / level.ink).coerceIn(0f, 1f)

    /** Money-style checks used for the three stars (all three are independent). */
    val timeOk: Boolean get() = timeLeft > 0f
    val inkOk: Boolean get() = inkSpent <= level.ink + 0.001f
    val shapesOk: Boolean get() = strokesUsed <= level.maxShapes
    val starsEarned: Int get() = (if (timeOk) 1 else 0) + (if (inkOk) 1 else 0) + (if (shapesOk) 1 else 0)

    private val drawLeft = 0.2f
    private val drawRight = 10.6f

    init {
        engine.onImpact = { _, _, _, strength ->
            if (strength > 0.55f) shake = max(shake, strength * 0.5f)
            onImpactSound?.invoke(strength)
        }
        engine.onBreak = { obj ->
            shake = max(shake, 0.8f)
            onBreakSound?.invoke()
            if (obj.tag == level.goalTag) failReason = 1
        }
    }

    fun start(worldHeight: Float) {
        engine.load(level)
        viewHeight = computeViewHeight()
        engine.worldHeight = max(worldHeight, viewHeight)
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
        accum = 0f
        inkLeft = level.ink
        inkSpent = 0f
        liveStroke = null
        inkEmpty = false
        blocked = false
        touchTimers.clear()
        hasCachedZone = false
        cachedGoalRect = engine.zoneRect(level.zoneTag)
        targets.clear()
        for (o in engine.objects) {
            if (o.tag == level.goalTag && o.type != ObjType.PIVOT) targets.add(o)
        }
    }

    private fun computeViewHeight(): Float {
        var top = 7.5f
        for (o in engine.objects) {
            when (o.type) {
                ObjType.GROUND, ObjType.WALL -> continue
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

    /** Test / hint tools: jump straight into the playable state. */
    fun skipIntro() {
        if (state == PlayState.INTRO) state = PlayState.PLAYING
    }

    fun forceStroke(points: List<Vec2>) {
        if (engine.addStroke(points, Mat.INK, strokesUsed + 1) != null) strokesUsed++
    }

    // ------------------------------------------------------------------ input

    fun canDrawAt(x: Float, y: Float): Boolean {
        if (state != PlayState.PLAYING) return false
        return inDrawableArea(x, y)
    }

    /** Bounds + "no draw" zones, independent of the current state. */
    fun inDrawableArea(x: Float, y: Float): Boolean {
        if (x < drawLeft || x > drawRight || y < 0.2f || y > engine.worldHeight - 0.2f) return false
        for (z in engine.objects) {
            if (z.type != ObjType.NODRAW) continue
            if (x > z.zx - z.zw / 2f && x < z.zx + z.zw / 2f &&
                y > z.zy - z.zh / 2f && y < z.zy + z.zh / 2f
            ) return false
        }
        return true
    }

    fun beginStroke(x: Float, y: Float): Boolean {
        if (state == PlayState.INTRO) state = PlayState.PLAYING
        if (state != PlayState.PLAYING) return false
        if (!canDrawAt(x, y)) {
            lastStrokeError = 0.5f
            return false
        }
        // don't even start inside solid geometry
        if (!engine.isFreeSpace(listOf(Vec2(x, y)), 0.02f)) {
            lastStrokeError = 0.5f
            return false
        }
        currentPoints.clear()
        currentPoints.add(Vec2(x, y))
        liveStroke?.let { engine.dropStroke(it) }
        liveStroke = engine.beginLiveStroke(x, y)
        drawing = true
        blocked = false
        return true
    }

    /**
     * Extends the stroke. The line stops exactly at the map border or at any solid
     * object (ball, platform, cup, ink already on the board); when the finger comes
     * back into free space the stroke snaps straight to it again.
     */
    fun moveStroke(x: Float, y: Float) {
        if (!drawing || liveStroke == null) return
        if (currentPoints.isEmpty()) return
        val bx = clamp(x, drawLeft, drawRight)
        val by = clamp(y, 0.2f, engine.worldHeight - 0.2f)
        val last = currentPoints.last()
        if (dist(last.x, last.y, bx, by) < 0.045f) return
        if (currentPoints.size > 260) return

        if (!canDrawAt(bx, by)) {
            blocked = true
            return
        }

        val t = engine.drawBlockT(last.x, last.y, bx, by, 0.1f)
        if (t < 0.999f) {
            val stopT = max(0f, t - 0.012f)
            val hx = last.x + (bx - last.x) * stopT
            val hy = last.y + (by - last.y) * stopT
            if (dist(last.x, last.y, hx, hy) > 0.035f) commit(hx, hy)
            blocked = true
            return
        }
        blocked = false
        commit(bx, by)
    }

    /** Adds a point and pays for it from the pencil budget. */
    private fun commit(x: Float, y: Float) {
        if (currentPoints.isEmpty()) {
            currentPoints.add(Vec2(x, y))
            return
        }
        val last = currentPoints.last()
        val len = dist(last.x, last.y, x, y)
        if (len < 1e-4f) return
        // the pencil budget is soft: you may keep drawing, you just lose the star
        inkLeft = max(0f, inkLeft - len)
        inkSpent += len
        if (inkSpent > level.ink) inkEmpty = true
        currentPoints.add(Vec2(x, y))
        liveStroke?.let { engine.extendStroke(it, x, y) }
    }

    /** true when a solid shape was created */
    fun endStroke(): Boolean {
        if (!drawing) return false
        drawing = false
        val stroke = liveStroke
        liveStroke = null
        val raw = ArrayList(currentPoints)
        currentPoints.clear()
        if (stroke == null || raw.size < 2) {
            stroke?.let { engine.dropStroke(it) }
            return false
        }
        var length = 0f
        for (i in 0 until raw.size - 1) length += dist(raw[i].x, raw[i].y, raw[i + 1].x, raw[i + 1].y)
        if (length < 0.16f) {
            engine.dropStroke(stroke)
            inkLeft = clamp(inkLeft + length, 0f, level.ink)
            inkSpent = max(0f, inkSpent - length)
            return false
        }
        engine.finishStroke(stroke)
        strokesUsed++
        shake = max(shake, 0.12f)
        if (strokesUsed > level.maxShapes) drawLimitReached = true
        return true
    }

    fun cancelStroke() {
        drawing = false
        currentPoints.clear()
        liveStroke?.let { engine.dropStroke(it) }
        liveStroke = null
        blocked = false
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

    /**
     * Fixed timestep: the world advances in fixed slices, no matter how the frame times
     * of the device look. 60 Hz with interpolation is half the physics work of 120 Hz and
     * still perfectly smooth, and the step budget keeps a heavy collision frame from
     * snowballing into a freeze.
     */
    fun update(dt: Float) {
        accum += dt.coerceIn(0f, 0.1f)
        var guard = 0
        while (accum >= STEP && guard < MAX_STEPS) {
            fixedStep(STEP)
            accum -= STEP
            guard++
        }
        if (accum > STEP * MAX_STEPS) accum = 0f
        // draw between the last two physics states instead of stepping more often
        engine.interpolate((accum / STEP).coerceIn(0f, 1f))

        shake = max(0f, shake - dt * 2.4f)
        hintTime = max(0f, hintTime - dt)
        lastStrokeError = max(0f, lastStrokeError - dt)
        if (!drawing) blocked = false
    }

    private fun fixedStep(dt: Float) {
        when (state) {
            PlayState.INTRO -> {
                introTime += dt
                engine.step(dt)
                if (introTime > 0.45f && !drawing) state = PlayState.PLAYING
            }

            PlayState.PLAYING -> {
                playTime += dt
                timeLeft = max(0f, timeLeft - dt)
                engine.step(dt)
                if (checkFail()) {
                    state = PlayState.LOST
                    failReason = 1
                    loseTimer = 0f
                    return
                }
                if (checkGoal(dt)) {
                    state = PlayState.WON
                    winTimer = 0f
                    totalSolveTime = playTime
                    stars = starsEarned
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
    }

    private fun checkFail(): Boolean {
        if (!level.failOnBreak) return false
        for (tag in engine.brokenTags) {
            if (tag == level.goalTag) return true
        }
        return false
    }

    /** Hint polylines clipped to the drawable, empty space: never through a ball or a cup. */
    var hintLines: List<FloatArray> = emptyList()
        private set

    fun requestHint() {
        if (level.hints.isEmpty()) {
            lastStrokeError = 0f
            return
        }
        hintLines = buildHintLines()
        if (hintLines.isEmpty()) hintLines = pokeHint()
        hintTime = if (hintLines.isEmpty()) 0f else 5f
    }

    /**
     * Fallback for levels whose authored hint does not fit on screen any more: a short
     * stroke right next to the object that has to move. Because fresh ink nudges what
     * it is drawn against, that is a real, working first move.
     */
    private fun pokeHint(): List<FloatArray> {
        val movers = engine.objects.filter {
            it.alive && (it.type == ObjType.BALL || it.type == ObjType.CRATE || it.type == ObjType.BALLOON)
        }
        val targets = if (movers.isEmpty()) engine.objects.filter { it.alive && it.body != null } else movers
        for (o in targets) {
            val cx = o.posX()
            val cy = o.posY()
            for (deg in 0 until 360 step 30) {
                val rad = Math.toRadians(deg.toDouble()).toFloat()
                val px = cx + kotlin.math.cos(rad) * 0.62f
                val py = cy + kotlin.math.sin(rad) * 0.62f
                val tx = -kotlin.math.sin(rad) * 0.42f
                val ty = kotlin.math.cos(rad) * 0.42f
                val x0 = px - tx
                val y0 = py - ty
                val x1 = px + tx
                val y1 = py + ty
                if (drawablePoint(x0, y0) && drawablePoint(x1, y1) &&
                    engine.drawBlockT(x0, y0, x1, y1, 0.04f) >= 0.999f
                ) {
                    return listOf(floatArrayOf(x0, y0, x1, y1))
                }
            }
        }
        return emptyList()
    }

    private fun drawablePoint(x: Float, y: Float): Boolean =
        inDrawableArea(x, y) && engine.isFreeSpace(listOf(Vec2(x, y)), 0.03f)

    private fun buildHintLines(): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        for (h in level.hints) {
            val n = h.size / 2
            if (n < 2) continue
            var cur = ArrayList<Float>(8)
            fun flush() {
                if (cur.size >= 4) out.add(cur.toFloatArray())
                cur = ArrayList(8)
            }
            var px = h[0]
            var py = h[1]
            if (drawablePoint(px, py)) {
                cur.add(px)
                cur.add(py)
            }
            for (i in 1 until n) {
                val x = h[i * 2]
                val y = h[i * 2 + 1]
                val t = engine.drawBlockT(px, py, x, y, 0.05f)
                val okEnd = drawablePoint(x, y)
                if (t < 0.999f) {
                    val sx = px + (x - px) * max(0f, t - 0.012f)
                    val sy = py + (y - py) * max(0f, t - 0.012f)
                    if (drawablePoint(sx, sy)) {
                        if (cur.isEmpty() && drawablePoint(px, py)) {
                            cur.add(px)
                            cur.add(py)
                        }
                        cur.add(sx)
                        cur.add(sy)
                    }
                    flush()
                    if (okEnd) {
                        cur.add(x)
                        cur.add(y)
                    }
                } else if (okEnd) {
                    if (cur.isEmpty() && drawablePoint(px, py)) {
                        cur.add(px)
                        cur.add(py)
                    }
                    cur.add(x)
                    cur.add(y)
                } else {
                    flush()
                }
                px = x
                py = y
            }
            flush()
        }
        return out
    }

    // ------------------------------------------------------------------ goals

    private fun vlen(o: GObj): Float {
        val b = o.body ?: return 0f
        val v = b.m_linearVelocity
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

    /** Zone rect without allocating: the goal zone of most levels never moves. */
    private fun zoneRect(): FloatArray? {
        if (hasCachedZone) return cachedZoneRect
        val r = engine.zoneRect(level.zoneTag) ?: return null
        System.arraycopy(r, 0, cachedZoneRect, 0, 4)
        hasCachedZone = true
        return cachedZoneRect
    }

    private fun checkGoal(dt: Float): Boolean {
        val e = engine
        when (level.goalType) {
            GoalType.DRAW_ANY -> {
                return strokesUsed >= 1 && playTime > 0.25f
            }

            GoalType.TOUCH_ZONE -> {
                val rect = zoneRect() ?: return false
                val objects = e.objects
                var i = 0
                while (i < objects.size) {
                    val o = objects[i]
                    i++
                    if (!o.alive || o.tag != level.goalTag || o.type == ObjType.PIVOT) continue
                    val r = max(0.12f, o.boundRadius() * 0.62f)
                    if (circleInRect(o.posX(), o.posY(), r, rect)) return true
                }
                return false
            }

            GoalType.IN_ZONE, GoalType.ALL_IN_ZONE -> {
                val rect = cachedGoalRect ?: zoneRect() ?: e.objectRect(level.zoneTag) ?: return false
                if (targets.isEmpty()) return false
                var allInside = true
                var anyInside = false
                for (o in targets) {
                    val inside = o.posX() > rect[0] + 0.02f && o.posX() < rect[0] + rect[2] - 0.02f &&
                        o.posY() > rect[1] && o.posY() < rect[1] + rect[3]
                    val slow = vlen(o) < 2.6f
                    if (inside && slow) {
                        anyInside = true
                        touchTimers[o] = (touchTimers[o] ?: 0f) + dt
                    } else {
                        allInside = false
                        touchTimers[o] = 0f
                    }
                }
                // explicit loops: these run on every physics step
                if (level.goalType == GoalType.ALL_IN_ZONE) {
                    if (!allInside) return false.also { insideTimer += dt }
                    var i = 0
                    while (i < targets.size) {
                        if ((touchTimers[targets[i]] ?: 0f) <= 0.24f) return false.also { insideTimer += dt }
                        i++
                    }
                    return true
                }
                if (anyInside) {
                    var i = 0
                    while (i < targets.size) {
                        if ((touchTimers[targets[i]] ?: 0f) > 0.24f) return true
                        i++
                    }
                }
                insideTimer += dt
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
                val rect = zoneRect() ?: return false
                var held = false
                for (o in targets) {
                    if (o.posX() > rect[0] && o.posX() < rect[0] + rect[2] &&
                        o.posY() > rect[1] && o.posY() < rect[1] + rect[3] && vlen(o) < 1.2f
                    ) held = true
                }
                if (held) insideTimer += dt else insideTimer = 0f
                return insideTimer > 1.2f
            }
        }
    }

    companion object {
        const val STEP = 1f / 60f
        const val MAX_STEPS = 3
    }
}
