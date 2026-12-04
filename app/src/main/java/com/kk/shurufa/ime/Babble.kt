package com.kk.shurufa.ime

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * 小K's 咿呀: while its bubble types, each character is said as one short syllable from a bank, the
 * way the villagers of Animal Crossing talk and as Coopanion's Coo does. Not words: a voice that
 * follows the text. The bank holds one pitch-flat unit per toneless Mandarin syllable; the pitch is
 * set by how fast a unit is played, so a unit played higher is shorter.
 *
 * Two clocks, as in Coo: the bubble shows characters at its own pace (pausing after punctuation),
 * and the voice starts a unit at most [Voice.perSecond] times a second, so it falls behind the text
 * and ends after it. After a pause mark the voice keeps a silence however far behind it is; behind
 * by more than [MAX_LAG] it drops weak characters (的 了 吗…), by twice that anything but a
 * phrase's last two units.
 *
 * Within a phrase the pitch stays within about a semitone: a step up at its start and a slow fall;
 * a Chinese syllable follows its tone a little, a question ends rising, an exclamation starts
 * higher and louder, an ellipsis trails down.
 */
object Babble {
    /** One syllable to say: [key] in the bank, from character [at] of the text. */
    class Unit(val at: Int, var key: String, val tone: Int, val weak: Boolean, val stress: Boolean) {
        /** Its place in its phrase ([pos] of [of]) and the mark that ends the phrase. */
        var pos = 0; var of = 1; var end: Char? = null
    }

    /** How the voice sounds: its pitch, the most units started a second, and the level. */
    class Voice(val hz: Float = 420f, val perSecond: Float = 13f)

    /** A unit placed in time: [startMs] from the start, [rate] its playback speed at each eighth of it. */
    class Placed(val unit: Unit, val startMs: Double, val curve: FloatArray, val gain: Float)

    /** What is said for a text: when each character shows ([revealMs]), the units, and how long it all lasts. */
    class Plan(val text: String, val revealMs: LongArray, val units: List<Placed>, val totalMs: Long)

    /** The bubble's typing step (ms): a character of Chinese, kana or Hangul takes one. */
    const val STEP_MS = 50L
    /** A letter of an alphabet takes this many steps: three or four of them make one syllable. */
    private const val LETTER_STEP = 0.4
    /** Seconds behind the text past which the voice drops weak characters (twice this: any but a phrase's last two). */
    const val MAX_LAG = 1.0

