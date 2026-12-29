package com.kk.shurufa.keyboard

import com.kk.shurufa.Prefs
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** One thing 小K says: the words with their faces, how it is said, and what holds before and after. */
internal class Say(
    val script: Script,
    val manner: Manner = Manner.PLAIN,
    /** Goes on in the same bubble, on a new line. */
    val more: Boolean = false,
    /** The breath before it, when something was said before. */
    val breathMs: Long = 700L,
    /** How long the words stay when nothing follows. */
    val holdMs: Long = 3200L,
    val scene: SharkTalk.Scene? = null,
    val reply: Boolean = false,
    /** Answers to choose from, once the words are out. */
    val ask: SharkAsk? = null,
) {
    val text get() = script.text

    companion object {
        /** [raw] as it is written: "a|b" is a, a breath, and b under it. */
        fun of(raw: String, manner: Manner = Manner.PLAIN, holdMs: Long = 3200L, breathMs: Long = 700L, ask: SharkAsk? = null): List<Say> {
            val parts = raw.split('|')
            return parts.mapIndexed { i, p ->
                Say(Script.of(p), manner, more = i > 0, breathMs = if (i > 0) breathMs else 1500L, holdMs = holdMs, ask = ask.takeIf { i == parts.lastIndex })
            }
        }
    }
}

/** Things said one after another, with what the body does meanwhile. */
internal class Speech(
    val says: List<Say>,
    val move: String? = null,
    /** A little film it plays while (or before) it speaks: [SharkLife.film] or "nap", "sneeze", "wave", "stretch". */
    val film: String? = null,
    /** Quiet after it, the bubble gone, before it thinks of something else. */
    val gapMs: Long = 2200L,
    /** Broken off by a tap, it lets you speak first. */
    val thread: Boolean = false,
)

/**
 * The little 小K keeps, on this phone and nowhere else: how often its page was opened and its head
 * patted, what was tapped when it asked something, and which part of its day it has told. Never a
 * word of what is typed. 临时模式 and private fields leave nothing here.
 */
internal class KayMemory(private val prefs: Prefs) {
    private val st get() = prefs.state

    class Visit(val daysAway: Long, val times: Int, val sinceMs: Long)

    fun visit(now: Long = System.currentTimeMillis(), today: LocalDate = LocalDate.now()): Visit {
        val last = st.getLong(LAST_OPEN, 0L)
        val times = if (day(VISITS) == today) count(VISITS) + 1 else 1
        st.edit().putLong(LAST_OPEN, now).putString(VISITS, "$today|$times").apply()
        val away = if (last <= 0L || last > now) 0L
            else ChronoUnit.DAYS.between(Instant.ofEpochMilli(last).atZone(ZoneId.systemDefault()).toLocalDate(), today).coerceAtLeast(0L)
        return Visit(away, times, if (last <= 0L || last > now) Long.MAX_VALUE else now - last)
    }

    /** One more pat; how many there have been. */
    fun patted(): Int = (st.getInt(PATS, 0) + 1).also { st.edit().putInt(PATS, it).apply() }

    class Answer(val ask: String, val option: Int, val day: LocalDate, val told: Boolean)

    /** What was answered, newest first. */
    fun answers(): List<Answer> = st.getString(ANSWERS, "").orEmpty().lineSequence().mapNotNull { l ->
        val f = l.split('\t')
        if (f.size < 4) null else runCatching { Answer(f[0], f[1].toInt(), LocalDate.parse(f[2]), f[3] == "1") }.getOrNull()
    }.toList()

    private fun keep(list: List<Answer>) =
        st.edit().putString(ANSWERS, list.take(KEPT).joinToString("\n") { "${it.ask}\t${it.option}\t${it.day}\t${if (it.told) 1 else 0}" }).apply()

    fun answered(ask: String, option: Int, today: LocalDate = LocalDate.now()) =
        keep(listOf(Answer(ask, option, today, false)) + answers().filter { it.ask != ask })

    /** What came of an answer has been said. */
    fun told(ask: String) = keep(answers().map { if (it.ask == ask) Answer(it.ask, it.option, it.day, true) else it })

