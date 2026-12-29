package com.kk.shurufa.ime

import android.content.Context
import com.kk.shurufa.Prefs
import com.kk.shurufa.keyboard.KayMemory
import com.kk.shurufa.keyboard.SharkDays
import com.kk.shurufa.keyboard.SharkTalk
import com.kk.shurufa.online.Llm
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/**
 * 小K: the small life that lives in the keyboard. It was born the day the keyboard was first used,
 * feels each key, sleeps while nobody types, says one line the first time the keyboard opens on a
 * new day, and talks when asked (接着聊, the 小K key). Nothing of what it is told is kept beyond
 * the conversation.
 *
 * The rules that keep it from being a nuisance: one line a day, never a question, gone at the
 * first touch; never in passwords, addresses or 临时模式; nothing typed is ever sent anywhere
 * unless the person is talking to it. With an AI service it writes its own line (one request a
 * day, asked the evening before) and talks; without one it has its own lines and its face.
 */
class Kay(private val context: Context, private val prefs: Prefs) {
    val name get() = prefs.kayName

    init {
        // 0.16.0 kept notes of conversations; it no longer does
        File(context.filesDir, "kay_memory.txt").delete()
    }

    // ---- age ----

    /** The day 小K was born: the keyboard's first day. */
    val born: LocalDate get() {
        val s = prefs.state.getString(Prefs.KAY_BORN, null)
        if (s != null) return runCatching { LocalDate.parse(s) }.getOrDefault(LocalDate.now())
        val today = LocalDate.now()
        prefs.state.edit().putString(Prefs.KAY_BORN, today.toString()).apply()
        return today
    }

    /** Days alive, counting the first as day 1. */
    fun age(today: LocalDate = LocalDate.now()) = ChronoUnit.DAYS.between(born, today).toInt() + 1

    // ---- the line of the day ----

    /** Whether the line of the day is still to be said ([field] is a plain, empty text field). */
    fun greetingDue(now: LocalTime = LocalTime.now(), today: LocalDate = LocalDate.now()): Boolean =
        prefs.kayGreet && now.hour >= 5 && prefs.state.getString(Prefs.KAY_GREETED, "") != today.toString()

    fun markGreeted(today: LocalDate = LocalDate.now(), line: String? = null) {
        val e = prefs.state.edit().putString(Prefs.KAY_GREETED, today.toString())
        if (line != null) e.putString(Prefs.KAY_LINE_LOG, (listOf("$today\t$line") + log().filter { it.first != today }.map { "${it.first}\t${it.second}" }).take(LOG_DAYS).joinToString("\n"))
        e.apply()
    }

    /** 一言 said lately, newest first: the day and the line. */
    fun log(): List<Pair<LocalDate, String>> = (prefs.state.getString(Prefs.KAY_LINE_LOG, "") ?: "").lineSequence().mapNotNull { l ->
        val d = runCatching { LocalDate.parse(l.substringBefore('\t')) }.getOrNull() ?: return@mapNotNull null
        d to l.substringAfter('\t').ifBlank { return@mapNotNull null }
    }.toList()

    /** Today's 一言: the one said this morning, or (not said yet) the one it would say. */
    fun todayLine(today: LocalDate = LocalDate.now()): String = log().firstOrNull { it.first == today }?.second ?: line(today)

    /** Today's line: the one the AI wrote for today, or else one of 小K's own. */
    fun line(today: LocalDate = LocalDate.now(), now: LocalTime = LocalTime.now()): String {
        val st = prefs.state
        if (prefs.kayAiGreet && st.getString(Prefs.KAY_LINE_FOR, "") == today.toString()) st.getString(Prefs.KAY_LINE, null)?.let { return it }
        return KayLines.local(today, now, age(today), yesterdayChars(today))
    }

    private fun yesterdayChars(today: LocalDate): Int =
        TypingStats.get(context).snapshot().days[today.minusDays(1).toString()]?.total ?: 0

    /** How much was typed today: the count, which is all there is of it. */
    fun typedToday(today: LocalDate = LocalDate.now()): Int =
        TypingStats.get(context).snapshot().days[today.toString()]?.total ?: 0

