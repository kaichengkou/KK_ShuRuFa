package com.kk.shurufa.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.IntBuffer

/**
 * SenseVoice-Small (FunAudioLLM): a non-autoregressive model trained mostly on Chinese, with
 * punctuation and number formatting built in. One pass over a few seconds of audio takes tens
 * of milliseconds, which is what makes the live partial results possible.
 */
class SenseVoice private constructor(private val tokens: List<String>, threads: Int,
    open: (OrtEnvironment, OrtSession.SessionOptions) -> OrtSession) : AutoCloseable {
    constructor(modelFile: File, tokensFile: File, threads: Int) :
        this(tokensFile.readLines().map { it.substringBeforeLast(' ') }, threads,
            { env, options -> env.createSession(modelFile.absolutePath, options) })

    /** A direct read-only mapping of an uncompressed APK entry, no model-sized byte array. */
    internal constructor(model: ByteBuffer, tokens: java.io.InputStream, threads: Int) :
        this(tokens.bufferedReader().useLines { lines -> lines.map { it.substringBeforeLast(' ') }.toList() },
            threads, { env, options -> env.createSession(model, options) })

    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use {
        it.setIntraOpNumThreads(threads)
        it.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        open(env, it)
    }
    private val meta = session.metadata.customMetadata
    private val fbank = Fbank(floats("neg_mean"), floats("inv_stddev"))

    private fun floats(k: String) = meta[k]!!.split(',').map { it.trim().toFloat() }.toFloatArray()
    private fun id(k: String, def: Int) = meta[k]?.toIntOrNull() ?: def

    /** [lang] "zh", "en", "yue", "ja", "ko" or "auto". */
    fun recognize(samples: FloatArray, from: Int = 0, to: Int = samples.size, lang: String = "auto", itn: Boolean = true): String =
        hear(samples, from, to, lang, itn).text

    private val vocab by lazy { tokens.withIndex().associate { it.value to it.index } }

    /** The same, with the characters that came close to being written instead. */
    fun hear(samples: FloatArray, from: Int = 0, to: Int = samples.size, lang: String = "auto", itn: Boolean = true,
             draft: String = "", fusion: SpeechFusion? = null): Heard {
        val x = fbank.lfr(fbank.features(samples, from, to))
        if (x.isEmpty()) return Heard("")
        val t = x.size; val d = x[0].size
        val buf = FloatBuffer.allocate(t * d)
        for (row in x) buf.put(row)
        buf.rewind()
        val langId = id("lang_$lang", 0)
        val norm = if (itn) id("with_itn", 14) else id("without_itn", 15)
        OnnxTensor.createTensor(env, buf, longArrayOf(1, t.toLong(), d.toLong())).use { xt ->
        OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(t)), longArrayOf(1)).use { lt ->
        OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(langId)), longArrayOf(1)).use { gt ->
        OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(norm)), longArrayOf(1)).use { nt ->
            session.run(mapOf("x" to xt, "x_length" to lt, "language" to gt, "text_norm" to nt)).use { out ->
                @Suppress("UNCHECKED_CAST")
                val logits = (out[0].value as Array<Array<FloatArray>>)[0]
                val heard = decode(logits)
                if (fusion == null || draft.isBlank() || draft == heard.text) return heard
                val evidence by lazy { SpeechEvidence(logits, vocab) }
                return fusion.merge(draft, heard, (to-from)/16000.0) { evidence.score(it) }
            }
        }}}}
    }

    /** CTC greedy decoding: every symbol where it first peaks, and what came close there. */
    private fun decode(logits: Array<FloatArray>): Heard {
        val steps = ArrayList<Heard.Step>()
        var prev = -1
        for (row in logits) {
            var best = 0; var bv = row[0]
            for (k in 1 until row.size) if (row[k] > bv) { bv = row[k]; best = k }
            if (best != prev && best != 0) steps += Heard.Step(best, near(row, best))
            prev = best
        }
        return Heard.of(tokens, steps)
    }

    /** The symbols within [Heard.REACH] of the best, closest first. Differences of logits are differences of log probabilities. */
    private fun near(row: FloatArray, best: Int): List<Pair<Int, Float>> {
        val ids = IntArray(Heard.KEPT); val at = FloatArray(Heard.KEPT)
        var n = 0
        var floor = row[best] + Heard.REACH
        for (k in 1 until row.size) {
            val v = row[k]
            if (v <= floor || k == best) continue
            var i = minOf(n, Heard.KEPT - 1)
            while (i > 0 && at[i - 1] < v) { at[i] = at[i - 1]; ids[i] = ids[i - 1]; i-- }
            at[i] = v; ids[i] = k
            if (n < Heard.KEPT) n++
            if (n == Heard.KEPT) floor = at[n - 1]
        }
        return List(n) { ids[it] to at[it] - row[best] }
    }

    override fun close() = session.close()
}
