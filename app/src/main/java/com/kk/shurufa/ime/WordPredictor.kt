package com.kk.shurufa.ime

import android.content.Context
import java.io.File
import java.util.PriorityQueue
import kotlin.math.ln

/**
 * 俄语联想: for a language written in words (Russian), completes the word being typed and,
 * after a space, suggests the next one from the one or two words before it.
 *
 * Two committed tables (see scripts/gen_predict_ru.py), searched in place like the Chinese ones:
 * `<lang>_words.txt` (word → how common, 1..250) and `<lang>_next.txt` (one word, two words or
 * ^ for a sentence start → what follows, best first). On top of them it learns what this person
 * writes: words they use (also ones the table lacks) and which word they put after which. That
 * memory is a small file in the app's own storage and never leaves the phone.
 */
class WordPredictor(private val context: Context, val lang: String) {
    @Volatile private var words: TsvIndex? = null
    @Volatile private var next: TsvIndex? = null

    private var history = WordHistory()
    private val used get() = history.used
    private val forms get() = history.forms
    /** The most common words of the table, for when nothing else fits. */
    @Volatile private var common: List<String> = emptyList()
    private val file get() = File(context.filesDir, "learned_$lang.tsv")
    private var dirty = false
    private var epoch = 0
    private var loading = false
    private var historyRead = false
    private val forgotten = HashSet<String>()

    // A public dictionary remains useful in a non-personalized field.
    internal var personal = true
    val ready get() = words != null
    /** 智能落点: which letter comes after which in this language; null until the table is read. */
    @Volatile internal var letters: LetterModel? = null
        private set

    init { synchronized(live) { live += this } }

    @Synchronized fun load() {
        if (words != null || loading) return
        loading = true
        Background.run {
            try {
                next = TsvIndex(context.assets.open("data/${lang}_next.txt").use { it.readBytes() })
                readLearned()
                val bytes = context.assets.open("data/${lang}_words.txt").use { it.readBytes() }
                common = readTable(bytes, 10)
                words = TsvIndex(bytes)
            } finally { synchronized(this) { loading = false } }
        }
    }

    /** A voluntary layout switch requires a common public word, even for
     * someone whose personal vocabulary contains an unusual transliteration. */
    internal fun layoutWord(typed: String): String? {
        val low = typed.lowercase()
        if ((score(low) ?: 0) < 110 || muted(low)) return null
        return show(low, typed)
    }

    // ---- what to offer ----

    /**
     * Words that start with [typed] (the letters right before the caret), best first. A typed
     * word that is itself a word comes first, so a finished word can be confirmed with a tap.
     * The words before it ([context], oldest first) favour what usually follows them.
     */
    fun complete(typed: String, context: List<String>, max: Int = 12): List<String> {
        val w = words ?: return emptyList()
        val low = typed.lowercase()
        if (low.isEmpty()) return emptyList()
        require(max >= 0)
        if (max == 0) return emptyList()
        val bonuses = HashMap<String, Double>()
        for ((word, weight) in followers(context)) bonuses.putIfAbsent(word, weight)
        val score = HashMap<String, Double>()
        // one letter: its most common words, found once (a scan of thousands of lines on every key otherwise)
        if (low.length == 1) for ((k, base) in topFor(w, low)) score[k] = base + (bonuses[k] ?: 0.0)
        else w.prefix(low, 4000) { k, v ->
            val base = v.substringBefore('\t').toIntOrNull() ?: 1
            score[k] = base + (bonuses[k] ?: 0.0)
        }
        // what this person writes, also words the table does not have: a word used a few times
        // outranks rare dictionary words
        if (personal) for ((k, n) in usedStarting(low)) {
            score[k] = (score[k] ?: (100.0 + (bonuses[k] ?: 0.0))) + 10 + 35 * ln(1.0 + n)
        }
        // 不再联想: words the person took off the suggestions stay off
        score.keys.removeAll { muted(it) }
        val ranked = bestCompletions(score, low, max)
        // the typed letters as a word of their own go first only when about as likely as the best
        // completion (как, but not the rare мо while 'могу' is meant)
        val own = score[low]
        val first = own != null && own >= (ranked.firstOrNull()?.score ?: 0.0) - 12
        return buildList {
            if (first) add(show(low, typed))
            for (candidate in ranked) {
                if (size == max) break
                add(show(candidate.word, typed))
            }
            if (!first && own != null && size < max) add(show(low, typed))
        }
    }

