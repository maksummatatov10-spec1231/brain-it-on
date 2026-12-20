package com.arena.inkbrain.render

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PathEffect
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.arena.inkbrain.BuildConfig
import com.arena.inkbrain.data.Prefs
import com.arena.inkbrain.model.Level
import com.arena.inkbrain.session.LevelSession
import com.arena.inkbrain.util.easeOutBack
import com.arena.inkbrain.util.easeOutCubic
import com.arena.inkbrain.util.fmtSeconds
import com.arena.inkbrain.util.waveNoise
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

class Btn(val id: String, val rect: RectF, var label: String, var style: Int = 0)

class LevelCard(val levelId: Int, val rect: RectF, val x: Float, val y: Float)

class Ui(private val context: Context, private val prefs: Prefs) {

    val dp: Float = context.resources.displayMetrics.density

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }
    private val path = Path()
    private val dashOutline: PathEffect = DashPathEffect(floatArrayOf(dp * 7f, dp * 6f), 0f)
    private val strCache = HashMap<String, String>()
    private var wrappedSource: String = ""
    private var wrappedWidth: Float = 0f
    private val wrappedLines = ArrayList<String>(3)
    private var heightPx = 0f
    private var hudShapesA = -1
    private var hudShapesB = -1
    private var hudShapesText = ""
    private var hudLevelId = -1
    private var hudLevelText = ""
    private val btnPool = HashMap<String, Btn>(32)
    private val frameButtons = ArrayList<Btn>(32)

    // ---------------------------------------------------------------- micro-animations
    // Buttons squash on press and spring back; toggles slide their knob.
    private val pressAnims = HashMap<String, Float>(24)
    private val toggleAnims = HashMap<String, Float>(8)
    private var pressId: String? = null
    private var frameDt = 1f / 60f

    fun onPress(id: String?) {
        pressId = id
        if (id != null) pressAnims.getOrPut(id) { 0f }
    }

    fun advance(dt: Float) {
        frameDt = if (dt > 0f) dt else 1f / 60f
        var it = pressAnims.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            val target = if (e.key == pressId) 1f else 0f
            val speed = if (target > e.value) 24f else 12f
            var v = e.value + (target - e.value) * (1f - exp(-speed * frameDt))
            if (abs(v - target) < 0.004f) v = target
            e.setValue(v)
        }
    }

    /** 0 = idle, 1 = fully pressed, eased. */
    private fun pressK(id: String): Float {
        val k = pressAnims[id] ?: return 0f
        if (k <= 0.001f) return 0f
        return k * k * (3f - 2f * k)
    }

    /** Smoothly follows a boolean toggle so the knob slides instead of jumping. */
    private fun toggleK(id: String, on: Boolean): Float {
        val target = if (on) 1f else 0f
        val cur = toggleAnims[id] ?: target
        var v = cur + (target - cur) * (1f - exp(-18f * frameDt))
        if (abs(v - target) < 0.002f) v = target
        toggleAnims[id] = v
        return v
    }

    private fun mix(c0: Int, c1: Int, k: Float): Int {
        val t = k.coerceIn(0f, 1f)
        val a = Color.alpha(c0) + ((Color.alpha(c1) - Color.alpha(c0)) * t).toInt()
        val r = Color.red(c0) + ((Color.red(c1) - Color.red(c0)) * t).toInt()
        val g = Color.green(c0) + ((Color.green(c1) - Color.green(c0)) * t).toInt()
        val b = Color.blue(c0) + ((Color.blue(c1) - Color.blue(c0)) * t).toInt()
        return Color.argb(a, r, g, b)
    }

    /** Starts a frame: reuses the button list so the renderer allocates nothing. */
    private fun beginFrame(): ArrayList<Btn> {
        frameButtons.clear()
        return frameButtons
    }

    /** Pooled button: same instance is repositioned instead of allocating every frame. */
    private fun button(
        id: String, label: String, style: Int,
        x: Float, y: Float, w: Float, h: Float,
        out: MutableList<Btn> = frameButtons
    ): Btn {
        val b = btnPool.getOrPut(id) { Btn(id, RectF(), label, style) }
        b.label = label
        b.style = style
        b.rect.set(x, y, x + w, y + h)
        out.add(b)
        return b
    }

    private val ink = 0xFF151B26.toInt()
    private val inkSoft = 0xFF5A6577.toInt()
    private val card = 0xFFFFFFFF.toInt()
    private val gold = 0xFFFFB43D.toInt()
    private val goldDeep = 0xFFE08B12.toInt()
    private val green = 0xFF4CAF7D.toInt()

    fun s(key: String): String = strCache.getOrPut(key) {
        val id = context.resources.getIdentifier(key, "string", context.packageName)
        if (id == 0) key else context.getString(id)
    }

    fun s(key: String, vararg args: Any): String {
        val id = context.resources.getIdentifier(key, "string", context.packageName)
        return if (id == 0) key else context.getString(id, *args)
    }

    // ---------------------------------------------------------------- primitives

    private fun card(x: Float, y: Float, w: Float, h: Float, r: Float, alpha: Int = 255, elevation: Float = 0f) {
        // flat surface: white card + hairline border, no fake elevation
        fill.shader = null
        fill.color = Color.argb(alpha, 255, 255, 255)
        canvasRound(x, y, w, h, r)
    }

    private fun canvasRound(x: Float, y: Float, w: Float, h: Float, r: Float) {
        tmpRect.set(x, y, x + w, y + h)
        lastCanvas?.drawRoundRect(tmpRect, r, r, fill)
    }

    private val tmpRect = RectF()
    private var lastCanvas: Canvas? = null

    private fun round(c: Canvas, x: Float, y: Float, w: Float, h: Float, r: Float, color: Int) {
        fill.shader = null
        fill.color = color
        tmpRect.set(x, y, x + w, y + h)
        c.drawRoundRect(tmpRect, r, r, fill)
    }

    private fun roundStroke(c: Canvas, x: Float, y: Float, w: Float, h: Float, r: Float, color: Int, width: Float) {
        line.color = color
        line.strokeWidth = width
        tmpRect.set(x, y, x + w, y + h)
        c.drawRoundRect(tmpRect, r, r, line)
    }

    private fun label(c: Canvas, txt: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean = false) {
        text.textSize = size
        text.color = color
        text.typeface = if (bold) boldFace else medFace
        val fm = text.fontMetrics
        c.drawText(txt, x, y - (fm.ascent + fm.descent) / 2f, text)
    }

    private fun labelLeft(c: Canvas, txt: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean = false) {
        text.textAlign = Paint.Align.LEFT
        label(c, txt, x, y, size, color, bold)
        text.textAlign = Paint.Align.CENTER
    }

    private val boldFace: Typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
    private val medFace: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private fun star(c: Canvas, cx: Float, cy: Float, r: Float, filled: Boolean, color: Int = gold) {
        path.reset()
        for (i in 0 until 5) {
            val a1 = -Math.PI / 2 + i * 2 * Math.PI / 5
            val a2 = a1 + Math.PI / 5
            val x1 = cx + (cos(a1) * r).toFloat()
            val y1 = cy + (sin(a1) * r).toFloat()
            val x2 = cx + (cos(a2) * r * 0.45f).toFloat()
            val y2 = cy + (sin(a2) * r * 0.45f).toFloat()
            if (i == 0) path.moveTo(x1, y1) else path.lineTo(x1, y1)
            path.lineTo(x2, y2)
        }
        path.close()
        fill.shader = null
        if (filled) {
            fill.color = color
            c.drawPath(path, fill)
            fill.color = 0x55FFFFFF
            c.save()
            c.scale(0.6f, 0.6f, cx, cy - r * 0.2f)
            c.drawPath(path, fill)
            c.restore()
        } else {
            fill.color = 0x26000000
            c.drawPath(path, fill)
            line.color = 0x33000000
            line.strokeWidth = r * 0.16f
            c.drawPath(path, line)
        }
    }

    private fun drawIcon(c: Canvas, kind: String, cx: Float, cy: Float, size: Float, color: Int) {
        line.color = color
        line.strokeWidth = size * 0.14f
        fill.shader = null
        fill.color = color
        when (kind) {
            "pause" -> {
                c.drawRoundRect(cx - size * 0.34f, cy - size * 0.42f, cx - size * 0.1f, cy + size * 0.42f, size * 0.06f, size * 0.06f, fill)
                c.drawRoundRect(cx + size * 0.1f, cy - size * 0.42f, cx + size * 0.34f, cy + size * 0.42f, size * 0.06f, size * 0.06f, fill)
            }
            "restart" -> {
                tmpRect.set(cx - size * 0.4f, cy - size * 0.4f, cx + size * 0.4f, cy + size * 0.4f)
                c.drawArc(tmpRect, 40f, 280f, false, line)
                path.reset()
                path.moveTo(cx + size * 0.34f, cy - size * 0.46f)
                path.lineTo(cx + size * 0.1f, cy - size * 0.2f)
                path.lineTo(cx + size * 0.5f, cy - size * 0.16f)
                path.close()
                c.drawPath(path, fill)
            }
            "back" -> {
                path.reset()
                path.moveTo(cx + size * 0.18f, cy - size * 0.34f)
                path.lineTo(cx - size * 0.2f, cy)
                path.lineTo(cx + size * 0.18f, cy + size * 0.34f)
                c.drawPath(path, line)
            }
            "bulb" -> {
                c.drawCircle(cx, cy - size * 0.1f, size * 0.3f, fill)
                c.drawRect(cx - size * 0.12f, cy + size * 0.16f, cx + size * 0.12f, cy + size * 0.34f, fill)
            }
            "close" -> {
                c.drawLine(cx - size * 0.28f, cy - size * 0.28f, cx + size * 0.28f, cy + size * 0.28f, line)
                c.drawLine(cx + size * 0.28f, cy - size * 0.28f, cx - size * 0.28f, cy + size * 0.28f, line)
            }
            "check" -> {
                path.reset()
                path.moveTo(cx - size * 0.3f, cy)
                path.lineTo(cx - size * 0.08f, cy + size * 0.24f)
                path.lineTo(cx + size * 0.32f, cy - size * 0.26f)
                c.drawPath(path, line)
            }
        }
    }

    private fun button(
        c: Canvas, b: Btn, pressed: Boolean, textSize: Float, dark: Boolean = false,
        icon: String? = null
    ) {
        val r = b.rect
        val k = if (pressed) maxOf(pressK(b.id), 0.9f) else pressK(b.id)
        val sc = 1f - 0.065f * k
        val cx = r.centerX()
        val cy = r.centerY()
        c.save()
        c.scale(sc, sc, cx, cy)
        val radius = r.height() / 2f

        when (b.style) {
            0 -> {
                fill.shader = null
                fill.alpha = 255
                fill.color = mix(0xFF1C2637.toInt(), 0xFF0B1018.toInt(), k)
                c.drawRoundRect(r, radius, radius, fill)
            }
            1 -> {
                fill.shader = null
                fill.alpha = 255
                fill.color = mix(card, 0xFFE7EEF8.toInt(), k)
                c.drawRoundRect(r, radius, radius, fill)
                line.alpha = 255
                line.color = 0x16101828
                line.strokeWidth = dp * 1.5f
                c.drawRoundRect(r, radius, radius, line)
            }
            2 -> {
                fill.shader = null
                fill.alpha = 255
                fill.color = mix(0xF4FFFFFF.toInt(), 0xFFE2EAF5.toInt(), k)
                c.drawRoundRect(r, radius, radius, fill)
                line.alpha = 255
                line.color = 0x14101828
                line.strokeWidth = dp * 1.4f
                c.drawRoundRect(r, radius, radius, line)
            }
            else -> {
                fill.shader = null
                fill.alpha = 255
                fill.color = mix(0xFFEAF1FA.toInt(), 0xFFD9E4F2.toInt(), k)
                c.drawRoundRect(r, radius, radius, fill)
            }
        }

        val fg = if (b.style == 0) Color.WHITE else ink
        val tx = if (icon != null) cx + r.height() * 0.22f else cx
        label(c, b.label, tx, cy, textSize * (1f - 0.02f * k), fg, true)
        if (icon != null) drawIcon(c, icon, r.left + r.height() * 0.52f, cy, r.height() * 0.42f, fg)
        c.restore()
    }

    // ---------------------------------------------------------------- menu

    fun drawMenu(c: Canvas, w: Float, h: Float, t: Float, totalStars: Int, maxStars: Int): List<Btn> {
        lastCanvas = c
        val btns = beginFrame()
        val cx = w / 2f

        // logo
        val logoY = h * 0.24f
        val bob = waveNoise(t * 0.9f, 1.2f) * h * 0.006f
        text.textAlign = Paint.Align.CENTER
        text.textSize = w * 0.155f
        text.typeface = boldFace
        text.color = ink
        c.drawText("Ink", cx - w * 0.12f, logoY + bob, text)
        c.drawText("Brain", cx + w * 0.19f, logoY + bob, text)

        // underline ink stroke
        path.reset()
        path.moveTo(cx - w * 0.33f, logoY + w * 0.06f)
        path.cubicTo(
            cx - w * 0.12f, logoY + w * 0.115f,
            cx + w * 0.12f, logoY + w * 0.02f,
            cx + w * 0.33f, logoY + w * 0.075f
        )
        line.color = ink
        line.strokeWidth = w * 0.028f
        c.drawPath(path, line)

        // the bouncing ball from the icon
        val bx = cx + w * 0.37f + sin(t * 1.3f) * dp * 3f
        val by = logoY - w * 0.1f - kotlin.math.abs(sin(t * 1.9f)) * h * 0.02f
        fill.shader = LinearGradient(
            bx - w * 0.05f, by - w * 0.05f, bx + w * 0.05f, by + w * 0.05f,
            0xFFFFC56B.toInt(), 0xFFE0640F.toInt(), Shader.TileMode.CLAMP
        )
        c.drawCircle(bx, by, w * 0.045f, fill)
        fill.shader = null
        fill.color = 0x99FFFFFF.toInt()
        c.drawCircle(bx - w * 0.014f, by - w * 0.016f, w * 0.014f, fill)

        // tagline
        label(c, s("app_tagline"), cx, logoY + w * 0.17f, w * 0.042f, inkSoft)

        // mini vignette: a dashed ink ramp with a ball rolling down it
        run {
            val x0 = cx - w * 0.27f
            val x3 = cx + w * 0.27f
            val baseY = h * 0.365f
            val y0 = baseY - h * 0.012f
            val y1 = baseY + h * 0.026f
            val y2 = baseY + h * 0.004f
            val y3 = baseY + h * 0.020f
            path.reset()
            path.moveTo(x0, y0)
            path.cubicTo(cx - w * 0.09f, y1, cx + w * 0.09f, y2, x3, y3)
            line.color = 0x2E31425E
            line.strokeWidth = dp * 5f
            line.pathEffect = dashOutline
            c.drawPath(path, line)
            line.pathEffect = null

            val u = (0.5f - 0.5f * cos(t * 1.6f))
            val inv = 1f - u
            val px = inv * inv * inv * x0 + 3f * inv * inv * u * (cx - w * 0.09f) +
                3f * inv * u * u * (cx + w * 0.09f) + u * u * u * x3
            val py = inv * inv * inv * y0 + 3f * inv * inv * u * y1 +
                3f * inv * u * u * y2 + u * u * u * y3 - dp * 9f
            fill.shader = null
            fill.alpha = 255
            fill.color = 0xFFF08A2A.toInt()
            c.drawCircle(px, py, dp * 13f, fill)
            fill.color = 0x66FFFFFF
            c.drawCircle(px - dp * 4f, py - dp * 4.5f, dp * 4.5f, fill)
        }

        // beta pill
        val pillW = dp * 64f
        round(c, w - pillW - dp * 16f, dp * 14f, pillW, dp * 26f, dp * 13f, 0x33FFFFFF)
        label(c, "beta " + BuildConfig.VERSION_NAME, w - pillW / 2f - dp * 16f, dp * 27f, dp * 11f, inkSoft, true)

        // main button
        val bw = w * 0.66f
        val bh = h * 0.078f
        val by2 = h * 0.52f
        val play = button("play", s("menu_continue"), 0, cx - bw / 2f, by2, bw, bh)
        button(c, play, false, bh * 0.34f)

        // secondary row
        val sw = w * 0.31f
        val sh = h * 0.062f
        val sy = by2 + bh + dp * 18f
        val levelsBtn = button("levels", s("menu_levels"), 1, cx - sw - dp * 8f, sy, sw, sh)
        val settingsBtn = button("settings", s("menu_settings"), 1, cx + dp * 8f, sy, sw, sh)
        button(c, levelsBtn, false, sh * 0.34f)
        button(c, settingsBtn, false, sh * 0.34f)

        // stars counter
        val starY = sy + sh + dp * 46f
        star(c, cx - dp * 78f, starY, dp * 15f, true)
        label(c, s("menu_stars_total", totalStars, maxStars), cx + dp * 6f, starY, dp * 15f, ink, true)
        return btns
    }

    // ---------------------------------------------------------------- level select

    fun layoutLevels(w: Float, levels: List<Level>): Pair<Float, List<LevelCard>> {
        val pad = dp * 16f
        val cols = 3
        val gap = dp * 10f
        val cardW = (w - pad * 2f - gap * (cols - 1)) / cols
        val cardH = cardW * 0.95f
        val headerH = dp * 54f
        var y = dp * 96f
        val cards = ArrayList<LevelCard>()
        var currentPack = -1
        var col = 0
        for (lv in levels) {
            if (lv.pack != currentPack) {
                if (currentPack != -1) y += cardH + gap
                currentPack = lv.pack
                y += headerH
                col = 0
            }
            val x = pad + col * (cardW + gap)
            cards.add(LevelCard(lv.id, RectF(x, y, x + cardW, y + cardH), x, y))
            col++
            if (col == cols) {
                col = 0
                y += cardH + gap
            }
        }
        if (col != 0) y += cardH + gap
        return Pair(y + dp * 40f, cards)
    }

    fun drawLevelSelect(
        c: Canvas, w: Float, h: Float, t: Float, levels: List<Level>,
        cards: List<LevelCard>, scroll: Float, totalStars: Int, maxStars: Int
    ): List<Btn> {
        lastCanvas = c
        heightPx = h
        val btns = beginFrame()
        c.save()
        c.translate(0f, -scroll)

        var lastPack = -1
        for (item in cards) {
            val lv = levels.firstOrNull { it.id == item.levelId } ?: continue
            if (lv.pack != lastPack) {
                lastPack = lv.pack
                val packKey = when (lv.pack) {
                    1 -> "pack_basics"
                    2 -> "pack_materials"
                    else -> "pack_mechanics"
                }
                text.textAlign = Paint.Align.LEFT
                text.textSize = dp * 17f
                text.typeface = boldFace
                text.color = ink
                c.drawText(s(packKey), item.x, item.y - dp * 18f, text)
                text.textAlign = Paint.Align.CENTER
            }
            val r = item.rect
            // cull cards that are outside the viewport (cheap frames while scrolling)
            if (r.bottom + scroll < -dp * 80f || r.top + scroll > heightPx + 80f * dp) continue
            val stars = prefs.stars(lv.id)
            val locked = !prefs.unlockAll && stars == 0 && lv.id > prefs.lastLevelId
            // card body
            round(c, r.left, r.top + dp * 3f, r.width(), r.height(), dp * 18f, 0x1F000000)
            round(c, r.left, r.top, r.width(), r.height(), dp * 18f, if (locked) 0xCCFFFFFF.toInt() else card)
            if (stars > 0) {
                roundStroke(c, r.left + 1f, r.top + 1f, r.width() - 2f, r.height() - 2f, dp * 18f, 0x44FFB43D, dp * 1.6f)
            }
            label(c, lv.id.toString(), r.centerX(), r.top + r.height() * 0.4f, r.height() * 0.33f, if (locked) 0xFFB9C2D0.toInt() else ink, true)
            if (locked) {
                drawIcon(c, "pause", r.centerX(), r.top + r.height() * 0.74f, r.height() * 0.16f, 0xFFB9C2D0.toInt())
            } else {
                val sy = r.top + r.height() * 0.76f
                val spacing = r.width() * 0.19f
                for (i in 0 until 3) {
                    star(c, r.centerX() + (i - 1) * spacing, sy, r.width() * 0.1f, i < stars, if (i < stars) gold else goldDeep)
                }
            }
            button("level:${lv.id}", "", 3, r.left, r.top, r.width(), r.height(), btns)
        }
        c.restore()

        // header
        fill.shader = LinearGradient(0f, 0f, 0f, dp * 84f, 0xFFFFFFFF.toInt(), 0x00FFFFFF, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, dp * 84f, fill)
        fill.shader = null
        val back = button("back", "", 2, dp * 14f, dp * 30f, dp * 44f, dp * 44f, btns)
        button(c, back, false, dp * 14f, icon = "back")
        label(c, s("menu_levels"), w / 2f, dp * 52f, dp * 22f, ink, true)
        star(c, w - dp * 66f, dp * 52f, dp * 12f, true)
        label(c, "$totalStars/$maxStars", w - dp * 30f, dp * 52f, dp * 13f, inkSoft, true)
        return btns
    }

    // ---------------------------------------------------------------- HUD

    fun drawHud(
        c: Canvas, w: Float, h: Float, t: Float, level: Level, session: LevelSession,
        goalText: String
    ): List<Btn> {
        lastCanvas = c
        val btns = beginFrame()

        // top card
        val cw = w - dp * 24f
        val ch = dp * 76f
        val cx0 = dp * 12f
        val cy0 = dp * 12f
        round(c, cx0, cy0, cw, ch, dp * 22f, 0xFFFFFFFF.toInt())

        // goal text (wrapped to two lines max, cached between frames)
        text.textAlign = Paint.Align.LEFT
        text.textSize = dp * 14.5f
        text.typeface = medFace
        text.color = ink
        val maxW = cw - dp * 104f
        if (goalText != wrappedSource || maxW != wrappedWidth) {
            wrappedSource = goalText
            wrappedWidth = maxW
            wrappedLines.clear()
            var cur = ""
            for (word in goalText.split(" ")) {
                val candidate = if (cur.isEmpty()) word else "$cur $word"
                if (text.measureText(candidate) > maxW && cur.isNotEmpty()) {
                    wrappedLines.add(cur)
                    cur = word
                } else cur = candidate
            }
            if (cur.isNotEmpty()) wrappedLines.add(cur)
        }
        val lines = wrappedLines
        var ty = cy0 + dp * 22f
        for (i in 0 until minOf(2, lines.size)) {
            c.drawText(lines[i], cx0 + dp * 16f, ty, text)
            ty += dp * 17f
        }
        if (lines.size > 2) {
            c.drawText("…", cx0 + dp * 16f, ty, text)
        }

        // timer bar
        val barY = cy0 + ch - dp * 20f
        val barW = cw - dp * 130f
        round(c, cx0 + dp * 16f, barY, barW, dp * 7f, dp * 4f, 0x1A000000)
        val frac = if (level.time <= 0f) 0f else (session.timeLeft / level.time).coerceIn(0f, 1f)
        val barColor = when {
            frac > 0.5f -> green
            frac > 0.22f -> gold
            else -> 0xFFE5484D.toInt()
        }
        if (frac > 0.001f) {
            round(c, cx0 + dp * 16f, barY, barW * frac, dp * 7f, dp * 4f, barColor)
        }

        // shape pips
        val pipY = cy0 + dp * 46f
        var px = cx0 + dp * 16f
        val totalPips = minOf(level.maxShapes + 2, 6)
        for (i in 0 until totalPips) {
            val used = i < session.strokesUsed
            val over = i >= level.maxShapes
            fill.shader = null
            fill.color = when {
                used && over -> 0xFFE5484D.toInt()
                used -> ink
                else -> 0x22000000
            }
            c.drawCircle(px + dp * 5f, pipY, dp * 5f, fill)
            px += dp * 15f
        }
        val shapesLabel = if (hudShapesA != session.strokesUsed || hudShapesB != level.maxShapes) {
            hudShapesA = session.strokesUsed
            hudShapesB = level.maxShapes
            s("hud_shapes", hudShapesA, hudShapesB).also { hudShapesText = it }
        } else hudShapesText
        labelLeft(
            c, shapesLabel,
            px + dp * 4f, pipY, dp * 12f, if (session.strokesUsed > level.maxShapes) 0xFFE5484D.toInt() else inkSoft, true
        )

        // right side: timer text
        text.textAlign = Paint.Align.RIGHT
        text.textSize = dp * 17f
        text.typeface = boldFace
        text.color = if (frac > 0.22f) ink else 0xFFE5484D.toInt()
        c.drawText(tenths(session.timeLeft), cx0 + cw - dp * 14f, cy0 + dp * 34f, text)
        text.textAlign = Paint.Align.CENTER
        text.textSize = dp * 10f
        text.color = inkSoft
        if (hudLevelId != level.id) {
            hudLevelId = level.id
            hudLevelText = s("level_label", level.id)
        }
        c.drawText(hudLevelText, cx0 + cw - dp * 32f, cy0 + dp * 56f, text)

        // buttons
        val bs = dp * 44f
        val menuBtn = button("pause", "", 2, dp * 14f, h - dp * 66f, bs, bs)
        button(c, menuBtn, false, dp * 14f, icon = "pause")

        val restartBtn = button("restart", "", 2, w - dp * 14f - bs, h - dp * 66f, bs, bs)
        button(c, restartBtn, false, dp * 14f, icon = "restart")

        val hintBtn = button("hint", "", 2, w - dp * 14f - bs * 2.3f, h - dp * 66f, bs, bs)
        button(c, hintBtn, false, dp * 14f, icon = "bulb")
        return btns
    }

    fun drawIntroCard(c: Canvas, w: Float, h: Float, alpha: Float, goalText: String) {
        lastCanvas = c
        val a = (alpha * 255).toInt().coerceIn(0, 255)
        if (a <= 2) return
        val cw = w * 0.78f
        val chh = h * 0.086f
        val x = (w - cw) / 2f
        val y = h * 0.155f
        round(c, x, y, cw, chh, dp * 20f, Color.argb((a * 0.95f).toInt(), 25, 30, 45))
        text.textAlign = Paint.Align.CENTER
        text.textSize = dp * 16f
        text.typeface = boldFace
        text.color = Color.argb(a, 255, 255, 255)
        val words = goalText.split(" ")
        var line1 = ""
        var line2 = ""
        for (word in words) {
            val cand = if (line1.isEmpty()) word else "$line1 $word"
            if (text.measureText(cand) > cw - dp * 36f && line1.isNotEmpty()) {
                line2 = if (line2.isEmpty()) word else "$line2 $word"
            } else if (line2.isEmpty()) line1 = cand else line2 += " $word"
        }
        val fm = text.fontMetrics
        val baseY = y + chh / 2f - (fm.ascent + fm.descent) / 2f
        if (line2.isEmpty()) {
            c.drawText(line1, w / 2f, baseY, text)
        } else {
            c.drawText(line1, w / 2f, baseY - dp * 10f, text)
            c.drawText(line2, w / 2f, baseY + dp * 10f, text)
        }
    }

    // ---------------------------------------------------------------- panels

    private fun dim(c: Canvas, w: Float, h: Float, alpha: Int) {
        fill.shader = null
        fill.color = Color.argb(alpha, 10, 14, 22)
        c.drawRect(0f, 0f, w, h, fill)
    }

    fun drawWin(
        c: Canvas, w: Float, h: Float, t: Float, levelId: Int, stars: Int,
        solveTime: Float, bestTime: Float, hasNext: Boolean
    ): List<Btn> {
        lastCanvas = c
        val btns = ArrayList<Btn>()
        dim(c, w, h, 120)
        val cw = w * 0.9f
        val chh = h * 0.62f
        val x = (w - cw) / 2f
        val y = (h - chh) / 2f
        // The panel used to start at scale 0 and stay invisible when the session
        // timer froze; it now always appears at least at 90% of its size.
        val pop = easeOutBack((t / 0.42f).coerceIn(0f, 1f))
        val appear = 0.9f + 0.1f * pop
        c.save()
        c.scale(appear, appear, w / 2f, h / 2f)
        round(c, x, y, cw, chh, dp * 30f, card)
        roundStroke(c, x, y, cw, chh, dp * 30f, 0x14101828, dp * 1.5f)

        label(c, s("win_title"), w / 2f, y + dp * 54f, dp * 32f, ink, true)
        label(c, s("level_label", levelId), w / 2f, y + dp * 82f, dp * 14f, inkSoft)

        val nextTop = y + chh - dp * 158f
        // the middle block is measured, then centred between header and buttons
        val starR = dp * 30f
        val blockH = starR * 2f + dp * 20f + dp * 34f * 2f + dp * 26f + dp * 18f
        val midTop = y + dp * 108f
        val midBottom = nextTop - dp * 20f
        val blockTop = midTop + ((midBottom - midTop) - blockH) * 0.5f

        val starY = blockTop + starR
        for (i in 0 until 3) {
            val delay = 0.16f + i * 0.16f
            val k = easeOutBack(((t - delay) / 0.30f).coerceIn(0f, 1f))
            if (k <= 0.02f) continue
            val sx = w / 2f + (i - 1) * cw * 0.22f
            c.save()
            c.scale(k, k, sx, starY)
            star(c, sx, starY, starR, i < stars)
            c.restore()
        }

        val earnedTime = stars >= 2
        val earnedShapes = stars >= 3
        text.textAlign = Paint.Align.LEFT
        text.textSize = dp * 14f
        text.typeface = medFace
        val lx = x + dp * 40f
        var lineY = starY + starR + dp * 34f
        for ((ok, txt) in listOf(earnedTime to s("win_star_time"), earnedShapes to s("win_star_shapes"))) {
            fill.shader = null
            fill.alpha = 255
            fill.color = if (ok) green else 0xFFDFE5EE.toInt()
            c.drawCircle(lx, lineY, dp * 8f, fill)
            if (ok) drawIcon(c, "check", lx, lineY, dp * 11f, Color.WHITE)
            text.color = if (ok) ink else 0xFF9AA5B5.toInt()
            c.drawText(txt, lx + dp * 18f, lineY + dp * 5f, text)
            lineY += dp * 34f
        }
        text.textAlign = Paint.Align.CENTER
        label(
            c, s("win_best", fmtSeconds(if (bestTime > 0f) bestTime else solveTime)),
            w / 2f, lineY + dp * 12f, dp * 13f, inkSoft
        )

        val bw = cw - dp * 56f
        val bh = dp * 58f
        val nextBtn = Btn("next", RectF(x + dp * 28f, nextTop, x + dp * 28f + bw, nextTop + bh), s("btn_next"))
        val smallY = y + chh - dp * 88f
        val smallH = dp * 50f
        val half = (bw - dp * 12f) / 2f
        val retry = Btn("retry", RectF(x + dp * 28f, smallY, x + dp * 28f + half, smallY + smallH), s("btn_retry"), 1)
        val menu = Btn("menu", RectF(x + dp * 28f + half + dp * 12f, smallY, x + dp * 28f + bw, smallY + smallH), s("btn_menu"), 1)
        if (hasNext) {
            button(c, nextBtn, false, dp * 19f)
            btns.add(nextBtn)
        }
        button(c, retry, false, dp * 15f)
        button(c, menu, false, dp * 15f)
        btns.add(retry)
        btns.add(menu)
        c.restore()
        return btns
    }

    fun drawLose(c: Canvas, w: Float, h: Float, t: Float, reason: Int): List<Btn> {
        lastCanvas = c
        val btns = ArrayList<Btn>()
        dim(c, w, h, 120)
        val cw = w * 0.8f
        val chh = h * 0.24f
        val x = (w - cw) / 2f
        val y = (h - chh) / 2f
        val appear = easeOutBack((t / 0.4f).coerceIn(0f, 1f))
        c.save()
        c.scale(appear, appear, w / 2f, h / 2f)
        round(c, x, y, cw, chh, dp * 26f, card)
        roundStroke(c, x, y, cw, chh, dp * 26f, 0x14101828, dp * 1.5f)
        label(c, if (reason == 1) s("btn_retry") else s("btn_retry"), w / 2f, y + dp * 44f, dp * 22f, ink, true)
        label(c, if (reason == 1) s("win_star_shapes") else s("win_star_shapes"), w / 2f, y + dp * 72f, dp * 12f, inkSoft)
        val retry = Btn("retry", RectF(x + dp * 30f, y + chh - dp * 66f, x + cw - dp * 30f, y + chh - dp * 18f), s("btn_retry"))
        button(c, retry, false, dp * 16f)
        btns.add(retry)
        c.restore()
        return btns
    }

    fun drawPause(c: Canvas, w: Float, h: Float, t: Float): List<Btn> {
        lastCanvas = c
        val btns = ArrayList<Btn>()
        dim(c, w, h, 130)
        val cw = w * 0.8f
        val chh = h * 0.42f
        val x = (w - cw) / 2f
        val y = (h - chh) / 2f
        val appear = easeOutBack((t / 0.35f).coerceIn(0f, 1f))
        c.save()
        c.scale(appear, appear, w / 2f, h / 2f)
        round(c, x, y, cw, chh, dp * 26f, card)
        roundStroke(c, x, y, cw, chh, dp * 26f, 0x14101828, dp * 1.5f)
        label(c, s("pause_title"), w / 2f, y + dp * 46f, dp * 24f, ink, true)
        val bw = cw - dp * 56f
        val bh = dp * 50f
        val ids = listOf(
            "resume" to s("btn_resume"),
            "restart" to s("btn_restart"),
            "menu" to s("btn_menu"),
            "settings" to s("menu_settings")
        )
        var by = y + dp * 86f
        ids.forEachIndexed { index, (id, txt) ->
            val b = Btn(id, RectF(x + dp * 28f, by, x + dp * 28f + bw, by + bh), txt, if (index == 0) 0 else 1)
            button(c, b, false, dp * 16f)
            btns.add(b)
            by += bh + dp * 12f
        }
        c.restore()
        return btns
    }

    fun drawSettings(c: Canvas, w: Float, h: Float, t: Float, langLabel: String): List<Btn> {
        lastCanvas = c
        val btns = ArrayList<Btn>()
        dim(c, w, h, 140)
        val cw = w * 0.88f
        val chh = h * 0.62f
        val x = (w - cw) / 2f
        val y = (h - chh) / 2f
        val appear = easeOutBack((t / 0.35f).coerceIn(0f, 1f))
        c.save()
        c.scale(appear, appear, w / 2f, h / 2f)
        round(c, x, y, cw, chh, dp * 26f, card)
        roundStroke(c, x, y, cw, chh, dp * 26f, 0x14101828, dp * 1.5f)
        label(c, s("settings_title"), w / 2f, y + dp * 44f, dp * 23f, ink, true)

        val rowH = dp * 56f
        var ry = y + dp * 82f
        val rows = listOf(
            Triple("music", s("settings_music"), prefs.musicOn),
            Triple("sound", s("settings_sound"), prefs.soundOn),
            Triple("unlock", s("settings_unlock_all"), prefs.unlockAll)
        )
        for ((id, txt, on) in rows) {
            labelLeft(c, txt, x + dp * 26f, ry + rowH / 2f, dp * 15f, ink)
            val tw = dp * 56f
            val th = dp * 30f
            val tx = x + cw - dp * 26f - tw
            val kk = toggleK(id, on)
            val cy2 = ry + rowH / 2f
            round(c, tx, cy2 - th / 2f, tw, th, th / 2f, mix(0xFFD8DEE8.toInt(), green, kk))
            fill.shader = null
            fill.alpha = 255
            fill.color = Color.WHITE
            val knobX = tx + th / 2f + (tw - th) * kk
            val knobR = th * 0.38f * (1f - 0.06f * kotlin.math.sin(kk * Math.PI).toFloat())
            c.drawCircle(knobX, cy2, knobR, fill)
            btns.add(Btn(id, RectF(tx - dp * 90f, ry, tx + tw, ry + rowH), txt, 3))
            ry += rowH
        }

        // language row
        labelLeft(c, s("settings_language"), x + dp * 26f, ry + rowH / 2f, dp * 15f, ink)
        val lw = dp * 92f
        val langBtn = Btn("lang", RectF(x + cw - dp * 26f - lw, ry + rowH / 2f - dp * 16f, x + cw - dp * 26f, ry + rowH / 2f + dp * 16f), langLabel, 1)
        button(c, langBtn, false, dp * 13f)
        btns.add(langBtn)
        ry += rowH

        // reset
        val resetBtn = Btn("reset", RectF(x + dp * 26f, ry + dp * 4f, x + dp * 26f + dp * 150f, ry + dp * 4f + dp * 38f), s("settings_reset"), 1)
        button(c, resetBtn, false, dp * 12f)
        btns.add(resetBtn)

        label(c, s("settings_about"), w / 2f, y + chh - dp * 66f, dp * 11f, inkSoft)

        val close = Btn("close", RectF(w / 2f - dp * 70f, y + chh - dp * 52f, w / 2f + dp * 70f, y + chh - dp * 10f), s("btn_close"))
        button(c, close, false, dp * 15f)
        btns.add(close)
        c.restore()
        return btns
    }

    fun drawToast(c: Canvas, w: Float, h: Float, msg: String, alpha: Float) {
        lastCanvas = c
        if (alpha <= 0.01f) return
        text.textSize = dp * 13f
        text.typeface = medFace
        val tw = text.measureText(msg) + dp * 40f
        val x = (w - tw) / 2f
        val y = h * 0.78f
        round(c, x, y, tw, dp * 38f, dp * 19f, Color.argb((alpha * 225).toInt(), 24, 30, 44))
        label(c, msg, w / 2f, y + dp * 19f, dp * 13f, Color.argb((alpha * 255).toInt(), 255, 255, 255), true)
    }

    fun drawHintButtonPulse(c: Canvas, w: Float, h: Float, t: Float) = Unit

    fun fade(c: Canvas, w: Float, h: Float, amount: Float, color: Int = 0xFFF3F7FD.toInt()) {
        if (amount <= 0.01f) return
        fill.shader = null
        fill.color = Color.argb((amount * 255).toInt().coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
        c.drawRect(0f, 0f, w, h, fill)
    }

    fun ease(t: Float): Float = easeOutCubic(t)

    /** Cheap "12.3" without Locale/format machinery (runs every frame). */
    private fun tenths(value: Float): String {
        val v = (value * 10f).toInt().coerceAtLeast(0)
        return (v / 10).toString() + "." + (v % 10)
    }
}
