package com.kk.shurufa.ime

import android.os.Handler
import android.os.Looper
import android.view.View
import com.kk.shurufa.Prefs
import com.kk.shurufa.keyboard.PickList
import com.kk.shurufa.keyboard.VoicePanel
import com.kk.shurufa.online.Llm
import com.kk.shurufa.online.TranslateService
import com.kk.shurufa.voice.Heard
import com.kk.shurufa.voice.PermissionActivity
import com.kk.shurufa.voice.Proofreader
import com.kk.shurufa.voice.Sounds
import com.kk.shurufa.voice.VoiceEngine
import com.kk.shurufa.voice.VoiceText
import java.util.TreeSet
import kotlin.math.abs

/** Only final sentences reach the editor. A cancelled preview never consumes a selection. */
class VoiceFeature(private val host: Host, private val translate: TranslateService) {
    private val prefs get() = host.prefs
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: VoiceEngine? = null
    private lateinit var view: VoicePanel
    private var service = VoiceEngine.LOCAL
    private var translating = false
    private var spoke = false
    private var active = false
    private var fallback = false
    private var generation = 0
    private val pending = ArrayDeque<String>()
    private val release = Runnable { recognizer?.releaseModels() }
    private val goBack = Runnable {
        if (active && host.panel == Panel.VOICE && recognizer?.state == VoiceEngine.State.IDLE &&
            spoke && pending.isEmpty() && prefs.voiceReturn && !view.choosing) host.show(Panel.LETTERS)
    }

    /** 说完自动回到键盘; a character worth a second look gets the time for one. */
    private fun leaveSoon() {
        handler.removeCallbacks(goBack)
        if (prefs.voiceReturn && spoke && recognizer?.state == VoiceEngine.State.IDLE)
            handler.postDelayed(goBack, if (view.line.marks.isEmpty()) 650L else 3_500L)
    }

    // mapped once, when something is first heard; the file's pages are the ones Rime has in memory
    private val grammar by lazy { SentenceGrammar.open(host.context) }
    private val proofreader = Proofreader({ host.voiceMemory }, { grammar }, Sounds { host.readings(it) })

    /**
     * A sentence as it stands in the field: what it took the place of, how to take it back, and
     * what was [heard] for it. That is null when it cannot be looked over: for a translation, and
     * in an editor that does not say what it holds.
     */
    private class Said(var text: String, val replaced: String, val restore: (() -> Boolean)?, val heard: Heard?) {
        /** Where each character of [text] is in what was heard. */
        val at = heard?.let { Heard.align(it.text, text) } ?: IntArray(text.length) { -1 }
        private val doubts = heard?.doubts.orEmpty()
        /** Looked at since, and right as it is. */
        val seen = HashSet<Int>()
        val changed = TreeSet<Int>()
        /** The word last put together of what was changed here. */
        var word = ""
        fun marked(i: Int) = i !in seen && at[i] in doubts
    }
    /** The sentences written since the panel opened, as long as the text still ends with them. */
    private val said = ArrayDeque<Said>()
    private var shown: List<Said> = emptyList()

