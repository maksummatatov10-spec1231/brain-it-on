package com.arena.inkbrain.physics

import com.arena.inkbrain.model.GoalType
import com.arena.inkbrain.model.Level
import com.arena.inkbrain.model.LevelObject
import com.arena.inkbrain.model.Mat
import com.arena.inkbrain.model.ObjType
import org.jbox2d.callbacks.ContactImpulse
import org.jbox2d.callbacks.ContactListener
import org.jbox2d.collision.Manifold
import org.jbox2d.collision.shapes.CircleShape
import org.jbox2d.collision.shapes.PolygonShape
import org.jbox2d.common.Vec2
import org.jbox2d.dynamics.Body
import org.jbox2d.dynamics.BodyDef
import org.jbox2d.dynamics.BodyType
import org.jbox2d.dynamics.FixtureDef
import org.jbox2d.dynamics.World
import org.jbox2d.dynamics.contacts.Contact
import org.jbox2d.dynamics.joints.DistanceJointDef
import org.jbox2d.dynamics.joints.RevoluteJointDef
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A single physical object in the world. Geometry is kept twice:
 *  - real Box2D bodies/fixtures (simulation)
 *  - simple local-space primitives (rendering, so visuals stay crisp at any DPI)
 */
class GObj(
    var type: ObjType,
    var body: Body?,
    var mat: Mat,
    var tag: String
) {
    /** local circles: cx, cy, r */
    val circles = ArrayList<FloatArray>()
    /** local boxes: cx, cy, hx, hy, angleRad */
    val boxes = ArrayList<FloatArray>()
    /** stroke polyline in body-local space: x0,y0,x1,y1... */
    var pathLocal: FloatArray? = null

    var thickness: Float = 0.15f

    // non-solid marker geometry (goal zones / no-draw areas), world space
    var zx: Float = 0f
    var zy: Float = 0f
    var zw: Float = 0f
    var zh: Float = 0f
    var alive: Boolean = true
    var broken: Boolean = false
    var isStroke: Boolean = false
    var strokeIndex: Int = 0
    /** body-local centre of mass (the painter has to subtract it) */
    var comX: Float = 0f
    var comY: Float = 0f
    /** The cup is a goal container: it must never shatter. */
    var unbreakable: Boolean = false

    // animated props
    var phase: Float = 0f
    var baseX: Float = 0f
    var range: Float = 0f
    var speed: Float = 0f
    var slideDir: Float = 1f
    var hitFlash: Float = 0f
    var glow: Float = 0f
    var seed: Float = 0f

    val isStatic: Boolean
        get() = body?.type == BodyType.STATIC

    // Render transform, interpolated between physics steps. Reading it never allocates
    // (jBox2D's getPosition() hands out a fresh Vec2 on every call).
    var rx: Float = 0f
    var ry: Float = 0f
    var ra: Float = 0f

    // cached render path for ink strokes (rebuilt only when the stroke changes)
    var drawPath: android.graphics.Path? = null
    var pathVersion: Int = 0
    var drawnVersion: Int = -1

    fun posX(): Float = rx
    fun posY(): Float = ry
    fun angle(): Float = ra

    /** Copies the live body transform into the render transform. */
    fun syncRender() {
        val b = body
        if (b == null) {
            rx = 0f
            ry = 0f
            ra = 0f
            return
        }
        rx = b.m_sweep.c.x
        ry = b.m_sweep.c.y
        ra = b.m_sweep.a
    }

    /** Rough bounding radius, used for goal checks and draw-collision checks. */
    fun boundRadius(): Float {
        var r = 0.1f
        for (c in circles) r = max(r, c[2] + max(abs(c[0]), abs(c[1])))
        for (b in boxes) r = max(r, sqrt(b[2] * b[2] + b[3] * b[3]) + max(abs(b[0]), abs(b[1])))
        return r
    }
}

class Engine {

    var world: World = World(Vec2(0f, -11.8f))
        private set

    val objects = ArrayList<GObj>()
    private val fixedBoxes = ArrayList<FloatArray>() // x, y, hx, hy, angle (world space)
    private val toDestroy = ArrayList<GObj>()
    private val pendingBreaks = HashMap<GObj, Float>()
    private val forceTmp = Vec2()

    var level: Level? = null
    var elapsed: Float = 0f
    val brokenTags = ArrayList<String>()
    var worldHeight: Float = 19.2f

    /** (obj, x, y, strength) */
    var onImpact: ((GObj, Float, Float, Float) -> Unit)? = null
    /** obj that shattered */
    var onBreak: ((GObj) -> Unit)? = null

