package com.kk.shurufa.ime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import com.kk.shurufa.Prefs
import com.kk.shurufa.keyboard.chatBody
import com.kk.shurufa.keyboard.chatDisplayText
import com.kk.shurufa.keyboard.Motion
import com.kk.shurufa.keyboard.PickList
import com.kk.shurufa.keyboard.TranslateStrip
import com.kk.shurufa.online.AiWriter
import com.kk.shurufa.online.Llm
import com.kk.shurufa.online.TranslateService
import com.kk.shurufa.said

/**
 * 小K's strip, above the bar, in one of three ways (chosen on 小K's page, or in the strip's own
 * list): 翻译 (the text typed or brought in is translated as it is typed), 改写 (the text of the
 * field, or the selection, comes in; one of the ways of rewriting it, or an instruction, runs on
 * it) and 聊天 (what is typed is said to 小K). The keyboard types into the strip's text; ↵ does
 * what the strip is for: 上屏 the translation, run the rewrite (or use its answer), send.
 */
class TranslateFeature(private val host: Host, private val service: TranslateService) {
    private val prefs get() = host.prefs
    private val handler = Handler(Looper.getMainLooper())
    private val run = Runnable { translate() }
    /** The AI side (改写 and 聊天), set by the input method. */
    lateinit var ai: AiFeature

    /** "translate", "rewrite" or "chat"; [nextMode] is taken when the strip opens. */
    var mode = "translate"; private set
    var nextMode = "translate"

    private var to = "en"
    private var from = "auto"
    private enum class Source { SELECTION, FIELD, BEFORE_CARET }
    private data class Origin(val text: String, val source: Source, val range: Pair<Int, Int>?)
    private var origin: Origin? = null
    private val fromSelection get() = origin?.source == Source.SELECTION
    private var result = ""
    private var chatSession = 0
    private var composingSource = false
    private data class Draft(val text: String, val caret: Int = -1, val origin: Origin? = null)
    private val drafts = mutableMapOf<String, Draft>()

    lateinit var strip: TranslateStrip
        private set

    fun build(): View {
        strip = TranslateStrip(host.context, prefs).apply {
            theme = host.kbTheme
            visibility = View.GONE
            onFeedback = { host.haptics.play(HapticEvent.FUNCTION) }
            onClose = { host.closeSink() }
            onButton = { b -> button(b) }
            onClear = { clear() }
            onCaret = { off -> host.queryCaret = if (off >= host.query.length) -1 else off; sync() }
            onInsert = {
                val (t, original) = insertable()
                if (t.isNotEmpty()) {
                    host.resetQueryUndo()
                    origin = original
                    host.queryCaret = -1; host.query.setLength(0); host.query.append(t); sync()
                }
            }
            onSwap = {
                val src = sourceLanguage(host.query.toString())
                from = to; to = src
                sync()
            }
            onPick = { which, value -> if (which == "engine") pickEngine(value) else pickMenu(value) }
            onEngine = {
                if (engines.isEmpty()) host.openSettings("ai") else sync()
            }
            marks = { s -> ai.marked(s, rewriteBase) }
        }
        return strip
    }

    /** The strip opened: [selection] (if any) is the text, shown right away. */
    fun onOpened(selection: String?) {
        mode = nextMode
        nextMode = "translate"
        chatSession++
        composingSource = false
        drafts.clear()
        // what is said to 小K starts empty
        val selection = if (mode == "chat") { host.queryCaret = -1; host.query.setLength(0); null } else selection
        to = prefs.translateTarget
        from = "auto"
        origin = selection?.let { Origin(it, Source.SELECTION, host.editor.selection()) }
        custom = false
        resetTranslation()
        resetRewrite()
        result = ""; status = ""
        // each time it opens it starts empty: what is in the field (or was copied) is a tap away, 一键插入
        strip.visibility = View.VISIBLE
        if (Motion.on(prefs)) {
            strip.animate().cancel()
            strip.alpha = 0f; strip.translationY = strip.resources.displayMetrics.density * 24
            strip.animate().alpha(1f).translationY(0f).setDuration(Motion.dur(prefs, Motion.PANEL))
                .setInterpolator(Motion.ENTER).withLayer().start()
        }
        strip.switched()
        sync()
    }

