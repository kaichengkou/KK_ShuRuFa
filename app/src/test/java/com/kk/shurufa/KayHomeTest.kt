package com.kk.shurufa

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.MotionEvent
import android.widget.FrameLayout
import com.kk.shurufa.keyboard.KayHome
import com.kk.shurufa.keyboard.SharkTalk
import com.kk.shurufa.keyboard.KbTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/** 小K's page in motion: poked it moves and comes back; a joke's answer goes on after its set-up. Frames to build/screens/kay_home_frames. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KayHomeTest {
    @Test fun aTapIsAnAnswerOnlyWhileTheThoughtIsFresh() {
        val act = Robolectric.buildActivity(Activity::class.java).setup().get()
        val prefs = Prefs(act).apply { put(Prefs.KAY_QUIET, true); put(Prefs.ANIMATIONS, true) }
        val home = KayHome(act, prefs).apply { theme = KbTheme.resolve(act, prefs); hour = { 13 } }
        val said = mutableListOf<String>()
        val scenes = mutableListOf<Pair<SharkTalk.Scene?, Boolean>>()
        home.voiceOn = true
        home.speak = { said.add(it) }
        home.onScene = { s, reply -> scenes.add(s to reply) }
        val poke = KayHome::class.java.getDeclaredMethod("poke").apply { isAccessible = true }
        fun tap(after: Long) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(after))
            poke.invoke(home)
        }
        try {
            home.entered()
            tap(100)
            val opening = scenes.last().first!!
            assertEquals(listOf(opening.first), said)
            tap(210)
            assertEquals(1, said.size)
            tap(1400)
            assertEquals(listOf(opening.first, opening.second), said)
            tap(9000)
            assertTrue(scenes.last().first != null && !scenes.last().second)
            home.wake()
            val awake = scenes.last().first!!
            tap(180)
            assertEquals(awake.first, said.last())
            tap(8700)
            assertTrue(scenes.last().first?.waking == false && !scenes.last().second)
            home.entered()
            home.hour = { 2 }
            tap(100)
            assertTrue(scenes.last().first in SharkTalk.QUIET)
            assertTrue(!scenes.last().second)
        } finally { prefs.put(Prefs.KAY_QUIET, false) }
    }

    @Test fun replayOrBlankTapDoesNotEatAFortuneAndSlowSpeechCanFinish() {
        val act = Robolectric.buildActivity(Activity::class.java).setup().get()
        val prefs = Prefs(act).apply { put(Prefs.KAY_QUIET, true); put(Prefs.ANIMATIONS, true) }
        val home = KayHome(act, prefs).apply { theme = KbTheme.resolve(act, prefs); hour = { 13 } }
        val density = act.resources.displayMetrics.density
        val w = act.resources.displayMetrics.widthPixels
        val h = (250 * density).toInt()
        act.setContentView(FrameLayout(act).apply { addView(home, FrameLayout.LayoutParams(w, h)) })
        val looper = shadowOf(Looper.getMainLooper())
        val canvas = Canvas(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
        val said = mutableListOf<String>()
        val scenes = mutableListOf<Pair<SharkTalk.Scene?, Boolean>>()
        var playing = false
        home.onVoice = { home.voiceOn = !home.voiceOn; if (home.voiceOn) home.voiceTurnedOn() }
        home.speak = { said.add(it) }
        home.voiceAt = { if (playing) KayHome.Voice(1, false, 90, false) else null }
        home.onScene = { s, reply -> scenes.add(s to reply) }
        fun waitFor(ms: Long) { looper.idleFor(Duration.ofMillis(ms)); home.draw(canvas) }
        fun tap(x: Float, y: Float, held: Long = 0) {
            val t = android.os.SystemClock.uptimeMillis()
            fun send(action: Int) {
                val e = MotionEvent.obtain(t, android.os.SystemClock.uptimeMillis(), action, x, y, 0)
                home.dispatchTouchEvent(e)
                e.recycle()
            }
            send(MotionEvent.ACTION_DOWN)
            if (held > 0) waitFor(held)
            send(MotionEvent.ACTION_UP)
        }
        try {
            looper.idle()
            home.entered()
            waitFor(1000)
            tap(w * .25f, h * .72f, 750)
            tap(density * 27, h - density * 26)
            assertEquals(SharkTalk.DRAWING, said.single())
            tap(w * .48f, h * .20f)
            waitFor(1700)
            assertTrue(said.last(), said.last().startsWith("今日运势"))
            home.entered()
            waitFor(700)
            playing = true
            tap(w * .25f, h * .72f)
            val first = scenes.last().first!!
            waitFor(700)
            tap(w * .25f, h * .72f)
            waitFor(170)
            assertEquals(first.first, said.last())
            assertEquals(first to false, scenes.last())
            playing = false
            waitFor(260)
            assertEquals(first.second, said.last())
            assertEquals(first to true, scenes.last())
            home.entered()
            waitFor(800)
            playing = true
            tap(w * .25f, h * .72f)
            waitFor(810)
            tap(w * .25f, h * .72f)
            val count = said.size
            home.visibility = android.view.View.GONE
            playing = false
            waitFor(500)
            assertEquals(count, said.size)
        } finally { prefs.put(Prefs.KAY_QUIET, false) }
    }

    @Test fun alive() {
        val act = Robolectric.buildActivity(Activity::class.java).setup().get()
        val prefs = Prefs(act).apply { put(Prefs.ANIMATIONS, true) }
        val home = KayHome(act, prefs).apply { theme = KbTheme.resolve(act, prefs); line = "早，水温刚好 (・ω・)ﾉ"; provider = "Gemini 3.5 Flash Lite"; place = "🇯🇵 日本"; placeOk = true }
        val d = act.resources.displayMetrics.density
        val w = act.resources.displayMetrics.widthPixels; val h = (250 * d).toInt()
        act.setContentView(FrameLayout(act).apply { addView(home, FrameLayout.LayoutParams(w, h)) })
        shadowOf(Looper.getMainLooper()).idle()
        home.hour = { 13 }
        home.entered()
        val dir = File("build/screens/kay_home_frames").apply { deleteRecursively(); mkdirs() }
        var n = 0
        fun field(name: String) = KayHome::class.java.getDeclaredField(name).apply { isAccessible = true }
        fun step(ms: Long, every: Long = 66) {
            var k = 0L
            while (k < ms) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(every)); k += every
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); home.draw(Canvas(b))
                File(dir, "%04d.png".format(n++)).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
            }
        }
        step(2200)
        // Resting and scripted naps used to be lost before the finger came up.
        val scenes = mutableListOf<Pair<SharkTalk.Scene?, Boolean>>()
        home.onScene = { s, reply -> scenes.add(s to reply) }
        field("touchedAt").setLong(home, android.os.SystemClock.uptimeMillis() - 600000L)
        step(66)
        val stamp = android.os.SystemClock.uptimeMillis()
        for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP))
            home.dispatchTouchEvent(MotionEvent.obtain(stamp, stamp, a, w * .25f, h * .72f, 0))
        val wake = scenes.single().first!!
        assertTrue(wake.waking)
        step(1200)
        assertEquals(wake.first, field("bubble").get(home))
        // poked a few times: it moves, answers, and is back in its place a while later
        val sx = w * 0.25f; val sy = h * 0.72f
        repeat(3) { i ->
            val t0 = android.os.SystemClock.uptimeMillis()
            home.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, sx, sy, 0))
            home.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 60, MotionEvent.ACTION_UP, sx, sy, 0))
            if (i == 0) {
                assertEquals(wake.second, field("bubble").get(home))
                assertEquals(wake to true, scenes.last())
            }
            step(1500)
        }
        // Isolate the return animation from the random idle actions, which can wander again.
        val idle = field("idleTick").get(home) as Runnable
        home.removeCallbacks(idle)
        (field("rnd").get(home) as java.util.Random).setSeed(0)
        KayHome::class.java.getDeclaredMethod("move", String::class.java)
            .apply { isAccessible = true }.invoke(home, "roam")
        val px = field("posX").get(home) as com.kk.shurufa.keyboard.Tween
        step(900)
        assertTrue("wanders away", kotlin.math.abs(px.value) > 0.5f)
        step(5400)
        assertEquals("back in its place", 0f, px.value, 0.5f)
        // left alone: threads, then jokes; a joke's answer is typed after its set-up, not again from the start
        field("threads").setInt(home, 3); field("thread").set(home, emptyList<String>())
        home.hour = { 2 }
        idle.run()
        assertTrue("quiet hours do not start a joke", !field("joking").getBoolean(home))
        assertEquals(com.kk.shurufa.keyboard.Shark.Face.SLEEP,
            (field("override").get(home) as com.kk.shurufa.keyboard.Shark.Pose).face)
        home.hour = { 13 }
        idle.run()
        step(5000)
        assertTrue("jokes now", field("joking").getBoolean(home))
        step(9000)
        val bubble = field("bubble").get(home) as String
        if (bubble.contains("——")) assertEquals(bubble.substringBefore("\n——").length, field("bubbleFrom").getInt(home))

        prefs.put(Prefs.KAY_QUIET, true)
        home.entered()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(12000))
        idle.run()
        assertEquals("", field("bubble").get(home))
        prefs.put(Prefs.KAY_QUIET, false)
    }
}
