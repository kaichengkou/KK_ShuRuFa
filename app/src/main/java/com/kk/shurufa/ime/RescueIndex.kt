package com.kk.shurufa.ime

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Fixed records from gen_rescue.py. One bounded, single-edit pass; no generated strings,
 * dictionary scans or Rime scratch sessions in the lookup loop. */
internal class RescueIndex(bytes: ByteBuffer) {
    private val data = bytes.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN)
    private val pool = RECORDS + data.getInt(RECORDS - 4) * STRIDE

    // Three 4 KiB tables built during background preload. A letter in a dictionary key
    // must fit all three windows: ab_, _cd and b_c. Zero pads either end of a word.
    // Learn the masks from the actual index so custom syllables survive the filter.
    private val afterPair = IntArray(1024)
    private val beforePair = IntArray(1024)
    private val between = IntArray(1024)

    /** Which letter comes after which in the spellings here, for reading taps between two keys. */
    val letters: LetterModel

    init {
        require(data.getInt(0) == 0x32524b4b && pool in RECORDS..data.limit())
        // Only expand distinct triples into the masks. The 32 KiB scratch table is
        // discarded after preload, and long common suffixes just repeat cheap stores.
        val seen = BooleanArray(1 shl 15)
        val counter = LetterModel.Counter(LetterModel.Alphabet.LATIN)
        for (at in RECORDS until pool step STRIDE) {
            var code = data.getLong(at)
            val weight = LetterModel.damped(data.getInt(pool + data.getInt(at + 8)).toFloat())
            var shift = 50
            while (shift >= 0) {
                val letter = (code ushr shift).toInt() and 31
                if (letter in 1..26) counter.letter(letter, weight)
                shift -= 5
            }
            counter.end(weight)
            // Pad the last two positions with zero. Leading zeros are implicit.
            seen[(code.toInt() and 31) shl 10] = true
            seen[(code.toInt() and 1023) shl 5] = true
            while (code != 0L) {
                seen[code.toInt() and 32767] = true
                code = code ushr 5
            }
        }
        for (triple in seen.indices) {
            if (!seen[triple]) continue
            val x = triple ushr 10
            val y = (triple ushr 5) and 31
            val z = triple and 31
            val xy = triple ushr 5
            val yz = triple and 1023
            val xz = (x shl 5) or z
            if (z != 0) afterPair[xy] = afterPair[xy] or (1 shl z)
            if (x != 0) beforePair[yz] = beforePair[yz] or (1 shl x)
            if (y != 0) between[xz] = between[xz] or (1 shl y)
        }
        // pinyin runs on without spaces, and any initial may stand for a whole syllable (简拼)
        letters = counter.build(runsOn = true, loose = 0.12f)
    }

    private fun possible(hi: Long, lo: Long, shift: Int): Int {
        val left = hi.toInt() and 1023
        // lo contains exactly 'shift' low bits. Align its first two letters, padding on the right.
        val right = ((lo shl 10) ushr shift).toInt()
        val middle = ((left and 31) shl 5) or (right ushr 5)
        return afterPair[left] and beforePair[right] and between[middle]
    }

    data class Match(val word: String, val syllables: List<String>) {
        val spelling = syllables.joinToString("")
    }

    private fun find(key: Long): Int {
        val b = ((key * -7046029254386353131L) ushr 48).toInt() * 4
        var at = RECORDS + data.getInt(4 + b) * STRIDE
        val end = RECORDS + data.getInt(8 + b) * STRIDE
        while (at < end) {
            if (data.getLong(at) == key) return at
            at += STRIDE
        }
        return -1
    }

    /** [edges] contains the plausible second key of an edge tap, or zero. It never rewrites
     * the raw input or the first candidates. Searches longer than eleven letters stay in Rime. */
    fun recover(input: String, edges: CharArray? = null, nearby: CharArray? = null, strength: IntArray? = null): Match? {
        if (input.length !in 4..11 || input.none { it in "aoeiuv" }) return null
        var key = 0L
        for (c in input) {
            if (c !in 'a'..'z') return null
            key = (key shl 5) or (c - 'a' + 1).toLong()
        }
        if (find(key) >= 0) return null
        var best = -1
        var weight = 0L
        fun consider(variant: Long, gain: Int = 1) {
            val at = find(variant)
            if (at < 0) return
            val score = data.getInt(pool + data.getInt(at + 8)).toLong() * gain
            if (score > weight) { best = at; weight = score }
        }
        for (i in input.indices) {
            val shift = 5 * (input.lastIndex - i)
            val lo = key and ((1L shl shift) - 1)
            val hi = key ushr (shift + 5)
            val base = (hi shl (shift + 5)) or lo
            val current = (input[i] - 'a' + 1).toLong()
            val alternate = edges?.getOrNull(i)
            val allowed = possible(hi, lo, shift)
            for (c in NEXT[input[i] - 'a']) {
                val letter = c - 'a' + 1
                if (allowed and (1 shl letter) != 0) {
                    val gain = when (c) {
                        alternate -> strength?.getOrNull(i)?.coerceIn(2, 6) ?: 3
                        nearby?.getOrNull(i) -> 2
                        else -> 1
                    }
                    consider(base or (letter.toLong() shl shift), gain)
                }
            }
            if (i > 0) {
                val previous = hi and 31L
                if (previous == current) consider((hi shl shift) or lo)
                else {
                    val swap = previous xor current
                    consider(key xor (swap shl shift) xor (swap shl (shift + 5)))
                }
            }
        }
        if (input.length < 11) {
            for (i in 0..input.length) {
                val shift = 5 * i
                val lo = key and ((1L shl shift) - 1)
                val base = ((key xor lo) shl 5) or lo
                var allowed = possible(key ushr shift, lo, shift)
                // Inserting the same letter on either side of it gives the same key.
                if (i > 0) allowed = allowed and (1 shl (input[input.length - i] - 'a' + 1)).inv()
                while (allowed != 0) {
                    val letter = allowed.countTrailingZeroBits()
                    consider(base or (letter.toLong() shl shift))
                    allowed = allowed and (allowed - 1)
                }
            }
        }
        // A stray neighbouring tap can land between intended letters. Only try this if
        // the usual repairs failed. Keep the first and last initials of mixed input intact.
        if (best < 0 && input.length >= 5) {
            for (i in 1 until input.lastIndex) {
                val c = input[i]
                if (c == input[i - 1] || c == input[i + 1]) continue
                if (!neighbours(c, input[i - 1]) && !neighbours(c, input[i + 1])) continue
                val shift = 5 * (input.lastIndex - i)
                val lo = key and ((1L shl shift) - 1)
                consider(((key ushr (shift + 5)) shl shift) or lo)
            }
        }
        // Two independent slips: only look at the keys actually bordering both taps.
        if (best < 0 && edges != null && strength != null && input.length >= 6) {
            val positions = input.indices.filter { (strength.getOrNull(it) ?: 0) >= 4 &&
                neighbours(input[it], edges[it]) }
            if (positions.size in 2..4) for (a in positions) for (b in positions) if (b > a) {
                fun change(i: Int) = ((input[i] - 'a' + 1) xor (edges[i] - 'a' + 1)).toLong() shl (5 * (input.lastIndex - i))
                consider(key xor change(a) xor change(b))
            }
        }
        return if (best < 0) null else decode(best)
    }

    /** At most one strongly supported substitution and one unambiguous two-word reading.
     * Each half must exist exactly. Never displace a valid two-word spelling. */
    fun pair(raw: String, edges: CharArray, strength: IntArray): Match? {
        if (raw.length !in 12..22 || raw.any { it !in 'a'..'z' }) return null
        val taps = raw.indices.filter { (strength.getOrNull(it) ?: 0) >= 4 && neighbours(raw[it], edges[it]) }
        if (taps.size !in 1..3) return null
        fun lookup(text: String, from: Int, end: Int): Int {
            var code = 0L
            for (i in from until end) code = (code shl 5) or (text[i] - 'a' + 1).toLong()
            return find(code)
        }
        var result: Match? = null
        for (i in listOf(-1) + taps) {
            val s = if (i < 0) raw else raw.replaceRange(i, i + 1, edges[i].toString())
            for (cut in maxOf(4, s.length - 11)..minOf(11, s.length - 4)) {
                val a = lookup(s, 0, cut)
                if (a < 0) continue
                val b = lookup(s, cut, s.length)
                if (b < 0) continue
                if (i < 0) return null
                val left = decode(a); val right = decode(b)
                val match = Match(left.word + right.word, left.syllables + right.syllables)
                if (result != null && result != match) return null
                result = match
            }
        }
        return result
    }

    /** Exact multi-syllable arcs, used only by the pause decoder. */
    fun phrase(sounds: List<String>): String? {
        var key = 0L
        var n = 0
        for (part in sounds) for (c in part) {
            if (++n > 11 || c !in 'a'..'z') return null
            key = (key shl 5) or (c - 'a' + 1).toLong()
        }
        val slot = find(key)
        if (slot < 0) return null
        return decode(slot).takeIf { it.syllables == sounds }?.word
    }

    private fun decode(best: Int): Match {
        val offset = pool + data.getInt(best + 8)
        val breaks = data.getShort(offset + 4).toInt()
        val size = breaks ushr 12
        val word = String(CharArray(size) { data.getChar(offset + 6 + 2 * it) })
        var code = data.getLong(best)
        val spelling = StringBuilder()
        while (code != 0L) {
            spelling.append('a' + ((code and 31).toInt() - 1))
            code = code ushr 5
        }
        spelling.reverse()
        val parts = ArrayList<String>(word.length)
        var from = 0
        for (i in 1..spelling.length) {
            if (i == spelling.length || (breaks and (1 shl i)) != 0) {
                parts += spelling.substring(from, i)
                from = i
            }
        }
        return Match(word, parts)
    }

    companion object {
        private const val RECORDS = 4 + 65537 * 4
        private const val STRIDE = 12
        fun neighbours(a: Char, b: Char): Boolean = a in 'a'..'z' && b in NEXT[a - 'a']
        private val NEXT = run {
            val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
            val shift = listOf(0, 1, 3)
            val keys = rows.flatMapIndexed { y, row -> row.mapIndexed { x, c -> c to (2 * x + shift[y] to y) } }.toMap()
            Array(26) { i ->
                val key = 'a' + i
                val (x, y) = keys.getValue(key)
                keys.filter { (c, p) ->
                    c != key && kotlin.math.abs(p.first - x) <= 2 && kotlin.math.abs(p.second - y) <= 1
                }.keys.toCharArray()
            }
        }
    }
}
