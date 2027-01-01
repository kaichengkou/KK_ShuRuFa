package com.kk.shurufa.voice

/** Per-utterance cursor and pause result, used only by the serial decoder.
 * A natural pause and a final can refer to the very same samples. */
internal class Dictation(
    private val advance: ((FloatArray, Boolean) -> String)?,
    private val reset: () -> Unit,
    private val second: ((FloatArray, String) -> Heard)?,
) {
    private var sent = 0
    private var replay = false
    private var paused: Pair<FloatArray, Heard>? = null
    var brokenStream = false
        private set

    private fun draft(pcm: FloatArray, finish: Boolean): String {
        if (advance == null || brokenStream) return ""
        return try {
            advance.invoke(pcm, finish).also { sent += pcm.size }
        } catch (e: Exception) {
            if (second == null) {
                if (finish) throw e
                replay = true
                sent = 0
                reset()
                return ""
            }
            brokenStream = true
            reset()
            ""
        }
    }

    fun preview(event: Segmenter.Event.Partial): Heard {
        val audio = event.pcm
        paused = null
        if (event.atPause) {
            val result = finish(audio)
            if (result.text.isNotBlank()) paused = audio to result
            return result
        }
        if (advance == null || brokenStream) return second!!.invoke(audio, "")
        return if (replay) Heard("") else Heard(draft(audio, false))
    }

    fun finish(audio: FloatArray): Heard {
        try {
            paused?.let { if (audio.contentEquals(it.first)) return it.second }
            // A forced split can land before the last preview. Never carry the
            // suffix over twice or let it leak into the previous sentence.
            if (sent > audio.size) { reset(); sent = 0 }
            val first = if (advance == null) "" else draft(
                if (sent == 0) audio else audio.copyOfRange(sent, audio.size), true)
            if (second == null) return Heard(first)
            val last = try { second.invoke(audio, first) } catch (e: Exception) {
                if (first.isBlank()) throw e
                return Heard(first)
            }
            return if (last.text.isBlank()) Heard(first) else last
        } finally {
            paused = null
            sent = 0
            replay = false
            reset()
        }
    }
}
