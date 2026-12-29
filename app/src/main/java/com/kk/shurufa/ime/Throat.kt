package com.kk.shurufa.ime

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * 小K's throat. Nothing is recorded and nothing is played back: a soft pulse with breath in it goes
 * through a mouth the size of a small child's, and the mouth glides from each sound to the next the
 * way a real one does, never jumping. The same throat hums, whispers and giggles.
 *
 * It is told what to do in [Sound]s, one for a syllable. Made when it is needed, on the phone; a
 * line of a few seconds takes some milliseconds.
 */
internal class Throat(private val body: Body) {

    /** Whose throat: [size] 1 is a child of six, more is a smaller one. [lax] a soft voice, 0 a clear
     * one. [breath] the air in it. [edge] how much of the upper half comes through. */
    class Body(val size: Float, val lax: Float, val breath: Float, val edge: Float = 1f)

    /** How a syllable begins. */
    enum class On { NONE, M, N, B, P, D, T, G, K, L, W, Y, H, J, CH, SH, S }

    /** Where the tongue and the lips are: the first four resonances of a child of six, in Hz. */
    enum class Mouth(val f1: Float, val f2: Float, val f3: Float, val f4: Float, val gain: Float) {
        A(1010f, 1640f, 3250f, 4500f, .80f),
        O(670f, 1180f, 3150f, 4350f, .98f),
        E(690f, 2420f, 3420f, 4600f, .98f),
        U(490f, 1230f, 3000f, 4300f, 1.12f),
        I(460f, 2950f, 3650f, 4750f, 1.08f),
        V(460f, 2450f, 3150f, 4500f, 1.08f),
        /** The lazy one in the middle. */
        X(640f, 1720f, 3200f, 4450f, 1f),
        /** Lips closed: a hum. */
        M(330f, 1150f, 2900f, 4300f, 1.05f),
    }

    /**
     * One syllable, from [at] for [ms]. [pitch]: Hz at even steps from its start to its end. [to]:
     * the mouth it glides on to, if any. [soft]: through a small y, as in nya or pyo. [loud] 1 is
     * ordinary. [air] 0–1: how much of it is breath rather than voice. [tie]: the voice runs on into
     * the next one. [wave]: how far the pitch swings when it is held, in semitones. [sip]: a breath
     * taken before it, so loud.
     */
    class Sound(
        val at: Double, val ms: Double, val on: On, val mouth: Mouth, val to: Mouth?, val pitch: FloatArray,
        val soft: Boolean = false, val loud: Float = 1f, val air: Float = 0f, val tie: Boolean = true, val wave: Float = 0f, val sip: Float = 0f,
    )

    /** What the mouth does before the vowel. Times in ms, resonances at size 1. */
    private class Way(
        val f1: Float, val f2: Float, val f3: Float,
        /** Closed for so long, with so much voice in it, through the nose or not. */
        val shut: Float, val hum: Float, val nose: Float = 0f,
        /** The puff when it opens, and the breath before the voice is back. */
        val puff: Hiss? = null, val force: Float = 0f, val puffMs: Float = 0f, val airMs: Float = 0f, val airy: Float = 0f,
    )

    /** The colours of noise: two bands each. [LIPS], [TIP] and [BACK] pop; the others last. */
    private enum class Hiss(val hz: Float, val wide: Float, val hz2: Float, val wide2: Float, val lasts: Boolean) {
        LIPS(1300f, 1500f, 2600f, 2600f, false), TIP(4300f, 1800f, 6200f, 2600f, false), BACK(0f, 700f, 4300f, 2200f, false),
        SHH(3900f, 1100f, 5700f, 2200f, true), SSS(6900f, 1900f, 8600f, 2600f, true),
        /** Air going in, before it has much to say. */
        SIP(1900f, 1500f, 3900f, 2600f, true),
    }

