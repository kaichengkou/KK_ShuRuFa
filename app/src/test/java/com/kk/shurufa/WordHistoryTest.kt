package com.kk.shurufa

import com.kk.shurufa.ime.WordHistory
import com.kk.shurufa.ime.TsvIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.YearMonth

class WordHistoryTest {
    @Test fun wordScoresAndFormsAreIdenticalAcrossCheckoutLineEndings() {
        for (sep in listOf("\n", "\r\n")) {
            val t = TsvIndex(listOf("hello\t200", "help\t180\tHelp", "привет\t195").joinToString(sep).toByteArray())
            assertEquals("200", t["hello"])
            assertEquals("195", t["привет"])
            val row = mutableListOf<String>()
            t.prefix("hel", 3) { _, value -> row += value }
            assertEquals(listOf("200", "180\tHelp"), row)
        }
    }

    @Test fun rowAndContextLimitsProtectHabitsAndFreshTies() {
        val h = WordHistory()
        repeat(WordHistory.MAX_CONTEXTS) { h.pair("name$it", "rare") }
        h.pair("name0", "often", 20)
        h.pair("new", "word")
        assertEquals(WordHistory.MAX_CONTEXTS, h.after.size)
        assertFalse("name1" in h.after)
        repeat(1000) { h.pair("name0", "word$it") }
        val row = h.after.getValue("name0")
        assertEquals(WordHistory.MAX_FOLLOWERS, row.size)
        assertEquals(20, row["often"])
        assertTrue("word999" in row)
        assertFalse("word0" in row)
        val copy = h.snapshot()
        h.forget("often")
        assertTrue("often" in copy.after.getValue("name0"))
        assertFalse("often" in h.after.getValue("name0"))
    }

    @Test fun boundsAlsoApplyWhenOpeningALegacyWordBook() {
        val f = File.createTempFile("kk-words", ".tsv")
        try {
            f.bufferedWriter().use { writer ->
                writer.appendLine("t\t${YearMonth.now()}")
                for (ch in 'a'..'z') writer.appendLine("w\tname$ch\t3")
                for (ch in 'a'..'z') writer.appendLine("b\thello\tname$ch\t1")
                writer.appendLine("b\t@private\tnamez\t1")
                writer.appendLine("w\tsample\t-9")
                writer.appendLine("f\tnamez\tinvalid")
            }
            val h = WordHistory.read(f, "en")
            assertTrue(h.changed)
            assertEquals(WordHistory.MAX_FOLLOWERS, h.after.getValue("hello").size)
            assertTrue("namez" in h.after.getValue("hello"))
            assertFalse("@private" in h.after)
            assertFalse("sample" in h.used)
            assertTrue(h.forms.isEmpty())
            h.write(f)
            assertEquals(h.after, WordHistory.read(f, "en").after)
        } finally { f.delete() }
    }
}
