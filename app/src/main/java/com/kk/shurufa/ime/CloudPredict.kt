package com.kk.shurufa.ime

import android.os.Handler
import android.os.Looper
import com.kk.shurufa.Prefs
import com.kk.shurufa.online.AiBudget
import com.kk.shurufa.online.Llm

/**
 * 云联想 (off unless turned on): when typing pauses where suggestions show (after a Chinese word
 * is committed, after a space in Russian or English, after a suggestion is picked), the AI service
 * set for 改写 is asked how the text goes on, and up to three short continuations join the front
 * of the suggestions, marked 云. It sees the last few dozen characters (a setting) before the caret and
 * nothing else; it is never asked in passwords, addresses, fields that ask not to be learned
 * from, or in 临时模式.
 *
 * Compared before choosing (Nov 2026): keyless cloud pinyin (Google Input Tools) gave what 雾凇
 * already gives; search suggestions are fast but read like searches (…歌词, …怎么回复) and miss
 * chat; the AI service gave three chat-like continuations in 0.5–0.75 s with Gemini 3.5 Flash
 * Lite, in Chinese, Russian and English alike.
 *
 * Waiting kept under a second (Nov 2026): the pause is short (300 ms), and none at all after the
 * end of a sentence; while pinyin waits on the bar, the text it would make with its first
 * candidate is asked ahead ([prefetch]), so the continuations are there or on their way when
 * space takes it; text that goes on the way a continuation said gets the rest of it at once,
 * without asking; and the connection to the service is opened when the keyboard opens ([warm]).
 */
