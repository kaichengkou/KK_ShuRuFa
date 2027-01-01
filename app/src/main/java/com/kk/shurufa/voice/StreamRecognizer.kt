package com.kk.shurufa.voice

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * X-ASR Zipformer transducer. Keep the 116 recurrent outputs in ORT until the
 * next step consumes them. Only the small joiner scores and audio features cross
 * into Kotlin. One decoder worker, one active utterance, no shared model state.
 */
internal class StreamRecognizer private constructor(
    private val encoder: OrtSession, private val decoder: OrtSession,
    private val joiner: OrtSession, private val tokens: List<String>,
) : AutoCloseable {
    private val features = Fbank(FloatArray(0), FloatArray(0), streaming = true)
    private val audio = FloatArrayBuilder()
    private val words = StringBuilder()
    private val history = LongArray(2)
    private val names = encoder.inputNames.drop(1)
    private var cache: OrtSession.Result? = null
    private var context: OrtSession.Result? = null
    private var started = false

    companion object {
        private val env by lazy { OrtEnvironment.getEnvironment() }
        private const val STEP = 48 * 160
        private const val WINDOW = 60 * 160 + 400

        fun open(dir: File, threads: Int): StreamRecognizer {
            val tokens = File(dir, "tokens.txt").readLines().map { it.substringBeforeLast(' ') }
            check(tokens.size == 5000 && tokens[0] == "<blk>")
            val sessions = mutableListOf<OrtSession>()
            try {
                fun model(file: String, n: Int) = OrtSession.SessionOptions().use {
                    it.setIntraOpNumThreads(n)
                    it.addConfigEntry("session.intra_op.allow_spinning", "0")
                    env.createSession(File(dir, file).absolutePath, it).also(sessions::add)
                }
                val enc = model("encoder.int8.onnx", threads)
                check(enc.inputNames.first() == "x" && enc.inputNames.size == 117 &&
                    enc.outputNames.drop(1) == enc.inputNames.drop(1).map { "new_$it" })
                return StreamRecognizer(enc, model("decoder.onnx", 1), model("joiner.int8.onnx", 1), tokens)
            } catch (e: Throwable) {
                sessions.forEach { it.close() }
                throw e
            }
        }
    }

    /** Inputs are only the new samples since the last call, including any shortened pause. */
    fun accept(pcm: FloatArray, finish: Boolean = false): String {
        if (!started && pcm.isNotEmpty()) {
            // Kaldi snip_edges=false, first frame centered at 5 ms.
            audio.add(FloatArray(120) { pcm[(119 - it).coerceAtMost(pcm.lastIndex)] }, 120)
            started = true
        }
        audio.add(pcm, pcm.size)
        if (finish && started) audio.add(FloatArray(WINDOW), WINDOW)
        while (audio.size >= WINDOW) {
            val rows = features.features(audio.toArray(to = WINDOW))
            val buf = FloatBuffer.allocate(61 * 80)
            for (row in rows) buf.put(row)
            buf.rewind()
            advance(buf)
            audio.dropFront(STEP)
        }
        return words.toString()
    }

    private fun advance(frames: FloatBuffer) {
        val prior = cache
        val inputs = LinkedHashMap<String, OnnxTensor>()
        try {
            inputs["x"] = OnnxTensor.createTensor(env, frames, longArrayOf(1, 61, 80))
            val info = if (prior == null) encoder.inputInfo else null
            for ((i, name) in names.withIndex()) {
                inputs[name] = if (prior != null) prior[i + 1] as OnnxTensor else {
                    val type = info!!.getValue(name).info as TensorInfo
                    val shape = type.shape.map { it.coerceAtLeast(1L) }.toLongArray()
                    val count = shape.fold(1L, Long::times).toInt()
                    if (type.type == OnnxJavaType.INT64) OnnxTensor.createTensor(env, LongBuffer.allocate(count), shape)
                    else OnnxTensor.createTensor(env, FloatBuffer.allocate(count), shape)
                }
            }
            cache = encoder.run(inputs)
            prior?.close()
        } finally {
            if (prior == null) inputs.values.forEach { it.close() } else inputs["x"]?.close()
        }
        @Suppress("UNCHECKED_CAST")
        val encoded = (cache!![0].value as Array<Array<FloatArray>>)[0]
        for (frame in encoded) {
            if (context == null) {
                OnnxTensor.createTensor(env, LongBuffer.wrap(history), longArrayOf(1, 2)).use {
                    context = decoder.run(mapOf("y" to it))
                }
            }
            val id = OnnxTensor.createTensor(env, FloatBuffer.wrap(frame), longArrayOf(1, 512)).use { x ->
                joiner.run(mapOf("encoder_out" to x, "decoder_out" to context!![0] as OnnxTensor)).use {
                    val scores = (it[0] as OnnxTensor).floatBuffer
                    var best = 0
                    for (i in 1 until scores.limit()) if (scores[i] > scores[best]) best = i
                    best
                }
            }
            if (id == 0) continue
            history[0] = history[1]; history[1] = id.toLong()
            context?.close(); context = null
            if (id == 1) continue
            val token = tokens[id]
            val part = token.removePrefix("▁")
            if (token.startsWith('▁') && words.lastOrNull()?.let { it.code < 128 && it.isLetterOrDigit() } == true &&
                part.firstOrNull()?.let { it.code < 128 && it.isLetterOrDigit() } == true) words.append(' ')
            words.append(part)
        }
    }

    fun reset() {
        cache?.close(); cache = null
        context?.close(); context = null
        words.clear(); history.fill(0); audio.clear(); started = false
    }

    override fun close() {
        reset()
        joiner.close(); decoder.close(); encoder.close()
    }
}
