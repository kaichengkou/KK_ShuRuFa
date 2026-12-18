package com.kk.shurufa.ime

import java.io.File
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/** Personal English / Russian vocabulary. A vocabulary limit alone cannot
 * bound the number of word pairs: even a small vocabulary can form millions.
 * Maps retain learning order across saves, so ties evict the oldest observation. */
internal class WordHistory {
    val used = HashMap<String, Int>()
    val forms = HashMap<String, String>()
    val after = LinkedHashMap<String, LinkedHashMap<String, Int>>()
    private var agedAt = YearMonth.now()
    var changed = false
        private set

    fun pair(prev: String, word: String, count: Int = 1) {
        val row = after.remove(prev) ?: LinkedHashMap()
        row[word] = ((row.remove(word) ?: 0) + count).coerceAtMost(MAX_COUNT)
        if (row.size > MAX_FOLLOWERS) {
            row.remove(row.minBy { it.value }.key)
            changed = true
        }
        after[prev] = row
        if (after.size > MAX_CONTEXTS) {
            after.remove(after.keys.first())
            changed = true
        }
    }

    fun forget(word: String) {
        used.remove(word)
        forms.remove(word)
        after.remove(word)
        after.values.forEach { it.remove(word) }
        after.values.removeAll { it.isEmpty() }
    }

    /** Combine the words typed while a dictionary was loading, after aging
     * the old counts. New input must not age along with last year's records. */
    fun merge(recent: WordHistory) {
        for ((word, count) in recent.used) {
            used[word] = ((used[word] ?: 0) + count).coerceAtMost(MAX_COUNT)
            forms.remove(word)
        }
        forms.putAll(recent.forms)
        for ((prev, row) in recent.after) for ((word, count) in row) pair(prev, word, count)
        if (used.size > WordPredictor.MAX_WORDS) trim()
    }

    fun trim() {
        val keep = used.entries.sortedByDescending { it.value }.take(WordPredictor.MAX_WORDS * 3 / 4).map { it.key }.toHashSet()
        used.keys.retainAll(keep)
        forms.keys.retainAll(keep)
        // Single-letter prepositions (в, к, с) are valid contexts even though
        // a single letter isn't usually added to the personal vocabulary.
        after.keys.removeAll { it.length > 1 && it !in keep }
        for (row in after.values) row.keys.retainAll(keep)
        after.values.removeAll { it.isEmpty() }
        changed = true
    }

    /** Shallow copies of immutable strings and numbers. No file I/O or string
     * formatting while holding the predictor's lock. */
    fun snapshot() = WordHistory().also { copy ->
        copy.agedAt = agedAt
        copy.used.putAll(used)
        copy.forms.putAll(forms)
        for ((prev, row) in after) copy.after[prev] = LinkedHashMap(row)
    }

    fun write(file: File) {
        file.bufferedWriter().use { writer ->
            writer.appendLine("t\t$agedAt")
            for ((word, count) in used) writer.appendLine("w\t$word\t$count")
            for ((word, form) in forms) writer.appendLine("f\t$word\t$form")
            for ((prev, row) in after) for ((word, count) in row) writer.appendLine("b\t$prev\t$word\t$count")
        }
    }

    private fun age(stamp: YearMonth?) {
        if (stamp == null || stamp > agedAt) {
            changed = true
            return
        }
        val quarters = ChronoUnit.MONTHS.between(stamp, agedAt) / WordPredictor.AGE_MONTHS
        agedAt = stamp.plusMonths(quarters * WordPredictor.AGE_MONTHS)
        if (quarters == 0L) return
        val shift = quarters.coerceAtMost(30).toInt()
        fun halve(counts: MutableMap<String, Int>) {
            counts.replaceAll { _, n -> n shr shift }
            counts.values.removeAll { it == 0 }
        }
        halve(used)
        forms.keys.retainAll(used.keys)
        after.values.forEach { halve(it) }
        after.values.removeAll { it.isEmpty() }
        changed = true
    }

    companion object {
        const val MAX_CONTEXTS = 1024
        const val MAX_FOLLOWERS = 12
        const val MAX_COUNT = 1_000_000
        const val MAX_LENGTH = 30

        /** Accept the original TSV format, including backups without a timestamp. */
        fun read(file: File, lang: String): WordHistory {
            val data = WordHistory()
            if (!file.exists()) return data
            var stamp: YearMonth? = null
            fun valid(w: String) = w.length in 1..MAX_LENGTH && WordPredictor.languageOf(w) == lang
            fun count(s: String) = s.toIntOrNull()?.takeIf { it > 0 }?.coerceAtMost(MAX_COUNT)
            file.forEachLine { line ->
                val p = line.split('\t')
                when {
                    p.size == 2 && p[0] == "t" -> stamp = runCatching { YearMonth.parse(p[1]) }.getOrNull()
                    p.size == 3 && p[0] == "w" && valid(p[1]) -> {
                        val n = count(p[2]) ?: return@forEachLine
                        data.used[p[1]] = n
                        if (data.used.size > WordPredictor.MAX_WORDS) data.trim()
                    }
                    p.size == 3 && p[0] == "f" && p[1] in data.used && valid(p[2]) && p[2].lowercase() == p[1] ->
                        data.forms[p[1]] = p[2]
                    p.size == 4 && p[0] == "b" && (p[1] == "^" || valid(p[1])) && p[2] in data.used ->
                        data.pair(p[1], p[2], count(p[3]) ?: return@forEachLine)
                }
            }
            data.age(stamp)
            return data
        }
    }
}
