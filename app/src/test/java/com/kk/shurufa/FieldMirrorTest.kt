package com.kk.shurufa

import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.Selection
import android.text.SpannableStringBuilder
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.KkImeService
import com.kk.shurufa.keyboard.Fn
import com.kk.shurufa.keyboard.Key
import com.kk.shurufa.keyboard.Output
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
import java.io.File
import java.time.Duration

/** A field as an app has it: each change is reported afterwards, on the app's own time, old and new. */
internal open class AppField(view: View, private val ime: KkImeService) : BaseInputConnection(view, true) {
    val text: Editable = SpannableStringBuilder().also { Selection.setSelection(it, 0) }
    var reads = 0
    private var reported = 0 to 0
    private val app = Handler(Looper.getMainLooper())

    override fun getEditable(): Editable = text
    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? { reads++; return super.getTextBeforeCursor(n, flags) }
    override fun getTextAfterCursor(n: Int, flags: Int): CharSequence? { reads++; return super.getTextAfterCursor(n, flags) }
    override fun getSelectedText(flags: Int): CharSequence? { reads++; return super.getSelectedText(flags) }

    override fun commitText(t: CharSequence?, p: Int) = super.commitText(t, p).also { report() }
    override fun deleteSurroundingText(b: Int, a: Int) = super.deleteSurroundingText(b, a).also { report() }
    override fun deleteSurroundingTextInCodePoints(b: Int, a: Int) = super.deleteSurroundingTextInCodePoints(b, a).also { report() }
    override fun setSelection(s: Int, e: Int) = super.setSelection(s, e).also { report() }
    override fun setComposingText(t: CharSequence?, p: Int) = super.setComposingText(t, p).also { report() }
    override fun finishComposingText() = super.finishComposingText().also { report() }

    /** The user taps in the field: the caret moves, and the app says so. */
    fun tap(at: Int) { Selection.setSelection(text, at); report() }
    /** The user drags out a selection. */
    fun select(from: Int, to: Int) { Selection.setSelection(text, from, to); report() }

    /** Like an app: a report when the selection moved (nothing when an edit changed nothing). */
    private fun report() {
        val now = Selection.getSelectionStart(text) to Selection.getSelectionEnd(text)
        if (now == reported) return
        val old = reported
        reported = now
        // and where its composing text is (内嵌拼音), as TextView says it
        val cs = BaseInputConnection.getComposingSpanStart(text); val ce = BaseInputConnection.getComposingSpanEnd(text)
        app.post { ime.onUpdateSelection(old.first, old.second, now.first, now.second, cs, ce) }
    }
}