    private val listener = object : ContactListener {
        override fun beginContact(contact: Contact) {}

        override fun endContact(contact: Contact) {}

        override fun preSolve(contact: Contact, oldManifold: Manifold) {}

        override fun postSolve(contact: Contact, impulse: ContactImpulse) {
            var total = 0f
            for (v in impulse.normalImpulses) total += v
            if (total <= 0.2f) return

            val a = contact.fixtureA.body?.userData as? GObj
            val b = contact.fixtureB.body?.userData as? GObj
            handleImpulse(a, b, total)
        }
    }

    private fun handleImpulse(a: GObj?, b: GObj?, total: Float) {
        // no temporary arrays here: this runs for every contact of every step
        var o = a
        var n = 0
        while (n < 2) {
            if (o != null && o.alive && (o.mat == Mat.GLASS || o.mat == Mat.ICE) && !o.unbreakable) {
                pendingBreaks[o] = (pendingBreaks[o] ?: 0f) + total
            }
            o = b
            n++
        }
        val strength = min(1f, total / 14f)
        if (total > 1.1f) {
            val target = if ((a?.isStatic == true) && b != null) b else (a ?: b) ?: return
            val x = target.posX()
            val y = target.posY()
            onImpact?.invoke(target, x, y, strength)
        }
    }

    /**
     * Smooths rendering between physics steps: bodies are drawn one step behind, mixed
     * with the leftover accumulator, so 60 Hz physics still looks smooth at 90/120 Hz.
     */
    fun interpolate(alpha: Float) {
        val a = if (alpha < 0f) 0f else if (alpha > 1f) 1f else alpha
        var i = 0
        while (i < objects.size) {
            val o = objects[i]
            i++
            val b = o.body
            if (b == null) {
                o.rx = 0f
                o.ry = 0f
                o.ra = 0f
                continue
            }
            val sw = b.m_sweep
            o.rx = sw.c0.x + (sw.c.x - sw.c0.x) * a
            o.ry = sw.c0.y + (sw.c.y - sw.c0.y) * a
            o.ra = sw.a0 + (sw.a - sw.a0) * a
        }
    }

    fun load(level: Level) {
        world = World(Vec2(0f, -11.8f))
        world.setContactListener(listener)
        objects.clear()
        fixedBoxes.clear()
        toDestroy.clear()
        pendingBreaks.clear()
        brokenTags.clear()
        this.level = level
        elapsed = 0f
        for (o in level.objects) {
            createObject(o)
        }
        interpolate(1f)
        // The goal cup must stay intact: glass only shatters on levels that ask for it.
        if (level.goalType != com.arena.inkbrain.model.GoalType.BREAK) {
            for (g in objects) if (g.mat == Mat.GLASS) g.unbreakable = true
        }
    }

    // ------------------------------------------------------------------ creation

    private fun newBody(type: BodyType, x: Float, y: Float, angle: Float): Body {
        val def = BodyDef()
        def.type = type
        def.position.set(x, y)
        def.angle = angle
        def.allowSleep = true
        return world.createBody(def)
    }

    private fun fixtureDensity(mat: Mat): Float = mat.density

