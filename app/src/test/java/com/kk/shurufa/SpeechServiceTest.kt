package com.kk.shurufa

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.KayPlayback
import com.kk.shurufa.ime.KaySpeaker
import com.kk.shurufa.ime.KayVoice
import com.kk.shurufa.online.Llm
import com.kk.shurufa.voice.Heard
import com.kk.shurufa.voice.VoiceEngine
import android.speech.SpeechRecognizer
import android.speech.RecognizerIntent
import android.os.Bundle
import org.robolectric.shadows.ShadowSpeechRecognizer
import java.net.ServerSocket
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SpeechServiceTest {
    private val prefs = Prefs(ApplicationProvider.getApplicationContext<Context>())
    private val chosen = "gemini|gemini-3.5-transcribe"

    @Test fun phoneDictationRequestsMandarinAndCommitsOnlyOnce() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        val engine = VoiceEngine(context, prefs)
        val previews = mutableListOf<String>()
        val sentences = mutableListOf<String>()
        fun result(s: String) = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(s))
        }
        engine.listener = object : VoiceEngine.Listener {
            override fun onPartial(heard: Heard) { previews.add(heard.text) }
            override fun onSegment(heard: Heard, pauseMs: Long) { sentences.add(heard.text) }
        }
        try {
            assertEquals(VoiceEngine.DEVICE, VoiceEngine.selected(context, prefs, false))
            engine.start(VoiceEngine.DEVICE, localOnly = true)
            shadowOf(Looper.getMainLooper()).idle()
            val phone = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
            assertEquals("zh-CN", phone.lastRecognizerIntent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
            assertTrue(phone.lastRecognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false))
            phone.triggerOnReadyForSpeech(Bundle())
            phone.triggerOnPartialResults(result("明天"))
            assertEquals(listOf("明天"), previews)
            assertTrue(sentences.isEmpty())
            phone.triggerOnEndOfSpeech()
            phone.triggerOnResults(result("明天下午三点见。"))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("明天下午三点见。"), sentences)
            assertEquals(VoiceEngine.State.IDLE, engine.state)
            assertTrue(phone.isDestroyed)
            engine.start(VoiceEngine.SYSTEM, localOnly = true)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(VoiceEngine.State.ERROR, engine.state)
        } finally { engine.release() }
    }

    @Test fun dedicatedModelsAreOnlyForSpeechAndRemovedAccountsCannotRerouteAudio() {
        prefs.put(Llm.Keys.key("gemini"), "test-only")
        assertEquals(chosen, Llm.resolveSpeech(prefs, chosen))
        assertTrue(Llm.targets(prefs).none { it.first == chosen })
        prefs.put(Llm.Keys.key("openai"), "another-test")
        prefs.put(Llm.Keys.key("gemini"), "")
        assertNull(Llm.resolveSpeech(prefs, chosen))
        assertNull(Llm.resolveSpeech(prefs, "system"))
    }

    @Test fun loopbackVerifiesAudioRequestAndNoRedirectRetriesOrPartialResponses() {
        val server = ServerSocket().apply { bind(InetSocketAddress("127.0.0.1", 0)) }
        val root = "http://127.0.0.1:" + server.localPort
        val requests = AtomicInteger()
        val bodies = java.util.concurrent.LinkedBlockingQueue<String>()
        val valid = """{"candidates":[{"content":{"parts":[{"thought":true,"text":"no"},{"text":"你好。"}]},"finishReason":"STOP"}]}"""
        val replies = listOf(200 to valid, 200 to valid.replace("STOP", "MAX_TOKENS"), 200 to "{}", 307 to "", 429 to "busy")
        val worker = kotlin.concurrent.thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (_: java.io.IOException) { break }
                socket.use {
                    it.soTimeout = 2_000
                    val (code, response) = replies.getOrElse(requests.getAndIncrement()) { 400 to "" }
                    val input = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    val path = input.readLine()
                    val headers = generateSequence { input.readLine() }.takeWhile { s -> s.isNotEmpty() }
                        .associate { s -> s.substringBefore(':').lowercase() to s.substringAfter(':').trim() }
                    val ok = path.startsWith("POST /models/gemini-3.5-transcribe:generateContent ") &&
                        headers["x-goog-api-key"] == "test-only" && headers["accept"] == "application/json"
                    val data = CharArray(headers.getValue("content-length").toInt()) { input.read().toChar() }
                    bodies.add(if (ok) data.concatToString() else "incorrect headers")
                    val bytes = response.toByteArray()
                    val location = if (code == 307) "Location: $root/other\r\n" else ""
                    val head = "HTTP/1.1 $code Test\r\n${location}Connection: close\r\nContent-Length: ${bytes.size}\r\n\r\n"
                    it.getOutputStream().write(head.toByteArray() + bytes)
                }
            }
        }
        try {
            prefs.put(Llm.Keys.key("gemini"), "test-only")
            prefs.put(Llm.Keys.base("gemini"), root)
            fun run() = Llm.transcribe(prefs, chosen, floatArrayOf(0f, .5f, -1f), "zh")
            assertEquals("你好。", run())
            val body = JSONObject(bodies.remove())
            assertEquals(0.0, body.getJSONObject("generationConfig").getDouble("temperature"), 0.0)
            val inline = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getJSONObject("inline_data")
            val bytes = java.util.Base64.getDecoder().decode(inline.getString("data"))
            assertEquals("audio/wav", inline.getString("mime_type"))
            assertEquals("RIFF", String(bytes, 0, 4))
            assertEquals(50, bytes.size)
            repeat(4) { assertTrue(runCatching { run() }.isFailure) }
            assertEquals(5, requests.get())
        } finally { server.close(); worker.join(3000) }
    }

    private class Speaker : KaySpeaker {
        override var text: String? = null
        override var failure: String? = null
        override var onChange: (() -> Unit)? = null
        var starts = 0
        override fun speak(say: String, manner: com.kk.shurufa.keyboard.Manner) { text = say; starts++; onChange?.invoke() }
        override fun stop() { text = null }
        override fun destroy() = stop()
        override fun now() = if (text == null) null else KayVoice.Now(0, true, 0, false)
        fun fail(why: String) { failure = why; text = null; onChange?.invoke() }
    }

    @Test fun sharkFallbackOnceAndOnlyWhileTheSpeakerIsOn() {
        val read = Speaker()
        val local = Speaker()
        val speaker = KayPlayback({ true }, { read }, { local })
        val notices = mutableListOf<String>()
        speaker.notice = { notices += it }
        speaker.speak("今天见")
        read.fail("没有中文语音")
        assertEquals("今天见", local.text)
        assertEquals(1, notices.size)
        speaker.stop()
        speaker.speak("早上好")
        speaker.stop()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertEquals(1, local.starts)
        speaker.speak("你好")
        read.fail("媒体音量是 0")
        assertEquals(1, local.starts)
        assertTrue(notices.last().contains("音量"))
        speaker.speak("再见")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertEquals("再见", local.text)
        speaker.destroy()
        assertNull(local.text)
    }
}