    private fun way(on: On, m: Mouth): Way {
        val back = if (m.f2 > 2000f) 2850f else 1650f
        return when (on) {
            On.NONE -> Way(m.f1, m.f2, m.f3, 0f, 1f)
            On.M -> Way(330f, 1120f, 2850f, 40f, .62f, 1f)
            On.N -> Way(340f, 2050f, 3250f, 36f, .60f, 1f)
            On.L -> Way(470f, 1750f, 3500f, 28f, .62f)
            On.W -> Way(440f, 880f, 2850f, 30f, .74f)
            On.Y -> Way(400f, 2900f, 3550f, 30f, .74f)
            On.B -> Way(330f, 1050f, 2800f, 26f, .16f, 0f, Hiss.LIPS, .10f, 4f)
            On.P -> Way(360f, 1100f, 2850f, 26f, .02f, 0f, Hiss.LIPS, .14f, 6f, 20f, .40f)
            On.D -> Way(350f, 2100f, 3300f, 24f, .16f, 0f, Hiss.TIP, .09f, 5f)
            On.T -> Way(380f, 2100f, 3300f, 24f, .02f, 0f, Hiss.TIP, .13f, 8f, 20f, .36f)
            On.G -> Way(350f, back, 3000f, 26f, .14f, 0f, Hiss.BACK, .10f, 7f)
            On.K -> Way(380f, back, 3000f, 26f, .02f, 0f, Hiss.BACK, .13f, 10f, 22f, .36f)
            On.H -> Way(m.f1, m.f2, m.f3, 26f, .10f, airMs = 24f, airy = .42f)
            On.J -> Way(360f, 2500f, 3350f, 22f, .10f, 0f, Hiss.SHH, .10f, 18f)
            On.CH -> Way(380f, 2450f, 3350f, 22f, 0f, 0f, Hiss.SHH, .13f, 28f, 8f, .3f)
            On.SH -> Way(400f, 2400f, 3300f, 40f, .04f, 0f, Hiss.SHH, .12f, 40f)
            On.S -> Way(400f, 2050f, 3300f, 38f, .04f, 0f, Hiss.SSS, .09f, 38f)
        }
    }

    /** From [at] on the mouth wants to be here, and gets there in about [slow] ms. */
    private class Aim(val at: Float, val slow: Float, vararg val v: Float)
    private class Puff(val at: Float, val ms: Float, val kind: Hiss, val force: Float)

    /** The whole line as samples at [RATE], [totalMs] long, not yet levelled. */
    fun say(sounds: List<Sound>, totalMs: Double, seed: Int): FloatArray {
        val ticks = (totalMs * TICKS).toInt() + 1
        val out = FloatArray(ticks * STEP)
        if (sounds.isEmpty()) return out
        val aims = ArrayList<Aim>()
        val puffs = ArrayList<Puff>()
        score(sounds, aims, puffs)
        voice(out, aims, puffs.sortedBy { it.at }, tune(sounds, ticks), seed)
        return room(out)
    }

    // ---- what to do when ----

    private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

