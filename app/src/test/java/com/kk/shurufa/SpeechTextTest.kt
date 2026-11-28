package com.kk.shurufa

import com.kk.shurufa.ime.SpeechText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 小K's spoken words line up with its written ones. */
class SpeechTextTest {
    @Test fun piecesCoverTheTextAndEndAtPauses() {
        val s = "你好呀！今天想聊点什么？我在呢……(｡･ω･｡)ﾉ"
        val ps = SpeechText.pieces(s)
        assertEquals(0, ps.first().first)
        assertEquals(s.length - 1, ps.last().last)
        for (i in 1 until ps.size) assertEquals(ps[i - 1].last + 1, ps[i].first)
        assertEquals("你好呀！", s.substring(ps[0].first, ps[0].last + 1))
        // the kaomoji has nothing to say: it rides with the piece before it
        assertTrue(s.substring(ps.last().first, ps.last().last + 1).startsWith("我在呢"))
    }

    @Test fun longPiecesAreCut() {
        val s = "a".repeat(10) + " " + "b".repeat(200)
        assertTrue(SpeechText.pieces(s).all { it.count() <= 61 })
    }

    @Test fun kaomojiAreNotSpelledOut() {
        val s = "好的(ﾟдﾟ)!ω"
        val said = SpeechText.said(s, s.indices)
        assertFalse(said.contains('д'))
        assertFalse(said.contains('ω'))
        assertTrue(said.startsWith("好的"))
        assertEquals(s.length, said.length)
        // a Russian word is said
        assertEquals("акула", SpeechText.said("акула", 0..4))
    }

    @Test fun languages() {
        assertEquals("zh", SpeechText.language("我在学俄语 акула"))
        assertEquals("ru", SpeechText.language("Привет, как дела"))
        assertEquals("en", SpeechText.language("hello there"))
    }

    @Test fun charactersLightUpAsTheyAreSaid() {
        val s = "你好，hi。"
        // piece one: 你好， voiced from frame 100 to 300, ends at 400; piece two: hi。 from 450 to 550
        val a = SpeechText.Seg(0, 3, 100, 300, 400, s)
        val b = SpeechText.Seg(3, 6, 450, 550, 600, s)
        val segs = listOf(a, b)
        assertEquals(0, SpeechText.at(segs, 50)!!.upto)            // not yet
        assertFalse(SpeechText.at(segs, 50)!!.voiced)
        assertEquals(100L, SpeechText.at(segs, 50)!!.next)
        assertEquals(1, SpeechText.at(segs, 120)!!.upto)           // 你
        assertEquals(200L, SpeechText.at(segs, 120)!!.next)        // 好 starts halfway
        assertTrue(SpeechText.at(segs, 120)!!.voiced)
        assertEquals(2, SpeechText.at(segs, 250)!!.upto)
        assertEquals(3, SpeechText.at(segs, 350)!!.upto)           // the pause: the comma said
        assertEquals(5, SpeechText.at(segs, 520)!!.upto)           // h and i
        assertEquals(6, SpeechText.at(segs, 590)!!.upto)
        assertEquals(6, SpeechText.at(segs, 9999)!!.upto)          // all said
    }

    @Test fun readsWavAndFindsTheVoice() {
        val pcm = ShortArray(1000) { i -> if (i in 300..700) (if (i % 2 == 0) 8000 else -8000).toShort() else 0 }
        val bytes = java.io.ByteArrayOutputStream().apply {
            fun i32(v: Int) { write(v and 0xff); write(v shr 8 and 0xff); write(v shr 16 and 0xff); write(v shr 24 and 0xff) }
            fun i16(v: Int) { write(v and 0xff); write(v shr 8 and 0xff) }
            write("RIFF".toByteArray()); i32(36 + pcm.size * 2); write("WAVE".toByteArray())
            write("fmt ".toByteArray()); i32(16); i16(1); i16(1); i32(22050); i32(44100); i16(2); i16(16)
            write("data".toByteArray()); i32(pcm.size * 2); for (v in pcm) i16(v.toInt())
        }.toByteArray()
        val (got, rate) = assertNotNullAndGet(SpeechText.readWav(bytes))
        assertEquals(22050, rate)
        assertEquals(1000, got.size)
        assertEquals(300 to 701, SpeechText.voicedBounds(got))
        assertEquals(2000, SpeechText.resample(got, 22050, 44100).size)
    }

    private fun <T> assertNotNullAndGet(v: T?): T { assertNotNull(v); return v!! }
}
