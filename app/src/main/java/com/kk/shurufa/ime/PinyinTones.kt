package com.kk.shurufa.ime

import android.content.Context
import java.text.Normalizer

/**
 * 拼音模式: turns committed Chinese into tone-marked pinyin. The syllables the user actually
 * typed decide which reading of a polyphonic character is meant (行 xíng / háng).
 */
class PinyinTones(private val context: Context) {
    @Volatile private var table: Map<Char, List<String>>? = null

    /** Reads the table now (call it off the main thread, so the first conversion does not wait). */
    fun preload() { table() }

    private fun table(): Map<Char, List<String>> = table ?: synchronized(this) {
        table ?: HashMap<Char, List<String>>(48000).also { m ->
            context.assets.open("data/pinyin_tones.txt").bufferedReader().forEachLine { line ->
                val tab = line.indexOf('\t')
                if (tab == 1) m[line[0]] = line.substring(2).split(',')
            }
            table = m
        }
    }

    /**
     * Removes tone marks and writes ü as v, to compare with what was typed. ü is found after
     * decomposition, so ǖ ǘ ǚ ǜ become v too.
     */
    private fun plain(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD)
        .replace("u\u0308", "v").replace("U\u0308", "V").replace(MARKS, "").lowercase()

    internal val touch by lazy {
        TouchSentence(table().values.asSequence().flatten().toSet().map(::plain).toSet())
    }

    // Only dictionary syllables are cached here, on the menu thread.
    private val spellings = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Align an entire AI reading with typed pinyin. Each Han character consumes a full
     * reading or initial. Allow one adjacent-key slip, never arbitrary generated prose.
     * States keep the cheapest path per input offset, including polyphones and abbreviations. */
    internal fun plausibleSentence(answer: String, input: String): Boolean {
        val han = answer.filter(::isCjk)
        val raw = input.lowercase().filter { it in 'a'..'z' }
        if (raw.length !in 2..360 || han.length !in 2..minOf(raw.length, 60)) return false
        if (answer.any { !isCjk(it) && it !in "，。！？、；：…,.!? " }) return false
        val readings = table ?: return true // never load on the key path
        var costs = mapOf(0 to 0)
        for (c in han) {
            val forms = readings[c] ?: return true // rare and traditional characters
            val next = HashMap<Int, Int>()
            fun accept(end: Int, cost: Int) {
                if (cost <= 1 && cost < (next[end] ?: 2)) next[end] = cost
            }
            for (form in forms) {
                val syl = spellings.getOrPut(form) { plain(form) }
                for ((offset, cost) in costs) {
                    if (offset >= raw.length) continue
                    if (syl.firstOrNull() == raw[offset]) {
                        accept(offset + 1, cost)
                        if (syl.getOrNull(1) == 'h' && raw.getOrNull(offset + 1) == 'h') accept(offset + 2, cost)
                    }
                    if (offset + syl.length > raw.length) continue
                    var n = cost
                    for (i in syl.indices) {
                        val typed = raw[offset + i]
                        if (syl[i] != typed) n += if (RescueIndex.neighbours(typed, syl[i])) 1 else 2
                        if (n > 1) break
                    }
                    accept(offset + syl.length, n)
                }
            }
            if (next.isEmpty()) return false
            costs = next
        }
        return raw.length in costs
    }

    /** Strict full reading, with the syllable boundaries Rime actually displayed.
     * A partial match, abbreviation, correction or cold table never authorises promotion. */
    /** Recover exact original offsets even when the displayed preedit cut differs. */
    internal fun align(word: String, raw: String): List<String>? {
        val readings = table ?: return null
        if (word.length !in 1..24 || raw.length !in word.length..80) return null
        var live = mapOf(0 to emptyList<String>())
        for (c in word) {
            val next = LinkedHashMap<Int, List<String>>()
            for (s in readings[c] ?: return null) {
                val sound = spellings.getOrPut(s) { plain(s) }
                if (sound.isEmpty()) continue
                for ((i, path) in live) if (raw.startsWith(sound, i))
                    next.putIfAbsent(i + sound.length, path + sound)
            }
            if (next.isEmpty()) return null
            live = next
        }
        return live[raw.length]
    }

    internal fun fullReading(word: String, syllables: List<String>): Boolean {
        val readings = table ?: return false
        if (word.length != syllables.size) return false
        return word.indices.all { i ->
            readings[word[i]]?.any { spelling ->
                spellings.getOrPut(spelling) { plain(spelling) } == syllables[i]
            } == true
        }
    }

