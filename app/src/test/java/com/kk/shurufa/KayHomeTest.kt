package com.kk.shurufa

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.widget.FrameLayout
import com.kk.shurufa.keyboard.Cadence
import com.kk.shurufa.keyboard.KayHome
import com.kk.shurufa.keyboard.KayMemory
import com.kk.shurufa.keyboard.KbTheme
import com.kk.shurufa.keyboard.Manner
import com.kk.shurufa.keyboard.Say
import com.kk.shurufa.keyboard.Script
import com.kk.shurufa.keyboard.SharkAsk
import com.kk.shurufa.keyboard.SharkBody
import com.kk.shurufa.keyboard.SharkLife
import com.kk.shurufa.keyboard.SharkTalk
import com.kk.shurufa.keyboard.Speech
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import java.time.LocalDate

/**
 * 小K's page in motion: what it says comes out in the rhythm of speech, in a bubble that can be
 * tapped; it answers a pat, purrs when stroked, asks and remembers. Pictures to build/screens
 * (home_*.png), frames to build/screens/kay_home_frames.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KayHomeTest {
    private val act = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val prefs = Prefs(act)
    private val d = act.resources.displayMetrics.density
    private val w = act.resources.displayMetrics.widthPixels
    private val h = (250 * d).toInt()
    private val looper = shadowOf(Looper.getMainLooper())
    private lateinit var home: KayHome
    private lateinit var frame: Bitmap

    @Before fun fresh() {
        prefs.state.edit().clear().commit(); prefs.sp.edit().clear().commit()
        prefs.put(Prefs.ANIMATIONS, true)
        prefs.state.edit().putString(Prefs.KAY_BORN, "2026-10-01").commit()
        SharkLife.privateInput = true; SharkLife.privateInput = false; SharkLife.saver = false
        frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        home = page()
    }

    @After fun done() { prefs.state.edit().clear().commit(); prefs.sp.edit().clear().commit(); SharkLife.privateInput = false }

    private fun page() = KayHome(act, prefs).apply {
        theme = KbTheme.resolve(act, prefs); hour = { 13 }
        provider = "Gemini 3.5 Flash Lite"; place = "🇯🇵 日本"; placeOk = true; talks = 6
        act.setContentView(FrameLayout(act).also { it.addView(this, FrameLayout.LayoutParams(w, h)) })
        looper.idle()
    }

    /** [ms] go by, with the frames a phone would draw. */
    private fun run(ms: Long, every: Long = 33, each: (() -> Unit)? = null) {
        var k = 0L
        while (k < ms) {
            val step = minOf(every, ms - k); looper.idleFor(Duration.ofMillis(step)); k += step
            home.draw(Canvas(frame)); each?.invoke()
        }
    }

    private fun touch(action: Int, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        MotionEvent.obtain(t, t, action, x, y, 0).let { home.dispatchTouchEvent(it); it.recycle() }
    }
    private fun tap(x: Float, y: Float, held: Long = 40) { touch(MotionEvent.ACTION_DOWN, x, y); run(held); touch(MotionEvent.ACTION_UP, x, y) }
    private fun tapShark(held: Long = 40) = tap(w * .25f, h * .74f, held)
    private fun tapAt(id: String) = home.rectOf(id).let { tap(it.centerX(), it.centerY()) }

    private fun save(name: String) = File("build/screens").apply { mkdirs() }.let { dir ->
        File(dir, "$name.png").outputStream().use { frame.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    // ---- what it says to a pat ----

    @Test fun aTapIsAnAnswerOnlyWhileTheThoughtIsFresh() {
        prefs.put(Prefs.KAY_QUIET, true)
        val said = mutableListOf<String>()
        val scenes = mutableListOf<Pair<SharkTalk.Scene?, Boolean>>()
        home.voiceOn = true
        home.speak = { s, _ -> said.add(s) }
        home.onScene = { s, reply -> scenes.add(s to reply) }
        fun after(ms: Long) { looper.idleFor(Duration.ofMillis(ms)); home.draw(Canvas(frame)); tapShark(0) }
        home.entered()
        after(100)
        val opening = scenes.last().first!!
        assertEquals(listOf(opening.first), said)
        after(210)
        assertEquals(1, said.size)
        after(1400)
        assertEquals(listOf(opening.first, opening.second), said)
        assertEquals(opening to true, scenes.last())
        after(9000)
        assertTrue(scenes.last().first != null && !scenes.last().second)
        home.wake()
        val awake = scenes.last().first!!
        assertTrue(awake.waking)
        after(180)
        assertEquals(awake.first, said.last())
        after(8700)
        assertTrue(scenes.last().first?.waking == false && !scenes.last().second)
        home.entered()
        home.hour = { 2 }
        after(100)
        assertTrue(scenes.last().first in SharkTalk.QUIET)
        assertTrue(!scenes.last().second)
    }

    @Test fun replayOrBlankTapDoesNotEatAFortuneAndSlowSpeechCanFinish() {
        prefs.put(Prefs.KAY_QUIET, true)
        val said = mutableListOf<String>()
        val scenes = mutableListOf<Pair<SharkTalk.Scene?, Boolean>>()
        var playing = false
        home.onVoice = { home.voiceOn = !home.voiceOn; if (home.voiceOn) home.voiceTurnedOn() }
        home.speak = { s, _ -> said.add(s) }
        home.voiceAt = { if (playing) KayHome.Voice(1, false, 90, false) else null }
        home.onScene = { s, reply -> scenes.add(s to reply) }
        home.entered()
        run(1000)
        tapShark(750)
        tapAt("voice")
        assertEquals(SharkTalk.DRAWING, said.single())
        tap(w * .48f, h * .06f)
        run(2600)
        assertTrue(said.last(), said.last().startsWith("今日运势"))
        home.entered()
        run(700)
        playing = true
        tapShark()
        val first = scenes.last().first!!
        run(700)
        tapShark()
        run(170)
        assertEquals("waits for the voice", first.first, said.last())
        assertEquals(first to false, scenes.last())
        playing = false
        run(300)
        assertEquals(first.second, said.last())
        assertEquals(first to true, scenes.last())
        home.entered()
        run(800)
        playing = true
        tapShark()
        run(810)
        tapShark()
        val count = said.size
        home.visibility = android.view.View.GONE
        playing = false
        looper.idleFor(Duration.ofMillis(500))
        assertEquals("gone, it is quiet", count, said.size)
    }

    @Test fun sleepingItIsWokenAndFiveQuickPatsMakeItDizzy() {
        prefs.put(Prefs.KAY_QUIET, true)
        val scenes = mutableListOf<Pair<SharkTalk.Scene?, Boolean>>()
        home.onScene = { s, reply -> scenes.add(s to reply) }
        home.entered()
        run(400)
        looper.idleFor(Duration.ofMinutes(3)); home.draw(Canvas(frame))
        save("home_asleep")
        scenes.clear()
        tapShark()
        val woke = scenes.single().first!!
        assertTrue(woke.waking)
        run(1200)
        assertEquals(woke.first, home.words)
        tapShark()
        assertEquals(woke.second, home.words)
        run(9000)
        repeat(5) { tapShark(20); run(150) }
        assertTrue(home.words, home.words in SharkTalk.DIZZY.map { Script.of(it).text })
        run(900)
        save("home_dizzy")
        val was = home.words
        tapShark()
        assertEquals("no answer until it is up again", was, home.words)
    }

    // ---- how the words come ----

    @Test fun wordsComeAtThePaceOfSpeechAndATapShowsTheRest() {
        home.entered()
        run(100)
        home.begin(Speech(Say.of("{down}小虾说它在路上。|{up}路上是哪儿？"), gapMs = 60_000))
        val first = "小虾说它在路上。"
        assertEquals(first, home.words)
        val times = Cadence.times(first)
        assertTrue("a breath at the end only", times.toList().zipWithNext { a, b -> b - a }.all { it in 50..56 })
        run(Cadence.length(first) + 60)
        assertEquals(first, home.words)
        run(800)
        assertEquals("it goes on in the same bubble", "$first\n路上是哪儿？", home.words)
        run(1500)
        save("home_two_parts")
        // tapped while the words are still coming: all of them at once; tapped again: the next thing
        home.begin(Speech(Say.of("我给自己起了个外号，叫空格侠") + Say.of("平时住在空格键下面"), gapMs = 60_000))
        run(200)
        tapAt("say")
        assertEquals("我给自己起了个外号，叫空格侠", home.words)
        run(60)
        tapAt("say")
        assertEquals("平时住在空格键下面", home.words)
    }

    @Test fun quietItOnlyAnswers() {
        prefs.put(Prefs.KAY_QUIET, true)
        home.entered()
        run(12_000, every = 100)
        assertEquals("", home.words)
        tapShark()
        assertNotEquals("", home.words)
        prefs.put(Prefs.KAY_QUIET, false)
        home.entered()
        run(900)
        assertNotEquals("", home.words)
    }

    @Test fun withoutAnimationsTheWholeThoughtStandsThere() {
        prefs.put(Prefs.ANIMATIONS, false)
        home.entered()
        home.begin(Speech(Say.of("灯修到一半，|{wow}螺丝滚没影了。")))
        assertEquals("灯修到一半，\n螺丝滚没影了。", home.words)
        home.draw(Canvas(frame))
        save("home_still")
        val at = home.rectOf("say")
        var ink = 0
        for (y in at.top.toInt() until at.bottom.toInt() step 2) for (x in at.left.toInt() until at.right.toInt() step 2)
            if (android.graphics.Color.luminance(frame.getPixel(x, y)) < .2f) ink++
        assertTrue("the words are there in the first frame: $ink", ink > 200)
    }

    @Test fun leftAloneItGoesOnWithItsOwnThingsAndThenSleeps() {
        home.line = "早，水温刚好 (・ω・)ﾉ"
        home.entered()
        val heard = LinkedHashSet<String>()
        run(74_000, every = 50) { if (home.words.isNotEmpty()) heard += home.words }
        assertTrue("it has things to say: $heard", heard.size >= 8)
        assertEquals(home.line, heard.first())
        run(30_000, every = 200)
        val was = home.words
        run(30_000, every = 200)
        assertEquals("after a while with nobody there it stops", was, home.words)
    }

    // ---- stroked, held, asked ----

    @Test fun strokedItPurrsAndAFortuneIsNotDrawn() {
        home.entered()
        run(900)
        val x = w * .25f; val y = h * .74f
        touch(MotionEvent.ACTION_DOWN, x, y)
        repeat(30) { i ->
            touch(MotionEvent.ACTION_MOVE, x + d * 26 * kotlin.math.sin(i / 2.5f), y - d * 8)
            run(33)
            if (i == 20) save("home_stroked")
        }
        assertTrue(home.words, home.words in SharkTalk.PURR)
        touch(MotionEvent.ACTION_UP, x, y)
        run(900)
        val lines = SharkTalk.RUBBED.map { Script.of(it.substringBefore('|')).text }
        assertTrue(home.words, lines.any { home.words.startsWith(it) })
        save("home_stroked_after")
        assertNull(prefs.state.getString("kay_fortune", null))
        // back upright
        run(3000)
    }

    @Test fun askedAndAnsweredItRemembersOnce() {
        val day = LocalDate.of(2027, 3, 1)
        home.today = { day }
        home.entered()
        run(500)
        val ask = SharkAsk.of("curtain")!!
        home.begin(Speech(Say.of(ask.question, ask = ask)))
        run(2600)
        assertEquals("curtain", home.asking?.id)
        save("home_ask")
        tapAt("pick:0")
        assertNull(home.asking)
        run(1200)
        assertTrue(home.words, home.words.startsWith("蓝的。"))
        val memory = KayMemory(prefs)
        assertEquals(listOf("curtain" to 0), memory.answers().map { it.ask to it.option })
        assertEquals(listOf("给我挑了蓝窗帘"), memory.forChat())
        // not answered: it shrugs
        home.begin(Speech(Say.of(ask.question, ask = ask)))
        run(2600)
        run(14_500, every = 200)
        assertNull(home.asking)
        assertTrue(home.words, home.words.startsWith("那我自己想想。"))
        // in a private field nothing is kept
        memory.forget()
        SharkLife.privateInput = true
        home.begin(Speech(Say.of(ask.question, ask = ask)))
        run(2600)
        tapAt("pick:1")
        run(300)
        assertTrue(memory.answers().isEmpty())
    }

    @Test fun itWandersOffAndComesBack() {
        prefs.put(Prefs.KAY_QUIET, true)
        home.entered()
        run(700)
        val body = KayHome::class.java.getDeclaredField("body").apply { isAccessible = true }.get(home) as SharkBody
        KayHome::class.java.getDeclaredField("rnd").apply { isAccessible = true }.let { (it.get(home) as java.util.Random).setSeed(0) }
        body.move("roam", SystemClock.uptimeMillis(), 220 * d, 210 * d)
        run(900)
        assertTrue("wanders away", kotlin.math.abs(body.posX.value) > 0.5f)
        run(8400)
        assertEquals("back in its place", 0f, body.posX.value, 0.5f)
        assertTrue("facing you", !body.facingLeft)
    }

    // ---- pictures ----

    /** Every kind of bubble, in both styles, by day and by night. */
    @Test fun pictures() {
        val ask = SharkAsk.of("way")!!
        val shown = listOf(
            "hello" to Speech(Say.of("{happy}第三回啦。|{smug}我这儿是不是比外面凉快？")),
            "short" to Speech(Say.of("{up}嗯？")),
            "long" to Speech(Say.of("{star}我昨天想上候选栏玩，爬到一半，{wow}被一个“哈哈哈”挤下来了")),
            "mutter" to Speech(Say.of("{smug}那条鱼走路好好笑。|{wow}……它没有脚。", Manner.LOW)),
            "hum" to Speech(Say.of("{sing}啦～啦啦～啦，啦啦～啦～", Manner.HUM), film = "sing"),
            "ask" to Speech(Say.of(ask.question, ask = ask)),
            "fortune" to Speech(listOf(Say(Script.of("{star}今日运势：大吉\n今天的联想都很懂你，宜聊天"), holdMs = 5200L))),
            "nap" to Speech(Say.of("{sleep}呼……呼……", Manner.DROWSY, holdMs = 5000L), film = "nap"),
        )
        for (style in listOf("simple", "paper")) for (dark in listOf("off", "on")) {
            prefs.sp.edit().putString(Prefs.STYLE, style).putString(Prefs.THEME, if (dark == "on") "dark" else "light").commit()
            home = page()
            home.line = "早，水温刚好 (・ω・)ﾉ"
            home.entered(); run(400)
            for ((name, speech) in shown) {
                home.begin(speech); run(if (name == "nap") 3200 else 3000, every = 50)
                save("home_${style}_${if (dark == "on") "dark" else "light"}_$name")
            }
        }
    }

    @Test @Config(qualifiers = "w320dp-h640dp-xhdpi") fun onANarrowPhone() {
        for ((name, ask) in listOf("curtain", "way", "fist").map { it to SharkAsk.of(it)!! }) {
            home.entered(); run(400)
            home.begin(Speech(Say.of(ask.question, ask = ask))); run(3000, every = 50)
            assertEquals(name, home.asking?.id)
            val sheet = home.rectOf("say")
            for (i in ask.options.indices) home.rectOf("pick:$i").let { assertTrue("$name $i $it in $sheet", it.left >= sheet.left && it.right <= sheet.right) }
            save("home_320_$name")
        }
    }

    /** A few seconds as a film: the page opens, it talks, is patted, stroked. */
    @Test fun frames() {
        val dir = File("build/screens/kay_home_frames").apply { deleteRecursively(); mkdirs() }
        var n = 0
        fun film(ms: Long) = run(ms, every = 66) { File(dir, "%04d.png".format(n++)).outputStream().use { frame.compress(Bitmap.CompressFormat.PNG, 90, it) } }
        home.entered()
        film(300)
        home.begin(Speech(Say.of("{star}小虾来了！|{smug}带了饼干，有点咸。"), move = "hop"))
        film(3200)
        tapShark(); film(1600)
    }
}