    private fun createObject(o: LevelObject) {
        val angle = Math.toRadians(o.angleDeg.toDouble()).toFloat()
        when (o.type) {
            ObjType.GROUND, ObjType.PLATFORM, ObjType.WALL -> {
                val b = newBody(BodyType.STATIC, o.x, o.y, angle)
                addBoxFixture(b, 0f, 0f, o.w / 2f, o.h / 2f, 0f, o.mat, 1f)
                val g = GObj(o.type, b, o.mat, o.tag)
                g.boxes.add(floatArrayOf(0f, 0f, o.w / 2f, o.h / 2f, 0f))
                b.userData = g
                fixedBoxes.add(floatArrayOf(o.x, o.y, o.w / 2f, o.h / 2f, angle))
                objects.add(g)
            }

            ObjType.PIVOT -> {
                val b = newBody(BodyType.STATIC, o.x, o.y, 0f)
                val g = GObj(o.type, b, Mat.STONE, o.tag)
                b.userData = g
                objects.add(g)
            }

            ObjType.BALL -> {
                val b = newBody(BodyType.DYNAMIC, o.x, o.y, 0f)
                val cs = CircleShape()
                cs.m_radius = o.r
                val fd = FixtureDef()
                fd.shape = cs
                fd.density = o.mat.density
                fd.friction = o.mat.friction
                fd.restitution = o.mat.restitution
                b.createFixture(fd)
                b.linearVelocity = Vec2(o.vx, o.vy)
                b.isBullet = false
                val g = GObj(o.type, b, o.mat, o.tag)
                g.circles.add(floatArrayOf(0f, 0f, o.r))
                g.seed = (o.x * 3.7f + o.y * 1.3f) % 10f
                b.userData = g
                objects.add(g)
            }

            ObjType.CRATE -> {
                val b = newBody(BodyType.DYNAMIC, o.x, o.y, angle)
                addBoxFixture(b, 0f, 0f, o.w / 2f, o.h / 2f, 0f, o.mat, 1f)
                b.linearVelocity = Vec2(o.vx, o.vy)
                val g = GObj(o.type, b, o.mat, o.tag)
                g.boxes.add(floatArrayOf(0f, 0f, o.w / 2f, o.h / 2f, 0f))
                b.userData = g
                objects.add(g)
            }

            ObjType.PLANK -> {
                val b = newBody(BodyType.DYNAMIC, o.x, o.y, angle)
                addBoxFixture(b, 0f, 0f, o.w / 2f, o.h / 2f, 0f, o.mat, 1f)
                val g = GObj(o.type, b, o.mat, o.tag)
                g.boxes.add(floatArrayOf(0f, 0f, o.w / 2f, o.h / 2f, 0f))
                b.userData = g
                objects.add(g)
            }

            ObjType.GLASS -> {
                val b = newBody(if (o.speed > 0f) BodyType.KINEMATIC else BodyType.DYNAMIC, o.x, o.y, angle)
                val wall = min(0.14f, o.w * 0.18f)
                // bottom
                addBoxFixture(b, 0f, -o.h / 2f + wall / 2f, o.w / 2f, wall / 2f, 0f, o.mat, 1f)
                // sides
                addBoxFixture(b, -o.w / 2f + wall / 2f, 0f, wall / 2f, o.h / 2f, 0f, o.mat, 1f)
                addBoxFixture(b, o.w / 2f - wall / 2f, 0f, wall / 2f, o.h / 2f, 0f, o.mat, 1f)
                val g = GObj(o.type, b, o.mat, o.tag)
                g.boxes.add(floatArrayOf(0f, -o.h / 2f + wall / 2f, o.w / 2f, wall / 2f, 0f))
                g.boxes.add(floatArrayOf(-o.w / 2f + wall / 2f, 0f, wall / 2f, o.h / 2f, 0f))
                g.boxes.add(floatArrayOf(o.w / 2f - wall / 2f, 0f, wall / 2f, o.h / 2f, 0f))
                g.thickness = wall
                if (o.speed > 0f) {
                    g.baseX = o.x
                    g.range = o.range
                    g.speed = o.speed
                    g.slideDir = 1f
                    b.linearVelocity = Vec2(g.speed, 0f)
                }
                b.userData = g
                objects.add(g)
            }

            ObjType.SEESAW -> {
                val pivot = newBody(BodyType.STATIC, o.x, o.y, 0f)
                val plank = newBody(BodyType.DYNAMIC, o.x, o.y + 0.02f, 0f)
                addBoxFixture(plank, 0f, 0f, o.w / 2f, o.h / 2f, 0f, o.mat, 1f)
                plank.angularDamping = 0.6f
                val g = GObj(ObjType.SEESAW, plank, o.mat, o.tag)
                g.boxes.add(floatArrayOf(0f, 0f, o.w / 2f, o.h / 2f, 0f))
                plank.userData = g
                val pg = GObj(ObjType.PIVOT, pivot, Mat.STONE, "pivot")
                pivot.userData = pg
                val jd = RevoluteJointDef()
                jd.initialize(pivot, plank, Vec2(o.x, o.y))
                world.createJoint(jd)
                objects.add(g)
                objects.add(pg)
            }

            ObjType.BALLOON -> {
                val b = newBody(BodyType.DYNAMIC, o.x, o.y, 0f)
                val cs = CircleShape()
                cs.m_radius = o.r
                val fd = FixtureDef()
                fd.shape = cs
                fd.density = o.mat.density
                fd.friction = o.mat.friction
                fd.restitution = o.mat.restitution
                b.createFixture(fd)
                b.gravityScale = 0f
                b.linearDamping = 1.6f
                b.angularDamping = 1.6f
                val g = GObj(ObjType.BALLOON, b, Mat.BALLOON, o.tag)
                g.circles.add(floatArrayOf(0f, 0f, o.r))
                g.seed = (o.x * 2.1f + o.y) % 7f
                b.userData = g
                objects.add(g)

                // optional rope: attach to a body with the same tag + "_crate"
                val anchorTag = o.tag.ifEmpty { "balloon" } + "_crate"
                val cargoBody = objects.firstOrNull { it.tag == anchorTag && it.alive }?.body
                if (cargoBody != null) {
                    val djd = DistanceJointDef()
                    djd.initialize(b, cargoBody, Vec2(o.x, o.y - o.r), cargoBody.position)
                    djd.length = 1.4f
                    djd.frequencyHz = 3.2f
                    djd.dampingRatio = 0.35f
                    world.createJoint(djd)
                }
            }

            ObjType.MAGNET -> {
                val b = newBody(BodyType.STATIC, o.x, o.y, angle)
                addBoxFixture(b, 0f, 0f, o.w / 2f, o.h / 2f, 0f, Mat.METAL, 1f)
                val g = GObj(o.type, b, Mat.METAL, o.tag)
                g.boxes.add(floatArrayOf(0f, 0f, o.w / 2f, o.h / 2f, 0f))
                b.userData = g
                fixedBoxes.add(floatArrayOf(o.x, o.y, o.w / 2f, o.h / 2f, angle))
                objects.add(g)
            }

            ObjType.SLIDER -> {
                val b = newBody(BodyType.KINEMATIC, o.x, o.y, 0f)
                addBoxFixture(b, 0f, 0f, o.w / 2f, o.h / 2f, 0f, o.mat, 1f)
                val g = GObj(o.type, b, o.mat, o.tag)
                g.boxes.add(floatArrayOf(0f, 0f, o.w / 2f, o.h / 2f, 0f))
                g.baseX = o.x
                g.range = o.range
                g.speed = o.speed
                g.slideDir = 1f
                b.linearVelocity = Vec2(g.speed * g.slideDir, 0f)
                b.userData = g
                objects.add(g)
            }

            ObjType.GOAL, ObjType.NODRAW, ObjType.NOTE -> {
                // zones have no body; they still need a usable tag for lookups
                val zoneTag = o.tag.ifEmpty { if (o.type == ObjType.GOAL) "goal" else "nodraw" }
                val g = GObj(o.type, null, o.mat, zoneTag)
                g.zx = o.x
                g.zy = o.y
                g.zw = o.w
                g.zh = o.h
                g.seed = o.r
                objects.add(g)
            }
        }
    }

