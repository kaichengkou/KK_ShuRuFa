package com.kk.shurufa.voice

/**
 * Turns a live 16 kHz stream into utterances. A pause for thinking does not end anything: the
 * utterance keeps growing across pauses and is recognized again as a whole, so the model, seeing
 * the full context, decides where commas and full stops go. A long pause ([commitPauseMs])
 * finishes it ([Event.Final]). As the model's length limit approaches, prefer a short natural
 * break to cutting off a word. When shortening a pause, keep audio from both ends of the gap.
 *
 * Fed 512-sample chunks; time is counted in samples, so results do not depend on the clock.
 */
class Segmenter(
    private val vad: (FloatArray) -> Float,
    pauseMs: Int,
    commitPauseMs: Int,
    private val autoStopMs: Long,
    private val partialEveryChunks: Int = 16,
    private val maxUtteranceSec: Int = 24,
    keepGapMs: Int = 400,
) {
    sealed class Event {
        class Partial(val pcm: FloatArray, val atPause: Boolean = false) : Event()
        class Final(val pcm: FloatArray, val pauseMs: Long) : Event() {
            /** A confirmed short reply stopped by hand still gets a decoder-sized input. */
            internal fun recognitionAudio(): FloatArray = if (pcm.size < 4000) pcm.copyOf(4000) else pcm
        }
        object Stop : Event()
    }

    private val chunkMs = SileroVad.CHUNK / 16L
    /** A pause this long refreshes the text (the model may now place a comma). */
    private fun chunks(ms: Int) = ((ms + chunkMs - 1) / chunkMs).toInt()
    private val pauseChunks = chunks(pauseMs).coerceAtLeast(6)
    private val commitChunks = chunks(commitPauseMs).coerceAtLeast(pauseChunks + 1)
    private val gap = chunks(keepGapMs).coerceAtLeast(0)
    private val leading = gap / 2
    private val trailing = gap - leading
    private val limit = maxUtteranceSec.coerceAtLeast(1) * 16000
    private val nearLimit = limit - limit / 6
    private val pre = Array(maxOf(10, trailing)) { FloatArray(SileroVad.CHUNK) }
    private var next = 0
    private var buffered = 0
    private val audio = FloatArrayBuilder()
    private var inUtterance = false
    private var voiced = 0
    private var silence = 0
    private var sinceLast = 0
    private var refreshedAtPause = false
    private var sent = 0
    private var now = 0L
    private var lastSpeechEnd = 0L
    private var utteranceStart = 0L
    private var heardAny = false

    // AudioRecord reuses its array. Keep a rolling history without allocating a copy per frame.
    private fun remember(chunk: FloatArray, count: Int) {
        chunk.copyInto(pre[next])
        next = (next + 1) % pre.size
        buffered = (buffered + 1).coerceAtMost(count)
    }

    private fun appendHistory() {
        while (buffered > 0) {
            val c = pre[(next + pre.size - buffered) % pre.size]
            audio.add(c, c.size)
            buffered--
        }
    }

    fun feed(chunk: FloatArray, allowPartial: Boolean = true, streaming: Boolean = false): List<Event> {
        require(chunk.size == SileroVad.CHUNK)
        now += chunkMs
        val p = vad(chunk)
        if (!inUtterance) {
            remember(chunk, 10)
            voiced = if (p > 0.5f) voiced + 1 else 0
            if (voiced >= 2) {
                inUtterance = true; silence = 0; sinceLast = 0; refreshedAtPause = false
                utteranceStart = now - voiced * chunkMs
                appendHistory()
            }
            if (voiced > 0) return emptyList()
            val idle = now - (if (heardAny) lastSpeechEnd else 0L)
            // before anything was said, allow a few seconds more to start
            return if (autoStopMs > 0 && idle >= autoStopMs + (if (heardAny) 0 else 4000)) listOf(Event.Stop) else emptyList()
        }
        silence = if (p < 0.35f) silence + 1 else 0
        if (silence == 0) {
            // The first consonant after a thinking pause often precedes the VAD trigger.
            appendHistory()
            refreshedAtPause = false
            sinceLast++
        }
        if (silence <= leading) audio.add(chunk, chunk.size) else remember(chunk, trailing)
        if (autoStopMs > 0 && silence * chunkMs >= autoStopMs) return listOf(finish(), Event.Stop)
        if (silence >= commitChunks || (audio.size >= nearLimit && silence >= 5)) return listOf(finish())
        if (silence == 0 && audio.size >= limit) return listOf(split())

        // A stream needs only the new samples. A pause is a tentative end, so
        // supply a full snapshot for the second pass and restart if speech resumes.
        if (!allowPartial || partialEveryChunks == Int.MAX_VALUE) return emptyList()
        val atPause = silence >= pauseChunks && !refreshedAtPause
        val due = if (streaming) audio.size - sent >= (if (sent == 0) 20 else 15) * SileroVad.CHUNK
            else sinceLast >= maxOf(partialEveryChunks, audio.size / SileroVad.CHUNK / 5)
        if (atPause || (silence == 0 && due)) {
            refreshedAtPause = atPause
            sinceLast = 0
            val start = if (streaming && !atPause) sent else 0
            sent = if (streaming && !atPause) audio.size else 0
            return listOf(Event.Partial(audio.toArray(from = start), atPause))
        }
        return emptyList()
    }

    /** The utterance still open when the stream ends, if any. */
    fun flush(): Event.Final? {
        if (!inUtterance) return null
        appendHistory()
        return finish()
    }

    private fun pause() = if (heardAny) (utteranceStart - lastSpeechEnd).coerceAtLeast(0L) else 0L

    /** Continuous speech: split at a quiet frame and keep the following samples already voiced.
     * No duplicated overlap and no second onset threshold for the continuation. */
    private fun split(): Event.Final {
        val cut = audio.quietBoundary()
        val e = Event.Final(audio.toArray(to = cut), pause())
        audio.dropFront(cut)
        sent = 0
        heardAny = true
        lastSpeechEnd = now - audio.size / 16L
        utteranceStart = lastSpeechEnd
        sinceLast = 0
        return e
    }

    private fun finish(): Event.Final {
        val e = Event.Final(audio.toArray(), pause())
        heardAny = true
        lastSpeechEnd = now - silence * chunkMs
        inUtterance = false; voiced = 0
        audio.clear()
        sent = 0
        return e
    }
}
