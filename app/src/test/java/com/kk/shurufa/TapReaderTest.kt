package com.kk.shurufa

import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.Background
import com.kk.shurufa.ime.LetterModel
import com.kk.shurufa.ime.LocalMenu
import com.kk.shurufa.ime.PinyinTones
import com.kk.shurufa.ime.WordPredictor
import com.kk.shurufa.keyboard.BackspaceSwipe
import com.kk.shurufa.keyboard.Key
import com.kk.shurufa.keyboard.KeyboardListener
import com.kk.shurufa.keyboard.KeyboardView
import com.kk.shurufa.keyboard.LayoutRepo
import com.kk.shurufa.keyboard.LetterOdds
import com.kk.shurufa.keyboard.Output
import com.kk.shurufa.keyboard.Shift
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 智能落点, replayed on the real key view: words are tapped letter by letter with the scatter two
 * thumbs have, once read by the key shapes alone and once with the letters before them. The
 * scatter is simulated; how much it helps a particular person is for their own thumbs to say.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi")
class TapReaderTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val typed = StringBuilder()
    private var model: LetterModel? = null

    private val listener = object : KeyboardListener {
        override fun onOutput(key: Key, output: Output) { typed.append(output.text) }
        override fun onFunction(key: Key) { typed.append('#') }
        override fun longOptions(key: Key): List<Output> = emptyList()
        override fun onOption(key: Key, option: Output) {}
        override fun onCursorMove(dx: Int, dy: Int) {}
        override fun onCursorMode(active: Boolean) {}
        override fun onSwitchLanguage(direction: Int): String? = null
        override fun onBackspaceRepeat() {}
        override fun onBackspaceGesture(action: BackspaceSwipe) {}
        override fun onPress(key: Key) {}
        override fun shiftState() = Shift.OFF
        override fun spaceLabel() = "中文"
        override fun nextLetters(): LetterOdds? = model?.odds(typed)
    }

    private fun board(layout: String): KeyboardView {
        val prefs = Prefs(ctx).apply { put(Prefs.ANIMATIONS, false); put(Prefs.KEY_PREVIEW, false) }
        val kb = KeyboardView(ctx, prefs).also { it.listener = listener; it.setRows(LayoutRepo(ctx).keyboard(layout).rows) }
        kb.measure(View.MeasureSpec.makeMeasureSpec(ctx.resources.displayMetrics.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        kb.layout(0, 0, kb.measuredWidth, kb.measuredHeight)
        return kb
    }

    private fun tap(kb: KeyboardView, x: Float, y: Float) {
        for (a in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(1000L, 1000L, a, x, y, 0)
            try { kb.dispatchTouchEvent(e) } finally { e.recycle() }
        }
    }

    /** The share of letters read wrong, in percent, with and without [m]. */
    private fun replay(layout: String, words: List<String>, m: LetterModel, across: Double = .26, down: Double = .21): Pair<Double, Double> {
        val kb = board(layout)
        val place = kb.placed.filter { it.first.fn == null }.associate { it.first.main!!.text to it.second }
        val d = ctx.resources.displayMetrics.density
        val gap = 5f * d; val rowGap = 8f * d
        fun run(use: LetterModel?): Double {
            model = use
            val rnd = Random(41)
            var wrong = 0; var all = 0
            for (w in words) {
                typed.setLength(0)
                for (c in w) {
                    val r = place[c.toString()] ?: continue
                    val at = typed.length
                    tap(kb, r.centerX() + (rnd.nextGaussian() * across * (r.width() + gap)).toFloat(),
                        r.centerY() + ((.03 + rnd.nextGaussian() * down) * (r.height() + rowGap)).toFloat())
                    all++
                    if (typed.getOrNull(at) != c) wrong++
                }
            }
            return 100.0 * wrong / all
        }
        return run(null) to run(m)
    }

    private fun drain() {
        val done = CountDownLatch(1)
        Background.run { done.countDown() }
        assertTrue(done.await(20, TimeUnit.SECONDS))
    }

    private fun pinyin(): LetterModel {
        val menu = LocalMenu(ctx, PinyinTones(ctx).apply { preload() })
        menu.preload(); drain()
        return menu.letters!!
    }

    @Test fun pinyinTappedBetweenKeysIsReadRight() {
        val rows = requireNotNull(javaClass.getResourceAsStream("/typing/pinyin.tsv")).bufferedReader().readLines().map { it.split('\t') }
        val full = rows.filter { it[0] == "原拼" }.map { it[2] }.distinct()
        val short = rows.filter { it[0].endsWith("简拼") }.map { it[2] }.distinct()
        assertTrue(full.size > 300 && short.size > 300)
        val m = pinyin()
        val (shape, read) = replay("zh", full, m)
        println("full pinyin: %.2f%% -> %.2f%% of letters wrong (%d words)".format(shape, read, full.size))
        assertTrue("$shape -> $read", read < shape * 0.72)
        // initials follow no pattern a table could know: they must come through as well as before
        val (a, b) = replay("zh", short, m)
        println("initials: %.2f%% -> %.2f%% (%d entries)".format(a, b, short.size))
        assertTrue("$a -> $b", b < a + 0.5)
    }

    @Test fun russianAndEnglishWordsToo() {
        for (lang in listOf("ru", "en")) {
            java.io.File(ctx.filesDir, "learned_$lang.tsv").delete()
            val p = WordPredictor(ctx, lang); p.load(); drain()
            val words = ctx.assets.open("data/${lang}_words.txt").bufferedReader().useLines { l ->
                l.map { it.split('\t') }.filter { it.size > 1 && it[0].length in 3..12 && it[0].all(Char::isLetter) && 'ё' !in it[0] && it[1].toInt() >= 150 }.map { it[0] }.toList()
            }.shuffled(kotlin.random.Random(3)).take(900)
            val (shape, read) = replay(lang, words, p.letters!!)
            println("$lang: %.2f%% -> %.2f%% of letters wrong (%d words)".format(shape, read, words.size))
            assertTrue("$lang $shape -> $read", read < shape * 0.8)
        }
    }

    /** The middle of a key is that key, however unlikely its letter: names and passwords-to-be must be typeable. */
    @Test fun theMiddleOfAKeyIsNeverArguedWith() {
        val kb = board("zh")
        model = pinyin()
        for ((k, r) in kb.placed) {
            val c = k.main?.text?.singleOrNull()?.takeIf { it in 'a'..'z' } ?: continue
            for (before in listOf("", "zh", "xq", "ni", "vv", "zhuan")) for (dx in listOf(-.24f, 0f, .24f)) for (dy in listOf(-.28f, 0f, .28f)) {
                typed.setLength(0); typed.append(before)
                tap(kb, r.centerX() + dx * r.width(), r.centerY() + dy * r.height())
                assertEquals("$before + $c at $dx,$dy", "$before$c", typed.toString())
            }
        }
    }

    @Test fun whatFollowsWhat() {
        val m = pinyin()
        // zhon → g far more likely than the keys beside it; after a separator a syllable begins anew
        val after = m.odds("zhon")
        assertTrue(after.of('g') > after.of('f') + 2 && after.of('g') > after.of('h') + 2)
        assertEquals(m.odds("").of('x'), m.odds("zhon'").of('x'), 0f)
        assertEquals("capitals are the same letters", after.of('g'), after.of('G'), 0f)
        model = null
    }
}
