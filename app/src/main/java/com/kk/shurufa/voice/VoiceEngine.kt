package com.kk.shurufa.voice

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.kk.shurufa.Prefs
import com.kk.shurufa.rime.RimeBridge
import com.kk.shurufa.rime.RimeEngine
import com.kk.shurufa.said
import java.io.File
import kotlin.math.sqrt

/**
 * 语音输入, streaming. The microphone runs continuously; Silero VAD finds where each sentence
 * starts and ends. While a sentence is being spoken it is recognized again every half second
 * ([Listener.onPartial], previewed in the panel); when the speaker pauses it is
 * recognized once more and committed ([Listener.onSegment]). After a few seconds without
 * speech the engine stops by itself.
 *
 * SenseVoice shows streaming previews. Whisper, including the bundled multilingual model,
 * shows the final text of each sentence. The [SYSTEM] engine uses
 * Android's recognizer instead, and an AI service ("id|model") hears each sentence once it ends. Callbacks arrive on the main thread.
 */
class VoiceEngine(private val context: Context, private val prefs: Prefs) {
    interface Listener {
        fun onLevel(level: Float) {}
        fun onState(state: State, detail: String = "") {}
        fun onPartial(text: String) {}
        fun onFallback(detail: String) {}
        /** A finished sentence; [pauseMs] is the silence before it (0 for the first). */
        fun onSegment(text: String, pauseMs: Long) {}
    }

    enum class State { IDLE, LOADING, LISTENING, RECOGNIZING, ERROR }

    companion object {
        /** The [Prefs.voiceEngine] of the models on the phone (SenseVoice and Whisper). */
        const val LOCAL = "whisper"
        /** The [Prefs.voiceEngine] of Android's own recognizer. */
        const val SYSTEM = "system"
    }

    private val viaSystem get() = prefs.voiceEngine == SYSTEM

    var listener: Listener? = null
    var state = State.IDLE
        private set

    private val main = Handler(Looper.getMainLooper())
    // AudioRecord and the stateful VAD stay on one worker. Capture can start while the decoder
    // loads, and a quick cancel/restart cannot reset or release the VAD under the previous read.
    private val micThread = HandlerThread("kk-mic").apply { start() }
    private val mic = Handler(micThread.looper)
    private val decodeThread = HandlerThread("kk-voice").apply { start() }
    private val decode = Handler(decodeThread.looper)
    @Volatile private var session = 0
    private var capture: Capture? = null
    private var sense: SenseVoice? = null
    private var vad: SileroVad? = null
    private var whisper = 0L
    private var whisperModel = ""
    private var system: SpeechRecognizer? = null

    private class Capture(val id: Int, val lang: String, val route: VoiceRoute) {
        @Volatile var listening = true
        @Volatile var previews = false
        @Volatile var partialBusy = false
        @Volatile var error: String? = null
        var whisper = false // decoder thread only
        fun fail(message: String) { error = message; listening = false }
    }

    /** State changes from an older session (after a cancel or restart) are dropped. */
    private fun post(s: State, detail: String = "", id: Int = session) {
        main.post {
            if (id != session) return@post
            state = s
            listener?.onState(s, detail)
        }
    }

    /** Which recognizer [lang] uses with the local engine. */
    fun usesWhisper(lang: String, localOnly: Boolean = false) =
        (localOnly || remote() == null) && VoiceModels.shouldUseWhisper(context, prefs, lang)

    /** An AI service chosen for recognition ("id|model"), or null for the phone's own models. */
    fun remote(): String? = com.kk.shurufa.online.Llm.resolveSpeech(prefs, prefs.voiceEngine)

    fun modelReady(lang: String, localOnly: Boolean = false): Boolean = when {
        !localOnly && (viaSystem || remote() != null) -> true
        VoiceModels.shouldUseWhisper(context, prefs, lang) ->
            VoiceModels.installed(context, VoiceModels.byId(prefs.voiceModel)) || VoiceModels.bundled(context)
        else -> VoiceModels.SenseVoiceModel.available(context)
    }

    fun start(lang: String, localOnly: Boolean = false) {
        if (state == State.LISTENING || state == State.LOADING || state == State.RECOGNIZING) return
        session++
        state = State.LOADING
        capture = null
        if (!localOnly && viaSystem) {
            try { startSystem(lang) } catch (_: RuntimeException) { post(State.ERROR, "无法启动系统语音识别") }
        }
        else startLocal(Capture(session, lang, VoiceRoute(localOnly, ::remote)))
    }

