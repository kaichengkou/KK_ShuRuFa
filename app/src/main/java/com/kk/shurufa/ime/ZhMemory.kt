package com.kk.shurufa.ime

import android.content.Context
import java.io.File
import kotlin.math.pow

/** Bounded on-device association model. Short contexts back off only after corroboration.
 * A one-off ending fades fast. A confirmed habit survives much longer. */
class ZhMemory(context: Context, private val today: () -> Int = { (System.currentTimeMillis() / 86_400_000L).toInt() }) {
    private val context = context.applicationContext
    private val file get() = File(context.filesDir, FILE)
    private data class Entry(var count: Float, var day: Int, var habit: Boolean = false, var pinned: Boolean = false, var direct: Boolean = false)
    private val map = LinkedHashMap<String, HashMap<String, Entry>>(256, 0.75f, true)
    private data class Choice(val word: String, val rejected: String?)
    private val session = LinkedHashMap<String, Choice>()
    // User actions during the asynchronous initial read take precedence over disk.
    private val forgotten = HashSet<String>()
    private val changedPins = HashSet<String>()
    private var size = 0
    private var loaded = false
    private var loading = false
    private var dirty = false
    private var epoch = 0
    private val io = Any()
    internal var onClear: (() -> Unit)? = null

    init { live = this }