    fun onClosed() {
        drafts.clear()
        chatSession++
        resetTranslation()
        // a rewrite stops with its strip; 小K goes on answering (the conversation keeps it)
        resetRewrite()
        if (!::strip.isInitialized || strip.visibility != View.VISIBLE) return
        strip.closeLists()
        if (Motion.on(prefs)) {
            // it sinks away rather than vanishing
            strip.animate().cancel()
            strip.animate().alpha(0f).translationY(strip.resources.displayMetrics.density * 16).setDuration(Motion.dur(prefs, 160))
                .setInterpolator(Motion.EXIT).withLayer().withEndAction { strip.visibility = View.GONE; strip.alpha = 1f; strip.translationY = 0f }.start()
        } else strip.visibility = View.GONE
    }

    /** ✕ in the text line: the text, the answer and where they came from go; the strip stays open. */
    private fun clear() {
        if (custom) { leaveSay(); sync(); host.syncBar(); return }
        resetTranslation()
        resetRewrite()
        host.resetQueryUndo()
        host.queryCaret = -1; host.query.setLength(0)
        result = ""; status = ""
        origin = null
        host.haptics.play(HapticEvent.OPTION)
        sync(); host.syncBar()
    }

    /** Another way, from the strip's list: the text stays, the answer goes. */
    fun switchTo(m: String) {
        if (m == mode) return
        host.finishComposing()
        if (custom) leaveSay()
        val draft = Draft(host.query.toString(), host.queryCaret, origin)
        drafts[mode] = draft
        // Carry the source over on the first translation ↔ rewrite switch only.
        // Chat never supplies either tool's input and never inherits an app selection.
        val next = drafts[m] ?: when (m) {
            "translate" -> drafts["rewrite"]
            "rewrite" -> drafts["translate"]
            else -> null
        } ?: Draft("")
        resetTranslation()
        resetRewrite()
        host.resetQueryUndo()
        chatSession++
        mode = m
        result = ""; status = ""
        origin = next.origin
        host.queryCaret = next.caret
        host.query.setLength(0); host.query.append(next.text)
        strip.switched()
        host.haptics.play(HapticEvent.OPTION)
        sync()
        host.syncBar()
    }

    fun back(): Boolean {
        if (strip.closeLists() || strip.collapseAnswer()) return true
        if (!custom) return false
        leaveSay()
        host.syncBar()
        return true
    }

    // ---- the two lists at the top left: what it does, and how ----

    private fun modeItems() = listOf("rewrite" to "改写", "translate" to "翻译", "chat" to "聊天")
        .map { (m, n) -> PickList.Item("mode:$m", n, if (m == mode) "当前" else "") }

    private fun optItems(): List<PickList.Item> = when (mode) {
        "translate" -> TranslateService.LANGS.map { (id, name) -> PickList.Item("to:$id", "译成 $name") } +
            (listOf("auto" to "自动识别") + TranslateService.LANGS).map { (id, name) -> PickList.Item("from:$id", "原文：$name", if (id == from) "当前" else "") }
        "rewrite" -> AiWriter.base(prefs.kayBaseActions).map { PickList.Item("act:${it.id}", it.title) } +
            prefs.kayCustomActions.map { PickList.Item("ins:$it", it, "我的") } +
            PickList.Item("custom", "✎ 我来说")
        else -> buildList {
            add(PickList.Item("all", "查看完整对话"))
            if (!ai.chatBusy && ai.lastAnswer().isNotBlank()) add(PickList.Item("raw", "复制原始回复", "含格式"))
            add(PickList.Item("line", "今日一言"))
            add(PickList.Item("clear", "清空对话"))
        }
    }

