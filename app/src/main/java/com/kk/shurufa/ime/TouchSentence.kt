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
    private val omitted = HashMap<String, MutableList<String>>()
    private val exact = HashSet<String>()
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
            exact += sound
            // CyIME full-pinyin omission prism. Separate from exact spellings.
            if (sound.length >= 2) for (short in sound.indices.map { sound.removeRange(it, it+1) }.distinct()) {
                omitted.getOrPut(short) { ArrayList() }.add(sound)
            }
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
                // xi an and xian consume the same keys but are different graph edges.
                fun same(r: Reading) = if (deep) r.sounds == candidate.sounds else r.spelling == candidate.spelling
                if (options.none { same(it) && it.cost <= candidate.cost }) {
                    options.removeAll { same(it) }
                    options.add(candidate)
                    options.sortWith(compareBy<Reading> { it.edits }.thenBy { it.cost })
                    if (options.size > (if (deep) 10 else 5)) options.removeAt(options.lastIndex)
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
        if (deep) {
            val eligible = ready.filter { it.sounds.size in 2..24 }
            val head = eligible.distinctBy { it.spelling }.take(3)
            return (head + eligible.filterNot { it in head }).take(5)
        }
        if (ready.any { it.edits == 0 }) return emptyList()
        return ready.filter { it.sounds.size in 4..16 }.take(2)
    }

    fun isSound(s: String) = s in exact

    /** Secondary graph for broken spellings. Limit edits across the entire sentence,
     * and look up only the most promising complete paths in a scratch session. */
    fun repair(t: Trace, supports: (String, String) -> Boolean, cancelled: () -> Boolean): List<Reading> {
        val raw = t.raw
        if (raw.length !in 8..80 || raw.any { it !in 'a'..'z' }) return emptyList()
        val rows = Array(raw.length + 1) { mutableListOf<Reading>() }
        rows[0] += Reading(emptyList(), 0, 0)
        val order = compareBy<Reading> { it.cost }.thenBy { it.edits }.thenBy { it.spelling }
        for (start in raw.indices) {
            if (cancelled()) return emptyList()
            val ordered = rows[start].sortedWith(order).distinctBy { it.sounds }
            // Keep the best unedited path and paths with more than one correction.
            val active = ordered.groupBy { it.edits }.values.flatMap { it.take(6) }
            rows[start].clear()
            if (active.isEmpty()) continue
            for (end in start+1..minOf(raw.length, start+7)) {
                val piece = raw.substring(start, end)
                val arcs = linkedMapOf<String, Int>()
                fun add(s: String, cost: Int) {
                    if (s in exact && cost < (arcs[s] ?: Int.MAX_VALUE)) arcs[s] = cost
                }
                add(piece, 0)
                if (piece.length in 2..5) omitted[piece]?.forEach { add(it, if (piece in exact) 18 else 12) }
                // A missing vowel can leave a bare consonant inside an already broken
                // spelling. Only accept it next to a real word and a separate error.
                if (piece.length == 1 && start > 0 && end < raw.length && piece !in exact)
                    omitted[piece]?.forEach { add(it, 22) }
                for (i in piece.indices) {
                    val at = start+i
                    val near = t.near.getOrNull(at)
                    if (near != null && (t.strength.getOrNull(at) ?: 0) >= 4 && RescueIndex.neighbours(piece[i], near))
                        add(piece.replaceRange(i, i+1, near.toString()), 8)
                    if (i == 0) continue
                    if (piece[i] == piece[i-1]) add(piece.removeRange(i, i+1), 8)
                    else add(piece.replaceRange(i-1, i+1, "" + piece[i] + piece[i-1]), 10)
                }
                for ((sound, charge) in arcs) for (path in active) {
                    val edits = path.edits + if (charge > 0) 1 else 0
                    if (edits > 2 || path.sounds.size >= 24) continue
                    val prev = path.sounds.lastOrNull()
                    if (charge == 22 && path.edits == 0) continue
                    val support = if (prev != null && supports(prev, sound)) 7 else 0
                    rows[end] += Reading(path.sounds + sound, edits, path.cost + charge + 4 - support)
                }
            }
        }
        val finished = rows.last()
        if (finished.any { it.edits == 0 }) return emptyList()
        val candidates = finished.filter { it.sounds.size >= 3 }.sortedWith(order).distinctBy { it.spelling }
        val reserve = candidates.distinctBy { it.edits }
        return (reserve + candidates).distinctBy { it.spelling }.take(3).sortedWith(order)
    }
}