    private data class Completion(val word: String, val score: Double, val order: Int)

    private fun bestCompletions(scores: Map<String, Double>, typed: String, limit: Int): List<Completion> {
        // Keep just the candidates the bar can display. Equal scores retain their original order.
        val worstFirst = compareBy<Completion> { it.score }.thenByDescending { it.order }
        val best = PriorityQueue(minOf(limit, scores.size).coerceAtLeast(1), worstFirst)
        var order = 0
        for ((word, score) in scores) {
            if (word == typed) continue
            if (best.size == limit) {
                if (score.compareTo(best.element().score) <= 0) continue
                best.remove()
            }
            best.add(Completion(word, score, order++))
        }
        return best.sortedWith(worstFirst.reversed())
    }

    /** A word as it is shown: in the form this person writes it (Андрей, МГУ), else in the case typed. */
    private fun show(word: String, typed: String): String {
        val f = (if (personal) forms[word] else null) ?: tableForm(word)
        val allCaps = typed.length >= 2 && typed.all { !it.isLetter() || it.isUpperCase() }
        return if (f != null && !allCaps) f else matchCase(word, typed)
    }

    /** A word on the 不再联想 list (as written there, or in lowercase). */
    private fun muted(w: String) = Muted.has(context, w) || Muted.has(context, w.lowercase())

    /**
     * Learned words starting with [low]: the learned words kept sorted, so a key reads only the
     * ones that match instead of every word this person ever wrote.
     */
    private fun usedStarting(low: String): List<Pair<String, Int>> = synchronized(this) {
        val idx = usedIndex ?: java.util.TreeMap(used).also { usedIndex = it }
        idx.subMap(low, low + '\uffff').map { it.key to it.value }
    }
    /** Incremental prefix index. Rebuild only after bulk loads, aging or eviction. */
    private var usedIndex: java.util.TreeMap<String, Int>? = null
    private var frequent: List<String>? = null

    private fun recordUse(word: String, count: Int) {
        val n = count.coerceAtMost(WordHistory.MAX_COUNT)
        used[word] = n
        usedIndex?.put(word, n)
        if (used.size > MAX_WORDS) {
            history.trim()
            usedIndex = null
            frequent = null
            return
        }
        // Counts only increase between rebuilds, so at most one new word can enter the six.
        frequent = frequent?.let { top ->
            val candidates = if (word in top) top else top + word
            candidates.sortedByDescending { used[it] }.take(6)
        }
    }

    private fun mostUsed(): List<String> = synchronized(this) {
        frequent ?: used.entries.sortedByDescending { it.value }.take(6).map { it.key }.also { frequent = it }
    }

    /** [word] taken off the suggestions: what was learned of it goes too. */
    fun forget(word: String) {
        val low = word.lowercase()
        synchronized(this) {
            if (!historyRead) forgotten += low
            history.forget(low)
            usedIndex?.remove(low); frequent = null; kept.remove(low); dirty = true
        }
    }

    /** The best-scored words starting with the letter [low], by letter, read once each. */
    private val tops = HashMap<String, List<Pair<String, Int>>>()

    private fun topFor(w: TsvIndex, low: String): List<Pair<String, Int>> = synchronized(tops) {
        tops.getOrPut(low) {
            val all = ArrayList<Pair<String, Int>>()
            w.prefix(low, 4000) { k, v -> all += k to (v.substringBefore('\t').toIntOrNull() ?: 1) }
            all.sortedByDescending { it.second }.take(TOP_PER_LETTER)
        }
    }

