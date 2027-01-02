package com.kk.shurufa.ime

import android.content.Context
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.ln1p
import kotlin.math.pow

/**
 * Personal character 2/3/4-grams for reranking already valid Chinese candidates.
 * The service owns the privacy gate, deferred-learning queue and pronunciation check.
 * No raw sentences, readings, editor identities or negative scores are retained.
 * Each packed key contains just the last 1..3 BMP Han characters. These fragments
 * are private data too, so the file lives outside both backup mechanisms.
 */
internal class PersonalLanguageModel(context: Context, private val today: () -> Int = {
    (System.currentTimeMillis() / 86_400_000L).toInt()
}) {
    private val app = context.applicationContext
    private val file get() = File(app.noBackupFilesDir, FILE)
    private var rows = History()
    private var epoch = 0
    private var loading = false
    private var loaded = false
    private var dirty = false
    // Exclusions applied to disk data only. A deliberate selection after
    // forgetting an old entry must start a fresh count during a cold load.
    private val forgotten = HashSet<Long>()

    init { synchronized(live) { live.add(this) } }

    /** A single accepted commit, even 哈哈哈哈哈, counts once per distinct n-gram. */
    @Synchronized fun learn(before: String, text: String, selected: Boolean, rejected: String? = null) {
        if (!eligible(text)) return
        val now = today()
        val weight = if (selected) 1f else 0.6f
        // Only a deliberate replacement supplies negative evidence. A rival that is
        // still used in the accepted sentence or has different left context survives.
        val rivals = HashMap<Long, Char>()
        if (selected && rejected != null && rejected != text && eligible(rejected)) {
            transitions(before, rejected) { key, c, _ -> if (key >= FIRST[2]) rivals[key] = c }
            transitions(before, text) { key, c, _ -> if (rivals[key] == c) rivals.remove(key) }
        }
        transitions(before, text) { key, c, _ ->
            rows.add(key, c, weight, now, confirmed = selected, rejected = rivals[key])
            dirty = true
        }
    }

    /**
     * Remove the transitions that supplied the bonus for this choice in this
     * context. Counts are shared: another sentence using precisely the same
     * short transitions can lose some support too. Never erase every instance
     * of a common character, or a whole row of unrelated continuations.
     */
    @Synchronized fun forget(word: String, before: String = ""): Boolean {
        if (!eligible(word)) return false
        var changed = false
        transitions(before, word) { key, c, packed ->
            if (!loaded && forgotten.add(packed)) changed = true
            if (rows.discard(key, c)) changed = true
        }
        if (changed) {
            dirty = true
            save()
        }
        return changed
    }

    private inline fun transitions(before: String, text: String, visit: (Long, Char, Long) -> Unit) {
        val seen = HashSet<Long>()
        var prefix = tail(before)
        for (c in text) {
            for (order in 1..3) {
                val key = prefix and MASK[order]
                if (key < FIRST[order]) break
                val packed = (key shl 16) or c.code.toLong()
                if (seen.add(packed)) visit(key, c, packed)
            }
            prefix = append(prefix, c)
        }
    }

    /**
     * Mean log bonus, in nats, over all candidate characters (including unseen
     * ones). A longer sentence cannot win merely by including more transitions.
     * Unknown text is neutral. One ambiguous character needs a reliable context.
     */
    @Synchronized fun score(before: String, text: String): Float {
        if (rows.isEmpty() || !eligible(text)) return 0f
        var prefix = tail(before)
        val single = text.length == 1
        if (single && prefix < FIRST[2]) return 0f
        val now = today()
        var sum = 0f
        for (c in text) {
            sum += bonus(prefix, c, single, now)
            prefix = append(prefix, c)
        }
        return (sum / text.length).coerceIn(0f, 3f)
    }

    private fun bonus(prefix: Long, c: Char, single: Boolean, now: Int): Float {
        var discount = 1f
        for (order in 3 downTo if (single) 2 else 1) {
            if (prefix < FIRST[order]) continue
            val row = rows[prefix and MASK[order]] ?: continue
            var total = 0f
            var hits = 0f
            for (item in row) {
                val mass = item.mass(now)
                total += mass
                if (item.char == c) hits = mass
            }
            // A single selection, or even two unselected defaults, cannot move
            // a candidate. Shorter histories have lower maximum influence.
            if (hits >= if (single) 2.5f else 1.5f) {
                val probability = hits / (total + 6f)
                return discount * ln1p(GAIN[order] * probability)
            }
            // Back off reluctantly when this longer history predicts a
            // different character. Never count the same evidence three times.
            if (total >= 1.5f) discount *= 3f / (3f + total)
        }
        return 0f
    }

    private data class Count(val char: Char, val weight: Float, val day: Int) {
        fun mass(now: Int): Float {
            val age = now.toLong() - day
            if (age <= 0) return weight
            if (age > MAX_DAYS) return 0f
            return weight * (if (weight < 1.5f) RECENT else HABIT)[age.toInt()]
        }
    }

    /** Immutable rows allow a shallow snapshot on the worker. Updating one
     * row costs at most four comparisons, independent of vocabulary size. */
    private class History : LinkedHashMap<Long, List<Count>>() {
        fun discard(key: Long, c: Char): Boolean {
            val row = get(key) ?: return false
            if (row.none { it.char == c }) return false
            if (row.size == 1) remove(key) else put(key, row.filterNot { it.char == c })
            return true
        }

        fun add(key: Long, c: Char, weight: Float, now: Int, confirmed: Boolean = false, rejected: Char? = null) {
            val row = remove(key).orEmpty().toMutableList()
            val old = row.indexOfFirst { it.char == c }
            val prior = if (old < 0) 0f else row.removeAt(old).mass(now)
            // A repeated explicit correction should eventually beat even a saturated habit.
            // Keep the first slip harmless. Never erode a rival on space, load or merge.
            if (confirmed && prior >= 0.9f && key >= FIRST[2]) {
                for (i in row.indices) {
                    val rival = row[i]
                    val mass = rival.mass(now)
                    if (rival.char == rejected) {
                        row[i] = Count(rival.char, mass * .55f, now)
                    } else if (rejected == null && mass > 5f) {
                        row[i] = Count(rival.char, maxOf(5f, mass * .86f), now)
                    }
                }
            }
            row.add(Count(c, (prior + weight).coerceAtMost(MAX_WEIGHT), now))
            if (row.size > WIDTH) row.removeAt(row.indices.minBy { row[it].mass(now) })
            if (size >= MAX_ROWS) {
                // Sample the oldest eight histories, not the entire model.
                val victim = entries.asSequence().take(8).minBy { e -> e.value.maxOf { it.mass(now) } }
                remove(victim.key)
            }
            put(key, row)
        }
    }

    @Synchronized fun load() {
        if (loaded || loading) return
        loading = true
        val token = epoch
        Background.run {
            val now = today()
            val disk = try {
                read(file, now)
            } catch (_: IOException) {
                // Leave an unreadable file alone. The next save can retry.
                synchronized(this) { if (epoch == token) loading = false }
                return@run
            }
            synchronized(this) {
                if (token != epoch) return@run
                for (pair in forgotten) disk.discard(pair ushr 16, pair.toInt().toChar())
                forgotten.clear()
                // A user may already have typed while the worker read the file.
                for ((key, row) in rows) for (item in row) disk.add(key, item.char, item.mass(now), now)
                rows = disk
                loading = false
                loaded = true
            }
        }
    }

    @Synchronized fun save() {
        if (!dirty) return
        load() // On the same serial worker, before a snapshot can replace the old file.
        val token = epoch
        dirty = false
        Background.run {
            val snapshot = synchronized(this) {
                if (token != epoch) return@run
                if (!loaded) { dirty = true; return@run }
                LinkedHashMap(rows)
            }
            val target = file
            val tmp = File(target.path + ".tmp")
            try {
                DataOutputStream(tmp.outputStream().buffered()).use { out ->
                    out.writeInt(MAGIC)
                    out.writeInt(snapshot.size)
                    for ((key, row) in snapshot) {
                        out.writeLong(key)
                        out.writeByte(row.size)
                        for (item in row) {
                            out.writeChar(item.char.code)
                            out.writeFloat(item.weight)
                            out.writeInt(item.day)
                        }
                    }
                }
                synchronized(this) { if (token == epoch) tmp.replaceSnapshot(target) }
            } catch (_: IOException) {
                synchronized(this) { if (token == epoch) dirty = true }
            } finally { tmp.delete() }
        }
    }

    @Synchronized fun clear() {
        invalidate()
        deleteFiles(app)
    }

    @Synchronized private fun invalidate() {
        epoch++
        loading = false
        loaded = true
        dirty = false
        rows.clear()
        forgotten.clear()
    }

    companion object {
        private const val FILE = "kk_personal_lm.bin"
        private const val MAGIC = 0x4B4C4D01 // KLM format version 1
        private const val WIDTH = 4
        private const val MAX_ROWS = 4096
        private const val MAX_WEIGHT = 24f
        private const val MAX_DAYS = 365
        internal const val MAX_BYTES = 8 + MAX_ROWS * (9 + WIDTH * 10)
        private val RECENT = FloatArray(MAX_DAYS + 1) { 0.5.pow(it / 7.0).toFloat() }
        private val HABIT = FloatArray(MAX_DAYS + 1) { 0.5.pow(it / 45.0).toFloat() }
        private val FIRST = longArrayOf(0L, 1L, 1L shl 16, 1L shl 32)
        private val MASK = longArrayOf(0L, 0xffffL, 0xffffffffL, 0xffffffffffffL)
        private val GAIN = floatArrayOf(0f, 4f, 11f, 21f)
        private val live = Collections.newSetFromMap(WeakHashMap<PersonalLanguageModel, Boolean>())

        private fun han(c: Char) = Character.UnicodeScript.of(c.code) == Character.UnicodeScript.HAN
        private fun eligible(text: String) = text.length in 1..48 && text.all(::han)
        private fun append(prefix: Long, c: Char) = ((prefix shl 16) or c.code.toLong()) and MASK[3]
        private fun tail(before: String): Long {
            var value = 0L
            for (i in maxOf(0, before.length - 3) until before.length) {
                val c = before[i]
                value = if (han(c)) append(value, c) else 0L
            }
            return value
        }

        private fun deleteFiles(context: Context) {
            File(context.noBackupFilesDir, FILE).delete()
            File(context.noBackupFilesDir, "$FILE.tmp").delete()
        }

        fun clearAll(context: Context) {
            synchronized(live) { live.toList() }.forEach { it.invalidate() }
            deleteFiles(context.applicationContext)
        }

        private fun read(file: File, now: Int): History {
            if (!file.isFile || file.length() !in 8L..MAX_BYTES.toLong()) return History()
            val data = History()
            try {
                DataInputStream(file.inputStream().buffered()).use { input ->
                    if (input.readInt() != MAGIC) return History()
                    val size = input.readInt()
                    if (size !in 0..MAX_ROWS) return History()
                    repeat(size) {
                        val key = input.readLong()
                        val width = input.readUnsignedByte()
                        if (key !in 1L..MASK[3] || width !in 1..WIDTH || key in data) return History()
                        val row = ArrayList<Count>(width)
                        repeat(width) {
                            val c = input.readChar()
                            val weight = input.readFloat()
                            val day = input.readInt()
                            if (!han(c) || !weight.isFinite() || weight <= 0f || weight > MAX_WEIGHT ||
                                day < 0 || row.any { it.char == c }) return History()
                            val item = Count(c, weight, minOf(day, now))
                            if (item.mass(now) >= 0.05f) row += item
                        }
                        if (row.isNotEmpty()) data[key] = row
                    }
                    if (input.read() != -1) return History()
                }
            } catch (_: EOFException) { return History() }
            return data
        }
    }
}