    /** Stops listening; what was said so far is still recognized and delivered. */
    fun stop() {
        val c = capture
        if (c == null) runCatching { system?.stopListening() }.onFailure { cancel() } else c.listening = false
    }

    /** Stops without delivering anything more. */
    fun cancel() {
        session++
        capture?.listening = false
        capture = null
        runCatching { system?.cancel() }
        runCatching { system?.destroy() }
        system = null
        runCatching { WhisperBridge.cancel() }
        state = State.IDLE
        post(State.IDLE)
    }

    /**
     * Frees the recognizer models (hundreds of MB); they load again on the next start. Does
     * nothing while listening.
     */
    fun releaseModels() {
        if (state == State.LISTENING || state == State.LOADING) return
        val id = session
        mic.post { if (session == id) { vad?.close(); vad = null } }
        decode.post { if (session == id) closeDecoder() }
    }

    private fun closeDecoder() {
        sense?.close(); sense = null
        if (whisper != 0L) { WhisperBridge.free(whisper); whisper = 0L; whisperModel = "" }
    }

    fun release() {
        cancel()
        mic.post { vad?.close(); vad = null }
        decode.post { closeDecoder() }
        micThread.quitSafely()
        decodeThread.quitSafely()
    }

    // ---- local: VAD + SenseVoice / Whisper ----

