package com.kk.shurufa

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.os.PersistableBundle
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.ClipboardFeature
import com.kk.shurufa.ime.Fields
import com.kk.shurufa.ime.Guarded
import com.kk.shurufa.ime.KkImeService
import com.kk.shurufa.keyboard.EnterAction
import com.kk.shurufa.keyboard.Fn
import com.kk.shurufa.keyboard.Key
import com.kk.shurufa.keyboard.LongPress
import com.kk.shurufa.keyboard.Output
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * What a field says about itself, read as the open-source keyboards read it: a PIN is a password
 * (HeliBoard), a field that asks for ASCII gets Latin letters (AOSP, HeliBoard), a copy marked
 * sensitive is not kept on any Android version (fcitx5), and a long press waits as long as the
 * phone's accessibility setting asks (FlorisBoard).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ShadowRimeBridge::class], instrumentedPackages = ["com.kk.shurufa.rime"])
class FieldSenseTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var ime: KkImeService
    private lateinit var field: AppField

    private fun info(type: Int, options: Int = 0) = EditorInfo().apply { inputType = type; imeOptions = options; packageName = "test.app" }

    @Before fun start() {
        Prefs(ctx).apply { put(Prefs.ANIMATIONS, false); put(Prefs.LANGUAGES, "zh,en") }
        FakeRime.ready()
        ime = Robolectric.buildService(KkImeService::class.java).create().get()
        field = AppField(ime.onCreateInputView(), ime)
        android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
            .apply { isAccessible = true }.set(ime, field)
        open(info(InputType.TYPE_CLASS_TEXT))
        ime.onOption(Key(fn = Fn.LANGUAGE), Output("", "§lang:zh")); idle()
    }

    @After fun stop() {
        ime.onDestroy()
        Prefs(ctx).sp.edit().remove(Prefs.LANGUAGES).apply()
        FakeRime.reset()
    }

    private fun idle(ms: Long = 30) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) }

    private fun open(info: EditorInfo) {
        android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mInputEditorInfo")
            .apply { isAccessible = true }.set(ime, info)
        ime.onStartInputView(info, false)
        idle()
    }

    @Test fun aPinIsAPassword() {
        val pin = info(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        assertEquals(Guarded.PASSWORD, Fields.kind(pin))
        assertNull("an ordinary number is not", Fields.kind(info(InputType.TYPE_CLASS_NUMBER)))
        open(pin)
        assertTrue("nothing typed in it is learned or recorded", ime.kayShy())
    }

    @Test fun verificationPromptsStayPrivateAcrossAllThreeLanguages() {
        for (hint in listOf("短信验证码", "One-time code", "Введите код подтверждения", "OTP")) {
            for (type in listOf(InputType.TYPE_CLASS_TEXT, InputType.TYPE_CLASS_NUMBER)) {
                val code = info(type).apply { hintText = hint }
                assertEquals(hint, Guarded.PASSWORD, Fields.kind(code))
                open(code)
                assertFalse(ime.editor.recording)
                assertTrue(ime.kayShy())
            }
        }
        assertNull(Fields.kind(info(InputType.TYPE_CLASS_TEXT).apply { hintText = "Enter source code" }))
    }

    @Test fun literalPeriodsInPasswordsAndAddresses() {
        for (variation in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)) {
            open(info(InputType.TYPE_CLASS_TEXT or variation))
            val key = Key(main = Output.of("."))
            repeat(2) { ime.onOutput(key, key.main!!) }
            assertTrue(field.text.toString().endsWith(".."))
        }
    }

    @Test fun aFieldThatAsksForAsciiGetsLatinLetters() {
        assertEquals("zh", ime.language)
        open(info(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_FORCE_ASCII))
        assertEquals("en", ime.language)
        // and the next ordinary field is in 中文 again: the switch was for that field only
        open(info(InputType.TYPE_CLASS_TEXT))
        assertEquals("zh", ime.language)
        assertFalse(Fields.asciiOnly(info(InputType.TYPE_CLASS_TEXT)))
    }

    @Test fun aCodeCanBePastedWithoutWritingItToClipboardHistory() {
        val clips = KkImeService::class.java.getDeclaredField("clipboard").apply { isAccessible = true }.get(ime) as ClipboardFeature
        val manager = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val prefs = Prefs(ctx)
        prefs.put(Prefs.CLIP_SUGGEST, true)
        manager.setPrimaryClip(ClipData.newPlainText("", "Код подтверждения: 821497."))
        idle()
        assertEquals("821497", clips.chip()?.text)
        assertFalse(clips.clips.entries().any { "821497" in it.text })
        val privateCopy = ClipData.newPlainText("", "private")
        privateCopy.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        manager.setPrimaryClip(privateCopy)
        idle()
        assertNull(clips.chip())
        prefs.put(Prefs.CLIP_PRIVATE_CODES, false)
        manager.setPrimaryClip(ClipData.newPlainText("", "572418"))
        idle()
        assertTrue(clips.clips.entries().any { it.text == "572418" })
    }

    @Test fun aSensitiveCopyIsNotKept() {
        val clip = KkImeService::class.java.getDeclaredField("clipboard").apply { isAccessible = true }.get(ime) as ClipboardFeature
        val manager = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        // set by password managers on every version; its constant only came with Android 13
        val secret = ClipData.newPlainText("", "hunter2-secret")
        secret.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        manager.setPrimaryClip(secret); idle()
        manager.setPrimaryClip(ClipData.newPlainText("", "明天见")); idle()
        val kept = clip.clips.entries().map { it.text }
        assertTrue(kept.toString(), "明天见" in kept)
        assertFalse(kept.toString(), "hunter2-secret" in kept)
        assertEquals(ClipDescription.MIMETYPE_TEXT_PLAIN, manager.primaryClip!!.description.getMimeType(0))
    }

    /** 回车 says and does what the field asks for. In a chat box where it starts a new line, holding it offers the app's 发送, and that one really sends. */
    @Test fun enterDoesWhatItSays() {
        val enter = Key(fn = Fn.ENTER)
        val sent = mutableListOf<Int>()
        val app = object : AppField(android.view.View(ctx), ime) {
            override fun performEditorAction(editorAction: Int): Boolean { sent += editorAction; return true }
        }
        android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mStartedInputConnection").apply { isAccessible = true }.set(ime, app)
        fun hold() = ime.longOptions(enter).map { it.label }

        open(info(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEARCH))
        assertEquals(EnterAction.SEARCH, ime.enterAction())
        assertEquals(listOf("换行", "搜索"), hold())
        ime.onFunction(enter); idle()
        assertEquals(listOf(EditorInfo.IME_ACTION_SEARCH), sent)

        open(info(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION))
        assertEquals("a tap is a new line here, and the key says so", EnterAction.NEWLINE, ime.enterAction())
        assertEquals(listOf("换行", "发送"), hold())
        ime.onFunction(enter); idle()
        assertEquals("nothing was sent by the tap", 1, sent.size)
        assertEquals("\n", app.text.toString())
        ime.onOption(enter, ime.longOptions(enter).last()); idle()
        assertEquals(EditorInfo.IME_ACTION_SEND, sent.last())
        assertEquals("and no line was added", "\n", app.text.toString())

        // the app's own word, and its own number for it
        open(info(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_DONE).apply { actionLabel = "登录"; actionId = 7 })
        assertEquals("登录", ime.keyWord(enter))
        ime.onFunction(enter); idle()
        assertEquals(7, sent.last())

        // nothing but a new line to offer: holding opens nothing
        open(info(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, EditorInfo.IME_ACTION_NONE))
        assertTrue(hold().isEmpty())
    }

    @Test fun aLongPressWaitsForHandsThatNeedTheTime() {
        // the phone's default (or shorter): the keyboard's own time
        assertEquals(300L, LongPress.delay(300, 400))
        assertEquals(300L, LongPress.delay(300, 500))
        // 无障碍 › 触摸和按住延迟 set to 中 or 长: never shorter than that
        assertEquals(1000L, LongPress.delay(300, 1000))
        assertEquals(1500L, LongPress.delay(420, 1500))
        // a keyboard time already longer stays
        assertEquals(700L, LongPress.delay(700, 600))
    }
}
