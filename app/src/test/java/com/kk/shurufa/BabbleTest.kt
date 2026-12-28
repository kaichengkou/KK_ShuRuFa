package com.kk.shurufa

import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.Babble
import com.kk.shurufa.ime.BabbleBank
import com.kk.shurufa.ime.KayBabble
import com.kk.shurufa.ime.PinyinTones
import com.kk.shurufa.keyboard.SharkTalk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** 小K's 咿呀: the syllables a line is said as, when, at what pitch, and the sound of it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BabbleTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val tones = PinyinTones(ctx)

    @Test fun chineseIsSaidByItsReadingsAndPhrasesKnowTheirEnd() {
        val u = Babble.units("你好吗？我很好。") { tones.reading(it) }
        assertEquals(listOf("ni", "hao", "ma", "wo", "hen", "hao"), u.map { it.key })
        assertEquals(3, u[0].tone)
        assertEquals(listOf(0, 1, 2), u.take(3).map { it.pos })
        assertTrue(u.take(3).all { it.of == 3 && it.end == '？' })
        assertTrue(u.drop(3).all { it.of == 3 && it.end == '。' })
        assertTrue("吗 is a little word, the first to go", u[2].weak)
        // emoji and marks are silent; digits are said in Chinese
        assertEquals(listOf("yi", "er"), Babble.units("1🙂2") { tones.reading(it) }.map { it.key })
    }

    @Test fun lettersAreSaidASyllableAVowelGroup() {
        assertEquals(listOf("he", "lo"), Babble.word("hello").map { it.second })
        assertEquals(listOf(0, 2), Babble.word("hello").map { it.first })
        assertEquals(2, Babble.word("привет").size)
        val all = BabbleBank.keys(tones, ctx)
        val u = Babble.resolve(Babble.units("Hi KK, привет!") { tones.reading(it) }) { it in all }
        assertTrue(u.joinToString { it.key }, u.all { it.key in all })
    }

    private fun planOf(text: String, voice: Babble.Voice = Babble.Voice()): Babble.Plan {
        val bank = BabbleBank.sounds(ctx, BabbleBank.keys(tones, ctx))
        val units = Babble.resolve(Babble.units(text) { tones.reading(it) }) { it in bank.units }
        return Babble.plan(text, units, voice, { bank.length(it) }, { bank.hz(it) })
    }

    @Test fun theTextBreathesAtMarksAndTheVoiceFollowsIt() {
        val p = planOf("你好，小K在呢。")
        // the bubble waits after the comma
        assertTrue(p.revealMs[3] - p.revealMs[2] > p.revealMs[2] - p.revealMs[1] * 2)
        // no unit starts before its character shows, even with a short beat for a weak word
        for (x in p.units) assertTrue(x.startMs >= p.revealMs[x.unit.at])
        p.units.zipWithNext().forEach { (a, b) -> assertTrue(b.startMs - a.startMs >= 830.0 / Babble.DEFAULT_SPEED - 1e-6) }
        assertTrue(p.totalMs >= p.units.last().startMs)
    }

    @Test fun farBehindItDropsWhatMattersLeast() {
        val text = "的".repeat(80) + "好。"
        val p = planOf(text)
        assertTrue("weak characters were dropped", p.units.size < 80)
        assertTrue("the phrase's end is always said", p.units.any { it.unit.at == 80 })
    }

    @Test fun aQuestionEndsRising() {
        val q = planOf("你去吗？").units.last().curve
        val s = planOf("你去吗。").units.last().curve
        assertTrue(q.last() > s.last() * 1.15f)
        assertTrue("and rises within the syllable", q.last() > q.first())
    }

    @Test fun aQuestionCanFollowSeveralPausesAndAFastVoiceKeepsItsPace() {
        val ask = planOf("真的……？")
        val flat = planOf("真的……")
        assertTrue(ask.units.last().curve.last() > flat.units.last().curve.last() * 1.15f)
        assertTrue(ask.totalMs - flat.totalMs < 120L)
        val pace = listOf(8f, 10f, 14f, 18f).map {
            planOf("你说你说你说你说", Babble.Voice(560f, it))
        }
        pace.zipWithNext().forEach { (slow, fast) ->
            assertTrue(slow.revealMs.last() > fast.revealMs.last())
            assertTrue(slow.totalMs > fast.totalMs)
        }
    }

    @Test fun itSoundsAndTheBubbleKeepsUp() {
        val p = planOf("你好呀，我是小K！")
        val bank = BabbleBank.sounds(ctx, p.units.map { it.unit.key }.toSet())
        val pcm = Babble.render(p, bank, bank.rate)
        assertEquals((p.totalMs * bank.rate / 1000).toDouble(), pcm.size.toDouble(), bank.rate / 100.0)
        assertTrue("not silent", pcm.count { abs(it.toInt()) > 2000 } > bank.rate / 10)
        // halfway the bubble shows part of the line, at the end all of it
        val half = KayBabble.at(p, p.revealMs.last() / 2, p.text.length)
        assertTrue(half.upto in 1 until p.text.length)
        assertEquals(p.text.length, KayBabble.at(p, p.totalMs, p.text.length).upto)
    }

    @Test fun pitchAndTrimOfAPhoneSyllable() {
        val rate = 22050
        val voice = FloatArray(rate / 4) { i -> if (i < rate / 20) 0f else (.5 * sin(2 * PI * 220 * i / rate)).toFloat() }
        val unit = Babble.trimUnit(voice, rate)!!
        assertTrue("the silence before it is cut", abs(unit[2]) < .05f && unit.size <= (Babble.UNIT_SEC * rate).toInt())
        val hz = Babble.pitchOf(unit, rate)!!
        assertEquals(220f, hz, 4f)
    }

    @Test fun packedBankCoversEveryReadingAndRetainsVowelContrast() {
        val all = BabbleBank.keys(tones, ctx)
        val sounds = BabbleBank.sounds(ctx, all)
        assertTrue(sounds.units.values.all { it.hz == 510f && it.pcm.any { x -> abs(x) > .075f } })
        assertTrue(sounds.units.values.map { it.pcm.size }.distinct().size > 20)
        val endings = BabbleBank.sounds(ctx, setOf("ha", "hao", "han", "hai"))
        assertTrue(endings.units.values.map { it.pcm.contentHashCode() }.distinct().size == 4)
    }

    @Test fun malformedOrSilentBankIsRejected() {
        val asset = ctx.assets.open("data/kay.sound").use { it.readBytes() }
        for (invalid in listOf(asset.copyOf(64), asset.copyOf(asset.size - 1),
            asset.copyOf().apply { fill(0, 124) }, asset.copyOf().apply { this[3] = 0 })) {
            assertTrue(runCatching { BabbleBank.Grains(invalid) }.isFailure)
        }
    }

    @Test fun voiceActivityMatchesTheSoundNotAFixedWindow() {
        for (pitch in listOf(150f, 510f, 700f)) {
            val p = planOf("海？", Babble.Voice(pitch))
            val sound = p.units.single()
            assertTrue(KayBabble.at(p, sound.durationMs.toLong() - 3, 2).voiced)
            assertTrue(!KayBabble.at(p, sound.durationMs.toLong() + 2, 2).voiced)
            assertTrue(p.totalMs > sound.durationMs)
        }
    }

    @Test fun aSample() {
        val p = Prefs(ctx)
        val voice = KayBabble(ctx, p)
        val original = listOf(Prefs.KAY_PITCH, Prefs.KAY_TALK_SPEED).associateWith { p.sp.all[it] as? Int }
        val text = "你好呀！我是小K，住在你的键盘里。今天想写点什么？"
        try {
            p.sp.edit().remove(Prefs.KAY_PITCH).remove(Prefs.KAY_TALK_SPEED).apply()
            val untouched = voice.make(text).second
            save("babble", untouched)
            p.put(Prefs.KAY_PITCH, Babble.DEFAULT_HZ)
            p.put(Prefs.KAY_TALK_SPEED, Babble.DEFAULT_SPEED)
            assertTrue(untouched.contentEquals(voice.make(text).second))
            save("wake", voice.make("嗯？到我值班了？醒了醒了。鳍还没醒。").second)
            for (scene in SharkTalk.Scene.entries) {
                val (first, one) = voice.make(scene.first)
                val (second, two) = voice.make(scene.second)
                assertTrue(scene.name, first.units.isNotEmpty() && second.units.isNotEmpty())
                assertTrue(KayBabble.audible(one) && KayBabble.audible(two))
                assertTrue(maxOf(first.totalMs, second.totalMs) < 4000L)
                save(scene.name.lowercase() + "-a", one)
                save(scene.name.lowercase() + "-b", two)
            }
            save("moon", voice.make(SharkTalk.Scene.MOON.first).second)
            save("happy", voice.make("碰个鳍！这边也摸一下？再碰一个。").second)
            save("night", voice.make("晚安啦，明天见。").second)
            save("mixed", voice.make("Hi KK，доброе утро！早啊。").second)
            p.put(Prefs.KAY_PITCH, 390)
            p.put(Prefs.KAY_TALK_SPEED, 13)
            save("upgraded", voice.make(text).second)
            assertTrue(p.kayPitch == 390 && p.kayTalkSpeed == 13)
        } finally {
            original.forEach { (k, v) -> if (v == null) p.sp.edit().remove(k).apply() else p.put(k, v) }
        }
    }

    private fun save(name: String, pcm: ShortArray) {
        File("build/screens").mkdirs()
        val data = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { b -> pcm.forEach { b.putShort(it) } }.array()
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + data.size).put("WAVE".toByteArray()).put("fmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(BabbleBank.RATE).putInt(BabbleBank.RATE * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(data.size)
        File("build/screens/$name.wav").writeBytes(h.array() + data)
        // and it reads back as the bank reads a phone's syllable
        val (back, rate) = BabbleBank.readWav(File("build/screens/$name.wav"))!!
        assertEquals(BabbleBank.RATE, rate)
        assertEquals(pcm.size, back.size)
    }
}