    private fun addBoxFixture(
        body: Body,
        cx: Float,
        cy: Float,
        hx: Float,
        hy: Float,
        angle: Float,
        mat: Mat,
        densityScale: Float
    ) {
        val ps = PolygonShape()
        ps.setAsBox(hx, hy, Vec2(cx, cy), angle)
        val fd = FixtureDef()
        fd.shape = ps
        fd.density = fixtureDensity(mat) * densityScale
        fd.friction = mat.friction
        fd.restitution = mat.restitution
        body.createFixture(fd)
    }

    // ------------------------------------------------------------------ drawing

    /** True when a stroke with the given points would not intersect solid geometry. */
    fun isFreeSpace(points: List<Vec2>, radius: Float): Boolean {
        for (p in points) {
            if (p.x < 0.15f || p.x > 10.65f || p.y < 0.15f || p.y > worldHeight - 0.1f) return false
            for (f in fixedBoxes) {
                val cosA = cos(f[4])
                val sinA = sin(f[4])
                val dx = p.x - f[0]
                val dy = p.y - f[1]
                val lx = dx * cosA + dy * sinA
                val ly = -dx * sinA + dy * cosA
                if (abs(lx) < f[2] + radius && abs(ly) < f[3] + radius) return false
            }
        }
        for (o in objects) {
            if (!o.alive || o.body == null) continue
            if (o.isStatic) continue
            if (o.type == ObjType.BALLOON) continue
            val r = o.boundRadius() + radius
            for (p in points) {
                val dx = p.x - o.posX()
                val dy = p.y - o.posY()
                if (dx * dx + dy * dy < r * r) return false
            }
        }
        return true
    }

    // ------------------------------------------------- incremental ("live") ink
    // The stroke is a real, solid body from the very first pixel: while the finger
    // draws, a falling object already collides with it.

    private var liveFixX = 0f
    private var liveFixY = 0f
    private var liveFixGap = 0.2f

    fun beginLiveStroke(x: Float, y: Float): GObj {
        val b = newBody(BodyType.STATIC, 0f, 0f, 0f)
        val g = GObj(ObjType.NOTE, b, Mat.INK, "stroke")
        g.isStroke = true
        g.thickness = 0.23f
        g.pathLocal = floatArrayOf(x, y)
        b.userData = g
        objects.add(g)
        liveFixX = x
        liveFixY = y
        liveFixGap = 0.3f
        g.syncRender()
        g.pathVersion++
        return g
    }

