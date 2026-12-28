package com.kk.shurufa.ime

import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import com.kk.shurufa.Prefs
import com.kk.shurufa.keyboard.AiPanel
import com.kk.shurufa.keyboard.ChatTimeline
import com.kk.shurufa.keyboard.chatDisplayText
import com.kk.shurufa.keyboard.KayHome
import com.kk.shurufa.keyboard.Motion
import com.kk.shurufa.keyboard.SharkLife
import com.kk.shurufa.online.AiWriter
import com.kk.shurufa.online.Llm
import com.kk.shurufa.said

/**
 * 小K's side of the keyboard. Its page (the 小K key): 小K large, its line of the day, and 改写 ·
 * 翻译 · 聊天 to choose from; a choice opens 小K's strip above the keyboard ([TranslateFeature]),
 * which asks this for a rewrite or for 小K's answer. The whole conversation is on a page of its
 * own (看全部), reached from the strip or from 小K's page.
 */
class AiFeature(private val host: Host, private val kay: Kay) {
    private val prefs get() = host.prefs
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var home: KayHome
    private lateinit var panel: AiPanel
    /** Each run has a number; answers of older runs are dropped. */
    @Volatile private var rewriteRun = 0
    @Volatile private var chatRun = 0
    private var rewriteBusy = false
    /** 小K reading its answers out or saying them as 咿呀 (设置 › 小K的声音), only when asked (the speaker key). */
    private val playback = KayPlayback(host.context, prefs).apply {
        notice = { host.notice(it) }
        changed = { if (::home.isInitialized) home.invalidate() }
        failed = { setVoice(false) }
    }
    /**
     * 朗读 on 小K's page: on, what it says in its bubble is said out loud. Off each time the page
     * opens, so it never starts talking out of the blue.
     */
    private var voiceOn = false

    val kayName get() = kay.name

    fun build(): View {
        root = FrameLayout(host.context)
        home = KayHome(host.context, prefs).apply {
            theme = host.kbTheme
            onFeedback = { host.haptics.play(HapticEvent.FUNCTION) }
            onPoke = { host.haptics.play(HapticEvent.OPTION) }
            onScene = { scene, reply -> kay.sceneHeard(if (host.privateInput) null else scene, reply) }
            onVoice = {
                setVoice(!this@AiFeature.voiceOn)
                if (this@AiFeature.voiceOn) voiceTurnedOn()
            }
            speak = { words -> if (this@AiFeature.voiceOn) playback.speak(words) }
            voiceAt = { words -> voiceIn(words) }
            onChoose = { id ->
                when (id) {
                    "setup" -> host.openSettings("ai")
                    "all" -> showConversation()
                    else -> host.openStrip(id)
                }
            }
        }
        panel = AiPanel(host.context, prefs).apply {
            theme = host.kbTheme
            visibility = View.GONE
            actions = emptyList()
            chatTab = CHAT
            onFeedback = { host.haptics.play(HapticEvent.FUNCTION) }
            onButton = { b ->
                when (b) {
                    "setup" -> host.openSettings("ai")
                    "home" -> showHome(animate = true)
                    "place" -> showPlace(force = true)
                    "line" -> { recallLine(); syncChat() }
                    "clear" -> { forget(); syncChat() }
                    "reply" -> returnToDraft?.invoke() ?: host.openStrip("chat")
                    "stop" -> { cancel(); syncChat() }
                    else -> if (b.startsWith("target:")) { prefs.put(Prefs.AI_PROVIDER, b.removePrefix("target:")); syncHeader() }
                }
            }
            selectGroup(CHAT)
        }
        root.addView(home, FrameLayout.LayoutParams(-1, -1))
        root.addView(panel, FrameLayout.LayoutParams(-1, -1))
        return root
    }

    /** 小K's page opened (the 小K key). */
    fun onOpened() {
        host.finishComposing()
        mute()
        // Showing the transcript from the composer also mounts Panel.AI. The home
        // screen must not wake 小K, replace the current scene or fetch new chatter.
        if (openingTranscript) return
        showHome(animate = false)
        home.entered()
        // 小K says hello when it has not for a while
        val now = Motion.now()
        if (!host.privateInput && SharkLife.sleeping(now)) { home.wake(); lastWave = now }
        else if (now - lastWave > 10 * 60_000L) { SharkLife.greet(now); lastWave = now }
    }
    private var lastWave = 0L
    private var inConversation = false
    private var openingTranscript = false

    private var returnToDraft: (() -> Unit)? = null

    fun discardDraft() { returnToDraft = null }

    fun back(): Boolean {
        if (!inConversation) return false
        if (!panel.dismissPicker()) returnToDraft?.invoke() ?: showHome(animate = true)
        return true
    }

    private fun showHome(animate: Boolean) {
        discardDraft()
        inConversation = false
        panel.dismissPicker()
        home.kayName = kay.name
        home.line = kay.todayLine()
        home.aiReady = target() != null
        home.talks = kay.talk.size
        home.provider = target()?.let { Llm.targetName(prefs, it) }.orEmpty()
        home.extraLines = if (host.privateInput) emptyList() else kay.chatter()
        if (!host.privateInput && !prefs.powerSave()) kay.prefetchChatter {
            if (!host.privateInput && host.panel == Panel.AI) home.extraLines = kay.chatter()
        }
        showPlace(force = false)
        crossfade(panel, home, animate)
        if (animate) home.entered()
    }

