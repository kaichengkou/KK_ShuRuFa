package com.kk.shurufa.ime

/** A range of a complete, verified reading. No edits to the live engine until the user picks. */
internal class SentenceEdit private constructor(
    val generation: Int, val original: String, val syllables: List<String>, val range: IntRange,
) {
    val part = original.slice(range)
    val sounds = syllables.slice(range)
    val header = original.take(range.first).takeLast(5) + "「" + part + "」" +
        original.drop(range.last + 1).take(5) + "  ·  " + sounds.joinToString(" ")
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