    /** Adds a solid segment between the last fixture point and (x, y). */
    fun extendStroke(g: GObj, x: Float, y: Float): Boolean {
        val b = g.body ?: return false
        val p = g.pathLocal ?: return false
        val n = p.size / 2
        val dx = x - liveFixX
        val dy = y - liveFixY
        val len = sqrt(dx * dx + dy * dy)
        val cxp = p[(n - 1) * 2]
        val cyp = p[(n - 1) * 2 + 1]
        val pathDx = x - cxp
        val pathDy = y - cyp
        if (pathDx * pathDx + pathDy * pathDy < 1e-6f) return false
        g.pathLocal = p + floatArrayOf(x, y)
        g.pathVersion++
        // fixtures every ~0.2 m keep the body cheap while still following the finger;
        // very long strokes grow the gap so the fixture count stays bounded
        if (len < liveFixGap) return true
        liveFixGap = min(2.4f, liveFixGap + 0.03f)
        val ang = atan2(dy, dx)
        val lx = (liveFixX + x) / 2f
        val ly = (liveFixY + y) / 2f
        addBoxFixture(b, lx, ly, len / 2f + 0.23f * 0.42f, 0.115f, ang, Mat.INK, 1f)
        g.boxes.add(floatArrayOf(lx, ly, len / 2f + 0.23f * 0.42f, 0.115f, ang))
        liveFixX = x
        liveFixY = y
        return true
    }

    fun dropStroke(g: GObj) {
        g.alive = false
        g.body?.let { world.destroyBody(it) }
        g.body = null
        objects.remove(g)
    }

    /**
     * Called when the finger lifts. While it is being drawn the stroke is a wall the
     * world already collides with; the moment it is released it turns into a body of
     * its own, so gravity pulls it down and it falls onto whatever is below.
     *
     * The static body is rebuilt as a dynamic one centred on the stroke itself, so the
     * drawn geometry does not jump when the centre of mass is computed.
     */
    fun finishStroke(g: GObj) {
        val pts = g.pathLocal ?: return
        if (pts.size < 4 || g.boxes.isEmpty()) return
        val old = g.body ?: return

        var cx = 0f
        var cy = 0f
        for (b in g.boxes) {
            cx += b[0]
            cy += b[1]
        }
        cx /= g.boxes.size
        cy /= g.boxes.size

        world.destroyBody(old)
        val nb = newBody(BodyType.DYNAMIC, cx, cy, 0f)
        nb.userData = g
        g.body = nb
        for (b in g.boxes) {
            b[0] -= cx
            b[1] -= cy
            addBoxFixture(nb, b[0], b[1], b[2], b[3], b[4], Mat.INK, 1f)
        }
        val np = FloatArray(pts.size)
        var i = 0
        while (i + 1 < pts.size) {
            np[i] = pts[i] - cx
            np[i + 1] = pts[i + 1] - cy
            i += 2
        }
        g.pathLocal = np

        var f = nb.fixtureList
        while (f != null) {
            f.friction = 0.9f
            f.restitution = 0f
            f = f.next
        }
        nb.resetMassData()
        nb.linearDamping = 0.12f
        nb.angularDamping = 0.85f
        nb.isAwake = true
        g.comX = nb.localCenter.x
        g.comY = nb.localCenter.y
        g.pathVersion++
        g.syncRender()
    }

    private fun nudgeFromStroke(pts: FloatArray) {
        var cx = 0f
        var cy = 0f
        var n = 0
        var i = 0
        while (i + 1 < pts.size) {
            cx += pts[i]
            cy += pts[i + 1]
            n++
            i += 2
        }
        if (n == 0) return
        cx /= n
        cy /= n
        for (o in objects) {
            if (!o.alive || o.isStroke || o.body == null || o.isStatic) continue
            when (o.type) {
                ObjType.GOAL, ObjType.NODRAW, ObjType.PIVOT, ObjType.NOTE, ObjType.MAGNET -> continue
                else -> {}
            }
            val bb = o.body ?: continue
            val ox = o.posX()
            val oy = o.posY()
            var minD = 1e9f
            i = 0
            while (i + 1 < pts.size) {
                val ddx = pts[i] - ox
                val ddy = pts[i + 1] - oy
                val dd = sqrt(ddx * ddx + ddy * ddy)
                if (dd < minD) minD = dd
                i += 2
            }
            val reach = o.boundRadius() + 0.5f
            if (minD > reach) continue
            var dx = ox - cx
            var dy = oy - cy
            var d = sqrt(dx * dx + dy * dy)
            if (d < 1e-3f) {
                dx = 0f
                dy = 1f
                d = 1f
            }
            val k = bb.mass * 2.1f * (1f - minD / reach).coerceIn(0.15f, 1f)
            bb.isAwake = true
            bb.applyLinearImpulse(Vec2(dx / d * k, dy / d * k), bb.worldCenter)
        }
    }

