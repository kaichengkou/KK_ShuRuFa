package com.kk.shurufa

import android.os.Looper
import android.text.InputType
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.KkImeService
import com.kk.shurufa.keyboard.Fn
import com.kk.shurufa.keyboard.Key
import com.kk.shurufa.keyboard.Output
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Pinyin belongs where it was begun. The caret put somewhere else while it is being typed (a tap in
 * the field) lets it go, as fcitx5 does; otherwise the word picked next lands away from the text it
 * was typed after. The keyboard's own edits, reported late, never count as the caret moving away.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ShadowRimeBridge::class], instrumentedPackages = ["com.kk.shurufa.rime"])
class PinyinPlaceTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var ime: KkImeService
    private lateinit var field: AppField

    private fun begin(inline: Boolean) {
        Prefs(ctx).apply { put(Prefs.ANIMATIONS, false); put(Prefs.LANGUAGES, "zh,en"); put(Prefs.ZH_PREEDIT_INLINE, inline) }
        FakeRime.ready()
        ime = Robolectric.buildService(KkImeService::class.java).create().get()
        field = AppField(ime.onCreateInputView(), ime)
        android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
            .apply { isAccessible = true }.set(ime, field)
        val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; packageName = "test.app" }
        android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mInputEditorInfo")
            .apply { isAccessible = true }.set(ime, info)
        ime.onStartInputView(info, false)
        idle()
        ime.onOption(Key(fn = Fn.LANGUAGE), Output("", "§lang:zh")); idle()
    }

    @Before fun start() = begin(inline = false)

    @After fun stop() {
        ime.onDestroy()
        Prefs(ctx).sp.edit().remove(Prefs.LANGUAGES).remove(Prefs.ZH_PREEDIT_INLINE).apply()
        FakeRime.reset()
    }

    private fun idle(ms: Long = 30) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) }

    private fun key(ch: Char) {
        if (ch == ' ') ime.onFunction(Key(fn = Fn.SPACE)) else { val k = Key(main = Output.of(ch.toString())); ime.onOutput(k, k.main!!) }
    }

    private fun type(s: String) { for (ch in s) { key(ch); idle() } }

    @Test fun aTapElsewhereLetsThePinyinGo() {
        type("shijie ")
        assertEquals("世界", field.text.toString())
        type("ni")
        field.tap(0); idle()
        assertEquals("the pinyin is let go", "", FakeRime.input)
        // what is typed now starts afresh where the caret is
        type("hao ")
        assertEquals("好世界", field.text.toString())
    }

    @Test fun theKeyboardsOwnEditsReportedLateKeepThePinyin() {
        type("shijie")
        // the word goes in and the next pinyin is begun before the app has said where its caret went
        key(' '); key('n'); key('i'); idle()
        assertEquals("ni", FakeRime.input)
        type("hao ")
        assertEquals("世界你好", field.text.toString())
    }

    @Test fun aSelectionBeingMadeKeepsThePinyin() {
        type("shijie ni")
        field.select(0, 2); idle()
        assertEquals("ni", FakeRime.input)
    }

    @Test fun inlinePinyinTappedInsideStaysAndTappedAwayStaysAsTyped() {
        stop(); begin(inline = true)
        type("shijie ni")
        assertEquals("世界ni", field.text.toString())
        // inside the pinyin shown in the field: still the pinyin
        field.tap(3); idle()
        assertEquals("ni", FakeRime.input)
        // away from it: the letters stay as typed, no longer pinyin
        field.tap(0); idle()
        assertEquals("", FakeRime.input)
        assertEquals("世界ni", field.text.toString())
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(field.text))
    }

    @Test fun inlinePinyinBackspacedAwayLeavesNothing() {
        stop(); begin(inline = true)
        type("shijie n")
        assertEquals("世界n", field.text.toString())
        ime.onFunction(Key(fn = Fn.BACKSPACE)); idle()
        assertEquals("", FakeRime.input)
        assertEquals("世界", field.text.toString())
    }
}