    /** Decoder worker only. Prefer the selected installed model, unpack the bundled one on demand. */
    private fun loadLocal(c: Capture) {
        c.whisper = VoiceModels.shouldUseWhisper(context, prefs, c.lang)
        if (c.whisper) {
            val bundled = VoiceModels.useBundled(context, prefs, c.lang)
            val model = VoiceModels.byId(prefs.voiceModel)
            val key = if (bundled) "bundled" else model.id
            if (whisper != 0L && whisperModel == key) return
            val file = if (bundled) VoiceModels.prepareBundled(context) else VoiceModels.file(context, model)
            if (c.id != session) return
            WhisperBridge.ensureLoaded()
            closeDecoder()
            whisper = WhisperBridge.init(file.absolutePath)
            if (whisper == 0L) error("语音模型加载失败，请在设置里检查模型")
            whisperModel = key
        } else if (sense == null) {
            closeDecoder()
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, if (prefs.powerSave()) 2 else 4)
            try {
                sense = VoiceModels.SenseVoiceModel.open(context, threads)
            } catch (e: Exception) {
                if (!VoiceModels.bundled(context) || c.id != session) throw e
                // Older ONNX runtimes or memory-constrained devices may reject the direct mapping.
                c.whisper = true
                val file = VoiceModels.prepareBundled(context)
                if (c.id != session) return
                WhisperBridge.ensureLoaded()
                whisper = WhisperBridge.init(file.absolutePath)
                if (whisper == 0L) error("无法加载本机语音模型")
                whisperModel = "bundled"
                main.post { if (c.id == session) listener?.onFallback("已换用本机 Whisper 按句识别") }
            }
        }
    }

    private fun startLocal(c: Capture) {
        val online = c.route.online
        if (!online && !modelReady(c.lang, localOnly = true)) {
            post(State.ERROR, "没有可用的离线语音模型，请在设置里下载", c.id)
            return
        }
        capture = c
        post(State.LOADING, id = c.id)
        // The decoder's queue keeps all audio captured during cold startup in order.
        if (!online) decode.post {
            if (c.id != session) return@post
            try {
                loadLocal(c)
                c.previews = !c.whisper
            } catch (e: Throwable) {
                c.fail(e.said("模型加载失败"))
            }
        }
        mic.post {
            if (c.id != session) return@post
            var recordingError: String? = null
            try {
                if (c.listening) listen(c)
            } catch (_: Exception) {
                recordingError = "录音中断，请检查麦克风权限和占用情况"
            } finally {
                c.listening = false
                if (c.id == session) {
                    post(State.RECOGNIZING, id = c.id)
                    // Last in the queue, after all finals. Report exactly one terminal state.
                    decode.post {
                        val error = c.error ?: recordingError
                        if (error == null) post(State.IDLE, id = c.id) else post(State.ERROR, error, c.id)
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openMicrophone(): AudioRecord {
        val mono = AudioFormat.CHANNEL_IN_MONO
        for (encoding in intArrayOf(AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_16BIT)) {
            var rec: AudioRecord? = null
            try {
                val min = AudioRecord.getMinBufferSize(16000, mono, encoding)
                if (min <= 0) continue
                rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, mono, encoding, maxOf(min, 16000))
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    rec.startRecording()
                    if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) return rec
                }
            } catch (_: RuntimeException) {
                // Some devices only accept 16-bit PCM.
            }
            rec?.release()
        }
        error("无法打开麦克风")
    }

    private fun listen(c: Capture) {
        val v = vad ?: SileroVad(context.assets.open("data/silero_vad_v5.onnx").use { it.readBytes() }).also { vad = it }
        v.reset()
        val chunk = FloatArray(SileroVad.CHUNK)
        val seg = Segmenter(v::probability, prefs.voicePauseMs, prefs.voiceCommitPauseMs, prefs.voiceAutoStopSec * 1000L)
        if (c.id != session || !c.listening) return
        val rec = openMicrophone()
        try {
            val shorts = if (rec.audioFormat == AudioFormat.ENCODING_PCM_16BIT) ShortArray(chunk.size) else null
            post(State.LISTENING, id = c.id)
            var showLevel = true
            loop@ while (c.listening && c.id == session) {
                val got = readVoiceChunk(chunk) { offset, count ->
                    if (shorts == null) rec.read(chunk, offset, count, AudioRecord.READ_BLOCKING)
                    else {
                        val n = rec.read(shorts, offset, count, AudioRecord.READ_BLOCKING)
                        for (i in offset until offset + n) chunk[i] = shorts[i] / 32768f
                        n
                    }
                }
                if (got == 0) error("麦克风读取失败")
                if (c.id != session) break
                // 16 level updates/s are enough for the indicator. Don't post from cancelled sessions.
                if (showLevel) {
                    var sum = 0f
                    for (x in chunk) sum += x * x
                    val level = (sqrt(sum / chunk.size) * 12f).coerceIn(0f, 1f)
                    main.post { if (c.id == session && c.listening) listener?.onLevel(level) }
                }
                showLevel = !showLevel
                for (e in seg.feed(chunk, allowPartial = c.previews && !c.partialBusy && c.listening)) when (e) {
                    is Segmenter.Event.Partial -> partialSegment(c, e.pcm)
                    is Segmenter.Event.Final -> finalSegment(c, e)
                    Segmenter.Event.Stop -> break@loop
                }
                if (got < chunk.size) error("麦克风读取中断")
            }
        } finally {
            runCatching { rec.stop() }
            rec.release()
            if (c.id == session && c.error == null) seg.flush()?.let { finalSegment(c, it) }
        }
    }

    private fun recognizeLocal(c: Capture, pcm: FloatArray): String {
        if (c.id != session) return ""
        val text = if (c.whisper) {
            val prompt = when (c.lang) {
                "ru" -> "Это предложение на русском языке."
                "en" -> "This is a sentence in English."
                "zh" -> "这是中文语音输入。"
                else -> "" // automatic language detection: avoid biasing toward one language
            }
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, if (prefs.powerSave()) 2 else 4)
            WhisperBridge.transcribe(whisper, pcm, c.lang, threads, prompt).trim()
        } else {
            val lang = when (c.lang) { "zh", "en" -> c.lang; else -> "auto" }
            checkNotNull(sense).recognize(pcm, lang = lang)
        }
        return simplified(text)
    }

    private fun partialSegment(c: Capture, pcm: FloatArray) {
        c.partialBusy = true
        decode.post {
            try {
                if (c.id != session || !c.listening) return@post
                val t = recognizeLocal(c, pcm)
                if (t.isNotEmpty()) main.post { if (c.id == session && c.listening) listener?.onPartial(t) }
            } catch (_: Exception) {
                // An unfinished utterance can be too short to decode. Always try the final one.
            } finally { c.partialBusy = false }
        }
    }

    private fun finalSegment(c: Capture, event: Segmenter.Event.Final) {
        decode.post {
            if (c.id != session || c.error != null) return@post
            val pcm = event.recognitionAudio()
            try {
                val text = c.route.recognize(
                    current = { c.id == session },
                    remote = { target ->
                        com.kk.shurufa.online.AiBudget.asked(prefs)
                        simplified(com.kk.shurufa.online.Llm.transcribe(prefs, target, pcm, c.lang))
                    },
                    prepareFallback = {
                        if (!modelReady(c.lang, localOnly = true)) error("在线识别失败，且没有可用的离线模型")
                        loadLocal(c)
                        main.post { if (c.id == session) listener?.onFallback("在线识别失败，已切换到本机识别") }
                    },
                    local = { recognizeLocal(c, pcm) },
                )
                main.post { if (c.id == session) listener?.onSegment(text, event.pauseMs) }
            } catch (e: Throwable) {
                c.fail("识别失败：" + e.said("再说一次试试"))
            }
        }
    }

    /** The characters the keyboard writes: Simplified, or Traditional when 繁体 is on (the models answer in either). */
    private fun simplified(t: String): String {
        if (!RimeEngine.ready || t.isEmpty()) return t
        val cfg = File(RimeEngine.sharedDir(context), if (prefs.zhTraditional) "opencc/s2t.json" else "opencc/t2s.json")
        return if (cfg.isFile) runCatching { RimeBridge.t2s(t, cfg.absolutePath) }.getOrDefault(t) else t
    }

    // ---- system recognizer ----

    private fun startSystem(lang: String) {
        val id = session
        if (!SpeechRecognizer.isRecognitionAvailable(context)) { post(State.ERROR, "这台手机没有系统语音识别服务"); return }
        system?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(context).also { system = it }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { post(State.LISTENING, id = id) }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) { if (id == session) listener?.onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { post(State.RECOGNIZING, id = id) }
            override fun onError(error: Int) {
                post(if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) State.IDLE else State.ERROR,
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "没有听清"
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "网络不可用"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "没有麦克风权限"
                        else -> "识别出错（$error）"
                    }, id)
            }
            override fun onResults(results: Bundle?) {
                if (id != session) return
                val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                state = State.IDLE
                if (t.isNotEmpty()) listener?.onSegment(t, 0)
                listener?.onState(State.IDLE)
            }
            override fun onPartialResults(partial: Bundle?) {
                if (id != session) return
                partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { listener?.onPartial(it) }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val tag = when (lang) { "zh" -> "zh-CN"; "en" -> "en-US"; "ru" -> "ru-RU"; else -> null }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, prefs.voiceAutoStopSec * 1000L)
            if (tag != null) putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
        }
        post(State.LOADING, id = id)
        try { r.startListening(intent) } catch (_: RuntimeException) { post(State.ERROR, "无法启动系统语音识别", id) }
    }
}

