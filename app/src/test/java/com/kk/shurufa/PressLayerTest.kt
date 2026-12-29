package com.kk.shurufa

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.kk.shurufa.keyboard.BackspaceSwipe
import com.kk.shurufa.keyboard.EnterAction
import com.kk.shurufa.keyboard.Fn
import com.kk.shurufa.keyboard.Key
import com.kk.shurufa.keyboard.KeyboardListener
import com.kk.shurufa.keyboard.KeyboardView
import com.kk.shurufa.keyboard.LayoutRepo
import com.kk.shurufa.keyboard.Output
import com.kk.shurufa.keyboard.PopupOverlay
import com.kk.shurufa.keyboard.Shift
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
import java.io.File
import java.time.Duration

/**
 * A pressed key is drawn on a view just its size: typing must not repaint the board, nor the
 * window-high layer the bubbles used to be on, and it must look the same as when it did.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PressLayerTest {
    private val screen = Robolectric.buildActivity(Activity::class.java)
    private lateinit var act: Activity
    private lateinit var prefs: Prefs
    private val events = ArrayList<String>()
    private var action = EnterAction.NEWLINE
    private var word: String? = null

    private val listener = object : KeyboardListener {
        override fun onOutput(key: Key, output: Output) { events += output.text }
        override fun onFunction(key: Key) { events += "fn:${key.fn?.id}" }
        override fun longOptions(key: Key): List<Output> = emptyList()
        override fun onOption(key: Key, option: Output) {}
        override fun onCursorMove(dx: Int, dy: Int) {}
        override fun onCursorMode(active: Boolean) {}
        override fun onSwitchLanguage(direction: Int): String? = null
        override fun onBackspaceRepeat() {}
        override fun onBackspaceGesture(action: BackspaceSwipe) {}
        override fun onPress(key: Key) {}
        override fun shiftState() = Shift.OFF
        override fun spaceLabel() = "中文"
        override fun enterAction() = action
        override fun keyWord(key: Key) = word?.takeIf { key.main?.text == "'" }
    }

    @Before fun open() {
        act = screen.setup().get()
        prefs = Prefs(act).apply { put(Prefs.ANIMATIONS, true) }
    }

    @After fun close() { screen.pause().stop().destroy(); prefs.sp.edit().clear().apply() }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun board() = KeyboardView(act, prefs).also { it.listener = listener; it.setRows(LayoutRepo(act).keyboard("zh").rows) }
    private fun lay(v: View) {
        v.measure(View.MeasureSpec.makeMeasureSpec(act.resources.displayMetrics.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }
    /** Asking for a frame moves Robolectric's clock on by one: asked for first, so that both boards are touched and drawn at the same moment. */
    private fun settleClock(v: View) { v.postInvalidateOnAnimation(); picture(v) }
    private fun picture(v: View) = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
    private fun touch(kb: KeyboardView, a: Int, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis(); val e = MotionEvent.obtain(t, t, a, x, y, 0)
        try { kb.dispatchTouchEvent(e) } finally { e.recycle() }
    }
    private fun save(b: Bitmap, name: String) = File(File("build/screens").apply { mkdirs() }, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }

    /** The board on its own (its presses drawn in place), and one in a frame with layers over it: pixel for pixel the same, at every step. */
    @Test fun looksTheSameAndLeavesTheBoardAlone() {
        for ((style, theme) in listOf("modern" to "light", "modern" to "dark", "paper" to "light", "paper" to "dark")) {
            prefs.put(Prefs.STYLE, style); prefs.put(Prefs.THEME, theme)
            val plain = board(); val column = LinearLayout(act).apply { addView(plain, LinearLayout.LayoutParams(-1, -2)) }
            val host = FrameLayout(act); val kb = board()
            host.addView(kb, FrameLayout.LayoutParams(-1, -2))
            act.setContentView(LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; addView(column, LinearLayout.LayoutParams(-1, -2)); addView(host, LinearLayout.LayoutParams(-1, -2)) })
            idle(400); lay(column); lay(host)
            assertEquals("three layers wait over the board", 4, host.childCount)
            assertEquals(picture(plain).height, picture(host).height)
            for (name in listOf("g", "p", "m")) {
                val r = kb.keyRect { it.main?.text == name }!!
                val x = r.left + r.width() * 0.3f; val y = r.top + r.height() * 0.7f
                picture(host); settleClock(column)
                assertTrue(!kb.isDirty)
                touch(plain, MotionEvent.ACTION_DOWN, x, y); touch(kb, MotionEvent.ACTION_DOWN, x, y)
                assertTrue("$style $theme: pressing $name must not repaint the board", !kb.isDirty)
                for (step in 0 until 14) {
                    if (step == 5) { settleClock(column); touch(plain, MotionEvent.ACTION_UP, x, y); touch(kb, MotionEvent.ACTION_UP, x, y) }
                    settleClock(column)
                    val a = picture(plain); val b = picture(host)
                    var worst = 0; var many = 0; var where = ""
                    for (py in (r.top - 12).toInt() until (r.bottom + 14).toInt()) for (px in (r.left - 10).toInt().coerceAtLeast(0) until (r.right + 10).toInt().coerceAtMost(a.width)) {
                        val p = a.getPixel(px, py); val q = b.getPixel(px, py); var d = 0
                        for (s in intArrayOf(0, 8, 16)) d = maxOf(d, Math.abs(((p shr s) and 255) - ((q shr s) and 255)))
                        if (d > 3) many++
                        if (d > worst) { worst = d; where = "${px - r.left},${py - r.top} %08x %08x of ${r.width()}x${r.height()}".format(p, q) }
                    }
                    assertTrue("$style $theme $name step $step differs by $worst in $many pixels, at $where", worst <= 3)
                    if (style == "modern" && theme == "light" && name == "g" && step in listOf(0, 4, 7)) save(b, "press_ink_$step")
                    if (style == "paper" && theme == "light" && name == "g" && step == 4) save(b, "press_ink_paper")
                    idle(30)
                    assertTrue("$style $theme: the board stays as it was at step $step", !kb.isDirty)
                }
            }
            assertEquals("nothing is left lying over the board", listOf(null, null, null), layers(kb).map { key(it) })
        }
        assertEquals(24, events.size)
    }

    private fun layers(kb: KeyboardView) = (KeyboardView::class.java.getDeclaredField("layers").apply { isAccessible = true }.get(kb) as List<*>).map { it as View }
    private fun key(l: View) = l.javaClass.getDeclaredField("key").apply { isAccessible = true }.get(l)

    /** Counts what is drawn instead of drawing it. */
    private class Tally(w: Int, h: Int) : Canvas(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)) {
        var shapes = 0
        override fun drawRoundRect(rect: RectF, rx: Float, ry: Float, paint: Paint) { shapes++ }
        override fun drawRoundRect(left: Float, top: Float, right: Float, bottom: Float, rx: Float, ry: Float, paint: Paint) { shapes++ }
        override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) { shapes++ }
        override fun drawPath(path: Path, paint: Paint) { shapes++ }
        override fun drawCircle(cx: Float, cy: Float, radius: Float, paint: Paint) { shapes++ }
        override fun drawText(text: String, x: Float, y: Float, paint: Paint) { shapes++ }
        override fun drawText(text: CharSequence, start: Int, end: Int, x: Float, y: Float, paint: Paint) { shapes++ }
    }

    /** What one tap costs to draw, from the finger landing to the last of the ink: one key, frame by frame, where it used to be the board. */
    @Test fun aTapDrawsOneKeyNotTheBoard() {
        fun cost(layered: Boolean): Pair<Int, Int> {
            val kb = board()
            val host: android.view.ViewGroup = if (layered) FrameLayout(act) else LinearLayout(act)
            host.addView(kb, android.view.ViewGroup.LayoutParams(-1, -2)); act.setContentView(host)
            idle(400); lay(host); picture(host)
            val r = kb.keyRect { it.main?.text == "g" }!!
            var shapes = 0; var frames = 0
            fun frame() {
                val dirty = (0 until host.childCount).map { host.getChildAt(it) }.filter { it.isDirty }
                if (dirty.isEmpty()) return
                frames++
                for (v in dirty) shapes += Tally(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1)).also { v.draw(it) }.shapes
                picture(host)
            }
            touch(kb, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY())
            repeat(40) { if (it == 5) touch(kb, MotionEvent.ACTION_UP, r.centerX(), r.centerY()); frame(); idle(16) }
            return shapes to frames
        }
        val (one, n) = cost(true); val (all, m) = cost(false)
        println("one tap draws $one shapes in $n frames; the board for every frame would be $all in $m")
        assertTrue("$one of $all", one * 12 < all)
        assertTrue("it ends", n in 5..36)
    }

    /** Two thumbs: the next key goes down while the first is still coming up, and a fourth takes the oldest layer. */
    @Test fun overlappingThumbs() {
        val host = FrameLayout(act); val kb = board()
        host.addView(kb, FrameLayout.LayoutParams(-1, -2)); act.setContentView(host)
        idle(400); lay(host); picture(host)
        for (c in "nihao") {
            val r = kb.keyRect { it.main?.text == c.toString() }!!
            touch(kb, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY()); idle(12); picture(host)
            touch(kb, MotionEvent.ACTION_UP, r.centerX(), r.centerY()); idle(12); picture(host)
            assertTrue(!kb.isDirty)
        }
        assertEquals("nihao".map { it.toString() }, events)
        repeat(12) { idle(40); picture(host) }
        assertTrue(layers(kb).all { key(it) == null })
        // new keys, or the board gone: nothing keeps floating
        val r = kb.keyRect { it.main?.text == "g" }!!
        touch(kb, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY())
        kb.setRows(LayoutRepo(act).keyboard("en").rows)
        assertTrue(layers(kb).all { key(it) == null })
        touch(kb, MotionEvent.ACTION_CANCEL, r.centerX(), r.centerY())
        host.removeView(kb)
        idle(200)
    }

    /** The bubble over a key: on its own small view, whole at the edges, and the tall layer above the app is not painted for it. */
    @Test fun theBubbleIsItsOwn() {
        val root = FrameLayout(act); val kb = board()
        val overlay = PopupOverlay(act, prefs); kb.overlay = overlay
        root.addView(FrameLayout(act).apply { addView(kb, FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM)) }, FrameLayout.LayoutParams(-1, 1400))
        root.addView(overlay, FrameLayout.LayoutParams(-1, 1400)); act.setContentView(root)
        idle(400); lay(root); picture(root)
        val bubble = root.getChildAt(2)
        assertTrue("small", bubble.width < root.width / 2 && bubble.height < root.height / 3)
        for (name in listOf("q", "p", "g")) {
            val r = kb.keyRect { it.main?.text == name }!!
            touch(kb, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY())
            assertTrue("$name: only the bubble's own view is painted", bubble.isDirty && !overlay.isDirty && !kb.isDirty)
            idle(60)
            save(picture(root), "bubble_$name")
            touch(kb, MotionEvent.ACTION_UP, r.centerX(), r.centerY())
            repeat(8) { idle(30); picture(root) }
            assertTrue(!overlay.isDirty)
        }
    }

    /** 回车 says what it does, to the eye and to a screen reader; ' says 分词 while there are syllables to part. */
    @Test fun keysSayWhatTheyDo() {
        val column = LinearLayout(act); val kb = board(); column.addView(kb, LinearLayout.LayoutParams(-1, -2)); act.setContentView(column)
        idle(300); lay(column)
        val reader = kb.accessibilityNodeProvider!!
        fun said(pred: (Key) -> Boolean) = reader.createAccessibilityNodeInfo(kb.placed.indexOfFirst { pred(it.first) })!!.contentDescription.toString()
        val seen = HashSet<Int>()
        val r = kb.keyRect { it.fn == Fn.ENTER }!!
        for (a in EnterAction.entries) {
            action = a; kb.invalidate()
            assertEquals(a.said, said { it.fn == Fn.ENTER })
            val b = picture(kb); var h = 0
            for (y in r.top.toInt() until r.bottom.toInt() step 2) for (x in r.left.toInt() until r.right.toInt() step 2) h = h * 31 + b.getPixel(x, y)
            assertTrue("$a has a picture of its own", seen.add(h))
            save(b, "enter_${a.name.lowercase()}")
        }
        assertEquals("'", said { it.main?.text == "'" })
        word = "分词"
        assertEquals("分词", said { it.main?.text == "'" })
        action = EnterAction.SEND; kb.invalidate(); save(picture(kb), "keys_composing")
    }
}
