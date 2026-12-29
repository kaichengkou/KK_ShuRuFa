package com.kk.shurufa.ime

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.kk.shurufa.keyboard.Manner
import com.kk.shurufa.said
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 小K's voice: high, quick and a little toy-like, the phone's own text-to-speech pitched up.
 * Nothing is said until asked (the 朗读 button); it stops when asked again, when the keyboard
 * goes away, or when something else takes the sound (a call).
 *
 * Each piece of the answer ([SpeechText.pieces]) is made into sound ahead of time and played
 * here, so where the voice is is known to the sample: the written words light up as they are
 * said, never ahead and never behind. While one piece plays the next is being made. Nothing
 * ticks while it talks: [now] says when the next character starts, and the panel draws again
 * then (a few times a second).
 *
 * A phone whose voice cannot write to a file speaks the pieces itself, and the words follow by
 * an estimate of its pace.
 */
class KayVoice(context: Context) : KaySpeaker {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    /** Something changed: it started making sound, ended, or failed ([failure]). On the main thread. */
    override var onChange: (() -> Unit)? = null
    /** Why it could not talk the last time, for the panel to say and then clear (null: it could). */
    override var failure: String? = null
    /** What is being said, null when quiet. */
    override var text: String? = null; private set
    val talking get() = text != null

    /**
     * Where it is: [upto] characters of [text] begun, [nextMs] until that changes (0: wait for
     * [onChange]), and whether the mouth is open just now ([open], null when nobody can tell).
     */
    class Now(val upto: Int, val preparing: Boolean, val nextMs: Long, val voiced: Boolean, val open: Boolean? = null)

    @Volatile private var gen = 0
    private var tts: TextToSpeech? = null
    private var ready = false
    private val waiting = ArrayList<(TextToSpeech?) -> Unit>()
    private val done = ConcurrentHashMap<String, CountDownLatch>()
    private val failed = ConcurrentHashMap.newKeySet<String>()

    // played here
    private val lock = Any()
    private var track: AudioTrack? = null
    private var rate = 0
    private val segs = CopyOnWriteArrayList<SpeechText.Seg>()
    private var synth: Thread? = null
    private var player: Thread? = null

