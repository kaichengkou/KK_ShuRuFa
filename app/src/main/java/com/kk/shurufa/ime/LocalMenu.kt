package com.kk.shurufa.ime

import android.content.Context
import java.io.FileInputStream
import java.nio.channels.FileChannel

/** One stable choice per composition generation. The bar and expanded grid may ask for
 * different page sizes, but share the same promotion and original Rime indices. */
internal class LocalMenu(private val context: Context, private val tones: PinyinTones) {
    @Volatile private var index: RescueIndex? = null
    internal val ready get() = index != null
    /** 智能落点 for pinyin; null until the index is read (or with 按键纠错 off). */
    internal val letters: LetterModel? get() = index?.letters
    @Volatile private var loading = false
    private var generation: Int? = null
    private var input = ""
    private var contextWords: List<String> = emptyList()
    private var preferred = -1
    private val ranker = SentenceRanker(tones)
    private var before = ""
    private var rank: SentenceRanker.Pick? = null
    private var foreign: Pair<String, String>? = null
    private var extra: RescueIndex.Match? = null
    private var indices: IntArray? = null
    private var arranged: Pair<List<String>, List<String>>? = null
    private var fetched = 0
    private var tidied = false
    private var extraFirst = false
    private var generated = false
    internal val lexicon get() = index
    @Volatile private var vocabEpoch = 0L
    @Volatile var vocabulary: FullPinyinLexicon? = null
        private set
    private var loadingWords = false

    fun dropVocabulary() {
        vocabEpoch++
        vocabulary = null
        loadingWords = false
    }

    fun prepareVocabulary(chars: SyllableChars) {
        if (vocabulary != null || loadingWords) return
        val epoch = vocabEpoch
        loadingWords = true
        Background.load({
            runCatching { FullPinyinLexicon.load(context, tones, chars::of) { epoch != vocabEpoch } }.getOrNull()
        }) { value ->
            if (vocabEpoch == epoch) {
                vocabulary = value
                loadingWords = false
            }
        }
    }
    internal val preceding get() = before
    private val edges = CharArray(80)
    private val nearby = CharArray(edges.size)
    private val strength = IntArray(edges.size)
    private val costs = IntArray(edges.size)
    private fun clearEdges() {
        edges.fill('\u0000'); nearby.fill('\u0000'); strength.fill(0); costs.fill(0)
    }
    private var taps = ""

    fun preload() {
        if (loading || index != null) return
        loading = true
        Background.run {
            try {
                val mapped = context.assets.openFd("rescue.kki").use { asset ->
                    // Use the raw file channel. Some Android releases offset the channel
                    // from createInputStream() themselves, others expose the whole APK.
                    FileInputStream(asset.fileDescriptor).use { stream ->
                        stream.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
                    }
                }
                // Read-only, reclaimable file pages. Pre-fault off the key thread.
                index = RescueIndex(mapped.load())
            } finally { loading = false }
        }
    }

    fun start(words: List<String>, context: String = "") {
        clear()
        contextWords = words
        before = context
    }

    fun clear() {
        triedGeneration = null; generation = null; input = ""; extra = null; preferred = -1; indices = null
        arranged = null; fetched = 0; tidied = false
        before = ""; rank = null; foreign = null
        contextWords = emptyList(); taps = ""; clearEdges()
    }

    fun record(before: String, letter: Char, alternate: Char?, other: Char? = null, weight: Int = 3, cost: Int = 0) {
        if (before.length >= edges.size) return
        if (!taps.startsWith(before)) clearEdges()
        taps = before + letter
        costs[before.length] = cost
        nearby[before.length] = other ?: '\u0000'
        strength[before.length] = if (alternate != null) weight else 0
        edges[before.length] = alternate ?: '\u0000'
    }

    private var triedGeneration: Int? = null

    fun trace(raw: String, gen: Int, preedit: String, deep: Boolean = false): TouchSentence.Trace? {
        if (gen != generation || gen == triedGeneration || raw != input || raw != taps ||
            raw.length !in (if (deep) 4..edges.size else 12..48) || preferred >= 0 || foreign != null || extra != null ||
            preedit.any(::isCjk) || (!deep && raw.indices.none { strength[it] >= 4 })) return null
        triedGeneration = gen
        return TouchSentence.Trace(raw, edges.copyOf(raw.length), nearby.copyOf(raw.length), strength.copyOf(raw.length), costs.copyOf(raw.length))
    }