    private fun score(sounds: List<Sound>, aims: ArrayList<Aim>, puffs: ArrayList<Puff>) {
        val z = body.size
        fun aim(at: Float, slow: Float, f1: Float, f2: Float, f3: Float, f4: Float, voice: Float, air: Float, nose: Float = 0f) {
            aims += Aim(at, slow, f1 * z, f2 * z, f3 * z, f4 * z, voice, air, nose)
        }
        for ((k, s) in sounds.withIndex()) {
            val m = s.mouth; val last = s.to ?: m
            val w = way(s.on, m)
            val before = sounds.getOrNull(k - 1)
            val joined = before != null && before.tie && s.at - (before.at + before.ms) < 25
            val quick = (s.ms / 100.0).coerceIn(.62, 1.15).toFloat()
            val voiced = 1f - s.air
            val full = s.loud * m.gain
            val airy = .10f * full + s.air * .5f * s.loud
            // it closes for the consonant a little before the beat, so that the vowel lands on it
            val shut = w.shut * quick
            val close = max(0f, s.at.toFloat() - shut * .45f)
            var t = close + shut
            if (s.sip > 0) puffs += Puff(close - 150f, 105f, Hiss.SIP, s.sip)
            if (shut > 0) aim(close, if (w.hum > .5f) 7f else 4.5f, w.f1, w.f2, w.f3, m.f4, w.hum * s.loud * voiced * (if (joined) 1f else .8f),
                (if (s.on == On.H) w.airy * .8f else .05f) * s.loud, w.nose)
            if (w.puff != null) puffs += when {
                s.air > .9f && w.puff.lasts -> Puff(close + 3f, s.ms.toFloat() * .85f, w.puff, w.force * s.loud * 1.6f)
                else -> Puff(if (s.on == On.SH || s.on == On.S) close + 3f else t - 1f, w.puffMs * quick, w.puff, w.force * s.loud)
            }
            if (w.airMs > 0) {
                aim(t, 6f, mix(w.f1, m.f1, .6f), mix(w.f2, m.f2, .6f), mix(w.f3, m.f3, .6f), m.f4, .10f * s.loud * voiced, w.airy * s.loud)
                t += w.airMs * quick
            }
            if (s.soft) {
                aim(t, 6f, 430f, 2800f, 3500f, m.f4, .82f * s.loud * voiced, airy)
                t += 22f * quick
            }
            val end = (s.at + s.ms).toFloat()
            aim(t, 9f, m.f1, m.f2, m.f3, m.f4, full * voiced, airy, if (m == Mouth.M) 1f else 0f)
            if (s.to != null) aim(t + (end - t) * .46f, 13f, mix(m.f1, last.f1, .74f), mix(m.f2, last.f2, .74f), mix(m.f3, last.f3, .74f), last.f4, full * .92f * voiced, airy)
            val next = sounds.getOrNull(k + 1)
            if (!s.tie || next == null || next.at - end >= 25) {
                // it lets go: the mouth goes slack and a little breath is left over
                aim(max(t + 12f, end - 26f), 16f, mix(m.f1, Mouth.X.f1, .35f), mix(last.f2, Mouth.X.f2, .2f), last.f3, m.f4, full * .34f * voiced, .12f * s.loud)
                aim(end, 15f, m.f1 * .9f, last.f2, last.f3, m.f4, 0f, 0f)
            }
        }
    }

    /** Hz at every tick: along each syllable's own bend, and sliding from one to the next. */
    private fun tune(sounds: List<Sound>, ticks: Int): FloatArray {
        val soft = 1f - exp(-1f / (TICKS * 9f))
        var k = 0
        var a = ln(sounds[0].pitch[0]); var b = a
        return FloatArray(ticks) { i ->
            val ms = i / TICKS.toDouble()
            while (k + 1 < sounds.size && ms >= sounds[k + 1].at - 8) k++
            val s = sounds[k]
            val x = (((ms - s.at) / s.ms).coerceIn(0.0, 1.0) * (s.pitch.size - 1)).toFloat()
            val j = min(s.pitch.size - 2, x.toInt()).coerceAtLeast(0)
            var hz = ln(if (s.pitch.size == 1) s.pitch[0] else mix(s.pitch[j], s.pitch[j + 1], x - j))
            // a note that is held begins to sway
            if (s.wave > 0) hz += (s.wave * SEMITONE * ((ms - s.at - 90) / 160).coerceIn(0.0, 1.0) * sin(2 * PI * 5.6 * (ms - s.at) / 1000)).toFloat()
            a += (hz - a) * soft; b += (a - b) * soft
            exp(b)
        }
    }

    // ---- the sound itself ----

    /** Resonators in a row, after Klatt: 0–7 the mouth, [NOSE] the nose. */
    private class Row {
        val a = FloatArray(NOSE + 1); val b = FloatArray(NOSE + 1); val c = FloatArray(NOSE + 1)
        private val y1 = FloatArray(NOSE + 1); private val y2 = FloatArray(NOSE + 1)
        fun set(i: Int, hz: Float, wide: Float) {
            val e = exp(-PI.toFloat() * wide / RATE)
            c[i] = -e * e
            b[i] = 2 * e * cos(2 * PI.toFloat() * min(hz, RATE * .47f) / RATE)
            a[i] = 1f - b[i] - c[i]
        }
        fun run(x: Float): Float {
            var s = x
            for (j in NOSE downTo 0) {
                val y = a[j] * s + b[j] * y1[j] + c[j] * y2[j]
                y2[j] = y1[j]; y1[j] = y; s = y
            }
            return s
        }
        /** Resonator [i] by itself, without the bottom: a band. */
        fun band(i: Int, x: Float): Float {
            val y = a[i] * x + b[i] * y1[i] + c[i] * y2[i]
            val d = y - y2[i]
            y2[i] = y1[i]; y1[i] = y
            return d
        }
        fun rest() { y1.fill(0f); y2.fill(0f) }
    }