    fun addStroke(points: List<Vec2>, mat: Mat = Mat.INK, index: Int = 1): GObj? {
        if (points.size < 2) return null
        val th = 0.23f
        // cap the amount of fixtures: a stroke never needs more than ~40 boxes
        val pts = if (points.size > 41) decimate(points, 41) else points
        var cx = 0f
        var cy = 0f
        for (p in pts) {
            cx += p.x
            cy += p.y
        }
        cx /= pts.size
        cy /= pts.size

        // Ink freezes where it is drawn (like in Brain It On): a solid, static shape.
        // Dynamic ink used to fall straight down, which made ramps useless and made
        // every hint look broken.
        val b = newBody(BodyType.STATIC, cx, cy, 0f)
        val g = GObj(ObjType.NOTE, b, mat, "stroke")
        g.isStroke = true
        g.thickness = th
        g.strokeIndex = index

        for (i in 0 until pts.size - 1) {
            val a = pts[i]
            val c = pts[i + 1]
            val dx = c.x - a.x
            val dy = c.y - a.y
            val len = sqrt(dx * dx + dy * dy)
            if (len < 0.02f) continue
            val ang = atan2(dy, dx)
            val lx = (a.x + c.x) / 2f - cx
            val ly = (a.y + c.y) / 2f - cy
            addBoxFixture(b, lx, ly, len / 2f + th * 0.42f, th / 2f, ang, mat, 1f)
            g.boxes.add(floatArrayOf(lx, ly, len / 2f + th * 0.42f, th / 2f, ang))
        }
        if (g.boxes.isEmpty()) {
            world.destroyBody(b)
            return null
        }

        val flat = FloatArray(pts.size * 2)
        for (i in pts.indices) {
            flat[i * 2] = pts[i].x - cx
            flat[i * 2 + 1] = pts[i].y - cy
        }
        g.pathLocal = flat
        b.userData = g
        objects.add(g)

        // Finish a stroke next to an object and it gets a friendly nudge, like the
        // real game where the ink physically shoves things it is drawn against.
        nudgeFromStroke(flat.let { arr ->
            val out = FloatArray(arr.size)
            var k = 0
            while (k + 1 < arr.size) {
                out[k] = arr[k] + cx
                out[k + 1] = arr[k + 1] + cy
                k += 2
            }
            out
        })
        return g
    }

    private fun decimate(points: List<Vec2>, maxCount: Int): List<Vec2> {
        val step = (points.size - 1).toFloat() / (maxCount - 1)
        val out = ArrayList<Vec2>(maxCount)
        for (i in 0 until maxCount) {
            val idx = (i * step).toInt().coerceIn(0, points.size - 1)
            out.add(points[idx])
        }
        return out
    }

    // ------------------------------------------------------------------ stepping

