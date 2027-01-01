package com.kk.shurufa.voice

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.kk.shurufa.Prefs
import com.kk.shurufa.ime.Opencc
import com.kk.shurufa.said
import kotlin.math.sqrt

/**
 * 语音输入, streaming. The microphone runs continuously; Silero VAD finds where each sentence
 * starts and ends. While a sentence is being spoken it is recognized again every half second
 * ([Listener.onPartial], previewed in the panel); when the speaker pauses it is
 * recognized once more and committed ([Listener.onSegment]). After a few seconds without
 * speech the engine stops by itself.
 *
 * Chinese dictation uses installed recognition services, optional SenseVoice or
 * an explicitly selected endpoint. System callbacks arrive on the main thread.
 */
class VoiceEngine(private val context: Context, private val prefs: Prefs) {
    interface Listener {
        fun onLevel(level: Float) {}
        fun onState(state: State, detail: String = "") {}
        fun onPartial(heard: Heard) {}
        fun onFallback(detail: String) {}
        /** A finished sentence; [pauseMs] is the silence before it (0 for the first). */
        fun onSegment(heard: Heard, pauseMs: Long) {}
    }

    enum class State { IDLE, LOADING, LISTENING, RECOGNIZING, ERROR }

    companion object {
        const val AUTO = "auto-zh"
        const val LOCAL = "sensevoice"
        const val DEVICE = "device-zh"
        const val SYSTEM = "system"

        fun hasDevice(ctx: Context): Boolean = Build.VERSION.SDK_INT >= 31 &&
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx) }.getOrDefault(false)

        internal fun choose(request: String, privateOnly: Boolean, downloaded: Boolean, device: Boolean): String {
            if (request == LOCAL) return LOCAL
            if (privateOnly || request == AUTO || request == "whisper") return when {
                downloaded -> LOCAL
                device -> DEVICE
                privateOnly || request == "whisper" -> LOCAL
                else -> SYSTEM
            }
            return request
        }

        fun selected(ctx: Context, prefs: Prefs, localOnly: Boolean): String {
            val request = prefs.voiceEngine
            val choice = choose(request, localOnly, VoiceModels.installed(ctx), hasDevice(ctx))
            return when (choice) {
                DEVICE, SYSTEM, LOCAL -> choice
                else -> com.kk.shurufa.online.Llm.resolveSpeech(prefs, choice) ?: LOCAL
            }
        }

        internal fun chineseIntent(autoStop: Int) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            if (autoStop > 0) putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, autoStop * 1000L)
            if (Build.VERSION.SDK_INT >= 33)
                putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
        }
    }

    var listener: Listener? = null
    /** 校对, on the thread that recognizes: what was heard, and whether it carries this phone's own recognizer's scores. */
    var proofreader: ((Heard, Boolean) -> Heard)? = null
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
    private var stream: StreamRecognizer? = null
    private var fusion: SpeechFusion? = null
    private var vad: SileroVad? = null
    private var system: SpeechRecognizer? = null

    private class Capture(val id: Int, val lang: String, val route: VoiceRoute) {
        @Volatile var listening = true
        @Volatile var previews = false
        @Volatile var partialBusy = false
        @Volatile var streaming = false
        var dictation: Dictation? = null
        @Volatile var error: String? = null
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

    fun start(service: String, localOnly: Boolean = false) {
        if (state == State.LISTENING || state == State.LOADING || state == State.RECOGNIZING) return
        session++
        state = State.LOADING
        capture = null
        // Never silently switch the service after the user has seen its name.
        if (localOnly && service != DEVICE && service != LOCAL) {
            post(State.ERROR, "此输入框仅支持离线听写")
            return
        }
        if (service == DEVICE || service == SYSTEM) {
            try { startSystem(service == DEVICE) }
            catch (_: RuntimeException) { post(State.ERROR, "无法启动中文识别，请切换识别方式") }
        } else {
            val route = VoiceRoute(localOnly) {
                if (service == LOCAL) null else com.kk.shurufa.online.Llm.resolveSpeech(prefs, service)
            }
            startLocal(Capture(session, "zh", route))
        }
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
        decode.post { stream?.reset() }
        capture = null
        runCatching { system?.cancel() }
        runCatching { system?.destroy() }
        system = null
        state = State.IDLE
        post(State.IDLE)
    }

    /**
     * Frees the recognizer models (hundreds of MB); they load again on the next start. Does
     * nothing while listening.
     */
    fun releaseModels() {
        if (state == State.LISTENING || state == State.LOADING || state == State.RECOGNIZING) return
        val id = session
        mic.post { if (session == id) { vad?.close(); vad = null } }
        decode.post { if (session == id) closeDecoder() }
    }

    private fun closeDecoder() {
        fusion = null
        stream?.close(); stream = null
        sense?.close(); sense = null
    }

    fun release() {
        cancel()
        mic.post { vad?.close(); vad = null }
        decode.post { closeDecoder() }
        micThread.quitSafely()
        decodeThread.quitSafely()
    }

    // ---- local: VAD + optional Chinese model ----

    private fun loadLocal(c: Capture) {
        if (c.id != session) return
        val saver = prefs.powerSave()
        val wantStream = VoiceModels.StreamModel.installed(context)
        val haveSense = VoiceModels.SenseVoiceModel.installed(context)
        val light = saver || context.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true
        if (light || !wantStream || !haveSense || !VoiceModels.Fusion.installed(context)) fusion = null
        else if (fusion == null) fusion = runCatching { SpeechFusion(VoiceModels.Fusion.file(context).readText()) }.getOrNull()
        if (!wantStream) { stream?.close(); stream = null }
        if (!haveSense || wantStream && fusion == null) { sense?.close(); sense = null }
        if (wantStream && stream == null) try {
            stream = StreamRecognizer.open(VoiceModels.StreamModel.dir(context), if (saver) 1 else 2)
        } catch (e: Exception) {
            if (!haveSense) throw e
            main.post { if (c.id == session) listener?.onFallback("流式包不可用，已改用整句听写") }
        }
        if (haveSense && sense == null && (stream == null || fusion != null)) try {
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, if (saver) 2 else 4)
            sense = VoiceModels.SenseVoiceModel.open(context, threads)
        } catch (e: Exception) {
            if (stream == null) throw e
            main.post { if (c.id == session) listener?.onFallback("整句包不可用，已改用流式听写") }
        }
        val first = stream
        val last = sense
        check(first != null || last != null) { "请重新下载中文离线包" }
        first?.reset()
        c.streaming = first != null
        c.dictation = Dictation(first?.let { it::accept }, { first?.reset() },
            last?.let { model -> { pcm, draft -> model.hear(pcm, lang = "zh", draft = draft, fusion = fusion) } })
    }

    private fun startLocal(c: Capture) {
        val online = c.route.online
        if (!online && !VoiceModels.installed(context)) {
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
                c.previews = true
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
                        c.dictation = null
                        if (session == c.id) stream?.reset()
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
                for (e in seg.feed(chunk, allowPartial = c.previews && !c.partialBusy && c.listening, streaming = c.streaming)) when (e) {
                    is Segmenter.Event.Partial -> partialSegment(c, e)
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

    private fun partialSegment(c: Capture, event: Segmenter.Event.Partial) {
        c.partialBusy = true
        decode.post {
            try {
                if (c.id != session || !c.listening) return@post
                val decoder = checkNotNull(c.dictation)
                val heard = decoder.preview(event)
                if (decoder.brokenStream) c.streaming = false
                val h = if (!c.streaming || event.atPause) written(heard, scored = sense != null)
                    else if (prefs.zhTraditional) heard.turned(keepRaw = true) { Opencc.traditional(context, it) }
                    else heard
                if (h.text.isNotEmpty()) main.post { if (c.id == session && c.listening) listener?.onPartial(h) }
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
                val heard = c.route.recognize(
                    current = { c.id == session },
                    remote = { target ->
                        com.kk.shurufa.online.AiBudget.asked(prefs)
                        written(Heard(com.kk.shurufa.online.Llm.transcribe(prefs, target, pcm, c.lang)), scored = false)
                    },
                    prepareFallback = {
                        if (!VoiceModels.installed(context)) error("在线识别失败，且没有可用的离线模型")
                        loadLocal(c)
                        main.post { if (c.id == session) listener?.onFallback("在线识别失败，已切换到本机识别") }
                    },
                    local = {
                        val decoder = checkNotNull(c.dictation)
                        val h = decoder.finish(pcm)
                        if (decoder.brokenStream) c.streaming = false
                        written(h, scored = sense != null)
                    },
                ) ?: return@post
                main.post { if (c.id == session) listener?.onSegment(heard, event.pauseMs) }
            } catch (e: Throwable) {
                c.fail("识别失败：" + e.said("再说一次试试"))
            }
        }
    }

    /**
     * What was heard as the keyboard writes it. The models answer in either script: it is gone over
     * in Simplified, which the person's words and corrections are kept in, and turned into
     * Traditional last, when 繁体 is on.
     */
    private fun written(h: Heard, scored: Boolean): Heard {
        val plain = h.turned(keepRaw = false) { Opencc.simplified(context, it) }
        val read = proofreader?.let { go -> runCatching { go(plain, scored) }.getOrNull() } ?: plain
        return if (prefs.zhTraditional) read.turned(keepRaw = true) { Opencc.traditional(context, it) } else read
    }

    // ---- system recognizer ----

    private fun startSystem(onDevice: Boolean) {
        val id = session
        system?.destroy()
        system = null
        val r = when {
            onDevice && Build.VERSION.SDK_INT >= 31 && hasDevice(context) ->
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            onDevice -> return post(State.ERROR, "设备未提供离线识别，请切换方式")
            SpeechRecognizer.isRecognitionAvailable(context) -> SpeechRecognizer.createSpeechRecognizer(context)
            else -> return post(State.ERROR, "系统识别不可用，可选中文离线包")
        }
        system = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { if (system === r) post(State.LISTENING, id = id) }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) { if (id == session && system === r) listener?.onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { if (system === r) post(State.RECOGNIZING, id = id) }
            override fun onError(error: Int) {
                if (id != session || system !== r) return
                system = null
                runCatching { r.destroy() }
                post(if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) State.IDLE else State.ERROR,
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "没有听清"
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "网络不可用"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "没有麦克风权限"
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                            "缺少中文语音，请切换识别方式"
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "麦克风正忙，请稍后重试"
                        else -> "识别出错（$error）"
                    }, id)
            }
            override fun onResults(results: Bundle?) {
                if (id != session || system !== r) return
                system = null
                runCatching { r.destroy() }
                session++ // invalidate any queued ready/end callbacks for the previous capture
                val h = written(Heard.among(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()), scored = false)
                state = State.IDLE
                if (h.text.isNotEmpty()) listener?.onSegment(h, 0)
                listener?.onState(State.IDLE, if (h.text.isBlank()) "没有听清" else "")
            }
            override fun onPartialResults(partial: Bundle?) {
                if (id != session || system !== r) return
                partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { listener?.onPartial(Heard(it)) }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = chineseIntent(prefs.voiceAutoStopSec)
        post(State.LOADING, id = id)
        try { r.startListening(intent) } catch (_: RuntimeException) { post(State.ERROR, "无法启动系统语音识别", id) }
    }
}

/** Resolve once per recording. A private session never resolves a service. After a network
 * failure, decode that same audio and every further sentence locally until the next start. */
internal class VoiceRoute(localOnly: Boolean, resolve: () -> String?) {
    private var target = if (localOnly) null else resolve()
    val online get() = target != null

    /** Null once it is not [current] any more. */
    fun <T : Any> recognize(current: () -> Boolean, remote: (String) -> T, prepareFallback: () -> Unit, local: () -> T): T? {
        if (!current()) return null
        val service = target
        if (service != null) {
            try {
                return remote(service)
            } catch (_: Exception) {
                if (!current()) return null
                target = null
                prepareFallback()
            }
        }
        return if (current()) local() else null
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
