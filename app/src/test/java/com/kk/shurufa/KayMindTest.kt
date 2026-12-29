package com.kk.shurufa

import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.keyboard.KayMemory
import com.kk.shurufa.keyboard.KayMind
import com.kk.shurufa.keyboard.Script
import com.kk.shurufa.keyboard.SharkAsk
import com.kk.shurufa.keyboard.SharkDays
import com.kk.shurufa.keyboard.SharkTalk
import com.kk.shurufa.keyboard.Speech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

/** What 小K says first and next, and the little it keeps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KayMindTest {
    private val prefs = Prefs(ApplicationProvider.getApplicationContext())
    private val today = LocalDate.now()
    private val memory = KayMemory(prefs)

    @Before fun fresh() { prefs.state.edit().clear().putString(Prefs.KAY_BORN, "2026-10-01").commit() }

    private fun mind(seed: Long = 1) = KayMind(prefs, memory, java.util.Random(seed)).apply { entered() }
    private fun now(hour: Int = 14, day: LocalDate = today, private: Boolean = false, line: String = "", typed: Int = 0, talks: Int = 0) =
        KayMind.Moment(hour, day, private, line, emptyList(), typed, talks)
    private fun plain(list: Collection<String>) = list.flatMap { it.split('|') }.map { Script.of(it).text }.toSet()
    private fun Speech.words() = says.map { it.text }
    private fun lastOpened(daysAgo: Long) {
        val at = today.minusDays(daysAgo).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        prefs.state.edit().putLong("kay_home_last_open", at).commit()
    }

    @Test fun theFirstWordsFitHowLongYouWereGone() {
        // the line of the day comes first, once
        assertEquals("早，水温刚好", mind().opener(now(line = "早，水温刚好")).words().single())
        assertTrue("早，水温刚好" !in mind().opener(now(line = "早，水温刚好")).words())
        lastOpened(4)
        assertTrue(mind().opener(now()).words().first() in plain(SharkTalk.AWAY))
        lastOpened(40)
        assertTrue(mind().opener(now()).words().first() in plain(SharkTalk.LONG_AWAY))
        // back at once: no story from the start
        assertTrue(mind().opener(now()).words().first() in plain(SharkTalk.AGAIN))
        assertTrue(mind(3).opener(now(hour = 2)).words().first() in plain(SharkTalk.NIGHT))
    }

    @Test fun itNoticesTheFifthVisitOfADay() {
        prefs.state.edit().putString("kay_visits", "$today|4").putLong("kay_home_last_open", System.currentTimeMillis() - 600_000L).commit()
        assertEquals(plain(listOf(SharkTalk.VISITS.getValue(5))), mind().opener(now()).words().toSet())
        // another day counts from one again
        prefs.state.edit().putString("kay_visits", "${today.minusDays(1)}|4").commit()
        assertEquals(1, memory.visit().times)
    }

    @Test fun itsDayIsToldInOrderAndEachPartOnce() {
        val seed = SharkDays.seed(prefs)
        val story = SharkDays.on(today, seed)
        fun told(hour: Int): List<String> {
            val m = mind(hour.toLong())
            val out = ArrayList<String>()
            repeat(12) { out += m.idle(now(hour)).words() }
            return out
        }
        val noon = told(12)
        assertEquals("said once", 1, noon.count { it == Script.of(story.parts[1].substringBefore('|')).text })
        assertTrue("what it is about, for who missed the morning", Script.of(story.so).text in noon)
        assertFalse("the evening has not come", Script.of(story.parts[3].substringBefore('|')).text in noon)
        val evening = told(20)
        assertTrue(Script.of(story.parts[3].substringBefore('|')).text in evening)
        assertFalse("known by now", Script.of(story.so).text in evening)
    }

    @Test fun anAnswerComesUpOnceAnotherDay() {
        val ask = SharkAsk.of("snack")!!
        mind().answer(now(), ask, 0)
        val later = plain(listOf(ask.options[0].later))
        fun hears(day: LocalDate): Int {
            var n = 0
            for (seed in 0L until 12L) { val m = mind(seed); repeat(6) { if (m.idle(now(day = day)).words().any { w -> w in later }) n++ } }
            return n
        }
        assertEquals("not on the same day", 0, hears(today))
        assertEquals("once", 1, hears(today.plusDays(1)))
        assertEquals("and never again", 0, hears(today.plusDays(2)))
    }

    @Test fun itDoesNotAskTwiceInAMonthNorTwiceAVisit() {
        val asked = ArrayList<String>()
        for (seed in 0L until 60L) {
            val m = mind(seed); var visit = 0
            repeat(14) { m.idle(now(hour = 18)).says.mapNotNull { it.ask }.forEach { a -> visit++; asked += a.id; m.answer(now(hour = 18), a, a.options.lastIndex) } }
            assertTrue("$visit in one visit", visit <= 1)
        }
        val kept = memory.answers().map { it.ask }
        assertTrue(asked.isNotEmpty())
        for (id in kept) assertEquals("$id once a month", 1, asked.count { it == id })
        // at night and in private fields it does not ask at all
        for (seed in 0L until 30L) { val m = mind(seed); repeat(10) { assertTrue(m.idle(now(hour = 3)).says.none { it.ask != null }) } }
        for (seed in 0L until 30L) { val m = mind(seed); repeat(10) { assertTrue(m.idle(now(private = true)).says.none { it.ask != null }) } }
    }

    @Test fun aPrivateFieldLeavesNothingBehind() {
        val before = prefs.state.all.toMap()
        val m = mind()
        m.opener(now(private = true, line = "早", typed = 5000))
        repeat(20) { m.idle(now(private = true, typed = 5000)); m.poked(now(private = true), null, false) }
        m.answer(now(private = true), SharkAsk.of("curtain")!!, 0)
        m.fortune(now(private = true), true)
        assertEquals(before, prefs.state.all.toMap())
    }

    @Test fun patsAndTypingAreNoticed() {
        prefs.state.edit().putInt("kay_pats", 99).commit()
        assertEquals(plain(listOf(SharkTalk.PATS.getValue(100))), mind().poked(now(), null, false).words().toSet())
        val typed = plain(SharkTalk.TYPED.map { it.second })
        fun hears(n: Int): Int { var k = 0; for (seed in 0L until 10L) { val m = mind(seed); repeat(8) { if (m.idle(now(typed = n)).words().any { it in typed }) k++ } }; return k }
        assertEquals(0, hears(500)); assertEquals(1, hears(1500)); assertEquals("not again until much more", 0, hears(1800)); assertEquals(1, hears(3200))
    }

    @Test fun oneFortuneADay() {
        val m = mind()
        val first = m.fortune(now(), true)
        assertEquals(SharkTalk.DRAWING, first.words().first())
        val said = first.words().last().substringAfter("：")
        assertTrue(m.fortune(now(), true).words().single().let { "今天已经抽过啦" in it && said in it })
        assertEquals(SharkTalk.DRAWING, m.fortune(now(day = today.plusDays(1)), true).words().first())
    }

    @Test fun forgettingIsComplete() {
        memory.answered("curtain", 1); memory.patted(); memory.visit(); memory.hear(today, 1); memory.typedTold(today, 1000)
        memory.forget()
        assertEquals(setOf(Prefs.KAY_BORN), prefs.state.all.keys)
    }
}