    fun step(dt: Float) {
        val d = min(dt, 1f / 45f)
        elapsed += d

        // magnets pull metal
        var mi = 0
        while (mi < objects.size) {
            val m = objects[mi]
            mi++
            if (m.type != ObjType.MAGNET || !m.alive) continue
            m.glow = min(1f, m.glow + d * 2f)
            val mx = m.posX()
            val my = m.posY()
            var oi = 0
            while (oi < objects.size) {
                val o = objects[oi]
                oi++
                if (!o.alive || o.mat != Mat.METAL || o.body == null || o.type == ObjType.MAGNET) continue
                val dx = mx - o.posX()
                val dy = my - o.posY()
                val d2 = dx * dx + dy * dy
                if (d2 > 30f) continue
                val dist = max(0.7f, sqrt(d2))
                val accel = min(150f, 62f / dist)
                val force = o.body!!.mass * accel
                forceTmp.x = dx / dist * force
                forceTmp.y = dy / dist * force
                o.body!!.applyForceToCenter(forceTmp)
            }
        }

        // balloon buoyancy (volume based, not mass based)
        var bi = 0
        while (bi < objects.size) {
            val b = objects[bi]
            bi++
            if (b.type != ObjType.BALLOON || !b.alive) continue
            val r = b.circles.firstOrNull()?.get(2) ?: 0.4f
            forceTmp.x = 0f
            forceTmp.y = 26f * (r / 0.5f)
            b.body?.applyForceToCenter(forceTmp)
        }

        // kinematic movers
        var si = 0
        while (si < objects.size) {
            val s = objects[si]
            si++
            val moving = (s.type == ObjType.SLIDER) || (s.type == ObjType.GLASS && s.speed > 0f)
            if (!moving || !s.alive) continue
            val p = s.body!!.position
            if (p.x > s.baseX + s.range) s.slideDir = -1f
            if (p.x < s.baseX - s.range) s.slideDir = 1f
            s.body!!.linearVelocity = Vec2(s.speed * s.slideDir, 0f)
        }

        world.step(d, 6, 2)

        // clamp crazy velocities and animate flashes
        var ci = 0
        while (ci < objects.size) {
            val o = objects[ci]
            ci++
            if (!o.alive) continue
            o.hitFlash = max(0f, o.hitFlash - d * 3.2f)
            val b = o.body ?: continue
            val v = b.m_linearVelocity
            val sp2 = v.x * v.x + v.y * v.y
            if (sp2 > 900f) {
                val k = 30f / sqrt(sp2)
                v.x *= k
                v.y *= k
            }
            val c = b.m_sweep.c
            if (abs(c.x) > 40f || c.y < -30f || c.y > 60f) {
                if (o.isStroke) queueDestroy(o)
            }
        }

        // breaks
        if (pendingBreaks.isNotEmpty()) {
            val iter = pendingBreaks.entries.toList()
            pendingBreaks.clear()
            for ((obj, impulse) in iter) {
                if (!obj.alive || obj.unbreakable) continue
                val fragile = obj.mat == Mat.GLASS || obj.mat == Mat.ICE
                if (!fragile) continue
                val threshold = if (obj.type == ObjType.GLASS) obj.mat.breakImpulse * 4f else obj.mat.breakImpulse
                if (impulse > threshold) shatter(obj)
            }
        }

        if (toDestroy.isNotEmpty()) {
            for (o in toDestroy) {
                o.alive = false
                o.body?.let { world.destroyBody(it) }
                o.body = null
            }
            objects.removeAll { !it.alive }
            toDestroy.clear()
        }
    }

    fun queueDestroy(o: GObj) {
        if (o in toDestroy) return
        toDestroy.add(o)
    }

    fun shatter(o: GObj) {
        if (!o.alive) return
        val x = o.posX()
        val y = o.posY()
        o.broken = true
        brokenTags.add(o.tag)
        onBreak?.invoke(o)
        // tiny crystal shards
        val count = 6
        for (i in 0 until count) {
            val ang = (i.toFloat() / count) * 6.283f + o.seed
            val sx = x + cos(ang) * 0.25f
            val sy = y + sin(ang) * 0.35f
            val b = newBody(BodyType.DYNAMIC, sx, sy, ang)
            val half = 0.09f + (i % 3) * 0.03f
            addBoxFixture(b, 0f, 0f, half, half * 0.8f, 0f, Mat.GLASS, 0.7f)
            b.linearVelocity = Vec2(cos(ang) * (2.5f + i * 0.25f), sin(ang) * 2.2f + 1.8f)
            b.angularVelocity = (i - 2.5f) * 4f
            val g = GObj(ObjType.CRATE, b, Mat.GLASS, "shard")
            g.boxes.add(floatArrayOf(0f, 0f, half, half * 0.8f, 0f))
            g.seed = i * 1.7f
            b.userData = g
            objects.add(g)
        }
        queueDestroy(o)
    }

    // ------------------------------------------------------------------ queries

    fun zone(tag: String): GObj? =
        objects.firstOrNull { it.type == ObjType.GOAL && it.tag == tag && it.alive }
            ?: objects.firstOrNull { it.type == ObjType.GOAL && it.alive }

    /** left, bottom, width, height in world space */
    fun zoneRect(tag: String): FloatArray? {
        val z = zone(tag) ?: return null
        return floatArrayOf(z.zx - z.zw / 2f, z.zy - z.zh / 2f, z.zw, z.zh)
    }

    fun noDrawRects(): List<GObj> = objects.filter { it.type == ObjType.NODRAW && it.alive }

    /** Approximate current AABB of a body by tag (used for moving goals). */
    fun objectRect(tag: String): FloatArray? {
        val o = objects.firstOrNull { it.alive && it.tag == tag } ?: return null
        val r = max(0.2f, o.boundRadius() * 0.78f)
        return floatArrayOf(o.posX() - r, o.posY() - r, r * 2f, r * 2f)
    }

