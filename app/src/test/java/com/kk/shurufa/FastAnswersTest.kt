package com.kk.shurufa

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.CloudPredict
import com.kk.shurufa.online.Llm
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 云联想 and the AI requests against a stand-in for Gemini on this machine: a model that says
 * nothing (gemini-3.5-flash here) and a quick one (Flash Lite, answering after [LITE_MS]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FastAnswersTest {
    private lateinit var server: ServerSocket
    private val asked = CopyOnWriteArrayList<String>()
    private lateinit var p: Prefs

    /** One request: its line, headers and body read; the answer written; the connection closed. */
    private fun serve(sock: Socket) = sock.use {
        val inp = BufferedInputStream(sock.getInputStream())
        fun line(): String { val b = StringBuilder(); while (true) { val c = inp.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) b.append(c.toChar()) }; return b.toString() }
        val req = line()
        var length = 0
        while (true) { val h = line(); if (h.isEmpty()) break; if (h.startsWith("Content-Length:", true)) length = h.substringAfter(':').trim().toInt() }
        val body = ByteArray(length).also { var n = 0; while (n < length) { val r = inp.read(it, n, length - n); if (r < 0) break; n += r } }.toString(Charsets.UTF_8)
        val out = sock.getOutputStream()
        if (req.startsWith("HEAD")) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use }
        val path = req.split(' ')[1]
        val text = Regex("\"text\":\"([^\"]*)\"").findAll(body).last().groupValues[1]
        asked += "${path.substringAfter("models/").substringBefore(':')} $text"
        if (!path.contains("flash-lite")) { runCatching { Thread.sleep(30_000) }; return@use }
        Thread.sleep(LITE_MS)
        val answer = if (text.endsWith("你好")) "世界和平\\n朋友们\\n大家好" else "好的"
        val sse = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"$answer\"}]}}]}\n\n".toByteArray()
        out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: ${sse.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(sse); out.flush()
    }

    @Before fun up() {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        Thread { while (!server.isClosed) { val s = runCatching { server.accept() }.getOrNull() ?: break; Thread { runCatching { serve(s) } }.apply { isDaemon = true }.start() } }.apply { isDaemon = true }.start()
        // on Wi-Fi (Robolectric's network is mobile data)
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        shadowOf(cm).setActiveNetworkInfo(org.robolectric.shadows.ShadowNetworkInfo.newInstance(
            android.net.NetworkInfo.DetailedState.CONNECTED, android.net.ConnectivityManager.TYPE_WIFI, 0, true, android.net.NetworkInfo.State.CONNECTED))
        p = Prefs(ctx)
        // other tests may have spent this minute's requests
        com.kk.shurufa.online.AiBudget.reset()
        println("[fast] metered: ${p.metered()}")
        p.put("llm_gemini_key", "test")
        p.put("llm_gemini_base", "http://127.0.0.1:${server.localPort}/v1beta")
    }

    @After fun down() = server.close()

    private fun until(ms: Long, done: () -> Boolean): Long {
        val t0 = System.currentTimeMillis()
        while (!done() && System.currentTimeMillis() - t0 < ms) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)) }
        return System.currentTimeMillis() - t0
    }

    /** A model that says nothing is given up after its first-word time, and a lighter one answers. */
    @Test fun slowModelFallsBack() {
        p.put("llm_gemini_model", "gemini-3.5-flash")
        val t0 = System.currentTimeMillis()
        assertEquals("好的", Llm.complete(p, "gemini", "sys", "改写这句"))
        val first = System.currentTimeMillis() - t0
        println("[fast] 首字超时后回退: $first ms, ${asked.toList()}")
        assertTrue("$first", first in 5_500L..9_000L)
        assertEquals(listOf("gemini-3.5-flash 改写这句", "gemini-3.5-flash-lite 改写这句"), asked.toList())
        // for a while the slow one is passed over: straight to the light one
        val t1 = System.currentTimeMillis()
        assertEquals("好的", Llm.complete(p, "gemini", "sys", "再来"))
        assertTrue(System.currentTimeMillis() - t1 < 2_000)
        assertEquals("gemini-3.5-flash-lite 再来", asked.last())
        // while typing (云联想, AI 候选) the same: the light one, at once
        assertEquals("好的", Llm.completeQuick(p, "gemini|gemini-3.5-flash", "sys", "打字时"))
        assertEquals("gemini-3.5-flash-lite 打字时", asked.last())
    }

    /** 云联想 asked ahead while pinyin waits; space then finds it on its way, and what follows it is free. */
    @Test fun cloudAskedAhead() {
        p.put(Prefs.AI_ASSIST, "cloud"); p.put(Prefs.AI_PROVIDER, "gemini|gemini-3.5-flash-lite")
        var ready = 0
        val cloud = CloudPredict(p) { ready++ }
        // "nihao" waits on the bar with 你好 first; the text before is 我说
        cloud.prefetch("你好", { "我说" }, allowed = true)
        // Check the actual timer on the main looper independently of how long
        // this machine needs to start the HTTP worker and read a loopback request.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(CloudPredict.AHEAD_PAUSE_MS - 1))
        assertTrue(asked.isEmpty())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        until(1_500) { asked.isNotEmpty() }
        assertEquals(listOf("gemini-3.5-flash-lite 我说你好"), asked.toList())
        // space takes 你好: the continuations are on their way, nothing is asked again
        val waited = until(3_000) { cloud.answerFor("我说你好").isNotEmpty() }
        println("[fast] 云联想 after space: $waited ms (service ${LITE_MS} ms, asked ${CloudPredict.AHEAD_PAUSE_MS} ms ahead)")
        cloud.update("我说你好", allowed = true)
        assertEquals(listOf("世界和平", "朋友们", "大家好"), cloud.answerFor("我说你好"))
        assertEquals(1, asked.size)
        // typing 世界 next: 和平 at once, without asking
        cloud.update("我说你好世界", allowed = true)
        assertEquals(listOf("和平"), cloud.answerFor("我说你好世界"))
        cloud.clear()
        assertTrue(cloud.answerFor("我说你好世界").isEmpty())
        cloud.update("我说你好", allowed = true)
        assertTrue("cannot reuse the old editor's answer", cloud.answerFor("我说你好").isEmpty())
        cloud.clear()
        until(600) { false }
        assertEquals(1, asked.size)
    }

    /** Without asking ahead: a short pause, and none after the end of a sentence. */
    @Test fun cloudPauses() {
        p.put(Prefs.AI_ASSIST, "cloud"); p.put(Prefs.AI_PROVIDER, "gemini|gemini-3.5-flash-lite")
        val cloud = CloudPredict(p) {}
        // Check the scheduled delay on Android's clock, separately from JVM startup,
        // loopback and GC. A request at a sentence boundary must launch synchronously.
        val ask = CloudPredict::class.java.getDeclaredField("ask").apply { isAccessible = true }
            .get(cloud) as com.kk.shurufa.ime.QuickAsk
        val pause = p.cloudPauseNowMs
        val main = shadowOf(Looper.getMainLooper())
        assertTrue(pause > 0)
        cloud.update("我想说你好", allowed = true)
        main.idleFor(Duration.ofMillis(pause - 1))
        assertTrue(ask.asking == null && asked.isEmpty())
        main.idleFor(Duration.ofMillis(1))
        assertEquals("我想说你好", ask.asking)
        until(3_000) { cloud.answerFor("我想说你好").isNotEmpty() }
        assertEquals(listOf("世界和平", "朋友们", "大家好"), cloud.answerFor("我想说你好"))
        cloud.update("好的。", allowed = true)
        assertEquals("好的。", ask.asking)
        until(3_000) { asked.size > 1 }
        assertEquals(listOf("gemini-3.5-flash-lite 我想说你好", "gemini-3.5-flash-lite 好的。"), asked.toList())
        cloud.clear()
    }

    @Test fun bothStagesCanCoexistWithoutSpeculatingOrReusingAStaleSentence() {
        for (c in listOf(false, true)) for (a in listOf(false, true)) {
            p.put(Prefs.AI_ASSIST, AiAssist.of(a, c))
            assertEquals(c, p.cloudPredict)
            assertEquals(a, p.aiCandidate)
        }
        p.put(Prefs.AI_PROVIDER, "gemini|gemini-3.5-flash-lite")
        val cloud = CloudPredict(p) {}
        val ai = com.kk.shurufa.ime.AiCandidate(p) {}
        var before = "早上"
        fun update() = ai.update("nihaoya", 3, "你好吗", { before }, true)
        cloud.prefetch("你好吗", { error("must not prefetch") }, true)
        repeat(4) { update() }
        until(3500) { ai.answerFor("nihaoya") != null }
        assertEquals(1, asked.size)
        assertTrue(asked.first().contains("早上"))
        before = "晚上"
        update()
        assertTrue(ai.answerFor("nihaoya") == null)
        ai.clear()
        cloud.update("我说你好", true)
        until(3500) { cloud.answerFor("我说你好").isNotEmpty() }
        assertEquals(2, asked.size)
        assertTrue(asked.last().endsWith("我说你好"))
        assertEquals(listOf("世界", "朋友们", "晚安"),
            CloudPredict.merge(listOf("世界", "晚安"), listOf("朋友们", "世界")))
    }

    @Test fun noRequestsForSensitivePastes() {
        p.put(Prefs.AI_ASSIST, AiAssist.BOTH)
        p.put(Prefs.AI_PROVIDER, "gemini|gemini-3.5-flash-lite")
        val cloud = CloudPredict(p) {}
        val ai = com.kk.shurufa.ime.AiCandidate(p) {}
        cloud.update("验证码 123456。", true)
        ai.update("nihaoya", 3, "你好吗", { "a@example.org" }, true)
        until(800) { asked.isNotEmpty() }
        assertTrue(asked.isEmpty())
    }

    @Test fun matchingReadingsCanBeAbbreviatedButMustAccountForAllOfTheInput() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val tones = com.kk.shurufa.ime.PinyinTones(ctx).apply { preload() }
        assertTrue(tones.plausibleSentence("明天去公园", "mingtianqugongyuan"))
        assertTrue(tones.plausibleSentence("明天去公园", "mtqgy"))
        assertTrue(tones.plausibleSentence("重庆", "chong'qing"))
        assertTrue(!tones.plausibleSentence("天气很好", "mingtianqugongyuan"))
        assertTrue(!tones.plausibleSentence("明天", "mingtianqugongyuan"))
        assertTrue(!tones.plausibleSentence("AI：明天", "mingtian"))
    }

    companion object { const val LITE_MS = 400L }
}
