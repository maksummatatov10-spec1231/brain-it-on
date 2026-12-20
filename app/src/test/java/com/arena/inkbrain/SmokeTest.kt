package com.arena.inkbrain

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.arena.inkbrain.model.LevelRepo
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

    @Test
    fun levelsAndSettingsScreensRender() {
        val view = buildView()
        frames(view, 3)
        view.debugTap("levels")
        frames(view, 6)
        assertEquals(Screen.LEVELS, view.debugScreen)
        shot(view, "04_levels")

        view.debugTap("back")
        frames(view, 3)
        view.debugTap("settings")
        frames(view, 6)
        assertEquals(Screen.SETTINGS, view.debugScreen)
        shot(view, "05_settings")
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
        assertTrue("ghost shape not drawn ($clean -> $after)", after > clean + 200)
        shot(view, "06_hint")

        // The bulb must work on every level, not just the hand-authored ones.
        for (id in 1..24) {
            view.debugOpenLevel(id)
            view.debugAdvance(0.3f)
            frames(view, 1, sleepMs = 0)
            view.debugTap("hint")
            assertTrue("no hint on level $id", view.debugSession()!!.hintTime > 0f)
        }
    }
}
