package com.kk.shurufa.keyboard

import android.content.SharedPreferences
import android.graphics.RectF
import com.kk.shurufa.ime.Background
import java.util.Locale

/**
 * 落点自适应: where this person actually touches each letter key, relative to its center. Thumbs
 * land toward the hand they come from, and differently on each key; a tap near the edge between
 * two keys of a row is read against where taps on each of them really land, so the line between
 * neighbours moves to where this person's taps divide.
 *
 * Only taps that stood are learned: a tap followed at once by backspace was a mistake and is
 * dropped. Offsets are learned as running means (fast at first, then slowly), count for little
 * until a key has some taps, and never move a key's center more than [MAX_SHIFT] of its size.
 */
class TouchModel(private val store: SharedPreferences) {
    private class Stat(var dx: Float = 0f, var dy: Float = 0f, var n: Int = 0)

    private val stats = HashMap<String, Stat>()
    private var pending: Triple<String, Float, Float>? = null
    private var pendingAt = 0L
    private var phaseX = 0.0
    private var phaseY = 0.0
    private var pitchGap = 0f
    private var unsaved = 0
    private var widthGroup = 0
    private var middle = 0f
    private val leftKeys = HashMap<String, String>()
    private val rightKeys = HashMap<String, String>()
    private var leftGroup = ""
    private var rightGroup = ""

    /** An offset on a narrow portrait keyboard need not fit a wide landscape one.
     * Coarse width classes prevent resize gestures from creating unbounded history. */
    internal fun board(width: Int, density: Float) {
        val group = (width / density.coerceAtLeast(.5f) / 80f).toInt().coerceIn(1, 12)
        if (group != widthGroup) {
            leftKeys.clear(); rightKeys.clear()
            leftGroup = "$group:L"; rightGroup = "$group:R"
        }
        pitchGap = density * 5f
        widthGroup = group
        middle = width / 2f
    }

    private fun bucket(label: String, r: RectF): String {
        if (widthGroup == 0) return label
        return if (r.centerX() < middle) leftKeys.getOrPut(label) { "${widthGroup}L:$label" }
        else rightKeys.getOrPut(label) { "${widthGroup}R:$label" }
    }
    private fun group(r: RectF) = if (r.centerX() < middle) leftGroup else rightGroup

