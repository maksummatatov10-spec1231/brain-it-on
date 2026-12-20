package com.arena.inkbrain.model

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Physical materials: how grippy, how bouncy, how heavy, how fragile. */
enum class Mat(
    val friction: Float,
    val restitution: Float,
    val density: Float,
    val breakImpulse: Float
) {
    INK(0.50f, 0.10f, 9.0f, 0f),
    WOOD(0.56f, 0.22f, 3.0f, 0f),
    STONE(0.72f, 0.06f, 8.0f, 0f),
    ICE(0.02f, 0.10f, 2.0f, 22f),
    RUBBER(0.85f, 0.90f, 2.5f, 0f),
    GLASS(0.22f, 0.14f, 3.0f, 8.0f),
    METAL(0.40f, 0.26f, 5.0f, 0f),
    BALLOON(0.30f, 0.45f, 0.12f, 0f);

    companion object {
        fun of(value: String?): Mat =
            values().firstOrNull { it.name.equals(value ?: "", ignoreCase = true) } ?: WOOD
    }
}

enum class ObjType {
    GROUND, PLATFORM, WALL, BALL, CRATE, GLASS, PLANK, SEESAW, BALLOON, MAGNET,
    GOAL, NODRAW, SLIDER, PIVOT, NOTE
}

enum class GoalType {
    DRAW_ANY, TOUCH_ZONE, IN_ZONE, ALL_IN_ZONE, TIP, LIFT, BREAK, HOLD
}

class LevelObject(
    val type: ObjType,
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val r: Float,
    val angleDeg: Float,
    val mat: Mat,
    val tag: String,
    val vx: Float,
    val vy: Float,
    val speed: Float,
    val range: Float
)

class Level(
    val id: Int,
    val pack: Int,
    val goalKey: String,
    val goalType: GoalType,
    val goalTag: String,
    val zoneTag: String,
    val param: Float,
    val time: Float,
    val maxShapes: Int,
    /** Pencil budget in world units (metres of ink the player may draw). */
    val ink: Float,
    val failOnBreak: Boolean,
    val objects: List<LevelObject>,
    val hints: List<FloatArray>
)

object LevelRepo {

    const val WORLD_WIDTH = 10.8f
    const val DESIGN_HEIGHT = 19.2f

    /** The floor slab is drawn below y = 0, so the view starts a bit lower. */
    const val GROUND_DEPTH = 1.0f

    /** Default pencil budget: enough for a comfortable ramp on every level. */
    const val DEFAULT_INK = 14f

    fun load(context: Context): List<Level> {
        val text = context.assets.open("levels.json").bufferedReader().use { it.readText() }
        val root = JSONObject(text)
        val arr = root.getJSONArray("levels")
        val out = ArrayList<Level>(arr.length())
        for (i in 0 until arr.length()) {
            out.add(parseLevel(arr.getJSONObject(i)))
        }
        return out
    }

    private fun optFloat(o: JSONObject, key: String, def: Float): Float =
        if (o.has(key)) o.getDouble(key).toFloat() else def

    private fun parseLevel(o: JSONObject): Level {
        val objects = ArrayList<LevelObject>()
        val objs = o.optJSONArray("objects") ?: JSONArray()
        for (i in 0 until objs.length()) {
            val j = objs.getJSONObject(i)
            objects.add(
                LevelObject(
                    type = runCatching { ObjType.valueOf(j.getString("t").uppercase()) }
                        .getOrDefault(ObjType.PLATFORM),
                    x = optFloat(j, "x", worldCenterX()),
                    y = optFloat(j, "y", 0f),
                    w = optFloat(j, "w", 1f),
                    h = optFloat(j, "h", 1f),
                    r = optFloat(j, "r", 0.34f),
                    angleDeg = optFloat(j, "angle", 0f),
                    mat = Mat.of(j.optString("mat", null)),
                    tag = j.optString("tag", ""),
                    vx = optFloat(j, "vx", 0f),
                    vy = optFloat(j, "vy", 0f),
                    speed = optFloat(j, "speed", 0f),
                    range = optFloat(j, "range", 0f)
                )
            )
        }
        val hints = ArrayList<FloatArray>()
        o.optJSONArray("hints")?.let { ha ->
            for (i in 0 until ha.length()) {
                val pts = ha.getJSONArray(i)
                val flat = FloatArray(pts.length())
                for (k in 0 until pts.length()) flat[k] = pts.getDouble(k).toFloat()
                hints.add(flat)
            }
        }
        return Level(
            id = o.getInt("id"),
            pack = o.optInt("pack", 1),
            goalKey = o.optString("goalKey", ""),
            goalType = runCatching { GoalType.valueOf(o.optString("goal", "DRAW_ANY").uppercase()) }
                .getOrDefault(GoalType.DRAW_ANY),
            goalTag = o.optString("goalTag", "target"),
            zoneTag = o.optString("zoneTag", "goal"),
            param = optFloat(o, "param", 0f),
            time = optFloat(o, "time", 20f),
            maxShapes = o.optInt("maxShapes", 2),
            ink = optFloat(o, "ink", DEFAULT_INK),
            failOnBreak = o.optBoolean("failOnBreak", false),
            objects = objects,
            hints = hints
        )
    }

    private fun worldCenterX(): Float = WORLD_WIDTH / 2f
}
