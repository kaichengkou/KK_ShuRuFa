package com.kk.shurufa.ime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import com.kk.shurufa.Prefs
import com.kk.shurufa.keyboard.ChatTimeline
import com.kk.shurufa.keyboard.KayStrip
import com.kk.shurufa.keyboard.Motion
import com.kk.shurufa.keyboard.PickList
import com.kk.shurufa.keyboard.StripPage
import com.kk.shurufa.keyboard.StripPage.Act
import com.kk.shurufa.keyboard.StripPage.Choice
import com.kk.shurufa.keyboard.TextDiff
import com.kk.shurufa.keyboard.chatBody
import com.kk.shurufa.keyboard.chatDisplayText
import com.kk.shurufa.online.AiWriter
import com.kk.shurufa.online.Llm
import com.kk.shurufa.online.TranslateService
import com.kk.shurufa.said

/**
 * 小K's strip, above the bar: 改写, 翻译 and 聊天 side by side ([KayStrip] draws them). The keys type
 * into its text line. 改写 and 翻译 work on the same text, so turning from one to the other keeps
 * it; what is said to 小K is a line of its own and never mixes with that. What the button at the
 * end of the line does, ↵ does too: bring a text in, put the result where it belongs, send.
 */
class TranslateFeature(private val host: Host, private val service: TranslateService) {
    private val prefs get() = host.prefs
    private val handler = Handler(Looper.getMainLooper())
    /** The AI side (改写 and 聊天), set by the input method. */
    lateinit var ai: AiFeature

    /** "rewrite", "translate" or "chat". */
    var mode = TRANSLATE; private set
    /** How the strip opens the next time: in this way, and pulled up to read. */
    private var nextMode = TRANSLATE
    private var nextTall = false

    private var composingSource = false

    lateinit var strip: KayStrip
        private set

    fun build(): View {
        strip = KayStrip(host.context, prefs).apply {
            theme = host.kbTheme
            visibility = View.GONE
            modes = MODES
            peek = { page(it) }
            onFeedback = { host.haptics.play(HapticEvent.FUNCTION) }
            onMode = { switchTo(it) }
            onChoice = { choose(it) }
            onAct = { act(it) }
            onEngine = { pickEngine(it) }
            onNoEngine = { host.openSettings("ai") }
            onClear = { clear() }
            onCaret = { off -> host.queryCaret = if (off >= host.query.length) -1 else off; sync() }
            onClose = { host.closeSink() }
        }
        return strip
    }

    fun next(mode: String, tall: Boolean = false) { nextMode = mode; nextTall = tall }

    /** The strip opened. A [selection] is the text at once; otherwise it starts empty, and what is at hand is a tap away. */
    fun onOpened(selection: String?) {
        mode = nextMode
        val tall = nextTall
        next(TRANSLATE)
        opened++
        composingSource = false
        forget()
        line = if (mode == CHAT) Line.CHAT else Line.TEXT
        // what is said to 小K starts empty: a selection of the app's is never sent as if it were said
        if (mode == CHAT) write(Draft())
        else origin = selection?.let { Origin(it, Source.SELECTION, host.editor.selection()) }
        soon = true
        strip.visibility = View.VISIBLE
        if (Motion.on(prefs)) {
            strip.animate().cancel()
            strip.alpha = 0f; strip.translationY = strip.resources.displayMetrics.density * 24
            strip.animate().alpha(1f).translationY(0f).setDuration(Motion.dur(prefs, Motion.PANEL))
                .setInterpolator(Motion.ENTER).withLayer().start()
        }
        strip.opened(page(mode), tall)
        sync()
    }

    fun onClosed() {
        opened++
        // a translation and a rewrite stop with their strip; 小K goes on answering (the conversation keeps it)
        forget()
        if (!::strip.isInitialized || strip.visibility != View.VISIBLE) return
        strip.closeLists()
        if (Motion.on(prefs)) {
            // it sinks away rather than vanishing
            strip.animate().cancel()
            strip.animate().alpha(0f).translationY(strip.resources.displayMetrics.density * 16).setDuration(Motion.dur(prefs, 160))
                .setInterpolator(Motion.EXIT).withLayer().withEndAction { strip.visibility = View.GONE; strip.alpha = 1f; strip.translationY = 0f }.start()
        } else strip.visibility = View.GONE
    }

