package com.kk.shurufa.ime

import android.content.Context
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.tanh

/**
 * Masked character model trained by scripts/train_sentence.py. Each position sees
 * the two characters on either side. At differing positions we compare ONLY the
 * two proposed logits under the SAME context (the softmax denominator cancels).
 * The neural pass abstains on multiple substitutions. The personal model can
 * still recognise these. There is no vocabulary scan or per-key tensor allocation.
 */
internal class SentenceModel(stream: InputStream, private val grammar: SentenceGrammar? = null) {
    private val ids = ShortArray(65536)
    private val group: ShortArray
    private val stride: Int
    private val inputs: ByteArray
    private val outputs: ByteArray
    private val inputScale: Float
    private val outputScale: Float

    init {
        DataInputStream(stream.buffered()).use { data ->
            require(data.readInt() == 0x4b4b4d32)
            val size = data.readUnsignedShort()
            require(size in 2..8192 && data.readUnsignedShort() == WIDTH)
            require(data.readChar() == '\u0000')
            for (i in 1 until size) {
                val code = data.readUnsignedShort()
                require(code in 0x4e00..0x9fff && ids[code].toInt() == 0)
                ids[code] = i.toShort()
            }
            group = ShortArray(size) { data.readUnsignedShort().also { id -> require(id < size) }.toShort() }
            stride = size * WIDTH
            inputScale = data.readFloat().also { require(it > 0 && it <= 1f) }
            inputs = ByteArray(stride * 4).also { data.readFully(it) }
            outputScale = data.readFloat().also { require(it > 0 && it <= 1f) }
            outputs = ByteArray(size * (WIDTH + 1)).also { data.readFully(it) }
            require(data.read() == -1)
        }
    }

    private fun context(before: String, text: String, i: Int): Int = when {
        i < 0 -> if (i < -before.length) 0 else ids[before[before.length + i].code].toInt()
        i < text.length -> ids[text[i].code].toInt()
        else -> 0
    } * WIDTH

    private fun difference(before: String, text: String, at: Int, x: Int, y: Int,
                           from: Int = -before.length, end: Int = text.length): Float {
        fun feature(i: Int) = if (i in from until end) context(before, text, i) else 0
        val a = feature(at - 2)
        val b = feature(at - 1) + stride
        val c = feature(at + 1) + 2 * stride
        val d = feature(at + 2) + 3 * stride
        var delta = (outputs[y + WIDTH] - outputs[x + WIDTH]).toFloat()
        for (i in 0 until WIDTH) {
            val sum = inputs[a + i] + inputs[b + i] + inputs[c + i] + inputs[d + i]
            delta += tanh(inputScale * sum) * (outputs[y + i] - outputs[x + i])
        }
        return delta * outputScale
    }

    fun gain(before: String, first: String, candidate: String): Float {
        if (first.length != candidate.length) return 0f
        val i = first.indices.singleOrNull { first[it] != candidate[it] } ?: return 0f
        val left = ids[first[i].code].toInt()
        val right = ids[candidate[i].code].toInt()
        // Secondary readings may overlap even when training softmaxes differ.
        if (left == 0 || right == 0 || group[left] != group[right]) return 0f
        val x = left * (WIDTH + 1)
        val y = right * (WIDTH + 1)
        val full = difference(before, first, i, x, y)
        // Uncorroborated neural scores can suggest, never take first place.
        val e = grammar?.evidence(first, candidate, i) ?: return full.coerceIn(-3.5f, 3.5f)
        val local = difference(before, first, i, x, y, e.from, e.end)
        val neural = (full + local) * .5f
        // A common character can dominate a name or specialist term. Abstain
        // when the longest attested phrase and the network disagree.
        if (neural * e.gain <= 0f) return 0f
        return (neural + e.gain).coerceIn(-8f, 8f)
    }

    /** Best attested suffix only. Avoid counting every nested n-gram of one phrase. */
    fun continuation(prefix: String, letter: Char): Float {
        val dict = grammar ?: return 0f
        val s = prefix.takeLast(4) + letter
        for (width in s.length downTo 2) {
            val value = dict.value(s, s.length - width, s.length)
            if (value > 66000) return ((value - 66000) / 10000f).coerceAtMost(5f) + .35f * (width - 2)
        }
        return 0f
    }

    /** Count only n-grams crossing a changed boundary. A common word on its
     * own is not evidence that an existing syllable should be split in two. */
    fun spanGain(text: String, from: Int, end: Int, replacement: String): Float {
        val dict = grammar ?: return 0f
        fun evidence(word: String): Float {
            val left = text.take(from).takeLast(3)
            val s = left + word + text.drop(end).take(3)
            val a = left.length
            val b = a + word.length
            var best = 0f
            for (start in 0 until b) for (stop in maxOf(start + 3, a + 1)..minOf(s.length, start + 5)) {
                if (start >= a && stop <= b) continue
                val gain = (dict.value(s, start, stop) - 66000) / 10000f
                if (gain > best) best = gain
            }
            return best
        }
        return evidence(replacement) - evidence(text.substring(from, end))
    }

    /** Compare each substitution in both surrounding contexts. No cross-reading logits. */
    fun sentenceGain(before: String, first: String, word: String): Float {
        if (word.length != first.length) return 0f
        var gain = 0f
        for (i in first.indices) {
            if (first[i] == word[i]) continue
            val a = ids[first[i].code].toInt()
            val b = ids[word[i].code].toInt()
            if (a == 0 || b == 0 || group[a] != group[b]) continue
            val x = a * (WIDTH + 1)
            val y = b * (WIDTH + 1)
            val left = difference(before, first, i, x, y)
            val right = difference(before, word, i, x, y)
            if (left * right > 0) gain += ((left + right) * .5f).coerceIn(-4f, 4f)
        }
        return gain.coerceIn(-8f, 8f)
    }

    private companion object { const val WIDTH = 32 }
}

/** One read on the serial loader. A cold or unavailable asset leaves the menu alone. */
internal class SentenceWeights(private val context: Context) {
    @Volatile var model: SentenceModel? = null
        private set
    private var requested = false
    private var epoch = 0

    @Synchronized fun load(withGrammar: Boolean) {
        // The compressed grammar is mapped from the file Rime deploys. Wait for its
        // atomic install rather than pinning a grammar-less model on first launch.
        if (requested || (withGrammar && !com.kk.shurufa.rime.RimeEngine.ready)) return
        requested = true
        val token = epoch
        Background.run {
            val loaded = try {
                val grammar = if (withGrammar) SentenceGrammar.open(context) else null
                context.assets.open("data/sentence.kkm").use { SentenceModel(it, grammar) }
            } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null }
            synchronized(this) { if (token == epoch) model = loaded }
        }
    }

    @Synchronized fun trim() {
        epoch++
        requested = false
        model = null
    }
}
