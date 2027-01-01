package com.kk.shurufa

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.keyboard.CandidateBar
import com.kk.shurufa.keyboard.KbTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.Assert.assertNull
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CandidateBarTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = Prefs(context)
    private lateinit var bar: CandidateBar
    private val picked = mutableListOf<Int>()
    private var expanded = 0
    private var revised = ""
    private var pageRequests = 0
    private val many = List(40) { "第${it}词" }

    @Before fun setup() {
        prefs.put(Prefs.ANIMATIONS, false)
        bar = CandidateBar(context, prefs)
        bar.listener = object : CandidateBar.Listener {
            override fun onCandidate(index: Int) { picked += index }
            override fun onExpand() { expanded++ }
            override fun canRevise(word: String) = word == "今天田气不错"
            override fun onRevise(word: String, from: Int, to: Int) { revised = word.substring(from, to + 1) }
            override fun onMoreCandidates() { pageRequests++ }
            override fun onTool(tool: Tool) = Unit
            override fun onMathFormat(format: String) = Unit
            override fun onResultChip(text: String) = Unit
        }
        bar.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY), 0)
        bar.layout(0, 0, bar.measuredWidth, bar.measuredHeight)
    }

    private fun draw(): Bitmap {
        val frame = Bitmap.createBitmap(bar.width, bar.height, Bitmap.Config.ARGB_8888)
        bar.draw(Canvas(frame))
        return frame
    }

    private fun touch(action: Int, x: Float, y: Float = 33f) {
        val t = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(t, t, action, x, y, 0)
        try { bar.dispatchTouchEvent(e) } finally { e.recycle() }
    }

    private fun tap(x: Float) {
        touch(MotionEvent.ACTION_DOWN, x)
        touch(MotionEvent.ACTION_UP, x)
    }

    private fun node(i: Int) = bar.accessibilityNodeProvider!!.createAccessibilityNodeInfo(i)!!
    private fun label(i: Int) = node(i).contentDescription.toString()

    @Test fun refreshAndPaginationPreserveTheVisibleWordAndItsIndex() {
        bar.showCandidates("di", many)
        draw()
        touch(MotionEvent.ACTION_DOWN, 250f)
        touch(MotionEvent.ACTION_MOVE, 65f)
        touch(MotionEvent.ACTION_CANCEL, 65f)
        draw()
        val visible = label(1)
        assertNotEquals(many.first(), visible)
        bar.showCandidates("di", many.toList(), List(many.size) { "" })
        draw()
        assertEquals(visible, label(1))
        bar.showCandidates("di", many + "新词")
        draw()
        assertEquals(visible, label(1))
        assertTrue(bar.accessibilityNodeProvider!!.performAction(1, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(listOf(many.indexOf(visible)), picked)
    }

    @Test fun typedAheadRetainsOnlyTheSameReading() {
        bar.showCandidates("ni", listOf("你","泥"), comments = listOf("ni3", "ni2"))
        draw()
        touch(MotionEvent.ACTION_DOWN, 24f)
        bar.showCandidates("ni h", listOf("你好","你"), comments = listOf("", "ni3"))
        draw()
        touch(MotionEvent.ACTION_UP, 24f)
        assertEquals(listOf(1), picked)
        val target = bar.target(1)!!
        assertNull(target.locate("ni ha", listOf("你"), emptyList(), listOf("ni2")))
        assertNull(target.locate("ni ha", listOf("你","你"), emptyList(), listOf("ni3","ni3")))
        assertNull(target.locate("li", listOf("你"), emptyList(), listOf("ni3")))
    }

    @Test fun reorderKeepsOnlyAnUnambiguousWord() {
        bar.showCandidates("ni", listOf("你", "泥"))
        draw()
        touch(MotionEvent.ACTION_DOWN, 24f)
        bar.showCandidates("ni", listOf("泥", "你"))
        draw()
        touch(MotionEvent.ACTION_UP, 24f)
        assertEquals(listOf(1), picked)
        touch(MotionEvent.ACTION_DOWN, 24f)
        bar.showCandidates("ni", listOf("你", "泥", "泥"))
        draw()
        touch(MotionEvent.ACTION_UP, 24f)
        assertEquals(listOf(1), picked)
    }

    @Test fun liftAcrossPartOfASentenceKeepsTheRest() {
        bar.showCandidates("jin tian tian qi bu cuo", listOf("今天田气不错"))
        draw()
        val x = center(1)
        touch(MotionEvent.ACTION_DOWN, x - 9f, 42f)
        touch(MotionEvent.ACTION_MOVE, x - 9f, 13f)
        touch(MotionEvent.ACTION_MOVE, x + 9f, 12f)
        draw()
        touch(MotionEvent.ACTION_UP, x + 9f, 12f)
        assertEquals("田气", revised)
        assertTrue(picked.isEmpty())
    }

    @Test fun asynchronousUpdatesInvalidatePressedAndUndrawnTargets() {
        bar.showCandidates("ni", listOf("你", "尼"))
        draw()
        touch(MotionEvent.ACTION_DOWN, 24f)
        bar.showCandidates("ni", listOf("你", "尼"), listOf("i→u"))
        draw()
        touch(MotionEvent.ACTION_UP, 24f)
        bar.showCandidates("ni hao", listOf("你好"))
        tap(24f) // Before the new layout, no hit may use the previous frame's geometry.
        assertTrue(picked.isEmpty())
        draw()
        tap(24f)
        assertEquals(listOf(0), picked)
    }

    private fun center(i: Int): Float {
        val rect = Rect()
        @Suppress("DEPRECATION")
        node(i).getBoundsInParent(rect)
        return rect.exactCenterX()
    }

    @Test fun lateAiInsertionPreservesTheWordUnderTheFingerUntilRelease() {
        val words = listOf("明天", "明添", "名田")
        bar.showCandidates("ming tian", words)
        draw()
        val x = center(2)
        touch(MotionEvent.ACTION_DOWN, x)
        bar.showCandidates("ming tian", listOf("明天", "明天见", "明添", "名田"), listOf("", "AI"))
        draw()
        assertEquals("明添", label(2))
        touch(MotionEvent.ACTION_UP, x)
        // The listener's model has already inserted the AI slot before the word.
        assertEquals(listOf(2), picked)
        draw()
        assertEquals("明天见，AI 候选", label(2))
        tap(center(2))
        assertEquals(listOf(2, 1), picked)
    }

    @Test fun cloudArrivingBetweenFramesUsesTheLastDrawnCellAndRespectsCancel() {
        val words = listOf("早", "晚上", "明天")
        val merged = listOf("早", "早上好", "起床了", "晚上", "明天")
        bar.showPredictions(words)
        draw()
        val x = center(1)
        bar.showPredictions(merged, marks = listOf("", "云", "云"))
        // The user can touch the old painted word before Android has drawn the new model.
        touch(MotionEvent.ACTION_DOWN, x)
        draw()
        assertEquals("晚上", label(1))
        touch(MotionEvent.ACTION_UP, x)
        assertEquals(listOf(-4), picked)
        draw()
        assertEquals("早上好，云联想", label(1))
        for (cancel in listOf(MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN)) {
            bar.showPredictions(words)
            draw()
            touch(MotionEvent.ACTION_DOWN, x)
            bar.showPredictions(merged, marks = listOf("", "云", "云"))
            touch(cancel, x)
            touch(MotionEvent.ACTION_UP, x)
            draw()
            assertEquals("早上好，云联想", label(1))
            assertEquals(listOf(-4), picked)
        }
    }

    @Test fun newLocalWordsAndFieldChangesStillInvalidateAnOnlineInsertion() {
        bar.showCandidates("ni", listOf("你", "尼"))
        draw()
        val x = center(2)
        touch(MotionEvent.ACTION_DOWN, x)
        bar.showCandidates("ni", listOf("你", "妮", "尼"), listOf("", "AI"))
        bar.showCandidates("ni", listOf("你", "妮", "泥"), listOf("", "AI"))
        draw()
        touch(MotionEvent.ACTION_UP, x)
        assertTrue(picked.isEmpty())
        bar.showCandidates("ni", listOf("你", "尼"))
        draw()
        touch(MotionEvent.ACTION_DOWN, x)
        bar.showCandidates("ni", listOf("你", "妮", "尼"), listOf("", "AI"))
        bar.showToolbar()
        bar.showCandidates("hao", listOf("好", "号"))
        draw()
        touch(MotionEvent.ACTION_UP, x)
        assertEquals("号", label(2))
        assertTrue(picked.isEmpty())
    }

    @Test fun lateAiWithAnotherPageKeepsTheScrollAnchor() {
        bar.showCandidates("di", many)
        draw()
        touch(MotionEvent.ACTION_DOWN, 254f)
        touch(MotionEvent.ACTION_MOVE, 56f)
        draw()
        val word = label(1)
        val x = center(1)
        assertNotEquals(many.first(), word)
        bar.showCandidates("di", many.take(1) + "第一段文字" + many.drop(1) + "新一页", listOf("", "AI"))
        draw()
        assertEquals(word, label(1))
        touch(MotionEvent.ACTION_CANCEL, 56f)
        draw()
        assertEquals(word, label(1))
        assertEquals(x, center(1), 1f)
        assertTrue(bar.accessibilityNodeProvider!!.performAction(1, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(listOf(many.indexOf(word) + 1), picked)
    }

    @Test fun exhaustedPageIsAskedForOnlyOnceAndOldRequestsAreCancelled() {
        fun refresh(pre: String) {
            bar.showCandidates(pre, listOf("你", "尼"))
            draw()
        }
        val main = shadowOf(Looper.getMainLooper())
        refresh("ni")
        main.idle()
        assertEquals(1, pageRequests)
        refresh("ni") // Rime had no more words to append.
        main.idle()
        assertEquals(1, pageRequests)
        refresh("ni h")
        refresh("ni ha")
        main.idle()
        assertEquals(2, pageRequests)
        refresh("ni hao")
        bar.showToolbar()
        main.idle()
        assertEquals(2, pageRequests)
    }

    @Test fun fixedControlsDoNotDragTheRowAndVerticalEscapeCancelsSelection() {
        bar.showCandidates("di", many)
        draw()
        touch(MotionEvent.ACTION_DOWN, 338f)
        touch(MotionEvent.ACTION_MOVE, 130f)
        touch(MotionEvent.ACTION_UP, 130f)
        draw()
        assertEquals(many.first(), label(1))
        touch(MotionEvent.ACTION_DOWN, 24f)
        touch(MotionEvent.ACTION_MOVE, 24f, 90f)
        touch(MotionEvent.ACTION_UP, 24f)
        assertTrue(picked.isEmpty())
        assertEquals(0, expanded)
        tap(338f)
        assertEquals(1, expanded)
    }

    @Test fun cancellationReleasesThePanelResizeHandle() {
        bar.expanded = true
        val phases = mutableListOf<Int>()
        bar.onVerticalDrag = { phase, _, _ -> phases += phase }
        bar.showCandidates("di", many)
        draw()
        touch(MotionEvent.ACTION_DOWN, 24f)
        touch(MotionEvent.ACTION_MOVE, 24f, 70f)
        touch(MotionEvent.ACTION_CANCEL, 24f, 70f)
        assertEquals(listOf(0, 1, 2), phases)
        assertTrue(picked.isEmpty())
    }

    @Test fun screenReaderClipsLongSuggestionsBeforeCloseAndAnnouncesTheirSource() {
        val long = "这里是一条很长的整句联想".repeat(4)
        bar.showPredictions(listOf(long, "被遮挡的词"), marks = listOf("云"))
        draw()
        assertEquals("$long，云联想", label(0))
        val rect = Rect()
        @Suppress("DEPRECATION")
        node(0).getBoundsInParent(rect)
        assertEquals(bar.width - 46, rect.right)
        assertEquals("关闭", label(1))
        touch(MotionEvent.ACTION_DOWN, 312f)
        touch(MotionEvent.ACTION_UP, 315f) // Crossing into the close button must not commit.
        assertTrue(picked.isEmpty())
        tap(312f)
        assertEquals(listOf(-1), picked)
    }

    @Test fun oneLongWordCanReachItsEndAndATapDuringSpringBackOnlyStopsIt() {
        val long = "一整句需要在候选条上左右滑动才能完全看清楚的话".repeat(2)
        bar.showPredictions(listOf(long), marks = listOf("AI"))
        draw()
        touch(MotionEvent.ACTION_DOWN, 290f)
        touch(MotionEvent.ACTION_MOVE, -1800f)
        touch(MotionEvent.ACTION_UP, -1800f)
        tap(150f) // stop the overscroll
        draw()
        assertTrue(picked.isEmpty())
        val rect = Rect()
        @Suppress("DEPRECATION")
        node(0).getBoundsInParent(rect)
        assertEquals(0, rect.left)
        assertEquals(bar.width - 46 - 4, rect.right)
        assertEquals("$long，AI 候选", label(0))
        tap(280f)
        assertEquals(listOf(-1), picked)
    }

    @Test fun keyboardLayoutAndAutoCorrectionActionsAreAnnouncedDistinctly() {
        bar.showPredictions(listOf("привет", "ghbdtn"), marks = listOf("换", "原"))
        draw()
        assertEquals("привет，切换英俄键位", label(0))
        assertEquals("ghbdtn，恢复原词", label(1))
        tap(24f)
        assertEquals(listOf(-1), picked)
    }

    @Test fun rankedAndMixedSourceLabelsHandleLongPhrasesAndDoNotChangeOutput() {
        val long = "我们明天晚上一起去吃饭吧".repeat(4)
        bar.showCandidates("wo men", listOf(long, "文"), listOf("整句"))
        draw()
        assertEquals("$long，整句候选", label(1))
        tap(24f)
        bar.showCandidates("ni", listOf("妮", "nice", "ни"), listOf("习惯", "英", "俄"))
        draw()
        assertEquals("妮，个人习惯", label(1))
        assertEquals("nice，英语候选", label(2))
        assertEquals("ни，俄语候选", label(3))
        assertTrue(bar.accessibilityNodeProvider!!.performAction(3, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(listOf(0, 2), picked)
    }

    @Test fun readingsAndCorrectionLabelsNeverPaintOverThePinyin() {
        prefs.put(Prefs.CAND_SCALE, 1.4f)
        val words = listOf("龘", "你好")
        fun pinyin() = Bitmap.createBitmap(draw(), 0, 0, bar.width, 18)
        bar.showCandidates("da ni hao", words)
        val original = pinyin()
        bar.showCandidates("da ni hao", words, listOf("dá", "i→u"))
        assertTrue(original.sameAs(pinyin()))
        assertEquals("龘，dá", label(1))
        assertEquals("你好，i改为u", label(2))
    }

    /** A light/dark contact sheet alongside the keyboard render tests in build/screens. */
    @Test
    @Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi")
    fun sourceLabelsAndLargeTextInBothThemes() {
        val w = context.resources.displayMetrics.widthPixels
        bar.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), 0)
        bar.layout(0, 0, w, bar.measuredHeight)
        val sheet = Bitmap.createBitmap(w, bar.height * 7, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        fun row(index: Int, expected: String, slot: Int) {
            canvas.drawBitmap(draw(), 0f, index * bar.height.toFloat(), null)
            assertEquals(expected, label(slot))
        }
        bar.showCandidates("ni hap", listOf("你好", "拟好", "你", "妮"), listOf("p→o"))
        row(0, "你好，p改为o", 1)
        bar.showPredictions(listOf("привет", "hello", "hey"), marks = listOf("换"))
        row(1, "привет，切换英俄键位", 0)
        bar.showCandidates("ni", listOf("你", "妮", "nice", "ни"), listOf("", "习惯", "英", "俄"))
        draw()
        touch(MotionEvent.ACTION_DOWN, 200f, 100f)
        row(2, "ни，俄语候选", 4)
        touch(MotionEvent.ACTION_CANCEL, 200f, 100f)
        prefs.put(Prefs.THEME, Brightness.DARK)
        bar.theme = KbTheme.resolve(context, prefs)
        prefs.put(Prefs.CAND_SCALE, 1.4f)
        bar.showCandidates("da", listOf("大", "达", "龘", "答", "打"), listOf("", "", "dá"))
        row(3, "龘，dá", 3)
        bar.showCandidates("jin tian", listOf("今天", "今天下午", "津田"), listOf("", "AI"))
        row(4, "今天下午，AI 候选", 2)
        val long = "明天上午十点我们在学校图书馆门口见"
        bar.showCandidates("ming tian shang wu shi dian wo men zai xue xiao tu shu guan men kou jian", listOf(long), listOf("整句"))
        row(5, "$long，整句候选", 1)
        prefs.put(Prefs.CAND_SCALE, 1f)
        bar.showCandidates("wo jue de", listOf("我觉得", "我觉的"), listOf("整句"))
        row(6, "我觉得，整句候选，第3字为得", 1)
        val dir = File("build/screens").apply { mkdirs() }
        File(dir, "candidate_bar.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