    /** Can each character account for one full syllable or initial? Never wait for
     * the reading table on the input thread. A cold table keeps the original third choice. */
    internal fun canExplain(word: String?, input: String, recoveredLength: Int): Boolean {
        if (word == null || word.length !in 1..minOf(6, input.length)) return false
        val readings = table ?: return true
        // A longer, improvised sequence can almost always be read as a chain of
        // initials. Protect compact mixed readings and one abbreviated syllable on
        // longer ones. An entire competing spelling one adjacent key away also wins.
        val compact = word.length <= maxOf(2, recoveredLength)
        fun matches(index: Int, at: Int, abbreviated: Boolean, slip: Boolean): Boolean {
            if (index == word.length) return at == input.length
            if (input.length - at < word.length - index) return false
            var initial = false
            var digraph = false
            for (form in readings[word[index]] ?: return false) {
                val syl = spellings.getOrPut(form) { plain(form) }
                if (syl.firstOrNull() == input[at]) {
                    initial = true
                    if (syl.startsWith("zh") || syl.startsWith("sh") || syl.startsWith("ch")) digraph = true
                }
                if (at + syl.length > input.length) continue
                var changed = slip
                var i = 0
                while (i < syl.length) {
                    if (syl[i] != input[at + i]) {
                        if (changed || abbreviated || word.length != recoveredLength ||
                            !RescueIndex.neighbours(input[at + i], syl[i])) break
                        changed = true
                    }
                    i++
                }
                if (i == syl.length && matches(index + 1, at + i, abbreviated, changed)) return true
            }
            if (slip || !initial || (!compact && abbreviated)) return false
            if (digraph && input.getOrNull(at + 1) == 'h' && matches(index + 1, at + 2, true, false)) return true
            return matches(index + 1, at + 1, true, false)
        }
        return matches(0, 0, false, false)
    }

    companion object {
        private val MARKS = Regex("[\\u0300-\\u036f]")
        private val TONED = mapOf(
            'a' to "āáǎà", 'e' to "ēéěè", 'i' to "īíǐì", 'o' to "ōóǒò", 'u' to "ūúǔù", 'v' to "ǖǘǚǜ",
        )

        /**
         * A typed syllable with tone [tone] (1–4) marked where pinyin puts it: on a or e, on the o
         * of ou, otherwise on the last vowel (nǐ, hǎo, guī, liù, nǚ). v is written ü. Without a
         * vowel (an initial typed alone) the syllable stays as it is.
         */
        fun mark(syllable: String, tone: Int): String {
            val s = syllable.lowercase()
            val at = when {
                'a' in s -> s.indexOf('a')
                'e' in s -> s.indexOf('e')
                "ou" in s -> s.indexOf("ou")
                else -> s.indexOfLast { it in "iouv" }
            }
            val out = StringBuilder(s)
            if (at >= 0 && tone in 1..4) out.setCharAt(at, TONED.getValue(s[at])[tone - 1])
            return out.toString().replace('v', 'ü')
        }
    }

    /**
     * 声调筛选: the tones (1–4, 5 for the neutral tone) [ch] has when read as [syllable] (what was
     * typed for it); all its tones when no reading matches, empty when it is not in the table.
     */
    fun tonesOf(ch: Char, syllable: String?): Set<Int> {
        val readings = table()[ch] ?: return emptySet()
        val typed = syllable?.lowercase()?.replace("ü", "v")
        val match = typed?.let { ty -> readings.filter { plain(it) == ty }.ifEmpty { readings.filter { plain(it).startsWith(ty) } } }
        return (match?.ifEmpty { null } ?: readings).map { toneOf(it) }.toSet()
    }

    /** 1 ā, 2 á, 3 ǎ, 4 à, 5 none. */
    private fun toneOf(reading: String): Int {
        val d = Normalizer.normalize(reading, Normalizer.Form.NFD)
        return when {
            d.contains('\u0304') -> 1
            d.contains('\u0301') -> 2
            d.contains('\u030C') -> 3
            d.contains('\u0300') -> 4
            else -> 5
        }
    }

    /** Every reading of [ch], with its tone mark, the usual one first. */
    fun readings(ch: Char): List<String> = table()[ch].orEmpty()

    /** A reading as the syllable without its tone (ü as v), and the tone 1–5. */
    fun split(reading: String): Pair<String, Int> = plain(reading) to toneOf(reading)

    /** [ch]'s first (most usual) reading: the syllable without tone, ü as v, and its tone 1–5; null when not a Chinese character. */
    fun reading(ch: Char): Pair<String, Int>? = table()[ch]?.firstOrNull()?.let { plain(it) to toneOf(it) }

    /** [syllables] are the typed syllables in order (may be shorter than the text). */
    fun convert(text: String, syllables: List<String>): String {
        val t = table()
        val out = mutableListOf<String>()
        var si = 0
        for (ch in text) {
            val readings = t[ch]
            if (readings == null) { out += ch.toString(); continue }
            val typed = syllables.getOrNull(si)?.lowercase()?.replace("ü", "v")
            si++
            val pick = typed?.let { ty -> readings.firstOrNull { plain(it) == ty } ?: readings.firstOrNull { plain(it).startsWith(ty) } }
            out += pick ?: readings[0]
        }
        // join syllables with spaces, keep punctuation attached
        val sb = StringBuilder()
        out.forEachIndexed { i, s ->
            if (i > 0 && s.firstOrNull()?.isLetter() == true && out[i - 1].lastOrNull()?.isLetter() == true) sb.append(' ')
            sb.append(s)
        }
        return sb.toString()
    }
}