    private fun forget() {
        translating.drop(); rewriting.drop()
        if (::strip.isInitialized) strip.unread = ""
        aside.clear()
        origin = null; armed = null; clearing = false; chatTrouble = ""
        to = prefs.translateTarget; from = "auto"
    }

    // ---- the texts the keys type into ----

    /** The text 改写 and 翻译 share, what is said to 小K, and a new way of rewriting (✎ 我来说). */
    private enum class Line { TEXT, CHAT, SAY }
    private class Draft(val text: String = "", val caret: Int = -1)
    /** The one being typed is the input method's own query; the others wait here, caret and all. */
    private var line = Line.TEXT
    private val aside = HashMap<Line, Draft>()
    private val saying get() = line == Line.SAY

    private fun text(of: Line) = if (of == line) host.query.toString() else aside[of]?.text.orEmpty()
    private fun caret(of: Line) = if (of == line) host.queryCaret else aside[of]?.caret ?: -1

    private fun write(d: Draft) {
        host.resetQueryUndo()
        host.query.setLength(0); host.query.append(d.text); host.queryCaret = d.caret
    }

    private fun typeInto(next: Line) {
        if (next == line) return
        // a way of rewriting that was not taken is not kept
        if (saying) aside.remove(Line.SAY) else aside[line] = Draft(host.query.toString(), host.queryCaret)
        line = next
        write(aside.remove(next) ?: Draft())
        soon = true
    }

    /** Where the text came from, so that the result can take its place. */
    private enum class Source { SELECTION, FIELD, BEFORE_CARET }
    private data class Origin(val text: String, val source: Source, val range: Pair<Int, Int>?)
    private var origin: Origin? = null

    /** The ✕ in the text line: the text goes, and what came of it; the strip stays open. */
    private fun clear() {
        if (saying) typeInto(Line.TEXT)
        else {
            write(Draft())
            if (mode != CHAT) origin = null
        }
        host.haptics.play(HapticEvent.OPTION)
        host.syncBar()
    }

    /** Another way: from the switch, a swipe, or the toolbar. */
    fun switchTo(m: String) {
        if (m == mode) return
        host.finishComposing()
        typeInto(if (m == CHAT) Line.CHAT else Line.TEXT)
        mode = m
        if (strip.unread == m) strip.unread = ""
        armed = null; clearing = false; soon = true
        host.haptics.play(HapticEvent.OPTION)
        host.syncBar()
    }

    /** The back key: what is open over the strip, or beside its text, closes before the strip does. */
    fun back(): Boolean {
        if (strip.closeLists() || strip.collapse()) return true
        if (!saying) return false
        typeInto(Line.TEXT)
        host.syncBar()
        return true
    }

    // ---- what is asked ----

    private data class Translation(val text: String, val from: String, val to: String, val engine: String)
    private data class Rewrite(val text: String, val target: String, val action: AiWriter.Action)

    private val translating = Asking<Translation>(handler, 40, "没有收到译文", "翻译失败",
        send = { k, not, reply -> service.translate(k.text, k.from, k.to, reply.part, not, reply.done) },
        cancel = { service.cancel() }, changed = { arrived() })
    private val rewriting = Asking<Rewrite>(handler, 24, "没有收到改写结果", "改写失败",
        send = { k, not, reply -> ai.rewrite(k.action, k.text, not, reply.part, reply.done) },
        cancel = { ai.cancelRewrite() }, changed = { arrived() })
    /** Asked now rather than after a pause: the text came in at once, or another way of treating it was picked. */
    private var soon = false
    /** 好了就放进去: ↵ was pressed before the result was there; this is the question it waits for. */
    private var armed: Any? = null

    private var to = "en"
    private var from = "auto"

    private fun sourceLanguage(q: String): String = when {
        from != "auto" -> from
        q.isBlank() -> if (to == "en") "zh" else "en"
        else -> TranslateService.guess(q)
    }

    /** What it is translated into. A text already in that language goes the other way: into Chinese, or Chinese into English. */
    private fun targetLanguage(q: String): String =
        if (q.isBlank() || sourceLanguage(q) != to) to else if (to == "zh") "en" else "zh"

