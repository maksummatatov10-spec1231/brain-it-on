package com.arena.inkbrain

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.arena.inkbrain.audio.SoundEngine
import com.arena.inkbrain.data.Prefs
import com.arena.inkbrain.model.Level
import com.arena.inkbrain.model.LevelRepo
import com.arena.inkbrain.render.Btn
import com.arena.inkbrain.render.Painter
import com.arena.inkbrain.render.Ui
import com.arena.inkbrain.session.LevelSession
import com.arena.inkbrain.session.PlayState
import com.arena.inkbrain.util.clamp
import com.arena.inkbrain.util.easeOutCubic
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class Screen { MENU, LEVELS, GAME, SETTINGS }

class GameView(context: Context) : View(context) {

    private val prefs = Prefs(context)
    private val ui = Ui(context, prefs)
    private val painter = Painter()
    private val sound = SoundEngine(context, prefs)

    private var levels: List<Level> = emptyList()
    private var levelIds: List<Int> = emptyList()
    private var starsTotal = 0
    private var starsDirty = true

    private var screen = Screen.MENU
    private var settingsReturn = Screen.MENU
    private var session: LevelSession? = null
    private var levelId = 1
    private var buttons: List<Btn> = emptyList()
    private var pressed: Btn? = null
    private var downX = 0f
    private var downY = 0f
    private var dragDist = 0f

    private var lastFrameNanos = 0L
    private var t = 0f
    private var fadeAlpha = 0f

    /** Lets the activity show its native (RecyclerView) level list instead of a canvas one. */
    var onScreenChange: ((Screen) -> Unit)? = null

    /** Star of a level, used by the native level list. */
    fun starsOf(levelId: Int): Int = prefs.stars(levelId)

    fun isUnlocked(level: Level): Boolean = prefs.unlockAll || starsOf(level.id) > 0 || level.id <= prefs.lastLevelId

    val allLevels: List<Level> get() = levels

    private var paused = false
    private var winShown = false
    private var winShownTime = 0f
    private var inkToasted = false
    private var screenAnim = 1f
    private var winSaved = false
    private var lastState: PlayState? = null
    private var toastMsg = ""
    private var toastTime = 0f
    private var levelOpenTime = 0f

    // ---------------------------------------------------------------- world view
    // The level is authored in a 10.8 x 19.2 world. It is fitted between the HUD
    // and the bottom controls, so the ground is always visible and never sits
    // behind the buttons (that used to cut the floor off the screen).
    private val dp = resources.displayMetrics.density
    private var wScale = 1f
    private var wOffX = 0f
    private var wOffY = 0f
    private var wTop = 0f
    private var wBottom = 0f
    private var wLeft = 0f
    private var wRight = 0f

    private val boardPath = Path()
    private val boardRect = RectF()
    private val boardCorner = dp * 16f

    private var laidOutW = -1f
    private var laidOutH = -1f
    private var laidOutLevel = -1f

    private fun layoutWorld(w: Float, h: Float, levelHeight: Float = 13f) {
        // this runs on every frame: the board path is only rebuilt when something moved
        if (w == laidOutW && h == laidOutH && levelHeight == laidOutLevel) return
        laidOutW = w
        laidOutH = h
        laidOutLevel = levelHeight
        val topInset = min(h * 0.5f, dp * 98f)
        val bottomInset = min(h * 0.4f, dp * 82f)
        val availH = (h - topInset - bottomInset).coerceAtLeast(h * 0.35f)
        val contentH = levelHeight.coerceIn(9f, LevelRepo.DESIGN_HEIGHT)
        val designH = contentH + LevelRepo.GROUND_DEPTH
        // fit the level width; the board gets as tall as this level needs
        val scale = min(w / LevelRepo.WORLD_WIDTH, availH / designH)
        wScale = if (scale > 0f) scale else 1f
        val viewW = w / wScale
        wOffX = (viewW - LevelRepo.WORLD_WIDTH) / 2f
        // anchor the underside of the floor slab to the bottom of the play area
        wOffY = LevelRepo.GROUND_DEPTH
        val boardH = designH * wScale
        wBottom = h - bottomInset - (availH - boardH) * 0.5f
        wTop = wBottom - boardH
        val margin = wOffX * wScale
        wLeft = margin
        wRight = w - margin
        boardRect.set(wLeft, wTop, wRight, wBottom)
        boardPath.reset()
        boardPath.addRoundRect(boardRect, boardCorner, boardCorner, Path.Direction.CW)
    }

