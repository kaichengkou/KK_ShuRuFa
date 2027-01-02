package com.kk.shurufa.ime

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.ByteBuffer
import java.nio.LongBuffer

/** Ordered alternatives for each pair of syllables. Generated from Rime Ice, not user data. */
internal class PhrasePairs(bytes: ByteArray) {
    private val data = ByteBuffer.wrap(bytes)
    private val offsets: IntArray
    init {
        var i = 0
        val starts = IntArray(bytes.size / 13)
        while (data.hasRemaining()) {
            starts[i++] = data.position()
            data.long
            val n = data.get().toInt()
            require(n in 1..12)
            data.position(data.position() + 4 * n)
        }
        offsets = starts.copyOf(i)
    }
    private fun code(s: String) = SyllableChars.spelled(s).fold(0L) { k, c -> (k shl 5) + (c - 'a' + 1) }
    fun words(a: String, b: String): List<String> {
        val key = (code(a) shl 30) or code(b)
        var lo = 0
        var hi = offsets.lastIndex
        while (lo <= hi) {
            val m = (lo + hi) ushr 1
            val offset = offsets[m]
            val found = data.getLong(offset)
            when {
                key < found -> hi = m - 1
                key > found -> lo = m + 1
                else -> return List(data.get(offset + 8).toInt()) {
                    val p = offset + 9 + it * 4
                    data.getChar(p).toString() + data.getChar(p + 2)
                }
            }
        }
        return emptyList()
    }
}

/**
 * CyIME's UER masked-position scorer (bd4631c, t9_sentence_scorer.cc), adapted to
 * full pinyin. Each row masks exactly one character. Read all homophone logits from
 * that row rather than rerunning the encoder per candidate. No text cache across jobs.
 */
internal class ContextDecoder(dir: File, private val pairs: PhrasePairs) : AutoCloseable {
    private val token = IntArray(65536) { -1 }
    init {
        var n = 0
        File(dir, "vocab").forEachLine { line ->
            if (line.length == 1) token[line[0].code] = n
            n++
        }
        require(n == 21128 && token['我'.code] == 2769)
    }
    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use {
        it.setIntraOpNumThreads(1)
        it.setInterOpNumThreads(1)
        env.createSession(File(dir, "full.onnx").absolutePath, it)
    }
    override fun close() = session.close()

