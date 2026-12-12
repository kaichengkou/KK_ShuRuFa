package com.kk.shurufa.ime

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Fixed records from gen_rescue.py. One bounded, single-edit pass; no generated strings,
 * dictionary scans or Rime scratch sessions in the lookup loop. */
internal class RescueIndex(bytes: ByteBuffer) {
    private val data = bytes.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN)
    private val pool = RECORDS + data.getInt(RECORDS - 4) * STRIDE

    init {
        require(data.getInt(0) == 0x32524b4b && pool in RECORDS..data.limit())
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
    fun recover(input: String, edges: CharArray? = null): Match? {
        if (input.length !in 4..11 || input.none { it in "aoeiuv" }) return null
        var key = 0L
        for (c in input) {
            if (c !in 'a'..'z') return null
            key = (key shl 5) or (c - 'a' + 1).toLong()
        }
        if (find(key) >= 0) return null
        var best = -1
        var weight = 0L
        fun consider(variant: Long, edge: Boolean = false) {
            val at = find(variant)
            if (at < 0) return
            val score = data.getInt(pool + data.getInt(at + 8)).toLong() * (if (edge) 3 else 1)
            if (score > weight) { best = at; weight = score }
        }
        for (i in input.indices) {
            val shift = 5 * (input.lastIndex - i)
            val lo = key and ((1L shl shift) - 1)
            val hi = key ushr (shift + 5)
            val base = (hi shl (shift + 5)) or lo
            val current = (input[i] - 'a' + 1).toLong()
            val alternate = edges?.getOrNull(i)
            for (c in NEXT[input[i] - 'a']) {
                consider(base or ((c - 'a' + 1).toLong() shl shift), c == alternate)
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
                for (letter in 1L..26L) consider(base or (letter shl shift))
            }
        }
        if (best < 0) return null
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