    /** The whole conversation, on 小K's page. */
    fun showConversation(onReturn: (() -> Unit)? = null) {
        val fromHome = host.panel == Panel.AI
        if (!fromHome) {
            openingTranscript = true
            try { host.show(Panel.AI) } finally { openingTranscript = false }
            panel.dismissPicker()
            showPlace(force = false, cachedOnly = true)
        } else mute()
        returnToDraft = onReturn
        inConversation = true
        panel.kayName = kay.name
        syncHeader(); syncChat()
        crossfade(home, panel, animate = fromHome)
    }

    /** [from] fades out as [to] fades in, rising a little. */
    private fun crossfade(from: View, to: View, animate: Boolean) {
        if (to.visibility == View.VISIBLE && from.visibility != View.VISIBLE) return
        from.animate().cancel(); to.animate().cancel()
        if (!animate || !Motion.on(prefs)) { from.visibility = View.GONE; to.visibility = View.VISIBLE; to.alpha = 1f; to.translationY = 0f; return }
        val d = Motion.dur(prefs, Motion.PANEL)
        to.visibility = View.VISIBLE; to.alpha = 0f; to.translationY = host.context.resources.displayMetrics.density * 12
        to.animate().alpha(1f).translationY(0f).setDuration(d).setInterpolator(Motion.ENTER).withLayer().start()
        from.animate().alpha(0f).setDuration(d / 2).setInterpolator(Motion.EXIT).withLayer()
            .withEndAction { from.visibility = View.GONE; from.alpha = 1f }.start()
    }

    /** IP 属地: looked up when the page opens (at most every few minutes), or on a tap. */
    private fun showPlace(force: Boolean, cachedOnly: Boolean = false) {
        if (!prefs.kayShowIp || host.privateInput) { panel.place = null; home.place = null; return }
        fun put() {
            val l = com.kk.shurufa.online.IpPlace.label(); val ok = com.kk.shurufa.online.IpPlace.geminiOk()
            panel.place = l; panel.placeOk = ok; home.place = l; home.placeOk = ok
            panel.invalidate(); home.invalidate()
        }
        put()
        if (cachedOnly) return
        com.kk.shurufa.online.IpPlace.refresh(force) {
            if (prefs.kayShowIp && !host.privateInput && host.panel == Panel.AI) put()
        }
    }

    /** The service and model 小K uses ("id|model"), or null when none is set up. */
    private fun target(): String? = Llm.resolve(prefs, prefs.aiProvider)

    private fun syncHeader() {
        val t = target()
        panel.needsSetup = t == null
        panel.targets = aiItems(prefs, Llm.targets(prefs))
        panel.currentTarget = t.orEmpty()
        panel.provider = if (t == null) "" else Llm.targetName(prefs, t)
        panel.invalidate()
    }

    /** 改写's changes, marked against what it was. */
    fun marked(s: CharSequence, base: String?): CharSequence = if (::panel.isInitialized) panel.marked(s.toString(), base) else s

    // ---- 改写 ----

    /** Rewrites [src] the way [a] says; [onText] as it streams, [onDone] at the end (on the main thread). */
    fun rewrite(a: AiWriter.Action, src: String, onText: (String) -> Unit, onDone: (Result<String>) -> Unit) {
        val t = target() ?: return onDone(Result.failure(IllegalStateException("先在设置里添加 AI 服务")))
        val id = ++rewriteRun
        rewriteBusy = true
        SharkLife.thinking = true
        Background.ask {
            com.kk.shurufa.online.AiBudget.asked(prefs)
            val r = runCatching {
                Llm.completeTarget(prefs, t, AiWriter.SYSTEM, AiWriter.prompt(a, src),
                    onText = { s -> handler.post { if (id == rewriteRun) onText(s) } }, cancelled = { id != rewriteRun })
            }
            handler.post {
                if (id != rewriteRun) return@post
                rewriteBusy = false
                SharkLife.thinking = chatBusy
                onDone(r)
                host.haptics.play(HapticEvent.GESTURE)
            }
        }
    }

    // ---- 聊天 ----

    @Volatile var chatBusy = false; private set
    private var pendingSaid = ""
    private var pendingAnswer = ""

    /** 小K's latest answer in the conversation. */
    fun lastAnswer(): String = kay.talk.lastOrNull { !it.mine }?.text.orEmpty()

    fun chatAnswer(): String = if (chatBusy) pendingAnswer else lastAnswer()

    internal val chatExchange get() = chatRun

    internal fun chatMessages(): List<ChatTimeline.Message> = buildList {
        kay.talk.forEach { add(ChatTimeline.Message(it.mine, it.text)) }
        if (pendingSaid.isNotEmpty()) {
            add(ChatTimeline.Message(true, pendingSaid))
            add(ChatTimeline.Message(false, pendingAnswer.ifEmpty { "正在回复…" }))
        }
    }

