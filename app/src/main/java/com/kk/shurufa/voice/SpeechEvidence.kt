package com.kk.shurufa.voice

import kotlin.math.exp
import kotlin.math.ln1p

/** Compare CTC paths on the same frames. Frame normalizers cancel in a difference,
 * so keep logits and clamp rare tokens to the twentieth score, as in training. */
internal class SpeechEvidence(private val rows: Array<FloatArray>, private val vocab: Map<String, Int>) {
    private val floors = FloatArray(rows.size) { t ->
        if (t < 4) 0f else {
            val top = FloatArray(20) { Float.NEGATIVE_INFINITY }
            for (x in rows[t]) if (x > top[19]) {
                var j = 19
                while (j > 0 && x > top[j-1]) { top[j] = top[j-1]; j-- }
                top[j] = x
            }
            top[19]
        }
    }

    private fun ids(text: String): List<Int>? {
        val out = ArrayList<Int>()
        var i = 0
        fun latin(c: Char) = c in 'a'..'z' || c in 'A'..'Z'
        while (i < text.length) {
            val ch = text[i]
            if (ch.isWhitespace()) { i++; continue }
            if (!latin(ch)) {
                out.add(vocab["$ch"] ?: vocab["▁$ch"] ?: return null)
                i++
                continue
            }
            val start = i
            var end = i+1
            while (end < text.length && (latin(text[end]) || text[end] == '\'')) end++
            while (i < end) {
                var found = false
                for (j in minOf(i+12, end) downTo i+1) {
                    val piece = text.substring(i, j).lowercase()
                    val id = if (i == start) vocab["▁$piece"] ?: vocab[piece] else vocab[piece] ?: vocab["▁$piece"]
                    if (id == null) continue
                    out.add(id); i = j; found = true; break
                }
                if (!found) return null
            }
        }
        return out
    }

    private fun plus(a: Double, b: Double): Double {
        val lo = minOf(a,b); val hi = maxOf(a,b)
        return if (!lo.isFinite() || hi-lo > 32) hi else hi + ln1p(exp(lo-hi))
    }

    fun score(text: String): Double? {
        val tokens = ids(text) ?: return null
        if (tokens.size > rows.size-4) return null
        val path = IntArray(tokens.size*2+1) { if (it%2 == 0) 0 else tokens[it/2] }
        val state = DoubleArray(path.size) { Double.NEGATIVE_INFINITY }
        state[0] = 0.0
        for (t in 4 until rows.size) {
            val frame = rows[t]
            for (j in minOf(state.lastIndex, 2*(t-4)+2) downTo 0) {
                val id = path[j]
                var mass = state[j]
                if (j>0) mass = plus(mass, state[j-1])
                if (j>=2 && id != 0 && id != path[j-2]) mass = plus(mass, state[j-2])
                state[j] = mass + if (id == 0) frame[0] else maxOf(frame[id], floors[t])
            }
        }
        return if (tokens.isEmpty()) state[0] else plus(state.last(), state[state.lastIndex-1])
    }
}