    fun load() {
        val token = synchronized(map) {
            if (loaded || loading) return
            loading = true
            epoch
        }
        Background.run {
            val rows = ArrayList<Triple<String, String, Entry>>()
            runCatching {
                if (file.exists()) file.forEachLine { line ->
                    val p = line.split('\t')
                    if (p.size < 4 || p[0].length !in 1..MAX_CTX || !valid(p[1]) || rows.size >= MAX_PAIRS) return@forEachLine
                    if (key(p[0]) != p[0]) return@forEachLine
                    val count = p[2].toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f } ?: return@forEachLine
                    val day = p[3].toIntOrNull() ?: return@forEachLine
                    // Old four-column files already used a 90-day half life.
                    val flags = p.getOrNull(4)?.toIntOrNull() ?: 1
                    rows += Triple(p[0], p[1], Entry(count, day, flags and 1 != 0, flags and 2 != 0, flags and 4 != 0))
                }
            }
            synchronized(map) {
                if (token != epoch) return@synchronized
                val d = today()
                for ((key, word, old) in rows) {
                    if (word in forgotten) continue
                    val current = entry(key, word, d)
                    current.count = (current.count + decay(old, d)).coerceAtMost(60f)
                    current.habit = current.habit || old.habit
                    current.direct = current.direct || old.direct
                    if (key !in changedPins) current.pinned = old.pinned
                }
                forgotten.clear()
                changedPins.clear()
                loaded = true
                loading = false
            }
        }
    }

    private fun entry(key: String, word: String, day: Int): Entry {
        val row = map.getOrPut(key) { HashMap() }
        row[word]?.let { return it }
        if (row.size >= MAX_ROW) {
            val weakest = row.entries.minByOrNull { if (it.value.pinned) Float.MAX_VALUE else decay(it.value, day) }
            if (weakest != null) { row.remove(weakest.key); size-- }
        }
        // Incremental bounded eviction avoids sorting the whole store on a key press.
        if (size >= MAX_PAIRS) {
            var victim: String? = null
            var lowest = Float.MAX_VALUE
            var sampled = 0
            for ((k, entries) in map) {
                if (k == key || entries.values.any { it.pinned }) continue
                val strength = entries.values.maxOfOrNull { decay(it, day) } ?: 0f
                if (strength < lowest) { victim = k; lowest = strength }
                if (lowest < 0.1f || ++sampled == 12) break
            }
            if (victim != null) size -= map.remove(victim)!!.size
            else {
                if (row.isEmpty()) map.remove(key)
                return Entry(0f, day)
            }
        }
        return Entry(0f, day).also { size++; row[word] = it }
    }

    fun endSession() = synchronized(map) { session.clear() }

    fun learn(before: String, next: String, selected: Boolean = false, rejected: String? = null) {
        val han = key(before)
        val word = next.takeWhile(::isHan)
        if (han.isEmpty() || !valid(word)) return
        val d = today()
        synchronized(map) {
            session.remove(han)
            session[han] = Choice(word, rejected?.takeIf { it != word && valid(it) })
            if (session.size > 48) session.remove(session.keys.first())
            for (len in 1..han.length) {
                if (len > 3 && len != han.length) continue
                val k = han.takeLast(len)
                val e = entry(k, word, d)
                val score = decay(e, d)
                if ((e.day < d && score > 0.35f) || score >= 2.5f) e.habit = true
                if (len == han.length) e.direct = true
                e.count = (score + when {
                    len != han.length -> 1f
                    rejected != null -> 2.5f
                    selected -> 1.5f
                    else -> 1f
                }).coerceAtMost(60f)
                e.day = d
            }
            if (rejected != null && rejected != word) {
                // Penalise only the same context. A deletion alone is not a rejection.
                map[han]?.get(rejected)?.let {
                    if (!it.pinned) { it.count = (decay(it, d) * 0.35f - 1f).coerceAtLeast(0f); it.day = d }
                }
            }
            dirty = true
        }
    }

    /** A public dictionary may suggest a just-rejected word too. Hide it in the
     * exact same context for this session only, unless the user pinned it. */
    internal fun rejected(han: String): String? = synchronized(map) {
        session[han]?.rejected?.takeUnless { map[han]?.get(it)?.pinned == true }
    }

    fun suggest(before: String, max: Int = 8): List<String> =
        evidence(before, max).map { it.word }

    internal data class Evidence(val word: String, val count: Float, val length: Int,
                                 val recent: Boolean, val pinned: Boolean) {
        val priority get() = if (pinned) 1000f else count + if (recent) 1.5f else 0f
    }

    internal fun evidence(before: String, max: Int = 8): List<Evidence> {
        val han = key(before)
        if (han.isEmpty() || max <= 0) return emptyList()
        val d = today()
        val out = LinkedHashMap<String, Evidence>()
        synchronized(map) {
            // An explicit rejection in a longer context must not come straight back
            // via its shorter suffix. Other contexts can still suggest that word.
            val exact = map[han]
            val excluded = rejected(han)
            for (len in han.length downTo 1) {
                val k = han.takeLast(len)
                val row = map[k] ?: continue
                val recent = if (len == han.length) session[k]?.word else null
                row.entries.mapNotNull { (word, entry) ->
                    if (word == excluded) return@mapNotNull null
                    val threshold = if (len == 1 || !entry.direct && len <= 3) 1.6f else 0.6f
                    if (len < han.length && exact?.containsKey(word) == true) return@mapNotNull null
                    val pinned = entry.pinned && len == han.length
                    val score = decay(entry, d)
                    if (score < threshold && !pinned) null
                    else Evidence(word, score, len, word == recent, pinned)
                }.sortedWith(compareByDescending<Evidence> { it.priority }.thenBy { it.word })
                    .forEach { out.putIfAbsent(it.word, it) }
                if (out.size >= max) break
            }
        }
        return out.values.take(max)
    }

    fun isPinned(before: String, word: String) = synchronized(map) { map[key(before)]?.get(word)?.pinned == true }

    fun pin(before: String, word: String, enabled: Boolean): Boolean {
        val k = key(before)
        if (k.isEmpty() || !valid(word)) return false
        synchronized(map) {
            val e = entry(k, word, today())
            if (map[k]?.get(word) !== e) return false
            if (!loaded) changedPins += k
            if (enabled) map[k]?.values?.forEach { it.pinned = false }
            e.pinned = enabled
            dirty = true
        }
        save()
        return true
    }

    /** Serialize and format on the serial worker. A clear invalidates already queued snapshots. */
    fun save() {
        val token = synchronized(map) {
            if (!dirty) return
            // Forgetting a public suggestion while personal predictions are off
            // must not replace the rest of the user's unopened history with an empty file.
            if (!loaded) load()
            dirty = false
            epoch
        }
        Background.run {
            val rows = synchronized(map) {
                if (token != epoch) return@run
                map.flatMap { (k, row) -> row.map { (word, e) -> Triple(k, word, e.copy()) } }
            }
            val tmp = File(file.path + ".tmp")
            try {
                tmp.bufferedWriter().use { w ->
                    for ((k, word, e) in rows) {
                        val flags = (if (e.habit) 1 else 0) + (if (e.pinned) 2 else 0) + (if (e.direct) 4 else 0)
                        w.appendLine("$k\t$word\t" + e.count + "\t" + e.day + "\t$flags")
                    }
                }
                synchronized(io) {
                    if (synchronized(map) { token == epoch }) tmp.replaceSnapshot(file)
                }
            } catch (_: java.io.IOException) {
                synchronized(map) { if (token == epoch) dirty = true }
            } finally { tmp.delete() }
        }
    }

    fun forget(word: String): Boolean {
        if (!valid(word)) return false
        val changed = synchronized(map) {
            var removed = !loaded && forgotten.add(word)
            for (row in map.values) if (row.remove(word) != null) {
                size--
                removed = true
            }
            map.values.removeAll { it.isEmpty() }
            if (session.values.removeAll { it.word == word || it.rejected == word }) removed = true
            if (removed) dirty = true
            removed
        }
        if (changed) save()
        return changed
    }

    fun clear() {
        synchronized(io) {
            synchronized(map) {
                map.clear(); session.clear(); size = 0; dirty = false
                forgotten.clear(); changedPins.clear()
                epoch++; loaded = true; loading = false
            }
            file.delete()
            File(file.path + ".tmp").delete()
        }
        onClear?.invoke()
    }

    private fun decay(e: Entry, d: Int): Float {
        if (d <= e.day) return e.count
        return e.count * 0.5.pow((d - e.day) / if (e.habit) 90.0 else 7.0).toFloat()
    }

    companion object {
        const val MAX_CTX = 8
        private const val FILE = "zh_next.tsv"
        private const val MAX_PAIRS = 6000
        private const val MAX_ROW = 48
        fun key(s: String) = s.takeLast(MAX_CTX).takeLastWhile(::isHan)
        fun valid(s: String) = s.length in 1..6 && s.all(::isHan)
        private fun isHan(c: Char) = Character.UnicodeScript.of(c.code) == Character.UnicodeScript.HAN
        @Volatile private var live: ZhMemory? = null
        fun clearAll(context: Context) {
            PersonalLanguageModel.clearAll(context)
            com.kk.shurufa.voice.VoiceMemory.clearAll(context)
            live?.clear()
            File(context.filesDir, FILE).delete()
            File(context.filesDir, "$FILE.tmp").delete()
        }
    }
}