    /** The parts of [day]'s story told so far, a bit for each; bit [ECHO] for what was left of the day before. */
    fun heard(day: LocalDate): Int = if (this.day(STORY) == day) count(STORY) else 0
    fun hear(day: LocalDate, bit: Int) = st.edit().putString(STORY, "$day|${heard(day) or (1 shl bit)}").apply()

    /** The most characters typed today that it has remarked on. */
    fun typedTold(today: LocalDate): Int = if (day(TYPED) == today) count(TYPED) else 0
    fun typedTold(today: LocalDate, n: Int) = st.edit().putString(TYPED, "$today|$n").apply()

    /** Its answers for the chat to know of: only what is written in the ask itself, never a mood. */
    fun forChat(): List<String> = answers().take(4).mapNotNull { a -> SharkAsk.of(a.ask)?.options?.getOrNull(a.option)?.tell }

    fun forget() = st.edit().remove(ANSWERS).remove(PATS).remove(VISITS).remove(STORY).remove(TYPED).remove(LAST_OPEN).apply()

    private fun day(key: String): LocalDate? = runCatching { LocalDate.parse(st.getString(key, "").orEmpty().substringBefore('|')) }.getOrNull()
    private fun count(key: String) = st.getString(key, "").orEmpty().substringAfter('|', "0").toIntOrNull() ?: 0

    companion object {
        const val ECHO = 7
        private const val KEPT = 24
        private const val LAST_OPEN = "kay_home_last_open"
        private const val VISITS = "kay_visits"
        private const val PATS = "kay_pats"
        private const val ANSWERS = "kay_answers"
        private const val STORY = "kay_story"
        private const val TYPED = "kay_typed_told"
    }
}

/**
 * What 小K says next on its page, and why. It only decides; the page shows it and plays it. All it
 * knows of the world is in [Moment].
 */
internal class KayMind(private val prefs: Prefs, val memory: KayMemory, private val rnd: java.util.Random) {
    class Moment(
        val hour: Int, val today: LocalDate, val private: Boolean,
        /** The line of the day, and lines an AI wrote for today. */
        val line: String = "", val extras: List<String> = emptyList(),
        /** Characters typed today (0: unknown), and turns in the conversation. */
        val typed: Int = 0, val talks: Int = 0,
    ) { val night get() = hour in 0..4 }

    private var turns = 0
    private var threads = 0
    private var asked = false
    private var muttered = false
    private var pokes = 0
    var joking = false; private set
    private val extras = ArrayDeque<String>()
    private var extrasFrom: List<String> = emptyList()
    /** Its mood this visit: it colours what it says and how fast it goes on. */
    var mood = "开心"; private set

    fun entered() {
        turns = 0; threads = 0; asked = false; muttered = false; pokes = 0; joking = false
        mood = SharkTalk.MOODS.keys.random(kotlin.random.Random(rnd.nextLong()))
    }

    /** The first tap of a new round of patting. */
    fun freshPokes() { pokes = 0 }

