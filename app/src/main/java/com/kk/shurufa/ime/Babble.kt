package com.kk.shurufa.ime

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/** 小K's offline voice. Characters choose phonetic grains. A shared intonation contour,
 * syllable joins and punctuation give each short phrase its own timing. */
object Babble {
    /** One syllable to say: [key] in the bank, from character [at] of the text. */
    class Unit(val at: Int, var key: String, val tone: Int, val weak: Boolean, val stress: Boolean) {
        /** Its place in its phrase ([pos] of [of]) and the mark that ends the phrase. */
        var pos = 0; var of = 1; var end: Char? = null
    }

    /** How the voice sounds: its pitch, the typical pace in units a second, and the level. */
    class Voice(val hz: Float = DEFAULT_HZ.toFloat(), val perSecond: Float = DEFAULT_SPEED.toFloat())

    /** A unit placed in time: [startMs] from the start, [rate] its playback speed at each eighth of it. */
    class Placed(val unit: Unit, val startMs: Double, val curve: FloatArray, val gain: Float, val durationMs: Double)

    /** What is said for a text: when each character shows ([revealMs]), the units, and how long it all lasts. */
    class Plan(val text: String, val revealMs: LongArray, val units: List<Placed>, val totalMs: Long)

    /** The bubble's typing step (ms): a character of Chinese, kana or Hangul takes one. */
    const val STEP_MS = 78L
    const val DEFAULT_HZ = 510
    const val DEFAULT_SPEED = 10
    /** A letter of an alphabet takes this many steps: three or four of them make one syllable. */
    private const val LETTER_STEP = 0.25
    /** Seconds behind the text past which the voice drops weak characters (twice this: any but a phrase's last two). */
    const val MAX_LAG = .19

    /** Adjacent marks share a single pause. */
    private val VOICE_GAP = mapOf(
        ',' to .14, '，' to .14, '、' to .14, ';' to .2, '；' to .2, ':' to .2, '：' to .2,
        '.' to .26, '。' to .26, '!' to .27, '！' to .27, '?' to .3, '？' to .3, '…' to .3, '~' to .1, '～' to .1,
    )
    /** Steps the bubble waits on each pause mark, so the text breathes where the voice does. */
    private val TEXT_PAUSE = mapOf(
        ',' to 2.45, '，' to 2.45, '、' to 2.45, ';' to 3.65, '；' to 3.65, ':' to 3.65, '：' to 3.65,
        '.' to 3.65, '。' to 3.65, '!' to 3.65, '！' to 3.65, '?' to 3.65, '？' to 3.65, '…' to 4.0, '~' to 3.0, '～' to 3.0,
    )
    /** Each tone as semitones over the unit (start, …, end), scaled by [TONE_AMOUNT]; 5 is the neutral tone. */
    private val TONES = mapOf(
        1 to floatArrayOf(.8f, .8f), 2 to floatArrayOf(-.6f, 1.6f), 3 to floatArrayOf(-1f, -1.8f, -.6f),
        4 to floatArrayOf(1.6f, -1.2f), 5 to floatArrayOf(-.8f, -.8f),
    )
    private const val TONE_AMOUNT = .34f
    private const val GAIN = .5f
    /** Little words said in passing: the first to go when the voice is behind. */
    private const val WEAK = "的了吗呢吧啊着过地得么呀哦嘛啦哈呗"
    private val DIGITS = listOf("ling" to 2, "yi" to 1, "er" to 4, "san" to 1, "si" to 4, "wu" to 3, "liu" to 4, "qi" to 1, "ba" to 1, "jiu" to 3)

    fun isMark(ch: Char) = ch in VOICE_GAP

    private fun isLetter(ch: Char) = ch in 'a'..'z' || ch in 'A'..'Z' || ch in 'а'..'я' || ch in 'А'..'Я' || ch == 'ё' || ch == 'Ё'

    /** How many typing steps character [ch] takes. */
    fun steps(ch: Char): Double = TEXT_PAUSE[ch] ?: if (isLetter(ch) || ch == ' ' || ch == '\'') LETTER_STEP else 1.0