    fun offer(raw: String, gen: Int, match: RescueIndex.Match, words: List<String>): Boolean {
        if (gen != generation || raw != input || raw != taps || preferred >= 0 || extra != null ||
            foreign != null || words.size < 2 || match.word in words || Muted.has(context, match.word) ||
            !tones.fullReading(match.word, match.syllables)) return false
        extra = match
        arranged = null
        return true
    }

    fun refine(raw: String, gen: Int, result: PauseDecoder.Result, words: List<String>, allowFirst: Boolean): Boolean {
        val match = result.match
        if (generation != gen || raw != input || preferred >= 0 || extra != null || foreign != null ||
            words.size < 2 || match.word == words.first() || !tones.fullReading(match.word, match.syllables) ||
            Muted.has(context, match.word)) return false
        val index = words.indexOf(match.word)
        val first = allowFirst && result.promote
        if (index >= 0) {
            if (index == 1 && !first) return false
            preferred = index
            rank = SentenceRanker.Pick(index, "整句", first)
        } else {
            extra = match
            generated = true
            extraFirst = first
        }
        arranged = null
        return true
    }

    fun generatedFirst(gen: Int, raw: String) = extraFirst && gen == generation && raw == input && extra != null

    fun original(i: Int) = indices?.getOrNull(i) ?: i

    fun corrected(i: Int, raw: String): RescueIndex.Match? =
        extra?.takeIf { original(i) == EXTRA && raw == input }

    fun mixed(i: Int, raw: String): String? =
        foreign?.first?.takeIf { original(i) == MIXED && raw == input }

    /** Space and punctuation must accept the same choice that is on screen. */
    fun promoted(gen: Int, raw: String): Int? =
        rank?.takeIf { it.first && gen == generation && raw == input }?.index

    data class Difference(val position: Int, val letter: Char, val preeditEnd: Int, val generation: Int)

    /** A long press can target the disputed syllable from either reading. */
    fun difference(i: Int, gen: Int, raw: String, preedit: String): Difference? {
        if (rank == null || i !in 0..1 || gen != generation || raw != input) return null
        val pair = arranged?.first ?: return null
        if (pair.size < 2 || pair[0].length != pair[1].length) return null
        val at = pair[0].indices.singleOrNull { pair[0][it] != pair[1][it] } ?: return null
        var syllable = 0
        for (k in preedit.indices) {
            if (preedit[k] !in 'a'..'z') continue
            if (preedit.getOrNull(k + 1)?.let { it in 'a'..'z' } == true) continue
            if (syllable++ == at) return Difference(at + 1, pair[i][at], k + 1, gen)
        }
        return null
    }

