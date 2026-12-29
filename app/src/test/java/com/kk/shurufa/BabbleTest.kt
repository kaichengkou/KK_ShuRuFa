package com.kk.shurufa

import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.Babble
import com.kk.shurufa.ime.KayBabble
import com.kk.shurufa.ime.PinyinTones
import com.kk.shurufa.ime.SpeechText
import com.kk.shurufa.ime.Throat
import com.kk.shurufa.keyboard.Manner
import com.kk.shurufa.keyboard.SharkTalk
import com.kk.shurufa.keyboard.Wrap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/** 小K's 咿呀: the syllables a line is said as, when, at what pitch, and the sound of it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BabbleTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val tones = PinyinTones(ctx)

    private fun units(text: String) = Babble.units(text, Wrap.between(text)) { tones.reading(it) }
    private fun planOf(text: String, voice: Babble.Voice = Babble.Voice()) = Babble.plan(text, units(text), voice)
    private fun shapes(text: String) = units(text).map { Babble.shape(text[it.at], it.key) }

    @Test fun chineseIsSaidByItsReadingsAndPhrasesKnowTheirEnd() {
        val u = units("你好吗？我很好。")
        assertEquals(listOf("ni", "hao", "ma", "wo", "hen", "hao"), u.map { it.key })
        assertEquals(3, u[0].tone)
        assertEquals(listOf(0, 1, 2), u.take(3).map { it.pos })
        assertTrue(u.take(3).all { it.of == 3 && it.end == '？' })
        assertTrue(u.drop(3).all { it.of == 3 && it.end == '。' })
        assertTrue("吗 is said in passing", u[2].weak)
        // emoji and marks are silent; digits are said in Chinese; zzz is one long breath
        assertEquals(listOf("yi", "er"), units("1🙂2").map { it.key })
        assertEquals(1, units("zzz……").size)
    }

    @Test fun lettersAreSaidASyllableAVowelGroup() {
        assertEquals(listOf("he", "lo"), Babble.word("hello").map { it.second })
        assertEquals(listOf(0, 2), Babble.word("hello").map { it.first })
        assertEquals(2, Babble.word("привет").size)
        val p = planOf("Hi KK, привет!")
        assertTrue(p.units.size in 4..6)
        p.revealMs.toList().zipWithNext().forEach { (a, b) -> assertTrue("letters come out in order", a <= b) }
    }

    @Test fun aReadingIsAlwaysTheSameSyllableAndNeverItself() {
        val a = shapes("今天天气真好，明天天气也好。")
        assertEquals(a[1], a[2])                        // 天天
        assertEquals(a.subList(1, 4), a.subList(7, 10)) // 天天气
        val common = ctx.assets.open("data/common_chars.txt").bufferedReader().use { it.readText() }.take(2500)
        var said = 0
        val seen = HashSet<Babble.Shape>()
        for (c in common) {
            val key = tones.reading(c)?.first ?: continue
            val s = Babble.shape(c, key)
            seen += s
            if (s == Babble.real(key)) said++
        }
        assertTrue("$said characters can be made out", said < 45)
        assertTrue("${seen.size} different syllables", seen.size > 45)
        // a laugh, a sigh and its own name stay what they are
        assertEquals(Babble.Shape(Throat.On.H, Throat.Mouth.A), shapes("哈").single())
        assertEquals(Babble.Shape(Throat.On.K, Throat.Mouth.E, Throat.Mouth.I), shapes("小K")[1])
    }

    @Test fun nothingRudeComesOfIt() {
        val never = listOf(Throat.On.B to Throat.Mouth.I, Throat.On.J to Throat.Mouth.I, Throat.On.T to Throat.Mouth.A, Throat.On.N to Throat.Mouth.I,
            Throat.On.S to Throat.Mouth.I, Throat.On.SH to Throat.Mouth.A, Throat.On.G to Throat.Mouth.A, Throat.On.D to Throat.Mouth.I)
        assertTrue(Babble.OWN.none { it.on to it.mouth in never })
        assertEquals(Babble.OWN.size, Babble.OWN.toSet().size)
    }

    @Test fun theTextBreathesAtMarksAndTheVoiceFollowsIt() {
        val p = planOf("你好，小K在呢。")
        // the bubble waits after the comma
        assertTrue(p.revealMs[3] - p.revealMs[2] > 100)
        // each character shows as its syllable starts
        for (x in p.units) assertEquals(p.revealMs[x.unit.at].toDouble(), x.startMs, 1.0)
        p.units.zipWithNext().forEach { (a, b) -> assertTrue(b.startMs >= a.endMs - 1e-6) }
        assertTrue(p.totalMs > p.units.last().endMs)
        // nobody talks like a clock
        assertTrue(p.units.map { it.durationMs.toInt() }.distinct().size > 3)
    }

    @Test fun aQuestionEndsRisingAndAStatementFalling() {
        val q = planOf("你去吗？").units.last().curve
        val s = planOf("你去吗。").units.last().curve
        assertTrue(q.last() > s.last() * 1.15f)
        assertTrue("and rises within the syllable", q.last() > q.first())
        assertTrue(s.last() < s.first())
        // the mark that counts may come after others
        assertTrue(planOf("真的……？").units.last().curve.last() > planOf("真的……").units.last().curve.last() * 1.15f)
    }

    @Test fun thereIsATuneInItAndNoDroning() {
        for (line in listOf("今天想写点什么？", "话说，你知道空格键是整个键盘最宽的地方吗？", "碰个鳍！这边也摸一下？再碰一个。")) {
            val notes = planOf(line).units.map { it.curve[2] }
            assertTrue(line, notes.max() / notes.min() in 1.25f..3f)
            var same = 1; var most = 1
            notes.zipWithNext().forEach { (a, b) -> same = if (abs(a / b - 1) < .015f) same + 1 else 1; most = maxOf(most, same) }
            assertTrue("$line: $most the same", most <= 3)
        }
    }

    @Test fun thePitchThePaceAndTheMannerDoWhatTheySay() {
        val text = "你说你说你说你说"
        val pace = listOf(70, 100, 130).map { planOf(text, Babble.Voice(pace = it)).totalMs }
        assertTrue("$pace", pace[0] > pace[1] && pace[1] > pace[2])
        fun mean(v: Babble.Voice) = planOf(text, v).units.map { it.curve.average() }.average()
        assertEquals(2.0, mean(Babble.Voice(tune = 6)) / mean(Babble.Voice(tune = -6)), .05)
        assertTrue(mean(Babble.Voice(Babble.Timbre.BELL)) > mean(Babble.Voice()) && mean(Babble.Voice()) > mean(Babble.Voice(Babble.Timbre.SOFT)))
        // half asleep it is slow and low
        val drowsy = Babble.Voice(manner = Manner.DROWSY)
        assertTrue(planOf(text, drowsy).totalMs > pace[1] * 1.3 && mean(drowsy) < mean(Babble.Voice()))
        // what the page counts on before the voice is made
        for (m in Manner.entries) for (line in listOf("你好呀！我是小K，住在你的键盘里。今天想写点什么？", "嗯？到我值班了？醒了醒了……鳍还没醒。")) {
            val v = Babble.Voice(manner = m)
            assertTrue("$m ${Babble.about(line, v)} ${planOf(line, v).totalMs}", Babble.about(line, v) / planOf(line, v).totalMs.toDouble() in .7..1.1)
        }
    }

    @Test fun aLaughGoesDownAndAHeldSoundIsHeld() {
        val ha = planOf("哈哈哈！").units.map { it.curve[2] }
        assertTrue("$ha", ha[0] > ha[1] && ha[1] > ha[2])
        assertTrue(planOf("呀～").units.last().durationMs > planOf("呀。").units.last().durationMs * 1.8)
        assertTrue("a hum has its lips together", planOf("嗯哼").units.none { it.opens })
    }

    @Test fun itSoundsAndTheBubbleKeepsUp() {
        val p = planOf("你好呀，我是小K！")
        val pcm = Babble.render(p)
        assertEquals((p.totalMs * Babble.RATE / 1000).toDouble(), pcm.size.toDouble(), Babble.RATE / 100.0)
        assertTrue("not silent", pcm.count { abs(it.toInt()) > 2000 } > Babble.RATE / 10)
        assertTrue("nor clipped", pcm.maxOf { abs(it.toInt()) } < 31500)
        assertTrue("it starts and ends in silence", abs(pcm.first().toInt()) < 200 && abs(pcm.last().toInt()) < 400)
        assertTrue("the same line sounds the same", pcm.contentEquals(Babble.render(planOf("你好呀，我是小K！"))))
        // halfway the bubble shows part of the line, at the end all of it
        val half = KayBabble.at(p, p.revealMs.last() / 2, p.text.length)
        assertTrue(half.upto in 1 until p.text.length)
        assertEquals(p.text.length, KayBabble.at(p, p.totalMs, p.text.length).upto)
        assertTrue(Babble.render(planOf("……")).all { it.toInt() == 0 })
    }

    @Test fun theMouthMovesWithTheSounds() {
        val p = planOf("呀，啦啦。")
        val ya = p.units.first()
        assertTrue(KayBabble.at(p, ya.endMs.toLong() - 4, 5).let { it.voiced && it.open == true })
        assertTrue("shut in the pause", KayBabble.at(p, ya.endMs.toLong() + 4, 5).let { !it.voiced && it.open == false })
        for (u in p.units) if (u.opens) {
            assertTrue(KayBabble.at(p, u.opensMs.toLong() + 2, 5).open!!)
            if (u.opensMs - u.startMs > 6) assertTrue(!KayBabble.at(p, u.startMs.toLong() + 2, 5).open!!)
        }
        // following nextMs from one look to the next misses nothing
        var t = 0L; var looks = 0
        val seen = ArrayList<Boolean>()
        while (t < p.totalMs) { val n = KayBabble.at(p, t, 5); if (seen.lastOrNull() != n.open) seen += n.open!!; t += n.nextMs; looks++ }
        assertTrue("$looks looks", looks < 40 && seen.count { it } == 3)
    }

    @Test fun aSample() {
        val p = Prefs(ctx)
        val voice = KayBabble(ctx, p)
        val text = "你好呀！我是小K，住在你的键盘里。今天想写点什么？"
        val keys = listOf(Prefs.KAY_TIMBRE, Prefs.KAY_TUNE, Prefs.KAY_PACE)
        fun clear() = p.sp.edit().apply { keys.forEach { remove(it) } }.apply()
        clear()
        val plain = voice.make(text).second
        save("babble", plain)
        for (t in listOf("bell", "soft")) { p.put(Prefs.KAY_TIMBRE, t); save("babble_$t", voice.make(text).second.also { assertTrue(!it.contentEquals(plain)) }) }
        p.put(Prefs.KAY_TIMBRE, "a name of long ago"); assertTrue(plain.contentEquals(voice.make(text).second))
        clear()
        fun loud(x: ShortArray) = sqrt(x.filter { abs(it.toInt()) > 300 }.map { it.toDouble() * it }.average())
        val low = voice.make("嘀嘀咕咕……嘀嘀咕咕……没说你。", Manner.LOW).second
        assertTrue("to itself is quieter", loud(low) < loud(plain) * .75)
        assertNotEquals(0, loud(low).toInt())
        save("low", low)
        save("wake", voice.make("嗯？到我值班了？醒了醒了。鳍还没醒。", Manner.DROWSY).second)
        save("hum", voice.make("嗯哼哼～啦啦啦，嗯哼～", Manner.HUM).second)
        save("laugh", voice.make("嘿嘿。哈哈哈哈！").second)
        for (scene in SharkTalk.Scene.entries) {
            val (first, one) = voice.make(scene.first)
            val (second, two) = voice.make(scene.second)
            assertTrue(scene.name, first.units.isNotEmpty() && second.units.isNotEmpty())
            assertTrue(KayBabble.audible(one) && KayBabble.audible(two))
            assertTrue("${scene.name} ${first.totalMs} ${second.totalMs}", maxOf(first.totalMs, second.totalMs) < 5000L)
            save(scene.name.lowercase() + "-a", one)
            save(scene.name.lowercase() + "-b", two)
        }
        save("moon", voice.make(SharkTalk.Scene.MOON.first).second)
        save("happy", voice.make("碰个鳍！这边也摸一下？再碰一个。", Manner.BRIGHT).second)
        save("night", voice.make("晚安啦，明天见。", Manner.LOW).second)
        save("mixed", voice.make("Hi KK，доброе утро！早啊。").second)
    }

    private fun save(name: String, pcm: ShortArray) {
        File("build/screens").mkdirs()
        val data = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { b -> pcm.forEach { b.putShort(it) } }.array()
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + data.size).put("WAVE".toByteArray()).put("fmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(Babble.RATE).putInt(Babble.RATE * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(data.size)
        val bytes = h.array() + data
        File("build/screens/$name.wav").writeBytes(bytes)
        assertEquals(Babble.RATE to pcm.size, SpeechText.readWav(bytes)!!.let { it.second to it.first.size })
    }
}
