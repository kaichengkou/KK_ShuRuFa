package com.kk.shurufa

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.KkImeService
import com.kk.shurufa.keyboard.Fn
import com.kk.shurufa.keyboard.Key
import com.kk.shurufa.keyboard.Output
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** 双击句号: 。。 → ……, .. → …; two slow taps stay two periods. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EllipsisTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun typing(lang: String, block: (KkImeService, (String) -> Unit) -> Unit): String {
        Prefs(ctx).apply { put(Prefs.ANIMATIONS, false); put(Prefs.LANGUAGES, lang) }
        val ime = Robolectric.buildService(KkImeService::class.java).create().get()
        val view = ime.onCreateInputView()
        val field = AppField(view, ime)
        android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mStartedInputConnection").apply { isAccessible = true }.set(ime, field)
        ime.onStartInputView(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; packageName = "test.app" }, false)
        block(ime) { s ->
            val k = Key(main = Output.of(s))
            ime.onOutput(k, k.main!!)
            shadowOf(Looper.getMainLooper()).idle()
        }
        shadowOf(Looper.getMainLooper()).idle()
        ime.onDestroy()
        Prefs(ctx).sp.edit().remove(Prefs.LANGUAGES).apply()
        return field.text.toString()
    }

    private fun pause(ms: Long) { SystemClock.sleep(ms); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) }

    @Test fun chinese() {
        assertEquals("好……", typing("zh") { _, tap -> tap("好"); tap("。"); tap("。") })
        assertEquals("好。。", typing("zh") { _, tap -> tap("好"); tap("。"); pause(500); tap("。") })
    }

    @Test fun doubleTapAfterNumberAndOrdinaryDecimals() {
        assertEquals("3……", typing("zh") { _, tap -> tap("3"); tap("。"); tap("。") })
        assertEquals("3.14", typing("zh") { _, tap -> tap("3"); tap("。"); tap("1"); tap("4") })
    }

    @Test fun russian() {
        assertEquals("Да…", typing("ru,zh") { _, tap -> tap("Да"); tap("."); tap(".") })
    }

    @Test fun movingTheCaretEndsBothTheDoubleTapAndItsUndo() {
        assertEquals("甲。。乙。", typing("zh") { ime, tap ->
            tap("甲。乙"); tap("。")
            ime.onCursorMove(-2, 0)
            tap("。")
        })
        // an ellipsis goes whole wherever it stands, not half of it
        assertEquals("甲乙……", typing("zh") { ime, tap ->
            tap("甲……乙"); tap("。"); tap("。")
            ime.onCursorMove(-3, 0)
            ime.onFunction(Key(fn = Fn.BACKSPACE))
        })
    }

    @Test fun ellipsesAndDashesAreDeletedAsOneMark() {
        for (mark in listOf("……", "——")) {
            assertEquals("甲", typing("zh") { ime, tap -> tap("甲"); tap(mark); pause(600); ime.onFunction(Key(fn = Fn.BACKSPACE)) })
            assertEquals("three characters are a pair and one", "甲" + mark[0], typing("zh") { ime, tap ->
                tap("甲" + mark[0] + mark); pause(600); ime.onFunction(Key(fn = Fn.BACKSPACE)) })
        }
        assertEquals("a single one is a character like any other", "Да", typing("ru,zh") { ime, tap -> tap("Да…"); pause(600); ime.onFunction(Key(fn = Fn.BACKSPACE)) })
    }

    @Test fun aPastedEllipsisDoesNotBelongToAnEarlierDoubleTap() {
        assertEquals("Да…Нет", typing("ru,zh") { ime, tap ->
            tap("Да"); tap("."); tap(".")
            ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("text", "Нет…"))
            ime.onFunction(Key(fn = Fn.PASTE))
            ime.onFunction(Key(fn = Fn.BACKSPACE))
        })
    }

    @Test fun aLateCandidateTapCannotInsertAtTheNewCaret() {
        assertEquals("甲乙", typing("zh") { ime, tap ->
            tap("甲乙")
            KkImeService::class.java.getDeclaredField("predictions").apply { isAccessible = true }
                .set(ime, listOf("旧联想"))
            ime.onFunction(Key(fn = Fn.LEFT))
            ime.onCandidate(-1)
        })
    }

    @Test fun backspaceRightAfterAnEllipsisDeletesIt() {
        for ((language, mark) in listOf("zh" to "。", "ru,zh" to ".")) {
            assertEquals("not back to two periods", "甲", typing(language) { ime, tap ->
                tap("甲"); tap(mark); tap(mark)
                ime.onFunction(Key(fn = Fn.BACKSPACE))
            })
        }
        // and a period tapped after that is a period
        assertEquals("甲。", typing("zh") { ime, tap ->
            tap("甲"); tap("。"); tap("。")
            ime.onFunction(Key(fn = Fn.BACKSPACE)); tap("。")
        })
    }

    @Test fun threePeriodsStayOneEllipsis() {
        // ... typed quickly is …, not ….
        assertEquals("Да…", typing("ru,zh") { _, tap -> tap("Да"); tap("."); tap("."); tap(".") })
        assertEquals("好……", typing("zh") { _, tap -> tap("好"); tap("。"); tap("。"); tap("。") })
        // a fourth, after a pause, is a period of its own
        assertEquals("Да….", typing("ru,zh") { _, tap -> tap("Да"); tap("."); tap("."); tap("."); pause(500); tap(".") })
    }
}
