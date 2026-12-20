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
    private val cache = android.util.LruCache<String, Babble.Bank.Sound>(48)

    fun sounds(keys: Set<String>) = Babble.Bank(RATE, keys.associateWith { key ->
        cache.get(key) ?: Babble.Bank.Sound(Babble.madeUnit(key, RATE), Babble.MADE_HZ).also { cache.put(key, it) }
    })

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