    private fun translation(q: String = text(Line.TEXT)): Translation? =
        if (q.isBlank()) null else Translation(q, sourceLanguage(q), targetLanguage(q), service.engine)

    private fun aiTarget(): String? = Llm.resolve(prefs, prefs.aiProvider)

    private fun rewrite(q: String = text(Line.TEXT)): Rewrite? =
        if (q.isBlank()) null else aiTarget()?.let { Rewrite(q, it, rewriteAction()) }

    private fun rewriteAction(): AiWriter.Action {
        val id = prefs.kayRewrite
        if (id.startsWith("ins:")) return AiWriter.custom(id.removePrefix("ins:")).let { AiWriter.Action("custom", id.removePrefix("ins:"), "改写", it.instruction, true) }
        val base = AiWriter.base(prefs.kayBaseActions)
        return base.firstOrNull { it.id == id } ?: base.firstOrNull() ?: AiWriter.ACTIONS.first()
    }

    /** The text as it is now is asked about, in the way the strip is in. The other way's question ends with the text it was about. */
    private fun ask() {
        val q = text(Line.TEXT)
        if (q.isEmpty()) origin = null
        if (translating.asked?.text != q) translating.asked?.let { if (mode != TRANSLATE) translating.drop() }
        if (rewriting.asked?.text != q) rewriting.asked?.let { if (mode != REWRITE) rewriting.drop() }
        val now = soon
        soon = false
        when {
            mode == TRANSLATE -> translation(q).let { k ->
                if (armed != null && armed != k) armed = null
                translating.want(k, when {
                    now || k == null -> SOON_MS
                    k.engine == "mlkit" -> 400L
                    k.text.trimEnd().lastOrNull()?.let { it in "。！？!?…\n" } == true -> 150L
                    else -> prefs.translatePauseMs.toLong()
                })
            }
            mode == REWRITE && !saying -> rewrite(q).let { k ->
                if (armed != null && armed != k) armed = null
                rewriting.want(k, if (now) SOON_MS else prefs.translatePauseMs.toLong())
            }
        }
    }

    private fun toolShown() = if (mode == TRANSLATE) translating.shown(translation()) else rewriting.shown(rewrite())

    /** More of an answer came, or all of it: it goes in at once if that is what ↵ asked for. */
    private fun arrived() {
        if (host.sink != Sink.TRANSLATE) return
        val s = toolShown()
        val put = armed != null && mode != CHAT && s.ready && !composingSource
        if (s.trouble.isNotEmpty()) armed = null
        sync()
        if (put) { armed = null; putBack(s.text, origin) }
    }

    // ---- what the strip shows ----

    /** Updates the strip; a changed text is asked about after a short pause in typing. */
    fun sync(composing: Boolean = composingSource) {
        if (host.sink != Sink.TRANSLATE) return
        composingSource = composing
        if (composing) armed = null
        ask()
        strip.show(page(mode))
    }

    private fun page(m: String): StripPage = when (m) {
        TRANSLATE -> translatePage()
        REWRITE -> rewritePage()
        else -> chatPage()
    }

    private fun translatePage(): StripPage {
        val q = text(Line.TEXT)
        val k = translation(q)
        val s = translating.shown(k)
        val target = targetLanguage(q)
        return StripPage(TRANSLATE, q, caret(Line.TEXT), "输入要翻译的文字",
            choices = listOf(
                Choice("from", if (from == "auto") "自动" else TranslateService.name(from), quiet = true, current = "from:$from",
                    menu = (listOf("auto" to "自动识别") + TranslateService.LANGS).map { (id, name) -> PickList.Item("from:$id", name) },
                    said = "原文语言：${TranslateService.name(from)}"),
                Choice("swap", "", quiet = true, icon = "swap", said = "对调两种语言"),
            ) + TranslateService.LANGS.map { (id, name) -> Choice("to:$id", name, on = id == target, said = "译成$name") },
            fixed = 2,
            messages = result(s, null), exchange = s.count, stale = s.stale,
            note = s.trouble.ifEmpty { if (s.busy) "翻译中" else if (s.ready) "" else "译文会出现在这里" },
            waiting = s.busy,
            main = toolAct(TRANSLATE, s, q), more = toolMore(s, another = k?.engine != "mlkit"),
            engineName = service.engineName(), engine = service.engine,
            engines = listOf(PickList.Item("mlkit", "离线翻译", "ML Kit")) + aiItems(prefs, Llm.targets(prefs)))
    }

