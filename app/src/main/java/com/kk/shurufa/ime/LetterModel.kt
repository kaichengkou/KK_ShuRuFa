package com.kk.shurufa.ime

import com.kk.shurufa.keyboard.LetterOdds
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * How often each letter comes after the two before it, for 智能落点 ([com.kk.shurufa.keyboard.TapReader]).
 * Counted once, off the main thread, from the words the keyboard already carries (the pinyin of
 * the correction index, the Russian and English word tables): no table of its own in the APK,
 * and nothing in it comes from what this person types.
 */
internal class LetterModel private constructor(private val alphabet: Alphabet, private val log: FloatArray) {

    /** The letters a model knows, numbered from 1; 0 is a word's start and anything that is not a letter. */
    enum class Alphabet(val size: Int) {
        LATIN(27), CYRILLIC(34);

        fun number(c: Char): Int = when (this) {
            LATIN -> if (c in 'a'..'z') c - 'a' + 1 else 0
            CYRILLIC -> if (c in 'а'..'я') c - 'а' + 1 else if (c == 'ё') 33 else 0
        }
    }

    /** What may follow [typed], the letters of the word (or the pinyin) so far. */
    fun odds(typed: CharSequence): LetterOdds {
        val b = typed.lastOrNull()?.let { alphabet.number(it.lowercaseChar()) } ?: 0
        val a = if (b == 0) 0 else typed.getOrNull(typed.length - 2)?.let { alphabet.number(it.lowercaseChar()) } ?: 0
        val row = (a * alphabet.size + b) * alphabet.size
        return LetterOdds { c -> alphabet.number(c.lowercaseChar()).let { if (it == 0) UNKNOWN else log[row + it] } }
    }

    /** Words are read letter by letter: [letter] for each, then [end]. */
    class Counter(private val alphabet: Alphabet) {
        private val n = alphabet.size
        private val follow = FloatArray(n * n * n)
        private val ends = FloatArray(n * n)
        private val starts = FloatArray(n)
        private var a = 0
        private var b = 0

        fun letter(number: Int, weight: Float) {
            if (a == 0 && b == 0) starts[number] += weight
            follow[(a * n + b) * n + number] += weight
            a = b; b = number
        }

        fun end(weight: Float) {
            ends[a * n + b] += weight
            a = 0; b = 0
        }

        fun word(word: String, weight: Float) {
            for (c in word) letter(alphabet.number(c), weight)
            end(weight)
        }

        /**
         * [runsOn]: one word follows another without a space (pinyin), so after a word's last
         * letter comes how words begin. [loose] is the share kept for a letter that begins a new
         * syllable anywhere, as 简拼 types them.
         */
        fun build(runsOn: Boolean, loose: Float): LetterModel {
            val total = starts.sum().coerceAtLeast(1f)
            for (i in 0 until n) starts[i] /= total
            if (runsOn) for (ab in 0 until n * n) {
                val w = ends[ab]
                if (w > 0f) for (c in 1 until n) follow[ab * n + c] += w * starts[c]
            }
            // one letter back, for pairs seen too rarely to speak for themselves
            val pair = FloatArray(n * n)
            var all = 0f
            for (a in 0 until n) for (b in 0 until n) for (c in 0 until n) { val v = follow[(a * n + b) * n + c]; pair[b * n + c] += v; all += v }
            val little = all * 1e-3f
            for (b in 0 until n) {
                var sum = 0f
                for (c in 0 until n) sum += pair[b * n + c]
                for (c in 0 until n) pair[b * n + c] = (pair[b * n + c] + little / n) / (sum + little)
            }
            val lean = all * 2e-6f
            val log = FloatArray(n * n * n)
            for (a in 0 until n) for (b in 0 until n) {
                val row = (a * n + b) * n
                var sum = 0f
                for (c in 0 until n) sum += follow[row + c]
                for (c in 0 until n) {
                    val p = (follow[row + c] + lean * pair[b * n + c]) / (sum + lean)
                    log[row + c] = ln((1f - loose) * p + loose * starts[c] + 1e-6f)
                }
            }
            return LetterModel(alphabet, log)
        }
    }

    companion object {
        private const val UNKNOWN = -14f

        /** A count as it weighs here: a few very common words must not be the whole model. */
        fun damped(count: Float): Float = sqrt(count.coerceAtLeast(0f))
    }
}