    /** What may come after [context] (oldest first; empty or ending a sentence: a sentence start). */
    fun following(context: List<String>, capital: Boolean, max: Int = 12): List<String> {
        if (words == null) return emptyList()
        val out = LinkedHashMap<String, Double>()
        val follows = followers(context)
        follows.forEachIndexed { i, (word, weight) -> out[word] = (out[word] ?: 0.0) + weight - i * 0.01 }
        // never nothing: after a word the tables do not know (a name), the words this person uses
        // most, then the most common ones
        if (out.size < max) {
            if (personal) mostUsed()
                .forEachIndexed { i, w -> if (w !in out) out[w] = 40.0 - i }
            common.forEachIndexed { i, w -> if (w !in out) out[w] = 20.0 - i }
        }
        return out.entries.sortedByDescending { it.value }.map { it.key }.filter { !muted(it) }.take(max)
            .map { w -> (if (personal) forms[w] else null) ?: tableForm(w) ?: if (capital) w.replaceFirstChar { c -> c.uppercase() } else w }
    }

    // ---- 自动纠错 ----

    /** Words put back after a correction (backspace or the 原 chip): never corrected again. */
    private val kept = LinkedHashSet<String>()

    private fun score(word: String): Int? = words?.get(word)?.substringBefore('\t')?.toIntOrNull()

    /**
     * 自动纠错, on purpose cautious: what [typed] (a word just finished with a space or punctuation)
     * should become, or null to leave it. It corrects only
     *  - a word the table does not have that is one slip (a neighbouring key, two letters swapped,
     *    a letter doubled or missed) away from a common word, and clearly the likeliest one
     *    (teh → the, рпивет → привет);
     *  - in English, I and its contractions (i → I, im → I'm, dont → don't).
     * A word the table has stays, however rare: Басков, взяло and aloe are words too.
     * Never a word this person has used (or written in their own form), a word put back
     * after a correction, a capitalised word inside a sentence (a name), or capitals elsewhere (МГУ).
     *
     * Which word is likeliest is weighed as a noisy channel does it: how common the word is, how
     * easily that slip happens (two letters swapped or one doubled far oftener than one left out
     * from nowhere, the first letter hardly ever wrong), and whether it is what usually follows
     * [context], the words before it. Something nobody says there, a slip nobody makes, or two
     * words that explain it as well: left alone. AutocorrectReplayTest measures it.
     */
    fun correction(typed: String, sentenceStart: Boolean, context: List<String> = emptyList()): String? {
        val dictionary = words ?: return null
        if (typed.isEmpty() || typed.length > 24 || languageOf(typed) != lang) return null
        if (!typed.all { isWordChar(it) } || typed.drop(1).any { it.isUpperCase() }) return null
        if (typed[0].isUpperCase() && !sentenceStart) return null
        val low = typed.lowercase()
        if (personal) synchronized(this) { if (low in kept || used.containsKey(low) || forms.containsKey(low)) return null }
        val own = score(low)
        if (lang == "en") {
            tableForm(low)?.let { f -> if (low.startsWith("i") && (f.length == 1 || f[1] == '\'') && f.startsWith("I")) return f.takeIf { it != typed } }
            if (own != null && own < 140) for (i in 1 until low.length) {
                val c = low.substring(0, i) + "'" + low.substring(i)
                if (!c.contains("n't") && !c.startsWith("i'")) continue
                val sc = score(c) ?: continue
                if (sc >= own + 60) return show(c, typed)
            }
        }
        // a word the table has is a word, however rare (Басков, взяло, aloe): never replaced
        if (own != null || low.length < 3) return null
        // Russian spreads a word over a dozen forms, each of them the rarer for it: its bar is lower
        val floor = (if (low.length == 3) 152 else if (lang == "ru") 92 else 100) * NATS
        val expected = expected(context)
        var best: String? = null
        var bestScore = Float.NEGATIVE_INFINITY
        var runnerUp = Float.NEGATIVE_INFINITY
        slips(low, dictionary) { candidate, cost ->
            val points = if (candidate == low) null else score(candidate)
            if (points != null) {
                val s = points * NATS - cost + (expected[candidate] ?: 0f)
                when {
                    // what the slip costs tells the candidates apart; against the bar only a part of
                    // it counts, or a letter left out of a less common word would never be put back
                    s < floor - 0.3f * cost -> {}
                    candidate == best -> bestScore = maxOf(bestScore, s)
                    s > bestScore -> { runnerUp = bestScore; bestScore = s; best = candidate }
                    s > runnerUp -> runnerUp = s
                }
            }
        }
        // the longer the word, the less it is chance that it is one slip from another
        val clear = 1.5f - 0.12f * (minOf(low.length, 9) - 5).coerceAtLeast(0)
        return best?.takeIf { bestScore - runnerUp >= clear }?.let { show(it, typed) }
    }

