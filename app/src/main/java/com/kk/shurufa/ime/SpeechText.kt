package com.kk.shurufa.ime

/**
 * How 小K's spoken words line up with its written ones.
 *
 * An answer is said in pieces, each ending where a reader would pause (，。！？…, a line break),
 * so every piece starts on time however long the answer. Inside a piece, the time its voice
 * sounds is shared out among its characters by how long each takes to say: a Chinese character
 * is a syllable; a Latin or Cyrillic letter about a third of one (a word of three letters is a
 * syllable); a digit, said in Chinese, nearly one; spaces and punctuation next to nothing.
 */
object SpeechText {
    /** Where a piece may end (after these). */
    private const val PAUSES = "，。！？；：、,.!?;:…~～\n"

    /** The pieces [text] is said in, as [start, end) ranges that cover it from end to end. */
    fun pieces(text: String, max: Int = 40): List<IntRange> {
        val out = ArrayList<IntRange>()
        var start = 0
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            var end = -1
            if (ch in PAUSES) {
                // the pause marks that follow (。」, ……, ！？) stay with the piece
                var j = i + 1
                while (j < text.length && (text[j] in PAUSES || text[j] in CLOSERS || text[j] == ' ')) j++
                end = j
            } else if (i - start >= max && ch == ' ') end = i + 1
            else if (i - start >= max + 20) end = i + 1
            if (end > 0) {
                out += start until end
                start = end; i = end
            } else i++
        }
        if (start < text.length) out += start until text.length
        // a piece with nothing to say joins the one before it
        val merged = ArrayList<IntRange>()
        for (p in out) {
            if (merged.isNotEmpty() && (0 until p.count()).none { weight(text[p.first + it]) >= 0.3f })
                merged[merged.size - 1] = merged.last().first..p.last
            else merged += p
        }
        return merged
    }

    private const val CLOSERS = "」』）)】》\"”'’"

    /** About how many syllables [ch] takes to say. */
    fun weight(ch: Char): Float = when {
        Character.isIdeographic(ch.code) -> 1f
        ch in '぀'..'ヿ' || ch in '가'..'힯' -> 1f
        ch in '0'..'9' -> 0.8f
        isLetter(ch) -> 0.32f
        ch.isWhitespace() -> 0.08f
        else -> 0f
    }

    /**
     * What the voice is given for [range] of [text]: the same characters, with the ones it
     * should not read out (kaomoji, emoji, symbols) turned into spaces, so it does not spell them.
     */
    fun said(text: String, range: IntRange): String {
        val sb = StringBuilder(range.count())
        var i = range.first
        while (i <= range.last) {
            val ch = text[i]
            // a lone Cyrillic letter between symbols is a face, (ﾟдﾟ), not a word
            val face = cyr(ch) && !cyr(text.getOrNull(i - 1)) && !cyr(text.getOrNull(i + 1)) && text.getOrNull(i - 1)?.let { weight(it) == 0f && !it.isWhitespace() } == true
            sb.append(if (face) ' ' else if (weight(ch) > 0f || ch.isWhitespace() || ch in PAUSES || ch in SAYABLE) ch else ' ')
            i++
        }
        return sb.toString()
    }

    /** A Latin or Cyrillic letter (not the Greek and others that turn up in kaomoji, like ω). */
    private fun isLetter(ch: Char) = ch in 'a'..'z' || ch in 'A'..'Z' || ch in '\u00c0'..'\u024f' ||
        ch in '\u0400'..'\u04ff'

    private fun cyr(ch: Char?) = ch != null && ch in '\u0400'..'\u04ff'

    private const val SAYABLE = "%+-=@#&'\"“”‘’「」（）()《》"

    /** The language a piece is best said in: "zh", "ru" or "en". */
    fun language(s: String): String {
        var zh = 0; var ru = 0; var en = 0
        for (ch in s) when {
            Character.isIdeographic(ch.code) -> zh++
            Character.UnicodeBlock.of(ch) == Character.UnicodeBlock.CYRILLIC -> ru++
            ch in 'a'..'z' || ch in 'A'..'Z' -> en++
        }
        return when {
            zh > 0 && zh * 3 >= ru && zh * 3 >= en -> "zh"
            ru > 0 && ru >= en -> "ru"
            en > 0 && zh == 0 -> "en"
            else -> "zh"
        }
    }

    /**
     * One piece in time: characters [cs, ce) of the answer, its voice sounding from frame
     * [voiced] to [voicedEnd], the piece's sound ending at [end] (the pause after it).
     */
    class Seg(val cs: Int, val ce: Int, val voiced: Long, val voicedEnd: Long, val end: Long, text: String) {
        /** cum[i]: how far into the piece (in syllables) character cs + i starts. */
        val cum = FloatArray(ce - cs + 1).also { a -> for (i in cs until ce) a[i - cs + 1] = a[i - cs] + weight(text[i]) }
        val total get() = cum[cum.size - 1]

        /** The frame character cs + [k] starts at. */
        fun frameOf(k: Int): Long =
            if (total <= 0f) voiced else voiced + ((voicedEnd - voiced) * (cum[k] / total)).toLong()
    }

    /**
     * Where the voice is at [frame]: how many characters of the answer have begun to be said
     * ([upto], an end offset), the frame of the next change (-1: none known yet), and whether
     * a sound is being made (the mouth moves) or it is a pause.
     */
    class At(val upto: Int, val next: Long, val voiced: Boolean)

    fun at(segs: List<Seg>, frame: Long): At? {
        if (segs.isEmpty()) return null
        for (s in segs) {
            if (frame >= s.end) continue
            if (frame < s.voiced) return At(s.cs, s.voiced, false)
            if (frame >= s.voicedEnd || s.total <= 0f) return At(s.ce, s.end, false)
            // characters that have started; the next to start, skipping the ones said in no time
            var k = 0
            while (k < s.ce - s.cs && s.frameOf(k) <= frame) k++
            val next = if (k < s.ce - s.cs) s.frameOf(k) else s.voicedEnd
            return At(s.cs + k, next, true)
        }
        return At(segs.last().ce, -1, false)
    }

    /** First and last sample louder than a whisper in [pcm] (16-bit), or null when it is silent. */
    fun voicedBounds(pcm: ShortArray, len: Int = pcm.size): Pair<Int, Int>? {
        var peak = 0
        for (i in 0 until len) { val v = kotlin.math.abs(pcm[i].toInt()); if (v > peak) peak = v }
        if (peak < 200) return null
        val th = maxOf(180, peak / 18)
        var a = 0; while (a < len && kotlin.math.abs(pcm[a].toInt()) < th) a++
        var b = len - 1; while (b > a && kotlin.math.abs(pcm[b].toInt()) < th) b--
        return a to b + 1
    }

    /** The samples of a 16-bit PCM WAV file and their rate, or null when it is not one. */
    fun readWav(bytes: ByteArray): Pair<ShortArray, Int>? {
        fun u32(o: Int) = (bytes[o].toInt() and 0xff) or ((bytes[o + 1].toInt() and 0xff) shl 8) or
            ((bytes[o + 2].toInt() and 0xff) shl 16) or ((bytes[o + 3].toInt() and 0xff) shl 24)
        fun u16(o: Int) = (bytes[o].toInt() and 0xff) or ((bytes[o + 1].toInt() and 0xff) shl 8)
        if (bytes.size < 44 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" || String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null
        var o = 12
        var rate = 0; var channels = 1; var bits = 16
        while (o + 8 <= bytes.size) {
            val id = String(bytes, o, 4, Charsets.US_ASCII)
            var size = u32(o + 4)
            if (id == "fmt ") {
                if (u16(o + 8) != 1) return null
                channels = u16(o + 10); rate = u32(o + 12); bits = u16(o + 22)
            } else if (id == "data") {
                if (rate <= 0 || bits != 16 || channels < 1) return null
                // some engines write the file as it streams and leave the size unset
                if (size <= 0 || o + 8 + size > bytes.size) size = bytes.size - o - 8
                val frames = size / 2 / channels
                val out = ShortArray(frames)
                for (f in 0 until frames) {
                    val at = o + 8 + f * 2 * channels
                    out[f] = u16(at).toShort()
                }
                return out to rate
            }
            o += 8 + size + (size and 1)
        }
        return null
    }

    /** [pcm] at [from] Hz, made [to] Hz (straight lines between samples: speech does not mind). */
    fun resample(pcm: ShortArray, from: Int, to: Int): ShortArray {
        if (from == to || pcm.isEmpty()) return pcm
        val n = (pcm.size.toLong() * to / from).toInt()
        val out = ShortArray(n)
        for (i in 0 until n) {
            val x = i.toDouble() * from / to
            val a = x.toInt().coerceAtMost(pcm.size - 1)
            val b = (a + 1).coerceAtMost(pcm.size - 1)
            val f = x - a
            out[i] = (pcm[a] * (1 - f) + pcm[b] * f).toInt().toShort()
        }
        return out
    }
}
