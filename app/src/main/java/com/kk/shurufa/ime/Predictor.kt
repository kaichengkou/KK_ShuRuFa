package com.kk.shurufa.ime

import android.content.Context

/**
 * 词语联想: after a word is committed, suggests what usually follows it in the dictionary
 * ("中国" → 人民, 银行, 特色 …), and with 古诗文 on, the next line of a poem. Both tables are
 * sorted UTF-8 files searched in place: nothing is parsed into objects, so they cost little
 * more memory than their bytes.
 */
class Predictor(private val context: Context, private val memory: ZhMemory? = null) {
    @Volatile private var words: TsvIndex? = null
    @Volatile private var poetry: TsvIndex? = null

    fun load() {
        if (words != null) return
        Background.run { if (words == null) words = TsvIndex(context.assets.open("data/predict_zh.txt").use { it.readBytes() }) }
    }

    /** 古诗文扩展包: line → the line that follows it. */
    fun loadPoetry() {
        if (poetry != null) return
        Background.run { if (poetry == null) poetry = TsvIndex(context.assets.open("data/poetry_next.txt").use { it.readBytes() }) }
    }

    fun dropPoetry() { poetry = null }

    /** The next line of a poem when [before] ends with one of its lines (punctuation allowed after it). */
    fun nextLine(before: String): String? {
        val p = poetry ?: return null
        val t = before.trimEnd { !Character.isLetterOrDigit(it) && Character.UnicodeScript.of(it.code) != Character.UnicodeScript.HAN }
        // the next line comes with its marks (，疑是地上霜。); one already typed is not doubled
        val marked = t.length < before.length
        for (len in minOf(14, t.length) downTo 4) p[t.takeLast(len)]?.let { return if (marked) it.trimStart { c -> c in "，。！？；：、" } else it }
        return null
    }

    /** Continuations for [key], best first; empty while the index is still loading. */
    fun lookup(key: String): List<String> = words?.get(key)?.split(' ')?.filter { it.isNotEmpty() }.orEmpty()

    /** Suggestions for the text just before the cursor: tries the last 4, 3, 2 and 1 characters. */
    fun suggest(before: String, personal: Boolean = true, scene: WritingScene = WritingScene.GENERAL): List<String> {
        val out = LinkedHashSet<String>()
        nextLine(before)?.let { out += it }
        val han = ZhMemory.key(before)
        if (han.isNotEmpty()) {
            val local = memory.takeIf { personal }
            val excluded = local?.rejected(han)
            if (excluded != null) out.remove(excluded)
            ContextRanker.rank(han, scene, words, out, local?.evidence(han).orEmpty(), excluded)
        }
        return out.asSequence().filterNot { Muted.has(context, it) }.take(16).toList()
    }
}

/**
 * A file of `key<TAB>value` lines sorted by the UTF-8 bytes of the key, searched in place with a
 * binary search over line starts.
 */
class TsvIndex(private val bytes: ByteArray) {
    private val starts: IntArray

    init {
        var n = 0
        for (i in bytes.indices) if (bytes[i] == NL && i + 1 < bytes.size) n++
        val idx = IntArray(if (bytes.isEmpty()) 0 else n + 1)
        var k = 0
        if (bytes.isNotEmpty()) idx[k++] = 0
        for (i in 0 until bytes.size - 1) if (bytes[i] == NL) idx[k++] = i + 1
        starts = idx
    }

    val size get() = starts.size

    /** The value for [key], or null. */
    operator fun get(key: String): String? {
        val kb = key.toByteArray(Charsets.UTF_8)
        var lo = 0
        var hi = starts.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val s = starts[mid]
            val c = compare(s, kb)
            when {
                c < 0 -> lo = mid + 1
                c > 0 -> hi = mid - 1
                else -> {
                    val tab = s + kb.size
                    if (tab >= bytes.size || bytes[tab] != TAB) return ""
                    return value(tab + 1)
                }
            }
        }
        return null
    }

    fun hasPrefix(prefix: String): Boolean {
        val key = prefix.toByteArray(Charsets.UTF_8)
        val i = lowerBound(key)
        return i < starts.size && matchesPrefix(starts[i], key)
    }

    /**
     * Calls [f] with (key, value) for each line whose key starts with [prefix], in key order,
     * at most [limit] lines.
     */
    fun prefix(prefix: String, limit: Int, f: (String, String) -> Unit) {
        val pb = prefix.toByteArray(Charsets.UTF_8)
        var i = lowerBound(pb)
        var n = 0
        while (i < starts.size && n < limit) {
            val s = starts[i]
            if (!matchesPrefix(s, pb)) break
            var tab = s + pb.size
            while (!keyEnd(tab)) tab++
            val v = if (tab < bytes.size && bytes[tab] == TAB) value(tab + 1) else ""
            f(String(bytes, s, tab - s, Charsets.UTF_8), v)
            i++; n++
        }
    }

    /** A CRLF checkout must not turn a score such as "195" into "195\r". */
    private fun value(start: Int): String {
        var end = start
        while (end < bytes.size && bytes[end] != NL && bytes[end] != CR) end++
        return String(bytes, start, end - start, Charsets.UTF_8)
    }

    /** First line whose key is at least [key] in UTF-8 byte order. */
    private fun lowerBound(key: ByteArray): Int {
        var lo = 0
        var hi = starts.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (compare(starts[mid], key) < 0) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun matchesPrefix(start: Int, key: ByteArray): Boolean {
        for (j in key.indices) if (keyEnd(start + j) || bytes[start + j] != key[j]) return false
        return true
    }

    private fun compare(start: Int, key: ByteArray): Int {
        for (j in key.indices) {
            val i = start + j
            if (keyEnd(i)) return -1
            val a = bytes[i].toInt() and 0xff
            val b = key[j].toInt() and 0xff
            if (a != b) return a - b
        }
        return if (keyEnd(start + key.size)) 0 else 1
    }

    private fun keyEnd(i: Int) = i >= bytes.size || bytes[i] == TAB || bytes[i] == NL || bytes[i] == CR

    private companion object {
        const val NL = '\n'.code.toByte()
        const val CR = '\r'.code.toByte()
        const val TAB = '\t'.code.toByte()
    }
}