    private fun rewritePage(): StripPage {
        val t = aiTarget()
        val a = rewriteAction()
        val q = text(Line.TEXT)
        val say = saying
        val s = if (say) Asking.Shown() else rewriting.shown(rewrite(q))
        val mine = prefs.kayCustomActions
        return StripPage(REWRITE,
            source = if (say) host.query.toString() else q, caret = if (say) host.queryCaret else caret(Line.TEXT),
            placeholder = if (say) "说说怎么改，比如「语气软一点」" else "输入要改的文字",
            choices = AiWriter.base(prefs.kayBaseActions).map { Choice("act:${it.id}", short(it.title), on = !say && it.id == a.id, said = it.title) } +
                mine.map { Choice("ins:$it", short(it), on = !say && prefs.kayRewrite == "ins:$it", mine = true, said = it) } +
                Choice("say", "我来说", on = say, icon = "pen", said = "自己说怎么改"),
            messages = result(s, a.takeIf { it.diff }?.let { q }), exchange = s.count, stale = s.stale,
            note = when {
                t == null -> "先在设置里添加 AI 服务"
                say -> "回车就按这句改，以后也能再选它"
                s.trouble.isNotEmpty() -> s.trouble
                s.busy -> "${short(a.title)}中"
                s.ready -> ""
                else -> "改好的文字会出现在这里"
            },
            waiting = t != null && s.busy && s.trouble.isEmpty(),
            main = when {
                t == null -> SETUP
                say -> Act("say", "就这么改", "按这句改", ready = host.query.isNotBlank())
                else -> toolAct(REWRITE, s, q)
            },
            more = toolMore(s, another = true),
            engineName = aiName(t), engine = t.orEmpty(), engines = aiItems(prefs, Llm.targets(prefs)))
    }

    private fun chatPage(): StripPage {
        val t = aiTarget()
        val q = text(Line.CHAT)
        val messages = ai.chatMessages()
        val answered = !ai.chatBusy && ai.lastAnswer().isNotBlank()
        return StripPage(CHAT, q, caret(Line.CHAT), "跟${ai.kayName}说点什么",
            choices = buildList {
                val topics = if (ai.exchanged) listOf("说短一点", "说详细点", "换个说法") else listOf("讲个冷知识", "夸夸我", "帮我想个主意")
                if (t != null) topics.forEach { add(Choice("ask:$it", it)) }
                add(Choice("line", "今日一言"))
                if (answered && plainAnswer() != ai.lastAnswer()) add(Choice("raw", "连格式复制"))
                if (messages.isNotEmpty()) add(Choice("forget", if (clearing) "再点一次清空" else "清空", on = clearing, said = "清空对话"))
            },
            messages = messages, exchange = ai.chatExchange,
            note = when {
                chatTrouble.isNotEmpty() -> chatTrouble
                ai.chatBusy -> "${ai.kayName}在想"
                messages.isNotEmpty() -> ""
                t == null -> "添加 AI 服务后就能聊天"
                else -> "我在呢，想聊点什么？"
            },
            waiting = ai.chatBusy, shark = messages.isEmpty() || ai.chatBusy,
            main = when {
                t == null -> SETUP
                ai.chatBusy -> Act("stop", "停止", "让${ai.kayName}停下", strong = false, icon = "stop")
                else -> Act("send", "发送", "发给${ai.kayName}", ready = q.isNotBlank() || composingSource && mode == CHAT)
            },
            more = if (answered) listOf(COPY, Act("insert", "插入正文", "把回复插入正文")) else emptyList(),
            engineName = aiName(t), engine = t.orEmpty(), engines = aiItems(prefs, Llm.targets(prefs)))
    }

    private fun short(title: String) = if (title.length > 8) title.take(8) + "…" else title
    private fun aiName(t: String?) = if (t == null) "未设置" else Llm.provider(Llm.targetId(t)).title

