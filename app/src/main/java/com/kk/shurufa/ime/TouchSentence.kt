package com.kk.shurufa.ime

/** A bounded pinyin lattice. A tap can stay where it landed, or pay a cost
 * for one of its two measured neighbours. No arbitrary keyboard substitutions.
 * Only run after a quiet interval and outside the UI thread. */
internal class TouchSentence(sounds: Set<String>) {
    private class Node {
        val children = arrayOfNulls<Node>(26)
        var syllable: String? = null
    }
    private val root = Node()
    init {
        for (sound in sounds) {
            if (sound.length !in 1..6 || sound.any { it !in 'a'..'z' } ||
                sound in listOf("m","n","ng","hm","hng")) continue
            var node = root
            for (ch in sound) {
                val k = ch - 'a'
                node = node.children[k] ?: Node().also { node.children[k] = it }
            }
            node.syllable = sound
        }
    }

    class Trace(val raw: String, val near: CharArray, val other: CharArray, val strength: IntArray, val costs: IntArray? = null)
    class Reading(val sounds: List<String>, val edits: Int, val cost: Int) {
        val spelling = sounds.joinToString("")
    }

    fun suggest(t: Trace, deep: Boolean = false): List<Reading> {
        val n = t.raw.length
        if (n !in (if (deep) 6..80 else 12..48) || t.raw.any { it !in 'a'..'z' } ||
            minOf(t.near.size, t.other.size, t.strength.size) < n) return emptyList()
        val limit = if (n < 22) 2 else 3
        val paths = Array(n+1) { mutableListOf<Reading>() }
        paths[0].add(Reading(emptyList(), 0, 0))
        fun walk(node: Node, pos: Int, path: Reading, edits: Int, cost: Int) {
            node.syllable?.let { syl ->
                val candidate = Reading(path.sounds + syl, edits, cost + 1)
                val options = paths[pos]
                if (options.none { it.spelling == candidate.spelling && it.cost <= candidate.cost }) {
                    options.removeAll { it.spelling == candidate.spelling }
                    options.add(candidate)
                    options.sortWith(compareBy<Reading> { it.edits }.thenBy { it.cost })
                    if (options.size > 5) options.removeAt(5)
                }
            }
            if (pos == n) return
            val key = t.raw[pos]
            node.children[key-'a']?.let { walk(it, pos+1, path, edits, cost) }
            val weight = t.strength[pos]
            if (edits >= limit || weight < 4) return
            fun substitute(ch: Char, charge: Int) {
                if (RescueIndex.neighbours(key, ch)) node.children[ch-'a']?.let {
                    walk(it, pos+1, path, edits+1, cost+charge)
                }
            }
            val packed = t.costs?.getOrNull(pos) ?: 0
            val near = if (packed == 0) 10-weight else 3 + (packed and 255) - 1
            val other = if (packed == 0) 9 else 3 + (packed ushr 8) - 1
            if (near <= 25) substitute(t.near[pos], near)
            if (weight >= 6 && other <= 25) substitute(t.other[pos], other)
        }
        for (i in 0 until n) for (path in paths[i]) walk(root, i, path, path.edits, path.cost)
        val ready = paths[n]
        if (deep) return ready.filter { it.sounds.size in 2..24 }.take(4)
        if (ready.any { it.edits == 0 }) return emptyList()
        return ready.filter { it.sounds.size in 4..16 }.take(2)
    }
}