    /**
     * The first thing it says: that you were away, the line of the day, that you are back or came
     * again; else what became of something you chose, what it is busy with, or its mood.
     */
    fun opener(m: Moment): Speech {
        if (m.private) return Speech(Say.of("{shut}我在这儿安静地漂一会儿", holdMs = 4200L))
        val v = memory.visit(today = m.today)
        val day = m.today.toString()
        val line = m.line.takeIf { it.isNotEmpty() && prefs.state.getString(LINE_SAID, "") != day }
        if (line != null) prefs.state.edit().putString(LINE_SAID, day).apply()
        if (v.daysAway >= 2) {
            val hello = SharkTalk.deal(if (v.daysAway >= 14) SharkTalk.LONG_AWAY else SharkTalk.AWAY)
            return Speech(Say.of(hello) + line?.let { Say.of(it, holdMs = 4200L) }.orEmpty(), move = if ("转身" in hello) "turn" else "hop")
        }
        if (line != null) return Speech(Say.of(line, holdMs = 4200L))
        if (m.night) return Speech(Say.of(SharkTalk.deal(SharkTalk.NIGHT), Manner.LOW, holdMs = 4200L))
        if (v.sinceMs in 1..90_000L) return Speech(Say.of(SharkTalk.deal(if (m.talks > 0 && rnd.nextBoolean()) SharkTalk.CHATTED else SharkTalk.AGAIN)))
        SharkTalk.VISITS[v.times]?.let { return Speech(Say.of(it, holdMs = 4200L)) }
        if (m.talks > 0 && v.sinceMs < 600_000L && rnd.nextInt(10) < 6) return Speech(Say.of(SharkTalk.deal(SharkTalk.CHATTED)))
        if (rnd.nextInt(10) < 5) later(m)?.let { return it }
        if (rnd.nextInt(10) < 6) story(m)?.let { return it }
        if (rnd.nextInt(10) < 5) typed(m)?.let { return it }
        return when (rnd.nextInt(10)) {
            in 0..3 -> Speech(Say.of(SharkTalk.deal(SharkTalk.MOODS.getValue(mood)), if (mood == "困") Manner.DROWSY else Manner.PLAIN))
            in 4..7 -> Speech(Say.of(SharkTalk.deal(when (m.hour) {
                in 5..10 -> SharkTalk.MORNING; in 11..13 -> SharkTalk.NOON; in 14..17 -> SharkTalk.AFTERNOON; else -> SharkTalk.EVENING })))
            8 -> if (m.line.isNotEmpty()) Speech(Say.of("今天的一言：${m.line}", holdMs = 4200L)) else thread()
            else -> thread()
        }
    }

    /** What it is up to now, if this part was not told yet; the morning after, what was left of it. */
    private fun story(m: Moment): Speech? {
        if (m.private) return null
        val seed = SharkDays.seed(prefs)
        val day = SharkDays.dayOf(m.today, m.hour)
        val part = SharkDays.part(m.hour)
        val heard = memory.heard(day)
        if (part <= 1 && heard and (1 shl KayMemory.ECHO) == 0 && rnd.nextInt(10) < 4) {
            memory.hear(day, KayMemory.ECHO)
            return Speech(Say.of(SharkDays.on(day.minusDays(1), seed).next))
        }
        if (heard and (1 shl part) != 0) return null
        memory.hear(day, part)
        val s = SharkDays.on(day, seed)
        // somebody who missed the beginning is told what this is about
        val lead = if (part > 0 && heard and ((1 shl part) - 1) == 0) Say.of(s.so, holdMs = 1600L) else emptyList()
        return Speech(lead + Say.of(s.parts[part]), move = if ("！" in s.parts[part]) "hop" else null)
    }

    /** What became of something you chose on another day; each comes up once. */
    private fun later(m: Moment): Speech? {
        if (m.private) return null
        for (a in memory.answers()) {
            if (a.told || a.day >= m.today) continue
            val said = SharkAsk.of(a.ask)?.options?.getOrNull(a.option)?.later.orEmpty()
            val days = ChronoUnit.DAYS.between(a.day, m.today)
            // how a day went is asked after soon or not at all
            if (said.isEmpty() || (a.ask == "today" && days > 3)) { memory.told(a.ask); continue }
            memory.told(a.ask)
            return Speech(Say.of(said))
        }
        return null
    }

    private fun typed(m: Moment): Speech? {
        if (m.private) return null
        val (n, said) = SharkTalk.TYPED.firstOrNull { m.typed >= it.first } ?: return null
        if (memory.typedTold(m.today) >= n) return null
        memory.typedTold(m.today, n)
        return Speech(Say.of(said))
    }

    private fun thread(): Speech {
        threads++
        val lines = SharkTalk.deal(SharkTalk.THREADS)
        return Speech(lines.map { Say(Script.of(it), breathMs = 1500L + rnd.nextInt(900)) }, thread = true, move = if (lines.any { it == "……" }) "wiggle" else null)
    }

