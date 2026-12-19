package com.kk.shurufa

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.Background
import com.kk.shurufa.ime.MixedLexicon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class MixedLexiconTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun drain() {
        val done = CountDownLatch(1)
        Background.run { done.countDown() }
        assertTrue(done.await(10, TimeUnit.SECONDS))
    }

    private fun loaded(): MixedLexicon = MixedLexicon(context).apply {
        assertFalse(ready)
        assertNull(lookup("github", true, true))
        load()
        drain()
        assertTrue(ready)
    }

    @Test fun exactCaseAndIndependentLanguageSwitches() {
        val mixed = loaded()
        for (word in "InSe LaTeX GitHub OpenAI Python Android ChatGPT DFT iOS Git Tom Alice hello thanks".split(' ')) {
            assertEquals(word to "英", mixed.lookup(word.lowercase(), true, true))
            assertNull(mixed.lookup(word.lowercase(), false, true))
        }
        for ((key, word) in mapOf("ghbdtn" to "привет", "vjcrdf" to "Москва", "fylhtq" to "Андрей",
            "spasibo" to "спасибо", "horosho" to "хорошо", "privet" to "привет")) {
            assertEquals(word to "俄", mixed.lookup(key, true, true))
            assertNull(mixed.lookup(key, true, false))
        }
        assertEquals("Ivan" to "英", mixed.lookup("ivan", true, true))
        assertEquals("Иван" to "俄", mixed.lookup("ivan", false, true))
        assertNull(mixed.lookup("ivan", false, false))
    }

    @Test fun noPartialMatchesOrOrdinaryPinyinCollisions() {
        val mixed = loaded()
        for (key in listOf("", "hi", "aa", "githu", "ghbdt", "GitHub", "github1", "ni'hao", "привет", "hello-world",
            "ling", "long", "song", "chang", "change", "data", "mail", "chaos", "nihao", "beijing", "women", "shanghai")) {
            assertNull(key, mixed.lookup(key, true, true))
        }
        val rows = requireNotNull(javaClass.getResourceAsStream("/typing/pinyin.tsv"))
            .bufferedReader().useLines { lines -> lines.map { it.split('\t') }.toList() }
        assertEquals(4026, rows.size)
        val overlaps = rows.filter { mixed.lookup(it[2], true, true) != null }
        // "turn" is both an English word and a missing-key typo for "turan".
        assertTrue(overlaps.all { it[0] == "漏键" && it[2] == "turn" })
        assertTrue(context.assets.open("data/mixed_words.txt").use { it.readBytes().size } < 160 * 1024)
    }

    @Test fun trimDropsQueuedAndLoadedTablesAndAllowsReload() {
        val mixed = MixedLexicon(context)
        val gate = CountDownLatch(1)
        Background.run { gate.await(10, TimeUnit.SECONDS) }
        try {
            repeat(10) { mixed.load() }
            mixed.trim()
        } finally { gate.countDown() }
        drain()
        assertFalse(mixed.ready)
        mixed.load()
        drain()
        assertEquals("GitHub" to "英", mixed.lookup("github", true, false))
        mixed.trim()
        assertFalse(mixed.ready)
        assertNull(mixed.lookup("github", true, false))
    }
}
