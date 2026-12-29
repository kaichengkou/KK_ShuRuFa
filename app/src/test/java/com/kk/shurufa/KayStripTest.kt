package com.kk.shurufa

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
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
import com.kk.shurufa.ime.AiFeature
import com.kk.shurufa.ime.Kay
import com.kk.shurufa.ime.KkImeService
import com.kk.shurufa.ime.TranslateFeature
import com.kk.shurufa.keyboard.Fn
import com.kk.shurufa.keyboard.Hits
import com.kk.shurufa.keyboard.KayStrip
import com.kk.shurufa.keyboard.Key
import com.kk.shurufa.keyboard.Spring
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
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/** 小K's strip: 改写, 翻译 and 聊天 in one frame, the text two of them share, and how a finger turns and pulls it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi",
    shadows = [ShadowRimeBridge::class, ShadowTranslateService::class, ShadowToolAi::class],
    instrumentedPackages = ["com.kk.shurufa.rime", "com.kk.shurufa.online", "com.kk.shurufa.ime"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KayStripTest {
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

    @Before fun open() { start() }

    private fun start(style: String = "modern", theme: String = "light") {
        ShadowTranslateService.calls.clear(); ShadowToolAi.calls.clear()
        prefs.apply {
            put(Prefs.ANIMATIONS, false); put(Prefs.LANGUAGES, "zh,en"); put(Prefs.AUTO_CAP, false)
            put(Prefs.STYLE, style); put(Prefs.THEME, theme)
            put(Prefs.AI_KEY, "local-test-fixture"); put(Prefs.KAY_REWRITE, "polish"); put(Prefs.KAY_CUSTOM_ACTIONS, "")
            put(Prefs.TRANSLATE_TARGET, "en")
            state.edit().putString(Prefs.KAY_GREETED, java.time.LocalDate.now().toString()).commit()
        }
        clipboard("")
        FakeRime.ready()
        ime = Robolectric.buildService(KkImeService::class.java).create().get()
        view = ime.onCreateInputView()
        field = Field(view)
        android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
            .apply { isAccessible = true }.set(ime, field)
        ime.onStartInputView(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; packageName = "test.app" }, false)
        idle(100)
    }

    @After fun close() {
        ime.onDestroy()
        prefs.sp.edit().clear().commit(); prefs.state.edit().clear().commit()
        FakeRime.reset()
    }

    private fun idle(ms: Long = 30) { Thread.sleep(10); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) }
    private fun clipboard(s: String) = (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("", s))
    private val tool get() = KkImeService::class.java.getDeclaredField("translate").apply { isAccessible = true }.get(ime) as TranslateFeature
    private val kay get() = AiFeature::class.java.getDeclaredField("kay").apply { isAccessible = true }.get(tool.ai) as Kay
    private val strip get() = tool.strip
    private val text get() = field.text.toString()
    private fun put(s: String) { ime.typeInQuery(s); ime.syncBar(); idle() }
    private fun enter() { ime.onFunction(Key(fn = Fn.ENTER)); idle() }
    private fun fieldHas(s: String) {
        field.text.clear(); field.text.append(s); Selection.setSelection(field.text, s.length)
        ime.onUpdateSelection(0, 0, s.length, s.length, -1, -1); idle()
    }
    private fun undo() {
        val bar = KkImeService::class.java.getDeclaredField("bar").apply { isAccessible = true }.get(ime)
        bar.javaClass.getDeclaredMethod("tap", String::class.java).apply { isAccessible = true }.invoke(bar, "toolUndo")
        idle()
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
        val top = col.top.coerceAtLeast(0)
        val out = Bitmap.createBitmap(b, 0, top, b.width, col.bottom - top)
        File("build/screens").mkdirs()
        File("build/screens/strip_$name.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        out.recycle(); b.recycle()
    }

    private fun hits() = KayStrip::class.java.getDeclaredField("hits").apply { isAccessible = true }.get(strip) as Hits
    private fun spring(name: String) = KayStrip::class.java.getDeclaredField(name).apply { isAccessible = true }.get(strip) as Spring
    private var clock = 1000L
    private fun touch(action: Int, x: Float, y: Float, after: Long = 16) {
        clock += after
        val e = MotionEvent.obtain(clock, clock, action, x, y, 0)
        try { strip.dispatchTouchEvent(e) } finally { e.recycle() }
    }
    private fun tap(id: String) {
        picture().recycle()
        val r = hits().rect(id) ?: error("no $id among ${hits().all().map { it.first }}")
        touch(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY()); touch(MotionEvent.ACTION_UP, r.centerX(), r.centerY()); idle()
    }

    // ---- one text, one frame ----

    @Test fun rewritingAndTranslatingShareTheTextAndChatNeverSeesIt() {
        ime.openStrip("translate")
        put("明天见")
        tool.switchTo("rewrite")
        assertEquals("明天见", ime.query.toString())
        put("吧")
        strip.onCaret?.invoke(1)
        tool.switchTo("chat")
        assertEquals("", ime.query.toString())
        put("在吗")
        tool.switchTo("translate")
        assertEquals("明天见吧", ime.query.toString())
        assertEquals(1, ime.queryCaret)
        tool.switchTo("chat")
        assertEquals("在吗", ime.query.toString())
        assertEquals("", text)
        // closed, nothing of it is left
        ime.closeSink(); ime.openStrip("rewrite")
        assertEquals("", ime.query.toString())
        tool.switchTo("chat")
        assertEquals("", ime.query.toString())
    }

    @Test fun aRunGoesOnWhileAnotherWayIsOpenAndItsAnswerIsThereAtOnce() {
        ime.openStrip("translate")
        put("你好，世界")
        idle(1500)
        val translation = ShadowTranslateService.calls.single()
        tool.switchTo("rewrite")
        idle(200)
        // the text is there already, so the rewrite does not wait for a pause in typing
        ShadowToolAi.calls.single().done(Result.success("你好，世界！"))
        translation.done(Result.success("Hello, world"))
        assertEquals("你好，世界！", strip.page.answer)
        tool.switchTo("translate")
        assertEquals("Hello, world", strip.page.answer)
        assertTrue(strip.page.main!!.ready)
        tool.switchTo("rewrite")
        assertEquals("你好，世界！", strip.page.answer)
        idle(2000)
        assertEquals(1, ShadowTranslateService.calls.size); assertEquals(1, ShadowToolAi.calls.size)
        // a changed text: the old answer stays to be read, but can not be used
        put("啊")
        assertTrue(strip.page.stale); assertEquals("", strip.page.answer); assertFalse(strip.page.main!!.ready)
    }

    /** ↵ is the button at the end of the line: it brings the text in, and puts the result back as soon as there is one. */
    @Test fun enterDoesWhatTheButtonSaysInEveryWay() {
        for ((mode, done) in listOf<Pair<String, (String) -> Unit>>(
            "rewrite" to { s -> ShadowToolAi.calls.last().done(Result.success(s)) },
            "translate" to { s -> ShadowTranslateService.calls.last().done(Result.success(s)) })) {
            fieldHas("明天下午三点见"); clipboard("明天下午三点见")
            ime.openStrip(mode)
            assertEquals(if (mode == "rewrite") "取全文" else "粘贴", strip.page.main!!.label)
            enter()
            assertEquals("明天下午三点见", ime.query.toString())
            enter()
            assertEquals(if (mode == "rewrite") "好了就替换" else "好了就插入", strip.page.main!!.label)
            assertEquals("明天下午三点见", text)
            done("好的结果")
            assertEquals(mode, if (mode == "rewrite") "好的结果" else "明天下午三点见好的结果", text)
            assertNull(ime.sink)
        }
    }

    @Test fun anotherVersionAndTheOneBefore() {
        ime.openStrip("rewrite")
        put("谢谢你的帮忙")
        enter()
        val first = ShadowToolAi.calls.single()
        // typing goes on: what ↵ asked for is off
        put("！")
        first.done(Result.success("旧的"))
        assertEquals("", strip.page.answer)
        idle(1500)
        ShadowToolAi.calls.last().done(Result.success("多谢帮忙！"))
        assertEquals(listOf("copy", "again"), strip.page.more.map { it.id })
        strip.onAct?.invoke("again")
        assertTrue("the version before stays in sight", strip.page.stale)
        assertEquals("多谢帮忙！", ShadowToolAi.calls.last().not)
        ShadowToolAi.calls.last().done(Result.success("真是太感谢你了！"))
        assertEquals("真是太感谢你了！", strip.page.answer)
        strip.onAct?.invoke("earlier")
        assertEquals("多谢帮忙！", strip.page.answer)
        val asked = ShadowToolAi.calls.size
        strip.onAct?.invoke("again")
        assertEquals("真是太感谢你了！", strip.page.answer)
        assertEquals("it was there already", asked, ShadowToolAi.calls.size)
        assertEquals("", text)
    }

    @Test fun takenBackTheStripOpensAgainWithItsTextAndAnswer() {
        fieldHas("我们明天去吧")
        ime.openStrip("rewrite")
        tap("act:bring"); idle(300)
        ShadowToolAi.calls.single().done(Result.success("我们明天出发吧"))
        assertEquals("替换原文", strip.page.main!!.label)
        tap("act:put")
        assertEquals("我们明天出发吧", text)
        assertNull(ime.sink)
        undo()
        assertEquals("我们明天去吧", text)
        assertEquals("rewrite", tool.mode)
        assertEquals("我们明天去吧", ime.query.toString())
        assertEquals("我们明天出发吧", strip.page.answer)
        assertEquals("替换原文", strip.page.main!!.label)
        // and it still knows what to replace
        tap("act:put")
        assertEquals("我们明天出发吧", text)
    }

    @Test fun swappingReadsTheTranslationBackAndTheSameLanguageGoesTheOtherWay() {
        ime.openStrip("translate")
        put("Good evening")
        idle(1500)
        // English into English is no translation: it goes into Chinese
        ShadowTranslateService.calls.single().run { assertEquals("zh", target); done(Result.success("晚上好")) }
        assertEquals("to:zh", strip.page.choices.single { it.on }.id)
        tap("pick:swap"); idle(200)
        assertEquals("晚上好", ime.query.toString())
        assertEquals("en", ShadowTranslateService.calls.last().target)
        // the source is picked from a list, over the page
        tap("pick:from")
        assertTrue(tool.back())
        assertEquals("晚上好", ime.query.toString())
    }

    @Test fun whatWentWrongIsSaidAndCanBeTriedAgain() {
        ime.openStrip("rewrite")
        put("你好")
        idle(1500)
        ShadowToolAi.calls.single().done(Result.failure(IllegalStateException("服务没有回应")))
        assertEquals("重试", strip.page.main!!.label)
        assertTrue(strip.page.note, strip.page.note.isNotEmpty() && !strip.page.waiting)
        tap("act:put")
        assertEquals(2, ShadowToolAi.calls.size)
    }

    /** 我来说: the line takes a new way of rewriting, the text waits; the way is kept, and its ✕ takes it away. */
    @Test fun aWayOfOnesOwn() {
        ime.openStrip("rewrite")
        put("把文件发我")
        tap("pick:say")
        assertEquals("", ime.query.toString())
        put("语气软一点")
        enter()
        assertEquals("把文件发我", ime.query.toString())
        assertEquals("ins:语气软一点", strip.page.choices.single { it.on }.id)
        idle(200)
        assertEquals("把文件发我", ShadowToolAi.calls.last().source)
        tap("del:ins:语气软一点")
        assertTrue(strip.page.choices.none { it.mine })
        assertEquals("act:polish", strip.page.choices.single { it.on }.id)
        // not taken, the text comes back as it was
        tap("pick:say"); put("不要这句")
        assertTrue(tool.back())
        assertEquals("把文件发我", ime.query.toString())
        assertTrue(prefs.kayCustomActions.isEmpty())
    }

    @Test fun clearingTheConversationAsksInItsOwnPlace() {
        kay.heard("早", "早呀。")
        ime.openStrip("chat")
        tap("pick:forget")
        assertEquals("再点一次清空", strip.page.choices.single { it.id == "forget" }.label)
        // anything else in between, and it was not meant
        put("在")
        tap("pick:line")
        assertEquals("清空", strip.page.choices.single { it.id == "forget" }.label)
        tap("pick:forget"); tap("pick:forget")
        assertTrue(kay.talk.isEmpty())
        assertEquals("what was being typed stays", "在", ime.query.toString())
    }

    // ---- the finger ----

    @Test fun pagesFollowTheFingerAndTheSwitchTurnsThem() {
        ime.openStrip("rewrite")
        put("把这份材料再看一遍")
        picture().recycle()
        val w = strip.width - 20 * d
        val x = 300 * d; val y = 110 * d
        val off = spring("off")
        touch(MotionEvent.ACTION_DOWN, x, y)
        touch(MotionEvent.ACTION_MOVE, x - 30 * d, y); touch(MotionEvent.ACTION_MOVE, x - 170 * d, y, 60)
        assertEquals("the page is where the finger is", -170 * d / w, off.value, 0.01f)
        assertEquals("rewrite", tool.mode)
        shot("swiping")
        touch(MotionEvent.ACTION_UP, x - 170 * d, y, 200); idle()
        assertEquals("translate", tool.mode)
        assertEquals("把这份材料再看一遍", ime.query.toString())
        picture().recycle()
        assertEquals(0f, off.value, 0f)
        // let go early it comes back
        touch(MotionEvent.ACTION_DOWN, x, y); touch(MotionEvent.ACTION_MOVE, x - 60 * d, y, 200); touch(MotionEvent.ACTION_UP, x - 60 * d, y, 400); idle()
        assertEquals("translate", tool.mode); assertEquals(0f, off.value, 0f)
        // the last page has nothing after it
        tap("mode:chat")
        assertEquals("chat", tool.mode)
        touch(MotionEvent.ACTION_DOWN, x, y); touch(MotionEvent.ACTION_MOVE, x - 200 * d, y, 60)
        assertTrue(off.value > -0.12f)
        touch(MotionEvent.ACTION_UP, x - 200 * d, y); idle()
        assertEquals("chat", tool.mode)
        // along the switch the ways change under the finger
        picture().recycle()
        val a = android.graphics.RectF(hits().rect("mode:chat")!!); val b = android.graphics.RectF(hits().rect("mode:rewrite")!!)
        touch(MotionEvent.ACTION_DOWN, a.centerX(), a.centerY()); touch(MotionEvent.ACTION_MOVE, b.centerX(), b.centerY(), 100)
        assertEquals("rewrite", tool.mode)
        touch(MotionEvent.ACTION_UP, b.centerX(), b.centerY()); idle()
        assertEquals("rewrite", tool.mode)
    }

    @Test fun pulledUpItShowsMoreAndPulledDownItGoes() {
        kay.heard("什么是实数？", "每个实数都可以表示数轴上的一个点。\n".repeat(16) + "说完了。")
        ime.openStrip("chat")
        picture().recycle()
        val low = strip.height
        val x = 250 * d
        touch(MotionEvent.ACTION_DOWN, x, 20 * d)
        touch(MotionEvent.ACTION_MOVE, x, -10 * d); touch(MotionEvent.ACTION_MOVE, x, -55 * d, 60)
        picture().recycle()
        assertEquals("its edge is at the finger", low + 75 * d, strip.height.toFloat(), 2 * d)
        assertTrue(strip.moving)
        touch(MotionEvent.ACTION_UP, x, -55 * d, 200)
        shot("chat_tall")
        assertFalse(strip.moving)
        assertTrue("${strip.height / d}", strip.height > 330 * d)
        // the same height whichever way is open, and back takes it down before anything else
        tool.switchTo("rewrite"); val tall = strip.height; picture().recycle()
        assertEquals(tall, strip.height)
        assertTrue(tool.back()); picture().recycle()
        assertEquals(low, strip.height)
        // down from there: put away
        touch(MotionEvent.ACTION_DOWN, x, 20 * d); touch(MotionEvent.ACTION_MOVE, x, 60 * d); touch(MotionEvent.ACTION_MOVE, x, 150 * d, 60); touch(MotionEvent.ACTION_UP, x, 150 * d); idle()
        assertNull(ime.sink)
    }

    @Test fun aLongAnswerIsReadInPlaceAndTheButtonsStay() {
        ime.openStrip("translate")
        put("It was raining in the old city.")
        idle(1500)
        ShadowTranslateService.calls.single().done(Result.success("雨落在老城的屋檐上，沿着青瓦慢慢淌下来。".repeat(40) + "雨停了。"))
        shot("long_top")
        val button = android.graphics.RectF(hits().rect("act:put")!!)
        val x = 200 * d; val y = 130 * d
        touch(MotionEvent.ACTION_DOWN, x, y); touch(MotionEvent.ACTION_MOVE, x, y - 50 * d, 30); touch(MotionEvent.ACTION_MOVE, x, y - 5000 * d, 200); touch(MotionEvent.ACTION_UP, x, y - 5000 * d, 300)
        shot("long_bottom")
        val timeline = (KayStrip::class.java.getDeclaredField("answers").apply { isAccessible = true }.get(strip) as Map<*, *>)["translate"]!!
        fun f(n: String) = timeline.javaClass.getDeclaredField(n).apply { isAccessible = true }.getFloat(timeline)
        assertTrue(f("maxScroll") > 0f); assertEquals(f("maxScroll"), f("scroll"), 1f)
        assertEquals(button, hits().rect("act:put"))
    }

    /** The reader finds every control by what it does, and only those of the page in place. */
    @Test fun everyControlHasAName() {
        kay.heard("早", "早呀，水温刚好。")
        ime.openStrip("chat")
        picture().recycle()
        val names = KayStrip::class.java.getDeclaredField("names").apply { isAccessible = true }.get(strip) as Map<*, *>
        val shown = hits().all().map { names[it.first] as String }
        for (n in listOf("改写", "翻译", "聊天，已选中", "收起", "拉高", "复制结果", "把回复插入正文", "发给${tool.ai.kayName}", "说短一点")) assertTrue("$n in $shown", n in shown)
        assertEquals(shown.size, shown.toSet().size)
    }

    // ---- pictures ----

    @Test fun pictures() {
        val old = "今天天气真好我门去公园吧，顺便买点水果"
        val new = "今天天气真好，我们去公园吧，顺便买点水果。"
        for (style in listOf("modern", "paper")) for (theme in listOf("light", "dark")) {
            ime.onDestroy(); start(style, theme)
            val at = "${if (style == "modern") "simple" else "paper"}_$theme"
            prefs.put(Prefs.KAY_CUSTOM_ACTIONS, "语气软一点")
            fieldHas(old); clipboard("See you at the school gate at three tomorrow afternoon.")
            ime.openStrip("rewrite"); shot("rewrite_empty_$at")
            tap("act:bring"); shot("rewrite_waiting_$at"); idle(200)
            ShadowToolAi.calls.last().done(Result.success(new)); shot("rewrite_$at")
            tool.switchTo("translate"); idle(200)
            ShadowTranslateService.calls.last().done(Result.success("The weather is lovely today. Let's go to the park and pick up some fruit on the way.")); shot("translate_$at")
            put("，好吗"); shot("translate_changed_$at")
            strip.onClear?.invoke(); idle(); shot("translate_empty_$at")
            tool.switchTo("chat"); shot("chat_empty_$at")
            kay.heard("今天好冷，还要去实验室", "那就把手揣兜里走过去。\n回来的时候给自己买杯热的。")
            put("好主意"); shot("chat_$at")
            strip.open("engine"); shot("engines_$at"); strip.closeLists()
        }
    }
}
