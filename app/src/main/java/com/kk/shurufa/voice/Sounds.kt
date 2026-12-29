package com.kk.shurufa.voice

import java.text.Normalizer

/** Whether two characters sound alike, by their tone-marked [readings]. Not for two threads at once. */
internal class Sounds(private val readings: (Char) -> List<String>) {
    private val loose = HashMap<Char, Set<String>>()

    /** The same syllable in the same tone, in some reading of each. */
    fun same(a: Char, b: Char): Boolean {
        val x = readings(a)
        return x.isNotEmpty() && readings(b).any { it in x }
    }

    /** The same but for the tone, 前后鼻音 or 平翘舌. */
    fun near(a: Char, b: Char): Boolean = plain(a).let { x -> plain(b).any { it in x } }

    /** The syllables [c] can be, without tone, back ending or curl. */
    fun plain(c: Char): Set<String> = loose.getOrPut(c) { readings(c).mapTo(HashSet(), ::flatten) }

    companion object {
        private val MARKS = Regex("[\\u0300\\u0301\\u0304\\u030c]")

        /** shuāng → suan: no tone, no curl, no back ending. */
        internal fun flatten(s: String): String {
            val t = Normalizer.normalize(s, Normalizer.Form.NFD).replace(MARKS, "")
            val head = when { t.startsWith("zh") -> "z"; t.startsWith("ch") -> "c"; t.startsWith("sh") -> "s"; else -> "" }
            val body = if (head.isEmpty()) t else head + t.substring(2)
            return if (body.endsWith("ng") && !body.endsWith("ong")) body.dropLast(1) else body
        }
    }
}