    /** What usually follows [context], as a head start in nats: this person's own pairs first, then the tables'. */
    private fun expected(context: List<String>): Map<String, Float> {
        val n = next ?: return emptyMap()
        val ctx = context.map { it.lowercase() }
        val last = ctx.lastOrNull() ?: "^"
        val out = HashMap<String, Float>()
        fun row(words: List<String>, lead: Float) = words.forEachIndexed { i, w -> val v = lead - 0.18f * i; if (v > (out[w] ?: 0f)) out[w] = v }
        if (personal) synchronized(this) {
            history.after[last]?.entries?.filter { it.value >= 2 }?.sortedByDescending { it.value }?.take(6)?.map { it.key }
        }?.let { row(it, 3.8f) }
        if (ctx.size >= 2) n[ctx.takeLast(2).joinToString(" ")]?.let { row(it.split(' '), 3.6f) }
        n[last]?.let { row(it.split(' '), 3.2f) }
        return out
    }

    /** The word was put back after a correction: it stays as written from now on. */
    fun keep(word: String, learn: Boolean) {
        if (!personal) return
        val w = word.lowercase()
        synchronized(this) {
            kept += w
            if (kept.size > 128) kept.remove(kept.first())
            if (learn) { recordUse(w, maxOf(2, (used[w] ?: 0) + 1)); dirty = true }
        }
    }

    /**
     * Every word one slip away from [w], with how rarely that slip is made (in nats): two letters
     * swapped, a neighbouring key, one too many, one missed. A wrong first letter costs extra.
     */
    private inline fun slips(w: String, dictionary: TsvIndex, found: (String, Float) -> Unit) {
        val near = NEAR.getValue(lang)
        val letters = ALPHABET.getValue(lang)
        for (i in w.indices) {
            val opening = if (i == 0) 1.2f else 0f
            near[w[i]]?.let { for (c in it) found(w.substring(0, i) + c + w.substring(i + 1), 0.5f + opening) }
            if (i + 1 < w.length && w[i] != w[i + 1]) found(w.substring(0, i) + w[i + 1] + w[i] + w.substring(i + 2), 0.2f)
            // one too many: a letter pressed twice or a neighbour caught with it
            val prev = w.getOrNull(i - 1); val next = w.getOrNull(i + 1)
            val twice = w[i] == prev || w[i] == next
            if (w.length > 3 && (twice || near[w[i]]?.let { n -> (prev != null && prev in n) || (next != null && next in n) } == true))
                found(w.removeRange(i, i + 1), (if (twice) 0f else 0.9f) + opening)
        }
        // one missed (only in longer words: in short ones almost anything is a letter away)
        if (w.length >= 4) for (i in 1..w.length) {
            val prefix = w.substring(0, i)
            // All later insertions would have this same prefix, too.
            if (!dictionary.hasPrefix(prefix)) break
            val suffix = w.substring(i)
            // a double letter typed once is missed far more easily than one out of nowhere
            for (c in letters) found(prefix + c + suffix, if (c == w[i - 1] || c == w.getOrNull(i)) 0.3f else 1.5f)
        }
    }

