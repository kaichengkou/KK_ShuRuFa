package com.kk.shurufa.ime

import com.kk.shurufa.ime.Throat.Mouth
import com.kk.shurufa.ime.Throat.On
import com.kk.shurufa.keyboard.Manner
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * 小K's 咿呀, the way the animals of a certain village talk: a small syllable for each character, the
 * same reading always the same syllable but never the real one, so that it has the run of speech and
 * nothing can be made out. Only cries and noises (哈哈, 咕噜) are what they are. The notes come from a
 * five-note scale, which makes a little tune of a line: up for a question, down at a full stop, with
 * the four tones leaning on it.
 *
 * [units] says which syllables, [plan] when and how high, [render] has the [Throat] say them.
 */
object Babble {
    /** A syllable to say for the character at [at]: its pinyin [key] and [tone] (1–4, 5 neutral). */
    class Unit(val at: Int, val key: String, val tone: Int, val weak: Boolean, val stress: Boolean) {
        /** Its place in its phrase, how many the phrase has, and the mark that ends it. */
        var pos = 0; var of = 1; var end: Char? = null
        /** Whether it is the first and the last of its word. */
        var head = true; var tail = true
    }

    /** Whose voice: a throat, and the pitch it is at home in (Hz). */
    enum class Timbre(internal val body: Throat.Body, val hz: Float) {
        /** 奶声: small and soft. */
        MILK(Throat.Body(1.08f, .85f, .36f, .9f), 325f),
        /** 清脆: smaller, clearer and higher. */
        BELL(Throat.Body(1.12f, .5f, .3f, 1.1f), 385f),
        /** 软糯: lower, with more breath. */
        SOFT(Throat.Body(1f, .95f, .7f, 1.1f), 275f),
    }

    /** A voice as it is set up: [tune] semitones off its own pitch, at [pace] percent of its own speed. */
    class Voice(val timbre: Timbre = Timbre.MILK, tune: Int = 0, pace: Int = 100, val manner: Manner = Manner.PLAIN) {
        val hz = (timbre.hz * 2f.pow(tune / 12f)).coerceIn(150f, 700f)
        /** How long a plain syllable takes (ms), and how the manner stretches it. */
        val beat = BEAT * 100 / pace.coerceIn(50, 200) / when (manner) { Manner.LOW, Manner.BRIGHT -> 1.06; Manner.DROWSY -> .7; Manner.HUM -> .56; Manner.PLAIN -> 1.0 }
    }

    class Placed internal constructor(val unit: Unit, val startMs: Double, val durationMs: Double, internal val sound: Throat.Sound) {
        /** Hz along it. */
        val curve: FloatArray get() = sound.pitch
        /** The mouth is seen to open for it from [opensMs] to its end; hardly ever for a u or an i, and not to hum. */
        val opens = sound.mouth in WIDE || sound.to in WIDE
        val opensMs = startMs + durationMs * when (sound.on) { On.NONE, On.H -> 0.0; On.M, On.B, On.P -> .4; else -> .28 }
        val endMs get() = startMs + durationMs
    }

    /** When each character shows, what is said when, and how long it all takes. */
    class Plan internal constructor(val text: String, val revealMs: LongArray, val units: List<Placed>, val totalMs: Long, internal val voice: Voice)

    /** A plain syllable at its own speed (ms): eight a second. */
    private const val BEAT = 125.0
    private val WIDE: Set<Mouth?> = setOf(Mouth.A, Mouth.O, Mouth.E)

    /** How long the voice rests at a mark (ms). Marks in a row rest once. */
    private val REST = mapOf(
        ',' to 130, '，' to 130, '、' to 90, ';' to 190, '；' to 190, ':' to 170, '：' to 170,
        '.' to 270, '。' to 270, '!' to 280, '！' to 280, '?' to 300, '？' to 300, '…' to 260, '\n' to 260,
    )
    /** Marks that hold the sound before them. */
    private const val HOLD = "～~—"
    /** Marks that say nothing and take no time. */
    private const val SILENT = "“”‘’\"'（）()《》【】[]·"
    /** Little words said in passing. */
    private const val WEAK = "的了吗呢吧啊着过地得么呀哦嘛啦哈呗"
    private val DIGITS = listOf("ling" to 2, "yi" to 1, "er" to 4, "san" to 1, "si" to 4, "wu" to 3, "liu" to 4, "qi" to 1, "ba" to 1, "jiu" to 3)
    private const val SNORE = "z"

    fun isMark(ch: Char) = ch in REST || ch in HOLD

