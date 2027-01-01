package com.kk.shurufa

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.text.SpannableStringBuilder
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.KkImeService
import com.kk.shurufa.ime.Panel
import com.kk.shurufa.ime.VoiceFeature
import com.kk.shurufa.keyboard.Hits
import com.kk.shurufa.keyboard.Output
import com.kk.shurufa.keyboard.PopupOverlay
import com.kk.shurufa.keyboard.VoicePanel
import com.kk.shurufa.voice.Heard
import com.kk.shurufa.voice.Proofreader
import com.kk.shurufa.voice.VoiceMemory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/** Looking over what was dictated: the line under the microphone, changing a character, and taking sentences back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi", shadows = [ShadowRimeBridge::class], instrumentedPackages = ["com.kk.shurufa.rime"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DictationTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = Prefs(ctx)
    private val d get() = ctx.resources.displayMetrics.density
    private lateinit var ime: KkImeService
    private lateinit var view: View
    private lateinit var field: Field

    private class Field(view: View) : BaseInputConnection(view, true) {
        val text: Editable = SpannableStringBuilder().also { Selection.setSelection(it, 0) }
        override fun getEditable(): Editable = text
        override fun getExtractedText(request: ExtractedTextRequest?, flags: Int) = ExtractedText().apply {
            text = this@Field.text.toString(); partialStartOffset = -1
            selectionStart = Selection.getSelectionStart(this@Field.text); selectionEnd = Selection.getSelectionEnd(this@Field.text)
        }
    }

    private fun open(style: String = "modern", theme: String = "light", animations: Boolean = false, before: String = "") {
        prefs.apply {
            put(Prefs.ANIMATIONS, animations); put(Prefs.LANGUAGES, "zh,en"); put(Prefs.AUTO_CAP, false)
            put(Prefs.STYLE, style); put(Prefs.THEME, theme)
        }
        FakeRime.ready()
        ime = Robolectric.buildService(KkImeService::class.java).create().get()
        view = ime.onCreateInputView()
        // in a window, so that what floats over the panel is where the panel is
        Robolectric.buildActivity(android.app.Activity::class.java).setup().get().setContentView(view)
        field = Field(view)
        field.text.append(before); Selection.setSelection(field.text, before.length)
        android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
            .apply { isAccessible = true }.set(ime, field)
        ime.onStartInputView(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; packageName = "test.app"; initialSelStart = before.length; initialSelEnd = before.length }, false)
        idle(100)
        ime.onTool(Tool.MIC)
        // the table of homophones is read off the main thread
        val end = System.currentTimeMillis() + 5_000
        while (ime.soundsLike('间').isEmpty() && System.currentTimeMillis() < end) idle(20)
        picture()
    }

    @After fun close() {
        if (::ime.isInitialized) ime.onDestroy()
        prefs.sp.edit().clear().commit(); prefs.state.edit().clear().commit()
        File(ctx.filesDir, VoiceMemory.FILE).delete()
        FakeRime.reset()
    }

    private fun idle(ms: Long = 30) { Thread.sleep(5); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) }
    private fun <T> part(owner: Any, name: String): T {
        var c: Class<*>? = owner.javaClass
        while (c != null) {
            val f = c.declaredFields.firstOrNull { it.name == name }
            if (f != null) { f.isAccessible = true; @Suppress("UNCHECKED_CAST") return f.get(owner) as T }
            c = c.superclass
        }
        error(name)
    }
    private val feature get() = part<VoiceFeature>(ime, "voice")
    private val panel get() = part<VoicePanel>(feature, "view")
    private val reader get() = part<Proofreader>(feature, "proofreader")
    private val overlay get() = part<PopupOverlay>(ime, "overlay")
    private val memory get() = part<VoiceMemory>(ime, "voiceWords")
    private val text get() = field.text.toString()

    private fun heard(s: String, vararg others: Pair<Int, String>) =
        Heard(s, others.associate { (i, o) -> i to o.split(' ').map { Heard.Other(it[0], it.substring(1).toFloat()) } })
    private fun say(h: Heard) {
        VoiceFeature::class.java.getDeclaredMethod("onSentence", Heard::class.java).apply { isAccessible = true }.invoke(feature, h)
        idle(); picture()
    }

    private fun picture(): Bitmap {
        val m = ctx.resources.displayMetrics
        repeat(2) {
            view.measure(View.MeasureSpec.makeMeasureSpec(m.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(m.heightPixels, View.MeasureSpec.AT_MOST))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        }
        return Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    private fun shot(name: String) {
        val b = picture()
        val col = (view as ViewGroup).getChildAt(0)
        val top = (col.top - 60 * d).toInt().coerceAtLeast(0)
        File("build/screens").mkdirs()
        File("build/screens/dictation_$name.png").outputStream().use {
            Bitmap.createBitmap(b, 0, top, b.width, b.height - top).compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun touch(target: View, action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(now, now, action, x, y, 0)
        try { target.dispatchTouchEvent(e) } finally { e.recycle() }
    }
    private fun press(i: Int) {
        val r = panel.line.rect(i)
        touch(panel, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY())
        touch(panel, MotionEvent.ACTION_UP, r.centerX(), r.centerY())
        idle(); picture()
    }
    private fun cellOf(c: String): RectF {
        val rows = part<List<List<Output>>>(overlay, "rows"); val cells = part<List<List<RectF>>>(overlay, "cells")
        for (r in rows.indices) for (i in rows[r].indices) if (rows[r][i].text == c) return cells[r][i]
        error("$c is not among $offered")
    }
    /** The choices, the likeliest first: the row next to the character, outward from over it. */
    private val offered: List<String> get() {
        val rows = part<List<List<Output>>>(overlay, "rows"); val cells = part<List<List<RectF>>>(overlay, "cells")
        val x = panel.line.rect(panel.line.open.coerceAtLeast(0)).centerX()
        return rows.indices.flatMap { r -> rows[r].indices.sortedBy { val c = cells[r][it].centerX(); kotlin.math.abs(c - x) - if (c >= x) 1f else 0f }.map { rows[r][it].text } }
    }
    private fun choose(c: String) {
        val at = cellOf(c)
        touch(overlay, MotionEvent.ACTION_DOWN, at.centerX(), at.centerY()); touch(overlay, MotionEvent.ACTION_UP, at.centerX(), at.centerY())
        idle(); picture()
    }
    private fun tap(id: String) {
        val r = part<Hits>(panel, "hits").rect(id)!!
        touch(panel, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY()); touch(panel, MotionEvent.ACTION_UP, r.centerX(), r.centerY())
        idle(); picture()
    }

    @Test fun previewCannotOverwriteTheFinalOrSplitAnEnglishWord() {
        open(animations = true)
        panel.look = VoicePanel.Look.LISTENING
        panel.preview("今天准备出发")
        panel.partial = "今天出发。"
        idle(220)
        assertEquals("今天出发。", panel.partial)
        panel.partial = ""
        panel.preview("明天开 Zoom")
        assertEquals("明天开 Zoom", panel.partial)
        panel.preview("明天开 Zoom 会议")
        panel.partial = ""
        idle(220)
        assertEquals("", panel.partial)
        assertEquals("", text)
    }

    @Test fun aDoubtfulCharacterIsChangedWithTwoTaps() {
        open(before = "看，")
        say(heard("这辆清坦间真漂亮。", 2 to "轻-1.2 青-3", 4 to "歼-4 件-5"))
        assertEquals("看，这辆清坦间真漂亮。", text)
        assertEquals("这辆清坦间真漂亮。", panel.line.text)
        assertEquals(setOf(2), panel.line.marks)
        shot("line")
        press(2)
        assertTrue(overlay.sticky)
        assertEquals(listOf("轻", "青"), offered.take(2))
        assertTrue("common ones, none that nobody writes: $offered", offered.containsAll(listOf("情", "请", "倾")) && "圊" !in offered)
        assertTrue("two rows at most", part<List<List<Output>>>(overlay, "rows").size == 2)
        // the likeliest right over the character
        assertTrue(cellOf("轻").let { panel.line.rect(2).centerX() in it.left..it.right && it.bottom < overlay.height })
        assertFalse("清" in offered)
        shot("choices")
        choose("轻")
        assertEquals("看，这辆轻坦间真漂亮。", text)
        assertTrue(panel.line.marks.isEmpty())
        // any character can be changed, not only a marked one
        press(4)
        assertEquals("歼", offered.first())
        choose("歼")
        assertEquals("看，这辆轻坦歼真漂亮。", text)
        // two put right side by side are a word of the person's from now on, wherever it is said
        assertEquals(listOf("轻坦歼"), memory.words().map { it.text })
        assertEquals("一辆轻坦歼模型", reader.read(heard("一辆清坦间模型", 2 to "轻-1", 4 to "歼-2")).text)
        // what was heard first is on offer again
        press(2)
        assertEquals("清", offered.first())
        choose("清")
        assertEquals("看，这辆清坦歼真漂亮。", text)
    }

    @Test fun lookingWithoutChangingTakesTheMarkAway() {
        open()
        say(heard("清坦克", 0 to "轻-1"))
        press(0)
        touch(overlay, MotionEvent.ACTION_DOWN, 5f, 5f); touch(overlay, MotionEvent.ACTION_UP, 5f, 5f)
        idle(); picture()
        assertFalse(overlay.sticky); assertFalse(panel.choosing)
        assertTrue(panel.line.marks.isEmpty())
        assertEquals("清坦克", text)
        assertTrue(memory.words().isEmpty())
    }

    @Test fun sentencesAreTakenBackOneAfterAnother() {
        open(before = "一二三")
        Selection.setSelection(field.text, 1, 3); ime.onUpdateSelection(3, 3, 1, 3, -1, -1); idle()
        say(heard("你好。", 0 to "拟-1"))
        say(heard("今天天气不错。"))
        assertEquals("一你好。今天天气不错。", text)
        assertEquals("你好。今天天气不错。", panel.line.text)
        // the first sentence, behind the second
        press(0); choose("拟")
        assertEquals("一拟好。今天天气不错。", text)
        tap("undo")
        assertEquals("一拟好。", text)
        assertEquals("拟好。", panel.line.text)
        tap("undo")
        assertEquals("what was selected is there again", "一二三", text)
        assertFalse(panel.canUndo); assertFalse(panel.line.shown)
    }

    @Test fun theLineFollowsTheBackspaceAndLetsGoOfTextThatChanged() {
        open()
        say(heard("清坦克。", 0 to "轻-1"))
        tap("delete")
        assertEquals("清坦克", text); assertEquals("清坦克", panel.line.text)
        press(0); choose("轻")
        assertEquals("轻坦克", text)
        // the app put something else there: nothing is written over it
        field.text.replace(0, 3, "别的话"); ime.onUpdateSelection(3, 3, 3, 3, -1, -1); idle()
        press(1); choose(offered.first())
        assertEquals("别的话", text)
        assertFalse(panel.line.shown)
    }

    @Test fun theFingerSlidesToTheCharacterItMeans() {
        open()
        say(heard("今天天气不错", 4 to "布-1"))
        val a = panel.line.rect(0); val b = panel.line.rect(2)
        touch(panel, MotionEvent.ACTION_DOWN, a.centerX(), a.centerY())
        assertEquals(0, panel.line.held)
        touch(panel, MotionEvent.ACTION_MOVE, b.centerX(), b.centerY()); idle()
        assertEquals(2, panel.line.held)
        shot("sliding")
        // a marked character is caught from further away, but only by a tap
        touch(panel, MotionEvent.ACTION_MOVE, panel.line.rect(3).centerX(), b.centerY())
        assertEquals(3, panel.line.held)
        // off the line: never mind
        touch(panel, MotionEvent.ACTION_MOVE, b.centerX(), b.centerY() - 90 * d)
        touch(panel, MotionEvent.ACTION_UP, b.centerX(), b.centerY() - 90 * d); idle()
        assertFalse(overlay.sticky)
        val near = panel.line.rect(3)
        touch(panel, MotionEvent.ACTION_DOWN, near.centerX() + near.width() * .2f, near.centerY())
        assertEquals(4, panel.line.held)
        touch(panel, MotionEvent.ACTION_CANCEL, near.centerX(), near.centerY())
        assertEquals(-1, panel.line.held)
    }

    @Test fun aLongLineShowsWhatIsWorthALook() {
        open(animations = true)
        val long = "昨天晚上我跟爸爸妈妈一起去看了一场电影，散场以后已经很晚了，我们就在路边吃了一碗热腾腾的馄饨才回家。"
        say(heard(long, 6 to "跟-1"))
        shot("long_end")
        val before = panel.line.rect(6).left
        repeat(40) { idle(40); picture() }
        val r = panel.line.rect(6)
        assertTrue("in sight now: $r", r.left > 20 * d && r.right < view.width - 20 * d && r.left > before)
        shot("long")
        // the finger at the end of the line draws the rest in
        val y = r.centerY()
        touch(panel, MotionEvent.ACTION_DOWN, view.width / 2f, y); touch(panel, MotionEvent.ACTION_MOVE, view.width - 24 * d, y)
        repeat(90) { idle(16); picture() }
        assertTrue("the end came in", panel.line.rect(long.length - 1).right <= view.width - 19 * d)
        touch(panel, MotionEvent.ACTION_CANCEL, 0f, 0f)
    }

    @Test fun nothingIsLearnedInPrivateAndTranslationsAreLeftAlone() {
        prefs.state.edit().putBoolean(Prefs.INCOGNITO, true).commit()
        open()
        say(heard("清坦间", 0 to "轻-1", 2 to "歼-1"))
        press(0); choose("轻"); press(2); choose("歼")
        assertEquals("轻坦歼", text)
        assertTrue(memory.words().isEmpty())
        assertEquals("清坦间", reader.read(heard("清坦间", 0 to "轻-1", 2 to "歼-1")).text)
    }

    @Test fun goingBackByItselfWaitsForASecondLook() {
        prefs.put(Prefs.VOICE_RETURN, true)
        open()
        fun ended() = VoiceFeature::class.java.declaredMethods.first { it.name == "leaveSoon" }.apply { isAccessible = true }.invoke(feature)
        VoiceFeature::class.java.getDeclaredMethod("engine").apply { isAccessible = true }.invoke(feature)
        say(heard("清坦克", 0 to "轻-1")); ended()
        idle(1_500)
        assertEquals(Panel.VOICE, ime.panel)
        press(0); idle(5_000)
        assertEquals("not while a choice is open", Panel.VOICE, ime.panel)
        choose("轻"); idle(900)
        assertEquals(Panel.LETTERS, ime.panel)
    }

    @Test fun looks() {
        for ((style, theme) in listOf("modern" to "dark", "paper" to "light", "paper" to "dark")) {
            open(style, theme)
            say(heard("把字体换成霞鹜文楷试试看。", 5 to "狭-1.4 侠-3", 8 to "凯-2.5"))
            shot("line_${style}_$theme")
            press(5)
            shot("choices_${style}_$theme")
            touch(overlay, MotionEvent.ACTION_DOWN, 5f, 5f)
            if (theme != "dark" || style != "paper") ime.onDestroy()
        }
    }
}