    /** How the table says a word is written inside a sentence, when not in lowercase (Москва, I, Tom). */
    private fun tableForm(word: String): String? = words?.get(word)?.substringAfter('\t', "")?.takeIf { it.isNotEmpty() }

    /** Goes through a words table once: returns its [n] best-scored words, and counts its letters ([letters]). */
    private fun readTable(bytes: ByteArray, n: Int): List<String> {
        val best = java.util.PriorityQueue<Pair<String, Int>>(compareBy { it.second })
        val counter = LetterModel.Counter(if (lang == "ru") LetterModel.Alphabet.CYRILLIC else LetterModel.Alphabet.LATIN)
        var start = 0
        for (i in bytes.indices) {
            if (bytes[i] != '\n'.code.toByte()) continue
            val end = if (i > start && bytes[i - 1] == '\r'.code.toByte()) i - 1 else i
            val line = String(bytes, start, end - start, Charsets.UTF_8)
            start = i + 1
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            val sc = line.substring(tab + 1).substringBefore('\t').toIntOrNull() ?: continue
            val word = line.substring(0, tab)
            counter.word(word, LetterModel.damped(kotlin.math.exp(sc * NATS)))
            best.add(word to sc)
            if (best.size > n) best.poll()
        }
        letters = counter.build(runsOn = false, loose = 0.04f)
        return best.sortedByDescending { it.second }.map { it.first }
    }

    /** Candidates for what follows [context], with weights: learned pairs first, then the tables. */
    private fun followers(context: List<String>): List<Pair<String, Double>> {
        val n = next ?: return emptyList()
        val ctx = context.map { it.lowercase() }
        val out = ArrayList<Pair<String, Double>>()
        val last = ctx.lastOrNull() ?: "^"
        if (personal) history.after[last]?.entries?.sortedByDescending { it.value }?.take(6)?.forEach { (w, c) ->
            out += w to 120.0 + 30 * ln(1.0 + c)
        }
        if (ctx.size >= 2) n[ctx.takeLast(2).joinToString(" ")]?.split(' ')?.forEachIndexed { i, w -> out += w to 100.0 - i * 6 }
        n[last]?.split(' ')?.forEachIndexed { i, w -> out += w to 80.0 - i * 5 }
        return out
    }

    // ---- learning ----

    /**
     * [word] was written after [context] (oldest first). [sentenceStart]: it opened a sentence, so a
     * capital says nothing about the word itself.
     */
    fun learn(context: List<String>, word: String, sentenceStart: Boolean = false) {
        val w = word.lowercase()
        if (!personal || w.length !in 2..WordHistory.MAX_LENGTH || languageOf(w) != lang) return
        synchronized(this) {
            recordUse(w, (used[w] ?: 0) + 1)
            if (w !in used) return
            // the written form: a capital inside a sentence (Леонидович) or capitals throughout (МГУ)
            // is how the word is written; a capital opening a sentence only for a word the table lacks
            if (word != w) {
                val caps = word.length >= 2 && word.all { !it.isLetter() || it.isUpperCase() }
                if (!sentenceStart || caps || (words?.get(w) == null && forms[w] == null)) {
                    if (word != tableForm(w)) forms[w] = word else forms.remove(w)
                }
            } else if (!sentenceStart) forms.remove(w)
            val prev = context.lastOrNull()?.takeIf { it.length <= WordHistory.MAX_LENGTH && languageOf(it) == lang }?.lowercase() ?: "^"
            history.pair(prev, w)
            dirty = true
        }
    }