    private fun isLetter(ch: Char) = ch in 'a'..'z' || ch in 'A'..'Z' || ch in 'а'..'я' || ch in 'А'..'Я' || ch == 'ё' || ch == 'Ё'

    /**
     * The syllables [text] is said as. A Chinese character by its first reading ([reading]: the
     * toneless syllable and tone 1–5), a digit as in Chinese, a word in Latin or Cyrillic letters
     * one syllable per vowel group, near the Mandarin syllable it sounds like. Anything else (emoji,
     * marks) is silent, and zzz is a snore. Units of one phrase (up to a pause mark) know where in it
     * they are, and where in their word, [words] being the places where one begins (without it, two
     * and two).
     */
    fun units(text: String, words: Set<Int>? = null, reading: (Char) -> Pair<String, Int>?): List<Unit> {
        val out = ArrayList<Unit>()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                isLetter(ch) -> {
                    var j = i
                    while (j < text.length && isLetter(text[j])) j++
                    val w = text.substring(i, j)
                    if (w.all { it == 'z' || it == 'Z' }) out += Unit(i, SNORE, 0, weak = false, stress = false)
                    else word(w).forEachIndexed { k, (start, key) -> out += Unit(i + start, key, 0, weak = k > 0, stress = k == 0) }
                    i = j; continue
                }
                ch in '0'..'9' -> DIGITS[ch - '0'].let { (k, t) -> out += Unit(i, k, t, weak = false, stress = false) }
                else -> reading(ch)?.let { (k, t) -> out += Unit(i, k, t, weak = ch in WEAK, stress = false) }
            }
            i++
        }
        // phrases: the units up to each pause mark, each knowing its place and the mark that ends it
        var from = 0
        while (from < out.size) {
            var to = from + 1
            while (to < out.size && (out[to - 1].at + 1 until out[to].at).none { text[it] in REST }) to++
            val mark = ending(text, out[to - 1].at + 1)
            for (k in from until to) {
                val u = out[k]
                u.pos = k - from; u.of = to - from; u.end = mark
                u.head = k == from || (words?.contains(u.at) ?: ((k - from) % 2 == 0))
                if (k > from) out[k - 1].tail = u.head
            }
            from = to
        }
        return out
    }

    /** What the marks from [at] on make of the phrase before them: "嗯……？" is still a question. */
    private fun ending(text: String, at: Int): Char? {
        var j = at
        while (j < text.length && !isMark(text[j])) j++
        var mark: Char? = null
        while (j < text.length && isMark(text[j])) {
            val c = text[j++]
            if (c in HOLD) continue
            if (mark == null || c == '？' || c == '?') mark = c
        }
        return mark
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

    // ---- what a syllable becomes ----

    /** How a syllable is made: an onset, a mouth, perhaps another it glides on to; [soft] with a small y in it. */
    internal data class Shape(val on: On, val mouth: Mouth, val to: Mouth? = null, val soft: Boolean = false)

    /**
     * The syllables it has of its own, all easy on the ear: lips, nose and the tip of the tongue,
     * hardly a hiss. None that makes a rude word with its neighbour.
     */
    internal val OWN: List<Shape> = buildList {
        fun add(on: On, vararg m: Mouth) { m.forEach { add(Shape(on, it)) } }
        fun soft(on: On, vararg m: Mouth) { m.forEach { add(Shape(on, it, null, true)) } }
        add(On.M, Mouth.O, Mouth.U, Mouth.I, Mouth.E); soft(On.M, Mouth.U, Mouth.O); add(Shape(On.M, Mouth.A, Mouth.O))
        add(On.N, Mouth.O, Mouth.U, Mouth.E, Mouth.A); soft(On.N, Mouth.A, Mouth.O, Mouth.U); add(Shape(On.N, Mouth.A, Mouth.E))
        add(On.L, Mouth.U, Mouth.I, Mouth.O, Mouth.A, Mouth.E); soft(On.L, Mouth.O, Mouth.U); add(Shape(On.L, Mouth.E, Mouth.I))
        add(On.W, Mouth.A, Mouth.E, Mouth.I); add(Shape(On.W, Mouth.A, Mouth.E)); add(On.Y, Mouth.O, Mouth.U, Mouth.A)
        add(On.B, Mouth.O, Mouth.U, Mouth.E); soft(On.B, Mouth.O)
        add(On.P, Mouth.O, Mouth.U, Mouth.I); soft(On.P, Mouth.O, Mouth.A)
        add(On.D, Mouth.O, Mouth.E, Mouth.U); add(On.T, Mouth.O, Mouth.E)
        add(On.K, Mouth.O, Mouth.U); soft(On.K, Mouth.U); add(On.G, Mouth.U, Mouth.O)
        add(On.H, Mouth.O, Mouth.U, Mouth.A); add(On.CH, Mouth.U, Mouth.O); add(On.SH, Mouth.U)
    }

    /** Cries, noises and the little words that end a line, which are said as they are. */
    private const val AS_IS = "哈嘿嘻呵啦呀哎诶嗯哼唔呣咕噜噗嘟咚哗咦啊阿哦喔噢喂嘘呼嘶嚏嘀嗒哒滴答嘛呢吧吗哇嗷咯叮铃唉哟嘞嘎呜喵汪"

    /** What is said for [ch], read [key]. The readings are dealt out over [OWN]; one's own name is said. */
    internal fun shape(ch: Char, key: String): Shape {
        if (key == SNORE) return Shape(On.NONE, Mouth.X)
        if (ch == 'K' || ch == 'k') return Shape(On.K, Mouth.E, Mouth.I)
        val real = real(key)
        if (ch in AS_IS) return real
        var h = 17
        for (c in key) h = h * 31 + c.code
        h = Math.floorMod((h xor (h ushr 7)) * 40503, OWN.size)
        return OWN[h].takeIf { it.on != real.on || it.mouth != real.mouth } ?: OWN[(h + 7) % OWN.size]
    }

    /** A pinyin syllable as it is, less its ending. */
    internal fun real(key: String): Shape {
        val (ini, fin) = split(key)
        val on = when (ini) {
            "" -> On.NONE; "b" -> On.B; "p" -> On.P; "m" -> On.M; "f", "h" -> On.H
            "d" -> On.D; "t" -> On.T; "n" -> On.N; "l", "r" -> On.L; "g" -> On.G; "k" -> On.K
            "j", "zh", "z" -> On.J; "q", "ch", "c" -> On.CH; "x", "sh" -> On.SH; "s" -> On.S
            "y" -> On.Y; else -> On.W
        }
        val f = fin.removeSuffix("ng").removeSuffix("n")
        return when {
            f == "ai" || f == "uai" -> Shape(on, Mouth.A, Mouth.E)
            f == "ao" || f == "iao" -> Shape(on, Mouth.A, Mouth.O)
            f == "ou" || f == "iu" -> Shape(on, Mouth.O, Mouth.U)
            f == "ei" || f == "ui" -> Shape(on, Mouth.E, Mouth.I)
            f.endsWith("a") || f == "er" -> Shape(on, Mouth.A)
            f.endsWith("o") -> Shape(on, Mouth.O)
            f.endsWith("e") -> Shape(on, Mouth.E)
            f == "v" || f == "u" && ini in setOf("x", "j", "q", "y") -> Shape(on, Mouth.V)
            f == "u" -> Shape(on, Mouth.U)
            f == "i" -> Shape(on, Mouth.I)
            else -> Shape(on, Mouth.X)
        }
    }

    // ---- the tune ----

    /** A major scale without the two notes that ever clash, in semitones around the voice's home. */
    private val SCALE = intArrayOf(-15, -12, -10, -8, -5, -3, 0, 2, 4, 7, 9, 12, 14, 16)
    private fun note(x: Float): Int = SCALE.minBy { abs(it - x) }

    /** By tone (0 and 5 neutral): how it leans on the tune, and the small bend of its syllable. */
    private val LEAN = floatArrayOf(-1.2f, 1.7f, .1f, -2.3f, 1.4f, -1.3f)
    private val BEND = arrayOf(
        floatArrayOf(.3f, .2f, -.1f, -.3f, -.6f), floatArrayOf(-.2f, .1f, .2f, .1f, -.1f), floatArrayOf(-1f, -.7f, -.1f, .6f, 1f),
        floatArrayOf(.2f, -.6f, -1f, -.7f, -.2f), floatArrayOf(1f, .8f, .2f, -.6f, -1.2f), floatArrayOf(.3f, .2f, -.2f, -.5f, -.8f),
    )
    private val HA = floatArrayOf(1.6f, .8f, -.4f, -1.6f, -2.6f)

    /** How the last syllable goes out. */
    private fun close(end: Char?): FloatArray = when (end) {
        '？', '?' -> floatArrayOf(-.6f, 0f, 1.3f, 3.1f, 4.8f)
        '！', '!' -> floatArrayOf(.3f, .9f, .4f, -.8f, -2.2f)
        '…' -> floatArrayOf(0f, -.3f, -.9f, -1.7f, -2.6f)
        in GOES_ON -> floatArrayOf(0f, .1f, .2f, .1f, -.1f)
        else -> floatArrayOf(0f, 0f, -.5f, -1.3f, -2.3f)
    }

    /** Where the tune is at [x] (0–1) of a phrase that ends in [end]. */
    private fun line(x: Float, end: Char?): Float {
        val hill = sin(PI.toFloat() * x)
        return when (end) {
            '？', '?' -> .4f + 1.4f * x + hill
            '！', '!' -> 3.4f - 2.6f * x + 2.2f * hill
            '…' -> 1.2f - 5f * x
            in GOES_ON -> 2f - 1.2f * x + 1.4f * hill
            else -> 2.8f - 5f * x + 1.6f * hill
        }
    }
    private val GOES_ON: Set<Char?> = setOf('，', ',', '、', '：', ':', '；', ';')

    /** What it hums, when it hums. */
    private val SONG = intArrayOf(0, 4, 7, 4, 9, 7, 4, 2, 0, 2, 4, 7, 4, 0)

    private const val LAUGHS = "哈嘿嘻呵"
    private const val HUMS = "嗯唔哼呣"
    private const val WHISPERS = "嘘呼嘶"

    /** When each character of [text] shows, and how each of its [units] is said by [voice]. */
    fun plan(text: String, units: List<Unit>, voice: Voice): Plan {
        val hum = voice.manner == Manner.HUM
        val beat = voice.beat
        val home = voice.hz * 2f.pow(when (voice.manner) { Manner.LOW -> -3f; Manner.DROWSY -> -4f; Manner.BRIGHT -> 1.4f; else -> 0f } / 12f)
        // how far the tune goes up and down, and how much of it is breath
        val depth = when (voice.manner) { Manner.LOW -> .55f; Manner.DROWSY -> .72f; Manner.BRIGHT -> 1.22f; else -> 1f }
        val airy = when (voice.manner) { Manner.LOW -> .13f; Manner.DROWSY -> .14f; Manner.HUM -> .04f; else -> 0f }
        // the same line comes out the same every time, and no two syllables quite alike
        var rnd = (text.hashCode().toLong() and 0x7fffffff).coerceAtLeast(1)
        fun random(): Float { rnd = rnd * 16807 % 2147483647; return rnd / 2147483647f }

        val reveal = LongArray(text.length)
        val placed = ArrayList<Placed>(units.size)
        var t = LEAD
        var u = 0; var i = 0
        var aside = false
        var before = 0; var same = 0; var sung = 0; var laughs = 0; var rested = 0
        while (i < text.length) {
            val ch = text[i]
            reveal[i] = t.toLong()
            if (ch == '（' || ch == '(') aside = true
            if (ch == '）' || ch == ')') aside = false
            if (ch in REST) {
                // the dots of a …… come one at a time, the voice waits once
                rested = REST.getValue(ch); i++
                while (i < text.length && isMark(text[i])) { reveal[i] = t.toLong() + rested; rested += if (text[i] == '…') 110 else 25; i++ }
                t += rested * (beat / BEAT).coerceIn(.7, 1.35)
                continue
            }
            val unit = units.getOrNull(u)?.takeIf { it.at == i }
            if (unit == null) {
                // a picture takes a moment to look at
                if (!isLetter(ch) && !ch.isWhitespace() && !ch.isLowSurrogate() && ch !in HOLD && ch !in SILENT) t += beat * .6
                i++; continue
            }
            val first = unit.pos == 0; val last = unit.pos == unit.of - 1
            val shape = shape(ch, unit.key)
            var on = shape.on; var mouth = shape.mouth; var to = shape.to
            var held = 0
            while (i + 1 + held < text.length && text[i + 1 + held] in HOLD) held++
            val laugh = ch in LAUGHS && (text.getOrNull(i + 1) == ch || text.getOrNull(i - 1) == ch)
            laughs = if (!laugh) 0 else if (first) 1 else laughs + 1

            // how long
            var ms = beat * (.97 + random() * .06) * when {
                hum -> if (unit.weak) .9 else 1.0
                laugh -> 1.12
                unit.weak && !last -> .8
                unit.head && !unit.tail -> 1.05
                !unit.head && !unit.tail -> .88
                else -> 1.0
            }
            if (last && !laugh) ms *= if (unit.end in GOES_ON) 1.25 else 1.5
            if (held > 0) ms += beat * (1.6 + 1.2 * min(held - 1, 2))
            // how loud, and how
            var air = airy
            var loud = (.96f + random() * .08f) * when { unit.weak -> .84f; first || unit.stress -> 1.06f; last -> .92f; else -> 1f }
            if (ch in HUMS) { mouth = Mouth.M; to = null; if (on != On.H) on = On.NONE; ms *= if (last) 1.35 else 1.1 }
            if (ch in WHISPERS) { air = if (ch == '呼') .72f else .95f; ms = beat * 2.4; loud *= .7f }
            if (unit.key == SNORE) { air = .8f; ms = beat * 3.6; loud *= .7f }
            if (ch == '嚏') loud *= 1.3f
            if (laugh) { air = max(air, .15f); loud *= 1.08f - .05f * min(laughs, 6) }
            if (aside) { air = max(air, .2f); loud *= .62f }

            // how high
            val x = if (unit.of <= 1) .5f else unit.pos / (unit.of - 1f)
            val tone = unit.tone.coerceIn(0, 5)
            val way = line(x, unit.end) * depth
            var n = when {
                hum -> SONG[sung++ % SONG.size]
                laugh -> note(10.4f - 2.6f * min(laughs, 5))
                else -> note(way + (LEAN[tone] + ((ch.code * 40503 ushr 5) % 7 - 3) * .55f + (if (unit.head) .5f else -.4f)) * depth)
            }
            if (!hum) {
                // nobody drones on one note, and leaps are for the start of something
                same = if (n == before && !first) same + 1 else 0
                if (same >= 2) { n = note(n + if (way >= n) 2.4f else -2.4f); same = 0 }
                if (!first && abs(n - before) > 5) n = note(before + if (n > before) 4.6f else -4.6f)
                before = n
            }
            val out = if (last && !laugh) close(unit.end) else null
            val pitch = FloatArray(5) { k ->
                val bend = if (hum) (if (k == 0) -.5f else 0f) else if (laugh) HA[k] else BEND[tone][k] * depth
                home * 2f.pow((n + bend + (out?.get(k) ?: 0f) * (if (hum) .3f else depth) - (if (aside) 2f else 0f)) / 12f)
            }
            placed += Placed(unit, t, ms, Throat.Sound(t, ms, on, mouth, to, pitch, shape.soft, loud, air, tie = !last,
                wave = if (held > 0 || hum && ms > 210) .38f else 0f,
                // a breath before a longer sentence, where there was time for one
                sip = if (first && unit.of >= 5 && rested >= 240 && !hum) .03f * loud else 0f))
            // the letters of a word come out over its syllables
            u++; i++
            if (isLetter(ch)) {
                val next = units.getOrNull(u)?.at ?: text.length
                val from = i
                while (i < next && isLetter(text[i])) i++
                for (j in from until i) reveal[j] = (t + ms * (j - from + 1) / (i - from + 1)).toLong()
            }
            t += ms
        }
        return Plan(text, reveal, placed, (t + TAIL).toLong(), voice)
    }

    /** About how long [voice] takes to say [text] (ms), before its readings are looked up. */
    fun about(text: String, voice: Voice): Long {
        var t = 0.0
        for ((i, c) in text.withIndex()) t += when {
            c in REST -> if (i > 0 && text[i - 1] in REST) 40.0 else REST.getValue(c).toDouble()
            c in HOLD -> voice.beat * 1.5
            isLetter(c) -> voice.beat * .4
            c in SILENT || c.isWhitespace() -> 0.0
            else -> voice.beat
        }
        return t.toLong()
    }

    /** A moment before the first sound, and the time the last one needs to die away (ms). */
    private const val LEAD = 24.0
    private const val TAIL = 150.0

    /** The plan as sound: mono samples at [RATE]. */
    fun render(plan: Plan): ShortArray {
        val x = Throat(plan.voice.timbre.body).say(plan.units.map { it.sound }, plan.totalMs.toDouble(), plan.text.hashCode())
        return Throat.level(x, when (plan.voice.manner) { Manner.LOW -> .085f; Manner.DROWSY -> .105f; Manner.HUM -> .12f; Manner.BRIGHT -> .165f; Manner.PLAIN -> .15f })
    }
    const val RATE = Throat.RATE

    private val INITIALS = listOf("zh", "ch", "sh", "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h", "j", "q", "x", "r", "z", "c", "s", "y", "w")

    /** A syllable's initial and final (y and w kept as initials, gliding from i and u). */
    fun split(key: String): Pair<String, String> {
        val ini = INITIALS.firstOrNull { key.startsWith(it) && key.length > it.length } ?: ""
        return ini to key.substring(ini.length)
    }
}