    /**
     * In the evening, tomorrow's line is asked for once (so the morning needs no waiting), with
     * what is known of tomorrow and how today went. Nothing typed is sent.
     */
    fun prefetch(now: LocalTime = LocalTime.now(), today: LocalDate = LocalDate.now()) {
        // the line is for the greeting: none asked for while greetings are off
        if (!prefs.kayGreet || !prefs.kayAiGreet || now.hour < 18) return
        val tomorrow = today.plusDays(1)
        val st = prefs.state
        if (st.getString(Prefs.KAY_LINE_FOR, "") == tomorrow.toString() || st.getString(Prefs.KAY_ASKED, "") == today.toString()) return
        val target = Llm.resolve(prefs, prefs.quickTarget.ifEmpty { prefs.aiProvider }) ?: return
        // like 云联想: within the budget, and only on Wi-Fi when that is asked for
        if (!com.kk.shurufa.online.AiBudget.mayAsk() || !prefs.quickAiNetworkOk()) return
        st.edit().putString(Prefs.KAY_ASKED, today.toString()).apply()
        val facts = KayLines.facts(tomorrow, age(tomorrow), TypingStats.get(context).snapshot().days[today.toString()]?.total ?: 0)
        val recent = log().take(5).map { it.second }
        Background.download({
            com.kk.shurufa.online.AiBudget.asked(prefs)
            Llm.completeQuick(prefs, target, own(prefs.kayPromptGreet) ?: KayLines.greetSystem(name), KayLines.greetUser(facts, recent))
        }) { raw ->
            val line = KayLines.cleanLine(raw) ?: return@download
            if (line.length > 26 || recent.any { KayLines.sameGreeting(it, line) }) return@download
            st.edit().putString(Prefs.KAY_LINE_FOR, tomorrow.toString()).putString(Prefs.KAY_LINE, line).apply()
        }
    }

    private companion object { const val LOG_DAYS = 30 }

    // ---- what it chatters on its page ----

    /** Lines an AI wrote for 小K's page today (none without one, or when 一言 is not written by AI). */
    fun chatter(today: LocalDate = LocalDate.now()): List<String> {
        val st = prefs.state
        if (!prefs.kayAiGreet || st.getString(Prefs.KAY_CHATTER_FOR, "") != today.toString()) return emptyList()
        return (st.getString(Prefs.KAY_CHATTER, "") ?: "").lines().filter { it.isNotBlank() }
    }

    /** Once a day, a handful of new things for 小K to say on its page (nothing typed is sent). */
    fun prefetchChatter(done: () -> Unit) {
        if (!prefs.kayAiGreet || prefs.kayQuiet) return
        val today = LocalDate.now().toString()
        val st = prefs.state
        if (st.getString(Prefs.KAY_CHATTER_FOR, "") == today || st.getString(Prefs.KAY_CHATTER_ASKED, "") == today) return
        val target = Llm.resolve(prefs, prefs.quickTarget.ifEmpty { prefs.aiProvider }) ?: return
        // like 云联想: within the budget, and only on Wi-Fi when that is asked for
        if (!com.kk.shurufa.online.AiBudget.mayAsk() || !prefs.quickAiNetworkOk()) return
        st.edit().putString(Prefs.KAY_CHATTER_ASKED, today).apply()
        val facts = KayLines.facts(LocalDate.now(), age(), 0)
        Background.download({
            com.kk.shurufa.online.AiBudget.asked(prefs)
            Llm.completeQuick(prefs, target, own(prefs.kayPromptChatter) ?: KayLines.chatterSystem(name), KayLines.greetUser(facts, emptyList()))
        }) { raw ->
            val lines = raw.lines().map { it.replace(Regex("^\\s*[-•*]?\\s*\\d*[.、)）]?\\s*"), "") }.map { KayLines.cleanLine(it) }.filterNotNull().filter { it.length <= 24 }.distinct().take(24)
            if (lines.size >= 5) { st.edit().putString(Prefs.KAY_CHATTER_FOR, today).putString(Prefs.KAY_CHATTER, lines.joinToString("\n")).apply(); done() }
        }
    }

