package com.kk.shurufa.ime

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Local syllables only. A bounded cache is shared across short replies. */
object BabbleBank {
    const val RATE = 22050
    @Volatile private var keys: Set<String>? = null
    private const val COUNT = 60
    private const val HEADER = 4 + 2 * COUNT
    private const val BASE = 510f
    private const val NASAL = 11 // beginning of "ne"
    @Volatile private var bank: Grains? = null
    private val cache = android.util.LruCache<String, Babble.Bank.Sound>(36)

    // Each consonant has five nuclei in a/e/i/o/u order. Keep the final glide separately.
    internal fun index(key: String): Int {
        val (head, tail) = Babble.split(key)
        val c = when (head) {
            "m" -> 1
            "n" -> 2
            "l", "r" -> 3
            "b", "p" -> 4
            "d", "t" -> 5
            "k", "g" -> 6
            "h", "f" -> 7
            "s", "sh", "x", "c", "ch" -> 8
            "j", "z", "zh", "q" -> 9
            "y" -> 10
            "w" -> 11
            else -> 0
        }
        val v = when {
            'a' in tail -> 0
            'o' in tail -> 3
            'e' in tail || (tail == "i" && head in setOf("zh", "ch", "sh", "r", "z", "c", "s")) -> 1
            tail.startsWith("ui") || tail == "v" -> 4
            'i' in tail -> 2
            else -> 4
        }
        return c * 5 + v
    }

    private fun ending(key: String): Int? = when {
        key.endsWith("ao") -> 3
        key.endsWith("ou") || key.endsWith("iu") -> 4
        key.endsWith("ai") || key.endsWith("ei") || key.endsWith("ui") -> 2
        key.endsWith("n") || key.endsWith("ng") -> NASAL
        else -> null
    }

    internal class Grains(private val bytes: ByteArray) {
        private val offset = IntArray(COUNT + 1)

        init {
            require(bytes.size >= HEADER && String(bytes, 0, 4, Charsets.US_ASCII) == "KAY2")
            val lengths = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            offset[0] = HEADER
            for (i in 0 until COUNT) {
                val n = lengths.getShort(4 + 2 * i).toInt()
                require(n in 480..3200)
                offset[i + 1] = offset[i] + n
                require(offset[i + 1] <= bytes.size)
                require((offset[i] until offset[i + 1]).any { kotlin.math.abs(bytes[it].toInt()) >= 16 })
            }
            require(offset[COUNT] == bytes.size)
        }

        private fun length(i: Int) = offset[i + 1] - offset[i]

        private fun value(i: Int, at: Int): Float {
            val x = bytes[offset[i] + at] / 127f
            return x * kotlin.math.abs(x)
        }

        /** Glide to a second vowel or close the mouth on a nasal without a second full attack. */
        fun join(key: String): Babble.Bank.Sound {
            val head = index(key)
            val tail = ending(key)
            if (tail == null) return Babble.Bank.Sound(FloatArray(length(head)) { value(head, it) }, BASE)
            val n = minOf(length(head) * 3 / 4, RATE * 74 / 1000)
            val available = if (tail == NASAL) minOf(RATE * 46 / 1000, length(tail)) else length(tail)
            val start = available * 15 / 100
            val m = minOf(available * 65 / 100, RATE * 59 / 1000)
            val overlap = m / 3
            val out = FloatArray(n + m - overlap)
            for (i in 0 until n) out[i] = value(head, i)
            for (i in 0 until m) {
                val at = n - overlap + i
                val blend = (i.toFloat() / overlap).coerceAtMost(1f)
                val decay = ((m - 1 - i) / (RATE * .006f)).coerceAtMost(1f)
                out[at] = out[at] * (1f - blend) + value(tail, start + i) * blend * decay * .78f
            }
            return Babble.Bank.Sound(out, BASE)
        }
    }

    internal fun load(ctx: Context): Grains = bank ?: synchronized(this) {
        bank ?: ctx.assets.open("data/kay.sound").use { Grains(it.readBytes()) }.also { bank = it }
    }

    fun sounds(ctx: Context, keys: Set<String>): Babble.Bank {
        val grains = load(ctx)
        return Babble.Bank(RATE, keys.associateWith { key ->
            cache.get(key) ?: grains.join(key).also { cache.put(key, it) }
        })
    }

    /** Every syllable there is a unit for. */
    fun keys(tones: PinyinTones, ctx: Context): Set<String> = keys ?: synchronized(this) {
        keys ?: tones.sayers(common(ctx)).keys.also { keys = it }
    }

    private fun common(ctx: Context) = runCatching { ctx.assets.open("data/common_chars.txt").bufferedReader().readText() }.getOrDefault("")

    /** A 16-bit PCM WAV file's samples (the first channel) and rate. */
    internal fun readWav(f: File): Pair<FloatArray, Int>? = runCatching {
        RandomAccessFile(f, "r").use { r ->
            val head = ByteArray(12); r.readFully(head)
            if (String(head, 0, 4) != "RIFF" || String(head, 8, 4) != "WAVE") return null
            var rate = 0; var channels = 1; var bits = 16
            while (r.filePointer + 8 <= r.length()) {
                val id = ByteArray(4); r.readFully(id)
                val size = Integer.reverseBytes(r.readInt()).toLong() and 0xffffffffL
                val name = String(id)
                if (name == "fmt ") {
                    val b = ByteArray(size.toInt()); r.readFully(b)
                    val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
                    bb.short; channels = bb.short.toInt(); rate = bb.int; bb.int; bb.short; bits = bb.short.toInt()
                } else if (name == "data") {
                    if (bits != 16 || rate == 0) return null
                    // some engines write the data size as 0 or too big while streaming: read what is there
                    val avail = r.length() - r.filePointer
                    val n = (if (size in 1..avail) size else avail).toInt() / 2 / channels
                    val b = ByteArray(n * 2 * channels); r.readFully(b)
                    val sb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    return FloatArray(n) { sb.get(it * channels) / 32768f } to rate
                } else r.seek(r.filePointer + size + (size and 1))
            }
            null
        }
    }.getOrNull()

}
