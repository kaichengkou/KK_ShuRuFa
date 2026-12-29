package com.kk.shurufa.ime

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.kk.shurufa.Prefs
import com.kk.shurufa.keyboard.Manner
import com.kk.shurufa.keyboard.Wrap

/**
 * 小K's 咿呀 ([Babble]): what it says in its bubble comes out as a run of its own small syllables,
 * one for each character, the words showing as the voice reaches them. The sound for a line is
 * made in one go (a few milliseconds) and played as one clip, so where it is is known exactly.
 */
class KayBabble(context: Context, private val prefs: Prefs) : KaySpeaker {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val tones = PinyinTones(app)

    override var onChange: (() -> Unit)? = null
    override var failure: String? = null
    override var text: String? = null; private set

    @Volatile private var gen = 0
    private var plan: Babble.Plan? = null
    private var track: AudioTrack? = null

    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attrs)
        .setOnAudioFocusChangeListener { c -> if (c == AudioManager.AUDIOFOCUS_LOSS || c == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) main.post { stop() } }
        .build()

    /** The plan and sound for [say] in the voice set in 设置 (off the main thread). */
    fun make(say: String, manner: Manner = Manner.PLAIN): Pair<Babble.Plan, ShortArray> {
        val units = Babble.units(say, Wrap.between(say)) { tones.reading(it) }
        val plan = Babble.plan(say, units, prefs.kayVoice(manner))
        return plan to Babble.render(plan)
    }

    override fun speak(say: String, manner: Manner) {
        stop()
        if (say.isBlank()) return
        failure = null
        if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) { failure = "媒体音量是 0，调大一点就能听到小K"; onChange?.invoke(); return }
        val my = ++gen
        text = say
        onChange?.invoke()
        Thread({
            if (my != gen) return@Thread
            val made = runCatching {
                make(say, manner).takeIf { audible(it.second) } ?: make("嗯哼！", manner)
            }.getOrNull()
            main.post {
                if (my != gen) return@post
                if (made == null || !audible(made.second)) { end(my, "没能合成声音，请再点一次"); return@post }
                play(my, made.first, made.second)
            }
        }, "kk-babble").start()
    }

    private fun play(my: Int, p: Babble.Plan, pcm: ShortArray, stream: Boolean = false) {
        if (my != gen) return
        val rate = Babble.RATE
        fun failed() {
            if (my != gen) return
            releaseTrack()
            if (!stream) play(my, p, pcm, stream = true)
            else end(my, "声音没有播放，请检查媒体输出或蓝牙连接")
        }
        try {
            val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val size = if (stream) maxOf(min, rate / 3) else pcm.size * 2
            val t = AudioTrack.Builder().setAudioAttributes(attrs)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(if (stream) AudioTrack.MODE_STREAM else AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(size).build()
            track = t
            plan = p
            if (!stream && t.write(pcm, 0, pcm.size) != pcm.size) return failed()
            if (t.state != AudioTrack.STATE_INITIALIZED) return failed()
            runCatching { audio.requestAudioFocus(focus) }
            t.play()
            if (stream) {
                // Short clips need enough trailing silence to start even a large hardware buffer.
                Thread({
                    try {
                        val samples = pcm.copyOf(pcm.size + size / 2)
                        var pos = 0
                        while (pos < samples.size && my == gen) {
                            val n = t.write(samples, pos, minOf(rate / 10, samples.size - pos))
                            check(n > 0)
                            pos += n
                        }
                    } catch (_: RuntimeException) { main.post { if (track === t) failed() } }
                }, "kk-babble-audio").apply { isDaemon = true; start() }
            }
            val started = SystemClock.uptimeMillis()
            val check = object : Runnable {
                override fun run() {
                    if (my != gen || track !== t) return
                    val head = runCatching { t.playbackHeadPosition.toLong() and 0xffffffffL }.getOrDefault(0)
                    val elapsed = SystemClock.uptimeMillis() - started
                    when {
                        head >= pcm.size -> end(my)
                        head == 0L && elapsed >= 900L -> failed()
                        elapsed > p.totalMs + 1800 -> end(my, "声音播放中断")
                        else -> main.postDelayed(this, 100)
                    }
                }
            }
            main.postDelayed(check, 120)
            onChange?.invoke()
        } catch (_: RuntimeException) { failed() }
    }

    private fun end(my: Int, why: String? = null) {
        if (my != gen) return
        failure = why
        stop()
    }

    private fun releaseTrack() {
        val tr = track ?: return
        track = null
        runCatching { tr.pause() }
        runCatching { tr.flush() }
        runCatching { tr.release() }
    }

    override fun stop() {
        gen++
        val was = text != null
        text = null; plan = null
        releaseTrack()
        runCatching { audio.abandonAudioFocusRequest(focus) }
        if (was) onChange?.invoke()
    }

    override fun destroy() = stop()

    override fun now(): KayVoice.Now? {
        val say = text ?: return null
        val p = plan ?: return KayVoice.Now(0, true, 0, false)
        val tr = track ?: return KayVoice.Now(0, true, 0, false)
        val ms = (runCatching { tr.playbackHeadPosition.toLong() and 0xffffffffL }.getOrDefault(0L)) * 1000 / Babble.RATE
        return at(p, ms, say.length)
    }

    companion object {
        internal fun audible(pcm: ShortArray): Boolean {
            var count = 0
            for (s in pcm) if (kotlin.math.abs(s.toInt()) > 96 && ++count >= 24) return true
            return false
        }
        /** Where [p] is [ms] in: characters shown, until when, whether a syllable is sounding and the mouth open for it. */
        fun at(p: Babble.Plan, ms: Long, length: Int): KayVoice.Now {
            var upto = 0
            while (upto < p.revealMs.size && p.revealMs[upto] <= ms) upto++
            var next = (if (upto < p.revealMs.size) p.revealMs[upto] - ms else p.totalMs - ms).toDouble()
            // one syllable at a time: the first that is not over yet
            val u = p.units.firstOrNull { it.endMs > ms }
            val sounding = u != null && u.startMs <= ms
            val open = sounding && u!!.opens && u.opensMs <= ms
            if (u != null) next = minOf(next, (if (!sounding) u.startMs else if (u.opens && !open) u.opensMs else u.endMs) - ms)
            return KayVoice.Now(upto.coerceAtMost(length), false, kotlin.math.ceil(next).toLong().coerceIn(16, 400), sounding, open)
        }
    }
}
