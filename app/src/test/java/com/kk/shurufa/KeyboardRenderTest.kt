package com.kk.shurufa

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.Tool
import com.kk.shurufa.keyboard.BackspaceSwipe
import com.kk.shurufa.keyboard.CandidateBar
import com.kk.shurufa.keyboard.Fn
import com.kk.shurufa.keyboard.Key
import com.kk.shurufa.keyboard.KeyboardListener
import com.kk.shurufa.keyboard.KeyboardView
import com.kk.shurufa.keyboard.LayoutRepo
import com.kk.shurufa.keyboard.Output
import com.kk.shurufa.keyboard.Shift
import com.kk.shurufa.keyboard.PopupOverlay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import android.os.Looper
import java.io.File
import java.time.Duration

/** Renders the keyboard to PNGs (build/screens) and drives the gestures with synthetic touches. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyboardRenderTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var prefs: Prefs
    private lateinit var root: FrameLayout
    private lateinit var kb: KeyboardView
    private lateinit var bar: CandidateBar
    private lateinit var overlay: PopupOverlay
    private val events = mutableListOf<String>()
    private var shift = Shift.OFF
    private var spaceLabel = "中文"

    private val listener = object : KeyboardListener {
        override fun onOutput(key: Key, output: Output) { events += "out:${output.text}" }
        override fun onFunction(key: Key) { events += "fn:${key.fn?.id}" }
        override fun longOptions(key: Key): List<Output> =
            when {
                key.main?.text == "a" -> listOf(Output.of("～"), Output.of("A"), Output.of("a"), Output.of("á"))
                key.fn == Fn.LANGUAGE -> listOf(Output("中文", "§lang:zh"), Output("English", "§lang:en"))
                else -> emptyList()
            }
        override fun longOptionRows(key: Key): List<List<Output>> =
            if (key.main?.text == "l") listOf(listOf(Output.of("？"), Output.of("?"), Output.of("¿")), listOf(Output.of("L"), Output.of("l"), Output.of("ł")))
            else listOf(longOptions(key))
        override fun onOption(key: Key, option: Output) { events += "opt:${option.text}" }
        override fun onCursorMove(dx: Int, dy: Int) { events += "cur:$dx,$dy" }
        override fun onCursorMode(active: Boolean) { events += "curmode:$active" }
        override fun onSwitchLanguage(direction: Int): String { events += "lang:$direction"; spaceLabel = "Русский"; return spaceLabel }
        override fun onBackspaceRepeat() { events += "bsrep" }
        override fun onBackspaceGesture(action: BackspaceSwipe) { events += "bs:${action.name.lowercase()}" }
        override fun onPress(key: Key) {}
        override fun shiftState() = shift
        override fun spaceLabel() = spaceLabel
        override fun kayOnSpace() = kay
    }
    private var kay = false

    @Before fun setUp() {
        prefs = Prefs(ctx)
        prefs.put(Prefs.ANIMATIONS, false)
        root = FrameLayout(ctx)
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        bar = CandidateBar(ctx, prefs)
        overlay = PopupOverlay(ctx, prefs)
        kb = KeyboardView(ctx, prefs).also { it.listener = listener; it.overlay = overlay }
        col.addView(bar); col.addView(kb)
        root.addView(col); root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    }

    private fun layoutRoot() {
        val w = ctx.resources.displayMetrics.widthPixels
        // the input method window offers the whole screen height as AT_MOST, like on the phone
        val screenH = ctx.resources.displayMetrics.heightPixels
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(screenH, View.MeasureSpec.AT_MOST))
        assertTrue("input view must not fill the screen: ${root.measuredHeight} of $screenH", root.measuredHeight < screenH / 2)
        assertEquals(root.measuredHeight, overlay.measuredHeight)
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    private fun shot(name: String) {
        val b = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(b))
        val dir = File("build/screens").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun keyCenter(pred: (Key) -> Boolean): Pair<Float, Float> {
        val r = kb.keyRect(pred)!!
        return r.centerX() to r.centerY()
    }

    private fun touch(action: Int, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        kb.dispatchTouchEvent(MotionEvent.obtain(t, t, action, x, y, 0))
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun heldLineEdgeFiresOnceBeforeReleaseAndDragAwayCancels() {
        val panel = com.kk.shurufa.keyboard.EditPanel(ctx, prefs)
        val d = ctx.resources.displayMetrics.density
        panel.layout(0, 0, (400 * d).toInt(), (250 * d).toInt())
        panel.onLineEdge = { events += "line=$it" }
        panel.onAction = { events += it.id }
        fun send(kind: Int, x: Float) {
            val t = android.os.SystemClock.uptimeMillis()
            panel.dispatchTouchEvent(MotionEvent.obtain(t, t, kind, x * d, 218 * d, 0))
        }
        send(MotionEvent.ACTION_DOWN, 50f)
        idle(800)
        assertEquals(listOf("line=false"), events)
        send(MotionEvent.ACTION_UP, 50f)
        send(MotionEvent.ACTION_DOWN, 250f)
        send(MotionEvent.ACTION_UP, 250f)
        send(MotionEvent.ACTION_DOWN, 250f)
        send(MotionEvent.ACTION_MOVE, 50f)
        idle(800)
        send(MotionEvent.ACTION_UP, 50f)
        assertEquals(listOf("line=false", "end"), events)
    }

    @Test fun flickShowsTheArmedAlternateEvenWithoutAPreviewAndCanRetreat() {
        prefs.put(Prefs.KEY_PREVIEW, false)
        kb.setRows(LayoutRepo(ctx).keyboard("zh").rows)
        bar.showCandidates("jin tian", listOf("今天", "今天下午", "津田"), listOf("", "习惯"))
        layoutRoot()
        val q = kb.keyRect { it.main?.text == "q" }!!
        val x = q.centerX()
        val y = q.centerY()
        val up = y - 30f * ctx.resources.displayMetrics.density
        val frame = Bitmap.createBitmap(kb.width, kb.height, Bitmap.Config.ARGB_8888)
        fun face(): Int {
            kb.draw(Canvas(frame))
            return frame.getPixel((q.left + q.width() * 0.18f).toInt(), y.toInt())
        }
        val rest = face()
        touch(MotionEvent.ACTION_DOWN, x, y)
        val pressed = face()
        assertTrue(rest != pressed)
        touch(MotionEvent.ACTION_MOVE, x, up)
        assertEquals(kb.theme.accent, face())
        shot("gesture_flick_no_popup")
        touch(MotionEvent.ACTION_MOVE, x, y)
        assertEquals(pressed, face())
        touch(MotionEvent.ACTION_UP, x, y)
        assertEquals(rest, face())
        assertEquals(listOf("out:q"), events)
    }

    @Test fun languageIndicatorsFollowThePreferenceAndCapsLockStaysVisible() {
        prefs.put(Prefs.HINT_MODE, "all")
        kb.setRows(LayoutRepo(ctx).keyboard("en").rows)
        spaceLabel = "English"
        layoutRoot()
        fun frame(): Bitmap = Bitmap.createBitmap(kb.width, kb.height, Bitmap.Config.ARGB_8888).also { kb.draw(Canvas(it)) }
        val withSwipe = frame()
        prefs.put(Prefs.SPACE_SWIPE, SpaceSwipe.NONE)
        assertTrue(!withSwipe.sameAs(frame()))
        prefs.put(Prefs.SPACE_SWIPE, SpaceSwipe.LANGUAGE)
        shift = Shift.LOCKED
        val locked = frame()
        val caps = kb.keyRect { it.fn == Fn.SHIFT }!!
        val x = (caps.left + caps.width() * 0.15f).toInt()
        val y = caps.centerY().toInt()
        assertTrue(withSwipe.getPixel(x, y) != locked.getPixel(x, y))
        shot("gesture_caps_locked")
        kay = true
        val (sx, sy) = keyCenter { it.fn == Fn.SPACE }
        val dx = ctx.resources.displayMetrics.density * 44f
        touch(MotionEvent.ACTION_DOWN, sx, sy)
        touch(MotionEvent.ACTION_MOVE, sx + dx, sy)
        shot("gesture_space_swipe")
        touch(MotionEvent.ACTION_CANCEL, sx + dx, sy)
        assertTrue(events.isEmpty())
    }

    @Test fun pinyinSplitGapPlacesTheCaretBetweenTheDrawnLetters() {
        kb.setRows(LayoutRepo(ctx).keyboard("zh").rows)
        val selected = mutableListOf<Int>()
        val preeditTaps = mutableListOf<Int>()
        bar.listener = object : CandidateBar.Listener {
            override fun onTool(tool: Tool) = Unit
            override fun onCandidate(index: Int) = Unit
            override fun onExpand() = Unit
            override fun onMathFormat(format: String) = Unit
            override fun onResultChip(text: String) = Unit
            override fun onEditCaret(pos: Int) { selected += pos }
            override fun onPreeditTap(index: Int) { preeditTaps += index }
        }
        bar.showEdit("dazi", 2, setOf(2), "打字")
        layoutRoot(); shot("pinyin_edit_gap")
        fun positions(name: String) = (CandidateBar::class.java.getDeclaredField(name)
            .apply { isAccessible = true }.get(bar) as List<*>).map { it as Float }
        val caret = positions("editPos")[2]
        val glyphs = positions("editGlyphX")
        val halfGap = 4.5f * ctx.resources.displayMetrics.density
        assertEquals(glyphs[2] - halfGap, caret, 0.1f)
        assertEquals(glyphs[3], positions("editPos")[3], 0.1f)
        fun tap(x: Float, y: Float) {
            val now = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(now, now, action, x, y, 0)
                try { bar.dispatchTouchEvent(event) } finally { event.recycle() }
            }
        }
        tap(caret, bar.height / 2f)
        assertEquals(listOf(2), selected)

        bar.showCandidates("da zi", listOf("打字"))
        layoutRoot(); shot("pinyin_edit_before_tap")
        val left = CandidateBar::class.java.getDeclaredField("preeditLeft")
            .apply { isAccessible = true }.getFloat(bar)
        val metrics = ctx.resources.displayMetrics
        val paint = android.graphics.Paint().apply {
            typeface = com.kk.shurufa.keyboard.Ui.regular
            textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, com.kk.shurufa.keyboard.Ui.SMALL, metrics)
        }
        tap(left + paint.getRunAdvance("da zi", 0, 5, 0, 5, false, 3), 9 * metrics.density)
        assertEquals(listOf(3), preeditTaps)
    }

    @Test fun namedEmojiHoldsReleaseOnTheKeyAndCancelFarOutside() {
        val data = com.kk.shurufa.ime.EmojiData(ctx).apply { load() }
        assertEquals("嘿嘿", data.displayName("😀"))
        val grid = com.kk.shurufa.keyboard.GridPanel(ctx, prefs).apply {
            columns = 4
            rowHeightDp = 44f
            overlay = this@KeyboardRenderTest.overlay
            holdCaption = { data.displayName("😀") }
            longOptionRows = { listOf(listOf(Output.of("😀"))) }
            setItems(listOf("😀", "😀", "😀", "😀"))
            onItem = { events += "base" }
            onLongOption = { _, o -> events += o.text }
        }
        root.removeAllViews()
        val d = ctx.resources.displayMetrics.density
        root.addView(grid, FrameLayout.LayoutParams(-1, (100 * d).toInt()).apply { topMargin = (90 * d).toInt() })
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        layoutRoot()
        fun event(action: Int, x: Float) {
            val t = SystemClock.uptimeMillis()
            val e = MotionEvent.obtain(t, t, action, x * d, 22f * d, 0)
            try { grid.dispatchTouchEvent(e) } finally { e.recycle() }
        }
        event(MotionEvent.ACTION_DOWN, 50f)
        idle(650)
        shot("emoji_named_hold")
        event(MotionEvent.ACTION_MOVE, 350f)
        event(MotionEvent.ACTION_UP, 350f)
        assertTrue(events.isEmpty() && !overlay.sticky)
        event(MotionEvent.ACTION_DOWN, 50f)
        idle(650)
        event(MotionEvent.ACTION_UP, 50f)
        assertEquals(listOf("base"), events)
        event(MotionEvent.ACTION_DOWN, 50f)
        event(MotionEvent.ACTION_UP, 350f)
        assertEquals(listOf("base"), events)
    }

    @Test fun functionMenuWaitsForAnExplicitChoice() {
        kb.setRows(LayoutRepo(ctx).keyboard("zh").rows)
        layoutRoot()
        val (x, y) = keyCenter { it.fn == Fn.LANGUAGE }
        fun openMenu() {
            touch(MotionEvent.ACTION_DOWN, x, y)
            idle(600)
            assertTrue("menu opens before lift", overlay.sticky)
            touch(MotionEvent.ACTION_UP, x, y)
            assertTrue(overlay.sticky)
            assertTrue(events.isEmpty())
        }
        openMenu()
        shot("menu_language_waiting")
        val now = SystemClock.uptimeMillis()
        val outside = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 0f, overlay.height - 1f, 0)
        try {
            assertTrue(root.dispatchTouchEvent(outside))
        } finally {
            outside.recycle()
        }
        assertTrue(events.isEmpty())
        assertTrue(!overlay.sticky)
        openMenu()
        val provider = overlay.accessibilityNodeProvider!!
        assertEquals("English", provider.createAccessibilityNodeInfo(1)!!.contentDescription.toString())
        assertTrue(provider.performAction(1, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(listOf("opt:§lang:en"), events)
        assertTrue(!overlay.sticky)
    }

    /**
     * 落点自适应: a tap just inside q, next to w, reads as q until the keyboard has seen that this
     * person's taps on w land on its left side; then the edge between them follows those taps.
     * A tap undone by backspace teaches nothing.
     */
    @Test fun widthAndHandKeepDifferentOffsets() {
        val store = prefs.state
        store.edit().remove(com.kk.shurufa.keyboard.TouchModel.KEY).commit()
        val model = com.kk.shurufa.keyboard.TouchModel(store)
        val r = android.graphics.RectF(0f, 0f, 40f, 50f)
        val out = FloatArray(2)
        model.board(400, 1f)
        repeat(90) { model.tapped("w", r, 12f, 25f, it.toLong()) }
        model.center("w", r, out)
        assertTrue(out[0] < r.centerX())
        model.center("q", r, out)
        assertTrue(out[0] < r.centerX())
        model.board(800, 1f)
        model.center("w", r, out)
        assertEquals(r.centerX(), out[0], .01f)
        model.board(400, 1f)
        r.offset(320f, 0f)
        model.center("w", r, out)
        assertEquals(r.centerX(), out[0], .01f)
    }

    @Test fun wrappedHandEstimateOnlyChangesTheCostOnTheSameSideAndWidth() {
        val model = com.kk.shurufa.keyboard.TouchModel(ctx.getSharedPreferences("ring", 0))
        val r = android.graphics.RectF(0f,0f,40f,52f)
        val q = android.graphics.RectF(45f,0f,85f,52f)
        model.board(400,1f)
        val initial = model.cost(r,q,39f,26f)
        repeat(70) {
            // Leftward bias: one in five crosses into the neighbouring key.
            model.tapped("w", r, if (it%5==0) 41f else 10f,26f,it.toLong())
        }
        assertTrue(model.cost(r,q,39f,26f) < initial)
        model.board(800,1f)
        assertEquals(initial, model.cost(r,q,39f,26f))
        model.board(400,1f)
        r.offset(260f,0f); q.offset(260f,0f)
        assertEquals(initial, model.cost(r,q,299f,26f))
    }

    @Test fun learnsWhereTapsLand() {
        kb.setRows(LayoutRepo(ctx).keyboard("zh").rows)
        layoutRoot()
        val q = android.graphics.RectF(kb.keyRect { it.main?.text == "q" }!!)
        val w = android.graphics.RectF(kb.keyRect { it.main?.text == "w" }!!)
        fun tap(x: Float, y: Float): String {
            events.clear()
            touch(MotionEvent.ACTION_DOWN, x, y); touch(MotionEvent.ACTION_UP, x, y)
            return events.firstOrNull { it.startsWith("out:") }?.removePrefix("out:") ?: events.joinToString()
        }
        val edgeX = q.right - q.width() * 0.05f
        val y = q.centerY()
        val model = com.kk.shurufa.keyboard.TouchModel(prefs.state)
        kb.touch = model
        assertEquals("before anything is learned, the key shapes decide", "q", tap(edgeX, y))
        val bs = kb.keyRect { it.fn == Fn.BACKSPACE }!!
        // mistakes: w tapped far right, each undone at once; they must not count
        repeat(30) { tap(w.right - 2f, y); tap(bs.centerX(), bs.centerY()) }
        assertEquals("q", tap(edgeX, y))
        // this person hits w on its left side, and keeps what they typed
        repeat(60) { tap(w.left + w.width() * 0.12f, y); tap(kb.keyRect { it.main?.text == "e" }!!.centerX(), y) }
        assertEquals("w", tap(edgeX, y))
        assertEquals("the middle of q stays q", "q", tap(q.centerX(), y))
        // what was learned is kept, and a new model reads it back
        model.save(); idle(50); Thread.sleep(100); idle(50)
        kb.touch = com.kk.shurufa.keyboard.TouchModel(prefs.state)
        assertEquals("w", tap(edgeX, y))
        // 清除 in the settings forgets it at once, also in the model in use
        prefs.state.edit().remove(com.kk.shurufa.keyboard.TouchModel.KEY).apply()
        assertEquals("q", tap(edgeX, y))
        kb.touch = null
    }

    /**
     * 小K on the space key, singing, its words in small grey type under the name. It lives on its
     * own small layer over the key: its frames repaint that layer, not the keyboard.
     */
    @Test fun sharkOnSpace() {
        kay = true
        val host = FrameLayout(ctx)
        val k2 = KeyboardView(ctx, prefs).also { it.listener = listener; it.setRows(LayoutRepo(ctx).keyboard("zh").rows) }
        host.addView(k2, FrameLayout.LayoutParams(-1, -2))
        val w = ctx.resources.displayMetrics.widthPixels
        fun lay() {
            host.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST))
            host.layout(0, 0, host.measuredWidth, host.measuredHeight)
        }
        lay()
        val now = com.kk.shurufa.keyboard.Motion.now()
        com.kk.shurufa.keyboard.SharkLife.key(now - 4000)
        com.kk.shurufa.keyboard.SharkLife.longAct(now, 0)
        val b = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
        host.draw(Canvas(b))
        idle(800)
        lay()
        assertEquals("the shark's layer joins the keyboard", 2, host.childCount)
        val layer = host.getChildAt(1)
        host.draw(Canvas(b))
        // a frame of the shark: the layer is dirty, the keyboard is not
        layer.invalidate()
        assertTrue(layer.isDirty)
        assertTrue("a shark frame must not repaint the keyboard", !k2.isDirty)
        host.draw(Canvas(b))
        val r = k2.keyRect { it.fn == Fn.SPACE }!!
        val top = (r.top - 20).toInt().coerceAtLeast(0)
        val crop = Bitmap.createBitmap(b, 0, top, b.width, minOf((r.height() + 40).toInt(), b.height - top))
        File(File("build/screens").apply { mkdirs() }, "shark_space.png").outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }

        // swiping the space key to change the language: 小K and a name are there in every frame
        prefs.put(Prefs.ANIMATIONS, true)
        fun sharkSeen(): Boolean {
            host.draw(Canvas(b))
            for (y in r.top.toInt() until r.bottom.toInt()) for (x in r.left.toInt() until r.right.toInt()) { val px = b.getPixel(x, y); if ((px and 0xFF) - ((px shr 16) and 0xFF) > 30) return true }  // its blue (faded or not)
            return false
        }
        val t0 = SystemClock.uptimeMillis()
        fun ev(a: Int, x: Float) { k2.dispatchTouchEvent(MotionEvent.obtain(t0, SystemClock.uptimeMillis(), a, x, r.centerY(), 0)) }
        ev(MotionEvent.ACTION_DOWN, r.centerX()); idle(16); assertTrue("pressed", sharkSeen())
        for (i in 1..8) { ev(MotionEvent.ACTION_MOVE, r.centerX() + i * 25f); idle(16); assertTrue("swiping, step $i", sharkSeen()) }
        ev(MotionEvent.ACTION_UP, r.centerX() + 200f)
        for (i in 0 until 30) { idle(16); lay(); assertTrue("changing language, frame $i", sharkSeen()) }
        prefs.put(Prefs.ANIMATIONS, false)
        spaceLabel = "中文"
        kay = false
    }

    @Test fun renderAndGestures() {
        val repo = LayoutRepo(ctx)
        kb.setRows(repo.keyboard("zh").rows)
        layoutRoot()
        shot("zh")

        // tap q, flick q up
        val (qx, qy) = keyCenter { it.main?.text == "q" }
        touch(MotionEvent.ACTION_DOWN, qx, qy); touch(MotionEvent.ACTION_UP, qx, qy)
        touch(MotionEvent.ACTION_DOWN, qx, qy); touch(MotionEvent.ACTION_MOVE, qx, qy - 80); touch(MotionEvent.ACTION_UP, qx, qy - 80)
        // flick z up → （
        val (zx, zy) = keyCenter { it.main?.text == "z" }
        touch(MotionEvent.ACTION_DOWN, zx, zy); touch(MotionEvent.ACTION_MOVE, zx, zy - 80)
        shot("zh_flick")
        touch(MotionEvent.ACTION_UP, zx, zy - 80)

        // long-press a, drag one cell to the right, release
        val (ax, ay) = keyCenter { it.main?.text == "a" }
        touch(MotionEvent.ACTION_DOWN, ax, ay)
        idle(400)
        touch(MotionEvent.ACTION_MOVE, ax + 1, ay)
        shot("zh_longpress")
        touch(MotionEvent.ACTION_MOVE, ax + 120, ay - 140)
        touch(MotionEvent.ACTION_UP, ax + 120, ay - 140)

        // long-press and release without moving picks the first option (the up-flick)
        touch(MotionEvent.ACTION_DOWN, ax, ay)
        idle(400)
        touch(MotionEvent.ACTION_MOVE, ax + 6, ay - 4)
        touch(MotionEvent.ACTION_UP, ax + 6, ay - 4)

        // on the right half the options run leftwards: one cell left is the second symbol,
        // one row up is the letters
        val (lx, ly) = keyCenter { it.main?.text == "l" }
        touch(MotionEvent.ACTION_DOWN, lx, ly)
        idle(400)
        touch(MotionEvent.ACTION_MOVE, lx + 1, ly)
        shot("zh_longpress_right")
        val cell = maxOf(ctx.resources.displayMetrics.density * 40f, 0f)
        touch(MotionEvent.ACTION_MOVE, lx - cell * 1.1f, ly - 8)
        touch(MotionEvent.ACTION_UP, lx - cell * 1.1f, ly - 8)
        assertTrue(events.toString(), "opt:?" in events)

        // swipe space left → next language
        val (sx, sy) = keyCenter { it.fn == Fn.SPACE }
        touch(MotionEvent.ACTION_DOWN, sx, sy); touch(MotionEvent.ACTION_MOVE, sx - 60, sy); touch(MotionEvent.ACTION_MOVE, sx - 200, sy); touch(MotionEvent.ACTION_UP, sx - 200, sy)

        // long-press space, then drag to move the cursor
        touch(MotionEvent.ACTION_DOWN, sx, sy)
        idle(400)
        shot("zh_cursor_mode")
        touch(MotionEvent.ACTION_MOVE, sx + 100, sy)
        touch(MotionEvent.ACTION_UP, sx + 100, sy)

        // swipe up on backspace clears, swipe down undoes
        val (bx, by) = keyCenter { it.fn == Fn.BACKSPACE }
        touch(MotionEvent.ACTION_DOWN, bx, by); touch(MotionEvent.ACTION_MOVE, bx, by - 50); touch(MotionEvent.ACTION_MOVE, bx, by - 120)
        shot("zh_backspace_clear")
        touch(MotionEvent.ACTION_UP, bx, by - 120)
        touch(MotionEvent.ACTION_DOWN, bx, by); touch(MotionEvent.ACTION_MOVE, bx, by + 50); touch(MotionEvent.ACTION_MOVE, bx, by + 120); touch(MotionEvent.ACTION_UP, bx, by + 120)

        println(events.joinToString(" | "))
        assertEquals("out:q", events[0])
        assertEquals("out:1", events[1])
        assertEquals("out:（", events[2])
        assertTrue(events.any { it.startsWith("opt:") && it != "opt:～" })
        assertTrue("opt:～" in events)
        assertTrue("lang:1" in events)
        assertTrue("curmode:true" in events)
        assertTrue(events.any { it.startsWith("cur:") && it.split(":")[1].split(",")[0].toInt() > 0 })
        assertTrue("bs:clear" in events)
        assertTrue("bs:undo" in events)

        bar.showCandidates("ni hap", listOf("你好", "你受", "你搞", "拟好", "龘", "👋", "泥"), listOf("p→o", "", "h→g", "p→o", "dá", "", ""))
        kb.setRows(repo.keyboard("zh").rows); layoutRoot(); shot("zh_notes")
        bar.showEdit("nihapma", 4, setOf(2, 5)); layoutRoot(); shot("zh_pinyin_edit")
        bar.showCandidates("ni hap", listOf("你好", "你受", "你搞", "拟好", "龘", "👋", "泥"), listOf("p→o", "", "h→g", "p→o", "dá", "", ""))
        kb.setRows(repo.keyboard("ru").rows); layoutRoot(); shot("ru")
        bar.showToolbar()
        kb.setRows(repo.keyboard("en").rows); layoutRoot(); shot("en")
        val m = repo.math()
        bar.showMath("uni", simple = false)
        bar.showPredictions(listOf("人民", "经济", "政府", "市场", "企业", "特色"))
        kb.setRows(repo.keyboard("zh").rows, math = false); layoutRoot(); shot("zh_predictions")
        bar.showClip("https://github.com/kaichengkou/KK_ShuRuFa", "链接")
        layoutRoot(); shot("zh_clip_chip")
        bar.showClip("来自剪贴板的长文🙂".repeat(15_000), "")
        layoutRoot(); shot("zh_clip_long")
        assertTrue(spoken(bar).first().length < 110)
    }

    /**
     * 读屏: through the same provider TalkBack uses, every key has a name (the function keys in
     * Chinese, shift with its state, space with its language), and a double tap types the key
     * as a finger would.
     */
    @Test fun screenReaderHearsAndTypesTheKeys() {
        val repo = LayoutRepo(ctx)
        kb.setRows(repo.keyboard("zh").rows)
        layoutRoot()
        val reader = kb.accessibilityNodeProvider!!
        fun id(pred: (Key) -> Boolean) = kb.placed.indexOfFirst { pred(it.first) }.also { assertTrue(it >= 0) }
        fun said(pred: (Key) -> Boolean) = reader.createAccessibilityNodeInfo(id(pred))!!.contentDescription.toString()

        assertTrue(kb.placed.indices.all { reader.createAccessibilityNodeInfo(it)!!.contentDescription.isNotBlank() })
        assertEquals("q", said { it.main?.text == "q" })
        assertEquals("删除", said { it.fn == Fn.BACKSPACE })
        assertEquals("回车", said { it.fn == Fn.ENTER })
        assertEquals("空格，中文", said { it.fn == Fn.SPACE })

        events.clear()
        assertTrue(reader.performAction(id { it.main?.text == "q" }, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertTrue(reader.performAction(id { it.fn == Fn.ENTER }, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(listOf("out:q", "fn:enter"), events)

        kb.setRows(repo.keyboard("en").rows)
        layoutRoot()
        assertEquals("大写", said { it.fn == Fn.SHIFT })
        shift = Shift.LOCKED
        assertEquals("大写锁定", said { it.fn == Fn.SHIFT })
        assertEquals("Q", said { it.main?.text == "q" })
    }

    /** What a screen reader finds on [v], in order. */
    private fun spoken(v: View): List<String> {
        val reader = v.accessibilityNodeProvider!!
        return generateSequence(0) { it + 1 }
            .map { reader.createAccessibilityNodeInfo(it)?.contentDescription?.toString().orEmpty() }
            .takeWhile { it.isNotEmpty() }.toList()
    }

    /** 读屏 on the panels: a switch says whether it is on, a clip says what kind it is. */
    @Test fun screenReaderReadsTilesAndClips() {
        val quick = com.kk.shurufa.keyboard.QuickPanel(ctx, prefs)
        val tapped = mutableListOf<String>()
        quick.onTile = { tapped += it }
        quick.sections = listOf(com.kk.shurufa.keyboard.QuickPanel.Section(com.kk.shurufa.keyboard.QuickPanel.Kind.SWITCHES, "", listOf(
            com.kk.shurufa.keyboard.QuickPanel.Tile("incognito", "临时模式", on = false),
            com.kk.shurufa.keyboard.QuickPanel.Tile("vibrate", "振动", on = true),
        )))
        panelShot("reader_quick", quick)
        assertEquals(listOf("临时模式，已关闭", "振动，已开启"), spoken(quick))
        assertTrue(quick.accessibilityNodeProvider!!.performAction(1, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(listOf("vibrate"), tapped)

        val strip = com.kk.shurufa.keyboard.ClipStrip(ctx, prefs)
        strip.onClear = {}
        strip.setCards(listOf(com.kk.shurufa.keyboard.ClipStrip.Card("482913", "验证码", starred = false), com.kk.shurufa.keyboard.ClipStrip.Card("好的，明天见", "", starred = true)), false)
        panelShot("reader_clips", strip, 160)
        assertEquals(listOf("清空最近", "验证码，482913", "好的，明天见，已收藏"), spoken(strip))
    }

    /** 读屏 on the bar: the pinyin is read, a candidate is picked by its name, the tools have Chinese names. */
    @Test fun screenReaderPicksCandidates() {
        bar.listener = object : CandidateBar.Listener {
            override fun onTool(tool: Tool) { events += "tool:${tool.id}" }
            override fun onCandidate(index: Int) { events += "cand:$index" }
            override fun onExpand() { events += "expand" }
            override fun onMathFormat(format: String) {}
            override fun onResultChip(text: String) {}
        }
        kb.setRows(LayoutRepo(ctx).keyboard("zh").rows)
        bar.showCandidates("ni hao", listOf("你好", "拟好", "你"))
        layoutRoot(); shot("reader_candidates")
        val reader = bar.accessibilityNodeProvider!!
        fun names() = spoken(bar)
        val seen = names()
        assertEquals(listOf("拼音 ni hao", "你好", "拟好", "你", "更多候选"), seen)
        events.clear()
        assertTrue(reader.performAction(seen.indexOf("拟好"), AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(listOf("cand:1"), events)

        bar.showToolbar(); layoutRoot(); shot("reader_toolbar")
        assertTrue("表情" in names() && "剪贴板" in names() && "快捷面板" in names())
    }

    private fun panelShot(name: String, v: View, heightDp: Int = 220, noBar: Boolean = false, setup: ((CandidateBar) -> Unit)? = null) {
        val w = ctx.resources.displayMetrics.widthPixels
        val h = (ctx.resources.displayMetrics.density * heightDp).toInt()
        val frame = FrameLayout(ctx)
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val b = CandidateBar(ctx, prefs)
        b.activeTool = Tool.of(name)?.takeIf { it == Tool.QUICK || it == Tool.CLIPBOARD || it == Tool.EMOJI }
        setup?.invoke(b)
        if (!noBar) col.addView(b)
        (v.parent as? android.view.ViewGroup)?.removeView(v)
        col.addView(v, LinearLayout.LayoutParams(-1, h))
        frame.addView(col)
        frame.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        frame.layout(0, 0, frame.measuredWidth, frame.measuredHeight)
        val bmp = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
        frame.draw(Canvas(bmp))
        File("build/screens").mkdirs()
        File("build/screens/$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Like panelShot, at the view's own height. */
    private fun panelShotWrap(name: String, v: View, noBar: Boolean = false, setup: ((CandidateBar) -> Unit)? = null) {
        val w = ctx.resources.displayMetrics.widthPixels
        (v.parent as? android.view.ViewGroup)?.removeView(v)
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        panelShot(name, v, (v.measuredHeight / ctx.resources.displayMetrics.density).toInt() + 1, noBar = noBar, setup = setup)
    }

    @Test fun renderPanels() {
        val repo = LayoutRepo(ctx)
        val fam = 220
        // 数字·标准: keys with the operator column over their spacers
        val opStrip = com.kk.shurufa.keyboard.GridPanel(ctx, prefs).apply {
            cellStyle = com.kk.shurufa.keyboard.GridPanel.CellStyle.SOFT; columns = 1; textSp = 20f; cellPadDp = 0f; cellGapDp = prefs.keyGapDp }
        val num = com.kk.shurufa.keyboard.NumPadView(ctx, KeyboardView(ctx, prefs).apply { listener = this@KeyboardRenderTest.listener; setRows(repo.keyboard("num").rows) }, opStrip)
        num.setItems(listOf("+", "−", "×", "÷", "=", "%", "(", ")", "/", ",", "±"))
        panelShot("num", num, fam) { it.showMath("uni", simple = true) }
        // 数字·学术
        val m = repo.math()
        val sci = com.kk.shurufa.keyboard.MathPanel(ctx, prefs) { KeyboardView(ctx, prefs).apply { listener = this@KeyboardRenderTest.listener } }
        for ((i, t) in m.tabs.withIndex()) {
            sci.show(m, t.id)
            panelShotWrap("sci_${i}_${t.id}", sci) { it.showMath(if (t.id == "lin") "tex" else "uni", simple = false) }
        }
        // symbols: no toolbar, so the panel takes its height
        val sym = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val symTop = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val rail = com.kk.shurufa.keyboard.GridPanel(ctx, prefs).apply { columns = 1; rowHeightDp = 36f; textSp = 13.5f; cellStyle = com.kk.shurufa.keyboard.GridPanel.CellStyle.RAIL; selectedIndex = 0 }
        val cells = com.kk.shurufa.keyboard.GridPanel(ctx, prefs).apply { cellStyle = com.kk.shurufa.keyboard.GridPanel.CellStyle.SOFT; columns = 6; rowHeightDp = 42f; textSp = 18.5f; emptyText = "用过的符号会出现在这里" }
        symTop.addView(rail, LinearLayout.LayoutParams((ctx.resources.displayMetrics.density * 60).toInt(), -1))
        symTop.addView(cells, LinearLayout.LayoutParams(0, -1, 1f))
        sym.addView(symTop, LinearLayout.LayoutParams(-1, 0, 1f))
        sym.addView(KeyboardView(ctx, prefs).apply { listener = this@KeyboardRenderTest.listener; setRows(listOf(com.kk.shurufa.keyboard.FamilyRows.symbols())) }, LinearLayout.LayoutParams(-1, -2))
        rail.setItems(listOf("最近") + repo.symbols().map { it.name })
        cells.setItems(emptyList())
        panelShot("symbols_recent_empty", sym, fam + 50, noBar = true)
        rail.selectedIndex = 2
        cells.setItems(repo.symbols()[1].items.map { it.label })
        panelShot("symbols", sym, fam + 50, noBar = true)
        // 文字编辑
        val edit = com.kk.shurufa.keyboard.EditPanel(ctx, prefs)
        panelShot("cursor", edit, 220) { it.activeTool = Tool.CURSOR }
        edit.selecting = true; edit.hasSelection = true
        panelShot("cursor_selecting", edit, 220) { it.activeTool = Tool.CURSOR }
        // quick panel
        val q = com.kk.shurufa.keyboard.QuickPanel(ctx, prefs)
        q.sections = listOf(
            com.kk.shurufa.keyboard.QuickPanel.Section(com.kk.shurufa.keyboard.QuickPanel.Kind.SWITCHES, "", listOf(
                com.kk.shurufa.keyboard.QuickPanel.Tile("incognito", "临时模式", on = false), com.kk.shurufa.keyboard.QuickPanel.Tile("predict", "联想", on = true),
                com.kk.shurufa.keyboard.QuickPanel.Tile("correct", "纠错", on = true), com.kk.shurufa.keyboard.QuickPanel.Tile("trad", "繁体", on = false),
                com.kk.shurufa.keyboard.QuickPanel.Tile("emoji", "候选表情", on = true), com.kk.shurufa.keyboard.QuickPanel.Tile("pinyin", "拼音模式", on = false),
                com.kk.shurufa.keyboard.QuickPanel.Tile("vibrate", "振动", on = true), com.kk.shurufa.keyboard.QuickPanel.Tile("sound", "按键音", on = false))),
            com.kk.shurufa.keyboard.QuickPanel.Section(com.kk.shurufa.keyboard.QuickPanel.Kind.ROW, "插入", listOf(com.kk.shurufa.keyboard.QuickPanel.Tile("date", "日期"), com.kk.shurufa.keyboard.QuickPanel.Tile("time", "时间"),
                com.kk.shurufa.keyboard.QuickPanel.Tile("week", "星期"), com.kk.shurufa.keyboard.QuickPanel.Tile("lunar", "农历"), com.kk.shurufa.keyboard.QuickPanel.Tile("calc", "计算 · 大写"))),
            com.kk.shurufa.keyboard.QuickPanel.Section(com.kk.shurufa.keyboard.QuickPanel.Kind.ROW, "工具", listOf(com.kk.shurufa.keyboard.QuickPanel.Tile("tool:translate", "翻译"), com.kk.shurufa.keyboard.QuickPanel.Tile("tool:cursor", "文字编辑"))),
            com.kk.shurufa.keyboard.QuickPanel.Section(com.kk.shurufa.keyboard.QuickPanel.Kind.FOOTER, "", listOf(com.kk.shurufa.keyboard.QuickPanel.Tile("theme", "主题 · 自动"), com.kk.shurufa.keyboard.QuickPanel.Tile("toolbar", "工具栏"),
                com.kk.shurufa.keyboard.QuickPanel.Tile("picker", "切换输入法"), com.kk.shurufa.keyboard.QuickPanel.Tile("settings", "设置"))),
        )
        panelShot("quick", q)
        // expanded candidates: 8 units, single characters take one, notes above
        val cand = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val grid = com.kk.shurufa.keyboard.GridPanel(ctx, prefs).apply { cellStyle = com.kk.shurufa.keyboard.GridPanel.CellStyle.FLAT; columns = 8; rowHeightDp = 50f; highlightFirst = true }
        cand.addView(grid, LinearLayout.LayoutParams(0, -1, 1f))
        cand.addView(KeyboardView(ctx, prefs).apply { heightScale = 0.9f; listener = this@KeyboardRenderTest.listener
            setRows(listOf(listOf(Key(fn = Fn.COLLAPSE, label = "收起")), listOf(Key(fn = Fn.BACKSPACE)), listOf(Key(fn = Fn.REINPUT, label = "重输")))) },
            LinearLayout.LayoutParams((ctx.resources.displayMetrics.density * 68).toInt(), -1))
        val words = listOf("你好", "拟好", "你好啊朋友", "你好吗", "👋", "你还", "你", "尼", "泥", "逆", "拟", "倪", "妮", "腻", "匿", "霓", "昵", "旎", "睨", "伲", "嶷", "猊")
        grid.notes = words.map { w -> when (w) { "拟好" -> "p→o"; "旎" -> "nǐ"; "睨" -> "nì"; "伲" -> "nǐ"; "嶷" -> "nì"; "猊" -> "ní"; else -> "" } }
        grid.setItems(words)
        panelShot("candidates", cand)
        // clipboard: recent strip above, favorites below
        val clip = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val handle = com.kk.shurufa.keyboard.SheetHandle(ctx, prefs)
        val strip = com.kk.shurufa.keyboard.ClipStrip(ctx, prefs)
        val favs = com.kk.shurufa.keyboard.GridPanel(ctx, prefs).apply { cellStyle = com.kk.shurufa.keyboard.GridPanel.CellStyle.CARD; columns = 2; rowHeightDp = 66f; textSp = 13.5f; header = "收藏 3" }
        clip.addView(handle, LinearLayout.LayoutParams(-1, -2))
        clip.addView(strip, LinearLayout.LayoutParams(-1, (ctx.resources.displayMetrics.density * 118).toInt()))
        clip.addView(favs, LinearLayout.LayoutParams(-1, 0, 1f))
        strip.setCards(listOf(
            com.kk.shurufa.keyboard.ClipStrip.Card("好的", "", false),
            com.kk.shurufa.keyboard.ClipStrip.Card("482913", "验证码", false),
            com.kk.shurufa.keyboard.ClipStrip.Card("明天下午三点在学校门口见，别忘了带材料。路上小心，到了给我发消息。", "", false),
            com.kk.shurufa.keyboard.ClipStrip.Card("莫斯科市特维尔大街 7 号", "", true),
            com.kk.shurufa.keyboard.ClipStrip.Card("https://github.com/kaichengkou/KK_ShuRuFa", "链接", false),
        ), keepPosition = false)
        favs.tags = listOf("", "邮箱", "")
        favs.setItems(listOf("莫斯科市特维尔大街 7 号", "someone@example.com", "Спасибо, увидимся завтра!"))
        panelShot("clipboard", clip, 240)
        // emoji
        val emo = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val erail = com.kk.shurufa.keyboard.GridPanel(ctx, prefs).apply { columns = 1; rowHeightDp = 36f; textSp = 13.5f; cellStyle = com.kk.shurufa.keyboard.GridPanel.CellStyle.RAIL; selectedIndex = 1 }
        val ecells = com.kk.shurufa.keyboard.GridPanel(ctx, prefs).apply { columns = 8; rowHeightDp = 40f; textSp = 22f; cellStyle = com.kk.shurufa.keyboard.GridPanel.CellStyle.PLAIN }
        emo.addView(erail, LinearLayout.LayoutParams((ctx.resources.displayMetrics.density * 64).toInt(), -1))
        emo.addView(ecells, LinearLayout.LayoutParams(0, -1, 1f))
        val groups = ctx.assets.open("data/emoji.txt").bufferedReader().readLines().map { it.substringBefore('\t') to it.substringAfter('\t').split(' ') }
        erail.railIcons = listOf("search")
        erail.setItems(listOf("查找", "最近") + groups.map { it.first } + "颜文字")
        erail.selectedIndex = 2
        ecells.setItems(groups[1].second)
        val vmap = com.kk.shurufa.ime.EmojiData(ctx).apply { load() }.variants
        ecells.marks = groups[1].second.indices.filter { vmap.containsKey(groups[1].second[it]) }.toSet()
        erail.selectedIndex = 3
        panelShot("emoji", emo)
        ecells.marks = emptySet()
        erail.selectedIndex = groups.size + 2
        ecells.columns = 3; ecells.textSp = 14f; ecells.rowHeightDp = 44f
        ecells.setItems(ctx.assets.open("data/kaomoji.txt").bufferedReader().readLines().filter { it.isNotBlank() })
        panelShot("emoji_kaomoji", emo)
        // 语音输入 (no bottom row)
        val vp = com.kk.shurufa.keyboard.VoicePanel(ctx, prefs).apply {
            look = com.kk.shurufa.keyboard.VoicePanel.Look.LISTENING; status = "正在听 · 轻点结束"; engineName = "本机离线"
            partial = "明天下午三点在学校门口"; mode = "转文字"; canUndo = true
        }
        vp.setLevel(0.6f); idle(200)
        panelShot("voice", vp) { it.activeTool = Tool.MIC }
        vp.translating = true; vp.mode = "译成English"; vp.partial = "明天下午三点在学校门口"; vp.engineName = "联网 · Gemini"
        panelShot("voice_translate", vp) { it.activeTool = Tool.MIC }
        // 长按选肤色: rows of the emoji's forms
        val d = com.kk.shurufa.ime.EmojiData(ctx).apply { load() }
        val opts = (listOf("👮") + d.variants["👮"]!!).chunked(6).map { r -> r.map { Output.of(it) } }
        val frame = FrameLayout(ctx)
        val ov = PopupOverlay(ctx, prefs)
        val g2 = com.kk.shurufa.keyboard.GridPanel(ctx, prefs).apply { columns = 7; rowHeightDp = 46f; textSp = 25f; cellStyle = com.kk.shurufa.keyboard.GridPanel.CellStyle.PLAIN }
        frame.addView(g2, FrameLayout.LayoutParams(-1, -1)); frame.addView(ov, FrameLayout.LayoutParams(-1, -1))
        val fw = ctx.resources.displayMetrics.widthPixels; val fh = (ctx.resources.displayMetrics.density * 300).toInt()
        frame.measure(View.MeasureSpec.makeMeasureSpec(fw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(fh, View.MeasureSpec.EXACTLY))
        frame.layout(0, 0, fw, fh)
        g2.setItems(d.groups[1].second.take(28))
        val dd = ctx.resources.displayMetrics.density
        ov.showOptionRows(android.graphics.RectF(fw * 0.3f, fh - 60 * dd, fw * 0.3f + 48 * dd, fh - 14 * dd), 46 * dd, opts, fw * 0.3f)
        idle(400)
        val bmp = Bitmap.createBitmap(fw, fh, Bitmap.Config.ARGB_8888); frame.draw(Canvas(bmp))
        File("build/screens/emoji_tones.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // 查找: the bar lists matches for the word before the cursor
        val found = com.kk.shurufa.ime.EmojiData(ctx).apply { load() }.search("开心").take(20)
        val kb2 = KeyboardView(ctx, prefs).apply { listener = this@KeyboardRenderTest.listener; setRows(LayoutRepo(ctx).keyboard("zh").rows) }
        panelShot("emoji_search", kb2, 200) { it.showPredictions(found, "查找「开心」· 点按发送"); it.activeTool = Tool.EMOJI }
    }
}