    fun build(): View {
        view = VoicePanel(host.context, prefs).apply {
            theme = host.kbTheme
            onFeedback = { host.haptics.play(HapticEvent.FUNCTION) }
            onMic = { tapMic() }
            onCancel = { cancelCurrent() }
            onMode = {
                if (host.voiceLocalOnly) host.notice("此输入框仅支持离线听写")
                else if (mayChange()) {
                    translating = !translating
                    if (translating && translate.engine != "mlkit") host.notice("翻译文字会发送到 " + translate.engineName())
                    syncChips()
                }
            }
            onUndo = { undo() }
            overlay = host.overlay
            onTick = { host.haptics.play(HapticEvent.OPTION) }
            onLook = { look(it) }
            onEngine = { e ->
                if (!host.voiceLocalOnly && e != service && mayChange()) {
                    prefs.put(Prefs.VOICE_ENGINE, e)
                    restartIfListening()
                }
            }
            onDelete = { repeat ->
                // this feature's own handler: a view has one of the same name
                this@VoiceFeature.handler.removeCallbacks(goBack)
                if (host.editor.deleteBackward() || !repeat)
                    host.haptics.play(if (repeat) HapticEvent.REPEAT else HapticEvent.BACKSPACE)
                shorten()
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
        if (restart && service != VoiceEngine.SYSTEM) begin(false) else if (!host.editor.secret) ready(false)
    }

    private fun syncChips() {
        val local = host.voiceLocalOnly
        if (local) translating = false
        val ctx = host.context
        val model = com.kk.shurufa.voice.VoiceModels.installed(ctx)
        val stream = com.kk.shurufa.voice.VoiceModels.StreamModel.installed(ctx)
        view.engines = buildList {
            if (VoiceEngine.hasDevice(ctx)) add(PickList.Item(VoiceEngine.DEVICE, "手机离线", "使用设备自带的中文识别"))
            if (!local) add(PickList.Item(VoiceEngine.SYSTEM, "系统识别", "可能联网"))
            add(PickList.Item(VoiceEngine.LOCAL, "中文离线包", if (stream) "X-ASR · 流式" else if (model) "SenseVoice" else "可选 · 169 MB 起"))
            if (!local) addAll(aiItems(prefs, Llm.speechTargets(prefs)))
        }
        service = if (fallback) VoiceEngine.LOCAL else VoiceEngine.selected(ctx, prefs, local)
        view.engine = service
        view.engineName = when (service) {
            VoiceEngine.SYSTEM -> "系统识别"
            VoiceEngine.DEVICE -> "手机离线"
            VoiceEngine.LOCAL -> if (stream) "流式听写" else "中文离线包"
            else -> "联网 · " + Llm.provider(Llm.targetId(service)).title
        }
        view.translating = translating
        view.mode = if (translating) (if (translate.engine == "mlkit") "译成" else "网译") +
            TranslateService.name(prefs.translateTarget) else "转文字"
    }

    private fun engine(): VoiceEngine = recognizer ?: VoiceEngine(host.context, prefs).also { e ->
        recognizer = e
        e.proofreader = proofreader::read
        e.listener = object : VoiceEngine.Listener {
            override fun onLevel(level: Float) { if (active) view.setLevel(level) }
            override fun onPartial(heard: Heard) {
                if (active && !host.editor.secret && pending.isEmpty()) view.preview(heard.text)
            }
            override fun onSegment(heard: Heard, pauseMs: Long) = onSentence(heard)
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
            // something to say about it comes before the sentence that was written
            if (detail.isNotEmpty()) view.line.clear()
            leaveSoon()
        }
        if (state == VoiceEngine.State.LISTENING) host.haptics.play(HapticEvent.GESTURE)
    }

    fun onOpened() {
        active = true
        handler.removeCallbacks(release)
        letGo()
        spoke = false
        host.voiceMemory?.let { Background.run(it::refresh) }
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
            (service == VoiceEngine.LOCAL && !com.kk.shurufa.voice.VoiceModels.installed(host.context)) ||
                (service == VoiceEngine.SYSTEM && !android.speech.SpeechRecognizer.isRecognitionAvailable(host.context)) -> {
                view.look = VoicePanel.Look.NEED_MODEL
                view.status = if (service == VoiceEngine.SYSTEM) "系统识别不可用，点此查看离线包" else "点此查看中文离线包"
                if (request) host.openSettings("voice")
            }
            service == VoiceEngine.SYSTEM && !request -> view.status = "系统识别可能联网 · 轻点开始"
            else -> { view.status = "轻点开始说话"; return true }
        }
        return false
    }

    private fun begin(request: Boolean) {
        generation++
        active = true
        view.closeChoices()
        view.line.clear()
        handler.removeCallbacks(release)
        handler.removeCallbacks(goBack)
        fallback = false
        syncChips()
        view.partial = ""
        if (!ready(request)) return
        host.finishComposing()
        onEngineState(VoiceEngine.State.LOADING, "")
        engine().start(service, host.voiceLocalOnly)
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
        if (::view.isInitialized) { cancelCurrent(); letGo() }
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

    private fun onSentence(heard: Heard) {
        if (!active || host.panel != Panel.VOICE || host.editor.secret) return
        view.partial = ""
        if (heard.text.isBlank()) return
        if (!translating || host.voiceLocalOnly) return insert(heard.text, heard)
        pending.addLast(heard.text)
        if (pending.size == 1) translateNext()
    }

    /** TranslateService cancels its previous request when another starts. Drain in recording order. */
    private fun translateNext() {
        val at = generation
        val original = pending.first()
        view.partial = original
        translate.translate(original, "zh", prefs.translateTarget) { r ->
            if (!active || at != generation || host.panel != Panel.VOICE || host.voiceLocalOnly) return@translate
            pending.removeFirst()
            val out = r.getOrNull()?.takeIf { it.isNotBlank() }
            if (out == null) host.notice("翻译失败，已保留原文")
            insert(out ?: original)
            if (pending.isNotEmpty()) translateNext()
            else recognizer?.state?.let { if (it == VoiceEngine.State.IDLE || it == VoiceEngine.State.ERROR) onEngineState(it, "") }
        }
    }

    private fun insert(text: String, heard: Heard? = null) {
        val edit = VoiceText.format(text, host.editor.textBefore(4), spoke, prefs.voicePunct, prefs.voicePangu, prefs.voiceFillers)
        view.partial = ""
        if (edit.insert.isBlank()) return
        val replaced = host.editor.selectedText().orEmpty()
        // the caret was put elsewhere: what was said before is no longer what the text ends with
        said.lastOrNull()?.let { if (host.editor.textBefore(it.text.length) != it.text) said.clear() }
        if (!host.editor.commitVoice(edit.deleteBefore, edit.insert)) return host.notice("输入框没有接受这句话")
        spoke = true
        val known = host.editor.textBefore(edit.insert.length) == edit.insert
        if (!known) said.clear() else if (said.size == KEPT) said.removeFirst()
        said.addLast(Said(edit.insert, replaced, host.editor.toolUndo(), heard.takeIf { known }))
        show()
        if (view.line.marks.isNotEmpty() && prefs.state.getInt(TOLD, 0) < 2) {
            prefs.state.edit().putInt(TOLD, prefs.state.getInt(TOLD, 0) + 1).apply()
            host.notice("划线的字拿不准，点一下换成别的")
        }
    }

    // ---- looking over what was written ----

    /** The sentences the text ends with, on one line; a translation is not looked over, nor what is before it. */
    private fun show() {
        view.canUndo = said.isNotEmpty() && (said.last().restore != null || said.last().heard != null)
        var length = 0
        shown = said.takeLastWhile { s -> s.heard != null && (length == 0 || length + s.text.length <= LINE).also { length += s.text.length } }
        val marks = HashSet<Int>()
        var from = 0
        for (s in shown) {
            for (i in s.text.indices) if (s.marked(i)) marks += from + i
            from += s.text.length
        }
        if (shown.isEmpty()) view.line.clear() else view.line.set(shown.joinToString("") { it.text }, marks)
        view.lineChanged()
    }

    /** What is on the line is no longer known to be what the text ends with. */
    private fun letGo() {
        said.clear(); shown = emptyList()
        if (::view.isInitialized) { view.canUndo = false; view.closeChoices(); view.line.clear() }
    }

    /** The character [index] of the line was tapped: what else may it be? */
    private fun look(index: Int) {
        var i = index
        val s = shown.firstOrNull { if (i < it.text.length) true else { i -= it.text.length; false } } ?: return
        handler.removeCallbacks(goBack)
        val now = s.text[i]
        val options = LinkedHashSet<Char>()
        val h = s.heard
        val k = s.at[i]
        if (h != null && k >= 0) {
            options += h.text[k]
            h.others[k].orEmpty().take(5).forEach { options += it.char }
        }
        options += host.soundsLike(now)
        options -= now
        view.offer(index, options.toList(), dismissed = { s.seen += i; show(); leaveSoon() }) { c -> change(s, i, c) }
    }

    /** Puts [c] where the sentence has its [i]th character; everything after it is written again as it is. */
    private fun change(s: Said, i: Int, c: Char) {
        val after = said.dropWhile { it !== s }.drop(1)
        val tail = s.text.substring(i) + after.joinToString("") { it.text }
        if (s !in said || !host.editor.replaceBefore(tail.length, c + tail.substring(1), expected = tail)) {
            letGo()
            return host.notice("光标或内容已变，已保留当前文字")
        }
        s.text = s.text.replaceRange(i, i + 1, c.toString())
        s.seen += i
        remember(s, i, c)
        host.haptics.play(HapticEvent.OPTION)
        show()
        leaveSoon()
    }

    /** A character put right is put right by itself the next time; two close together make a word of their own. */
    private fun remember(s: Said, i: Int, c: Char) {
        val memory = host.voiceMemory ?: return
        val h = s.heard ?: return
        val k = s.at[i]
        if (k < 0 || h.raw.length != h.text.length) return
        fun plain(t: String): String = if (prefs.zhTraditional) Opencc.simplified(host.context, t) else t
        val meant = plain(c.toString()).singleOrNull() ?: return
        memory.corrected(h.raw, k, meant)
        if (meant == h.raw[k]) s.changed -= i else s.changed += i
        val near = s.changed.filter { it < s.text.length && abs(it - i) <= 3 && s.text[it] !in "的得地他她它" }
        if (near.size > 1 && near.last() - near.first() < 6) {
            val word = plain(s.text.substring(near.first(), near.last() + 1))
            if (word.all(::isCjk)) {
                if (s.word.isNotEmpty() && s.word in word) memory.forget(s.word)
                memory.typed(word, chosen = true, made = true)
                s.word = word
            }
        }
        memory.save()
    }

    /** The backspace took something off the end: the line keeps what the text still ends with. */
    private fun shorten() {
        val s = said.lastOrNull() ?: return
        val length = s.text.length
        val left = (length - 1 downTo maxOf(0, length - 3)).firstOrNull { it == 0 || host.editor.textBefore(it) == s.text.substring(0, it) }
        when {
            left == null -> return letGo()
            left == 0 -> said.removeLast()
            else -> s.text = s.text.substring(0, left)
        }
        show()
    }

    private fun undo() {
        handler.removeCallbacks(goBack)
        val s = said.lastOrNull() ?: return
        // with a character changed since, the sentence is taken back as it is now
        if (s.restore?.invoke() == true || host.editor.replaceBefore(s.text.length, s.replaced, expected = s.text)) {
            said.removeLast()
            spoke = said.isNotEmpty()
            show()
            host.haptics.play(HapticEvent.GESTURE)
        } else {
            letGo()
            host.notice("光标或内容已变，已保留当前文字")
        }
    }

    private companion object {
        /** Sentences that can be taken back one after another. */
        const val KEPT = 30
        /** Characters on the line at most. */
        const val LINE = 240
        const val TOLD = "voice_marks_told"
    }
}
