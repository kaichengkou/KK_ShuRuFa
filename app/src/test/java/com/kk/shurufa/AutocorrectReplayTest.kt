package com.kk.shurufa

import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.WordPredictor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Random

/**
 * 自动纠错, replayed: common words after common words, each with one slip a thumb makes. Counted is
 * what comes back right, what comes back as another word, and how often something the table does
 * not know (pinyin names typed on the English keys) is taken for a slip. The slips are made up by
 * rule, so the numbers compare versions of the rule; they do not say how often people slip.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutocorrectReplayTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val rows = mapOf("ru" to listOf("йцукенгшщзхъ", "фывапролджэ", "ячсмитьбю"), "en" to listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"))

    private fun loaded(lang: String): WordPredictor {
        java.io.File(ctx.filesDir, "learned_$lang.tsv").delete()
        val p = WordPredictor(ctx, lang)
        p.load()
        val until = System.currentTimeMillis() + 10_000
        while (!p.ready && System.currentTimeMillis() < until) Thread.sleep(20)
        assertTrue(p.ready)
        return p
    }

    private fun near(lang: String): Map<Char, String> {
        val r = rows.getValue(lang); val m = HashMap<Char, StringBuilder>()
        fun link(a: Char, b: Char) { m.getOrPut(a) { StringBuilder() }.append(b); m.getOrPut(b) { StringBuilder() }.append(a) }
        for ((y, row) in r.withIndex()) for ((x, c) in row.withIndex()) {
            row.getOrNull(x + 1)?.let { link(c, it) }
            r.getOrNull(y + 1)?.let { b -> b.getOrNull(x)?.let { link(c, it) }; b.getOrNull(x - 1)?.let { link(c, it) } }
        }
        return m.mapValues { it.value.toString() }
    }

    private fun slip(w: String, near: Map<Char, String>, rnd: Random): String {
        val i = rnd.nextInt(w.length)
        val beside = near[w[i]] ?: return w
        return when (rnd.nextInt(100)) {
            in 0..45 -> w.replaceRange(i, i + 1, beside[rnd.nextInt(beside.length)].toString())
            in 46..63 -> { val k = rnd.nextInt(w.length - 1); w.substring(0, k) + w[k + 1] + w[k] + w.substring(k + 2) }
            in 64..81 -> w.removeRange(i, i + 1)
            else -> w.substring(0, i + 1) + (if (rnd.nextInt(10) < 4) w[i] else beside[rnd.nextInt(beside.length)]) + w.substring(i + 1)
        }
    }

    @Test fun slipsInContext() {
        for ((lang, least, first) in listOf(Triple("en", 0.93, 0.90), Triple("ru", 0.91, 0.87))) {
            val p = loaded(lang)
            val table = ctx.assets.open("data/${lang}_words.txt").bufferedReader().readLines().map { it.split('\t') }.filter { it.size > 1 }.associate { it[0] to it[1].toInt() }
            val follow = ctx.assets.open("data/${lang}_next.txt").bufferedReader().readLines().map { it.split('\t') }
                .filter { it.size > 1 && ' ' !in it[0] && (table[it[0]] ?: 0) >= 140 }
            val near = near(lang); val rnd = Random(19)
            var right = 0; var other = 0; var left = 0; var n = 0; var alone = 0; var aloneOther = 0
            while (n < 4000) {
                val (before, list) = follow[rnd.nextInt(follow.size)]
                val next = list.split(' ').filter { w -> w.length >= 3 && w.all(Char::isLetter) && (table[w] ?: 0) >= 110 }
                if (next.isEmpty()) continue
                val word = next[minOf(rnd.nextInt(next.size), rnd.nextInt(next.size))]
                val typed = slip(word, near, rnd)
                if (typed == word || typed in table || typed.length < 3) continue
                n++
                val fix = p.correction(typed, false, listOf(before))?.lowercase()
                when (p.correction(typed, false)?.lowercase()) { word -> alone++; null -> {}; else -> aloneOther++ }
                when (fix) { word -> right++; null -> left++; else -> other++ }
            }
            println("$lang slips n=$n right=%.3f another=%.3f left=%.3f | without the words before: right=%.3f another=%.3f".format(right / n.toDouble(), other / n.toDouble(), left / n.toDouble(), alone / n.toDouble(), aloneOther / n.toDouble()))
            assertTrue("$lang $right of $n", right >= n * least)
            assertTrue("$lang $other of $n", other <= n * 0.025)
            // the first word of a sentence has nothing before it, and must not pay for the rest
            assertTrue("$lang alone $alone of $n", alone >= n * first && aloneOther <= n * 0.022)
            assertTrue("the words before must help", right > alone)
        }
    }

    @Test fun namesInPinyinAreLeftAlone() {
        val p = loaded("en")
        val names = requireNotNull(javaClass.getResourceAsStream("/typing/pinyin.tsv")).bufferedReader().readLines().map { it.split('\t') }
            .filter { it[0] == "原拼" }.map { it[2] }.distinct().filter { it.length >= 5 }
        val changed = names.filter { p.correction(it, false, listOf("with")) != null }
        println("pinyin on the English keys: ${changed.size} of ${names.size} changed: ${changed.take(12)}")
        assertTrue(changed.toString(), changed.size <= names.size * 0.03)
    }

    @Test fun theWordsBeforeDecideBetweenTwo() {
        val en = loaded("en")
        // one slip from both "come" and "home"… the words before say which
        assertEquals("the", en.correction("teh", false, listOf("in")))
        assertNull("a word is a word whatever stands before it", en.correction("form", false, listOf("away")))
        assertNull(en.correction("kaicheng", false, listOf("my", "friend")))
    }
}