    /** A tool's answer as the strip shows it; against [base], what a rewrite changed is marked. */
    private fun result(s: Asking.Shown, base: String?): List<ChatTimeline.Message> {
        if (s.text.isEmpty()) return emptyList()
        val shown = if (base == null || !s.ready) s.text else {
            // marked once: the strip lays an answer out again only when it is another one
            val key = listOf(s.text, base, host.kbTheme)
            if (key != markedFor) { markedFor = key; marked = TextDiff.marked(s.text, base, host.kbTheme) }
            marked
        }
        return listOf(ChatTimeline.Message(false, s.text, shown))
    }
    private var markedFor: List<Any>? = null
    private var marked: CharSequence = ""

    private fun toolAct(m: String, s: Asking.Shown, q: String): Act? {
        if (q.isEmpty()) return atHand(m)?.let { Act("bring", it.label, it.said, strong = false, icon = it.icon) }
        if (s.trouble.isNotEmpty() && !s.ready) return Act("put", "重试")
        val label = destination(m)
        // ↵ pressed ahead of the result shows: it will go in by itself
        if (armed != null && m == mode) return Act("put", if (origin != null) "好了就替换" else "好了就插入", ready = false)
        return Act("put", label, ready = s.ready && !composingSource)
    }

    private fun toolMore(s: Asking.Shown, another: Boolean): List<Act> = if (!s.ready) emptyList() else
        listOfNotNull(COPY, AGAIN.takeIf { another }, EARLIER.takeIf { s.earlier })

    private fun destination(m: String) = when {
        origin != null -> "替换原文"
        m == TRANSLATE -> "插入译文"
        else -> "插入正文"
    }

    // ---- what a tap does ----

    private fun choose(id: String) {
        clearing = clearing && id == "forget"
        when {
            id.startsWith("to:") -> { to = id.removePrefix("to:"); prefs.put(Prefs.TRANSLATE_TARGET, to) }
            id.startsWith("from:") -> from = id.removePrefix("from:")
            id == "swap" -> swap()
            id.startsWith("act:") || id.startsWith("ins:") -> {
                prefs.put(Prefs.KAY_REWRITE, id.removePrefix("act:"))
                if (saying) typeInto(Line.TEXT)
            }
            id == "say" -> { host.finishComposing(); if (saying) typeInto(Line.TEXT) else typeInto(Line.SAY) }
            id.startsWith("del:ins:") -> {
                // ✕ on one of 我的: it is gone; the strip goes back to the first rewrite if it was the one in use
                val said = id.removePrefix("del:ins:")
                prefs.put(Prefs.KAY_CUSTOM_ACTIONS, prefs.kayCustomActions.filter { it != said }.joinToString("\n"))
                if (prefs.kayRewrite == "ins:$said") prefs.put(Prefs.KAY_REWRITE, AiWriter.base(prefs.kayBaseActions).firstOrNull()?.id ?: "polish")
            }
            id.startsWith("ask:") -> { say(id.removePrefix("ask:")); return }
            id == "line" -> { ai.recallLine(); chatTrouble = "" }
            id == "raw" -> copy(ai.lastAnswer())
            // the whole conversation goes: it asks once more, in its own place
            id == "forget" -> if (clearing) { clearing = false; ai.forget(); chatTrouble = "" } else clearing = true
        }
        soon = true
        host.haptics.play(HapticEvent.OPTION)
        host.syncBar()
    }

    /** The two languages change places, and the translation becomes the text: it is read back. */
    private fun swap() {
        val q = text(Line.TEXT)
        val s = translating.shown(translation(q))
        val source = sourceLanguage(q); val target = targetLanguage(q)
        from = target; to = source
        if (s.ready) { host.finishComposing(); write(Draft(s.text)) }
    }

    private fun pickEngine(id: String) {
        prefs.put(if (mode == TRANSLATE) Prefs.TRANSLATE_ENGINE else Prefs.AI_PROVIDER, id)
        soon = true
        host.syncBar()
    }