    private fun pickMenu(id: String) {
        when {
            id.startsWith("mode:") -> switchTo(id.removePrefix("mode:"))
            id.startsWith("to:") -> { to = id.removePrefix("to:"); prefs.put(Prefs.TRANSLATE_TARGET, to); sync() }
            id.startsWith("from:") -> { from = id.removePrefix("from:"); sync() }
            id.startsWith("act:") -> {
                prefs.put(Prefs.KAY_REWRITE, id.removePrefix("act:"))
                if (custom) leaveSay()
                host.haptics.play(HapticEvent.OPTION); sync()
            }
            id == "custom" -> { enterSay(); sync(); host.syncBar() }
            id.startsWith("ins:") -> {
                prefs.put(Prefs.KAY_REWRITE, id)
                if (custom) leaveSay()
                host.haptics.play(HapticEvent.OPTION); sync()
            }
            id.startsWith("del:ins:") -> {
                // ✕ on one of 我的: it is gone; the strip goes back to the first rewrite if it was the one in use
                val said = id.removePrefix("del:ins:")
                prefs.put(Prefs.KAY_CUSTOM_ACTIONS, prefs.kayCustomActions.filter { it != said }.joinToString("\n"))
                if (prefs.kayRewrite == "ins:$said") prefs.put(Prefs.KAY_REWRITE, AiWriter.base(prefs.kayBaseActions).firstOrNull()?.id ?: "polish")
                host.haptics.play(HapticEvent.OPTION); sync()
            }
            id == "line" -> { ai.recallLine(); status = ""; sync() }
            id == "raw" -> button("raw")
            id == "all" -> readConversation()
            id == "clear" -> { ai.forget(); status = ""; sync() }
        }
    }

    /** The full transcript is a detour within this input field. Back or Reply restores the
     * composer, including the caret and drafts in the other tools. Nothing is persisted. */
    private fun readConversation() {
        if (mode != "chat") return
        host.finishComposing()
        val current = Draft(host.query.toString(), host.queryCaret)
        val saved = drafts.toMap()
        ai.showConversation {
            host.openStrip("chat")
            drafts.putAll(saved)
            host.query.append(current.text)
            host.queryCaret = current.caret
            host.syncBar()
        }
    }

    private fun pickEngine(value: String) {
        if (mode == "translate") prefs.put(Prefs.TRANSLATE_ENGINE, value) else prefs.put(Prefs.AI_PROVIDER, value)
        sync()
    }

    // ---- what the strip shows ----

    /**
     * ✎ 我来说: the keyboard types a new way of rewriting into the text line (the text waits
     * aside); ↵ makes it the way the strip rewrites from now on, until another is picked, and
     * keeps it among 我自己的改法 (settings). ✕ goes back without it.
     */
    private var custom = false
    private var customText = ""
    private var customCaret = -1

    private fun enterSay() {
        if (custom) return
        customText = host.query.toString()
        customCaret = host.queryCaret
        resetRewrite()
        host.resetQueryUndo()
        custom = true; status = ""
        host.queryCaret = -1; host.query.setLength(0)
    }

    /** Back to the text, as it was. */
    private fun leaveSay() {
        custom = false
        host.resetQueryUndo()
        host.queryCaret = customCaret; host.query.setLength(0); host.query.append(customText)
        resetRewrite()
    }

    /** ↵ on a new way: it is the way from now on, and is kept. */
    private fun confirmSay() {
        val said = host.query.toString().trim()
        if (said.isEmpty()) { leaveSay(); sync(); return }
        val mine = prefs.kayCustomActions.filter { it != said }
        prefs.put(Prefs.KAY_CUSTOM_ACTIONS, (listOf(said) + mine).take(20).joinToString("\n"))
        prefs.put(Prefs.KAY_REWRITE, "ins:$said")
        leaveSay()
        host.haptics.play(HapticEvent.OPTION)
        sync(); host.syncBar()
    }

    private var rewriteBase: String? = null
    private var status = ""

    private fun rewriteAction(): AiWriter.Action {
        val id = prefs.kayRewrite
        if (id.startsWith("ins:")) return AiWriter.custom(id.removePrefix("ins:")).let { AiWriter.Action("custom", id.removePrefix("ins:"), "改写", it.instruction, true) }
        val base = AiWriter.base(prefs.kayBaseActions)
        return base.firstOrNull { it.id == id } ?: base.firstOrNull() ?: AiWriter.ACTIONS.first()
    }