    private fun voice(out: FloatArray, aims: List<Aim>, puffs: List<Puff>, pitch: FloatArray, seed: Int) {
        val z = body.size
        // where the mouth is (f1–f4, voice, air, nose), following its aim twice smoothed
        val now = FloatArray(7); val mid = FloatArray(7)
        for (i in 0..6) { val v = if (i == 4 || i == 5) 0f else aims[0].v[i]; now[i] = v; mid[i] = v }
        val mouth = Row(); val hiss = Row()
        mouth.set(4, 5350f * z, 330f); mouth.set(5, 6700f * z, 460f); mouth.set(6, 8050f * z, 620f); mouth.set(7, 9500f * z, 800f)
        mouth.set(NOSE, 300f * z, 110f)
        var noise = seed or 1
        fun rnd(): Float { noise = noise xor (noise shl 13); noise = noise xor (noise ushr 17); noise = noise xor (noise shl 5); return noise * 4.6566e-10f }
        var phase = 1f; var beat = 0f; var shimmer = 1f; var drift = 0f
        var pulse = Pulse.at(pitch[0])
        var gap1 = 0f; var gap2 = 0f; var high = 0f; var white1 = 0f; var tilt = 0f
        var voice0 = 0f; var air0 = 0f; var puff0 = 0f
        val edge = 1.12f * body.edge
        var k = -1; var p = 0; var kind: Hiss? = null
        for (tick in pitch.indices) {
            val ms = tick / TICKS.toFloat()
            while (k + 1 < aims.size && aims[k + 1].at <= ms) k++
            if (k >= 0) {
                val aim = aims[k]
                for (i in 0..6) {
                    // the voice comes quickly and goes slowly; the tongue takes its time
                    val slow = when (i) { 4 -> if (aim.v[4] > now[4]) min(aim.slow, 5f) else aim.slow * .75f; 5 -> 4f; 6 -> 6f; 0 -> aim.slow * .8f; else -> aim.slow }
                    val c = 1f - exp(-1f / (TICKS * slow * .62f))
                    mid[i] += (aim.v[i] - mid[i]) * c
                    now[i] += (mid[i] - now[i]) * c
                }
            }
            // nothing about it holds quite still
            drift += (rnd() * .5f - drift) * .02f
            val nose = now[6]
            val dull = nose * 240f
            val ring = 1f - .42f * ((now[1] / z - 2200f) / 700f).coerceIn(0f, 1f)
            mouth.set(0, now[0] * (1 + drift * .02f), 95f + 60f * nose + 60f * body.lax + (620f - now[0] / z).coerceIn(0f, 300f) * .42f)
            mouth.set(1, now[1] * (1 - drift * .015f), 115f * ring + dull)
            mouth.set(2, now[2] * (1 + drift * .01f), 175f * ring + dull)
            mouth.set(3, now[3], 250f * ring + dull)
            // beside the nose's resonance a gap, which cancels it while the nose is shut
            val e = exp(-PI.toFloat() * 120f / RATE)
            val gb = 2 * e * cos(2 * PI.toFloat() * (300f + 330f * nose) * z / RATE); val gc = -e * e
            val ga = 1f / (1f - gb - gc)

            while (p < puffs.size && puffs[p].at + puffs[p].ms + 12f < ms) p++
            val puff = puffs.getOrNull(p)?.takeIf { it.at <= ms }
            val puff1 = if (puff == null) 0f else {
                if (kind != puff.kind || puff.kind == Hiss.BACK) {
                    kind = puff.kind
                    hiss.set(0, if (kind == Hiss.BACK) now[1] else puff.kind.hz, puff.kind.wide); hiss.set(1, puff.kind.hz2, puff.kind.wide2)
                }
                val x = ms - puff.at
                val rise = if (puff.kind == Hiss.SIP) puff.ms * .55f else if (puff.kind.lasts) 6f else 1f
                puff.force * min(1f, x / rise) * (if (x < puff.ms * .6f) 1f else exp(-(x - puff.ms * .6f) / (puff.ms * .28f + 1.2f)))
            }
            val hz = pitch[tick]
            val voice1 = now[4]; val air1 = now[5] * (.75f + 2.7f * body.breath)
            // a louder voice is a clearer one
            val lax = (body.lax + .35f * (1f - voice1.coerceIn(0f, 1f))).coerceIn(0f, 1f)
            val base = tick * STEP
            for (n in 0 until STEP) {
                val u = (n + 1f) / STEP
                phase += hz * (1 + beat) / RATE
                if (phase >= 1f) {
                    phase -= 1f
                    beat = rnd() * .011f + drift * .012f
                    shimmer = 1f + rnd() * .055f
                    pulse = Pulse.at(hz)
                }
                val x = phase * Pulse.SIZE; val i = x.toInt(); val f = x - i
                val soft = pulse.soft[i] + (pulse.soft[i + 1] - pulse.soft[i]) * f
                val clear = pulse.clear[i] + (pulse.clear[i + 1] - pulse.clear[i]) * f
                val white = rnd()
                high = .76f * (high + white - white1); white1 = white
                val s = (soft * lax + clear * (1 - lax)) * (voice0 + (voice1 - voice0) * u) * shimmer +
                    // breath gets through while the folds are apart
                    high * (air0 + (air1 - air0) * u) * (.32f + .68f * pulse.open[i])
                var y = mouth.run(ga * (s - gb * gap1 - gc * gap2)); gap2 = gap1; gap1 = s
                tilt += (y - tilt) * .157f
                y = y * (.62f + edge) - tilt * edge
                if (puff1 > 0f || puff0 > 0f) {
                    val w = white * (puff0 + (puff1 - puff0) * u)
                    y += hiss.band(0, w) * 4f + hiss.band(1, w) * 1.7f
                }
                out[base + n] = y
            }
            if (puff1 == 0f && puff0 > 0f) hiss.rest()
            voice0 = voice1; air0 = air1; puff0 = puff1
        }
    }

