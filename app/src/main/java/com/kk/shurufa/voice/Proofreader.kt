package com.kk.shurufa.voice

import com.kk.shurufa.ime.SentenceGrammar
import com.kk.shurufa.ime.isCjk

/**
 * 校对: goes over what the recognizer wrote before anyone sees it. It only ever chooses among
 * characters that sound alike, and mostly among those the recognizer itself was torn between:
 *
 * 1. 的 得 地. The web the recognizer learned from writes 的 for all three and hardly ever errs the
 *    other way round, so 得 and 地 lose by a little where they are right (0.1–1.8 behind) and by a
 *    lot where they are not (2.7 and more).
 * 2. What the person put right before, in the same surroundings.
 * 3. The person's own words: names and terms no recognizer has heard of.
 * 4. A phrase that is very common one way and unheard of the other (剪贴板, not 剪贴版).
 *
 * A general language model is deliberately not asked: with what fits on the phone it broke one
 * right character for every two it mended.
 */
internal class Proofreader(
    /** What is known of the person, or null while that is nobody's business (临时模式). */
    private val memory: () -> VoiceMemory?,
    private val grammar: () -> SentenceGrammar?,
    private val sounds: Sounds,
) {
    private class Draft(h: Heard) {
        val raw = h.raw
        val text = StringBuilder(h.text)
        val others = HashMap(h.others)
        /** Settled on purpose: neither looked at again nor marked as doubtful. */
        val settled = HashSet<Int>()

        fun behind(at: Int, c: Char) = others[at]?.firstOrNull { it.char == c }?.behind
        /** How close the closest other one came. */
        fun waver(at: Int) = others[at]?.firstOrNull()?.behind ?: Float.NEGATIVE_INFINITY

        fun put(at: Int, c: Char, settle: Boolean = true) {
            val old = text[at]
            if (old != c) {
                others[at] = listOf(Heard.Other(old, 0f)) + others[at].orEmpty().filter { it.char != c }
                text.setCharAt(at, c)
            }
            if (settle) settled += at
        }

        fun done() = Heard(text.toString(), others.mapValues { (i, l) ->
            if (i in settled) l.map { Heard.Other(it.char, minOf(it.behind, Heard.DOUBT)) } else l
        }, raw)
    }

    /** [scored]: the others carry this recognizer's own scores, which 1 and 4 are measured on. */
    @Synchronized fun read(h: Heard, scored: Boolean = true): Heard {
        if (h.text.none(::isCjk)) return h
        val d = Draft(h)
        if (scored) particles(d)
        memory()?.let { corrections(d, it); ownWords(d, it, scored) }
        if (scored) grammar()?.let { phrases(d, it) }
        return d.done()
    }

    private fun particles(d: Draft) {
        for (i in 1 until d.text.length - 1) {
            if (d.text[i] != '的' || !isCjk(d.text[i - 1]) || !isCjk(d.text[i + 1])) continue
            val de = (d.behind(i, '得') ?: continue) - DE
            val di = (d.behind(i, '地') ?: Float.NEGATIVE_INFINITY) - DI
            if (maxOf(de, di) > 0f) d.put(i, if (de >= di) '得' else '地')
        }
    }

    private fun corrections(d: Draft, m: VoiceMemory) {
        if (d.raw.length != d.text.length) return
        for (i in d.raw.indices) {
            if (!isCjk(d.raw[i])) continue
            val f = m.meant(d.raw, i) ?: continue
            // seen beside one of these neighbours only: the recognizer has to have thought of it too
            val open = f.exact || (d.behind(i, f.char) ?: Float.NEGATIVE_INFINITY) > if (f.times > 1) Heard.REACH else NEAR
            if (open) d.put(i, f.char)
        }
    }

    // the person's words by the sound they begin with, as of [indexed]
    private var indexed = -1
    private var byFirst: Map<String, List<VoiceMemory.Word>> = emptyMap()

    private fun ownWords(d: Draft, m: VoiceMemory, scored: Boolean) {
        val version = m.version
        if (version != indexed) {
            val map = HashMap<String, MutableList<VoiceMemory.Word>>()
            for (w in m.words()) for (s in sounds.plain(w.text[0])) map.getOrPut(s) { ArrayList() } += w
            byFirst = map; indexed = version
        }
        if (byFirst.isEmpty()) return
        val found = ArrayList<Pair<Int, VoiceMemory.Word>>()
        for (i in d.text.indices) if (isCjk(d.text[i])) for (s in sounds.plain(d.text[i]))
            byFirst[s]?.forEach { if (i + it.text.length <= d.text.length) found += i to it }
        // the longest first, so that a longer one is not cut up by a shorter; of the same length
        // those heard as they are, which stay whatever else sounds like them
        fun heard(at: Int, w: VoiceMemory.Word) = d.text.startsWith(w.text, at)
        for ((at, w) in found.sortedByDescending { (at, w) -> 2 * w.text.length + if (heard(at, w)) 1 else 0 })
            if (heard(at, w) || fits(d, at, w, scored)) for (j in w.text.indices) d.put(at + j, w.text[j])
    }

    /**
     * Whether [w] is what was said at [at]: the same sounds throughout, and the recognizer unsure
     * wherever it wrote something else. The longer the word, the less it can be a coincidence; one
     * that was only chosen (权力, not 权利) has to come closer than one the person put together.
     */
    private fun fits(d: Draft, at: Int, w: VoiceMemory.Word, scored: Boolean): Boolean {
        val unsure = when (w.text.length + if (w.made) 0 else -1) { 1 -> -.7f; 2 -> -1.6f; 3 -> -2.6f; else -> -3.5f }
        var differ = 0
        for (j in w.text.indices) {
            val i = at + j
            val c = d.text[i]
            val own = w.text[j]
            if (c == own) continue
            if (i in d.settled || !isCjk(c) || Heard.interchangeable(c, own)) return false
            val behind = d.behind(i, own) ?: Float.NEGATIVE_INFINITY
            // Tones count: 被子 is no reason to doubt a 杯子 that was heard. What sounds only
            // nearly the same has to have been about to win, and not in a word of two.
            val open = when {
                !sounds.same(c, own) -> scored && w.text.length > 2 && sounds.near(c, own) && behind > -1f
                scored -> maxOf(behind, d.waver(i)) > unsure
                else -> behind > Heard.REACH || (w.made && w.text.length > 2)
            }
            if (!open) return false
            differ++
        }
        return differ > 0
    }

    private fun phrases(d: Draft, g: SentenceGrammar) {
        for (i in d.text.indices) {
            val list = d.others[i] ?: continue
            if (i in d.settled) continue
            val now = d.text.toString()
            var best: Char? = null
            var most = CLEAR
            for (o in list) {
                if (o.behind < NEAR) break
                if (Heard.interchangeable(now[i], o.char) || (now[i] in "得地" && o.char == '的')) continue
                val e = g.evidence(now, now.replaceRange(i, i + 1, o.char.toString()), i) ?: continue
                val score = .6f * e.gain + o.behind
                if (e.gain >= COMMON && score > most) { most = score; best = o.char }
            }
            best?.let { d.put(i, it, settle = false) }
        }
    }

    private companion object {
        const val DE = -2.3f
        const val DI = -3.6f
        const val NEAR = -4f
        const val COMMON = 3f
        const val CLEAR = 1.15f
    }
}