    // Keep both ends of a translation visible even when the keyboard is only 320 dp wide.
    private fun shortLanguage(id: String) = when (id) {
        "zh" -> "中"
        "en" -> "英"
        "ru" -> "俄"
        "ja" -> "日"
        "ko" -> "韩"
        "fr" -> "法"
        "de" -> "德"
        "es" -> "西"
        else -> TranslateService.name(id)
    }

    /** Updates the strip; a changed text is translated after a short pause in typing. */
    fun sync(composing: Boolean = composingSource) {
        if (host.sink != Sink.TRANSLATE) return
        composingSource = composing
        if (composing) commitWhenReady = null
        val q = host.query.toString()
        val st = strip
        st.mode = mode
        st.caret = host.queryCaret
        st.modeItems = modeItems()
        st.optItems = optItems()
        val aiTarget = Llm.resolve(prefs, prefs.aiProvider)
        when (mode) {
            "translate" -> {
                val src = sourceLanguage(q)
                val fromName = if (from == "auto" && q.isBlank()) "自动" else shortLanguage(src)
                st.modeLabel = "翻译"
                st.optLabel = "$fromName → ${shortLanguage(to)}"
                st.showSwap = true
                st.optCurrent = "to:$to"
                st.engineName = service.engineName()
                st.engine = service.engine
                st.engines = listOf(PickList.Item("mlkit", "离线翻译", "ML Kit")) + aiItems(prefs, Llm.targets(prefs))
                st.placeholder = "输入要翻译的文字"; st.resultHint = "译文会显示在这里"; st.busyText = "翻译中…"
                st.source = q; st.sourceTag = ""
                if (q.isEmpty()) origin = null
                st.insertable = if (q.isEmpty() && !fromSelection) insertable().first else ""
                val request = translationKey(q)
                syncTranslation(request)
                val fresh = request != null && translationFor == request
                st.result = if (fresh) result else translationPartial
                st.busy = request != null && !fresh
                st.status = status
                st.action = if (fresh && result.isNotEmpty() && !composing) "commit" to destinationLabel() else null
            }
            "rewrite" -> {
                val a = rewriteAction()
                st.modeLabel = "改写"
                st.optLabel = if (custom) "✎ 我来说" else a.title.let { if (it.length > 8) it.take(8) + "…" else it }
                st.showSwap = false
                st.optCurrent = if (custom) "custom" else if (prefs.kayRewrite.startsWith("ins:")) prefs.kayRewrite else "act:${a.id}"
                aiHeader(st, aiTarget)
                st.source = q
                if (custom) {
                    st.placeholder = "说一句新的改法，比如「语气软一点」"
                    st.sourceTag = ""
                    st.insertable = ""
                } else {
                    st.placeholder = "要改的文字"; st.sourceTag = ""
                    st.insertable = if (q.isEmpty() && !fromSelection) insertable().first else ""
                }
                st.busyText = "${if (custom) "改写" else a.title}中…"
                st.resultHint = when {
                    aiTarget == null -> "先在设置里添加 AI 服务"
                    custom -> "回车确定，之后一直按这句改"
                    else -> "改好的文字会显示在这里"
                }
                // like 翻译: the text as it is now is rewritten once typing pauses
                if (q.isEmpty() && !custom) origin = null
                val request = rewriteKey(q, aiTarget)
                syncRewrite(request)
                val fresh = request != null && rewriteFor == request
                st.result = if (fresh) result else rewritePartial
                st.busy = request != null && !fresh
                st.status = status
                st.action = when {
                    aiTarget == null -> "setup" to "去设置"
                    custom -> null
                    result.isNotEmpty() && fresh && !composing -> "apply" to destinationLabel()
                    else -> null
                }
            }
            else -> {
                st.modeLabel = "聊天"
                st.optLabel = ai.kayName
                st.showSwap = false
                st.optCurrent = ""
                aiHeader(st, aiTarget)
                if (aiTarget != null) st.engineName = Llm.provider(Llm.targetId(aiTarget)).title
                st.source = q; st.sourceTag = ""; st.insertable = ""
                st.placeholder = "给${ai.kayName}发消息"
                st.chatName = ai.kayName
                st.chatSendLabel = when {
                    aiTarget == null -> "去设置"
                    ai.kayName.length <= 4 -> "发给${ai.kayName}"
                    else -> "发给助手"
                }
                st.chatSendEnabled = aiTarget == null || (!ai.chatBusy && (q.isNotBlank() || composing))
                st.showChat(ai.chatMessages(), ai.chatExchange)
                st.busyText = "${ai.kayName}在想…"
                st.resultHint = if (aiTarget == null) "添加 AI 服务后即可聊天" else ""
                val answer = ai.chatAnswer().takeIf { status.isEmpty() }.orEmpty()
                st.result = answer; st.busy = ai.chatBusy; st.status = status
                st.action = if (answer.isNotEmpty() && !ai.chatBusy && !composing) "insert" to "插入正文" else null
            }
        }
        st.refresh()
    }

