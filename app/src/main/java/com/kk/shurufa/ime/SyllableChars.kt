package com.kk.shurufa.ime

import android.content.Context

/**
 * 字表: every character a syllable can be, the commonest first — the 8105 characters of the
 * 通用规范汉字表 with the weights Rime itself ranks them by. Read once, off the main thread.
 */
internal class SyllableChars(private val context: Context) {
    @Volatile private var table: Map<String, List<String>>? = null
    @Volatile private var loading = false
    val ready get() = table != null

    /** Reads the table if it is not there yet; [then] runs on the main thread once it is. */
    fun load(then: () -> Unit = {}) {
        if (table != null || loading) return
        loading = true
        Background.load({
            try { table = context.assets.open(FILE).bufferedReader().useLines { read(it) }; true } catch (_: Exception) { false } finally { loading = false }
        }) { if (it) then() }
    }

    /** The characters for [syllable]; for an initial alone, those of every syllable it begins. Empty until read. */
    fun of(syllable: String): List<String> {
        val t = table ?: return emptyList()
        val s = spelled(syllable)
        // n and m are syllables of their own in the table (嗯, 呣), but typed they stand for what they begin
        if (s.length > 1 || s in "aeo") t[s]?.let { return it }
        // z t j: a character of each such syllable in turn, so the common ones of all come first
        val lists = t.keys.filter { it.startsWith(s) }.sorted().map { t.getValue(it) }
        val out = LinkedHashSet<String>()
        var i = 0
        while (out.size < ABBREVIATED && lists.any { i < it.size }) { for (l in lists) l.getOrNull(i)?.let { out += it }; i++ }
        return out.toList()
    }

    companion object {
        private const val FILE = "rime/cn_dicts/8105.dict.yaml"
        private const val ABBREVIATED = 240

        /** The table's own spelling: ju for jv, lve for lue. */
        internal fun spelled(s: String): String = when {
            s.length > 1 && s[0] in "jqxy" && s[1] == 'v' -> s[0] + "u" + s.substring(2)
            s == "lue" || s == "nue" -> s[0] + "ve"
            else -> s.replace('ü', 'v')
        }

        /** Lines of "字 TAB pinyin TAB weight" after the header. */
        internal fun read(lines: Sequence<String>): Map<String, List<String>> {
            val out = HashMap<String, MutableList<Pair<String, Long>>>()
            var body = false
            for (line in lines) {
                if (!body) { body = line == "..."; continue }
                if (line.isEmpty() || line[0] == '#') continue
                val a = line.indexOf('\t'); val b = line.indexOf('\t', a + 1)
                if (a <= 0 || b <= a) continue
                out.getOrPut(line.substring(a + 1, b)) { ArrayList() } += line.substring(0, a) to (line.substring(b + 1).trim().toLongOrNull() ?: 0L)
            }
            return out.mapValues { (_, l) -> l.sortedByDescending { it.second }.map { it.first }.distinct() }
        }
    }
}
