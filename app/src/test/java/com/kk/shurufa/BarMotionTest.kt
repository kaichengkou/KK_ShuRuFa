package com.kk.shurufa

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import com.kk.shurufa.keyboard.CandidateBar
import com.kk.shurufa.keyboard.FrameRate
import com.kk.shurufa.keyboard.GridPanel
import com.kk.shurufa.keyboard.KbTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * The bar and the opened candidates change at every word: no frame of it may be empty, and none
 * may ask the window for another refresh rate (on Android 11–14 that is a call to the system each time).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w400dp-h860dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BarMotionTest {
    private val screen = Robolectric.buildActivity(Activity::class.java)
    private lateinit var act: Activity
    private lateinit var prefs: Prefs

    @Before fun open() { act = screen.setup().get(); prefs = Prefs(act).apply { put(Prefs.ANIMATIONS, true); put(Prefs.THEME, "light") } }
    @After fun close() { FrameRate.window = null; screen.pause().stop().destroy(); prefs.sp.edit().clear().apply() }

    private fun frame(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun show(v: View, h: Int) {
        val host = FrameLayout(act); host.addView(v, FrameLayout.LayoutParams(-1, h)); act.setContentView(host)
        frame(50)
        val w = act.resources.displayMetrics.widthPixels
        host.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST)); host.layout(0, 0, w, host.measuredHeight)
    }

    /** How much is written on [v] now: pixels clearly off the ground color. */
    private fun ink(v: View, ground: Int): Int {
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        return px.count { p -> intArrayOf(0, 8, 16).any { s -> Math.abs(((p shr s) and 255) - ((ground shr s) and 255)) > 24 } }
    }

    private fun highRate() = FrameRate::class.java.getDeclaredField("high").apply { isAccessible = true }.getBoolean(FrameRate)

    @Test fun theBarIsNeverEmptyBetweenWords() {
        val bar = CandidateBar(act, prefs); show(bar, -2)
        val ground = KbTheme.resolve(act, prefs).background
        FrameRate.window = act.window
        bar.showToolbar(); repeat(12) { frame(30); ink(bar, ground) }
        val words = listOf("你好", "拟好", "你号", "泥好")
        fun rest(set: () -> Unit): Int { set(); repeat(12) { frame(30); ink(bar, ground) }; return ink(bar, ground) }
        val composed = rest { bar.showCandidates("ni hao", words) }
        val next = rest { bar.showPredictions(listOf("朋友", "啊", "吗", "世界")) }
        repeat(3) {
            bar.showCandidates("ni hao", words)
            for (step in 0..7) { assertTrue("candidates, frame $step", ink(bar, ground) > composed * 0.6); frame(16) }
            bar.showPredictions(listOf("朋友", "啊", "吗", "世界"))
            for (step in 0..7) { assertTrue("next words, frame $step", ink(bar, ground) > next * 0.6); frame(16) }
        }
        assertEquals("a fade is no reason to change the screen's rate", false, highRate())
    }

    @Test fun expandedTapFollowsOnlyTheUniqueSameReading() {
        val grid = GridPanel(act, prefs).apply { cellStyle = GridPanel.CellStyle.FLAT; columns = 4; rowHeightDp = 50f }
        show(grid, 300)
        val hits = mutableListOf<Int>()
        grid.onItem = { hits.add(it) }
        fun tap(action: Int) {
            val e = android.view.MotionEvent.obtain(0, 0, action, 24f, 26f, 0)
            try { grid.onTouchEvent(e) } finally { e.recycle() }
        }
        grid.setItems(listOf("你","泥"), keys = listOf("你3","泥2"), code = "ni")
        frame(30)
        tap(0)
        grid.setItems(listOf("你好","你"), keys = listOf("你好","你3"), code = "nih")
        tap(1)
        assertTrue(hits == listOf(1))
        tap(0)
        grid.setItems(listOf("你好","你好"), code = "niha")
        tap(1)
        assertTrue(hits == listOf(1))
    }

    @Test fun theOpenedCandidatesDoNotBlinkWhileTyping() {
        val grid = GridPanel(act, prefs).apply { cellStyle = GridPanel.CellStyle.FLAT; columns = 8; rowHeightDp = 50f; highlightFirst = true }
        show(grid, 500)
        val ground = KbTheme.resolve(act, prefs).background
        val a = listOf("你好", "拟好", "你好啊朋友", "你好吗", "你还", "你", "尼", "泥", "逆", "拟"); val b = listOf("你", "尼", "泥", "逆", "拟", "倪", "妮", "腻", "匿", "霓")
        grid.setItems(a); repeat(12) { frame(30); ink(grid, ground) }
        val full = ink(grid, ground)
        repeat(3) { grid.setItems(b); assertTrue(ink(grid, ground) > full * 0.5); grid.setItems(a); assertEquals("whole at once", full, ink(grid, ground)) }
    }
}