    private fun ask(m: Moment): Speech? {
        if (asked || m.private || m.night) return null
        val lately = memory.answers().filter { ChronoUnit.DAYS.between(it.day, m.today) < ASK_AGAIN_DAYS }.map { it.ask }.toSet()
        val all = SharkAsk.ALL.filter { it.id !in lately && (it.id != "today" || m.hour >= 17) }
        if (all.isEmpty()) return null
        asked = true
        val a = all[rnd.nextInt(all.size)]
        return Speech(Say.of(a.question, ask = a))
    }

    /** A cold joke: the set-up, a longer breath, the answer, and now and then what it thinks of it. */
    fun joke(): Speech {
        joking = true
        val told = Say.of(SharkTalk.deal(SharkTalk.JOKES), breathMs = 1900L, holdMs = 3600L)
        val after = if (rnd.nextInt(10) < 5) Say.of(SharkTalk.deal(SharkTalk.JOKE_AFTER)) else emptyList()
        return Speech(told + after)
    }

    /** A line for nobody in particular, over whatever it is doing. */
    private fun mutter(): Speech {
        muttered = true
        when (rnd.nextInt(9)) {
            0 -> return Speech(Say.of(SharkWords.SING.random(random()), Manner.HUM), film = "sing")
            1 -> return Speech(Say.of(SharkWords.LAPTOP.random(random()), Manner.LOW), film = "laptop")
            2 -> return Speech(Say.of(SharkWords.FISH.random(random()), Manner.LOW), film = "fish")
            3 -> return Speech(Say.of(SharkTalk.deal(SharkTalk.SNEEZE), breathMs = 900L), film = "sneeze", move = "shake")
            4 -> return Speech(Say.of(SharkTalk.deal(SharkTalk.DOZE), Manner.DROWSY, holdMs = 5000L) + Say.of(SharkTalk.deal(SharkTalk.DOZED)).map { if (it.more) it else Say(it.script, breathMs = 4200L) }, film = "nap")
            5 -> return Speech(Say.of(SharkTalk.deal(SharkTalk.WAVE)), film = "wave")
            6 -> return Speech(Say.of(SharkTalk.deal(SharkTalk.STRETCH), Manner.LOW), film = "stretch", move = "hop")
        }
        val l = SharkTalk.deal(SharkTalk.MUTTER)
        return Speech(Say.of(l, if ("哼" in l || "啦，" in l) Manner.HUM else Manner.LOW, holdMs = 2400L), gapMs = 1200L + rnd.nextInt(2200))
    }

    /** Nobody has done anything for a while. Between two things for you it is busy with itself. */
    fun idle(m: Moment): Speech {
        turns++
        if (m.night) return if (!muttered) Speech(Say.of(SharkTalk.deal(SharkTalk.NIGHT), Manner.LOW)).also { muttered = true } else nap()
        if (m.private) return mutter()
        if (turns > 1 && !muttered) return mutter()
        muttered = false
        story(m)?.let { return it }
        if (rnd.nextInt(10) < 4) later(m)?.let { return it }
        if (turns >= 2 && rnd.nextInt(10) < 6) ask(m)?.let { return it }
        if (rnd.nextInt(10) < 5) typed(m)?.let { return it }
        if (threads < THREADS_BEFORE_JOKES) {
            // today's lines from an AI go as soon as they are turned off or replaced
            if (extrasFrom != m.extras) { extrasFrom = m.extras; extras.clear() }
            if (m.extras.isNotEmpty() && rnd.nextInt(3) == 0) {
                threads++
                if (extras.isEmpty()) extras.addAll(m.extras.shuffled(random()))
                return Speech(Say.of(extras.removeFirst()))
            }
            return thread()
        }
        if (!joking) {
            joking = true
            return Speech(Say.of(SharkTalk.deal(SharkTalk.JOKES_START)) + joke().says, move = "hop")
        }
        return joke()
    }

    fun nap() = Speech(Say.of(SharkTalk.deal(SharkTalk.DOZE), Manner.DROWSY, holdMs = 5000L), film = "nap", gapMs = 7000L)
    fun hum() = Speech(Say.of("{sing}啦～啦啦～啦，啦啦～啦～", Manner.HUM, holdMs = 1800L) + Say.of("{shy}……还行吧？"), film = "sing")