    /** Clearing wins over outstanding reads and writes. File operations run on
     * the same serial worker, so a later save of genuinely new words survives. */
    @Synchronized fun clearLearned() {
        epoch++
        history = WordHistory()
        historyRead = true
        forgotten.clear()
        kept.clear()
        usedIndex = null
        frequent = null
        dirty = false
        Background.run {
            file.delete()
            File(file.path + ".tmp").delete()
        }
    }

    /** The keyboard can hide before a dictionary finishes loading. Defer the
     * snapshot too, so both existing history and the first few words survive. */
    fun save() {
        val token = synchronized(this) {
            if (!dirty) return
            dirty = false
            epoch
        }
        Background.run {
            if (!readLearned()) {
                synchronized(this) { if (epoch == token) dirty = true }
                return@run
            }
            val snapshot = synchronized(this) {
                if (token != epoch) return@run
                history.snapshot()
            }
            val tmp = File(file.path + ".tmp")
            try {
                snapshot.write(tmp)
                synchronized(this) {
                    if (token == epoch) tmp.replaceSnapshot(file)
                }
            } catch (_: java.io.IOException) {
                synchronized(this) { if (token == epoch) dirty = true }
            } finally { tmp.delete() }
        }
    }

    /** Never hold up a key while opening the history. On a read error leave
     * the user's file untouched, but keep the public tables available. */
    private fun readLearned(): Boolean {
        val token = synchronized(this) {
            if (historyRead) return true
            epoch
        }
        val disk = try { WordHistory.read(file, lang) } catch (_: java.io.IOException) { return false }
        synchronized(this) {
            if (token != epoch) return true
            forgotten.forEach { disk.forget(it) }
            forgotten.clear()
            disk.merge(history)
            history = disk
            historyRead = true
            dirty = dirty || disk.changed
            usedIndex = null
            frequent = null
        }
        return true
    }

