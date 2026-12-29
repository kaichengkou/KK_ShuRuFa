package com.kk.shurufa

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.keyboard.Ui
import com.kk.shurufa.online.FontPack
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import kotlin.concurrent.thread

/** The fonts that can be downloaded: whole and unchanged, or not at all. */
@RunWith(RobolectricTestRunner::class)
class FontPackTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val bytes = ByteArray(3_000_000) { (it * 31 + it / 977).toByte() }
    private val ranges = java.util.Collections.synchronizedList(ArrayList<String?>())
    private lateinit var server: ServerSocket

    /** Just enough of a web server: the file, or the rest of it. */
    @Before fun serve() {
        server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                runCatching { s.use {
                    val head = it.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine() }.takeWhile { l -> l.isNotEmpty() }.toList() }
                    val range = head.firstOrNull { l -> l.startsWith("Range:", true) }?.substringAfter(':')?.trim()
                    ranges += range
                    val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                    val out = it.getOutputStream()
                    out.write("HTTP/1.1 ${if (range == null) "200 OK" else "206 Partial Content"}\r\nContent-Length: ${bytes.size - from}\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(bytes, from, bytes.size - from); out.flush()
                } }
            }
        }
    }

    @After fun close() { server.close(); File(ctx.filesDir, "fonts").deleteRecursively() }

    private fun pack(sum: String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }) =
        FontPack("t", "试", "", 0, bytes.size.toLong(), "http://127.0.0.1:${server.localPort}/f.ttf", sum)

    private fun wait(f: FontPack) {
        val end = System.currentTimeMillis() + 20_000
        while (f.progress != null && System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertNull("still going", f.progress)
    }

    @Test fun fetchedWholeThenUsed() {
        val f = pack(); var done = 0
        assertFalse(f.installed(ctx))
        f.fetch(ctx) { done++ }
        f.fetch(ctx) { done++ }     // a second tap does not start another
        wait(f)
        assertEquals(1, done); assertEquals(1, ranges.size); assertTrue(f.installed(ctx)); assertNull(f.problem)
        f.delete(ctx)
        assertFalse(f.installed(ctx)); assertEquals(0, File(ctx.filesDir, "fonts").list()!!.size)
    }

    @Test fun goesOnWhereItStopped() {
        val part = File(Ui.fontFile(ctx, "t").path + ".download.part").apply { parentFile!!.mkdirs(); writeBytes(bytes.copyOf(1_000_000)) }
        val f = pack(); var done = 0
        f.fetch(ctx) { done++ }
        wait(f)
        assertEquals(listOf<String?>("bytes=1000000-"), ranges.toList()); assertEquals(1, done); assertFalse(part.exists())
        assertArrayEquals(bytes, Ui.fontFile(ctx, "t").readBytes())
    }

    @Test fun anotherFileIsNotTaken() {
        val f = pack(sum = "0".repeat(64)); var done = 0
        f.fetch(ctx) { done++ }
        wait(f)
        assertEquals(0, done); assertFalse(f.installed(ctx)); assertTrue(f.problem!!, f.problem!!.contains("字体校验失败"))
    }

    @Test fun theListIsSound() {
        assertEquals(FontPack.ALL.size, FontPack.ALL.map { it.id }.toSet().size)
        for (f in FontPack.ALL) {
            assertFalse(f.id in listOf("sans", "serif", "custom"))
            assertNotNull(ctx.resources.getDrawable(f.sample, null))
            assertTrue(f.megabytes in 5..30)
        }
        Ui.useFont(ctx, "wenkai")   // chosen, but not there: 黑体, not a crash
        assertNotNull(Ui.regular)
        Ui.useFont(ctx, "sans")
    }
}
