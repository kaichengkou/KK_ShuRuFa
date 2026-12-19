package com.kk.shurufa.ime

import android.content.Context
import com.kk.shurufa.rime.Grammar
import com.kk.shurufa.rime.RimeEngine
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.abs

/**
 * A read-only view of the existing Octagram double array, as decoded by
 * scripts/octagram_ngrams.py. No trie copy, no full scan and no JNI calls.
 * Only a substitution with one differing character needs a lookup.
 */
internal class SentenceGrammar(data: ByteBuffer) {
    private val bytes = data.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN)
    private val start: Int
    private val size: Int

    init {
        require(bytes.limit() >= 48)
        "Rime::Grammar/1.0".forEachIndexed { i, c -> require(bytes[i].toInt() == c.code) }
        size = bytes.getInt(36)
        start = 40 + bytes.getInt(40)
        require(start in 44..bytes.limit() && size in 1..(bytes.limit() - start) / 4)
    }

    private fun unit(i: Int) = bytes.getInt(start + 4 * i)
    private fun offset(v: Int) = (v ushr 10) shl ((v and 512) ushr 6)

    internal fun value(text: String, from: Int, end: Int): Int {
        var index = 0
        var node = unit(0)
        for (i in from until end) {
            val c = text[i].code
            if (c !in 0x4000..0x9fff) return 0
            val high = (c ushr 8) + 0x40
            val low = c and 255
            // A zero byte in the key has a two-byte escape in Octagram.
            for (j in 0..1) {
                val label = if (low == 0) { if (j == 0) 0xe1 else high } else if (j == 0) high else low
                index = index xor offset(node) xor label
                if (index !in 0 until size) return 0
                node = unit(index)
                if (node < 0 || node and 255 != label) return 0
            }
        }
        if (node and 256 == 0) return 0
        val leaf = index xor offset(node)
        return if (leaf in 0 until size) unit(leaf) and Int.MAX_VALUE else 0
    }

    data class Evidence(val gain: Float, val from: Int, val end: Int)

    /** Prefer the longest attested phrase. Do not count nested fragments again. */
    fun evidence(first: String, other: String, at: Int): Evidence? {
        for (width in minOf(5, first.length) downTo 3) {
            var delta = 0
            var from = 0
            for (i in maxOf(0, at - width + 1)..minOf(at, first.length - width)) {
                // The bundled grammar prunes the low end around 6.6 log units.
                val a = maxOf(66000, value(first, i, i + width))
                val b = maxOf(66000, value(other, i, i + width))
                if (abs(b - a) > abs(delta)) { delta = b - a; from = i }
            }
            if (delta != 0) return Evidence((delta / 10000f).coerceIn(-5f, 5f), from, from + width)
        }
        return null
    }

    companion object {
        fun open(context: Context): SentenceGrammar? = runCatching {
            val name = Grammar.BUILTIN + ".gram"
            val deployed = File(RimeEngine.sharedDir(context), name)
            // Reuse Rime's resident file pages. On first startup deployment
            // can still be in progress, so use the immutable asset instead.
            val map = if (RimeEngine.ready && deployed.isFile) {
                FileInputStream(deployed).use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.channel.size()) }
            } else context.assets.openFd("rime/$name").use { asset ->
                FileInputStream(asset.fileDescriptor).use {
                    it.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
                }
            }
            SentenceGrammar(map)
        }.getOrNull()
    }
}
