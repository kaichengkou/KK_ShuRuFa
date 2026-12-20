package com.kk.shurufa.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer

/**
 * Silero VAD v5 (bundled, 2 MB): speech probability for every 32 ms of 16 kHz audio. It
 * decides where sentences end and when the speaker has stopped altogether.
 */
class SileroVad(model: ByteArray) : AutoCloseable {
    companion object { const val CHUNK = 512; private const val CONTEXT = 64 }

    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use {
        it.setIntraOpNumThreads(1)
        env.createSession(model, it)
    }

    // At 31.25 frames/s, avoid rebuilding native tensors and nested result arrays every frame.
    // Direct native-order buffers share storage with ONNX Runtime. State input/output must not alias.
    private fun floats(n: Int) = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val input = floats(CONTEXT + CHUNK)
    private val state = floats(2 * 128)
    private val nextState = floats(2 * 128)
    private val probability = floats(1)
    private val context = FloatArray(CONTEXT)
    private val inputs = mapOf(
        "input" to OnnxTensor.createTensor(env, input, longArrayOf(1, input.capacity().toLong())),
        "state" to OnnxTensor.createTensor(env, state, longArrayOf(2, 1, 128)),
        "sr" to OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(16000)), longArrayOf()),
    )
    private val outputs = mapOf(
        "output" to OnnxTensor.createTensor(env, probability, longArrayOf(1, 1)),
        "stateN" to OnnxTensor.createTensor(env, nextState, longArrayOf(2, 1, 128)),
    )

    fun reset() {
        for (i in 0 until state.capacity()) state.put(i, 0f)
        context.fill(0f)
    }

    /** Probability that [chunk] (512 samples) is speech. */
    fun probability(chunk: FloatArray): Float {
        require(chunk.size == CHUNK)
        input.put(context).put(chunk).rewind()
        System.arraycopy(chunk, CHUNK - CONTEXT, context, 0, CONTEXT)
        session.run(inputs, outputs).close()
        state.put(nextState).rewind()
        nextState.rewind()
        return probability.get(0)
    }

    override fun close() {
        inputs.values.forEach { it.close() }
        outputs.values.forEach { it.close() }
        session.close()
    }
}