    private fun act(id: String) {
        when (id) {
            "setup" -> host.openSettings("ai")
            "bring" -> bring()
            "say" -> { host.finishComposing(); keepSaid() }
            "put" -> { host.finishComposing(); put() }
            "send" -> { host.finishComposing(); send() }
            "stop" -> { ai.stopAnswer(); host.syncBar() }
            "copy" -> copy(if (mode == CHAT) plainAnswer() else toolShown().takeIf { it.ready }?.text.orEmpty())
            "again" -> { armed = null; if (mode == TRANSLATE) translating.another() else rewriting.another() }
            "earlier" -> { armed = null; if (mode == TRANSLATE) translating.earlier() else rewriting.earlier() }
            "insert" -> if (!ai.chatBusy) plainAnswer().takeIf { it.isNotBlank() }?.let { putBack(it, null) }
        }
    }

    /** ↵: the button at the end of the line. */
    fun enter() = when {
        mode == CHAT -> send()
        saying -> keepSaid()
        host.query.isEmpty() -> bring()
        else -> put()
    }

    /** What ↵ does, for the menu under it. */
    fun enterLabel(): String = when {
        mode == CHAT -> "发给${ai.kayName}"
        saying -> "就这么改"
        host.query.isEmpty() -> atHand(mode)?.label ?: destination(mode)
        else -> destination(mode)
    }

    /** The result goes where it belongs, or will as soon as it is there. */
    private fun put() {
        soon = true
        ask()
        val s = toolShown()
        if (s.ready && !composingSource) return putBack(s.text, origin)
        val k = (if (mode == TRANSLATE) translation() else rewrite()) ?: return sync()
        armed = k
        if (mode == TRANSLATE) translating.now() else rewriting.now()
        sync()
    }

    /** ↵ on a new way of rewriting: it is the way from now on, and is kept among 我自己的改法. */
    private fun keepSaid() {
        val said = host.query.toString().trim()
        if (said.isNotEmpty()) {
            prefs.put(Prefs.KAY_CUSTOM_ACTIONS, (listOf(said) + prefs.kayCustomActions.filter { it != said }).take(20).joinToString("\n"))
            prefs.put(Prefs.KAY_REWRITE, "ins:$said")
        }
        typeInto(Line.TEXT)
        host.haptics.play(HapticEvent.OPTION)
        host.syncBar()
    }

    private fun copy(text: String) {
        if (text.isBlank()) return
        clipboard().setPrimaryClip(ClipData.newPlainText("KK", text))
        host.notice("已复制")
    }

    private fun clipboard() = host.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    // ---- 聊天 ----

    /** Another number each time the strip opens or closes: an answer that fails gives the words back only where they were typed. */
    private var opened = 0
    private var chatTrouble = ""
    /** 清空 was tapped once. */
    private var clearing = false

    private fun plainAnswer() = chatDisplayText(chatBody(ai.lastAnswer())).toString()

    private fun send() {
        val draft = Draft(host.query.toString(), host.queryCaret)
        if (draft.text.isBlank() || ai.chatBusy || aiTarget() == null) return
        write(Draft())
        say(draft.text.trim(), draft)
    }

    /** Says [said] to 小K; if it does not get through, what was typed ([draft]) comes back. */
    private fun say(said: String, draft: Draft? = null) {
        if (ai.chatBusy) return
        val here = opened
        chatTrouble = ""; clearing = false
        ai.chat(said, onText = { sync() }, onDone = { r ->
            if (host.sink == Sink.TRANSLATE && here == opened) r.onFailure {
                chatTrouble = it.said("没连上")
                if (draft != null && text(Line.CHAT).isEmpty()) { if (line == Line.CHAT) write(draft) else aside[Line.CHAT] = draft }
            }
            if (host.sink == Sink.TRANSLATE) {
                if (mode != CHAT) strip.unread = CHAT
                host.syncBar()
            }
        })
        host.syncBar()
    }

    // ---- to and from the app ----

    /** A text that can be brought in, and what the button for it says: where it is from. */
    private class AtHand(val text: String, val label: String, val said: String, val icon: String, val origin: Origin?)

    /** 改写 is mostly for what stands in the field, 翻译 for what was copied; each falls back on the other. */
    private fun atHand(m: String): AtHand? = if (m == REWRITE) wholeField() ?: copied() else copied() ?: beforeCaret()