/**
 * 跟手: a read of the field waits for the app's main thread, which right after a key is busy
 * showing it. With an app that reports where its caret goes (as apps do, a moment after each
 * edit), typing and deleting read nothing: the keyboard adds its own edits to what it read, and
 * the reports confirm them. Whatever the keyboard did not do itself is still seen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FieldMirrorTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var ime: KkImeService
    private lateinit var field: AppField

    @Before fun start() {
        File(ctx.filesDir, "learned_en.tsv").delete()
        Prefs(ctx).apply { put(Prefs.ANIMATIONS, false); put(Prefs.LANGUAGES, "en") }
        ime = Robolectric.buildService(KkImeService::class.java).create().get()
        val view = ime.onCreateInputView()
        field = AppField(view, ime)
        android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
            .apply { isAccessible = true }.set(ime, field)
        val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; packageName = "test.app" }
        android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mInputEditorInfo")
            .apply { isAccessible = true }.set(ime, info)
        ime.onStartInputView(info, false)
        idle()
    }

    @After fun stop() {
        ime.onDestroy()
        Prefs(ctx).sp.edit().remove(Prefs.LANGUAGES).apply()
        File(ctx.filesDir, "learned_en.tsv").delete()
    }

    /** A pause between keys: the app's reports arrive. */
    private fun idle(ms: Long = 30) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) }

    private fun type(s: String) {
        for (ch in s) {
            if (ch == ' ') ime.onFunction(Key(fn = Fn.SPACE)) else { val k = Key(main = Output.of(ch.toString())); ime.onOutput(k, k.main!!) }
            idle()
        }
    }

    private fun back() { ime.onFunction(Key(fn = Fn.BACKSPACE)); idle() }

    @Test fun typingReadsTheFieldOnce() {
        type("he")
        val r0 = field.reads
        type("llo there. how are you? fine")
        // what the keyboard knew of the field was right: sentences start with a capital
        assertEquals("Hello there. How are you? Fine", field.text.toString())
        assertEquals("no read while typing on", 0, field.reads - r0)
    }

    @Test fun aHeldBackspaceReadsNothing() {
        type("one two three")
        val r0 = field.reads
        repeat(6) { ime.onBackspaceRepeat(); idle() }
        assertEquals("One two", field.text.toString())
        assertEquals(0, field.reads - r0)
        assertEquals("One two", ime.editor.textBefore(64))
    }

    @Test fun theTrackpadFollowsTheFinger() {
        type("ab cd")
        val r0 = field.reads
        // a quick drag: four steps left before the app reports any of them, none of them waiting on it
        ime.onCursorMove(-4, 0)
        idle()
        assertEquals(1, Selection.getSelectionStart(field.text))
        assertEquals(0, field.reads - r0)
        assertEquals("A", ime.editor.textBefore(64))
        // back right: what is stepped over is read, and carried along
        ime.onCursorMove(2, 0); idle()
        assertEquals(3, Selection.getSelectionStart(field.text))
        assertEquals("Ab ", ime.editor.textBefore(64))
        type("x")
        assertEquals("Ab xcd", field.text.toString())
    }

    @Test fun aTapInTheFieldIsSeen() {
        type("one two. ")
        val r0 = field.reads
        field.tap(3); idle()
        // the caret moved without the keyboard: the field is read again (once), and is what it is
        assertEquals("One", ime.editor.textBefore(64))
        assertEquals(1, field.reads - r0)
        type("x")
        // and the sentence it is now in decides the case: no capital in the middle of one
        assertEquals("Onex two. ", field.text.toString())
        assertEquals("Onex", ime.editor.textBefore(64))
    }

    @Test fun aFieldThatTurnsCharactersDownIsReadAgain() {
        // full at five characters: what is typed past that is dropped, and the app says nothing
        field.text.filters = arrayOf(InputFilter.LengthFilter(5))
        type("abcdefg")
        assertEquals("Abcde", field.text.toString())
        // the keyboard's own edits went unconfirmed: by the next key it looks again
        idle(700)
        ime.editor.nextKey()
        assertEquals("Abcde", ime.editor.textBefore(64))
    }

    @Test fun aBatchReportCannotCertifyTheTextOfAReplacement() {
        type("ghbdtn")
        val editor = ime.editor
        assertTrue(editor.replaceBefore(6, "Hello ", expected = "Ghbdtn"))
        assertEquals("Hello ", editor.textBefore(64))
        // Same cursor, different text. Do not retain a mid-batch read after the report.
        field.text.replace(0, 6, "@руддщ")
        idle()
        assertEquals("@руддщ", editor.textBefore(64))
    }

    @Test fun anEditTheKeyboardDoesNotWorkOutIsReadAgain() {
        type("ok")
        // a word put in place by an edit whose result the keyboard does not work out
        ime.editor.replaceBefore(2, "fine")
        idle()
        assertEquals("fine", field.text.toString())
        assertEquals("fine", ime.editor.textBefore(64))
    }
}

/** The same in 中文: pinyin goes to Rime (a stand-in here), words come out of it, and nothing waits on the app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ShadowRimeBridge::class], instrumentedPackages = ["com.kk.shurufa.rime"])
class ZhFieldMirrorTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var ime: KkImeService
    private lateinit var field: AppField

    @Before fun start() {
        Prefs(ctx).apply { put(Prefs.ANIMATIONS, false); put(Prefs.LANGUAGES, "zh,en") }
        FakeRime.ready()
        ime = Robolectric.buildService(KkImeService::class.java).create().get()
        val view = ime.onCreateInputView()
        field = AppField(view, ime)
        android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
            .apply { isAccessible = true }.set(ime, field)
        val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; packageName = "test.app" }
        android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mInputEditorInfo")
            .apply { isAccessible = true }.set(ime, info)
        ime.onStartInputView(info, false)
        idle()
        ime.onOption(Key(fn = Fn.LANGUAGE), Output("", "§lang:zh")); idle()
    }

    @After fun stop() {
        ime.onDestroy()
        Prefs(ctx).sp.edit().remove(Prefs.LANGUAGES).apply()
        FakeRime.reset()
    }

    private fun idle(ms: Long = 30) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) }

    private fun type(s: String) {
        for (ch in s) {
            if (ch == ' ') ime.onFunction(Key(fn = Fn.SPACE)) else { val k = Key(main = Output.of(ch.toString())); ime.onOutput(k, k.main!!) }
            idle()
        }
    }

    @Test fun pinyinAndItsWordsReadNothing() {
        // a new field is read once its app has said where the caret is
        type("nihao shijie ")
        val r0 = field.reads
        type("nihao shijie ")
        assertEquals("你好世界你好世界", field.text.toString())
        assertEquals("no read while typing on", 0, field.reads - r0)
        // 上文感知 got what was before the caret all the same
        assertEquals("你好世界你好", FakeRime.context)
    }
}