    fun bodiesWithTag(tag: String): List<GObj> = objects.filter { it.alive && it.tag == tag }

    fun dynamicCount(): Int = objects.count { it.alive && !it.isStatic }

    fun resetHits() {
        pendingBreaks.clear()
    }

    /**
     * Entry parameter t (0..1) of the first solid geometry hit along the segment,
     * or 1f when the whole segment is free. Used to stop an ink stroke exactly at
     * a ball / platform / cup instead of drawing through it.
     */
    fun drawBlockT(x0: Float, y0: Float, x1: Float, y1: Float, pad: Float): Float {
        var best = 1f
        for (f in fixedBoxes) {
            val t = segBox(x0, y0, x1, y1, f[0], f[1], f[2], f[3], cos(f[4]), sin(f[4]), pad)
            if (t < best) best = t
        }
        for (o in objects) {
            if (!o.alive || o.body == null || o.isStroke) continue
            when (o.type) {
                ObjType.NODRAW, ObjType.GOAL, ObjType.PIVOT, ObjType.NOTE -> continue
                else -> {}
            }
            val px = o.posX()
            val py = o.posY()
            val a = o.angle()
            val ca = cos(a)
            val sa = sin(a)
            for (c in o.circles) {
                val cx = px + c[0] * ca - c[1] * sa
                val cy = py + c[0] * sa + c[1] * ca
                val t = segCircle(x0, y0, x1, y1, cx, cy, c[2] + pad)
                if (t < best) best = t
            }
            for (b in o.boxes) {
                val cx = px + b[0] * ca - b[1] * sa
                val cy = py + b[0] * sa + b[1] * ca
                val t = segBox(x0, y0, x1, y1, cx, cy, b[2], b[3], cos(a + b[4]), sin(a + b[4]), pad)
                if (t < best) best = t
            }
            if (o.circles.isEmpty() && o.boxes.isEmpty()) {
                val t = segCircle(x0, y0, x1, y1, px, py, o.boundRadius() + pad)
                if (t < best) best = t
            }
        }
        return best
    }

    private fun segBox(
        ax: Float, ay: Float, bx: Float, by: Float,
        cx: Float, cy: Float, hx: Float, hy: Float,
        ca: Float, sa: Float, pad: Float
    ): Float {
        val dax = ax - cx
        val day = ay - cy
        val dbx = bx - cx
        val dby = by - cy
        val x0 = dax * ca + day * sa
        val y0 = -dax * sa + day * ca
        val x1 = dbx * ca + dby * sa
        val y1 = -dbx * sa + dby * ca
        val ex = hx + pad
        val ey = hy + pad
        var t0 = 0f
        var t1 = 1f
        val dx = x1 - x0
        if (abs(dx) < 1e-6f) {
            if (x0 < -ex || x0 > ex) return 1f
        } else {
            var ta = (-ex - x0) / dx
            var tb = (ex - x0) / dx
            if (ta > tb) { val tmp = ta; ta = tb; tb = tmp }
            if (ta > t0) t0 = ta
            if (tb < t1) t1 = tb
            if (t0 > t1) return 1f
        }
        val dy = y1 - y0
        if (abs(dy) < 1e-6f) {
            if (y0 < -ey || y0 > ey) return 1f
        } else {
            var ta = (-ey - y0) / dy
            var tb = (ey - y0) / dy
            if (ta > tb) { val tmp = ta; ta = tb; tb = tmp }
            if (ta > t0) t0 = ta
            if (tb < t1) t1 = tb
            if (t0 > t1) return 1f
        }
        return t0.coerceIn(0f, 1f)
    }

    private fun segCircle(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float, r: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val fx = ax - cx
        val fy = ay - cy
        val a = dx * dx + dy * dy
        val c = fx * fx + fy * fy - r * r
        if (a < 1e-9f) return if (c <= 0f) 0f else 1f
        if (c <= 0f) return 0f
        val b = 2f * (fx * dx + fy * dy)
        val disc = b * b - 4f * a * c
        if (disc < 0f) return 1f
        val t = (-b - sqrt(disc)) / (2f * a)
        return if (t in 0f..1f) t else 1f
    }

    fun overlapsAnyStatic(x: Float, y: Float, r: Float): Boolean {
        for (f in fixedBoxes) {
            val cosA = cos(f[4])
            val sinA = sin(f[4])
            val dx = x - f[0]
            val dy = y - f[1]
            val lx = dx * cosA + dy * sinA
            val ly = -dx * sinA + dy * cosA
            if (abs(lx) < f[2] + r && abs(ly) < f[3] + r) return true
        }
        return false
    }
}
