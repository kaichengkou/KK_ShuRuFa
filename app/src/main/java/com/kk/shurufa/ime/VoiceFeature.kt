package com.kk.shurufa.ime

import android.os.Handler
import android.os.Looper
import android.view.View
import com.kk.shurufa.Prefs
import com.kk.shurufa.keyboard.PickList
import com.kk.shurufa.keyboard.VoicePanel
import com.kk.shurufa.online.Llm
import com.kk.shurufa.online.TranslateService
import com.kk.shurufa.voice.PermissionActivity
import com.kk.shurufa.voice.VoiceEngine
import com.kk.shurufa.voice.VoiceText

/** Only final sentences reach the editor. A cancelled preview never consumes a selection. */
class VoiceFeature(private val host: Host, private val translate: TranslateService) {
    private val prefs get() = host.prefs
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: VoiceEngine? = null
    private lateinit var view: VoicePanel
    private var langPick: String? = null
    private var translating = false
    private var spoke = false
    private var lastUndo: (() -> Boolean)? = null
    private var active = false
    private var fallback = false
    private var generation = 0
    private val pending = ArrayDeque<String>()
    private val release = Runnable { recognizer?.releaseModels() }
    private val goBack = Runnable {
        if (active && host.panel == Panel.VOICE && recognizer?.state == VoiceEngine.State.IDLE &&
            spoke && pending.isEmpty() && prefs.voiceReturn) host.show(Panel.LETTERS)
    }

    fun build(): View {
        view = VoicePanel(host.context, prefs).apply {
            theme = host.kbTheme
            onFeedback = { host.haptics.play(HapticEvent.FUNCTION) }
            onMic = { tapMic() }
            onCancel = { cancelCurrent() }
            onLanguage = {
                if (mayChange()) {
                    val order = listOf("zh", "en", "ru", "auto")
                    langPick = order[(order.indexOf(lang()) + 1) % order.size]
                    restartIfListening()
                }
            }
            onMode = {
                if (host.voiceLocalOnly) host.notice("此输入框仅支持离线听写")
                else if (mayChange()) {
                    translating = !translating
                    if (translating && translate.engine != "mlkit") host.notice("翻译文字会发送到 " + translate.engineName())
                    syncChips()
                }
            }
            onUndo = { undo() }
            onEngine = { e ->
                if (!host.voiceLocalOnly && e != prefs.voiceEngine && mayChange()) {
                    prefs.put(Prefs.VOICE_ENGINE, e)
                    restartIfListening()
                }
            }
            onDelete = { repeat ->
                lastUndo = null
                canUndo = false
                handler.removeCallbacks(goBack)
                if (host.editor.deleteBackward() || !repeat)
                    host.haptics.play(if (repeat) HapticEvent.REPEAT else HapticEvent.BACKSPACE)
            }
        }
        return view
    }

    private fun mayChange(): Boolean {
        if (pending.isEmpty() && recognizer?.state != VoiceEngine.State.RECOGNIZING) return true
        host.notice("等这句写完，或点取消")
        return false
    }

    private fun restartIfListening() {
        val restart = recognizer?.state in listOf(VoiceEngine.State.LISTENING, VoiceEngine.State.LOADING)
        if (restart) cancelCurrent()
        fallback = false
        syncChips()
        if (restart) begin(false) else if (!host.editor.secret) ready(false)
    }

    private fun lang(): String = langPick ?: prefs.voiceLang.let {
        if (it == "follow") (if (host.isZh) "zh" else host.language.takeIf { l -> l == "ru" || l == "en" } ?: "zh") else it
    }

