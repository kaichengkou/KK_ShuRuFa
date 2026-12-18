package com.kk.shurufa

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.Background
import com.kk.shurufa.ime.LocalMenu
import com.kk.shurufa.ime.PinyinTones
import com.kk.shurufa.ime.Predictor
import com.kk.shurufa.ime.WritingScene
import com.kk.shurufa.ime.ZhMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Fixed desktop-Rime top threes from c63d123. Replay the shipping menu, not a second
 * implementation of the scoring rules. Absolute wall time is intentionally not a CI gate. */
@RunWith(RobolectricTestRunner::class)
class AlgorithmReplayTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun rows(name: String) = requireNotNull(javaClass.getResourceAsStream("/typing/$name.tsv"))
        .bufferedReader().useLines { lines -> lines.map { it.split('\t') }.toList() }

    private fun drain() {
        val done = CountDownLatch(1)
        Background.run { done.countDown() }
        assertTrue(done.await(15, TimeUnit.SECONDS))
    }

    private fun loaded(): LocalMenu {
        val menu = LocalMenu(context, PinyinTones(context).apply { preload() })
        menu.preload()
        drain()
        assertTrue("The packaged correction index must be mappable", menu.ready)
        return menu
    }

    @Test fun wholeSpellingAndAbbreviations() {
        val menu = loaded()
        var gen = 0
        val groups = rows("pinyin").groupBy {
            when {
                it[0] == "原拼" -> "clean"
                it[0].endsWith("简拼") -> "short"
                else -> "slip"
            }
        }
        assertEquals(4026, groups.values.sumOf { it.size })
        for ((group, samples) in groups) {
            var old = 0
            var hits = 0
            var losses = 0
            var extraTaps = 0
            for ((_, _, raw, word, original) in samples) {
                val words = if (original == "-") emptyList() else original.split('|')
                val shown = menu.arrange(gen++, raw, raw, words to emptyList(), true, false).first
                assertEquals(raw, words.take(2), shown.take(words.take(2).size))
                for (i in 0 until minOf(3, shown.size)) {
                    val added = menu.corrected(i, raw) ?: continue
                    if (removedExtra(raw, added.spelling)) extraTaps++
                }
                if (word in words) old++
                if (word in shown.take(3)) hits++ else if (word in words) losses++
            }
            println("$group n=" + samples.size + " top3 $old -> $hits lost $losses extraTaps=$extraTaps")
            assertEquals(group, 0, losses)
            // None of these rows are extra taps. Guard against spurious insertions even
            // when the expected word would still have been in the first two positions.
            assertEquals(group, 0, extraTaps)
            if (group == "slip") {
                assertEquals(2240, samples.size)
                assertTrue(hits >= 1750)
            }
        }
    }

    @Test fun mappingIsStableAcrossExpansionAndContextPromotion() {
        val menu = loaded()
        val words = listOf("为按", "伟岸", "未按", "文件", "尾")
        val page = words to listOf("a", "b", "c", "d", "e")
        fun show(gen: Int, raw: String, preedit: String = raw, recover: Boolean = true) =
            menu.arrange(gen, raw, preedit, page, recover, true)
        val short = menu.arrange(1, "wejian", "we jian", words.take(3) to emptyList(), true, false)
        val expanded = show(1, "wejian")
        assertEquals(short.first, expanded.first.take(4))
        assertEquals(listOf("为按", "伟岸", "文件", "未按", "尾"), expanded.first)
        assertEquals(listOf("wen", "jian"), menu.corrected(2, "wejian")?.syllables)
        assertEquals(2, menu.original(3))
        assertEquals(4, menu.original(4))
        assertEquals(page, show(2, "we'jian"))
        assertEquals(page, show(3, "wejian", "为 jian"))
        assertEquals(page, show(4, "wejian", recover = false))
        menu.start(listOf("未按"))
        assertEquals(listOf("a", "c", "b", "d", "e"), show(5, "wejian").second)
        assertEquals(2, menu.original(1))
        assertEquals(1, menu.original(2))

        menu.clear()
        val grid = words.take(3) + List(297) { "候选" + it }
        menu.arrange(6, "wejian", "we jian", grid to emptyList(), true, false)
        val bar = menu.arrange(6, "wejian", "we jian", grid.take(20) to emptyList(), true, false)
        assertEquals(21, bar.first.size)
        assertEquals(253, menu.original(254))
        assertEquals(299, menu.original(300))
    }

    @Test fun measureNextWordsAndSwitchWritingScenes() {
        val memory = ZhMemory(context)
        val predictor = Predictor(context, memory)
        predictor.load()
        drain()
        var exact = 0
        var usable = 0
        var two = 0
        val samples = rows("next")
        assertEquals(617, samples.size)
        for ((before, word, rest) in samples) {
            val top = predictor.suggest(before, personal = false).take(3)
            if (word in top) exact++
            if (top.any { rest.startsWith(it) }) usable++
            if (top.any { it.length >= 2 && rest.startsWith(it) }) two++
        }
        println("next n=617 top3 exact=$exact prefix=$usable multiple=$two")
        assertTrue(exact >= 44 && usable >= 86 && two >= 25)
        assertEquals("有空吗", predictor.suggest("今天下午", scene = WritingScene.CHAT).first())
        assertEquals("纪要", predictor.suggest("会议", scene = WritingScene.DOCUMENT).first())
        assertTrue("下载" in predictor.suggest("输入法", scene = WritingScene.SEARCH).take(3))
        memory.learn("今天下午", "去机场")
        assertEquals("去机场", predictor.suggest("今天下午").first())
        assertTrue("去机场" !in predictor.suggest("今天下午", personal = false))
    }
}
