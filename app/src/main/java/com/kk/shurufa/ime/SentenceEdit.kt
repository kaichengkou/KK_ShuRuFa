package com.kk.shurufa.ime

/** A range of a complete, verified reading. No edits to the live engine until the user picks. */
internal class SentenceEdit private constructor(
    val generation: Int, val original: String, val syllables: List<String>, val range: IntRange,
) {
    val part = original.slice(range)
    val sounds = syllables.slice(range)
    var typed = ""
        private set
    private var replacements = emptyMap<String, List<String>>()
    fun type(code: String) {
        typed = code
        choices = emptyList()
        replacements = emptyMap()
    }
    val header get(): String {
        val left = original.take(range.first).takeLast(5)
        val right = original.drop(range.last + 1).take(5)
        val shown = if (typed.isEmpty()) part else choices.firstOrNull() ?: typed
        val code = if (typed.isEmpty()) sounds.joinToString(" ") + " · 可重拼" else typed
        return left + "「" + shown + "」" + right + "  ·  " + code
    }
    var choices: List<String> = emptyList()
        private set

    fun fill(sentences: List<String>, local: List<String>, tones: PinyinTones) {
        val left = original.take(range.first)
        val right = original.drop(range.last + 1)
        val other = sentences.filter { it.length == original.length && it.startsWith(left) && it.endsWith(right) }
            .map { it.slice(range) }
        choices = (other + local).asSequence().filter { it != part && it.length == part.length }
            .distinct().filter { tones.fullReading(it, sounds) }.take(72).toList()
    }

    // Resolve polyphones against the actual replacement spelling, never the old range.
    fun resolve(code: String, local: List<String>, tones: PinyinTones): Map<String, List<String>> {
        val out = linkedMapOf<String, List<String>>()
        for (word in local.distinct()) {
            if (word.length !in 1..8 || word == part || original.length - part.length + word.length > 64) continue
            var paths = mapOf(0 to emptyList<String>())
            for (ch in word) {
                val next = mutableMapOf<Int,List<String>>()
                for (reading in tones.readings(ch)) {
                    val py = tones.split(reading).first
                    if (py.isEmpty()) continue
                    for ((pos, used) in paths) if (code.startsWith(py, pos)) next[pos + py.length] = used + py
                }
                paths = next
                if (paths.isEmpty()) break
            }
            paths[code.length]?.let { out[word] = it }
        }
        return out
    }

    fun offer(options: Map<String,List<String>>) {
        replacements = options
        choices = options.keys.toList()
    }

    data class Draft(val generation: Int, val word: String, val sounds: List<String>,
                     val previous: Draft? = null, val depth: Int = 1) {
        fun after(old: Draft?): Draft {
            if (old == null || old.generation != generation) return this
            return copy(previous = if (old.depth < 16) old else old.copy(previous = null, depth = 1),
                depth = if (old.depth < 16) old.depth + 1 else 2)
        }
    }
    fun apply(index: Int, current: Int): Draft? {
        val word = replace(index, current) ?: return null
        val partSounds = replacements[choices[index]] ?: sounds
        return Draft(current, word, syllables.take(range.first) + partSounds + syllables.drop(range.last + 1))
    }

    fun replace(index: Int, current: Int): String? {
        if (generation != current) return null
        return original.replaceRange(range, choices.getOrNull(index) ?: return null)
    }

    companion object {
        fun start(generation: Int, raw: String, pre: String, word: String, range: IntRange, tones: PinyinTones): SentenceEdit? {
            if (word.length !in 2..64 || range.first < 0 || range.last >= word.length ||
                range.isEmpty() || range.last - range.first > 5 || Preedit.typedFrom(pre) != 0) return null
            val syllables = Preedit.syllables(pre)
            if (syllables.joinToString("") != raw.replace("'", "") || !tones.fullReading(word, syllables)) return null
            return SentenceEdit(generation, word, syllables, range)
        }
    }
}
