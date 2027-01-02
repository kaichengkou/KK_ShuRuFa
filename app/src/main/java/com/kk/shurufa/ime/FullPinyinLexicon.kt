package com.kk.shurufa.ime

import android.content.Context
import com.kk.shurufa.rime.ImportedDicts
import com.kk.shurufa.rime.RimeEngine
import java.io.File

/**
 * Full-pinyin alternatives at original key boundaries. The same keys may cover
 * different numbers of characters. Never reinterpret a user-selected prefix.
 * Names are composed from CyIME's separate surname and given-name tables.
 */
internal class FullPinyinLexicon(private val tones: PinyinTones, val pairs: PhrasePairs,
                                 private val single: (String) -> List<String> = { emptyList() }) {
    private data class Entry(val word: String, val sounds: List<String>, val weight: Float)
    private val byCode = HashMap<String, Entry>()
    private val fixed = HashSet<String>()
    private val family = HashMap<String, MutableList<Entry>>()
    private val names = HashMap<String, MutableList<Entry>>()
    private val surnames = HashSet<String>()
    private val given = HashSet<String>()

    fun term(word: String, code: String, priority: Float) {
        if (word.length !in 2..12 || !word.all(::isCjk) || code.length > 80) return
        val sounds = when {
            code.isBlank() -> word.map { tones.reading(it)?.first ?: return }
            ' ' in code -> code.trim().split(' ')
            else -> tones.align(word, code) ?: return
        }
        if (!tones.fullReading(word, sounds)) return
        fixed += word
        val raw = sounds.joinToString("")
        if ((byCode[raw]?.weight ?: 0f) < priority) byCode[raw] = Entry(word, sounds, priority)
    }

    private fun name(type: String, word: String, weight: Float) {
        val surname = type == "S"
        if (word.length !in 1..2) return
        val sounds = word.map { c ->
            (if (surname) special[c] else null) ?: tones.reading(c)?.first ?: return
        }
        if (!tones.fullReading(word, sounds)) return
        val groups = if (surname) family else names
        if (surname) surnames += word else given += word
        groups.getOrPut(sounds.joinToString(if (surname) " " else "")) { ArrayList() } += Entry(word, sounds, weight)
    }

    // A surname alone is insufficient. Require a plausible given name and a
    // person slot, or an entire standalone name. Never promote a guessed identity.
    private fun personSlot(s: String, i: Int, end: Int): Boolean {
        val left = s.take(i)
        val right = s.drop(end)
        return (i == 0 && end == s.length && end >= 3) ||
            (left.endsWith("约了") || left.endsWith("联系") || left.endsWith("告诉") || left.endsWith("通知")) ||
            (left.isNotEmpty() && left.last() in "和叫找问给请跟让约向由见" &&
                (right.isEmpty() || right.first() in "说去来在把发帮打还是的有回和到见一约给")) ||
            (i == 0 && leads.any { right.startsWith(it) })
    }

    private fun protects(s: String, i: Int, end: Int): Boolean {
        if (end-i !in 2..12) return false
        val word = s.substring(i, end)
        return word in fixed || (word.length <= 4 && personSlot(s, i, end) &&
            (1..minOf(2, word.lastIndex)).any { word.take(it) in surnames && word.drop(it) in given })
    }

    fun damages(s: String, candidate: String, alternativeName: Boolean = false): Boolean {
        if (s.length > 24 || s == candidate) return false
        for (i in s.indices) for (end in i+2..minOf(s.length, i+12)) {
            if (protects(s, i, end) && s.substring(i, end) !in candidate &&
                (!alternativeName || s.substring(i, end) in fixed)) return true
        }
        return false
    }

    /** Evaluate spans, not just entire alternate segmentations. Reuse unchanged
     * portions verbatim so an unrelated name or rare word cannot disappear. */
    fun suggest(first: String, raw: String, sounds: List<String>, model: SentenceModel,
                cancelled: () -> Boolean): PauseDecoder.Result? {
        if (raw.length !in 4..80 || cancelled()) return null
        val original = if (sounds.joinToString("") == raw && tones.fullReading(first, sounds)) sounds
            else tones.align(first, raw)
        byCode[raw]?.let {
            if (first != it.word && !damages(first, it.word, it.weight >= 9f)) return result(it.word, it.sounds, it.weight)
        }
        // The engine may have corrected a syllable inside a specialist term.
        // Only accept the repair if every character outside it still aligns.
        val parts = original ?: sounds.takeIf {
            it.size == first.length && it.joinToString("") == raw && it.all(tones.touch::isSound)
        } ?: return null
        if (parts.size !in 1..24) return null
        val offsets = parts.runningFold(0) { n, a -> n+a.length }
        var best: PauseDecoder.Result? = null
        fun crosses(at: Int): Boolean {
            if (at <= 0 || at >= parts.size) return false
            return first.substring(at-1, at+1) in pairs.words(parts[at-1], parts[at])
        }
        fun offer(i: Int, end: Int, e: Entry, value: Float) {
            if (value <= (best?.margin ?: 0f) || first.substring(i, end) == e.word) return
            // Avoid using part of a word on either side as a new name, split or term.
            // User-added phrases have explicit evidence and may cross these boundaries.
            if (e.weight == 7f && end-i == 2 && crosses(i+1) && first.length > 2 &&
                model.spanGain(first, i, end, e.word) <= 0f) return
            if (e.weight < 9f && ((e.word.first() != first[i] && crosses(i)) ||
                (e.word.last() != first[end-1] && crosses(end)))) return
            val word = first.replaceRange(i, end, e.word)
            if (word.length > 24 || damages(first, word, e.weight == 5f || e.weight >= 9f)) return
            val next = parts.take(i) + e.sounds + parts.drop(end)
            if (tones.fullReading(word, next) && next.joinToString("") == raw) best = result(word, next, value)
        }
        for (i in parts.indices) {
            if (cancelled()) return null
            for (end in minOf(i+12, parts.size) downTo i+1) {
                val key = raw.substring(offsets[i], offsets[end])
                byCode[key]?.let { offer(i, end, it, it.weight + it.word.length * .25f) }
                if (original == null) continue
                if (end-i in 2..4 && personSlot(first, i, end)) {
                    for (mid in i+1..minOf(i+2, end-1)) {
                        val surn = family[parts.subList(i, mid).joinToString(" ")] ?: continue
                        val givenNames = names[raw.substring(offsets[mid], offsets[end])] ?: continue
                        val same = surn.firstOrNull { it.word == first.substring(i, mid) }
                        val a = same ?: surn.maxBy { it.weight }
                        if (end-mid == 1 && i > 0 && end == first.length) continue
                        val existing = first.substring(mid, end)
                        val known = givenNames.firstOrNull { it.word == existing }
                        val b = givenNames.filter { it.word.length == 2 || end-mid == 1 }
                            .filter { it.word != existing || same == null }
                            .maxWithOrNull(compareBy<Entry> { it.weight }.thenBy { entry ->
                                entry.word.indices.count { entry.word[it] == existing.getOrNull(it) }
                            }) ?: continue
                        if (a.weight < .05f || b.weight < maxOf(3f, known?.weight ?: 0f)) continue
                        // Change the surname character itself only when surrounded by
                        // person cues and a common two-character given name.
                        if (same == null && (i == 0 || end == first.length || b.word.length != 2 ||
                                a.weight < .5f || b.weight < 8f)) continue
                        offer(i, end, Entry(a.word+b.word, a.sounds+b.sounds, 5f), 5f + .2f*b.word.length)
                    }
                }
                if (end-i > 3 || key.length !in 3..12) continue
                if (end-i == 2 && tones.touch.isSound(key)) {
                    for ((rank, word) in single(key).take(8).withIndex()) {
                        val edge = model.spanGain(first, i, end, word) - rank * .25f
                        if (edge >= 1.4f || (parts.size == 2 && rank == 0))
                            offer(i, end, Entry(word, listOf(key), 0f), 2f + edge.coerceIn(0f,2f))
                    }
                }
                // The exact same keys are re-cut on each valid boundary. Compare
                // both flanks, without rewarding a word merely for being longer.
                for (cut in maxOf(1,key.length-6)..minOf(6,key.lastIndex)) {
                    if (end-i == 2 && cut == parts[i].length) continue
                    val a = key.take(cut)
                    val b = key.drop(cut)
                    if (!tones.touch.isSound(a) || !tones.touch.isSound(b)) continue
                    for ((rank, word) in pairs.words(a,b).take(3).withIndex()) {
                        val gain = model.spanGain(first, i, end, word) - rank * .6f
                        if (gain >= 1.4f || (parts.size <= 2 && rank == 0 && end-i == parts.size))
                            offer(i, end, Entry(word, listOf(a,b), 0f), 2f + gain.coerceIn(0f,2f))
                    }
                }
            }
        }
        return best
    }

    private fun result(word: String, parts: List<String>, score: Float) =
        PauseDecoder.Result(RescueIndex.Match(word, parts), score, false)

    companion object {
        private val special = mapOf('单' to "shan", '曾' to "zeng", '解' to "xie", '仇' to "qiu",
            '区' to "ou", '查' to "zha", '翟' to "zhai", '朴' to "piao", '缪' to "miao")
        private val leads = listOf("今天", "昨天", "明天", "说", "告诉", "问", "老师", "同学", "发来", "刚刚", "来了", "把", "给我")
        fun load(context: Context, tones: PinyinTones, single: (String) -> List<String> = { emptyList() },
                 cancelled: () -> Boolean = { false }): FullPinyinLexicon {
            tones.preload()
            val out = FullPinyinLexicon(tones, PhrasePairs(context.assets.open("pairs.kki").use { it.readBytes() }), single)
            context.assets.open("data/cyime_given_names.txt").bufferedReader().forEachLine { row ->
                val p = row.split('\t')
                if (p.size == 3 && !row.startsWith('#')) out.name(p[0], p[1], p[2].toFloat())
            }
            for (file in listOf("cyime_domain_terms", "kk_specialist")) {
                context.assets.open("data/$file.txt").bufferedReader().forEachLine { row ->
                    val p = row.split('\t')
                    if (!row.startsWith('#')) out.term(p[0], p.getOrNull(1).orEmpty(), 7f)
                }
            }
            fun read(file: File, priority: Float, limit: Int) {
                if (file.isFile) file.bufferedReader().useLines { rows ->
                    for (line in rows.take(limit)) {
                        if (cancelled()) break
                        if (line.startsWith('#')) continue
                        val p = line.split('\t')
                        if (p.size >= 2) out.term(p[0], p[1], priority)
                    }
                }
            }
            read(RimeEngine.customPhraseFile(context), 12f, 5000)
            for (dict in ImportedDicts.list(context)) {
                if (cancelled() || out.fixed.size >= 20000) break
                read(dict.file, 9f, 20000 - out.fixed.size)
            }
            return out
        }
    }
}