    private fun aiHeader(st: TranslateStrip, t: String?) {
        st.engineName = if (t == null) "未设置" else Llm.targetName(prefs, t)
        st.engines = aiItems(prefs, Llm.targets(prefs))
        st.engine = t.orEmpty()
    }

    /** ↵: what the strip is for. */
    fun enterLabel(): String = when (mode) {
        "chat" -> "发送给${ai.kayName}"
        "rewrite" -> if (custom) "确定改法" else "改写或上屏"
        else -> "译文上屏"
    }

    fun enter() = when (mode) {
        "translate" -> commit()
        "rewrite" -> if (custom) confirmSay() else applyOrAsk()
        else -> send()
    }

    private fun button(b: String) {
        when (b) {
            "send" -> if (mode == "chat") {
                if (Llm.resolve(prefs, prefs.aiProvider) == null) host.openSettings("ai")
                else { host.finishComposing(); send() }
            }
            "commit" -> commit(whileWaiting = false)
            "apply" -> {
                host.finishComposing()
                val key = rewriteKey(host.query.toString())
                if (key != null && key == rewriteFor && result.isNotEmpty()) writeResult(result)
            }
            "insert" -> if (mode == "chat" && !ai.chatBusy && status.isEmpty()) {
                if (!composingSource) plainAnswer().takeIf { it.isNotBlank() }?.let { writeResult(it) }
            }
            "copy", "raw" -> {
                val t = when {
                    mode != "chat" -> result.takeIf { strip.action?.first in setOf("apply", "commit") }.orEmpty()
                    ai.chatBusy -> ""
                    b == "raw" -> ai.lastAnswer()
                    status.isEmpty() -> plainAnswer()
                    else -> ""
                }
                if (t.isEmpty()) return
                (host.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("AI", t))
                host.notice("已复制")
            }
            "all" -> readConversation()
            "setup" -> host.openSettings("ai")
        }
    }

    private fun plainAnswer() = chatDisplayText(chatBody(ai.lastAnswer())).toString()

    // ---- 改写 ----