    companion object {
        /** A point of a word's score, as a natural log of how often it is said (see scripts/gen_predict_words.py). */
        private const val NATS = 0.0684f
        const val MAX_WORDS = 6000
        /** Words kept per first letter: far more than a list shows, so the context can still reorder them. */
        private const val TOP_PER_LETTER = 400
        /** How often learned counts are halved. */
        const val AGE_MONTHS = 3
        private val live = java.util.Collections.newSetFromMap(java.util.WeakHashMap<WordPredictor, Boolean>())

        /** Forgets everything learned in every language (the settings' button). */
        fun clearAll(context: Context) {
            synchronized(live) { live.toList() }.forEach { it.clearLearned() }
            for (l in LANGS) {
                File(context.filesDir, "learned_$l.tsv").delete()
                File(context.filesDir, "learned_$l.tsv.tmp").delete()
            }
        }
        /** Keys next to each key on the layouts (ЙЦУКЕН, QWERTY), rows offset half a key. */
        private val ROWS = mapOf(
            "ru" to listOf("йцукенгшщзхъ", "фывапролджэ", "ячсмитьбю"),
            "en" to listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"),
        )
        private val ALPHABET = ROWS.mapValues { (_, r) -> r.joinToString("") }
        private val NEAR: Map<String, Map<Char, String>> = ROWS.mapValues { (_, rows) ->
            val m = HashMap<Char, StringBuilder>()
            fun link(a: Char, b: Char) { m.getOrPut(a) { StringBuilder() }.append(b); m.getOrPut(b) { StringBuilder() }.append(a) }
            for ((r, row) in rows.withIndex()) for ((i, c) in row.withIndex()) {
                row.getOrNull(i + 1)?.let { link(c, it) }
                // the row below sits half a key to the right: under c are its i-1 and i
                rows.getOrNull(r + 1)?.let { below -> below.getOrNull(i)?.let { link(c, it) }; below.getOrNull(i - 1)?.let { link(c, it) } }
            }
            m.mapValues { it.value.toString() }
        }

        /** Languages that have tables. */
        val LANGS = setOf("ru", "en")

        /** Stay out of mixed-script identifiers, Greek, and non-words. */
        internal fun languageOf(token: String): String? {
            var language: String? = null
            for (ch in token) {
                if (ch == '-' || ch == '\'' || ch == '’') continue
                val script = when (Character.UnicodeScript.of(ch.code)) {
                    Character.UnicodeScript.LATIN -> "en"
                    Character.UnicodeScript.CYRILLIC -> "ru"
                    else -> return null
                }
                if (language != null && language != script) return null
                language = script
            }
            return language
        }

        /** split() intentionally stops at digits. Don't then treat the tail of an ID,
         * URL, handle, or email as an ordinary word to replace, complete or remember. */
        internal fun standalone(before: String, typed: String): Boolean {
            val end = before.length - typed.length
            return standaloneAt(before, end)
        }

        private fun standaloneAt(before: String, end: Int): Boolean {
            if (end <= 0) return true
            val ch = before[end - 1]
            if (ch.isDigit() || ch in "_@#/\\+=%&" || Character.getType(ch) == Character.NON_SPACING_MARK.toInt()) return false
            if (ch == '.' && end >= 2 && before[end - 2].isLetterOrDigit()) return false
            return true
        }

        /** The word's case follows what was typed: Привет for Пр…, ПРИВЕТ for ПР… */
        fun matchCase(word: String, typed: String): String = when {
            typed.length >= 2 && typed.all { !it.isLetter() || it.isUpperCase() } -> word.uppercase()
            typed.firstOrNull()?.isUpperCase() == true -> word.replaceFirstChar { it.uppercase() }
            else -> word
        }

        /**
         * A letter that can be part of a word: Latin, Cyrillic or Greek, and a hyphen or apostrophe
         * inside one. Not Chinese, so 这是Андрей ends the context at А.
         */
        fun isWordChar(c: Char): Boolean {
            // Keep a manually stressed word together. languageOf intentionally
            // declines the combining mark, so no suffix is corrected or learned.
            if (c == '\u0301') return true
            if (c == '-' || c == '\'' || c == '’') return true
            if (!c.isLetter()) return false
            val s = Character.UnicodeScript.of(c.code)
            return s == Character.UnicodeScript.LATIN || s == Character.UnicodeScript.CYRILLIC || s == Character.UnicodeScript.GREEK
        }

        /**
         * Splits the text before the caret: the word being typed (letters right before the caret)
         * and up to two whole words before it, oldest first. A sentence end or other punctuation
         * between words breaks the context.
         */
        fun split(before: String): Pair<String, List<String>> {
            var i = before.length
            while (i > 0 && isWordChar(before[i - 1])) i--
            val typed = before.substring(i).trimStart('-', '\'', '’')
            val rest = before.substring(0, i)
            val ctx = ArrayList<String>()
            var j = rest.length
            for (n in 0 until 2) {
                var k = j
                while (k > 0 && rest[k - 1] == ' ') k--
                if (k == j && n == 0 && j > 0) break           // not a space before the word: no context
                val end = k
                while (k > 0 && isWordChar(rest[k - 1])) k--
                // A handle, address or ID is not a word even when it is the PREVIOUS
                // token. Otherwise its tail is saved as a context on the next space.
                if (k == end || !standaloneAt(rest, k)) break
                val token = rest.substring(k, end).trim('-', '\'', '’')
                if (token.isEmpty()) break
                ctx.add(0, token)
                j = k
            }
            return typed to ctx
        }

        /** Whether the text before the caret ends a sentence (or is empty): the next word is capitalised. */
        fun sentenceStart(before: String): Boolean {
            val last = before.lastOrNull { it == '\n' || it == '\r' || !it.isWhitespace() }
            return last == null || last in ".!?…\n\r"
        }
    }
}