    private fun wholeField(): AtHand? {
        val editor = host.editor
        val all = editor.allText()
        // the field may show no more than what is around the caret: that can be read, but not replaced
        val text = if (!all.isNullOrBlank()) all else editor.textBefore(4000) + editor.textAfter(4000)
        if (text.isBlank()) return null
        return AtHand(text, "取全文", "把输入框里的文字取过来", "select_all", if (text == all) Origin(text, Source.FIELD, null) else null)
    }

    private fun copied(): AtHand? {
        val item = runCatching { clipboard().primaryClip?.getItemAt(0)?.text }.getOrNull() ?: return null
        val text = if (item.length <= 2000) item.toString().trim() else return null
        return if (text.isEmpty()) null else AtHand(text, "粘贴", "粘贴复制的文字", "paste", null)
    }

    private fun beforeCaret(): AtHand? {
        val raw = host.editor.textBefore(500)
        return if (raw.isBlank()) null else AtHand(raw.trim(), "取前文", "把光标前的文字取过来", "select_all", Origin(raw, Source.BEFORE_CARET, host.editor.selection()))
    }

    private fun bring() {
        val it = atHand(mode) ?: return
        write(Draft(it.text))
        origin = it.origin
        soon = true
        host.syncBar()
    }

    /** Writes [text] into the app in place of [was], or at the caret; then the keys are back, and 撤销 is at hand. */
    private fun putBack(text: String, was: Origin?) {
        val editor = host.editor
        if (was != null) {
            val same = when (was.source) {
                Source.SELECTION -> editor.selectedText() == was.text
                Source.FIELD -> editor.allText() == was.text
                Source.BEFORE_CARET -> editor.matchesBefore(was.text) && editor.selectedText().isNullOrEmpty()
            }
            if (!same || (was.range != null && was.range != editor.selection())) {
                origin = null
                host.notice("原文已变，确认位置后可再点插入")
                sync()
                return
            }
        }
        val written = when (was?.source) {
            Source.SELECTION -> editor.replaceMatched(text, was.text, wholeField = false)
            Source.FIELD -> editor.replaceMatched(text, was.text, wholeField = true)
            Source.BEFORE_CARET -> editor.replaceBefore(was.text.length,
                was.text.takeWhile { it.isWhitespace() } + text + was.text.takeLastWhile { it.isWhitespace() },
                source = TypingStats.Source.AI, expected = was.text)
            null -> editor.insertAfterSelection(text)
        }
        if (!written) return host.notice("此处暂时无法写入，结果仍在面板里")
        val label = if (was != null) "已替换原文" else if (mode == TRANSLATE) "已插入译文" else "已插入正文"
        val m = mode
        val draft = if (m == CHAT) null else Draft(text(Line.TEXT))
        val languages = from to to
        host.closeSink()
        host.offerToolUndo(label) { reopen(m, draft, was, languages) }
    }

    /** Taken back with 撤销: another version is wanted, so the strip opens again with the text and what came of it. */
    private fun reopen(m: String, draft: Draft?, was: Origin?, languages: Pair<String, String>) {
        host.openStrip(m)
        if (host.sink != Sink.TRANSLATE || draft == null) return
        write(draft)
        from = languages.first; to = languages.second
        // the caret stands behind the text that came back
        origin = when {
            was == null || was.source == Source.FIELD -> was
            host.editor.matchesBefore(was.text) -> Origin(was.text, Source.BEFORE_CARET, host.editor.selection())
            else -> null
        }
        soon = true
        host.syncBar()
    }

    private companion object {
        const val REWRITE = "rewrite"
        const val TRANSLATE = "translate"
        const val CHAT = "chat"
        val MODES = listOf(REWRITE to "改写", TRANSLATE to "翻译", CHAT to "聊天")
        /** A tap through the ways does not send a question for each. */
        const val SOON_MS = 120L
        val SETUP = Act("setup", "去设置", "去设置里添加 AI 服务")
        val COPY = Act("copy", "复制", "复制结果")
        val AGAIN = Act("again", "换一版")
        val EARLIER = Act("earlier", "上一版")
    }
}

/** Services' models as list rows: the short model name, and whose it is. */
internal fun aiItems(prefs: Prefs, targets: List<Pair<String, String>>) = targets.map { (t, _) ->
    PickList.Item(t, Llm.targetName(prefs, t), Llm.provider(Llm.targetId(t)).title)
}
