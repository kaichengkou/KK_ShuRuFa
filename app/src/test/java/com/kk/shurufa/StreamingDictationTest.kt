package com.kk.shurufa

import com.kk.shurufa.voice.*
import org.junit.Assert.*
import org.junit.Test

class StreamingDictationTest {
    @Test fun previewAdvancesOnceAndAnIdenticalPauseIsNotDecodedTwice() {
        var advanced = 0
        var passes = 0
        val d = Dictation({ pcm, _ -> advanced += pcm.size; "草稿" }, {},
            { _, first -> passes++; Heard(first + "定稿") })
        val audio = FloatArray(9000) { it.toFloat() }
        d.preview(Segmenter.Event.Partial(audio.take(6000).toFloatArray()))
        val pause = d.preview(Segmenter.Event.Partial(audio, true))
        assertEquals("草稿定稿", pause.text)
        assertSame(pause, d.finish(audio.copyOf()))
        assertEquals(1, passes)
        assertEquals(9000, advanced)
        d.finish(audio)
        assertEquals(2, passes)
        assertEquals(18000, advanced)
    }

    @Test fun busyDecoderAndPauseResumeLoseNoSamples() {
        val s = Segmenter({ it[0] }, 280, 1800, 0)
        val got = ArrayList<Float>()
        var corrections = 0
        val d = Dictation({ pcm, _ -> got.addAll(pcm.asList()); "听写" }, { got.clear() },
            { pcm, _ -> assertArrayEquals(pcm, got.toFloatArray(), 0f); corrections++; Heard("听写") })
        repeat(158) { i ->
            val chunk = FloatArray(512) { i.toFloat() }
            chunk[0] = if (i in 74..90) 0f else 1f
            for (e in s.feed(chunk, allowPartial = i !in 34..58, streaming = true)) {
                if (e is Segmenter.Event.Partial) d.preview(e)
            }
        }
        d.finish(s.flush()!!.pcm)
        assertEquals(2, corrections)
    }

    @Test fun eitherDecoderCanFailWithoutDiscardingTheSentence() {
        val audio = FloatArray(12000)
        val a = Dictation({ _, _ -> error("stream") }, {}, { all, _ -> Heard(all.size.toString()) })
        a.preview(Segmenter.Event.Partial(FloatArray(6000)))
        assertTrue(a.brokenStream)
        assertEquals("12000", a.finish(audio).text)
        val b = Dictation({ _, _ -> "流式结果" }, {}, { _, _ -> error("second") })
        assertEquals("流式结果", b.finish(audio).text)
    }

    @Test fun streamOnlyCanRestartFromTheFullUtteranceAfterAPreviewFailure() {
        var calls = 0
        val d = Dictation({ pcm, _ -> if (++calls == 1) error("bad cache") else pcm.size.toString() }, {}, null)
        repeat(2) { assertEquals("", d.preview(Segmenter.Event.Partial(FloatArray(9000))).text) }
        assertEquals("23000", d.finish(FloatArray(23000)).text)
        assertEquals(2, calls)
    }

    @Test fun ctcNeedsBlankBetweenIdenticalTokens() {
        fun evidence(vararg frames: FloatArray) = SpeechEvidence(Array(4+frames.size) { i ->
            if (i<4) floatArrayOf(0f,0f) else frames[i-4] }, mapOf("哈" to 1))
        val sound = floatArrayOf(-4f,2f)
        val rest = floatArrayOf(2f,-4f)
        assertFalse(evidence(sound,sound).score("哈哈")!!.isFinite())
        assertEquals(6.0,evidence(sound,rest,sound).score("哈哈")!!,.0001)
        assertNull(evidence(sound).score("无"))
    }
}
