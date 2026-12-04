package com.kk.shurufa.ime

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import com.kk.shurufa.Prefs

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
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attrs)
        .setOnAudioFocusChangeListener { c -> if (c == AudioManager.AUDIOFOCUS_LOSS || c == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) main.post { stop() } }
        .build()

    /** The plan and sound for [say] in the voice set in 设置 (off the main thread). */
    fun make(say: String, build: Boolean = true): Pair<Babble.Plan, ShortArray> {
        val voice = Babble.Voice(prefs.kayPitch.toFloat(), prefs.kayTalkSpeed.toFloat())
        val all = BabbleBank.keys(tones, app)
        val units = Babble.resolve(Babble.units(say) { tones.reading(it) }) { it in all }
        val bank = BabbleBank.bankFor(app, tones, units.map { it.key }.toSet(), build)
        val plan = Babble.plan(say, units, voice, { bank.length(it) }, { bank.hz(it) })
        return plan to Babble.render(plan, bank, bank.rate)
    }

    override fun speak(say: String) {
        stop()
        if (say.isBlank()) return
        failure = null
        if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) { failure = "媒体音量是 0，调大一点就能听到小K"; onChange?.invoke(); return }
        val my = ++gen
        text = say
        onChange?.invoke()
        Thread({
            val made = runCatching { make(say) }.getOrNull()
            main.post {
                if (my != gen) return@post
                if (made == null) { end(my); return@post }
                play(my, made.first, made.second)
            }
        }, "kk-babble").start()
    }

    private fun play(my: Int, p: Babble.Plan, pcm: ShortArray) {
        val t = runCatching {
            AudioTrack.Builder().setAudioAttributes(attrs)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(BabbleBank.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
                .also { it.write(pcm, 0, pcm.size); }
        }.getOrNull() ?: return end(my)
        audio.requestAudioFocus(focus)
        track = t; plan = p
        t.play()
        main.postDelayed({ end(my) }, p.totalMs + 80)
        onChange?.invoke()
    }

    private fun end(my: Int) {
        if (my != gen) return
        stop()
    }

    override fun stop() {
        gen++
        val was = text != null
        text = null; plan = null
        track?.let { runCatching { it.stop() }; runCatching { it.release() } }
        track = null
        audio.abandonAudioFocusRequest(focus)
        if (was) onChange?.invoke()
    }

    override fun destroy() = stop()

    override fun now(): KayVoice.Now? {
        val say = text ?: return null
        val p = plan ?: return KayVoice.Now(0, true, 0, false)
        val tr = track ?: return KayVoice.Now(0, true, 0, false)
        val ms = (runCatching { tr.playbackHeadPosition.toLong() and 0xffffffffL }.getOrDefault(0L)) * 1000 / BabbleBank.RATE
        return at(p, ms, say.length)
    }

    companion object {
        /** Where [p] is [ms] in: characters shown, until when, and whether a syllable is sounding. */
        fun at(p: Babble.Plan, ms: Long, length: Int): KayVoice.Now {
            var upto = 0
            while (upto < p.revealMs.size && p.revealMs[upto] <= ms) upto++
            val next = if (upto < p.revealMs.size) p.revealMs[upto] - ms else (p.totalMs - ms).coerceAtLeast(16)
            val sounding = p.units.any { ms >= it.startMs && ms < it.startMs + 90 }
            return KayVoice.Now(upto.coerceAtMost(length), false, next.coerceIn(16, 400), sounding)
        }
    }
}