    /**
     * Its answer to a pat: [scene] when the thought just started can be finished; [broken] when it was
     * in the middle of telling something.
     */
    fun poked(m: Moment, scene: SharkTalk.Scene?, broken: Boolean): Speech {
        joking = false
        if (scene != null) { pokes++; return Speech(listOf(Say(scene.two, holdMs = 2800L, scene = scene, reply = true))) }
        val nth = if (m.private) 0 else memory.patted()
        SharkTalk.PATS[nth]?.let { pokes++; return Speech(Say.of(it, holdMs = 3600L), move = "hop") }
        if (!broken && !m.private && pokes == 0) {
            pokes++
            val s = SharkTalk.deal(if (m.night) SharkTalk.QUIET else SharkTalk.TOUCHED)
            return Speech(listOf(Say(s.one, holdMs = 2800L, scene = s)), move = if (s == SharkTalk.Scene.TAIL) "turn" else null)
        }
        pokes++
        val raw = when {
            broken -> SharkTalk.deal(SharkTalk.INTERRUPTED)
            !m.night && rnd.nextInt(100) < 4 -> SharkTalk.deal(SharkTalk.RARE)
            else -> SharkTalk.deal(SharkTalk.POKED[(pokes - 2).coerceIn(0, SharkTalk.POKED.lastIndex)])
        }
        val move = if (m.night || "听" in raw || "慢慢" in raw) null else if ("鳍" in raw || "碰" in raw) "wiggle" else SharkTalk.deal(PAT_MOVES)
        return Speech(Say.of(raw, if (m.night) Manner.LOW else Manner.PLAIN, holdMs = 2800L), move = move)
    }

    /** What was chosen, and what 小K makes of it. */
    fun answer(m: Moment, ask: SharkAsk, i: Int): Speech {
        val o = ask.options[i]
        if (!m.private && (o.later.isNotEmpty() || o.tell != null)) memory.answered(ask.id, i, m.today)
        val reply = if (o.reply.isEmpty()) emptyList() else Say.of(o.reply)
        return when (o.act) {
            "joke" -> joke()
            "hum" -> hum()
            "nap" -> Speech(reply + nap().says + Say.of("{wow}……换我了？"))
            else -> Speech(reply)
        }
    }

    /** Today's fortune, drawn once a day (asked again, it says what came out). */
    fun fortune(m: Moment, animated: Boolean): Speech {
        joking = false
        val day = m.today.toString()
        val had = if (m.private) "" else prefs.state.getString(FORTUNE, "").orEmpty()
        if (had.substringBefore('\t') == day) {
            val f = had.substringAfter('\t')
            return Speech(listOf(Say(Script.of("{smug}今天已经抽过啦：${f.substringBefore('|')}\n${f.substringAfter('|')}"), holdMs = 4200L)), move = "wiggle")
        }
        val f = SharkTalk.deal(SharkTalk.FORTUNES)
        if (!m.private) prefs.state.edit().putString(FORTUNE, "$day\t$f").apply()
        val face = when (f[0]) { '大' -> if (f.startsWith("大吉")) "star" else "wow"; '凶' -> "hide"; else -> "happy" }
        val result = Say(Script.of("{$face}今日运势：${f.substringBefore('|')}\n${f.substringAfter('|')}"), breathMs = 900L, holdMs = 5200L)
        return if (animated) Speech(listOf(Say(Script.of("{shut}" + SharkTalk.DRAWING)), result), move = "dance") else Speech(listOf(result))
    }

    private fun random() = kotlin.random.Random(rnd.nextLong())

    companion object {
        private val PAT_MOVES = listOf("wiggle", "hop", "turn", "dance")
        private const val THREADS_BEFORE_JOKES = 3
        /** The same thing is not asked again within so many days. */
        private const val ASK_AGAIN_DAYS = 30
        private const val LINE_SAID = "kay_home_line_said"
        private const val FORTUNE = "kay_fortune"
    }
}
