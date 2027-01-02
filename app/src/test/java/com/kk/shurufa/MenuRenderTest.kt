package com.kk.shurufa

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.Tool
import com.kk.shurufa.keyboard.CandidateBar
import com.kk.shurufa.keyboard.KeyboardView
import com.kk.shurufa.keyboard.LayoutRepo
import com.kk.shurufa.keyboard.Output
import com.kk.shurufa.keyboard.PickList
import com.kk.shurufa.keyboard.PopupOverlay
import com.kk.shurufa.online.Llm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/** Long-press menus, the 按原拼音 tag and the model lists, rendered to build/screens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MenuRenderTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val prefs = Prefs(ctx).also { it.put(Prefs.ANIMATIONS, false) }
    private val d get() = ctx.resources.displayMetrics.density
    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun save(name: String, v: View) {
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File("build/screens").mkdirs()
        File("build/screens/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun frame(h: Int, vararg views: View): FrameLayout {
        val f = FrameLayout(ctx)
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        views.forEach { col.addView(it, LinearLayout.LayoutParams(-1, -2)) }
        f.addView(col)
        val w = ctx.resources.displayMetrics.widthPixels
        f.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((h * d).toInt(), View.MeasureSpec.EXACTLY))
        f.layout(0, 0, w, (h * d).toInt())
        return f
    }

    @Test fun shortNames() {
        assertEquals("Gemini 3.5 Flash Lite", Llm.shortName("gemini-3.5-flash-lite"))
        assertEquals("Gemini Flash Lite（最新）", Llm.shortName("gemini-flash-lite-latest"))
        assertEquals("Claude Opus 5.5", Llm.shortName("claude-opus-5-5"))
        assertEquals("Claude Haiku 4.5", Llm.shortName("claude-haiku-4-5-20251001"))
        assertEquals("GPT-5 Mini", Llm.shortName("gpt-5-mini"))
        assertEquals("GPT-4o Mini Transcribe", Llm.shortName("gpt-4o-mini-transcribe"))
        assertEquals("DeepSeek Chat", Llm.shortName("deepseek-chat"))
        assertEquals("Gemma 4 31B", Llm.shortName("gemma-4-31b-it"))
        assertEquals("Qwen3 8B", Llm.shortName("Qwen/Qwen3-8B"))
        assertEquals("Gemini 3 Flash（预览）", Llm.shortName("gemini-3-flash-preview"))
    }

    @Test fun contextExampleFromRecordedMenu() {
        val raw = "zhefujinyouyaodianma"
        val cells = requireNotNull(javaClass.getResourceAsStream("/typing/sentence_fresh.tsv")).bufferedReader()
            .useLines { rows -> rows.first { it.startsWith(raw + "\t") }.split('\t') }
        val kb = KeyboardView(ctx, prefs).apply { setRows(LayoutRepo(ctx).keyboard("zh").rows) }
        val bar = CandidateBar(ctx, prefs)
        val f = frame(330, bar, kb)
        val words = cells.drop(3)
        val tones = com.kk.shurufa.ime.PinyinTones(ctx).apply { preload() }
        val menu = com.kk.shurufa.ime.LocalMenu(ctx, tones)
        fun show(name: String) {
            val (shown, labels) = menu.arrange(7, raw, cells[2], words to emptyList(), true, false)
            bar.showCandidates(cells[2], shown, labels)
            save(name, f)
        }
        show("sentence_base37")
        // Replay the enhancement verified by SentenceReplayTest, without downloading during CI.
        val edit = com.kk.shurufa.ime.RescueIndex.Match(cells[1], cells[2].split(" "))
        assertTrue(menu.refine(raw, 7, com.kk.shurufa.ime.PauseDecoder.Result(edit, 5f, false), words, false))
        show("sentence_plus37")
        assertEquals(edit, menu.corrected(1, raw))
        assertEquals(0, menu.original(0))
    }

    @Test fun fullPinyinCutFromDesktopMenu() {
        val kb = KeyboardView(ctx, prefs).apply { setRows(LayoutRepo(ctx).keyboard("zh").rows) }
        val bar = CandidateBar(ctx, prefs)
        val f = frame(330, bar, kb)
        val tones = com.kk.shurufa.ime.PinyinTones(ctx).apply { preload() }
        val menu = com.kk.shurufa.ime.LocalMenu(ctx, tones)
        val raw = "woquxian"
        val words = listOf("我去先","我去","我取","我区")
        val pre = "wo qu xian"
        fun show(name: String) {
            val (shown, labels) = menu.arrange(7, raw, pre, words to emptyList(), true, false)
            bar.showCandidates(pre, shown, labels)
            save(name, f)
        }
        show("sentence_base38")
        val edit = com.kk.shurufa.ime.RescueIndex.Match("我去西安", listOf("wo","qu","xi","an"))
        assertTrue(menu.refine(raw, 7, com.kk.shurufa.ime.PauseDecoder.Result(edit, 3f, false), words, true))
        show("sentence_plus38")
        assertEquals(edit, menu.corrected(1, raw))
        assertEquals(0, menu.original(0))
    }

    @Test fun menus() {
        val kb = KeyboardView(ctx, prefs).apply { setRows(LayoutRepo(ctx).keyboard("zh").rows) }
        val bar = CandidateBar(ctx, prefs)
        val f = frame(330, bar, kb)
        val ov = PopupOverlay(ctx, prefs)
        f.addView(ov, FrameLayout.LayoutParams(-1, -1))
        f.measure(View.MeasureSpec.makeMeasureSpec(f.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(f.height, View.MeasureSpec.EXACTLY))
        f.layout(0, 0, f.width, f.height)
        val w = f.width.toFloat()
        val keyW = w / 10; val keyH = 50 * d
        val bottom = f.height - 8 * d
        fun key(cx: Float) = RectF(cx - keyW / 2, bottom - keyH, cx + keyW / 2, bottom)
        fun show(name: String, cx: Float, rows: List<List<Output>>, anchor: RectF = key(cx), h: Float = keyH) {
            ov.showOptionRows(anchor, h, rows, anchor.centerX()); idle(300); save(name, f); ov.hideOptions(); idle(300)
        }
        // keys: characters, one glyph size
        show("menu_key_period", w * 0.8f, listOf(listOf("……", "？", "！", "～", "——").map { Output.of(it) }))
        show("menu_key_l", w * 0.85f, listOf(listOf("？", "?", "¿").map { Output.of(it) }, listOf("L", "l", "ł").map { Output.of(it) }))
        // function keys and touch menus: words
        show("menu_language", w * 0.2f, listOf(listOf(Output("中文", "§lang:zh"), Output("English", "§lang:en"), Output("Русский", "§lang:ru"), Output("切换输入法", "§picker"), Output("设置", "§settings"))))
        show("menu_symbols", w * 0.08f, listOf(listOf(Output("数字", "§num"), Output("符号", "§sym"), Output("学术键盘", "§科学"), Output("文字编辑", "§cursor"), Output("剪贴板", "§clip"))))
        show("menu_enter", w * 0.9f, listOf(listOf(Output("换行", "§newline"), Output("发送", "§action"))))
        val cand = RectF(w * 0.25f, bar.height.toFloat(), w * 0.25f + 60 * d, bar.height * 2f)
        show("menu_candidate", 0f, listOf(listOf(Output("取消", "§cancel"), Output("不再优先「你好」", "§forget"))), cand, bar.height.toFloat())
        val clip = RectF(w * 0.6f, 120 * d, w * 0.95f, 164 * d)
        show("menu_clip", 0f, listOf(listOf(Output("取消", "§cancel"), Output("收藏", "§pin"), Output("删除", "§del"), Output("清空最近", "§clear"))), clip, 44 * d)
        // 按原拼音: level with the words
        bar.showPredictions(listOf("你好", "拟好", "你号", "泥好"), "按原拼音 ni hao"); f.invalidate(); save("bar_reselect", f)
        bar.showPredictions(listOf("你好", "拟好", "你号", "泥好")); f.invalidate(); save("bar_predict", f)
        bar.showCandidates("ni hao", listOf("你好", "拟好", "你号", "泥好"), emptyList(), -1); f.invalidate(); save("bar_compose", f)
        bar.showPredictions(listOf("找时间一起去吧", "看看天安门和故宫", "买张高铁票就出发", "玩", "旅游", "看看"), "", listOf("云", "云", "云")); f.invalidate(); save("bar_cloud", f)
        var selection = ""
        bar.listener = object : CandidateBar.Listener {
            override fun onTool(tool: Tool) = Unit
            override fun onCandidate(index: Int) = Unit
            override fun onExpand() = Unit
            override fun onMathFormat(format: String) = Unit
            override fun onResultChip(text: String) = Unit
            override fun canRevise(word: String) = word == "今天田气不错"
            override fun onRevise(word: String, from: Int, to: Int) { selection = word.substring(from, to + 1) }
        }
        bar.showCandidates("jin tian tian qi bu cuo", listOf("今天田气不错", "今天", "今天填"))
        save("sentence_start", f)
        fun stroke(phase: Int, x: Float, y: Float) {
            val time = android.os.SystemClock.uptimeMillis()
            android.view.MotionEvent.obtain(time, time, phase, x * d, y * d, 0).also { bar.onTouchEvent(it); it.recycle() }
        }
        stroke(0, 65f, 44f); stroke(2, 65f, 10f); stroke(2, 86f, 8f)
        save("sentence_drag", f)
        stroke(1, 86f, 8f)
        assertEquals("田气", selection)
        bar.showPredictions(listOf("天气", "天启", "田七", "天齐"), "今天「田气」不错  ·  tian qi · 可重拼")
        save("sentence_choices", f)
        bar.showCandidates("上滑继续改 · 空格上屏", listOf("今天天气不错"), draft = true)
        save("sentence_draft", f)
        bar.showPredictions(listOf("明天", "名田"), "「明天」天气不错  ·  mingtian")
        save("sentence_retype", f)
        bar.showCandidates("退格撤销上一处 · 空格上屏", listOf("明天天气不错"), draft = true)
        save("sentence_undo", f)
        bar.showPredictions(listOf("试验", "测试", "验证"), "替换「实验」")
        save("field_replacement", f)
        bar.listener = null
        bar.showToolbar()
        save("sentence_end", f)
        bar.showMessage("取消「天气」优先 · 点此撤销", tappable = true)
        save("forget_undo", f)
        // 声调筛选, now a row in the opened candidates
        run {
            // 你好: 你 already set to the third tone, the tones of hao being picked
            val mark = com.kk.shurufa.ime.PinyinTones.Companion::mark
            val syl = com.kk.shurufa.keyboard.TabStrip(ctx, prefs).apply { compact = true; setTabs(listOf("0" to mark("ni", 3), "1" to mark("hao", 0)), "1") }
            val tabs = com.kk.shurufa.keyboard.TabStrip(ctx, prefs).apply { compact = true; setTabs(listOf("0" to "全部") + (1..4).map { "$it" to mark("hao", it) }, "3") }
            val grid = com.kk.shurufa.keyboard.GridPanel(ctx, prefs).apply {
                cellStyle = com.kk.shurufa.keyboard.GridPanel.CellStyle.FLAT; columns = 8; rowHeightDp = 50f; textSp = 19f; highlightFirst = true
            }
            val tf = frame(200, CandidateBar(ctx, prefs).apply { showCandidates("ni hao", listOf("你好", "拟好", "你", "拟", "尼", "泥"), emptyList(), -1) }, syl, tabs,
                grid.also { it.layoutParams = LinearLayout.LayoutParams(-1, (100 * d).toInt()) })
            grid.setItems(listOf("你好", "拟好", "你", "拟", "旎", "伱", "妳", "祢", "儗", "苨"))
            tf.invalidate(); idle(300); save("cand_tone", tf)
        }
        bar.showCandidates("wo men zai xue xiao men kou jian mian", listOf("我们在学校门口", "我们在学校门口见面", "我们在", "我们", "我"), listOf("", "AI"), -1)
        f.invalidate(); save("bar_ai", f)
        bar.showMath("uni", simple = true); bar.showMoney("1050" to "壹仟零伍拾元整"); f.invalidate(); save("bar_money", f)
        bar.showMoney(null)
    }

    @Test fun clipboardMenuDismissesWhenACardWithTheSameLabelIsReplaced() {
        val overlay = PopupOverlay(ctx, prefs)
        val strip = com.kk.shurufa.keyboard.ClipStrip(ctx, prefs).apply { this.overlay = overlay }
        val width = (320 * d).toInt()
        val height = (240 * d).toInt()
        overlay.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        overlay.layout(0, 0, width, height)
        strip.setCards(listOf(com.kk.shurufa.keyboard.ClipStrip.Card("482913", "验证码", false, key = "first message")), false)
        val anchor = RectF(20 * d, 100 * d, 80 * d, 140 * d)
        overlay.showOptions(anchor, 40 * d, listOf(Output("删除", "§del")), anchor.centerX(), selectFirst = false)
        var choices = 0
        overlay.finishMenu(strip) { choices++ }
        assertTrue(overlay.sticky)
        strip.setCards(listOf(com.kk.shurufa.keyboard.ClipStrip.Card("482913", "验证码", false, key = "second message")), true)
        assertTrue(!overlay.sticky)
        assertEquals(0, choices)
    }

    @Test fun liftingOutsideAModelPickerDoesNotSelectARow() {
        val view = View(ctx)
        val picker = PickList(view)
        picker.items = listOf(PickList.Item("a", "Model A"), PickList.Item("b", "Model B"))
        val bitmap = Bitmap.createBitmap((300 * d).toInt(), (160 * d).toInt(), Bitmap.Config.ARGB_8888)
        try {
            picker.draw(Canvas(bitmap), RectF(10 * d, 10 * d, 290 * d, 140 * d),
                com.kk.shurufa.keyboard.KbTheme.resolve(ctx, prefs), 12 * d)
            fun touch(action: Int, x: Float): String? {
                val event = android.view.MotionEvent.obtain(0, 0, action, x * d, 30 * d, 0)
                return try { picker.onTouch(event) } finally { event.recycle() }
            }
            touch(android.view.MotionEvent.ACTION_DOWN, 100f)
            assertEquals(null, touch(android.view.MotionEvent.ACTION_UP, 299f))
            touch(android.view.MotionEvent.ACTION_DOWN, 100f)
            assertEquals("a", touch(android.view.MotionEvent.ACTION_UP, 100f))
        } finally {
            bitmap.recycle()
        }
    }

    private fun setPicking(v: Any, value: Any?) {
        v.javaClass.getDeclaredField("picking").apply { isAccessible = true }.set(v, value)
        (v.javaClass.getDeclaredField("pick").apply { isAccessible = true }.get(v) as PickList).reveal()
    }

    @Test fun pickers() {
        val models = listOf("gemini|gemini-3.5-flash-lite" to "Gemini", "gemini|gemini-3.5-flash" to "Gemini", "gemini|gemini-flash-lite-latest" to "Gemini",
            "gemini|gemini-3.8-flash" to "Gemini", "claude|claude-opus-5-5" to "Claude", "claude|claude-haiku-4-5-20251001" to "Claude",
            "openai|gpt-5-mini" to "OpenAI", "openai|gpt-4o-mini-transcribe" to "OpenAI", "deepseek|deepseek-chat" to "DeepSeek")
            .map { (t, p) -> PickList.Item(t, Llm.shortName(t.substringAfter('|')), p) }
        val vp = com.kk.shurufa.keyboard.VoicePanel(ctx, prefs).apply {
            look = com.kk.shurufa.keyboard.VoicePanel.Look.READY; status = "点一下开始说话"; engineName = "Gemini"
            engines = listOf(PickList.Item("sensevoice", "中文离线包", "SenseVoice"), PickList.Item("system", "系统识别", "Android")) + models
            engine = "gemini|gemini-3.5-flash-lite"
        }
        val f1 = frame(250, CandidateBar(ctx, prefs).apply { activeTool = Tool.MIC }, vp.also { it.layoutParams = LinearLayout.LayoutParams(-1, (240 * d).toInt()) })
        setPicking(vp, true); f1.invalidate(); idle(100)
        f1.layout(0, 0, f1.width, f1.height); save("pick_voice", f1)
    }
}