    /** A few near walls, without which a voice seems to be inside the ear, and the last touch of tone. */
    private fun room(x: FloatArray): FloatArray {
        val lines = arrayOf(FloatArray(251), FloatArray(337), FloatArray(433), FloatArray(541))
        val at = IntArray(4); val v = FloatArray(4)
        val open = Peak(1250f, .8f, 4.2f)
        var low = 0f; var before = 0f
        return FloatArray(x.size) { i ->
            var sum = 0f
            for (k in 0..3) { v[k] += (lines[k][at[k]] - v[k]) * .42f; sum += v[k] }
            for (k in 0..3) { lines[k][at[k]] = x[i] + (v[k] - sum * .5f) * .6f; if (++at[k] == lines[k].size) at[k] = 0 }
            val y = x[i] + (v[0] - v[1] + v[2] - v[3]) * .085f
            // little below the voice itself: a small chest has none, nor has a phone
            low = .905f * (low + y - before); before = y
            open.run(low)
        }
    }

    /** A gentle lift around one place. */
    private class Peak(hz: Float, q: Float, db: Float) {
        private val g = 10f.pow(db / 40); private val w = 2 * PI.toFloat() * hz / RATE; private val al = sin(w) / (2 * q)
        private val n = 1 + al / g
        private val b0 = (1 + al * g) / n; private val b1 = -2 * cos(w) / n; private val b2 = (1 - al * g) / n; private val a2 = (1 - al / g) / n
        private var x1 = 0f; private var x2 = 0f; private var y1 = 0f; private var y2 = 0f
        fun run(x: Float): Float {
            val y = b0 * x + b1 * x1 + b2 * x2 - b1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            return y
        }
    }