    /** A greeting is a new topic, even when older chat turns are still visible. */
    fun recallLine(shown: String? = null) {
        kay.sceneHeard(null, false)
        if (host.privateInput || SharkLife.privateInput) return
        val line = shown ?: kay.todayLine()
        if (line.isBlank()) return
        if (kay.talk.lastOrNull()?.let { !it.mine && it.text == line } == true) return
        kay.talk += Kay.Turn(false, line)
        while (kay.talk.size > 20) kay.talk.removeAt(0)
    }

    fun forget() { cancel(); kay.forgetTalk(); panel.status = "" }

    /** 接着聊 from the line of the day: it starts the conversation, and the strip is ready to answer. */
    fun openChat(first: String?) {
        if (first != null) recallLine(first)
        host.openStrip("chat")
    }

    /** Says [said] to 小K; [onText] as the answer streams, [onDone] at the end (on the main thread). */
    fun chat(said: String, onText: (String) -> Unit, onDone: (Result<String>) -> Unit) {
        val t = target() ?: return onDone(Result.failure(IllegalStateException("先在设置里添加 AI 服务")))
        if (!kay.mayTalk()) {
            kay.heard(said, "今天的聊天次数用完啦，明天再聊。")
            syncChat(); return onDone(Result.success(lastAnswer()))
        }
        hush()
        val id = ++chatRun
        pendingSaid = said; pendingAnswer = ""
        chatBusy = true; panel.running = CHAT; panel.status = ""
        SharkLife.thinking = true
        syncChat()
        // Freeze the visible turns on the UI thread. A cleared conversation cannot change in flight.
        val system = kay.chatSystem()
        val message = kay.chatUser(said, allowCue = !host.privateInput)
        kay.talked()
        Background.ask {
            com.kk.shurufa.online.AiBudget.asked(prefs)
            val r = runCatching {
                Llm.completeTarget(prefs, t, system, message,
                    onText = { s -> handler.post { if (id == chatRun) { pendingAnswer = s.trim(); syncChat(); onText(pendingAnswer) } } },
                    cancelled = { id != chatRun }, search = true)
            }
            handler.post {
                if (id != chatRun) return@post
                chatBusy = false; panel.running = null
                SharkLife.thinking = rewriteBusy
                pendingSaid = ""; pendingAnswer = ""
                val out = r.map { kay.heard(said, it) }
                out.onFailure { panel.status = it.said("没连上") }
                syncChat()
                onDone(out)
                host.haptics.play(HapticEvent.GESTURE)
            }
        }
    }

    /** What was said, styled: 主人's words in a softer ink, 小K's name in the accent. */
    private fun syncChat() {
        if (!::panel.isInitialized) return
        val sb = android.text.SpannableStringBuilder()
        fun line(who: String, text: String, mine: Boolean) {
            if (sb.isNotEmpty()) sb.append("\n")
            val start = sb.length
            sb.append(who).append("  ")
            sb.setSpan(android.text.style.ForegroundColorSpan(if (mine) host.kbTheme.hint else host.kbTheme.accent), start, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(android.text.style.RelativeSizeSpan(0.82f), start, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val t0 = sb.length
            sb.append(if (mine) text else chatDisplayText(text))
            if (mine) sb.setSpan(android.text.style.ForegroundColorSpan(host.kbTheme.inkSoft), t0, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        for (t in kay.talk) line(if (t.mine) "我" else kay.name, t.text, t.mine)
        if (pendingSaid.isNotEmpty()) {
            line("我", pendingSaid, true)
            if (pendingAnswer.isNotEmpty()) line(kay.name, pendingAnswer, false)
        }
        panel.chat = sb
        panel.chatHasAnswer = kay.talk.any { !it.mine }
    }

    /** Quiet, and 朗读 off: what every opening of 小K's page starts with. */
    fun mute() = setVoice(false)

    private fun setVoice(on: Boolean) {
        voiceOn = on
        if (!on) hush()
        if (::home.isInitialized) { home.voiceOn = on; home.invalidate() }
    }

    /** Where the voice is in [text] (what the bubble says), or null when it is not saying it. */
    private fun voiceIn(text: String): KayHome.Voice? {
        val n = playback.now(text) ?: return null
        return KayHome.Voice(n.upto, n.preparing, n.nextMs, n.voiced)
    }

    /** Quiet: the keyboard goes away, the conversation changes or is cleared. */
    fun hush() = playback.stop()

    fun destroy() = playback.destroy()

    fun cancelRewrite() {
        rewriteRun++
        rewriteBusy = false
        SharkLife.thinking = chatBusy
    }

    /** Leaving stops a run that is still streaming; what was said stays in the conversation. */
    fun cancel() {
        hush()
        chatRun++
        if (pendingSaid.isNotEmpty()) { kay.talk += Kay.Turn(true, pendingSaid); pendingSaid = ""; pendingAnswer = "" }
        chatBusy = false
        cancelRewrite()
        if (::panel.isInitialized) panel.running = null
        syncChat()
    }

    private companion object { const val CHAT = "聊天" }
}