    private data class Rewrite(val text: String, val target: String, val action: AiWriter.Action)
    private val rewriteRun = Runnable { rewrite() }
    private val rewriteCache = object : LinkedHashMap<Rewrite, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Rewrite, String>?) = size > 24
    }
    private var rewriteRequest: Rewrite? = null
    private var rewriteStarted = false
    private var rewriteFor: Rewrite? = null
    private var rewritePartial = ""

    private fun rewriteKey(q: String, target: String? = Llm.resolve(prefs, prefs.aiProvider)): Rewrite? =
        if (mode == "rewrite" && !custom && q.isNotBlank() && target != null) Rewrite(q, target, rewriteAction()) else null

    private fun resetRewrite() {
        handler.removeCallbacks(rewriteRun)
        if (rewriteStarted) ai.cancelRewrite()
        rewriteRequest = null; rewriteFor = null; rewriteStarted = false; rewritePartial = ""; rewriteBase = null
    }

    private fun syncRewrite(next: Rewrite?) {
        if (next == rewriteRequest) return
        resetRewrite()
        rewriteRequest = next
        result = ""; status = ""
        if (next == null) return
        rewriteBase = next.text.takeIf { next.action.diff }
        val cached = rewriteCache[next]
        if (cached == null) {
            handler.postDelayed(rewriteRun, if (next.text == origin?.text) 150L else prefs.translatePauseMs.toLong())
        } else {
            rewriteFor = next
            result = cached
        }
    }

    private fun applyOrAsk() {
        val request = rewriteKey(host.query.toString())
        if (request == null) {
            if (host.query.isBlank()) status = "没有要改的文字，先输入或点「一键插入」"
            sync()
            return
        }
        syncRewrite(request)
        if (rewriteFor == request && result.isNotEmpty()) { writeResult(result); return }
        handler.removeCallbacks(rewriteRun)
        rewrite()
    }

    private fun rewrite() {
        val request = rewriteRequest ?: return
        if (host.sink != Sink.TRANSLATE || request != rewriteKey(host.query.toString()) || rewriteStarted) return
        rewriteStarted = true
        rewriteFor = null; status = ""; result = ""; rewritePartial = ""
        sync()
        ai.rewrite(request.action, request.text,
            onText = { partial ->
                if (host.sink == Sink.TRANSLATE && request == rewriteRequest && request == rewriteKey(host.query.toString())) {
                    rewritePartial = partial
                    sync()
                }
            },
            onDone = { response ->
                if (host.sink != Sink.TRANSLATE || request != rewriteRequest || request != rewriteKey(host.query.toString())) return@rewrite
                rewriteStarted = false
                rewriteFor = request
                rewritePartial = ""
                response.onSuccess {
                    result = it
                    if (it.isNotBlank()) rewriteCache[request] = it else status = "没有收到改写结果"
                }.onFailure { status = it.said("改写失败") }
                sync()
            })
    }

    // ---- 聊天 ----

    private fun send() {
        val draft = host.query.toString()
        val said = draft.trim()
        if (said.isEmpty() || ai.chatBusy) return
        if (Llm.resolve(prefs, prefs.aiProvider) == null) {
            status = "先在设置里添加 AI 服务"
            sync()
            return
        }
        val session = chatSession
        val caret = host.queryCaret
        host.resetQueryUndo()
        host.queryCaret = -1; host.query.setLength(0)
        status = ""
        fun chatIsOpen() = host.sink == Sink.TRANSLATE && mode == "chat"
        ai.chat(said,
            onText = { if (chatIsOpen()) sync() },
            onDone = { response ->
                if (chatIsOpen()) {
                    if (session == chatSession) response.onFailure {
                        status = it.said("没连上")
                        if (host.query.isEmpty()) { host.query.append(draft); host.queryCaret = caret }
                    }
                    host.syncBar()
                }
            })
        host.syncBar()
    }

    // ---- 翻译 ----

    private data class Translation(val text: String, val source: String, val target: String, val engine: String)
    private val cache = object : LinkedHashMap<Translation, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Translation, String>?) = size > 40
    }
    private var translationRequest: Translation? = null
    private var translationStarted = false
    private var translationFor: Translation? = null
    private var translationPartial = ""
    private var commitWhenReady: Translation? = null

    private fun sourceLanguage(q: String): String = when {
        from != "auto" -> from
        q.isBlank() -> if (to == "en") "zh" else "en"
        else -> TranslateService.guess(q)
    }

    private fun translationKey(q: String): Translation? = if (mode == "translate" && q.isNotBlank())
        Translation(q, sourceLanguage(q), to, service.engine) else null

    private fun resetTranslation() {
        handler.removeCallbacks(run)
        if (translationStarted) service.cancel()
        translationRequest = null; translationFor = null; translationStarted = false
        translationPartial = ""; commitWhenReady = null
    }

    private fun syncTranslation(next: Translation?) {
        if (next == translationRequest) return
        resetTranslation()
        translationRequest = next
        result = ""; status = ""
        if (next == null) return
        val cached = cache[next]
        if (cached != null) {
            translationFor = next
            result = cached
        } else {
            val delay = when {
                fromSelection || next.source == next.target -> 0L
                next.engine == "mlkit" -> 400L
                next.text.trimEnd().lastOrNull()?.let { it in "。！？!?…\n" } == true -> 150L
                else -> prefs.translatePauseMs.toLong()
            }
            handler.postDelayed(run, delay)
        }
    }

    private fun translate() {
        val request = translationRequest ?: return
        if (host.sink != Sink.TRANSLATE || request != translationKey(host.query.toString()) || translationStarted) return
        translationStarted = true
        translationFor = null; translationPartial = ""; result = ""; status = ""
        sync()
        service.translate(request.text, request.source, request.target, onPartial = { partial ->
            if (host.sink == Sink.TRANSLATE && request == translationRequest && request == translationKey(host.query.toString())) {
                translationPartial = partial
                sync()
            }
        }) { response ->
            if (host.sink != Sink.TRANSLATE || request != translationRequest || request != translationKey(host.query.toString())) return@translate
            translationStarted = false
            translationFor = request
            translationPartial = ""
            val shouldCommit = commitWhenReady == request
            commitWhenReady = null
            response.onSuccess {
                result = it
                if (it.isNotBlank()) cache[request] = it else status = "没有收到译文"
            }.onFailure { status = it.said("翻译失败") }
            sync()
            if (shouldCommit && result.isNotBlank()) writeResult(result)
        }
    }

    /** Enter can submit an unfinished translation; a visible result button only uses a ready result. */
    private fun commit(whileWaiting: Boolean = true) {
        host.finishComposing()
        val request = translationKey(host.query.toString()) ?: return
        syncTranslation(request)
        if (translationFor == request && result.isNotBlank()) { writeResult(result); return }
        if (!whileWaiting) return
        commitWhenReady = request
        handler.removeCallbacks(run)
        translate()
    }

    /** Clipboard text is independent of the app field. A field capture records what can be replaced. */
    private fun insertable(): Pair<String, Origin?> {
        val editor = host.editor
        if (mode == "rewrite") {
            val all = editor.allText()
            if (!all.isNullOrBlank()) return all to Origin(all, Source.FIELD, null)
            val surrounding = editor.textBefore(4000) + editor.textAfter(4000)
            if (surrounding.isNotBlank()) return surrounding to null
        }
        val cm = host.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val item = runCatching { cm.primaryClip?.getItemAt(0)?.text }.getOrNull()
        if (item != null && item.length <= 2000) {
            val clip = item.toString().trim()
            if (clip.isNotEmpty()) return clip to null
        }
        val raw = editor.textBefore(500)
        return raw.trim() to Origin(raw, Source.BEFORE_CARET, editor.selection())
    }

    private fun destinationLabel() = when {
        origin != null -> "替换原文"
        mode == "translate" -> "插入译文"
        else -> "插入正文"
    }

    private fun writeResult(text: String) {
        val editor = host.editor
        val original = origin
        if (original != null) {
            val matches = when (original.source) {
                Source.SELECTION -> editor.selectedText() == original.text
                Source.FIELD -> editor.allText() == original.text
                Source.BEFORE_CARET -> editor.matchesBefore(original.text) && editor.selectedText().isNullOrEmpty()
            }
            if (!matches || (original.range != null && original.range != editor.selection())) {
                origin = null
                host.notice("原文已变，确认位置后可再点插入")
                sync()
                return
            }
        }
        val written = when (original?.source) {
            Source.SELECTION -> editor.replaceMatched(text, original.text, wholeField = false)
            Source.FIELD -> editor.replaceMatched(text, original.text, wholeField = true)
            Source.BEFORE_CARET -> editor.replaceBefore(original.text.length,
                original.text.takeWhile { it.isWhitespace() } + text + original.text.takeLastWhile { it.isWhitespace() },
                source = TypingStats.Source.AI, expected = original.text)
            null -> editor.insertAfterSelection(text)
        }
        if (written) {
            val label = when {
                original != null -> "已替换原文"
                mode == "translate" -> "已插入译文"
                else -> "已插入正文"
            }
            host.closeSink()
            host.offerToolUndo(label)
        } else host.notice("此处暂时无法写入，结果仍在面板里")
    }

}

/** Services' models as list rows: the short model name, and whose it is. */
internal fun aiItems(prefs: Prefs, targets: List<Pair<String, String>>) = targets.map { (t, _) ->
    PickList.Item(t, Llm.targetName(prefs, t), Llm.provider(Llm.targetId(t)).title)
}