    fun arrange(gen: Int, raw: String, preedit: String, page: Pair<List<String>, List<String>>,
                recover: Boolean, allowPersonal: Boolean, model: SentenceModel? = null,
                personal: PersonalLanguageModel? = null, allowFirst: Boolean = false,
                mixed: MixedLexicon? = null, english: Boolean = false,
                russian: Boolean = false, opened: Boolean = false): Pair<List<String>, List<String>> {
        val (words, comments) = page
        if (gen != generation || raw != input) {
            input = raw
            generation = gen
            indices = null
            arranged = null
            fetched = 0
            tidied = false
            extra = null
            extraFirst = false
            generated = false
            foreign = null
            rank = ranker.rank(raw, preedit, before, words, comments, model,
                if (allowPersonal) personal else null, allowFirst)
                ?.takeUnless { Muted.has(context, words[it.index]) ||
                    (model != null && vocabulary?.damages(words[0], words[it.index]) == true) }
            preferred = rank?.index ?: -1
            if (words.isNotEmpty() && rank == null && preedit.none(::isCjk)) {
                foreign = mixed?.lookup(raw, english, russian)?.takeUnless {
                    words.first() == it.first || Muted.has(context, it.first) || Muted.has(context, it.first.lowercase())
                }
            }
            if (recover && raw.length in 12..22 && raw == taps && rank == null && foreign == null &&
                raw.all { it in 'a'..'z' } && preedit.none(::isCjk) && words.size >= 2 &&
                raw.indices.any { strength[it] >= 4 } && !tones.fullReading(words.first(), Preedit.syllables(preedit))) {
                extra = index?.pair(raw, edges, strength)?.takeIf { m ->
                    m.word !in words && !Muted.has(context, m.word) && tones.fullReading(m.word, m.syllables)
                }
            }
            if (raw.length in 2..11 && raw.all { it in 'a'..'z' } && preedit.none(::isCjk) &&
                words.isNotEmpty() && preferred < 0 && !words.first().equals(raw, ignoreCase = true)) {
                // Personal context can promote an existing choice without changing space.
                if (allowPersonal) {
                    search@ for (word in contextWords) {
                        for (i in 0 until minOf(16, words.size)) {
                            if (words[i] != word) continue
                            if (i > 1) preferred = i
                            break@search
                        }
                    }
                }
                if (preferred >= 0) foreign = null
                if (recover && preferred < 0 && foreign == null) {
                    val m = if (taps == raw) index?.recover(raw, edges, nearby, strength) else index?.recover(raw)
                    if (m != null && (0 until minOf(3, words.size)).none { words[it] == m.word } && !Muted.has(context, m.word) &&
                        !tones.canExplain(words.getOrNull(2), raw, m.word.length)) extra = m
                }
            }
        }
        // The grid fetches 300, then syncBar requests 20. Never shrink the grid's
        // mapping when serving the bar, or a later tap may commit its neighbour.
        val added = extra
        val other = foreign
        val pick = rank
        val cached = arranged
        if (cached != null && words.size <= fetched && (tidied || !opened)) {
            if (words.size == fetched) return cached
            val count = minOf(cached.first.size, words.size +
                if ((added != null && added.word !in words) || (other != null && other.first !in words)) 1 else 0)
            return cached.first.subList(0, count) to cached.second.subList(0, count)
        }
        val late = if (opened) strays(words, comments) else null
        if (added == null && other == null && late == null && preferred !in 1..words.lastIndex) return page
        val shown = ArrayList<String>(words.size + 1)
        val marks = ArrayList<String>(words.size + 1)
        val mapping = IntArray(words.size + 1)
        fun append(i: Int) {
            mapping[shown.size] = i
            shown += words[i]
            marks += if (i == pick?.index) pick.label else comments.getOrElse(i) { "" }
        }
        fun skipped(i: Int) = i == preferred || words[i] == added?.word || words[i] == other?.first
        fun insert(m: RescueIndex.Match) {
            mapping[shown.size] = EXTRA
            shown += m.word
            marks += if (m.spelling == raw) "整句" else "〔kk:" + raw + ">" + m.spelling + "〕"
        }
        if (added != null && extraFirst) insert(added)
        if (pick?.first == true) append(preferred)
        for (i in words.indices) {
            if (late != null && i == late.last + 1) late.indices.forEach { if (!skipped(it)) append(it) }
            if (skipped(i) || late != null && i in late.indices) continue
            append(i)
            if (i == 0 && preferred > 0 && pick?.first != true) append(preferred)
            if (i == 0 && other != null) {
                mapping[shown.size] = MIXED
                shown += other.first
                marks += other.second
            }
            if (added != null && !extraFirst && i == (if (generated) 0 else minOf(1, words.lastIndex))) insert(added)
        }
        if (late != null && late.last == words.lastIndex) late.indices.forEach { if (!skipped(it)) append(it) }
        indices = if (shown.size == mapping.size) mapping else mapping.copyOf(shown.size)
        fetched = words.size
        tidied = opened
        return (shown to marks).also { arranged = it }
    }

    /** Candidates that stand among the single characters without being one: they come after the [last]. */
    private class Strays(val indices: Set<Int>, val last: Int)

    /**
     * Looking for a character in the opened grid, what is not one of this pinyin only gets in the
     * way: a character of a neighbouring key's pinyin (眼 for "tan") and emoji. They go behind the
     * characters. What the bar shows at first ([KEPT]) stays where it was.
     */
    private fun strays(words: List<String>, comments: List<String>): Strays? {
        fun stray(i: Int) = isPicture(words[i]) || (words[i].length == 1 && comments.getOrNull(i)?.startsWith("〔kk:") == true)
        fun character(i: Int) = words[i].length == 1 && isCjk(words[i][0]) && !stray(i)
        val first = words.indices.firstOrNull(::character) ?: return null
        val last = words.indices.last(::character)
        val found = (maxOf(KEPT, first)..last).filterTo(LinkedHashSet(), ::stray)
        return if (found.isEmpty()) null else Strays(found, last)
    }

    private fun isPicture(s: String): Boolean {
        val c = s.codePointAt(0)
        return c >= 0x1F000 && c < 0x20000 || c in 0x2600..0x27BF || c in 0x2B00..0x2BFF || s.contains('\u20E3')
    }

    private companion object {
        const val EXTRA = -1
        const val MIXED = -2
        /** What a bar shows without being scrolled. */
        const val KEPT = 8
    }
}
