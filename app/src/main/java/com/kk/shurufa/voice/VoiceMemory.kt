package com.kk.shurufa.voice

import com.kk.shurufa.ime.Background
import com.kk.shurufa.ime.isCjk
import com.kk.shurufa.ime.replaceSnapshot
import java.io.File
import java.io.IOException

/**
 * What dictation knows of the person: the words they had to look for while typing (a name, a
 * term, a nickname), and the characters they put right after speaking. It is part of what the
 * keyboard learns: kept on the phone only, cleared and backed up with the rest. All in 简体, as
 * the recognizer writes.
 */
class VoiceMemory(
    private val file: File,
    /** The phrases of 自定义词库, when they changed since they were last asked for. */
    private val phrases: () -> List<String>? = { null },
    private val today: () -> Int = { (System.currentTimeMillis() / 86_400_000L).toInt() },
) {
    /** [made]: put together by the person, so no dictionary has it; otherwise just not the first choice. */
    class Word(val text: String, val made: Boolean)
    /** [exact]: the same two characters stood on either side; [times] it was put right beside this neighbour. */
    class Fix(val char: Char, val exact: Boolean, val times: Int)
    private class Entry(val meant: Char?, val made: Boolean, var count: Int, var day: Int)

    private val words = LinkedHashMap<String, Entry>()
    /** By what was heard with the two characters on either side of it. */
    private val fixes = LinkedHashMap<String, Entry>()
    private var custom: List<String> = emptyList()
    private var loaded = false
    private var dirty = false
    private var epoch = 0
    /** Goes up whenever [words] would answer differently. */
    @Volatile var version = 0
        private set

    init { live = this }

    /** Reads what is new on file (blocking; off the main thread). What was learned meanwhile stays. */
    fun refresh() {
        phrases()?.let { list ->
            synchronized(this) { custom = list.filter(::valid); version++ }
        }
        val token = synchronized(this) { if (loaded) return; loaded = true; epoch }
        val rows = try { if (file.isFile) file.readLines().map { it.split('\t') } else emptyList() } catch (_: IOException) { emptyList() }
        synchronized(this) {
            if (token != epoch) return
            for (p in rows) {
                if (p.size < 5) continue
                val count = p[3].toIntOrNull()?.coerceIn(1, 99) ?: continue
                val day = p[4].toIntOrNull() ?: continue
                when (p[0]) {
                    "w" -> if (valid(p[1])) words.getOrPut(p[1]) { Entry(null, p[2] == "1", count, day) }
                    "f" -> if (p[1].length == 5 && p[2].length == 1) fixes.getOrPut(p[1]) { Entry(p[2][0], false, count, day) }
                }
            }
            version++
        }
    }

    /**
     * [text] was typed and stayed. Only a word that was [chosen] on purpose or [made] of single
     * characters is news; one known already is remembered longer.
     */
    fun typed(text: String, chosen: Boolean, made: Boolean = false) {
        if (!valid(text)) return
        synchronized(this) {
            val e = words[text]
            if (e == null && !made && !(chosen && text.length <= 4)) return
            words.remove(text)
            words[text] = Entry(null, made || e?.made == true, ((e?.count ?: 0) + 1).coerceAtMost(99), today())
            if (words.size > MAX_WORDS) oldest(words)
            if (e == null || (made && !e.made)) version++
            dirty = true
        }
    }

    /** In [raw], as the recognizer wrote it, the character [at] was put right: it is [meant] (what was heard, if that was right after all). */
    fun corrected(raw: String, at: Int, meant: Char) {
        if (at !in raw.indices || !isCjk(raw[at]) || !isCjk(meant)) return
        synchronized(this) {
            val k = around(raw, at)
            val e = fixes.remove(k)
            fixes[k] = Entry(meant, false, (if (e?.meant == meant) e.count + 1 else 1).coerceAtMost(99), today())
            if (fixes.size > MAX_FIXES) oldest(fixes)
            dirty = true
        }
    }

    /** What the character [at] in [raw] meant the last time it was heard between, or beside, the same characters. */
    fun meant(raw: String, at: Int): Fix? = synchronized(this) {
        if (fixes.isEmpty()) return null
        val k = around(raw, at)
        // a 是 all by itself, or beside one other, may be meant another way the next time
        fixes[k]?.let { return Fix(it.meant!!, exact = k.count { c -> c != EDGE } > 2, it.count) }
        var near: Entry? = null
        var side = 0
        for ((f, e) in fixes) {
            if (f[2] != k[2] || e.meant == k[2]) continue
            val beside = if (k[1] != EDGE && f[1] == k[1]) 1 else if (k[3] != EDGE && f[3] == k[3]) 3 else continue
            if (near == null || e.day >= near.day) { near = e; side = beside }
        }
        val last = near ?: return null
        val times = fixes.entries.sumOf { (f, e) -> if (f[2] == k[2] && f[side] == k[side] && e.meant == last.meant) e.count else 0 }
        Fix(last.meant!!, false, times)
    }

    /** The person's words, those used last first. */
    fun words(): List<Word> = synchronized(this) {
        words.entries.sortedByDescending { it.value.day * 100L + it.value.count }.map { Word(it.key, it.value.made) } +
            custom.filter { it !in words }.map { Word(it, true) }
    }

    fun forget(word: String): Boolean = synchronized(this) {
        if (words.remove(word) == null) return false
        dirty = true; version++
        true
    }

    private fun oldest(map: LinkedHashMap<String, Entry>) {
        // used often counts for a while: ten times weigh as much as two months
        map.minByOrNull { it.value.day + 6 * minOf(it.value.count, 30) + if (it.value.made) 60 else 0 }?.let { map.remove(it.key) }
    }

    fun save() {
        val token = synchronized(this) { if (!dirty) return; dirty = false; epoch }
        Background.run {
            refresh()
            val out = synchronized(this) {
                if (token != epoch) return@run
                buildString {
                    for ((w, e) in words) row("w", w, if (e.made) "1" else "", e)
                    for ((k, e) in fixes) row("f", k, e.meant.toString(), e)
                }
            }
            val tmp = File(file.path + ".tmp")
            try {
                tmp.writeText(out)
                synchronized(this) { if (token == epoch) tmp.replaceSnapshot(file) }
            } catch (_: IOException) {
                synchronized(this) { if (token == epoch) dirty = true }
            } finally { tmp.delete() }
        }
    }

    private fun StringBuilder.row(kind: String, what: String, detail: String, e: Entry) {
        append(kind).append('\t').append(what).append('\t').append(detail).append('\t').append(e.count).append('\t').append(e.day).append('\n')
    }

    @Synchronized fun clear() {
        epoch++
        words.clear(); fixes.clear()
        loaded = true; dirty = false; version++
        file.delete()
    }

    companion object {
        /** learned_*.tsv goes into the backup. */
        const val FILE = "learned_voice.tsv"
        private const val MAX_WORDS = 1500
        private const val MAX_FIXES = 300
        /** Where there is no Chinese character on that side. */
        private const val EDGE = '·'

        private fun valid(w: String) = w.length in 2..6 && w.all(::isCjk)
        private fun around(s: String, at: Int): String {
            val out = CharArray(5) { EDGE }
            out[2] = s[at]
            // what stands behind a comma or a letter is not next to it
            for (d in intArrayOf(-1, 1)) for (j in 1..2) { val c = s.getOrNull(at + d * j); if (c != null && isCjk(c)) out[2 + d * j] = c else break }
            return String(out)
        }

        @Volatile private var live: VoiceMemory? = null
        fun clearAll(context: android.content.Context) {
            live?.clear()
            File(context.filesDir, FILE).delete()
        }
    }
}
