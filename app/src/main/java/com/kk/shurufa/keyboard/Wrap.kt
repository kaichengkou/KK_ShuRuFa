package com.kk.shurufa.keyboard

import android.icu.text.BreakIterator
import java.util.Locale

/**
 * Where a few words are broken into lines, the way one would write them by hand: after a mark if
 * the lines come out even, else between two words, and inside a word only when nothing else fits.
 * As few lines as will do. For a line or two that somebody says, not for an article.
 */
internal object Wrap {
    private const val CLOSING = "，。！？、；：…”’）」》】,.!?;:)]}—～~·"
    private const val OPENING = "“‘（「《【([{"
    private const val NEVER = 1e6f

    /** The lines of [text] as (start, end), each at most [maxW] wide; [width] measures a part of it. */
    fun lines(text: String, maxW: Float, width: (Int, Int) -> Float): List<IntArray> {
        val out = ArrayList<IntArray>()
        var words: Set<Int>? = null
        var from = 0
        while (from <= text.length) {
            val end = text.indexOf('\n', from).let { if (it < 0) text.length else it }
            if (end == from || width(from, end) <= maxW) out += intArrayOf(from, end)
            else out += split(text, from, end, maxW, words ?: between(text).also { words = it }, width)
            from = end + 1
        }
        return out
    }

    /** Where one word ends and the next begins (ICU knows Chinese words). */
    fun between(text: String): Set<Int> = runCatching {
        val it = BreakIterator.getWordInstance(Locale.CHINESE).apply { setText(text) }
        generateSequence(it.first()) { _ -> it.next().takeIf { p -> p != BreakIterator.DONE } }.toSet()
    }.getOrDefault(emptySet())

    /** What it costs to go to a new line before character [p]. */
    private fun cost(text: String, p: Int, words: Set<Int>): Float {
        val a = text[p - 1]; val b = text[p]
        return when {
            a.isHighSurrogate() || b in CLOSING || a in OPENING -> NEVER
            a in CLOSING -> 0f
            a == ' ' -> 0.1f
            latin(a) && latin(b) -> 40f
            p in words -> 0.25f
            else -> 1.2f
        }
    }
    private fun latin(c: Char) = c.isLetterOrDigit() && c.code < 0x2E80

    private fun split(text: String, from: Int, to: Int, maxW: Float, words: Set<Int>, width: (Int, Int) -> Float): List<IntArray> {
        val n = to - from
        val total = width(from, to)
        var k = kotlin.math.ceil(total / maxW).toInt().coerceAtLeast(2)
        while (k <= n) {
            val even = total / k
            // best[j][p]: the cheapest way to have j lines end before character p
            val best = Array(k + 1) { FloatArray(n + 1) { NEVER * 10 } }
            val back = Array(k + 1) { IntArray(n + 1) }
            best[0][0] = 0f
            for (j in 1..k) for (p in 1..n) {
                val gap = if (p == n) 0f else cost(text, from + p, words)
                if (gap >= NEVER) continue
                for (q in p - 1 downTo 0) {
                    if (best[j - 1][q] >= NEVER) continue
                    val w = width(from + q, from + p)
                    if (w > maxW) break
                    val off = (w - even) / maxW
                    val c = best[j - 1][q] + gap + off * off * 4f
                    if (c < best[j][p]) { best[j][p] = c; back[j][p] = q }
                }
            }
            if (best[k][n] < NEVER) {
                val out = ArrayDeque<IntArray>()
                var p = n
                for (j in k downTo 1) { val q = back[j][p]; out.addFirst(intArrayOf(from + q, from + p)); p = q }
                return out.toList()
            }
            k++
        }
        return listOf(intArrayOf(from, to))
    }
}
