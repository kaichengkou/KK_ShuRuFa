package com.kk.shurufa.ime

import android.os.Handler
import android.os.Looper
import android.view.View
import com.kk.shurufa.Prefs
import com.kk.shurufa.keyboard.ChatTimeline
import com.kk.shurufa.keyboard.KayHome
import com.kk.shurufa.keyboard.Motion
import com.kk.shurufa.keyboard.SharkLife
import com.kk.shurufa.online.AiWriter
import com.kk.shurufa.online.Llm

/**
 * 小K's side of the keyboard. Its page (the 小K key): 小K large, its line of the day, and 改写 ·
 * 翻译 · 聊天 to choose from; a choice opens 小K's strip above the keyboard ([TranslateFeature]),
 * which asks this for a rewrite or for 小K's answer. The conversation has one home, the strip.
 */
class AiFeature(private val host: Host, private val kay: Kay) {
    private val prefs get() = host.prefs
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var home: KayHome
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
        home = KayHome(host.context, prefs).apply {
            theme = host.kbTheme
            onFeedback = { host.haptics.play(HapticEvent.FUNCTION) }
            onPoke = { host.haptics.play(HapticEvent.OPTION) }
            onScene = { scene, reply -> kay.sceneHeard(if (host.privateInput) null else scene, reply) }
            onVoice = {
                setVoice(!this@AiFeature.voiceOn)
                if (this@AiFeature.voiceOn) voiceTurnedOn()
            }
            speak = { words, manner -> if (this@AiFeature.voiceOn) playback.speak(words, manner) }
            voiceAt = { words -> voiceIn(words) }
            onChoose = { id ->
                when (id) {
                    "setup" -> host.openSettings("ai")
                    "all" -> host.openStrip("chat", tall = true)
                    else -> host.openStrip(id)
                }
            }
        }
        return home
    }

    /** 小K's page opened (the 小K key). */
    fun onOpened() {
        host.finishComposing()
        mute()
        showHome()
        home.entered()
        // 小K says hello when it has not for a while
        val now = Motion.now()
        if (!host.privateInput && SharkLife.sleeping(now)) { home.wake(); lastWave = now }
        else if (now - lastWave > 10 * 60_000L) { SharkLife.greet(now); lastWave = now }
    }
    private var lastWave = 0L

    private fun showHome() {
        home.kayName = kay.name
        home.line = kay.todayLine()
        home.aiReady = target() != null
        home.talks = kay.talk.size
        home.typedToday = if (host.privateInput) 0 else kay.typedToday()
        home.provider = target()?.let { Llm.targetName(prefs, it) }.orEmpty()
        home.extraLines = if (host.privateInput) emptyList() else kay.chatter()
        if (!host.privateInput && !prefs.powerSave()) kay.prefetchChatter {
            if (!host.privateInput && host.panel == Panel.AI) home.extraLines = kay.chatter()
        }
        showPlace()
    }

    /** IP 属地: looked up when the page opens (at most every few minutes). */
    private fun showPlace() {
        if (!prefs.kayShowIp || host.privateInput) { home.place = null; return }
        fun put() {
            home.place = com.kk.shurufa.online.IpPlace.label(); home.placeOk = com.kk.shurufa.online.IpPlace.geminiOk()
            home.invalidate()
        }
        put()
        com.kk.shurufa.online.IpPlace.refresh(false) {
            if (prefs.kayShowIp && !host.privateInput && host.panel == Panel.AI) put()
        }
    }

    /** The service and model 小K uses ("id|model"), or null when none is set up. */
    private fun target(): String? = Llm.resolve(prefs, prefs.aiProvider)

    // ---- 改写 ----

    /**
     * Rewrites [src] the way [a] says; [onText] as it streams, [onDone] at the end (on the main
     * thread). [not] is an earlier version, when another one is wanted.
     */
    fun rewrite(a: AiWriter.Action, src: String, not: String?, onText: (String) -> Unit, onDone: (Result<String>) -> Unit) {
        val t = target() ?: return onDone(Result.failure(IllegalStateException("先在设置里添加 AI 服务")))
        val id = ++rewriteRun
        rewriteBusy = true
        SharkLife.thinking = true
        Background.ask {
            com.kk.shurufa.online.AiBudget.asked(prefs)
            val r = runCatching {
                Llm.completeTarget(prefs, t, AiWriter.SYSTEM, AiWriter.prompt(a, src, not),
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

    /** Something was already asked: what to do with an answer can be offered. */
    val exchanged get() = pendingSaid.isNotEmpty() || kay.talk.any { it.mine }

    /** Another number for each new thing to read. */
    internal var chatExchange = 0
        private set

    internal fun chatMessages(): List<ChatTimeline.Message> = buildList {
        kay.talk.forEach { add(ChatTimeline.Message(it.mine, it.text)) }
        if (pendingSaid.isNotEmpty()) add(ChatTimeline.Message(true, pendingSaid))
        if (pendingAnswer.isNotEmpty()) add(ChatTimeline.Message(false, pendingAnswer))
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
        chatExchange++
    }

    fun forget() { stopAnswer(); kay.forgetTalk(); chatExchange++ }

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
            chatExchange++
            return onDone(Result.success(lastAnswer()))
        }
        hush()
        val id = ++chatRun
        chatExchange++
        pendingSaid = said; pendingAnswer = ""
        chatBusy = true
        SharkLife.thinking = true
        // Freeze the visible turns on the UI thread. A cleared conversation cannot change in flight.
        val system = kay.chatSystem(life = !host.privateInput)
        val message = kay.chatUser(said, allowCue = !host.privateInput)
        kay.talked()
        Background.ask {
            com.kk.shurufa.online.AiBudget.asked(prefs)
            val r = runCatching {
                Llm.completeTarget(prefs, t, system, message,
                    onText = { s -> handler.post { if (id == chatRun) { pendingAnswer = s.trim(); onText(pendingAnswer) } } },
                    cancelled = { id != chatRun }, search = true)
            }
            handler.post {
                if (id != chatRun) return@post
                chatBusy = false
                SharkLife.thinking = rewriteBusy
                pendingSaid = ""; pendingAnswer = ""
                onDone(r.map { kay.heard(said, it) })
                host.haptics.play(HapticEvent.GESTURE)
            }
        }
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
        return KayHome.Voice(n.upto, n.preparing, n.nextMs, n.voiced, n.open)
    }

    /** Quiet: the keyboard goes away, the conversation changes or is cleared. */
    fun hush() = playback.stop()

    fun destroy() = playback.destroy()

    fun cancelRewrite() {
        rewriteRun++
        rewriteBusy = false
        SharkLife.thinking = chatBusy
    }

    /** 停止: what 小K had said so far stays in the conversation, and so does what it was asked. */
    fun stopAnswer() {
        hush()
        chatRun++
        if (pendingSaid.isNotEmpty()) {
            if (pendingAnswer.isNotEmpty()) kay.heard(pendingSaid, "$pendingAnswer…") else kay.talk += Kay.Turn(true, pendingSaid)
            pendingSaid = ""; pendingAnswer = ""
        }
        chatBusy = false
        SharkLife.thinking = rewriteBusy
    }

    /** Leaving stops a run that is still streaming. */
    fun cancel() {
        stopAnswer()
        cancelRewrite()
    }
}
