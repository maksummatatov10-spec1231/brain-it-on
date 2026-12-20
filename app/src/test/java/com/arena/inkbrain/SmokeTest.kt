package com.arena.inkbrain

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.os.Looper
import androidx.recyclerview.widget.RecyclerView
import com.arena.inkbrain.model.LevelRepo
import com.arena.inkbrain.session.LevelSession
import com.arena.inkbrain.session.PlayState
import com.arena.inkbrain.ui.LevelsPanel
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * Renders the real game on the JVM (Robolectric + native graphics) so CI catches
 * launch crashes and attaches actual screenshots of the game.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "ru-rRU-xxhdpi")
class SmokeTest {

    private val w = 1080
    private val h = 2400

    private fun buildView(): GameView {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val view = GameView(activity)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, w, h)
        return view
    }

    private fun frames(view: View, count: Int, sleepMs: Long = 12) {
        repeat(count) {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
            if (sleepMs > 0) Thread.sleep(sleepMs)
        }
    }

    private fun render(view: View): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        return bmp
    }

    /** Brightness of the darkest pixel in a horizontal band (ground / objects must show up). */
    private fun darkestInBand(bmp: Bitmap, y: Int, x0: Int = 40, x1: Int = 1040): Int {
        var best = 255
        var x = x0
        while (x < x1) {
            val c = bmp.getPixel(x, y)
            val lum = (Color.red(c) * 30 + Color.green(c) * 59 + Color.blue(c) * 11) / 100
            if (lum < best) best = lum
            x += 8
        }
        return best
    }

    private fun countOrange(bmp: Bitmap, y0: Int, y1: Int): Int {
        var n = 0
        var y = y0
        while (y < y1) {
            var x = 0
            while (x < w) {
                val c = bmp.getPixel(x, y)
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                if (r > 200 && g in 120..215 && b < 130) n++
                x += 4
            }
            y += 4
        }
        return n
    }

    private fun diffCount(a: Bitmap, b: Bitmap, y0: Int = 0, y1: Int = h): Int {
        var n = 0
        var y = y0
        while (y < y1) {
            var x = 0
            while (x < w) {
                if (a.getPixel(x, y) != b.getPixel(x, y)) n++
                x += 3
            }
            y += 3
        }
        return n
    }

    private fun shot(view: View, name: String) {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val dir = File("build/screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun tap(view: View, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x, y, 0)
        view.dispatchTouchEvent(down)
        view.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
    }

    private fun stroke(view: View, pts: List<Pair<Float, Float>>) {
        val t = SystemClock.uptimeMillis()
        var time = t
        val first = pts.first()
        view.dispatchTouchEvent(MotionEvent.obtain(t, time, MotionEvent.ACTION_DOWN, first.first, first.second, 0))
        for (p in pts.drop(1)) {
            time += 16
            view.dispatchTouchEvent(MotionEvent.obtain(t, time, MotionEvent.ACTION_MOVE, p.first, p.second, 0))
        }
        time += 16
        view.dispatchTouchEvent(MotionEvent.obtain(t, time, MotionEvent.ACTION_UP, pts.last().first, pts.last().second, 0))
    }

    @Test
    fun levelsLoadFromAssets() {
        val levels = LevelRepo.load(RuntimeEnvironment.getApplication())
        assertEquals(24, levels.size)
        for (level in levels) {
            assertTrue("level ${level.id} has no objects", level.objects.isNotEmpty())
            assertTrue("level ${level.id} has no hint", level.hints.isNotEmpty())
        }
    }

    @Test
    fun menuRendersWithoutCrash() {
        val view = buildView()
        frames(view, 10)
        assertTrue(view.debugButtonIds().contains("play"))
        shot(view, "01_menu")
    }

    @Test
    fun gameScreenRendersAndAcceptsInk() {
        val view = buildView()
        frames(view, 4)
        view.debugOpenLevel(4)
        view.debugAdvance(2.8f)
        frames(view, 3)
        assertEquals(Screen.GAME, view.debugScreen)

        // The floor must be visible above the bottom controls, never cropped.
        val before = render(view)
        var floorY = -1
        var floorY2 = -1
        var dark = 255
        for (y in (view.debugWorldBottom.toInt() - 120)..(view.debugWorldBottom.toInt() - 2) step 4) {
            val d = darkestInBand(before, y)
            if (d < dark) {
                dark = d
                floorY = y
            }
        }
        floorY2 = floorY
        println(
            "DEBUG frame top=${view.debugWorldTop} bottom=${view.debugWorldBottom} " +
                "scale=${view.debugWorldScale} darkest=$dark at y=$floorY " +
                "px(540,2128)=${Integer.toHexString(before.getPixel(540, 2128))} " +
                "px(540,2100)=${Integer.toHexString(before.getPixel(540, 2100))} " +
                "px(540,2060)=${Integer.toHexString(before.getPixel(540, 2060))} " +
                "px(540,1400)=${Integer.toHexString(before.getPixel(540, 1400))}"
        )
        assertTrue("floor not visible (darkest=$dark at $floorY2)", dark < 110)
        assertTrue("board overlaps the HUD", view.debugWorldTop > 250f)
        assertTrue("board runs under the controls", view.debugWorldBottom < 2210f)
        assertTrue("board is too small", view.debugWorldBottom - view.debugWorldTop > h * 0.45f)
        shot(view, "02_game_level4")

        stroke(view, listOf(700f to 760f, 620f to 960f, 540f to 1160f, 470f to 1330f))
        view.debugAdvance(0.5f)
        frames(view, 3)
        assertNotNull(view.debugSession())
        assertEquals(1, view.debugSession()!!.strokesUsed)
        shot(view, "03_game_after_stroke")
    }

    @Test
    fun everyLevelStartsAndRenders() {
        val view = buildView()
        for (id in 1..24) {
            view.debugOpenLevel(id)
            view.debugAdvance(2.6f)
            frames(view, 2, sleepMs = 4)
            assertEquals("level $id did not open", Screen.GAME, view.debugScreen)
            assertTrue("level $id board too high: ${view.debugWorldTop}", view.debugWorldTop > 250f)
            assertTrue(
                "level $id board too low: ${view.debugWorldBottom}",
                view.debugWorldBottom < 2210f
            )
            if (id == 1 || id == 17 || id == 20 || id == 24) {
                shot(view, "level_$id")
                if (id == 24) {
                    val dump = view.debugDump()
                    println("DUMP L24\n$dump")
                    File("build/screenshots/_layout.txt").writeText(dump)
                }
            }
        }
    }

    private fun buildActivityRoot(): Triple<MainActivity, View, GameView> {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val game = activity.debugGameView()!!
        val root = activity.findViewById<View>(android.R.id.content)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, w, h)
        shadowOf(Looper.getMainLooper()).idle()
        return Triple(activity, root, game)
    }

    @Test
    fun levelListIsANativeScrollingList() {
        val (_, root, game) = buildActivityRoot()
        frames(game, 3)
        game.debugTap("levels")
        game.debugAdvance(0.4f)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        root.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, w, h)
        shadowOf(Looper.getMainLooper()).idle()

        val panel: LevelsPanel = game.parent.let { (it as android.widget.FrameLayout).getChildAt(1) as LevelsPanel }
        assertEquals(View.VISIBLE, panel.visibility)
        assertTrue("level grid is empty", panel.list.childCount > 0)
        panel.alpha = 1f
        panel.translationY = 0f

        val first = render(root)
        File("build/screenshots").mkdirs()
        FileOutputStream(File("build/screenshots/04_levels.png")).use {
            first.compress(Bitmap.CompressFormat.PNG, 100, it)
        }

        // the list must really scroll (RecyclerView fling machinery, not our own math)
        val before = panel.list.computeVerticalScrollOffset()
        panel.list.scrollBy(0, 600)
        shadowOf(Looper.getMainLooper()).idle()
        root.layout(0, 0, w, h)
        val after = panel.list.computeVerticalScrollOffset()
        assertTrue("list did not scroll ($before -> $after)", after > before)

        // settings still renders (canvas)
        game.debugTap("back")
        game.debugAdvance(0.2f)
        game.debugTap("settings")
        frames(game, 6)
        assertEquals(Screen.SETTINGS, game.debugScreen)
        shot(game, "05_settings")
    }

    @Test
    fun hintsAreDrawableOnEveryLevel() {
        val levels = LevelRepo.load(RuntimeEnvironment.getApplication())
        var drawable = 0
        var clipped = 0
        for (level in levels) {
            val session = LevelSession(level)
            session.start(0f)
            session.skipIntro()
            session.requestHint()
            val lines = session.hintLines
            val ok = lines.any { it.size >= 4 }
            if (ok) drawable++
            if (lines.size != level.hints.size) clipped++
            for (line in lines) {
                var i = 0
                while (i + 1 < line.size) {
                    val x = line[i]
                    val y = line[i + 1]
                    assertTrue(
                        "hint of level ${level.id} leaves the drawable area ($x,$y)",
                        session.inDrawableArea(x, y)
                    )
                    i += 2
                }
            }
            println("HINT L${level.id} lines=${lines.size} drawable=$ok")
        }
        assertTrue("only $drawable/${levels.size} levels have a usable hint", drawable >= levels.size - 2)
        println("HINT clipped=$clipped/${levels.size}")
        File("ci-logs").mkdirs()
    }

    @Test
    fun inkIsASoftLimitAndCostsAStar() {
        val view = buildView()
        frames(view, 3)
        view.debugOpenLevel(1)
        view.debugAdvance(2.6f)
        frames(view, 2, sleepMs = 0)
        val s = view.debugSession()!!
        val budget = s.inkLeft
        assertTrue("level 1 has no budget", budget > 1f)

        // a zigzag much longer than the budget: drawing must simply continue
        val top = view.debugWorldTop + 140f
        val bottom = view.debugWorldBottom - 260f
        val pts = ArrayList<Pair<Float, Float>>()
        var i = 0
        while (i < 12) {
            val x = if (i % 2 == 0) 260f else 800f
            pts.add(x to (top + (bottom - top) * (i / 12f)))
            i++
        }
        stroke(view, pts)
        view.debugAdvance(0.4f)
        assertTrue(
            "ink was not consumed: spent=${s.inkSpent} ink=${s.level.ink} used=${s.strokesUsed} " +
                "state=${s.state} pts=${s.currentPoints.size} objs=${s.engine.objects.size}",
            s.inkSpent > s.level.ink
        )
        assertTrue("pencil star must be lost", !s.inkOk)
        assertTrue("the stroke itself must still exist", s.strokesUsed == 1)

        // the level still finishes, just with one star less
        view.debugAdvance(1.2f)
        assertTrue("level 1 did not finish", view.debugWinShown)
        assertEquals("wrong stars for an over-budget solve", 2, s.stars)
    }

    @Test
    fun releasedInkFallsToTheGround() {
        val view = buildView()
        frames(view, 3)
        view.debugOpenLevel(4)
        view.debugAdvance(2.6f)
        frames(view, 2, sleepMs = 0)
        val s = view.debugSession()!!
        val groundY = view.debugWorldBottom

        // a short line high above the shelf: nothing is under it
        stroke(view, listOf(300f to 900f, 420f to 900f, 540f to 900f))
        val ink = s.engine.objects.first { it.isStroke }
        val startWorldY = ink.posY()
        assertTrue("ink is still static after release", !ink.isStatic)
        shot(view, "08_ink_air")

        view.debugAdvance(0.35f)
        val midY = ink.posY()
        view.debugAdvance(0.9f)
        val restY = ink.posY()
        shot(view, "09_ink_fallen")
        assertTrue("ink did not start falling ($startWorldY -> $midY)", midY < startWorldY - 0.3f)
        assertTrue("ink did not land ($startWorldY -> $restY)", restY < startWorldY - 1.5f)

        // it must be resting on the ground, not falling through it
        assertTrue("ink fell through the ground (y=$restY)", restY > -1f)

        // and it must be visible right above the ground line
        val bmp = render(view)
        var dark = 0
        var y = (groundY - 60).toInt()
        while (y < (groundY - 3).toInt()) {
            var x = 260
            while (x < 820) {
                val px = bmp.getPixel(x, y)
                val lum = (Color.red(px) * 30 + Color.green(px) * 59 + Color.blue(px) * 11) / 100
                if (lum < 90) dark++
                x += 4
            }
            y += 3
        }
        assertTrue("fallen ink is not visible on the ground (dark=$dark)", dark > 60)
    }

    @Test
    fun liveStrokeIsSolidAndCollidable() {
        val view = buildView()
        frames(view, 3)
        view.debugOpenLevel(4)
        view.debugAdvance(2.6f)
        frames(view, 2, sleepMs = 0)
        val s = view.debugSession()!!

        // draw without lifting the finger
        val t = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 500f, 1100f, 0))
        var time = t
        for (k in 1..8) {
            time += 16
            view.dispatchTouchEvent(
                MotionEvent.obtain(t, time, MotionEvent.ACTION_MOVE, 500f + k * 30f, 1100f + k * 22f, 0)
            )
        }
        assertTrue("drawing flag lost", s.drawing)
        val live = s.engine.objects.firstOrNull { it.isStroke }
        assertNotNull("ink is not a body while drawing", live)
        assertTrue("live ink has no collision fixtures", live!!.boxes.isNotEmpty())

        // pixel check: what is drawn is solid ink, not a translucent preview
        val bmp = render(view)
        val px = bmp.getPixel(560, 1140)
        val lum = (Color.red(px) * 30 + Color.green(px) * 59 + Color.blue(px) * 11) / 100
        assertTrue(
            "live stroke is not opaque (lum=$lum, objs=${s.engine.objects.size}, " +
                "boxes=${live.boxes.size}, path=${live.pathLocal?.size})",
            lum < 90
        )

        // and it already blocks the world: a falling object must not pass through
        val before = live.boxes.size
        view.debugAdvance(0.3f)
        assertEquals("live body disappeared", before, s.engine.objects.first { it.isStroke }.boxes.size)

        val beforeFall = s.engine.objects.first { it.isStroke }.posY()
        view.dispatchTouchEvent(MotionEvent.obtain(t, time + 16, MotionEvent.ACTION_UP, 500f + 240f, 1276f, 0))
        view.debugAdvance(0.2f)
        assertEquals("stroke was not committed", 1, s.strokesUsed)

        // released ink is a free body now: it must be pulled down by gravity
        val released = s.engine.objects.first { it.isStroke }
        assertTrue("released ink is still static", !released.isStatic)
        view.debugAdvance(0.5f)
        assertTrue(
            "released ink does not fall (before=$beforeFall, after=${released.posY()})",
            released.posY() < beforeFall - 0.5f
        )
    }

    @Test
    fun strokeStopsAtObjectsAndBorders() {
        val view = buildView()
        frames(view, 3)
        view.debugOpenLevel(4)
        view.debugAdvance(2.6f)
        val s = view.debugSession()!!
        val ball = s.engine.objects.firstOrNull { it.type == com.arena.inkbrain.model.ObjType.BALL }!!
        val bx = (ball.posX() + view.debugOffX) * view.debugWorldScale
        val by = view.debugWorldBottom - (ball.posY() + view.debugOffY) * view.debugWorldScale
        val r = ball.boundRadius() * view.debugWorldScale

        // start under the ball and try to draw straight through it
        val startY = by + r + 90f
        val t = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, bx, startY, 0))
        var time = t
        for (k in 1..12) {
            time += 16
            view.dispatchTouchEvent(MotionEvent.obtain(t, time, MotionEvent.ACTION_MOVE, bx, startY - k * 40f, 0))
        }
        time += 16
        view.dispatchTouchEvent(MotionEvent.obtain(t, time, MotionEvent.ACTION_UP, bx, startY - 12 * 40f, 0))

        val top = s.engine.objects.firstOrNull { it.isStroke }?.let { o ->
            var maxY = -99f
            val p = o.pathLocal ?: return@let null
            var k = 0
            while (k + 1 < p.size) {
                maxY = maxOf(maxY, o.posY() + p[k + 1])
                k += 2
            }
            maxY
        }
        assertNotNull("no stroke was created", top)
        assertTrue(
            "stroke went through the ball (top=$top ball=${ball.posY()} r=${ball.boundRadius()})",
            top!! <= ball.posY() - ball.boundRadius() + 0.15f
        )

        // the cup must survive any impact
        val glass = s.engine.objects.filter { it.mat == com.arena.inkbrain.model.Mat.GLASS }
        assertTrue("no glass cup on level 4", glass.isNotEmpty())
        for (g in glass) assertTrue("the cup is breakable", g.unbreakable)
    }

    @Test
    fun winPanelIsBigAndReadable() {
        val view = buildView()
        frames(view, 3)
        view.debugOpenLevel(1)
        view.debugAdvance(2.6f)
        stroke(view, listOf(240f to 1180f, 340f to 1240f, 470f to 1275f, 590f to 1240f, 700f to 1170f))
        view.debugAdvance(1.6f)
        frames(view, 2)
        assertTrue("level 1 did not complete", view.debugWinShown)
        view.debugAdvance(0.9f)
        frames(view, 2)
        // the win card must cover a serious part of the screen, not be a tiny speck
        val bmp = render(view)
        var cardPx = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val c = bmp.getPixel(x, y)
                if (Color.red(c) > 245 && Color.green(c) > 245 && Color.blue(c) > 245) cardPx++
                x += 6
            }
            y += 6
        }
        assertTrue("win card too small ($cardPx)", cardPx > 3000)
        assertTrue(view.debugButtonIds().contains("retry"))
        shot(view, "07_win")
    }

    @Test
    fun buttonPressAnimates() {
        val view = buildView()
        frames(view, 4)
        val idle = render(view)
        view.debugHoldButton("play")
        view.debugAdvance(0.22f)
        frames(view, 2)
        val pressed = render(view)
        view.debugReleaseButton()
        view.debugAdvance(0.35f)
        frames(view, 2)
        val released = render(view)
        assertTrue("press has no visual feedback", diffCount(idle, pressed) > 400)
        assertTrue("button does not spring back", diffCount(idle, released) < diffCount(idle, pressed))
        view.debugHoldButton("play")
        view.debugAdvance(0.22f)
        frames(view, 2)
        shot(view, "08_pressed")
        view.debugReleaseButton()
    }

    @Test
    fun hintShowsGhostShape() {
        val view = buildView()
        frames(view, 3)
        view.debugOpenLevel(4)
        view.debugAdvance(2.8f)
        val before = render(view)
        val y0 = view.debugWorldTop.toInt()
        val y1 = view.debugWorldBottom.toInt()
        val clean = countOrange(before, y0, y1)

        view.debugTap("hint")
        view.debugAdvance(0.25f)
        frames(view, 2)
        assertTrue("hint timer did not start", view.debugSession()!!.hintTime > 0f)
        val after = countOrange(render(view), y0, y1)
        assertTrue("ghost shape not drawn ($clean -> $after)", after > clean + 120)
        shot(view, "06_hint")

        // The bulb must work on every level, not just the hand-authored ones.
        for (id in 1..24) {
            view.debugOpenLevel(id)
            view.debugAdvance(0.3f)
            frames(view, 1, sleepMs = 0)
            view.debugTap("hint")
        }
    }
}
