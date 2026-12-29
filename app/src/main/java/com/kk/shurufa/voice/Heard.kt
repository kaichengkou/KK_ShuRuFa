package com.kk.shurufa.voice

import com.kk.shurufa.ime.isCjk

/**
 * What was heard: the text and, for the characters the recognizer wavered over, the others it
 * nearly wrote instead ([others], by position, the closest first). [raw] is what it wrote before
 * anything was gone over, character for character: corrections are remembered against that.
 */
class Heard(val text: String, val others: Map<Int, List<Other>> = emptyMap(), val raw: String = text) {
    /** [char] came [behind] the one that was written: a difference of natural logs, 0 is level, −5 all but ruled out. */
    class Other(val char: Char, val behind: Float)

    /** One symbol the recognizer put out: its number, and the numbers of those that came close. */
    internal class Step(val token: Int, val near: List<Pair<Int, Float>>)

    /** Positions of characters another one nearly took: worth a second look, few enough not to nag. */
    val doubts: Set<Int>
        get() = others.filter { (i, list) -> list.any { it.behind > DOUBT && !interchangeable(text[i], it.char) } }.keys

    /**
     * The same in other characters (简体, 繁体): [to] turns a text over. What does not keep its
     * length cannot be followed character by character, and is just the text.
     */
    internal fun turned(keepRaw: Boolean, to: (String) -> String): Heard {
        val t = to(text)
        val from = if (keepRaw) raw else t
        if (t == text && others.isEmpty()) return Heard(t, raw = from)
        if (t.length != text.length) return Heard(t)
        val places = others.keys.sorted()
        // each on a line of its own, so that none is taken for part of a word with the next
        val flat = places.flatMap { i -> others.getValue(i).map { it.char } }
        val turned = if (flat.isEmpty()) emptyList() else to(flat.joinToString("\n")).split('\n')
        if (turned.size != flat.size) return Heard(t, raw = from)
        val out = HashMap<Int, List<Other>>()
        var k = 0
        for (i in places) {
            val list = others.getValue(i).mapNotNull { o -> turned[k++].singleOrNull()?.let { Other(it, o.behind) } }
                .filter { it.char != t[i] }.distinctBy { it.char }
            if (list.isNotEmpty()) out[i] = list
        }
        return Heard(t, out, from)
    }

    internal companion object {
        /** Others further behind than this are not kept. */
        const val REACH = -7f
        const val KEPT = 12
        /**
         * Measured on 1374 spoken test sentences: marks one character in eight sentences, and one
         * mark in three is a mistake, two thirds of all there are.
         */
        const val DOUBT = -2f
        /** Where a recognizer only lists what else it could have been, without saying how sure it was. */
        private const val LISTED = -3f

        /** They sound the same whatever is meant, so the sound alone always leaves the recognizer in two minds. */
        fun interchangeable(a: Char, b: Char) = (a in "他她它" && b in "他她它") || (a in "的得地" && b in "的得地")

        /** Puts the recognizer's symbols together; the first four are its tags (language, mood, event, number style). */
        fun of(tokens: List<String>, steps: List<Step>): Heard {
            val sb = StringBuilder()
            val others = HashMap<Int, List<Other>>()
            for (s in steps.drop(4)) {
                val t = tokens.getOrNull(s.token) ?: continue
                if (t.startsWith("<|")) continue
                if (t.length == 1 && isCjk(t[0])) {
                    val near = s.near.mapNotNull { (k, behind) -> tokens.getOrNull(k)?.singleOrNull()?.takeIf(::isCjk)?.let { Other(it, behind) } }
                    if (near.isNotEmpty()) others[sb.length] = near
                }
                sb.append(t.replace('▁', ' '))
            }
            val lead = sb.indexOfFirst { it != ' ' }.coerceAtLeast(0)
            return Heard(sb.toString().trim(' '), others.mapKeys { it.key - lead })
        }

        /** What a phone's own recognizer answers: sentences, the likeliest first. Where the rest differ from it they say what else a character could be. */
        fun among(sentences: List<String>): Heard {
            val first = sentences.firstOrNull { it.isNotBlank() } ?: return Heard("")
            val others = HashMap<Int, MutableList<Other>>()
            for (s in sentences) if (s.length == first.length) for (i in s.indices)
                if (s[i] != first[i] && isCjk(s[i]) && isCjk(first[i]) && others[i]?.any { it.char == s[i] } != true)
                    others.getOrPut(i) { ArrayList() } += Other(s[i], LISTED)
            return Heard(first, others)
        }

        /**
         * For every character of [written] the place of the same Chinese character in [heard] (−1:
         * none). Between the two only punctuation, spaces and hesitations came or went.
         */
        fun align(heard: String, written: String): IntArray {
            var at = 0
            return IntArray(written.length) { i ->
                if (!isCjk(written[i])) return@IntArray -1
                val found = heard.indexOf(written[i], at)
                if (found >= 0) at = found + 1
                found
            }
        }
    }
}