    private fun toWorldX(x: Float): Float = x / wScale - wOffX

    private fun toWorldY(y: Float): Float = (wBottom - y) / wScale - wOffY

    init {
        isFocusable = true
        isClickable = true
        setBackgroundColor(0xFFF3F7FD.toInt())
        levels = runCatching { LevelRepo.load(context) }.getOrElse { emptyList() }
        levelIds = levels.map { it.id }
        levelId = prefs.lastLevelId.coerceIn(1, max(1, levels.size))
    }

    // ------------------------------------------------------------------ lifecycle

    fun pauseAudio() = sound.onPause()

    fun resumeAudio() = sound.onResume()

    override fun onDetachedFromWindow() {
        sound.release()
        super.onDetachedFromWindow()
    }

    fun onBack(): Boolean {
        when {
            screen == Screen.SETTINGS -> {
                goto(settingsReturn)
                return true
            }
            screen == Screen.GAME -> {
                if (paused) {
                    paused = false
                } else if (winShown) {
                    winShown = false
                    goto(Screen.LEVELS)
                } else {
                    goto(Screen.LEVELS)
                }
                return true
            }
            screen == Screen.LEVELS -> {
                goto(Screen.MENU)
                return true
            }
        }
        return false
    }

    // ------------------------------------------------------------------ frame