    /** 清除 in the settings removes the stored model; forget it here too. */
    private val cleared = SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
        if (key == KEY && sp.getString(KEY, null) == null) { stats.clear(); pending = null; unsaved = 0 }
    }

    init {
        store.registerOnSharedPreferenceChangeListener(cleared)
        store.getString(KEY, null)?.split(';')?.forEach { item ->
            val p = item.split(',')
            if (p.size == 4) runCatching { stats[p[0]] = Stat(p[1].toFloat(), p[2].toFloat(), p[3].toInt()) }
            // written by older versions under a locale with a decimal comma: a,0,1234,-0,0567,40
            else if (p.size == 6) runCatching { stats[p[0]] = Stat("${p[1]}.${p[2]}".toFloat(), "${p[3]}.${p[4]}".toFloat(), p[5].toInt()) }
        }
    }

    /** The center taps on [label] land on, in [r]'s own size: its center moved by what was learned. */
    fun center(label: String, r: RectF, out: FloatArray) {
        val s = stats[bucket(label, r)] ?: stats[label]
        val common = if (widthGroup > 0 && (s?.n ?: 0) < FULL_TRUST) stats[group(r)] else null
        val trust = if (s == null) 0f else (s.n / FULL_TRUST.toFloat()).coerceAtMost(1f)
        val share = if (common == null) 0f else (1f - trust) * (common.n / 160f).coerceAtMost(.45f)
        out[0] = r.centerX() + ((s?.dx ?: 0f) * trust + (common?.dx ?: 0f) * share) * r.width()
        out[1] = r.centerY() + ((s?.dy ?: 0f) * trust + (common?.dy ?: 0f) * share) * r.height()
    }

    /** A tap on [label] at ([x], [y]) in [r]; learned once the next key shows it was meant. */
    fun tapped(label: String, r: RectF, x: Float, y: Float, now: Long) {
        commitPending()
        val dx = ((x - r.centerX()) / r.width()).coerceIn(-MAX_SHIFT, MAX_SHIFT)
        val dy = ((y - r.centerY()) / r.height()).coerceIn(-MAX_SHIFT, MAX_SHIFT)
        // One period is a key pitch. Landing just over the edge of the
        // next key should still push the hand estimate in the same direction.
        phaseX = 2 * Math.PI * (x - r.centerX()) / (r.width() + pitchGap).coerceAtLeast(1f)
        phaseY = 2 * Math.PI * (y - r.centerY()) / (r.height() + pitchGap * 1.6f).coerceAtLeast(1f)
        pending = Triple(bucket(label, r), dx, dy); pendingAt = now
    }

    /** Backspace right after a tap: that tap was a mistake, not a sample. */
    fun undone(now: Long) { if (now - pendingAt < UNDO_MS) pending = null else commitPending() }

    private fun commitPending() {
        val (label, dx, dy) = pending ?: return
        pending = null
        fun sample(id: String, floor: Float) {
            val s = stats.getOrPut(id) { Stat() }
            s.n = (s.n + 1).coerceAtMost(1_000_000)
            val a = maxOf(1f / s.n, floor)
            s.dx += (dx - s.dx) * a; s.dy += (dy - s.dy) * a
        }
        sample(label, .03f)
        val split = label.indexOf(':')
        if (split > 1) {
            val group = label.take(split - 1) + ":" + label[split - 1]
            sample(group, .005f)
            fun period(id: String, phase: Double) {
                val v = stats.getOrPut(id) { Stat() }
                v.dx = v.dx * .9995f + kotlin.math.cos(phase).toFloat()
                v.dy = v.dy * .9995f + kotlin.math.sin(phase).toFloat()
                v.n = (v.n + 1).coerceAtMost(2000)
            }
            period("x$group", phaseX)
            period("y$group", phaseY)
        }
        if (++unsaved >= 40) save()
    }

    /** Negative log relative likelihood in tenths, capped by a key slip.
     * These costs inform alternative spellings only. Never change the key. */
    internal fun cost(own: RectF, other: RectF, x: Float, y: Float): Int {
        fun offset(key: String): Double {
            val v = stats[key] ?: return 0.0
            return (kotlin.math.atan2(v.dy.toDouble(), maxOf(0f, v.dx) + 40.0) /
                (2*Math.PI)).coerceIn(-.35, .35)
        }
        val id = group(own)
        val px = (own.width() + pitchGap).coerceAtLeast(1f)
        val py = (own.height() + pitchGap * 1.6f).coerceAtLeast(1f)
        val dx = offset("x$id"); val dy = offset("y$id")
        fun energy(r: RectF): Double {
            val u = (x - r.centerX()) / px - dx
            val v = (y - r.centerY()) / py - dy
            return (u*u + v*v) / (2 * .26 * .26)
        }
        val evidence = kotlin.math.exp(energy(own) - energy(other)) + kotlin.math.exp(-4.6)
        return Math.round(-10 * kotlin.math.ln(evidence)).toInt().coerceIn(0, 46)
    }

    fun save() {
        if (unsaved == 0) return
        unsaved = 0
        // Locale.ROOT: in Russian or German "%.4f" writes 0,1234, and the comma splits the record apart
        val text = stats.entries.joinToString(";") { (k, s) -> "$k,${"%.4f".format(Locale.ROOT, s.dx)},${"%.4f".format(Locale.ROOT, s.dy)},${s.n}" }
        Background.run { store.edit().putString(KEY, text).apply() }
    }

    companion object {
        const val KEY = "seen_touch_model"
        /** How far a learned center may sit from the key's own, as a share of its size. */
        const val MAX_SHIFT = 0.35f
        /** Taps a key needs before its offset counts in full. */
        const val FULL_TRUST = 40
        private const val UNDO_MS = 1500L
    }
}