/** Resolve once per recording. A private session never resolves a service. After a network
 * failure, decode that same audio and every further sentence locally until the next start. */
internal class VoiceRoute(localOnly: Boolean, resolve: () -> String?) {
    private var target = if (localOnly) null else resolve()
    val online get() = target != null

    fun recognize(current: () -> Boolean, remote: (String) -> String, prepareFallback: () -> Unit, local: () -> String): String {
        if (!current()) return ""
        val service = target
        if (service != null) {
            try {
                return remote(service)
            } catch (_: Exception) {
                if (!current()) return ""
                target = null
                prepareFallback()
            }
        }
        return if (current()) local() else ""
    }
}

/** A blocking read can be short. Do not retry an error (or zero) forever or reuse stale samples. */
internal inline fun readVoiceChunk(chunk: FloatArray, read: (Int, Int) -> Int): Int {
    var got = 0
    while (got < chunk.size) {
        val n = read(got, chunk.size - got)
        if (n <= 0) { chunk.fill(0f, got); break }
        got += n
    }
    return got
}

/** A growable float buffer for recorded audio. */
class FloatArrayBuilder {
    private var data = FloatArray(16000)
    var size = 0
        private set
    @Synchronized fun add(src: FloatArray, n: Int) {
        if (size + n > data.size) data = data.copyOf(maxOf(data.size * 2, size + n))
        System.arraycopy(src, 0, data, size, n); size += n
    }
    @Synchronized fun toArray(from: Int = 0, to: Int = size): FloatArray = data.copyOfRange(from.coerceIn(0, size), to.coerceIn(0, size))
    /** Search just the last two seconds at a forced split, preserving at least 250 ms of context. */
    @Synchronized fun quietBoundary(): Int {
        val frame = SileroVad.CHUNK
        val end = size - 8 * frame
        var best = end
        var quietest = Float.POSITIVE_INFINITY
        var at = end
        while (at >= maxOf(size - 32000, size / 2)) {
            var energy = 0f
            for (i in at - frame until at) energy += data[i] * data[i]
            if (energy < quietest) { quietest = energy; best = at }
            at -= frame
        }
        return best
    }
    /** Forgets the first [n] samples. */
    @Synchronized fun dropFront(n: Int) {
        val k = n.coerceIn(0, size)
        System.arraycopy(data, k, data, 0, size - k); size -= k
    }
    @Synchronized fun clear() { size = 0 }
}