    override fun onDraw(canvas: Canvas) {
        val now = System.nanoTime()
        val dt = if (lastFrameNanos == 0L) 0.016f else ((now - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
        lastFrameNanos = now
        t += dt
        levelOpenTime += dt

        update(dt)
        render(canvas, dt)
        if (isAttachedToWindow) postInvalidateOnAnimation()
    }

    private fun update(dt: Float) {
        sound.update(dt)
        ui.advance(dt)
        if (screenAnim < 1f) screenAnim = min(1f, screenAnim + dt * 6.5f)
        if (winShown) winShownTime += dt
        if (toastTime > 0f) toastTime = max(0f, toastTime - dt)
        if (fadeAlpha > 0f) fadeAlpha = max(0f, fadeAlpha - dt * 3.4f)

        when (screen) {
            Screen.GAME -> {
                val s = session ?: return
                if (!winShown && !paused) {
                    s.update(dt)
                }
                if (s.state == PlayState.WON && lastState != PlayState.WON) {
                    sound.play("win", 0.9f)
                    sound.play("star", 0.6f, 1.1f)
                }
                if (s.state == PlayState.LOST && lastState != PlayState.LOST) {
                    sound.play("fail", 0.8f)
                }
                lastState = s.state
                if (s.inkSpent > s.level.ink && !inkToasted && s.state == PlayState.PLAYING) {
                    inkToasted = true
                    toast(ui.s("ink_over"))
                }
                if (s.state == PlayState.WON && !winSaved && s.winTimer > 0.4f) {
                    winSaved = true
                    winShown = true
                    winShownTime = 0f
                    prefs.setStars(levelId, s.stars)
                    prefs.setBestTime(levelId, s.totalSolveTime)
                    starsDirty = true
                }
            }

            else -> {}
        }
    }

    private fun render(canvas: Canvas, dt: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        layoutWorld(w, h, session?.viewHeight ?: 13f)

        painter.drawBackground(canvas, w, h, t)

        // screens slide/fade in instead of switching abruptly
        val animating = screenAnim < 0.999f
        if (animating) {
            val p = easeOutCubic(screenAnim)
            canvas.saveLayerAlpha(0f, 0f, w, h, (255 * (0.15f + 0.85f * p)).toInt())
            val sc = 0.975f + 0.025f * p
            canvas.scale(sc, sc, w / 2f, h / 2f)
        }

        when (screen) {
            Screen.MENU -> {
                sound.playMusic("menu")
                buttons = ui.drawMenu(canvas, w, h, t, totalStars(), levels.size * 3)
                drawPressed(canvas)
            }

            Screen.LEVELS -> {
                sound.playMusic("menu")
                // the grid itself is a native RecyclerView floating above this canvas
                buttons = ui.drawLevelsHeader(canvas, w, h, t, totalStars(), levels.size * 3)
                drawPressed(canvas)
            }

            Screen.GAME -> renderGame(canvas, w, h)

            Screen.SETTINGS -> {
                sound.playMusic("menu")
                buttons = ui.drawMenu(canvas, w, h, t, totalStars(), levels.size * 3)
                buttons = ui.drawSettings(canvas, w, h, t, languageLabel())
                drawPressed(canvas)
            }
        }

        if (animating) canvas.restore()

        if (toastTime > 0f) ui.drawToast(canvas, w, h, toastMsg, min(1f, toastTime * 2f))
        ui.fade(canvas, w, h, fadeAlpha)
    }

    private fun renderGame(canvas: Canvas, w: Float, h: Float) {
        val s = session ?: return
        sound.playMusic("game")
        if (s.engine.worldHeight != s.viewHeight) s.engine.worldHeight = s.viewHeight

        painter.drawPlayfield(canvas, wLeft, wTop, wRight, wBottom, boardCorner)
        canvas.save()
        canvas.clipPath(boardPath)
        canvas.translate(0f, wBottom)
        canvas.scale(wScale, -wScale)
        canvas.translate(wOffX, wOffY)
        if (s.shake > 0.01f) {
            canvas.translate(sin(t * 71f) * s.shake * 0.07f, kotlin.math.cos(t * 63f) * s.shake * 0.07f)
        }
        painter.drawWorld(canvas, s.engine, s, wScale, t)
        if (s.hintTime > 0f) {
            val a = (255 * min(1f, s.hintTime / 0.35f)).toInt().coerceIn(0, 255)
            val progress = 1f
            // a faint guide over the whole solution + the parts that can really be drawn
            painter.drawHint(canvas, s.level.hints, progress, (a * 0.30f).toInt(), t)
            painter.drawHint(canvas, if (s.hintLines.isEmpty()) s.level.hints else s.hintLines, progress, a, t)
        }
        canvas.restore()

        buttons = ui.drawHud(
            canvas, w, h, t, s.level, s,
            goalText(s.level)
        )

        // intro caption
        if (levelOpenTime < 2.2f && !winShown) {
            val a = when {
                levelOpenTime < 0.35f -> levelOpenTime / 0.35f
                levelOpenTime < 1.5f -> 1f
                else -> (2.2f - levelOpenTime) / 0.7f
            }.coerceIn(0f, 1f)
            ui.drawIntroCard(canvas, w, h, a, goalText(s.level))
        }

        if (winShown) {
            buttons = ui.drawWin(
                canvas, w, h, winShownTime, levelId, s.stars,
                s.totalSolveTime, prefs.bestTime(levelId), nextLevelId() != null,
                s.timeOk, s.inkOk, s.shapesOk
            )
        } else if (paused) {
            buttons = ui.drawPause(canvas, w, h, min(2f, t))
        }

        if (s.lastStrokeError > 0f) {
            ui.drawToast(canvas, w, h, blockedText(), min(1f, s.lastStrokeError * 2f))
        }
    }

    private fun drawPressed(canvas: Canvas) {
        // pressed state is already handled by the ui call; nothing to overlay
    }

    private fun totalStars(): Int {
        if (starsDirty) {
            starsTotal = prefs.totalStars(levelIds)
            starsDirty = false
        }
        return starsTotal
    }

    private fun goalText(level: Level): String = ui.s(level.goalKey)

    private fun blockedText(): String = if (prefs.language == "ru") "Здесь рисовать нельзя" else "Can't draw here"

    private fun languageLabel(): String = when (prefs.language) {
        "en" -> "English"
        "ru" -> "Русский"
        else -> if (prefs.language == null) (if (isRussian()) "Русский" else "English") else "Auto"
    }

    private fun isRussian(): Boolean =
        java.util.Locale.getDefault().language == "ru"

    // ------------------------------------------------------------------ input

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = x
                downY = y
                dragDist = 0f
                pressed = hit(x, y)
                if (pressed == null) {
                    when (screen) {
                        Screen.GAME -> startStroke(x, y)
                        else -> {}
                    }
                } else {
                    ui.onPress(pressed?.id)
                    sound.play("tap", 0.5f)
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                dragDist = max(dragDist, hypot(x - downX, y - downY))
                if (screen == Screen.GAME && session?.drawing == true) {
                    moveStroke(x, y)
                }
                if (pressed != null && dragDist > ui.dp * 16f) {
                    pressed = null
                    ui.onPress(null)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (screen == Screen.GAME && session?.drawing == true) {
                    endStroke()
                }
                val b = pressed
                pressed = null
                ui.onPress(null)
                if (b != null && b.rect.contains(x, y) && dragDist < ui.dp * 20f) {
                    handleButton(b.id, x, y)
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                if (screen == Screen.GAME) {
                    session?.cancelStroke()
                }
                pressed = null
                ui.onPress(null)
                return true
            }
        }
        return true
    }

    private fun hit(x: Float, y: Float): Btn? {
        for (i in buttons.indices.reversed()) {
            val b = buttons[i]
            if (b.rect.contains(x, y)) return b
        }
        return null
    }

    private fun startStroke(x: Float, y: Float) {
        val s = session ?: return
        if (winShown || paused) return
        val wx = toWorldX(x)
        val wy = toWorldY(y)
        if (s.beginStroke(wx, wy)) {
            sound.play("draw", 0.5f, 1.1f)
        } else if (s.lastStrokeError > 0f) {
            sound.play("blocked", 0.6f)
        }
    }

    private fun moveStroke(x: Float, y: Float) {
        val s = session ?: return
        s.moveStroke(toWorldX(x), toWorldY(y))
    }

    private fun endStroke() {
        val s = session ?: return
        if (s.endStroke()) {
            sound.play("solidify", 0.8f, 1f)
        } else if (s.lastStrokeError > 0f) {
            sound.play("blocked", 0.6f)
        }
    }

    // ------------------------------------------------------------------ actions

    private fun handleButton(id: String, x: Float, y: Float) {
        when {
            id == "play" -> openLevel(levelId)
            id == "levels" -> goto(Screen.LEVELS)
            id == "settings" -> {
                settingsReturn = screen
                goto(Screen.SETTINGS)
            }
            id == "back" -> goto(Screen.MENU)
            id == "close" -> goto(settingsReturn)
            id.startsWith("level:") -> openLevel(id.substringAfter(':').toInt())
            id == "pause" -> paused = true
            id == "resume" -> paused = false
            id == "restart" || id == "retry" -> {
                paused = false
                winShown = false
                restartLevel()
            }
            id == "menu" -> {
                paused = false
                winShown = false
                goto(Screen.LEVELS)
            }
            id == "next" -> nextLevelId()?.let { openLevel(it) }
            id == "hint" -> requestHint()
            id == "music" -> {
                prefs.musicOn = !prefs.musicOn
                toast(if (prefs.musicOn) "♪ on" else "♪ off")
            }
            id == "sound" -> {
                prefs.soundOn = !prefs.soundOn
                toast(if (prefs.soundOn) "♪ on" else "♪ off")
            }
            id == "unlock" -> prefs.unlockAll = !prefs.unlockAll
            id == "lang" -> {
                prefs.language = when (prefs.language) {
                    null -> "en"
                    "en" -> "ru"
                    else -> null
                }
                (context as? Activity)?.recreate()
            }
            id == "reset" -> {
                prefs.resetProgress()
                toast(ui.s("settings_reset_done"))
            }
        }
    }

    private fun requestHint() {
        val s = session ?: return
        if (s.level.hints.isEmpty()) {
            toast(ui.s("hint_unavailable"))
            return
        }
        s.requestHint()
        if (s.hintTime <= 0f) {
            toast(ui.s("hint_unavailable"))
            return
        }
        toast(ui.s("hint_toast"))
        sound.play("tap", 0.6f, 1.3f)
    }

    private fun toast(msg: String) {
        toastMsg = msg
        toastTime = 1.6f
    }

    fun openLevel(id: Int) {
        val level = levels.firstOrNull { it.id == id } ?: return
        levelId = id
        prefs.lastLevelId = id
        layoutWorld(width.toFloat(), height.toFloat())
        val s = LevelSession(level)
        s.onImpactSound = { strength ->
            if (strength > 0.45f) sound.play("hitHard", 0.30f + strength * 0.45f, 0.95f)
            else sound.play("hitSoft", 0.22f, 0.9f + strength * 0.3f)
        }
        s.onBreakSound = { sound.play("glass", 0.8f) }
        s.start(0f)
        session = s
        paused = false
        winShown = false
        winShownTime = 0f
        winSaved = false
        lastState = null
        levelOpenTime = 0f
        inkToasted = false
        screen = Screen.GAME
        screenAnim = 0f
        sound.playMusic("game")
        onScreenChange?.invoke(screen)
    }

    private fun restartLevel() {
        val s = session ?: return
        s.start(0f)
        lastState = null
        levelOpenTime = 0f
        inkToasted = false
        fadeAlpha = 0.5f
    }

    private fun nextLevelId(): Int? {
        val idx = levels.indexOfFirst { it.id == levelId }
        if (idx < 0 || idx + 1 >= levels.size) return null
        return levels[idx + 1].id
    }

    // ------------------------------------------------------------------ test hooks
    // (used by the Robolectric smoke test that renders real screenshots in CI)

    internal val debugScreen: Screen get() = screen

    internal fun debugOpenLevel(id: Int) = openLevel(id)

    internal fun debugTap(id: String) = handleButton(id, width / 2f, height / 2f)

    internal fun debugButtonIds(): List<String> = buttons.map { it.id }

    internal fun debugSession(): LevelSession? = session

    /** Fast-forwards the simulation without waiting for real wall clock time. */
    internal fun debugAdvance(seconds: Float) {
        var left = seconds
        while (left > 0f) {
            val step = min(1f / 60f, left)
            t += step
            levelOpenTime += step
            update(step)
            left -= step
        }
    }

    internal val debugWorldBottom: Float get() = wBottom

    internal val debugWorldScale: Float get() = wScale

    internal val debugOffX: Float get() = wOffX

    internal val debugOffY: Float get() = wOffY

    internal val debugWinShown: Boolean get() = winShown

    internal fun debugHoldButton(id: String) = ui.onPress(id)

    internal fun debugReleaseButton() = ui.onPress(null)

    internal fun debugDump(): String {
        val sb = StringBuilder()
        val s = session ?: return "no session"
        sb.append("scale=").append(wScale).append(" bottom=").append(wBottom)
            .append(" top=").append(wTop).append(" offX=").append(wOffX)
            .append(" offY=").append(wOffY).append(" viewH=").append(s.viewHeight).append('\n')
        for (o in s.engine.objects) {
            val xs = StringBuilder()
            for (b in o.boxes) xs.append("[").append(b[0]).append(',').append(b[1]).append(',')
                .append(b[2]).append(',').append(b[3]).append("]")
            val cs = o.circles.firstOrNull()
            sb.append(o.type).append(" tag=").append(o.tag)
                .append(" pos=").append(o.posX()).append(',').append(o.posY())
                .append(" ang=").append(o.angle())
                .append(" zx=").append(o.zx).append(" zy=").append(o.zy)
                .append(" zw=").append(o.zw).append(" zh=").append(o.zh)
                .append(" boxes=").append(xs)
            if (cs != null) sb.append(" r=").append(cs[2])
            sb.append(" screenX=").append((o.posX() + wOffX) * wScale)
            sb.append('\n')
        }
        return sb.toString()
    }

    internal val debugWorldTop: Float get() = wTop

    private fun goto(target: Screen) {
        if (target == screen) return
        screen = target
        screenAnim = 0f
        pressed = null
        onScreenChange?.invoke(target)
    }
}