    private fun masks(text: String, positions: List<Int>, visit: (Int, java.nio.FloatBuffer, Int) -> Unit) {
        val width = text.length + 2
        val size = positions.size
        val matrix = LongArray(width * size)
        val targets = LongArray(size)
        val indices = LongArray(size)
        for ((r, at) in positions.withIndex()) {
            val start = r * width
            matrix[start] = 101
            matrix[start + width - 1] = 102
            for (i in text.indices) matrix[start + 1 + i] = token[text[i].code].toLong()
            indices[r] = (at + 1).toLong()
            targets[r] = matrix[start + at + 1]
            matrix[start + at + 1] = 103
        }
        val inputs = HashMap<String, OnnxTensor>()
        val shape = longArrayOf(size.toLong(), width.toLong())
        val rows = longArrayOf(size.toLong())
        try {
            inputs["input_ids"] = OnnxTensor.createTensor(env, LongBuffer.wrap(matrix), shape)
            inputs["attention_mask"] = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(matrix.size) { 1L }), shape)
            inputs["positions"] = OnnxTensor.createTensor(env, LongBuffer.wrap(indices), rows)
            inputs["targets"] = OnnxTensor.createTensor(env, LongBuffer.wrap(targets), rows)
            session.run(inputs, setOf("/LogSoftmax_output_0")).use { out ->
                val values = (out[0] as OnnxTensor).floatBuffer
                require(values.remaining() == 21128 * size)
                for ((r, at) in positions.withIndex()) visit(at, values, r * 21128)
            }
        } finally { inputs.values.forEach { it.close() } }
    }

    private data class Change(val word: String, val gain: Float, val single: Boolean)
    fun suggest(first: String, sounds: List<String>, letters: (String) -> List<String>,
                valid: (String, List<String>) -> Boolean, cancelled: () -> Boolean): PauseDecoder.Result? {
        if (first.length !in 5..24 || first.length != sounds.size || first.any { token[it.code] < 0 } ||
            !valid(first, sounds) || cancelled()) return null
        val scores = FloatArray(first.length)
        val changes = ArrayList<Change>()
        for (batch in first.indices.chunked(4)) {
            if (cancelled()) return null
            masks(first, batch) { i, values, start ->
                val base = values[start + token[first[i].code]]
                scores[i] = base
                if (base > -2f) return@masks
                var best = base
                var runner = base
                var proposed = first[i]
                for (s in letters(sounds[i])) {
                    val c = s.singleOrNull() ?: continue
                    val id = token[c.code]
                    if (id < 0 || c == first[i] || c == proposed) continue
                    val value = values[start + id]
                    if (value > best) { runner = best; best = value; proposed = c }
                    else if (value > runner) runner = value
                }
                if (best - base >= 2f && best - runner >= 1f) {
                    val word = first.replaceRange(i, i + 1, proposed.toString())
                    if (valid(word, sounds)) changes += Change(word, best - base, true)
                }
            }
        }
        // A wrong word can predict its own second character. Test coherent alternatives
        // against the same flanking positions as the original. Limit speculative batches.
        val pairsToTry = (0 until first.lastIndex).filter {
            scores[it] + scores[it + 1] < -9f && maxOf(scores[it], scores[it + 1]) < -2f
        }.sortedBy { scores[it] + scores[it + 1] }
        var budget = 3
        for (i in pairsToTry) {
            if (budget <= 0 || cancelled()) break
            for (w in pairs.words(sounds[i], sounds[i + 1])) {
                if (w[0] == first[i] || w[1] == first[i + 1] || w.any { token[it.code] < 0 }) continue
                val word = first.replaceRange(i, i + 2, w)
                if (!valid(word, sounds)) continue
                if (cancelled()) return null
                val positions = listOf(i, i + 1, i - 2, i + 3).filter { it in first.indices }
                var gain = 0f
                var inside = 0f
                masks(word, positions) { at, values, start ->
                    val delta = values[start + token[word[at].code]] - scores[at]
                    if (at == i || at == i + 1) inside += delta
                    gain += delta
                }
                if (gain >= 7f && inside >= 2.5f) changes += Change(word, gain * .65f, false)
                if (--budget <= 0) break
            }
        }
        if (cancelled()) return null
        val best = changes.maxByOrNull { it.gain } ?: return null
        // Disjoint edits must still win when scored inside the combined sentence.
        // Include a weaker second homophone only with a strong independent anchor.
        if (best.gain >= 4f && changes.size > 1) {
            val combined = first.toCharArray()
            val positions = ArrayList<Int>()
            for (change in changes.sortedByDescending { it.gain }) {
                val edits = first.indices.filter { first[it] != change.word[it] }
                if (positions.size + edits.size > 4 || edits.any { it in positions }) continue
                for (i in edits) {
                    combined[i] = change.word[i]
                    positions += i
                }
            }
            val word = String(combined)
            if (word != best.word && !cancelled() && valid(word, sounds)) {
                var joint = 0f
                var safe = true
                masks(word, positions) { i, values, start ->
                    val gain = values[start + token[word[i].code]] - values[start + token[first[i].code]]
                    if (!gain.isFinite() || gain < 2.7f) safe = false
                    joint += gain
                }
                if (cancelled()) return null
                if (safe && joint > best.gain + 1.5f)
                    return PauseDecoder.Result(RescueIndex.Match(word, sounds), joint, false)
            }
        }
        if (best.gain < 4f) return null
        val strong = best.single && best.gain >= 6f && changes.count { it.gain >= 4f } == 1
        return PauseDecoder.Result(RescueIndex.Match(best.word, sounds), best.gain, strong)
    }
}
