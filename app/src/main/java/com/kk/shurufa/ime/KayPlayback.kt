package com.kk.shurufa.ime

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.kk.shurufa.Prefs
import com.kk.shurufa.keyboard.Manner

/** One user gesture, one utterance. Both the settings preview and the shark use this path. */
internal class KayPlayback(
    private val useReader: () -> Boolean,
    private val read: () -> KaySpeaker,
    private val babble: () -> KaySpeaker,
) {
    constructor(context: Context, prefs: Prefs) : this(
        { prefs.kaySound == "read" }, { KayVoice(context) }, { KayBabble(context, prefs) },
    )

    private val reader = lazy(read)
    private val local = lazy(babble)
    private val handler = Handler(Looper.getMainLooper())
    private var current: KaySpeaker? = null
    private var epoch = 0
    var notice: (String) -> Unit = {}
    var changed: () -> Unit = {}
    var failed: () -> Unit = {}

    fun now(words: String) = current?.takeIf { it.text == words }?.now()

    fun speak(words: String, manner: Manner = Manner.PLAIN) {
        stop()
        if (words.isBlank()) return
        play(words, manner, useReader())
    }

    private fun play(words: String, manner: Manner, reading: Boolean) {
        val token = ++epoch
        fun retry(reason: String) {
            if (token != epoch) return
            stop()
            if (reading && !reason.contains("音量") && !reason.contains("静音")) {
                notice("手机朗读暂不可用，换成小K的咿呀声")
                play(words, manner, false)
            } else {
                notice(reason)
                failed()
            }
        }
        try {
            val speaker = if (reading) reader.value else local.value
            current = speaker
            speaker.onChange = update@{
                if (token != epoch) return@update
                val why = speaker.failure
                if (why != null) {
                    speaker.failure = null
                    retry(why)
                } else changed()
            }
            speaker.speak(words, manner)
            if (reading && token == epoch) handler.postDelayed({
                if (token == epoch && speaker.text == words && speaker.now()?.preparing == true)
                    retry("朗读准备超时")
            }, 4_000)
        } catch (_: RuntimeException) { retry("语音暂时无法播放，请检查媒体输出") }
    }

    fun stop() {
        epoch++
        handler.removeCallbacksAndMessages(null)
        val old = current
        current = null
        old?.onChange = null
        old?.stop()
    }

    fun destroy() {
        stop()
        if (reader.isInitialized()) reader.value.destroy()
        if (local.isInitialized()) local.value.destroy()
    }
}