    // spoken by the engine itself (the fallback)
    @Volatile private var live = false
    @Volatile private var liveSeg = -1
    @Volatile private var liveAt = 0L
    private var livePieces: List<IntRange> = emptyList()

    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attrs)
        .setOnAudioFocusChangeListener { c -> if (c == AudioManager.AUDIOFOCUS_LOSS || c == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) main.post { stop() } }
        .build()

    /** Says [say] from the start (anything it was saying stops). */
    override fun speak(say: String, manner: Manner) {
        stop()
        if (say.isBlank()) return
        failure = null
        if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) { failure = "媒体音量是 0，调大一点就能听到小K"; onChange?.invoke(); return }
        val my = ++gen
        text = say
        onChange?.invoke()
        withTts { t ->
            if (my != gen) return@withTts
            if (t == null) return@withTts end(my, "手机里没有可用的语音引擎（系统设置 → 文字转语音）")
            runCatching { audio.requestAudioFocus(focus) }
            runCatching { t.setAudioAttributes(attrs) }
            start(my, t, say)
        }
    }

    /** Quiet, now. */
    override fun stop() {
        gen++
        waiting.clear()
        val was = text != null
        text = null
        synth?.interrupt(); synth = null
        player?.interrupt(); player = null
        synchronized(lock) { track?.let { runCatching { it.pause(); it.flush(); it.stop() } } }
        if (live || was) runCatching { tts?.stop() }
        live = false; liveSeg = -1
        segs.clear()
        runCatching { audio.abandonAudioFocusRequest(focus) }
        if (was) onChange?.invoke()
    }

    override fun destroy() { stop(); runCatching { tts?.shutdown() }; tts = null; ready = false }

    /** Where the voice is (main thread), or null when quiet. */
    override fun now(): Now? {
        val say = text ?: return null
        if (live) {
            val i = liveSeg
            if (i < 0) return Now(0, true, 0, false)
            val p = livePieces.getOrNull(i) ?: return Now(say.length, false, 0, false)
            // the engine's pace, about: a syllable in a fifth of a second at this speed
            val w = (p.first..p.last).map { SpeechText.weight(say[it]) }
            val per = 205f / RATE
            val el = SystemClock.uptimeMillis() - liveAt
            var acc = 0f; var k = 0
            while (k < w.size && acc * per <= el) { acc += w[k]; k++ }
            if (k >= w.size) return Now(p.last + 1, false, 0, true)      // the rest when the engine says it is done
            return Now(p.first + k, false, (acc * per - el).toLong().coerceIn(16, 400), true)
        }
        val s = segs
        val tr = synchronized(lock) { track } ?: return Now(0, true, 0, false)
        val head = runCatching { tr.playbackHeadPosition.toLong() and 0xffffffffL }.getOrDefault(0L)
        val at = SpeechText.at(s, head) ?: return Now(0, true, 0, false)
        val ms = if (at.next < 0) 150L else ((at.next - head) * 1000 / rate.coerceAtLeast(1)).coerceIn(16, 500)
        return Now(at.upto, false, ms, at.voiced)
    }

    private fun withTts(go: (TextToSpeech?) -> Unit) {
        if (ready) return go(tts)
        waiting += go
        if (tts != null) return
        tts = TextToSpeech(app) { status ->
            main.post {
                if (status != TextToSpeech.SUCCESS) { runCatching { tts?.shutdown() }; tts = null; ready = false }
                else {
                    ready = true
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String) { onLive(id, started = true) }
                        override fun onDone(id: String) { done[id]?.countDown(); onLive(id, started = false) }
                        @Deprecated("old engines") override fun onError(id: String) { failed += id; done[id]?.countDown(); onLive(id, started = false) }
                        override fun onError(id: String, code: Int) { failed += id; done[id]?.countDown(); onLive(id, started = false) }
                    })
                }
                val w = waiting.toList(); waiting.clear()
                w.forEach { it(tts) }
            }
        }
    }

    /** Sets the voice for [lang]; false when the phone has none for it. */
    private fun voiceFor(t: TextToSpeech, lang: String): Boolean {
        val loc = when (lang) { "ru" -> Locale("ru", "RU"); "en" -> Locale.US; else -> Locale.SIMPLIFIED_CHINESE }
        val r = runCatching { t.setLanguage(loc) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        t.setPitch(PITCH); t.setSpeechRate(RATE)
        return r >= TextToSpeech.LANG_AVAILABLE
    }

    private class Chunk(val piece: IntRange, val pcm: ShortArray, val rate: Int)
    private val endChunk = Chunk(IntRange.EMPTY, ShortArray(0), 0)

    private fun start(my: Int, t: TextToSpeech, say: String) {
        val pieces = SpeechText.pieces(say)
        val queue = LinkedBlockingQueue<Chunk>()
        val dir = File(app.cacheDir, "voice").apply { mkdirs() }
        synth = Thread({
            var lastLang = ""
            try {
                for ((i, p) in pieces.withIndex()) {
                    if (my != gen) return@Thread
                    val words = SpeechText.said(say, p)
                    if (words.isBlank()) { queue.put(Chunk(p, ShortArray(0), 0)); continue }
                    val lang = SpeechText.language(words)
                    if (lang != lastLang) {
                        if (!voiceFor(t, lang) && lang == "zh") return@Thread post(my) { end(my, "手机没装中文语音：系统设置 → 文字转语音，装一个中文的") }
                        lastLang = lang
                    }
                    val id = "kay$my:$i"
                    val f = File.createTempFile("kay-", ".wav", dir)
                    val latch = CountDownLatch(1).also { done[id] = it }
                    val wav = try {
                        val ok = t.synthesizeToFile(words, Bundle(), f, id) == TextToSpeech.SUCCESS &&
                            latch.await(8, TimeUnit.SECONDS) && id !in failed
                        if (ok) runCatching { SpeechText.readWav(f.readBytes()) }.getOrNull() else null
                    } finally {
                        done.remove(id); failed.remove(id)
                        f.delete()
                    }
                    if (wav == null) {
                        // this engine will not write sound out: let it say the rest itself
                        if (i == 0) return@Thread post(my) { speakLive(my, t, say, pieces) }
                        queue.put(Chunk(p, ShortArray(0), 0)); continue
                    }
                    queue.put(Chunk(p, wav.first, wav.second))
                }
                queue.put(endChunk)
            } catch (_: InterruptedException) {
            } catch (e: Exception) { post(my) { end(my, "小K 没说出来：${e.said("语音引擎出错了")}") } }
        }, "kay-voice").apply { isDaemon = true; start() }
        player = Thread({ play(my, say, queue) }, "kay-voice-play").apply { isDaemon = true; start() }
    }

    private fun play(my: Int, say: String, queue: LinkedBlockingQueue<Chunk>) {
        var tr: AudioTrack? = null
        var written = 0L
        var finished = false
        try {
            while (my == gen) {
                val c = queue.take()
                if (c === endChunk) break
                if (tr == null && c.rate > 0) {
                    rate = c.rate
                    val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                    tr = AudioTrack.Builder().setAudioAttributes(attrs)
                        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                        .setBufferSizeInBytes(maxOf(min, rate / 5 * 2)).setTransferMode(AudioTrack.MODE_STREAM).build()
                    synchronized(lock) { if (my != gen) { tr.release(); return }; track = tr }
                    tr.play()
                    post(my) { onChange?.invoke() }
                }
                val pcm = if (c.rate > 0 && rate > 0) cute(SpeechText.resample(c.pcm, c.rate, rate)) else ShortArray(0)
                val b = SpeechText.voicedBounds(pcm)
                segs += if (b == null) SpeechText.Seg(c.piece.first, c.piece.last + 1, written, written, written + pcm.size, say)
                else SpeechText.Seg(c.piece.first, c.piece.last + 1, written + b.first, written + b.second, written + pcm.size, say)
                var o = 0
                while (o < pcm.size && my == gen && tr != null) {
                    val n = tr.write(pcm, o, minOf(rate / 10, pcm.size - o))
                    check(n > 0) { "音轨写入失败" }
                    o += n
                }
                written += pcm.size
            }
            if (tr != null && my == gen) {
                // quiet at the end, enough to push the last syllable out of the buffer, then wait for it to be heard
                val heard = written
                val tail = ShortArray(maxOf(rate / 4, tr.bufferSizeInFrames))
                tr.write(tail, 0, tail.size)
                val deadline = SystemClock.uptimeMillis() + heard * 1000 / rate + 3000
                while (my == gen && (tr.playbackHeadPosition.toLong() and 0xffffffffL) < heard && SystemClock.uptimeMillis() < deadline) Thread.sleep(60)
            }
            finished = true
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            post(my) { end(my, "小K 没说出来：${e.said("声音出错了")}") }
        } finally {
            synchronized(lock) { if (track === tr) track = null; runCatching { tr?.pause(); tr?.flush(); tr?.release() } }
        }
        if (finished) post(my) { end(my, null) }
    }

    /**
     * The toy-like edge: a faint shimmer (the sound beating against itself a little higher) on top
     * of the pitched-up voice. Light enough that every word stays clear.
     */
    private fun cute(pcm: ShortArray): ShortArray {
        if (pcm.isEmpty() || rate <= 0) return pcm
        val out = ShortArray(pcm.size)
        val w = 2.0 * Math.PI * 34.0 / rate
        for (i in pcm.indices) {
            val v = pcm[i] * (1.0 - 0.14 + 0.14 * kotlin.math.cos(w * i))
            out[i] = v.toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    /** The fallback: the engine speaks each piece itself; [now] follows from when each began. */
    private fun speakLive(my: Int, t: TextToSpeech, say: String, pieces: List<IntRange>) {
        if (my != gen) return
        synth?.interrupt(); player?.interrupt()
        live = true; liveSeg = -1; livePieces = pieces
        var lastLang = ""
        for ((i, p) in pieces.withIndex()) {
            val words = SpeechText.said(say, p)
            val lang = SpeechText.language(words)
            if (lang != lastLang) { voiceFor(t, lang); lastLang = lang }
            if (t.speak(words.ifBlank { " " }, TextToSpeech.QUEUE_ADD, Bundle(), "live$my:$i") == TextToSpeech.ERROR) {
                end(my, "系统朗读不可用")
                return
            }
        }
        onChange?.invoke()
    }

    private fun onLive(id: String, started: Boolean) {
        if (!id.startsWith("live")) return
        val my = id.substringAfter("live").substringBefore(':').toIntOrNull() ?: return
        val i = id.substringAfter(':').toIntOrNull() ?: return
        main.post {
            if (my != gen || !live) return@post
            if (!started && failed.remove(id)) { end(my, "系统朗读出错"); return@post }
            if (started) { liveSeg = i; liveAt = SystemClock.uptimeMillis(); onChange?.invoke() }
            else if (i == livePieces.size - 1) end(my, null)
            else if (liveSeg == i) { liveSeg = i + 1; liveAt = SystemClock.uptimeMillis(); onChange?.invoke() }
        }
    }

    private fun post(my: Int, f: () -> Unit) { main.post { if (my == gen) f() } }

    private fun end(my: Int, why: String?) {
        if (my != gen) return
        failure = why
        gen++
        if (live && why != null) runCatching { tts?.stop() }
        synth?.interrupt(); synth = null
        player?.interrupt(); player = null
        text = null; live = false; segs.clear()
        runCatching { audio.abandonAudioFocusRequest(focus) }
        onChange?.invoke()
    }

    companion object {
        /** High and a little quick, like a small toy robot that is pleased to see you. */
        const val PITCH = 1.75f
        const val RATE = 1.08f
    }
}
