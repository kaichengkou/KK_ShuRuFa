package com.kk.shurufa

import com.kk.shurufa.keyboard.Cadence
import com.kk.shurufa.keyboard.Script
import com.kk.shurufa.keyboard.SharkAsk
import com.kk.shurufa.keyboard.SharkDays
import com.kk.shurufa.keyboard.SharkTalk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 小K's lines as they are written: every face is one it can make, no markup shows, nothing is too long. */
class SharkTalkTest {
    private val mark = Regex("\\{([^}]*)\\}")

    @Test fun everyLineCanBePlayed() {
        val all = SharkTalk.written()
        assertTrue("plenty to say: ${all.size}", all.size > 400)
        for (raw in all) {
            for (m in mark.findAll(raw)) assertTrue("$raw: ${m.value}", m.groupValues[1] in Script.FACES)
            for (part in raw.split('|')) {
                val s = Script.of(part)
                assertFalse(raw, s.text.any { it in "{}|" })
                assertTrue("$raw is empty in part", s.text.isNotBlank())
                assertTrue("too long for the bubble: ${s.text}", s.text.length <= 30)
                assertTrue(raw, s.cues.zipWithNext().all { (a, b) -> a.at <= b.at })
                assertTrue(raw, s.cues.all { it.at < s.text.length })
            }
        }
    }

    @Test fun aFaceGoesWithItsWords() {
        val s = Script.of("{happy}螺丝找着了。{hide}一直被我坐着。")
        assertEquals("螺丝找着了。一直被我坐着。", s.text)
        assertEquals("happy", s.faceAt(0)); assertEquals("happy", s.faceAt(6)); assertEquals("hide", s.faceAt(7)); assertEquals("hide", s.faceAt(13))
        assertNull(Script.of("我先{up}看看").faceAt(1))
        // a line nobody marked, from an AI say, has faces too
        val read = Script.of("今天的浪有点困。谁在敲门？")
        assertEquals("shut", read.faceAt(3)); assertEquals("up", read.faceAt(12))
    }

    @Test fun aSceneIsPlainWordsForTheChat() {
        for (s in SharkTalk.Scene.entries) assertFalse(s.name, (s.first + s.second).any { it in "{}|" })
    }

    @Test fun talkingHasARhythm() {
        val t = Cadence.times("嗯，好。走吧")
        assertEquals(0L, t[0])
        assertTrue("a breath after a comma", t[2] - t[1] > 150)
        assertTrue("a longer one after a sentence", t[4] - t[3] > t[2] - t[1])
        assertTrue(t.toList().zipWithNext().all { (a, b) -> b >= a })
        assertTrue(Cadence.length("Спокойной ночи") < Cadence.length("一二三四五六七八九十一二三四"))
        assertEquals(0L, Cadence.length(""))
    }

    @Test fun everyDayItIsBusyWithSomethingElse() {
        for (seed in listOf(0L, 7L, 123456L, -99L)) {
            val from = LocalDate.of(2026, 12, 1)
            val days = (0L until 400L).map { SharkDays.on(from.plusDays(it), seed).id }
            assertTrue("not twice running ($seed)", days.zipWithNext().all { (a, b) -> a != b })
            // within a round each comes once
            val n = SharkDays.ALL.size
            val start = (0 until n).first { Math.floorMod(from.plusDays(it.toLong()).toEpochDay(), n.toLong()) == 0L }
            for (r in 0 until 3) assertEquals(n, days.subList(start + r * n, start + (r + 1) * n).toSet().size)
        }
        assertEquals(SharkDays.ALL.size, SharkDays.ALL.map { it.id }.toSet().size)
        for (s in SharkDays.ALL) assertTrue(s.aside, s.aside.length <= 12)
        // the small hours still belong to the evening before
        val d = LocalDate.of(2027, 1, 5)
        assertEquals(d.minusDays(1), SharkDays.dayOf(d, 2)); assertEquals(d, SharkDays.dayOf(d, 5)); assertEquals(3, SharkDays.part(2))
        val sofar = SharkDays.sofar(d, 12, 7L)
        assertTrue(sofar, sofar.startsWith(SharkDays.on(d, 7L).what) && sofar.none { it in "{}|" })
        assertTrue("the evening has not happened yet", Script.of(SharkDays.on(d, 7L).parts[3].substringBefore('|')).text !in sofar)
    }

    @Test fun askingIsShortAndCanBeLeftOpen() {
        assertEquals(SharkAsk.ALL.size, SharkAsk.ALL.map { it.id }.toSet().size)
        for (a in SharkAsk.ALL) {
            assertTrue(a.id, a.options.size in 1..3)
            assertTrue(a.id, a.options.all { it.label.length <= 4 && (it.reply.isNotEmpty() || it.act != null) })
            assertTrue(a.id, a.alone.isNotEmpty())
        }
        assertNull("how somebody is stays between the two of them", SharkAsk.of("today")!!.options.firstOrNull { it.tell != null })
    }
}
