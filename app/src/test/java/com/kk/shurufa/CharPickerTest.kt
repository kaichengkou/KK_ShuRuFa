package com.kk.shurufa

import android.os.Looper
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.CandidatePanel
import com.kk.shurufa.ime.CharPicker
import com.kk.shurufa.ime.KkImeService
import com.kk.shurufa.ime.LocalMenu
import com.kk.shurufa.ime.PinyinTones
import com.kk.shurufa.ime.Preedit
import com.kk.shurufa.ime.SyllableChars
import com.kk.shurufa.ime.ZhComposer
import com.kk.shurufa.keyboard.Fn
import com.kk.shurufa.keyboard.GridPanel
import com.kk.shurufa.keyboard.Key
import com.kk.shurufa.keyboard.Output
import com.kk.shurufa.ime.Panel
import com.kk.shurufa.keyboard.SyllableStrip
import com.kk.shurufa.rime.RimeEngine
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
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 逐字选, and the pinyin of a word chosen in pieces: 轻坦歼 is in no dictionary, so it has to be put together, and remembered. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-xxhdpi", shadows = [ShadowRimeBridge::class], instrumentedPackages = ["com.kk.shurufa.rime"])
class CharPickerTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private var ime: KkImeService? = null

    @After fun stop() {
        ime?.onDestroy()
        Prefs(ctx).sp.edit().clear().apply()
        FakeRime.reset()
    }

    private fun idle(ms: Long = 30) { Thread.sleep(10); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) }

    private fun chars(): SyllableChars = SyllableChars(ctx).also { c ->
        c.load()
        val end = System.currentTimeMillis() + 20_000
        while (!c.ready && System.currentTimeMillis() < end) idle()
        assertTrue("the character table is read", c.ready)
    }

    @Test fun preeditIsTakenApartWithoutASpaceBetweenChosenAndTyped() {
        assertEquals(listOf("qing", "tan", "jian"), Preedit.syllables("qing tan jian"))
        assertEquals(listOf("tan", "jian"), Preedit.syllables("轻tan jian"))
        assertEquals(listOf("jian"), Preedit.syllables("轻坦jian"))
        assertEquals(listOf("an"), Preedit.syllables("西an"))
        assertEquals(listOf("xi", "an"), Preedit.syllables("xi'an"))
        assertEquals(emptyList<String>(), Preedit.syllables("轻坦歼"))
        assertEquals(2, Preedit.characters("今天tian qi"))
        assertEquals("a character outside the basic plane is one", 2, Preedit.characters("𬙋轻tan"))
        assertEquals(listOf("tan"), Preedit.syllables("𬙋tan"))
    }

    /** What is taught to the engine is all of the pinyin, however many pieces the word was chosen in. */
    @Test fun syllablesOfAWordChosenInPiecesAreAllKept() {
        fun syllables(vararg preedits: String): List<String> { val z = ZhComposer(ctx, Prefs(ctx)); preedits.forEach { z.track(it) }; return z.syllables() }
        assertEquals(listOf("qing", "tan", "jian"), syllables("qing tan jian", "轻tan jian", "轻坦jian"))
        assertEquals(listOf("jin", "tian", "tian", "qi"), syllables("jin tian tian qi", "今天tian qi"))
        assertEquals(listOf("xi", "an"), syllables("xi'an", "西an"))
        // a choice opened again with backspace gives its syllable back to the pinyin
        assertEquals(listOf("qing", "tan", "jian"), syllables("qing tan jian", "轻tan jian", "qing tan jian"))
        assertEquals(listOf("qing", "tan", "jian"), syllables("qing tan jian", "轻tan jian", "qing tan jian", "请tan jian", "请谈jian"))
    }

    @Test fun charactersComeInOrderOfUse() {
        val c = chars()
        assertEquals(listOf("见", "间", "剑", "件"), c.of("jian").take(4))
        for ((s, ch) in listOf("qing" to "轻", "tan" to "坦", "jian" to "歼", "lv" to "绿", "lue" to "略", "nue" to "虐", "jv" to "句", "yi" to "弈"))
            assertTrue("$ch under $s", ch in c.of(s))
        assertTrue("歼 is found without scrolling far", c.of("jian").indexOf("歼") < 32)
        assertFalse("nothing of another syllable", "眼" in c.of("tan"))
        val initial = c.of("zh")
        assertTrue(initial.size > 100 && "中" in initial.take(40) && "这" in initial.take(40))
    }

    @Test fun slotsStartAsRimeReadsThemAndTheLastOneCompletesTheWord() {
        val p = CharPicker(chars(), PinyinTones(ctx))
        p.follow("qing tan jian", listOf("qing", "tan", "jian"), listOf("清潭", "轻叹见", "请"))
        assertEquals("轻叹见", p.word())
        assertFalse(p.open)
        p.open(1)
        assertEquals("谈", p.choices().first())
        assertFalse(p.pick("坦"))
        assertEquals("on to the next", 2, p.at)
        p.tone = 1
        assertTrue("歼" in p.choices() && "见" !in p.choices())
        assertTrue("the last one completes it", p.pick("歼"))
        assertEquals("轻坦歼", p.word())
        // taken back: the latest first, its slot open
        assertTrue(p.back()); assertEquals("轻坦见", p.word()); assertEquals(2, p.at)
        assertTrue(p.back()); assertEquals("轻叹见", p.word()); assertEquals(1, p.at)
        assertFalse(p.back())
        // a tapped slot tapped again shows the words
        p.open(1); assertFalse(p.open)
        // no reading of the whole pinyin among the words: the commonest character of each
        p.follow("qing tan", listOf("qing", "tan"), listOf("请"))
        assertEquals("请谈", p.word())
    }

    private fun start(theme: String = "light", style: String = "simple"): Pair<KkImeService, AppField> {
        Prefs(ctx).apply { put(Prefs.ANIMATIONS, false); put(Prefs.LANGUAGES, "zh,en"); put(Prefs.THEME, theme); put(Prefs.STYLE, style) }
        FakeRime.ready()
        val ime = Robolectric.buildService(KkImeService::class.java).create().get().also { this.ime = it }
        val view = ime.onCreateInputView()
        val field = AppField(view, ime)
        android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mStartedInputConnection").apply { isAccessible = true }.set(ime, field)
        val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; packageName = "test.app" }
        android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mInputEditorInfo").apply { isAccessible = true }.set(ime, info)
        ime.onStartInputView(info, false); idle()
        ime.onOption(Key(fn = Fn.LANGUAGE), Output("", "§lang:zh")); idle()
        lay(view)
        return ime to field
    }

    private fun lay(view: android.view.View) {
        val w = ctx.resources.displayMetrics.widthPixels; val h = ctx.resources.displayMetrics.heightPixels
        view.measure(android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h); idle()
    }

    private fun type(ime: KkImeService, s: String) { for (ch in s) { val k = Key(main = Output.of(ch.toString())); ime.onOutput(k, k.main!!) }; idle() }

    @Suppress("UNCHECKED_CAST") private fun <T> part(o: Any, name: String): T = o.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(o) as T

    private fun learnedNow(): List<Pair<String, String>> {
        val done = CountDownLatch(1); RimeEngine.whenReady { done.countDown() }; assertTrue(done.await(10, TimeUnit.SECONDS))
        return FakeRime.learned.toList()
    }

    /** The word is chosen a character at a time in the ordinary grid: it is learned whole. */
    @Test fun aWordChosenInPiecesIsLearned() {
        val (ime, field) = start()
        type(ime, "qingtanjian"); idle()
        ime.onCandidate(FakeRime.menu().indexOfFirst { it.text == "轻" }); idle()
        ime.onCandidate(FakeRime.menu().indexOfFirst { it.text == "坦" }); idle()
        ime.onCandidate(FakeRime.menu().indexOfFirst { it.text == "歼" }); idle()
        assertEquals("轻坦歼", field.text.toString())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(9))
        assertEquals(listOf("qingtanjian" to "轻坦歼"), learnedNow())
    }

    @Test fun aWordPutTogetherInTheOpenedCandidatesIsTypedAndLearned() {
        val (ime, field) = start()
        type(ime, "qingtanjian"); idle()
        ime.show(Panel.CANDIDATES); idle()
        val panel: CandidatePanel = part(ime, "candidates")
        val slots: SyllableStrip = part(panel, "slots"); val grid: GridPanel = part(panel, "grid")
        val table: SyllableChars = part<Lazy<SyllableChars>>(ime, "syllableChars\$delegate").value
        val end = System.currentTimeMillis() + 20_000
        while (!table.ready && System.currentTimeMillis() < end) idle()
        idle()
        assertEquals(android.view.View.VISIBLE, slots.visibility)
        fun shown(): List<String> = part(grid, "items")
        assertEquals("轻叹见", shown().first())
        slots.onCell!!.invoke(1); idle()
        assertEquals("the characters of tan, not the words", "谈", shown().first())
        grid.onItem!!.invoke(shown().indexOf("坦")); idle()
        assertEquals("on to jian", "见", shown().first())
        // backspace takes the pick back rather than a letter of the pinyin
        ime.onFunction(Key(fn = Fn.BACKSPACE)); idle()
        assertEquals("谈", shown().first()); assertEquals("qingtanjian", FakeRime.input)
        grid.onItem!!.invoke(shown().indexOf("坦")); idle()
        grid.onItem!!.invoke(shown().indexOf("歼")); idle()
        assertEquals("轻坦歼", field.text.toString())
        assertEquals("", FakeRime.input)
        assertEquals(Panel.LETTERS, ime.panel)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(9))
        assertEquals(listOf("qingtanjian" to "轻坦歼"), learnedNow())
        // after a part is chosen the slots are for the rest, and the word is still learned whole
        type(ime, "qingtanjian"); idle()
        ime.show(Panel.CANDIDATES); idle()
        ime.onCandidate(FakeRime.menu().indexOfFirst { it.text == "轻" }); idle()
        assertEquals(Panel.CANDIDATES, ime.panel)
        slots.onCell!!.invoke(0); idle()
        grid.onItem!!.invoke(shown().indexOf("坦")); idle()
        slots.onDone!!.invoke(); idle()
        assertEquals("轻坦歼轻坦监".length, field.text.length)
        assertTrue(field.text.toString(), field.text.toString().startsWith("轻坦歼轻坦"))
        // 词组: from a slot back to the words, what was half picked let go
        type(ime, "qingtanjian"); ime.show(Panel.CANDIDATES); idle()
        slots.onCell!!.invoke(1); grid.onItem!!.invoke(shown().indexOf("坦")); idle(); assertEquals("见", shown().first())
        slots.onWords!!.invoke(); idle()
        assertEquals("轻叹见", shown().first()); assertEquals(Panel.CANDIDATES, ime.panel)
        assertEquals("轻叹见", part<CharPicker>(panel, "picker").word())
    }

    @Test fun strayCandidatesGoBehindTheCharactersInTheOpenedGridOnly() {
        val menu = LocalMenu(ctx, PinyinTones(ctx))
        val words = listOf("坦", "谈", "叹", "弹", "探", "贪", "坛", "然", "摊", "滩", "眼", "👀", "👁", "瘫", "毯", "言", "痰", "tan", "tank")
        val marks = words.map { if (it in setOf("然", "眼", "言")) "〔kk:tan>yan〕" else "" }
        menu.start(emptyList())
        fun arrange(n: Int, opened: Boolean) = menu.arrange(1, "tan", "tan", words.take(n) to marks.take(n), recover = false, allowPersonal = false, opened = opened).first
        assertEquals("the bar is as Rime has it", words, arrange(words.size, false))
        val grid = arrange(words.size, true)
        assertEquals(listOf("坦", "谈", "叹", "弹", "探", "贪", "坛", "然", "摊", "滩", "瘫", "毯", "痰", "眼", "👀", "👁", "言", "tan", "tank"), grid)
        grid.forEachIndexed { i, w -> assertEquals("tapping $w picks it", w, words[menu.original(i)]) }
        assertEquals("the bar under the grid shows the same", grid.take(12), arrange(12, false))
    }

    /** What it looks like, for the eye: words, a slot open, the last look before 上屏. */
    @Test fun renders() {
        for ((theme, style) in listOf("light" to "simple", "dark" to "simple", "light" to "paper")) {
            val (ime, _) = start(theme, style)
            val view = part<android.view.View>(ime, "root")
            type(ime, "qingtanjian"); ime.show(Panel.CANDIDATES); idle()
            val panel: CandidatePanel = part(ime, "candidates")
            val slots: SyllableStrip = part(panel, "slots"); val grid: GridPanel = part(panel, "grid")
            val table: SyllableChars = part<Lazy<SyllableChars>>(ime, "syllableChars\$delegate").value
            val end = System.currentTimeMillis() + 20_000
            while (!table.ready && System.currentTimeMillis() < end) idle()
            fun shot(name: String) {
                idle(); lay(view)
                val b = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
                view.draw(android.graphics.Canvas(b))
                val top = (view.height - 330 * ctx.resources.displayMetrics.density).toInt()
                val cut = android.graphics.Bitmap.createBitmap(b, 0, top, b.width, b.height - top)
                java.io.File("build/screens").apply { mkdirs() }.resolve("pick_${name}_${style}_$theme.png").outputStream().use { cut.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
            shot("words")
            slots.onCell!!.invoke(1); shot("open")
            grid.onItem!!.invoke(part<List<String>>(grid, "items").indexOf("坦")); shot("next")
            ime.onDestroy(); this.ime = null
            FakeRime.reset()
        }
    }
}
