package com.kk.shurufa.voice

import org.json.JSONObject
import java.text.Normalizer
import kotlin.math.ln

/**
 * Reader for CyIME's speech/fusion-model.json v1. The input order is part of
 * the model format. See docs/design-0.34.md for the pinned model and protocol.
 * No recording, transcripts or features leave the decoder.
 */
class SpeechFusion(json: String) {
    private class Branch(t: JSONObject, i: Int) {
        val feature = t.getJSONArray("f").getInt(i)
        val split = t.getJSONArray("t").getDouble(i)
        val left = t.getJSONArray("l").getInt(i)
        val right = t.getJSONArray("r").getInt(i)
        val leaf = t.getJSONArray("leaf").getInt(i) != 0
        val score = t.getJSONArray("v").getDouble(i)
    }
    private val bias: Double
    private val forest: Array<Array<Branch>>
    init {
        val data = JSONObject(json)
        require(data.getInt("version") == 1 && data.getJSONArray("features").length() == 28)
        val cut = data.getDouble("threshold")
        bias = data.getDouble("baseline") - ln(cut / (1.0 - cut))
        val trees = data.getJSONArray("trees")
        forest = Array(trees.length()) { n ->
            val t = trees.getJSONObject(n)
            Array(t.getJSONArray("leaf").length()) { Branch(t, it) }
        }
    }

    private fun preferStream(x: DoubleArray): Boolean {
        var score = bias
        for (tree in forest) {
            var b = tree[0]
            while (!b.leaf) b = tree[if (x[b.feature] <= b.split) b.left else b.right]
            score += b.score
        }
        return score > 0
    }

    private data class UnitAt(val key: String, val start: Int, val end: Int)
    private fun units(s: String) = buildList {
        var offset = 0
        while (offset < s.length) {
            val end = offset + Character.charCount(s.codePointAt(offset))
            val key = Normalizer.normalize(s.substring(offset, end), Normalizer.Form.NFKC).lowercase()
            if (key.isNotEmpty()) {
                val c = key.codePointAt(0)
                if (Character.isLetterOrDigit(c) || Character.getType(c).toByte() in
                    listOf(Character.LETTER_NUMBER, Character.OTHER_NUMBER)) add(UnitAt(key, offset, end))
            }
            offset = end
        }
    }
    private class Edit(val a: Int, val b: Int, val endA: Int, val endB: Int)

    /** Backtrack a minimal edit path. Prefer a substitution on equal costs. */
    private fun align(a: List<UnitAt>, b: List<UnitAt>): List<Edit> {
        val cost = Array(a.size+1) { i -> IntArray(b.size+1) { j -> i+j } }
        for (i in a.indices) for (j in b.indices) cost[i+1][j+1] = minOf(
            cost[i+1][j]+1, cost[i][j+1]+1, cost[i][j]+(if (a[i].key == b[j].key) 0 else 1))
        val edits = ArrayList<Edit>()
        var i = a.size; var j = b.size
        var ia = i; var jb = j
        fun emit() { if (i != ia || j != jb) edits.add(Edit(i, j, ia, jb)) }
        while (i+j > 0) {
            when {
                i>0 && j>0 && a[i-1].key == b[j-1].key -> { emit(); ia = --i; jb = --j }
                i>0 && j>0 && cost[i-1][j-1] + 1 == cost[i][j] -> { i--; j-- }
                i>0 && cost[i-1][j] + 1 == cost[i][j] -> i--
                else -> j--
            }
        }
        emit()
        return edits.asReversed()
    }

    fun merge(first: String, heard: Heard, seconds: Double, acoustic: (String) -> Double?): Heard {
        val second = heard.text
        if (second.isBlank()) return Heard(first)
        if (first.isBlank() || first == second || maxOf(first.length, second.length) > 400) return heard
        val a = units(first); val b = units(second)
        if (a.isEmpty() || b.isEmpty()) return heard
        val edits = align(a, b)
        if (edits.isEmpty()) return heard
        if (edits.size > 16) return Heard(first)
        fun letter(c: Char?) = c != null && c.code < 128 && c.isLetter()
        fun patch(r: Edit, value: String): String {
            val start = b.getOrNull(r.b)?.start ?: second.trimEnd { it in "，。？！、；：,.?!;: " }.length
            val end = if (r.b == r.endB) start else b[r.endB-1].end
            var take = if (r.a == r.endA) "" else first.substring(a[r.a].start, a[r.endA-1].end)
            if (letter(value.getOrNull(start-1)) && letter(take.firstOrNull())) take = " $take"
            if (letter(value.getOrNull(end)) && letter(take.lastOrNull())) take += " "
            return value.replaceRange(start, end, take)
        }
        fun flag(test: Boolean) = if (test) 1.0 else 0.0
        val base = acoustic(second)?.takeIf { it.isFinite() }
        var result = second
        for (r in edits.asReversed()) {
            val x = DoubleArray(28)
            val u = a.subList(r.a, r.endA).joinToString("") { it.key }
            val w = b.subList(r.b, r.endB).joinToString("") { it.key }
            val delta = base?.let { score -> acoustic(patch(r, second))?.takeIf { it.isFinite() }
                ?.let { Math.round((it - score) * 1000.0) / 1000.0 } }
            x[0] = flag(u.isEmpty()); x[1] = flag(w.isEmpty()); x[2] = 1.0-x[0]-x[1]
            x[3] = (r.endA-r.a).toDouble(); x[4] = (r.endB-r.b).toDouble()
            x[5] = flag(u.any { it in 'a'..'z' }); x[6] = flag(w.any { it in 'a'..'z' })
            x[7] = flag((u+w).any { it in '0'..'9' })
            x[8] = flag((u+w).all { it in "嗯啊呃哦呀吧呢嘛哈唉诶额" })
            x[9] = delta ?: 0.0; x[10] = x[9]/maxOf(x[3],x[4]); x[11] = flag(delta == null)
            x[12] = seconds; x[13] = first.codePointCount(0, first.length)/maxOf(.1,seconds)
            x[14] = r.b.toDouble()/second.codePointCount(0, second.length)
            x[15] = edits.size.toDouble()
            x[18] = 1.0 // X-ASR streaming
            x[25] = 1.0 // SenseVoice
            if (preferStream(x)) result = patch(r, result)
        }
        if (result == second) return heard
        if (result.isBlank()) return Heard(first)
        if (result.length != second.length) return Heard(result)
        return Heard(result, heard.others.filterKeys { result[it] == second[it] })
    }
}