    /**
     * One beat of the vocal folds, a soft one and a clear one (Liljencrants and Fant's shape, by
     * Fant's single number: small is pressed, large is airy), and how far they are [open]. For each
     * pitch it is kept to the harmonics there is room for, so that nothing folds back as a whistle.
     */
    private class Pulse(val soft: FloatArray, val clear: FloatArray, val open: FloatArray) {
        companion object {
            const val SIZE = 1024
            private val sine = FloatArray(SIZE) { sin(2 * PI * it / SIZE).toFloat() }
            private val made = arrayOfNulls<Pulse>(64)
            private val softly by lazy { Shape(1.95) }
            private val clearly by lazy { Shape(.80) }

            fun at(hz: Float): Pulse {
                // steps of two: half a sixth of an octave, which nobody hears change
                val h = (RATE * .47f / hz).toInt().coerceIn(12, 62) / 2 * 2
                return made[h] ?: Pulse(softly.wave(h), clearly.wave(h), softly.open).also { made[h] = it }
            }

            private class Shape(rd: Double) {
                private val re = FloatArray(64); private val im = FloatArray(64)
                val open = FloatArray(SIZE + 1)
                init {
                    val ra = (-1 + 4.8 * rd) / 100; val rk = (22.4 + 11.8 * rd) / 100
                    val rg = rk / 4 * (.5 + 1.2 * rk) / (.11 * rd - ra * (.5 + 1.2 * rk))
                    val tp = 1 / (2 * rg); val te = tp * (1 + rk); val wg = PI / tp
                    var e = 1 / ra
                    repeat(40) { e = (1 - exp(-e * (1 - te))) / ra }
                    fun shape(grow: Double, t: Double): Double =
                        if (t < te) -exp(grow * (t - te)) * sin(wg * t) / sin(wg * te) else -(exp(-e * (t - te)) - exp(-e * (1 - te))) / (e * ra)
                    // the growth that brings the flow back to nothing by the end of the beat
                    fun left(grow: Double): Double { var s = 0.0; for (i in 0 until 256) s += shape(grow, (i + .5) / 256); return s }
                    var lo = -20.0; var hi = 60.0
                    val up = left(hi) > left(lo)
                    repeat(40) { val m = (lo + hi) / 2; if ((left(m) > 0) == up) hi = m else lo = m }
                    val raw = FloatArray(SIZE) { shape((lo + hi) / 2, it.toDouble() / SIZE).toFloat() }
                    var power = 0f
                    for (h in 1 until 64) {
                        for (i in 0 until SIZE) { re[h] += raw[i] * sine[h * i + SIZE / 4 and SIZE - 1]; im[h] += raw[i] * sine[h * i and SIZE - 1] }
                        power += re[h] * re[h] + im[h] * im[h]
                    }
                    val g = 1 / sqrt(power / 2)
                    for (h in 1 until 64) { re[h] *= g; im[h] *= g }
                    var flow = 0f
                    for (i in 0 until SIZE) { flow += raw[i]; open[i] = flow }
                    val base = open.min(); val top = open.max() - base
                    for (i in 0 until SIZE) open[i] = (open[i] - base) / top
                    open[SIZE] = open[0]
                }
                fun wave(harmonics: Int): FloatArray {
                    val w = FloatArray(SIZE + 1)
                    for (h in 1..harmonics) {
                        // the last few round off
                        val edge = ((harmonics + 1 - h) / (harmonics * .2f)).coerceAtMost(1f)
                        for (i in 0 until SIZE) w[i] += (re[h] * sine[h * i + SIZE / 4 and SIZE - 1] + im[h] * sine[h * i and SIZE - 1]) * edge
                    }
                    w[SIZE] = w[0]
                    return w
                }
            }
        }
    }

    companion object {
        const val RATE = 24000
        /** Two looks a millisecond at what it should be doing. */
        private const val TICKS = 2
        private const val STEP = RATE / 1000 / TICKS
        private const val NOSE = 8
        private const val SEMITONE = .0577623

        /** Brought to [level] (the mean of its louder parts), its peaks rounded, never clipped. */
        fun level(x: FloatArray, level: Float): ShortArray {
            val w = RATE / 50
            val parts = FloatArray(x.size / w) { k -> var s = 0f; for (i in k * w until (k + 1) * w) s += x[i] * x[i]; s / w }.sortedDescending()
            val top = parts.firstOrNull() ?: 0f
            val loud = parts.take(max(1, parts.count { it > top * .03f } * 3 / 4))
            val rms = sqrt(loud.average()).toFloat()
            val g = if (rms > 1e-6f) level / rms else 0f
            return ShortArray(x.size) { i ->
                val y = x[i] * g
                val a = abs(y)
                val r = if (a < .55f) a else .55f + .4f * tanh((a - .55f) / .4f)
                ((if (y < 0) -r else r) * 32000f).toInt().toShort()
            }
        }
    }
}