    /** Seconds the voice keeps silent after each pause mark; marks in a row add up. */
    private val VOICE_GAP = mapOf(
        ',' to .14, '，' to .14, '、' to .14, ';' to .2, '；' to .2, ':' to .2, '：' to .2,
        '.' to .45, '。' to .45, '!' to .5, '！' to .5, '?' to .5, '？' to .5, '…' to .3, '~' to .1, '～' to .1,
    )
    /** Steps the bubble waits on each pause mark, so the text breathes where the voice does. */
    private val TEXT_PAUSE = mapOf(
        ',' to 5.0, '，' to 5.0, '、' to 5.0, ';' to 6.0, '；' to 6.0, ':' to 6.0, '：' to 6.0,
        '.' to 9.0, '。' to 9.0, '!' to 9.0, '！' to 9.0, '?' to 9.0, '？' to 9.0, '…' to 4.0, '~' to 3.0, '～' to 3.0,
    )
    /** Each tone as semitones over the unit (start, …, end), scaled by [TONE_AMOUNT]; 5 is the neutral tone. */
    private val TONES = mapOf(
        1 to floatArrayOf(.8f, .8f), 2 to floatArrayOf(-.6f, 1.6f), 3 to floatArrayOf(-1f, -1.8f, -.6f),
        4 to floatArrayOf(1.6f, -1.2f), 5 to floatArrayOf(-.8f, -.8f),
    )
    private const val TONE_AMOUNT = .35f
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
        for ((mi, g) in phrases) g.forEachIndexed { k, u -> u.pos = k; u.of = g.size; u.end = marks.getOrNull(mi)?.let { text[it] } }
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
                if (out.isEmpty()) out += from.getOrElse(start) { 0 } to pinyin(onset, "e", "")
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
        fun mark(ch: Char) { gap += VOICE_GAP[ch] ?: 0.0; free = end + gap }
        /** The start of a unit [len] seconds long revealed at [now], or null to drop it. */
        fun place(now: Double, weak: Boolean, final: Boolean, perSecond: Float, len: Double): Double? {
            val t = maxOf(now, last + 1.0 / perSecond, free)
            val lag = t - now
            if (!final && (lag > 2 * MAX_LAG || (lag > MAX_LAG && weak))) return null
            last = t; end = max(end, t + len); gap = 0.0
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
        for (i in text.indices) { reveal[i] = t.toLong(); t += steps(text[i]) * STEP_MS }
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
                val rate = voice.hz / unitHz(u.key)
                val start = clock.place(now, u.weak, u.pos >= u.of - 2, voice.perSecond, own / rate) ?: continue
                placed += Placed(u, start * 1000, curve(u, rate, random()), GAIN * (if (u.end == '!' || u.end == '！') 1.26f else 1f))
            }
        }
        val voiceEnd = (clock.end * 1000).toLong()
        return Plan(text, reveal, placed, max(t.toLong(), voiceEnd) + 120)
    }

    /** The unit's playback speed at eight points along it: the phrase's line, the tone, a question's rise. */
    private fun curve(u: Unit, rate: Float, wobble: Float): FloatArray {
        val q = u.end == '?' || u.end == '？'; val ex = u.end == '!' || u.end == '！'; val last = u.pos == u.of - 1
        var st = (if (u.pos == 0) .8f else 0f) - .06f * u.pos + (wobble - .5f) * .4f + (if (ex) 1f else 0f) + (if (u.stress) 1f else 0f)
        var bend = 0f
        if (q && u.pos == u.of - 2) st += 1.5f
        if (q && last) { st += 2f; bend = 3f }
        if (u.end == '…' && last) st -= .8f
        val tone = TONES[u.tone] ?: floatArrayOf(0f, 0f)
        return FloatArray(8) { k ->
            val p = k / 7f; val x = p * (tone.size - 1); val a = floor(x).toInt(); val b = min(tone.size - 1, a + 1)
            val ts = (tone[a] + (tone[b] - tone[a]) * (x - a)) * TONE_AMOUNT
            rate * 2f.pow((st + ts + bend * p) / 12f)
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

    // ---- the bank made here, for before the phone's voice is ready or where there is none ----

    /** The pitch the made-up units are at. */
    const val MADE_HZ = 300f

    /**
     * A unit made from nothing: a voice at [MADE_HZ] through the formants of the syllable's vowels
     * (gliding from one to the next in ai, ao, iu…), its initial as a burst of breath or a hum, a
     * nasal ending softer and darker. Toy-like rather than human, which suits a small shark.
     */
    fun madeUnit(key: String, rate: Int): FloatArray {
        val (ini, fin) = split(key)
        val vowelSec = .105; val onsetSec = when (ini) {
            "s", "sh", "x", "f", "h" -> .045; "c", "ch", "q", "p", "t", "k" -> .03; "z", "zh", "j" -> .02
            "m", "n", "l", "r" -> .028; else -> .008
        }
        val n = ((onsetSec + vowelSec) * rate).toInt()
        val out = FloatArray(n)
        var seed = key.hashCode().toLong() and 0x7fffffff
        fun noise(): Float { seed = (seed * 1103515245 + 12345) and 0x7fffffff; return seed / 1073741824f - 1f }
        val onsetN = (onsetSec * rate).toInt()
        // the initial: breath for the fricatives and aspirates (higher for s, x), a hum for nasals and l
        var prev = 0f
        for (i in 0 until onsetN) {
            val p = i.toFloat() / onsetN
            val x = noise()
            val hi = x - prev; prev = x
            out[i] = when (ini) {
                "s", "x", "c", "q", "z", "j" -> hi * .22f * p
                "sh", "ch", "zh" -> (hi * .5f + x * .5f) * .18f * p
                "f", "h", "p", "t", "k" -> x * .12f * (if (ini in setOf("p", "t", "k")) (1 - p) else p)
                "m", "n", "l", "r" -> sin(2 * PI * MADE_HZ * i / rate).toFloat() * .22f * p
                else -> 0f
            }
        }
        // the vowel: harmonics of the voice, each as loud as the formants around it make it
        val path = formants(fin, ini)
        val harmonics = (4500 / MADE_HZ).toInt()
        val phase = DoubleArray(harmonics + 1)
        val nasal = fin.endsWith("n") || fin.endsWith("ng")
        for (i in onsetN until n) {
            val p = (i - onsetN).toFloat() / (n - onsetN)
            val seg = p * (path.size - 1); val a = floor(seg).toInt().coerceAtMost(path.size - 2); val w = seg - a
            var f1 = path[a].first + (path[a + 1].first - path[a].first) * w
            var f2 = path[a].second + (path[a + 1].second - path[a].second) * w
            if (nasal && p > .65f) { val q = (p - .65f) / .35f; f1 += (280 - f1) * q; f2 += ((if (fin.endsWith("ng")) 900 else 1600) - f2) * q }
            var s = 0.0
            for (h in 1..harmonics) {
                val f = h * MADE_HZ
                val amp = res(f, f1, 90f) + .7f * res(f, f2, 130f) + .25f * res(f, 2700f, 200f)
                phase[h] += 2 * PI * f / rate
                s += amp * sin(phase[h]) / h.toDouble().pow(.8)
            }
            val attack = min(1f, (i - onsetN) / (rate * .01f))
            val release = min(1f, (n - i) / (rate * .03f))
            val dark = if (nasal && p > .65f) .55f else 1f
            out[i] = (s * attack * release * dark).toFloat()
        }
        // as loud as a unit of the phone's voice ([trimUnit])
        val vowel = rms(out, onsetN, n - onsetN).coerceAtLeast(1e-4)
        for (i in onsetN until n) out[i] = (out[i] * .16 / vowel).toFloat()
        return out
    }

    private fun res(f: Float, center: Float, bw: Float) = 1f / (1f + ((f - center) / bw).let { it * it })

    private val INITIALS = listOf("zh", "ch", "sh", "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h", "j", "q", "x", "r", "z", "c", "s", "y", "w")

    /** A syllable's initial and final (y and w kept as initials, gliding from i and u). */
    fun split(key: String): Pair<String, String> {
        val ini = INITIALS.firstOrNull { key.startsWith(it) && key.length > it.length } ?: ""
        return ini to key.substring(ini.length)
    }

    /** F1, F2 of each vowel the final glides through. */
    private fun formants(fin: String, ini: String): List<Pair<Float, Float>> {
        val v = mapOf('a' to (820f to 1300f), 'o' to (520f to 880f), 'e' to (540f to 1250f), 'i' to (300f to 2250f),
            'u' to (330f to 760f), 'v' to (300f to 1850f), 'r' to (480f to 1450f))
        // e after i or ü (ie, üe) is an open front e; i after z c s zh ch sh r is a buzzed one
        val f = fin.replace("ie", "iE").replace("ve", "vE").replace("ue", "vE")
        val path = ArrayList<Pair<Float, Float>>()
        if (ini == "y") path += v.getValue('i')
        if (ini == "w") path += v.getValue('u')
        for (c in f) when {
            c == 'E' -> path += 520f to 1900f
            c == 'i' && ini in setOf("z", "c", "s", "zh", "ch", "sh", "r") -> path += 380f to 1500f
            c == 'n' || c == 'g' -> {}
            else -> v[c]?.let { path += it }
        }
        if (path.isEmpty()) path += v.getValue('e')
        if (path.size == 1) path += path[0]
        return path
    }

    /** The bank made here, for the syllables in [keys]. */
    fun madeBank(keys: Collection<String>, rate: Int = 22050): Bank =
        Bank(rate, keys.associateWith { Bank.Sound(madeUnit(it, rate), MADE_HZ) })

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
