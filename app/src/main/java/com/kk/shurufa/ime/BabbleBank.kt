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
    private const val GRAIN = 2240
    private const val BASE = 390f
    @Volatile private var bank: ByteArray? = null
    private val cache = android.util.LruCache<Int, Babble.Bank.Sound>(32)

    // Collapse related consonants, retain the vowel nucleus rather than the glide.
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
            'e' in tail -> 1
            tail.endsWith("iu") -> 4
            'i' in tail -> 2
            else -> 4
        }
        return c * 5 + v
    }

    internal fun load(ctx: Context): ByteArray = bank ?: synchronized(this) {
        bank ?: ctx.assets.open("data/kay.sound").use { it.readBytes() }.also {
            check(it.size == GRAIN * 60)
            bank = it
        }
    }

    fun sounds(ctx: Context, keys: Set<String>): Babble.Bank {
        val packed = runCatching { load(ctx) }.getOrElse { return Babble.madeBank(keys, RATE) }
        return Babble.Bank(RATE, keys.associateWith { key ->
            val idx = index(key)
            cache.get(idx) ?: Babble.Bank.Sound(FloatArray(GRAIN) { i ->
                val x = packed[idx * GRAIN + i] / 127f
                x * kotlin.math.abs(x)
            }, BASE).also { cache.put(idx, it) }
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