    // ---- talking ----

    class Turn(val mine: Boolean, val text: String)
    /** This conversation, while the keyboard lives; the oldest turns fall away. */
    val talk = ArrayList<Turn>()

    /** How many times 小K was talked to today, against the day's cap. */
    fun mayTalk(): Boolean {
        val (day, n) = talkCount()
        return day != LocalDate.now().toString() || n < prefs.kayChatCap
    }

    fun talked() {
        val (day, n) = talkCount()
        val today = LocalDate.now().toString()
        prefs.state.edit().putString(Prefs.KAY_TALKS, "$today|${if (day == today) n + 1 else 1}").apply()
    }

    private fun talkCount(): Pair<String, Int> {
        val s = prefs.state.getString(Prefs.KAY_TALKS, "") ?: ""
        return s.substringBefore('|') to (s.substringAfter('|', "0").toIntOrNull() ?: 0)
    }

    /**
     * Who it is, for the chat. [life]: with what it has been up to today, so that asked "在干嘛" it
     * tells the same day as its page does, and with what was picked when it asked something there.
     */
    fun chatSystem(life: Boolean = true): String = own(prefs.kayPromptChat) ?: KayLines.chatSystem(name, age(),
        if (life && !prefs.incognito) SharkDays.sofar(LocalDate.now(), LocalTime.now().hour, SharkDays.seed(prefs)) else "",
        if (life && !prefs.incognito) KayMemory(prefs).forChat() else emptyList())

    /** The person's own prompt, its {名字} and {天数} filled in; null when they wrote none. */
    private fun own(p: String): String? = p.takeIf { it.isNotBlank() }?.replace("{名字}", name)?.replace("{天数}", age().toString())

    /** One turn of context, only from built-in lines. No editor text, disk writes or network work. */
    private class Cue(val scene: SharkTalk.Scene, val reply: Boolean, val at: Long)
    private var cue: Cue? = null
    fun sceneHeard(scene: SharkTalk.Scene?, reply: Boolean, now: Long = android.os.SystemClock.elapsedRealtime()) {
        cue = scene?.takeUnless { prefs.incognito || prefs.kayPromptChat.isNotBlank() }?.let { Cue(it, reply, now) }
    }

    fun chatUser(said: String, allowCue: Boolean = true, now: Long = android.os.SystemClock.elapsedRealtime()): String = buildString {
        val today = LocalDate.now()
        append("现在：").append(today).append(' ').append(KayLines.weekday(today.dayOfWeek)).append(' ')
            .append(LocalTime.now().toString().take(5)).append('\n')
        val moment = cue
        cue = null
        // Explicit chat only. Bound older messages even if the last answer was an article.
        val history = ArrayDeque<String>()
        var remaining = 2400
        for (t in talk.asReversed().take(10)) {
            if (remaining <= 0) break
            val body = t.text.take(remaining).dropLastWhile { it.isHighSurrogate() }.replace(Regex("[\\r\\n]+"), " ")
            history.addFirst(if (t.mine) "对方：" + body else "$name：" + body)
            remaining -= body.length
        }
        if (history.isNotEmpty()) {
            append("之前的对话（引用）\n")
            for (line in history) append("> ").append(line).append('\n')
        }
        if (moment != null && allowCue && !prefs.incognito && prefs.kayPromptChat.isBlank() && now - moment.at in 0L..45_000L) {
            append(if (moment.scene.waking) "刚刚被轻轻点醒" else "刚刚被摸了摸头")
            append("，我说过「").append(moment.scene.first).append("」")
            if (moment.reply) append("，又说「").append(moment.scene.second).append("」")
            append("。只在对方接这句话时顺着聊。换了话题就放下。\n")
        }
        append("这次对方说\n").append(said)
    }

    /** 小K's answer, kept in the conversation. */
    fun heard(said: String, raw: String): String {
        val answer = raw.trim()
        talk += Turn(true, said); talk += Turn(false, answer)
        while (talk.size > 20) talk.removeAt(0)
        return answer
    }

    /** Forgets this conversation. */
    fun forgetTalk() { talk.clear(); cue = null }

}