    private fun syncChips() {
        val local = host.voiceLocalOnly
        if (local) translating = false
        val offline = PickList.Item(VoiceEngine.LOCAL, "本机离线", "SenseVoice · Whisper")
        view.engines = if (local) listOf(offline) else listOf(offline,
            PickList.Item(VoiceEngine.SYSTEM, "系统识别", "可能联网")) + aiItems(prefs, Llm.speechTargets(prefs))
        val cur = when {
            local || fallback -> VoiceEngine.LOCAL
            prefs.voiceEngine == VoiceEngine.SYSTEM -> VoiceEngine.SYSTEM
            else -> Llm.resolveSpeech(prefs, prefs.voiceEngine) ?: VoiceEngine.LOCAL
        }
        view.engine = cur
        view.engineName = when (cur) {
            VoiceEngine.SYSTEM -> "系统识别"
            VoiceEngine.LOCAL -> if (local) "仅本机" else "本机离线"
            else -> "联网 · " + Llm.provider(Llm.targetId(cur)).title
        }
        view.language = when (lang()) { "zh" -> "中文"; "en" -> "English"; "ru" -> "Русский"; else -> "自动" }
        view.translating = translating
        view.mode = if (translating) (if (translate.engine == "mlkit") "译成" else "网译") +
            TranslateService.name(prefs.translateTarget) else "转文字"
    }

    private fun engine(): VoiceEngine = recognizer ?: VoiceEngine(host.context, prefs).also { e ->
        recognizer = e
        e.listener = object : VoiceEngine.Listener {
            override fun onLevel(level: Float) { if (active) view.setLevel(level) }
            override fun onPartial(text: String) {
                if (active && !host.editor.secret && pending.isEmpty()) view.partial = text
            }
            override fun onSegment(text: String, pauseMs: Long) = onSentence(text)
            override fun onState(state: VoiceEngine.State, detail: String) {
                if (active) onEngineState(state, detail)
            }
            override fun onFallback(detail: String) {
                if (!active) return
                fallback = true
                syncChips()
                host.notice(detail)
            }
        }
    }

    private fun onEngineState(state: VoiceEngine.State, detail: String) {
        val finishing = state == VoiceEngine.State.IDLE || state == VoiceEngine.State.ERROR
        if (finishing && pending.isNotEmpty()) {
            if (detail.isNotEmpty()) host.notice(detail)
            view.look = VoicePanel.Look.WORKING
            view.status = "正在翻译"
            view.partial = ""
            return
        }
        view.look = when (state) {
            VoiceEngine.State.LISTENING -> VoicePanel.Look.LISTENING
            VoiceEngine.State.LOADING -> VoicePanel.Look.LOADING
            VoiceEngine.State.RECOGNIZING -> VoicePanel.Look.WORKING
            else -> VoicePanel.Look.READY
        }
        view.status = when (state) {
            VoiceEngine.State.LISTENING -> "正在听 · 轻点结束"
            VoiceEngine.State.LOADING -> "正在打开麦克风"
            VoiceEngine.State.RECOGNIZING -> "正在识别"
            else -> detail.ifEmpty { if (spoke) "轻点继续说" else "轻点开始说话" }
        }
        if (finishing) {
            view.partial = ""
            if (state == VoiceEngine.State.IDLE && prefs.voiceReturn && spoke) handler.postDelayed(goBack, 650)
        }
        if (state == VoiceEngine.State.LISTENING) host.haptics.play(HapticEvent.GESTURE)
    }

    fun onOpened() {
        active = true
        handler.removeCallbacks(release)
        lastUndo = null
        view.canUndo = false
        spoke = false
        begin(false)
    }

    private fun ready(request: Boolean): Boolean {
        view.look = VoicePanel.Look.READY
        when {
            host.editor.secret -> view.status = "密码框已停用语音"
            !PermissionActivity.granted(host.context) -> {
                view.status = "点按麦克风，允许录音"
                if (request) PermissionActivity.request(host.context)
            }
            !engine().modelReady(lang(), host.voiceLocalOnly) -> {
                view.look = VoicePanel.Look.NEED_MODEL
                view.status = "点按麦克风，选择离线模型"
                if (request) host.openSettings("voice")
            }
            else -> { view.status = "轻点开始说话"; return true }
        }
        return false
    }