    /**
     * The syllables [text] is said as. A Chinese character by its first reading ([reading]: the
     * toneless syllable and tone 1–5), a digit as in Chinese, a word in Latin or Cyrillic letters
     * one syllable per vowel group, near the Mandarin syllable it sounds like. Anything else (emoji,
     * marks) is silent. Units of one phrase (up to a pause mark) know where in it they are.
     */
    fun units(text: String, reading: (Char) -> Pair<String, Int>?): List<Unit> {
        val out = ArrayList<Unit>()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                isLetter(ch) -> {
                    var j = i
                    while (j < text.length && isLetter(text[j])) j++
                    word(text.substring(i, j)).forEachIndexed { k, (start, key) -> out += Unit(i + start, key, 0, weak = k > 0, stress = k == 0) }
                    i = j; continue
                }
                ch in '0'..'9' -> DIGITS[ch - '0'].let { (k, t) -> out += Unit(i, k, t, weak = false, stress = false) }
                else -> reading(ch)?.let { (k, t) -> out += Unit(i, k, t, weak = ch in WEAK, stress = false) }
            }
            i++
        }
        // phrases: the units up to each pause mark, each knowing its place and the mark that ends it
        val marks = text.indices.filter { isMark(text[it]) }
        var m = 0
        val phrases = LinkedHashMap<Int, MutableList<Unit>>()
        for (u in out) {
            while (m < marks.size && marks[m] < u.at) m++
            phrases.getOrPut(m) { ArrayList() } += u
        }
        for ((mi, group) in phrases) {
            val boundary = marks.getOrNull(mi)
            val end = boundary?.let { start ->
                // “嗯……？” and “真的！？” are still questions.
                var mark = text[start]
                var j = start + 1
                while (j < text.length && isMark(text[j])) {
                    if (text[j] == '？' || text[j] == '?') mark = text[j]
                    j++
                }
                mark
            }
            group.forEachIndexed { k, u -> u.pos = k; u.of = group.size; u.end = end }
        }
        return out
    }

    /** Cyrillic letters as Latin ones, to be said the same way. */
    private val CYRILLIC = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "yo", 'ж' to "zh", 'з' to "z", 'и' to "i",
        'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t",
        'у' to "u", 'ф' to "f", 'х' to "h", 'ц' to "c", 'ч' to "ch", 'ш' to "sh", 'щ' to "sh", 'ъ' to "", 'ы' to "i", 'ь' to "",
        'э' to "e", 'ю' to "yu", 'я' to "ya",
    )
    private const val VOWELS = "aeiouy"

    /**
     * A word in letters as syllables, each with the offset of its first letter: a run of consonants
     * and the vowels after it, the consonants at the end going with the last. "hello" → he lo,
     * "привет" → pi ve.
     */
    internal fun word(w: String): List<Pair<Int, String>> {
        // letters to Latin, remembering where each came from
        val latin = StringBuilder(); val from = ArrayList<Int>()
        for ((i, c) in w.lowercase().withIndex()) { val s = CYRILLIC[c] ?: c.toString(); for (x in s) { latin.append(x); from += i } }
        val s = latin.toString()
        val out = ArrayList<Pair<Int, String>>()
        var i = 0
        while (i < s.length) {
            val start = i
            while (i < s.length && s[i] !in VOWELS) i++
            val onset = s.substring(start, i)
            val v0 = i
            while (i < s.length && s[i] in VOWELS) i++
            if (v0 == i) { // consonants with no vowel after them: they go with the syllable before
                if (out.isEmpty()) out += from.getOrElse(start) { 0 } to if (onset == "k") "kai" else pinyin(onset, "e", "")
                break
            }
            val vowels = s.substring(v0, i)
            // the consonant run before the next vowel: n/ng stay as a nasal coda, the rest begins the next syllable
            var coda = ""
            if (i < s.length && s[i] == 'n') {
                val ng = s.startsWith("ng", i)
                val afterCoda = i + (if (ng) 2 else 1)
                if (afterCoda >= s.length || s[afterCoda] !in VOWELS) { coda = if (ng) "ng" else "n"; i = afterCoda }
            }
            out += from[start] to pinyin(onset, vowels, coda)
        }
        return out
    }

    /** The Mandarin syllable nearest to [onset] [vowels] [coda] as written in a Latin alphabet. */
    private fun pinyin(onset: String, vowels: String, coda: String): String {
        val c = onset.takeLast(2).let { two -> if (two in setOf("ch", "sh", "zh", "th", "ph")) two else onset.takeLast(1) }
        val ini = when (c) {
            "" -> ""; "b" -> "b"; "p", "ph" -> "p"; "m" -> "m"; "f", "v" -> "f"; "d" -> "d"; "t" -> "t"; "n" -> "n"; "l", "r" -> "l"
            "g" -> "g"; "k", "c", "q" -> "k"; "h" -> "h"; "j" -> "j"; "ch" -> "ch"; "sh" -> "sh"; "zh" -> "zh"; "s", "x", "th" -> "s"
            "z" -> "z"; "w" -> "w"; "y" -> "y"; else -> ""
        }
        val v = when {
            vowels.startsWith("ai") || vowels.startsWith("ay") || vowels.startsWith("ei") || vowels.startsWith("ey") -> if (vowels[0] == 'a') "ai" else "ei"
            vowels.startsWith("au") || vowels.startsWith("aw") -> "ao"
            vowels.startsWith("ou") || vowels.startsWith("ow") -> "ou"
            vowels.startsWith("oo") -> "u"
            vowels.startsWith("ee") || vowels.startsWith("ie") || vowels.startsWith("ea") -> "i"
            else -> when (vowels[0]) { 'a' -> "a"; 'e' -> "e"; 'i', 'y' -> "i"; 'o' -> "o"; else -> "u" }
        }
        return fit(ini, v + coda)
    }

    /** Pinyin spells some pairs differently or not at all: the nearest that exists. */
    private fun fit(ini: String, fin: String): String {
        var f = fin
        if (ini in setOf("d", "t", "n", "g", "k", "h", "z", "c", "s", "zh", "ch", "sh") && f == "o") f = "uo"
        if (ini in setOf("j", "q", "x") && f.firstOrNull() in setOf('a', 'o', 'e')) f = "i$f"
        if (ini in setOf("g", "k", "h", "f") && f.startsWith("i")) f = "e" + f.drop(1)
        return when (ini) {
            "" -> when {
                f.startsWith("i") -> "y" + (if (f == "i" || f.startsWith("in")) f else f.drop(1))
                f.startsWith("u") -> "w" + (if (f == "u") f else f.drop(1))
                else -> f
            }
            "y" -> "y" + (if (f.startsWith("i") && f.length > 1 && !f.startsWith("in")) f.drop(1) else f)
            "w" -> "w" + (if (f.startsWith("u") && f.length > 1) f.drop(1) else f)
            else -> ini + f
        }
    }

    /**
     * Each unit's key as one the bank has: as it is, without its nasal ending, or the plain vowel
     * after its initial; units with none of these stay unsaid.
     */
    fun resolve(units: List<Unit>, has: (String) -> Boolean): List<Unit> {
        for (u in units) {
            if (has(u.key)) continue
            val (ini, fin) = split(u.key)
            val near = listOf(u.key.removeSuffix("g").removeSuffix("n"), ini + fin.take(1), ini + "a", ini + "e")
            near.firstOrNull { has(it) }?.let { u.key = it }
        }
        return units
    }

    /** When the voice starts each unit, in seconds, as the text reveals them. */
    private class Clock {
        var last = Double.NEGATIVE_INFINITY; var end = 0.0; var free = 0.0; var gap = 0.0
        fun mark(ch: Char) { gap = max(gap, VOICE_GAP[ch] ?: 0.0); free = end + gap }
        /** The start of a unit [len] seconds long revealed at [now], or null to drop it. */
        fun place(now: Double, weak: Boolean, final: Boolean, perSecond: Float, len: Double): Double? {
            // Join the little words to their neighbour. Let a stressed vowel fill its own beat.
            val beat = when {
                weak -> .83
                len < .090 -> .91
                len > .110 -> 1.06
                else -> 1.0
            }
            val t = maxOf(now, last + beat / perSecond, free)
            val lag = t - now
            if (!final && (lag > 2 * MAX_LAG || (lag > MAX_LAG && weak))) return null
            last = t; end = max(end, t + len); gap = 0.0
            // Leave room for the mouth to close. Low pitches must not pile up.
            free = t + len - min(if (weak) .024 else .019, len * .26)
            return t
        }
    }

    /**
     * When each character of [text] shows and each of its [units] is said by [voice]; [length] is
     * a unit's length in seconds at its own speed (null: not in the bank, unsaid), [unitHz] the
     * pitch it was made at. [seed] makes the small random wobble of the pitch repeatable.
     */
    fun plan(text: String, units: List<Unit>, voice: Voice, length: (String) -> Double?, unitHz: (String) -> Float, seed: Int = text.hashCode()): Plan {
        val reveal = LongArray(text.length)
        var t = 0.0
        val pace = voice.perSecond.coerceIn(8f, 18f)
        // Keep the text in step with the speed slider. Punctuation still has time to breathe.
        val letterMs = STEP_MS * (DEFAULT_SPEED / pace).coerceIn(.63f, 1.25f).toDouble()
        for (i in text.indices) {
            reveal[i] = t.toLong()
            val repeatedMark = i > 0 && isMark(text[i]) && isMark(text[i - 1])
            val stepMs = if (isMark(text[i])) STEP_MS.toDouble() else letterMs
            t += (if (repeatedMark) LETTER_STEP else steps(text[i])) * stepMs
        }
        val clock = Clock()
        var rnd = (seed.toLong() and 0x7fffffff).coerceAtLeast(1)
        fun random(): Float { rnd = rnd * 16807 % 2147483647; return rnd / 2147483647f }
        val byAt = units.groupBy { it.at }
        val placed = ArrayList<Placed>()
        for (i in text.indices) {
            val now = reveal[i] / 1000.0
            if (isMark(text[i])) clock.mark(text[i])
            for (u in byAt[i].orEmpty()) {
                val own = length(u.key) ?: continue
                val rate = voice.hz.coerceIn(150f, 700f) / unitHz(u.key)
                val pitches = curve(u, rate, random())
                // Render advances within the source sample, so integrate reciprocal rates.
                val duration = own / 7 * (0..6).sumOf { 2.0 / (pitches[it] + pitches[it + 1]) }
                val start = clock.place(now, u.weak, u.pos >= u.of - 2, pace, duration) ?: continue
                val gain = when {
                    u.weak -> .80f
                    u.pos == 0 -> 1.06f
                    u.stress -> 1.05f
                    u.pos == u.of - 1 -> .89f
                    else -> 1f
                }
                placed += Placed(u, start * 1000, pitches, GAIN * gain, duration * 1000)
            }
        }
        val voiceEnd = (clock.end * 1000).toLong()
        return Plan(text, reveal, placed, max(t.toLong(), voiceEnd) + 120)
    }

    /** A connected contour across each group of two to four sounds, rather than a new
     * independent up-down chirp on every character. Tone and sentence ending ride on it. */
    private fun curve(u: Unit, rate: Float, wobble: Float): FloatArray {
        val question = u.end == '?' || u.end == '？'
        val bright = u.end == '!' || u.end == '！'
        val last = u.pos == u.of - 1
        val run = if (u.of == 5 || u.of == 6) 3 else 4
        val within = u.pos % run
        val span = min(run, u.of - u.pos + within)
        val tone = TONES[u.tone] ?: floatArrayOf(0f, 0f)
        val accent = (wobble - .5f) * .85f + when {
            u.weak -> -.48f
            u.stress -> .45f
            else -> 0f
        } + (if (bright) .58f else 0f)
        return FloatArray(8) { k ->
            val t = k / 7f
            val progress = (within + t) / span
            val arc = 1.92f * sin(PI.toFloat() * (progress + .115f)) - progress * 1.15f
            val x = t * (tone.size - 1)
            val a = x.toInt()
            val b = min(tone.size - 1, a + 1)
            val reading = (tone[a] + (tone[b] - tone[a]) * (x - a)) * TONE_AMOUNT
            val tail = when {
                last && question -> 5.3f * t * t
                last && u.end == '…' -> -2.4f * t
                last -> -.55f * t
                else -> 0f
            }
            rate * 2f.pow((accent + arc + reading + tail) / 12f)
        }
    }

    /** A bank of units: each one's samples at [rate] Hz and the pitch it was made at. */
    class Bank(val rate: Int, val units: Map<String, Sound>) {
        class Sound(val pcm: FloatArray, val hz: Float)
        fun length(key: String): Double? = units[key]?.let { it.pcm.size.toDouble() / rate }
        fun hz(key: String): Float = units[key]?.hz ?: 220f
    }

    /** The plan as sound: mono samples at [outRate] Hz. */
    fun render(plan: Plan, bank: Bank, outRate: Int): ShortArray {
        val total = (plan.totalMs * outRate / 1000).toInt() + 1
        val mix = FloatArray(total)
        for (p in plan.units) {
            val src = bank.units[p.unit.key]?.pcm ?: continue
            var at = (p.startMs * outRate / 1000).toInt()
            var pos = 0.0
            val step = bank.rate.toDouble() / outRate
            val fade = outRate * 0.004
            var n = 0
            while (pos < src.size - 1 && at < total) {
                val prog = (pos / src.size * 7).coerceIn(0.0, 7.0)
                val k = floor(prog).toInt().coerceAtMost(6)
                val r = p.curve[k] + (p.curve[k + 1] - p.curve[k]) * (prog - k).toFloat()
                val i = pos.toInt(); val f = (pos - i).toFloat()
                val s = src[i] + (src[i + 1] - src[i]) * f
                val left = (src.size - 1 - pos) / (r * step)
                val env = min(1.0, min(n / fade, left / fade)).toFloat()
                mix[at] += s * p.gain * env
                pos += r * step; at++; n++
            }
        }
        // a soft limit, never a hard clip where several units overlap
        return ShortArray(total) { (tanh(mix[it] * 1.1f) * 32000f).toInt().toShort() }
    }

    private val INITIALS = listOf("zh", "ch", "sh", "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h", "j", "q", "x", "r", "z", "c", "s", "y", "w")

    /** A syllable's initial and final (y and w kept as initials, gliding from i and u). */
    fun split(key: String): Pair<String, String> {
        val ini = INITIALS.firstOrNull { key.startsWith(it) && key.length > it.length } ?: ""
        return ini to key.substring(ini.length)
    }

    /** Where pitch sits in a stretch of voice: the strongest period between 70 and 600 Hz, or null in noise. */
    fun pitchOf(pcm: FloatArray, rate: Int): Float? {
        if (pcm.size < rate / 30) return null
        val minLag = rate / 600; val maxLag = rate / 70
        val mid = pcm.size / 2; val win = min(pcm.size / 2, rate / 25)
        val from = (mid - win / 2).coerceAtLeast(0)
        var energy = 0.0
        for (i in from until from + win) energy += pcm[i] * pcm[i]
        if (energy < 1e-6) return null
        var best = 0.0; var bestLag = 0
        for (lag in minLag..maxLag) {
            if (from + win + lag > pcm.size) break
            var c = 0.0; var e2 = 0.0
            for (i in from until from + win) { c += pcm[i] * pcm[i + lag]; e2 += pcm[i + lag] * pcm[i + lag] }
            val r = c / kotlin.math.sqrt(energy * e2 + 1e-12)
            if (r > best) { best = r; bestLag = lag }
        }
        return if (best > .5 && bestLag > 0) rate.toFloat() / bestLag else null
    }

    /**
     * A syllable as the phone's voice said it, made into a unit: the silence before and after cut
     * away, [UNIT_SEC] long from where the voice starts, faded out, at one loudness.
     */
    fun trimUnit(pcm: FloatArray, rate: Int): FloatArray? {
        if (pcm.isEmpty()) return null
        val peak = pcm.maxOf { abs(it) }
        if (peak < 1e-3) return null
        val frame = rate / 200
        var start = 0
        while (start + frame < pcm.size && rms(pcm, start, frame) < peak * .08) start += frame / 2
        val len = min(pcm.size - start, (UNIT_SEC * rate).toInt())
        if (len < rate / 20) return null
        val out = pcm.copyOfRange(start, start + len)
        val r = rms(out, 0, out.size).coerceAtLeast(1e-4)
        val fadeN = (rate * .025).toInt()
        for (i in out.indices) {
            val fade = min(1.0, (out.size - i).toDouble() / fadeN) * min(1.0, i / (rate * .003))
            out[i] = (out[i] * (.16 / r) * fade).toFloat()
        }
        return out
    }

    const val UNIT_SEC = .13

    private fun rms(x: FloatArray, from: Int, n: Int): Double {
        var s = 0.0
        val to = min(x.size, from + n)
        for (i in from until to) s += x[i] * x[i]
        return kotlin.math.sqrt(s / max(1, to - from))
    }

    /** [pcm] at [from] Hz as samples at [to] Hz. */
    fun resample(pcm: FloatArray, from: Int, to: Int): FloatArray {
        if (from == to) return pcm
        val n = (pcm.size.toLong() * to / from).toInt()
        return FloatArray(n) { i ->
            val x = i.toDouble() * from / to; val a = x.toInt().coerceAtMost(pcm.size - 1); val b = min(pcm.size - 1, a + 1)
            pcm[a] + (pcm[b] - pcm[a]) * (x - a).toFloat()
        }
    }
}
