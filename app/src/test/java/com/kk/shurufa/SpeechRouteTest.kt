package com.kk.shurufa

import com.kk.shurufa.voice.Segmenter
import com.kk.shurufa.voice.VoiceModels
import com.kk.shurufa.voice.VoiceEngine
import com.kk.shurufa.voice.VoiceRoute
import com.kk.shurufa.voice.readVoiceChunk
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

class SpeechRouteTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun upgradeOnlyCleansExtractedModelAndInterruptedCopy() {
        val old = folder.newFile("whisper-ae85e4a935d7a567.bin")
        val part = folder.newFile(old.name + ".part")
        val personal = folder.newFile("kk_personal_lm.bin")
        val user = folder.newFile("ggml-small-q5_1.bin")
        repeat(2) { VoiceModels.cleanLegacyCache(folder.root) }
        assertFalse(old.exists() || part.exists())
        assertTrue(personal.exists() && user.exists())
    }

    @Test fun autoUsesExistingChineseServiceWithoutDownloadingOrLeakingPrivateSpeech() {
        assertEquals(VoiceEngine.DEVICE, VoiceEngine.choose(VoiceEngine.AUTO, false, false, true))
        assertEquals(VoiceEngine.LOCAL, VoiceEngine.choose(VoiceEngine.AUTO, false, true, true))
        assertEquals(VoiceEngine.SYSTEM, VoiceEngine.choose(VoiceEngine.AUTO, false, false, false))
        assertEquals(VoiceEngine.LOCAL, VoiceEngine.choose("whisper", false, false, false))
        for (engine in listOf(VoiceEngine.AUTO, VoiceEngine.SYSTEM, "gemini|service", "whisper")) {
            assertEquals(VoiceEngine.DEVICE, VoiceEngine.choose(engine, true, false, true))
            assertEquals(VoiceEngine.LOCAL, VoiceEngine.choose(engine, true, false, false))
            assertEquals(VoiceEngine.LOCAL, VoiceEngine.choose(engine, true, true, false))
        }
    }

    @Test fun neverResolvePrivateSpeechAndRetryOnlyLocally() {
        var requests = 0
        var resolved = 0
        var loads = 0
        fun route(privateOnly: Boolean) = VoiceRoute(privateOnly) { resolved++; "chosen" }
        fun decode(r: VoiceRoute) = r.recognize({ true }, {
            requests++
            assertEquals("chosen", it)
            error("429")
        }, { loads++ }, { "本机" })
        assertEquals("本机", decode(route(true)))
        assertEquals(0, resolved)
        assertEquals(0, requests)
        val r = route(false)
        repeat(3) { assertEquals("本机", decode(r)) }
        assertFalse(r.online)
        assertEquals(1, requests)
        assertEquals(1, loads)
    }

    @Test fun cancellationDuringRemoteErrorDoesNotStartAnotherDecoder() {
        var active = true
        val r = VoiceRoute(false) { "chosen" }
        val text: String? = r.recognize({ active }, { active = false; error("offline") }, { fail() }, { error("late") })
        assertNull(text)
    }

    @Test fun splitMicrophoneReadsAndZeroFillTrailingData() {
        val frame = FloatArray(7) { -1f }
        var calls = 0
        val n = readVoiceChunk(frame) { start, left ->
            assertEquals(7, start + left)
            if (calls++ >= 2) -1 else { frame.fill(1f, start, start + 2); 2 }
        }
        assertEquals(4, n)
        assertEquals(3, calls)
        assertArrayEquals(floatArrayOf(1f, 1f, 1f, 1f, 0f, 0f, 0f), frame, 0f)
    }

    @Test fun pausedSpeechKeepsBothEndsOfGapAndShortFinalGetsPadding() {
        val seg = Segmenter({ if (it[0] > 0) 1f else 0f }, 300, 1500, 0, keepGapMs = 128)
        fun push(n: Int) = seg.feed(FloatArray(512) { n.toFloat() }, allowPartial = false)
        repeat(3) { assertTrue(push(it + 1).isEmpty()) }
        repeat(22) { assertTrue(push(-1 - it).isEmpty()) }
        repeat(3) { assertTrue(push(it + 4).isEmpty()) }
        val pcm = seg.flush()!!.pcm
        assertEquals(listOf(1, 2, 3, -1, -2, -21, -22, 4, 5, 6), pcm.indices.step(512).map { pcm[it].toInt() })
        assertNull(seg.flush())
        push(1); push(2)
        val short = seg.flush()!!.recognitionAudio()
        assertEquals(4000, short.size)
        assertEquals(2f, short[1023], 0f)
        assertEquals(0f, short[1024], 0f)
    }

    @Test fun longSpeechNeverDuplicatesOrLosesSamplesAtForcedCuts() {
        val seg = Segmenter({ 1f }, 200, 1500, 0, maxUtteranceSec = 1)
        val output = mutableListOf<Int>()
        fun remember(f: Segmenter.Event.Final) { output.addAll(f.pcm.indices.step(512).map { f.pcm[it].toInt() }) }
        for (i in 1..160) for (event in seg.feed(FloatArray(512) { i.toFloat() }, false))
            remember(event as Segmenter.Event.Final)
        remember(seg.flush()!!)
        assertEquals((1..160).toList(), output)
    }

    @Test fun verifyBeforePublishingModel() {
        val target = folder.newFile("valid").apply { writeText("old") }
        val tmp = folder.newFile("part")
        val bytes = "a local model".toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        fun publish(data: ByteArray) {
            tmp.writeBytes(data)
            VoiceModels.verifyDownloaded(tmp, target, bytes.size.toLong(), hash)
        }
        assertTrue(runCatching { publish(bytes.copyOf(5)) }.isFailure)
        assertTrue(runCatching { publish(bytes.reversedArray()) }.isFailure)
        assertEquals("old", target.readText())
        assertTrue(target.delete())
        publish(bytes)
        assertFalse(tmp.exists())
        assertArrayEquals(bytes, target.readBytes())
    }
}