    private fun begin(request: Boolean) {
        generation++
        active = true
        handler.removeCallbacks(release)
        handler.removeCallbacks(goBack)
        fallback = false
        syncChips()
        view.partial = ""
        if (!ready(request)) return
        host.finishComposing()
        onEngineState(VoiceEngine.State.LOADING, "")
        engine().start(lang(), host.voiceLocalOnly)
    }

    private fun cancelCurrent() {
        generation++
        handler.removeCallbacks(goBack)
        if (pending.isNotEmpty()) { pending.clear(); translate.cancel() }
        recognizer?.cancel()
        view.partial = ""
        view.look = VoicePanel.Look.READY
        view.status = "已取消 · 轻点重新开始"
        spoke = false
    }

    fun onClosed() {
        active = false
        dismissPicker()
        if (::view.isInitialized) cancelCurrent()
        lastUndo = null
        if (::view.isInitialized) view.canUndo = false
        translating = false
        handler.removeCallbacks(release)
        if (recognizer != null) handler.postDelayed(release, if (prefs.powerSave()) 5_000L else 60_000L)
    }

    fun dismissPicker(): Boolean = ::view.isInitialized && view.dismissPicker()

    fun trimMemory() {
        val e = recognizer ?: return
        if (e.state == VoiceEngine.State.IDLE || e.state == VoiceEngine.State.ERROR) {
            handler.removeCallbacks(release)
            e.releaseModels()
        }
    }

    fun destroy() {
        onClosed()
        handler.removeCallbacks(release)
        recognizer?.release()
        recognizer = null
    }

    private fun tapMic() {
        when (recognizer?.state) {
            VoiceEngine.State.LISTENING -> recognizer?.stop()
            VoiceEngine.State.LOADING, VoiceEngine.State.RECOGNIZING -> Unit
            else -> if (pending.isEmpty()) begin(true)
        }
    }

    private fun onSentence(text: String) {
        if (!active || host.panel != Panel.VOICE || host.editor.secret) return
        view.partial = ""
        if (text.isBlank()) return
        if (!translating || host.voiceLocalOnly) return insert(text)
        pending.addLast(text)
        if (pending.size == 1) translateNext()
    }

    /** TranslateService cancels its previous request when another starts. Drain in recording order. */
    private fun translateNext() {
        val at = generation
        val original = pending.first()
        view.partial = original
        translate.translate(original, lang(), prefs.translateTarget) { r ->
            if (!active || at != generation || host.panel != Panel.VOICE || host.voiceLocalOnly) return@translate
            pending.removeFirst()
            val out = r.getOrNull()?.takeIf { it.isNotBlank() }
            if (out == null) host.notice("翻译失败，已保留原文")
            insert(out ?: original)
            if (pending.isNotEmpty()) translateNext()
            else recognizer?.state?.let { if (it == VoiceEngine.State.IDLE || it == VoiceEngine.State.ERROR) onEngineState(it, "") }
        }
    }

    private fun insert(text: String) {
        val edit = VoiceText.format(text, host.editor.textBefore(4), spoke, prefs.voicePunct, prefs.voicePangu, prefs.voiceFillers)
        view.partial = ""
        if (edit.insert.isBlank()) return
        if (!host.editor.commitVoice(edit.deleteBefore, edit.insert)) return host.notice("输入框没有接受这句话")
        lastUndo = host.editor.toolUndo()
        spoke = true
        view.canUndo = lastUndo != null
    }

    private fun undo() {
        handler.removeCallbacks(goBack)
        val restore = lastUndo ?: return
        lastUndo = null
        view.canUndo = false
        if (restore()) { spoke = false; host.haptics.play(HapticEvent.GESTURE) }
        else host.notice("光标或内容已变，已保留当前文字")
    }
}
