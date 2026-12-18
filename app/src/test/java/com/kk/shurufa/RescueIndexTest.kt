package com.kk.shurufa

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.RescueIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
class RescueIndexTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val index = context.assets.open("rescue.kki").use {
        RescueIndex(ByteBuffer.wrap(it.readBytes()))
    }

    @Test fun missingLetterAtEveryPositionOfALongReading() {
        val target = RescueIndex.Match("输入方法", listOf("shu", "ru", "fang", "fa"))
        for (i in target.spelling.indices) {
            val raw = target.spelling.removeRange(i, i + 1)
            assertEquals(raw, target, index.recover(raw))
        }
        // The two equivalent insertion sites at the syllable boundary share one probe.
        assertEquals("中国人", index.recover("zhonguoren")?.word)
    }

    @Test fun neighbouringExtraTapIsALastResort() {
        val file = RescueIndex.Match("文件", listOf("wen", "jian"))
        assertEquals(file, index.recover("wqenjian"))
        assertEquals(file, index.recover("wehnjian"))
        assertNull(index.recover("wpenjian")) // p is far from both w and e
        assertNull(index.recover("mnihao")) // keep leading and trailing initials
        assertNull(index.recover("nihaop"))
        assertEquals("你也好", index.recover("niyhao")?.word) // don't drop y for 你好
    }

    /** Exhaust every interior gap and every neighbour of either side. Each distinct
     * extra tap has one position because repeated letters are excluded. This measures
     * dictionary recovery only. There are no frozen Rime menus for the synthetic rows. */
    @Test fun replayExtraTaps() {
        var samples = 0
        var offered = 0
        var spellings = 0
        var words = 0
        val source = requireNotNull(javaClass.getResourceAsStream("/typing/pinyin.tsv"))
        source.bufferedReader().useLines { lines ->
            for (row in lines) {
                if (!row.startsWith("原拼\t")) continue
                val (_, py, _, target) = row.split('\t')
                for (i in 1 until py.length) {
                    val left = py[i - 1]
                    val right = py[i]
                    for (c in 'a'..'z') {
                        if (c == left || c == right) continue
                        if (!RescueIndex.neighbours(c, left) && !RescueIndex.neighbours(c, right)) continue
                        val raw = py.substring(0, i) + c + py.substring(i)
                        samples++
                        val match = index.recover(raw) ?: continue
                        if (!removedExtra(raw, match.spelling)) continue
                        offered++
                        if (match.spelling == py) spellings++
                        if (match.word == target) words++
                    }
                }
            }
        }
        println("Extra taps n=$samples fallback=$offered spelling=$spellings word=$words wrongSpelling=" +
            (offered - spellings))
        assertEquals(22996, samples)
        assertTrue(words >= 19500)
        assertTrue(offered - spellings < 150)
    }

    @Test fun keepExactSpellingsAndRespectKeyEdges() {
        assertNull(index.recover("wenjian"))
        assertNull(index.recover("weijian"))
        assertNull(index.recover("wen'jian"))
        assertNull(index.recover("shurufangfaa"))
        assertEquals("文件", index.recover("wejnian")?.word)
        assertEquals("文件", index.recover("wennjian")?.word)
        assertEquals("给我", index.recover("giwo")?.word)
        assertEquals("比我", index.recover("giwo", charArrayOf('b'))?.word)
    }
}

/** Distinguish the new fallback from the original repeated-key repair. */
internal fun removedExtra(raw: String, spelling: String): Boolean =
    raw.length == spelling.length + 1 && (1 until raw.lastIndex).any { i ->
        raw[i] != raw[i - 1] && raw[i] != raw[i + 1] && raw.removeRange(i, i + 1) == spelling
    }
