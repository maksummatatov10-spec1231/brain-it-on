package com.arena.inkbrain

import android.graphics.Bitmap
import android.graphics.Canvas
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
        frames(view, 20)
        assertEquals(Screen.GAME, view.debugScreen)
        shot(view, "02_game_level4")

        stroke(view, listOf(700f to 700f, 620f to 900f, 540f to 1100f, 460f to 1300f))
        frames(view, 25)
        assertNotNull(view.debugSession())
        assertEquals(1, view.debugSession()!!.strokesUsed)
        shot(view, "03_game_after_stroke")
    }

    @Test
    fun everyLevelStartsAndRenders() {
        val view = buildView()
        for (id in 1..24) {
            view.debugOpenLevel(id)
            frames(view, 2, sleepMs = 4)
            assertEquals("level $id did not open", Screen.GAME, view.debugScreen)
            if (id == 1 || id == 17 || id == 20 || id == 24) shot(view, "level_$id")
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
    fun hintShowsGhostShape() {
        val view = buildView()
        frames(view, 3)
        view.debugOpenLevel(4)
        frames(view, 6)
        view.debugTap("hint")
        frames(view, 12)
        assertTrue("hint timer did not start", view.debugSession()!!.hintTime > 0f)
        shot(view, "06_hint")
    }
}