class CloudPredict(private val prefs: Prefs, private val onReady: () -> Unit) {
    private val ask = QuickAsk(prefs)
    private val main = Handler(Looper.getMainLooper())
    private var ahead: Runnable? = null
    private var forText = ""
    private var answer: List<String> = emptyList()
    /** Recent answers, so going back to the same text needs no new request. */
    private val cache = object : LinkedHashMap<String, List<String>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?) = size > 24
    }

    /** The continuations for exactly [before] (the text before the caret), if they came. */
    fun answerFor(before: String): List<String> = if (before.isNotEmpty() && keyOf(before) == forText) answer else emptyList()

    /**
     * What is sent: the last few dozen characters before the caret, from the start of the line
     * (a new line in a chat is a new message, often in another language: the one before would
     * only lead the continuations astray).
     */
    private fun keyOf(before: String) = lastLine(before, prefs.cloudContext)

    /** A field boundary also ends reuse of the previous field's private context. */
    fun clear() {
        pause()
        cache.clear()
    }

    /** A new composition cancels pending work, but not accepted continuation prefixes. */
    fun pause() {
        ask.cancel()
        ahead?.let(main::removeCallbacks)
        ahead = null
        forText = ""
        answer = emptyList()
    }

    /** Called when suggestions show for [before]; asks after a short pause if this text is new. */
    fun update(before: String, allowed: Boolean) {
        ahead?.let(main::removeCallbacks)
        val key = keyOf(before)
        if (!prefs.cloudPredict || !allowed || key.isBlank() || key.trim().length < 2) { ask.cancel(); return }
        if (QuickAsk.privateContext(key)) { pause(); return }
        if (key == forText) { ask.drop(); return }
        // An unrelated repaint must not shorten the pause before sending text.
        if (ask.pending(key)) return
        cache[key]?.let { forText = key; answer = it; ask.drop(); return }
        // the text went on the way a continuation said: the rest of it, without asking
        continued(key)?.let { forText = key; answer = it; ask.drop(); return }
        send(key, if (sentenceEnd(key) && !prefs.powerSave()) 0L else prefs.cloudPauseNowMs) ?: ask.drop()
    }

    /**
     * While pinyin waits on the bar: asks ahead for the text that taking its first candidate
     * [first] would make, after a short pause. Not on mobile data or in 省电模式, and only while
     * the minute's budget has room to spare (what is asked ahead may not be taken).
     */
    fun prefetch(first: String, before: () -> String, allowed: Boolean) {
        ahead?.let(main::removeCallbacks)
        if (prefs.aiCandidate) { pause(); return }
        if (!prefs.cloudPredict || !allowed || first.isEmpty()) return
        val r = Runnable {
            ahead = null
            if (!prefs.cloudPredict || prefs.incognito) return@Runnable
            if (prefs.metered() || prefs.powerSave() || AiBudget.room() < AHEAD_ROOM) return@Runnable
            val key = keyOf(before() + first)
            if (QuickAsk.privateContext(key) || key.isBlank() || key.trim().length < 2 || key == forText || ask.pending(key) || cache.containsKey(key)) return@Runnable
            send(key, 0L)
        }
        ahead = r
        main.postDelayed(r, AHEAD_PAUSE_MS)
    }

    /** Asks for [key] after [pauseMs]; null when it may not be asked now. */
    private fun send(key: String, pauseMs: Long): Unit? {
        val target = Llm.resolve(prefs, prefs.quickTarget.ifEmpty { prefs.aiProvider }) ?: return null
        // within the keyboard's own budget, and not while the service asked to wait
        if (!AiBudget.mayAsk() || !prefs.quickAiNetworkOk()) return null
        val count = prefs.cloudCount
        ask.ask(key, pauseMs, { cancelled -> Llm.completeQuick(prefs, target, system(count), key, cancelled) }) { raw ->
            val list = parse(raw.orEmpty(), key, count)
            // a request that failed (no answer at all) is asked again next time; an answer is kept
            if (raw != null) cache[key] = list
            if (list.isNotEmpty()) { forText = key; answer = list; onReady() }
        }
        return Unit
    }

    private fun continued(key: String) = continuation(cache.entries.map { it.key to it.value }.asReversed(), key, prefs.cloudContext)

    /** Opens the connection to the service ahead of the first request (when the keyboard opens). */
    fun warm() {
        if (!prefs.cloudPredict || prefs.metered() || prefs.powerSave()) return
        val target = Llm.resolve(prefs, prefs.quickTarget.ifEmpty { prefs.aiProvider }) ?: return
        Background.ask { Llm.warm(prefs, target) }
    }

    companion object {
        /** How long pinyin waits on the bar before what it would make is asked ahead. */
        const val AHEAD_PAUSE_MS = 350L
        /** Requests the minute must still allow for one to be asked ahead (AI 候选 and 改写 need some). */
        const val AHEAD_ROOM = 4

        /**
         * What is left of a continuation given before (in [given], text and its continuations,
         * the latest first), when the text typed since is how that continuation began.
         */
        fun continuation(given: List<Pair<String, List<String>>>, key: String, window: Int = Int.MAX_VALUE): List<String>? {
            for ((k, list) in given) {
                val n = when {
                    key == k -> return null
                    key.startsWith(k) -> k.length
                    // A long sentence slides past the context limit. Require substantial,
                    // exact overlap at this boundary, never just a matching last word.
                    key.length == window && k.length >= 9 -> {
                        val minimum = maxOf(8, k.length * 2 / 3)
                        (minOf(k.length, key.length - 1) downTo minimum).firstOrNull {
                            k.regionMatches(k.length - it, key, 0, it)
                        } ?: continue
                    }
                    else -> continue
                }
                val typed = key.substring(n).trimStart()
                if (typed.isEmpty()) continue
                val rest = list.mapNotNull {
                    if (it.length <= typed.length || !it.startsWith(typed, ignoreCase = true) ||
                        joinsWord(it[typed.lastIndex], it[typed.length])) null
                    else it.substring(typed.length).trim().ifEmpty { null }
                }.distinct()
                if (rest.isNotEmpty()) return rest
            }
            return null
        }

        /** Stay within this paragraph and don't start the request on a dangling surrogate. */
        internal fun lastLine(before: String, limit: Int): String {
            val text = before.takeLast(limit.coerceAtLeast(0))
            val from = text.indexOfLast { it == '\n' || it == '\r' || it == '\u2028' || it == '\u2029' } + 1
            return text.substring(from).dropWhile { it.isLowSurrogate() }
        }

        private fun joinsWord(a: Char, b: Char): Boolean =
            (WordPredictor.isWordChar(a) && WordPredictor.isWordChar(b)) ||
                (a.isDigit() && b.isDigit()) || (a.isHighSurrogate() && b.isLowSurrogate())

        /** The text ends a sentence or a clause: a natural pause, so it is asked at once. */
        fun sentenceEnd(text: String): Boolean = text.trimEnd().lastOrNull()?.let { it in "，。！？；：…,.!?;:" } == true

        internal fun merge(local: List<String>, novel: List<String>): List<String> =
            (local.take(1) + novel + local.drop(1)).distinct()

        private fun system(n: Int) =
            "You are the next-phrase suggester of a phone keyboard. Given the text the user has typed so far " +
                "(it may end mid-sentence), suggest $n different short continuations they are likely to type next: " +
                "each 1 to 6 words (Chinese: 2 to 8 characters), natural for a chat message, in the same language " +
                "as the end of the text, written as the user. Match their tone and avoid assuming gender. Do not repeat the " +
                "text. One per line, nothing else."

        // A decimal, a negative temperature or an apostrophe can be the answer itself.
        private val bullet = Regex("""^(?:[-•*]\s+|[•*]|\d{1,2}(?:[、)）]|\.(?!\d)))\s*""")
        private val wrappers = setOf("\"\"", "“”", "「」", "‘’", "''", "«»")

        private fun trimEcho(line: String, context: String): String {
            if (context.isEmpty() || line.isEmpty()) return line
            if (context.endsWith(line, ignoreCase = true)) return ""
            // A model sometimes returns the full sentence. Only trim a repeated prompt
            // or a substantial suffix, keeping partial words and single characters intact.
            for (n in minOf(line.length - 1, context.length) downTo 2) {
                val start = context.length - n
                if (!context.regionMatches(start, line, 0, n, ignoreCase = true)) continue
                if (joinsWord(line[n - 1], line[n]) || (start > 0 && joinsWord(context[start - 1], context[start]))) continue
                val echoed = line.take(n)
                val enough = if (start == 0) echoed.count { it.isLetterOrDigit() } >= 2
                    else echoed.count { isCjk(it) } >= 3 || (n >= 6 && echoed.trim().any { it.isWhitespace() })
                if (enough) return line.drop(n).trimStart()
            }
            return line
        }

        fun parse(raw: String, before: String, max: Int = 3): List<String> {
            val context = before.trim()
            return raw.lineSequence().map { line ->
                val item = line.trim().replaceFirst(bullet, "")
                val plain = if (item.length >= 2 && item.first().toString() + item.last() in wrappers)
                    item.substring(1, item.lastIndex).trim() else item
                trimEcho(plain, context)
            }.filter { it.isNotBlank() && it.length <= 40 }
                .distinctBy { it.lowercase() }.take(max.coerceAtLeast(0)).toList()
        }
    }
}
