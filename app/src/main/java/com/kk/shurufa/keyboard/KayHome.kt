package com.kk.shurufa.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import com.kk.shurufa.Prefs
import com.kk.shurufa.ime.Babble
import java.time.LocalDate
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 小K's page, where the keyboard was when the 小K key is tapped: 小K on the left, large and alive,
 * what it says in a bubble over it; on the right, small, the three things it does (改写, 翻译, 聊天).
 * Picking one brings the keyboard back with 小K's strip above it.
 *
 * What it says is decided by [KayMind], how it is held by [SharkBody], and [SpeechBubble] draws the
 * words. Here they come together: the face goes with the words as they come out, the mouth with the
 * sounds. Tap 小K and it answers, stroke its head and it purrs, hold it for a fortune; tap the bubble
 * and it goes on. After a little while with nobody there it settles to sleep.
 */
@SuppressLint("ViewConstructor")
class KayHome(context: Context, prefs: Prefs) : KbView(context, prefs) {
    /** "rewrite", "translate", "chat", "all" (the conversation), "setup". */
    var onChoose: ((String) -> Unit)? = null
    var onFeedback: (() -> Unit)? = null
    /** Local line, and whether the second beat was heard. Null clears an earlier topic. */
    var onScene: ((SharkTalk.Scene?, Boolean) -> Unit)? = null
    var onPoke: (() -> Unit)? = null

    var kayName = "小K"
    var line = ""
    /** An AI service is set up (翻译 works without one). */
    var aiReady = true
    var provider = ""
    var place: String? = null
    var placeOk: Boolean? = null
    /** Turns in the conversation so far (a way back to it when there are any). */
    var talks = 0
    /** Characters typed today, as many as were counted (0: not known). */
    var typedToday = 0
    /** Lines an AI wrote for 小K today, said among its own. */
    var extraLines: List<String> = emptyList()

    /**
     * 朗读: off (a speaker crossed out) each time the page opens. On, what 小K says in its bubble
     * is said out loud, and the words come out in the bubble as they are said, not ahead.
     */
    var voiceOn = false
        set(v) { field = v; if (!v) voiced = "" }
    /** The 朗读 key was tapped. */
    var onVoice: (() -> Unit)? = null
    /** Says words out loud, in some manner. */
    var speak: ((String, Manner) -> Unit)? = null
    /** Where the voice is in [words] (null: not saying them, or done). */
    var voiceAt: ((String) -> Voice?)? = null
    /** [upto] characters said; [nextMs] until that changes (0: it says when); [voiced]: a sound, not a pause; [open]: the mouth, if known. */
    class Voice(val upto: Int, val preparing: Boolean, val nextMs: Long, val voiced: Boolean, val open: Boolean? = null)

    private class Card(val id: String, val title: String, val sub: String, val icon: String)
    private val cards = listOf(
        Card("rewrite", "改写", "润色 · 纠错", "ai"),
        Card("translate", "翻译", "中 · 英 · 俄", "translate"),
        Card("chat", "聊天", "说说话", "emoji"),
    )

    private val appear = Tween(1f)
    private val pressT = Tween(0f)
    private var pressed: String? = null
    private val hits = Hits()
    private val r = RectF()
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val ip = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val rnd = java.util.Random()
    internal var hour: () -> Int = { java.time.LocalTime.now().hour }
    internal var today: () -> LocalDate = { LocalDate.now() }
    private val animated get() = Motion.on(prefs) && !SharkLife.saver && !prefs.powerSave()
    private val privatePage get() = SharkLife.privateInput || prefs.incognito
    private val canChatter get() = animated && !privatePage && !prefs.kayQuiet

    internal val mind = KayMind(prefs, KayMemory(prefs), rnd)
    private val body = SharkBody(::dp, rnd)
    private val bubble = SpeechBubble(this)
    private fun moment() = KayMind.Moment(hour(), today(), privatePage, line, extraLines.takeIf { prefs.kayAiGreet }.orEmpty(), typedToday, talks)

    init {
        readable {
            hits.all().map { (id, rect) ->
                val label = when {
                    id == "poke" -> if (saying) "$kayName，$text，摸摸头" else "摸摸$kayName 的头"
                    id == "say" -> "$text，接着听"
                    id.startsWith("pick:") -> ask?.options?.getOrNull(id.drop(5).toInt())?.label.orEmpty()
                    id == "all" -> "查看对话，共 $talks 句"
                    id == "voice" -> if (voiceOn) "关闭朗读" else "开启朗读"
                    id == "setup" -> "设置 AI 服务，改写和聊天要用"
                    else -> cards.first { it.id == id }.let { card ->
                        if (!aiReady && id != "translate") "${card.title}，先设置 AI" else "${card.title}，${card.sub}"
                    }
                }
                Readable(label, rect) { touchStarted(); choose(id) }
            }
        }
    }

    // ---- what it is saying ----

    private var speech: Speech? = null
    private val queue = ArrayDeque<Say>()
    private var said: Say? = null
    /** The words in the bubble, new from character [from] on, each out at its time in [times] after [startedAt]. */
    private var text = ""
    private var from = 0
    private var times = LongArray(0)
    private var startedAt = 0L
    private var until = 0L
    /** All of it is wanted now (the bubble was tapped). */
    private var hurried = false
    /** What the voice is saying of [text], and how long the words stay after. */
    private var voiced = ""
    private val saying get() = text.isNotEmpty() && Motion.now() < until
    /** Waiting to be answered. */
    private var ask: SharkAsk? = null
    private var pendingScene: SharkTalk.Scene? = null
    private var sceneAt = 0L

    /** When something last happened on the page (opened, a word said, a touch). */
    private var activeAt = 0L
    /** Dialogue can keep it breathing for a few seconds. Only the person can renew playtime. */
    private var touchedAt = 0L
    private val rhythm = PatRhythm()
    private val recoverAt get() = rhythm.recoverAt
    private val idleTick = Runnable { idle() }
    private var nextLine: Runnable? = null

    /** The page comes into view: the cascade plays, and 小K starts with what is on its mind. */
    fun entered() {
        stopCallbacks()
        onScene?.invoke(null, false)
        if (animated) { appear.set(0f); appear.animateTo(1f, dur(520), Motion.LINEAR) } else appear.set(1f)
        body.settle()
        reel = emptyList(); held = null; lastPat = 0L; rhythm.reset()
        text = ""; voiced = ""; until = 0L; bubble.clear()
        mind.entered()
        activeAt = Motion.now(); touchedAt = activeAt
        if (!prefs.kayQuiet) {
            if (animated) after(380) { begin(mind.opener(moment())) } else begin(mind.opener(moment()))
        }
        invalidate()
    }

    /** The words in the bubble now, and what it is waiting to be told. */
    internal val words get() = text
    internal val asking get() = ask
    internal fun rectOf(id: String) = RectF(hits.rect(id) ?: error("not on the page: $id"))

    /** [s] from its first word; whatever it was saying is dropped. */
    internal fun begin(s: Speech) {
        cancelLine()
        removeCallbacks(idleTick)
        ask = null
        speech = s
        queue.clear()
        if (animated) queue.addAll(s.says) else {
            // nothing moves: what belongs together stands there together
            for (one in s.says) {
                val last = queue.lastOrNull()
                if (one.more && last != null) queue[queue.lastIndex] = Say(Script.of(last.text + "\n" + one.text), last.manner, last.more, last.breathMs, one.holdMs, last.scene, last.reply, one.ask)
                else queue += one
            }
        }
        s.film?.let { if (animated) reel(it) }
        s.move?.let(::move)
        speakNext()
    }

    private fun speakNext() {
        val s = queue.removeFirstOrNull() ?: return
        put(s)
        val next = queue.firstOrNull()
        after(outMs(s) + (next?.breathMs ?: 0L)) { if (next != null) speakNext() else spoken() }
    }

    /** All said. A question waits for its answer; otherwise the words stay a while and it goes quiet. */
    private fun spoken() {
        val s = said ?: return
        val now = Motion.now()
        until = now + s.holdMs
        val a = s.ask
        if (a != null) {
            ask = a
            until = now + ASK_MS
            bubble.offer(a.options.map { chipWidth(it.label, textSp = Ui.LABEL) })
            after(ASK_MS) { ask = null; begin(Speech(Say.of(a.alone))) }
            readerChanged()
        } else quietAgain(s.holdMs + (speech?.gapMs ?: 2200L) * (if (mind.mood == "话痨") 6 else 10) / 10)
        invalidate()
    }

    /** The words of [s] into the bubble, and out loud when the speaker is on. */
    private fun put(s: Say) {
        val now = Motion.now()
        pendingScene = s.scene?.takeUnless { s.reply || privatePage }
        sceneAt = now
        onScene?.invoke(s.scene?.takeUnless { privatePage }, s.reply)
        val goesOn = s.more && text.isNotEmpty() && bubble.visible
        from = if (goesOn) text.length + 1 else 0
        text = if (goesOn) text + "\n" + s.text else s.text
        said = s
        times = Cadence.times(s.text)
        hurried = false
        startedAt = now; activeAt = now
        until = now + (if (animated) Cadence.length(s.text) else 0L) + s.holdMs + (queue.firstOrNull()?.breathMs ?: 0L)
        held = null
        voiced = ""
        if (voiceOn && s.text.isNotBlank()) { voiced = s.text; speak?.invoke(s.text, s.manner) }
        bubble.show(text, from, quiet = s.manner == Manner.LOW || s.manner == Manner.HUM, widths = emptyList(), animated = animated)
        readerChanged(); invalidate()
    }

    /** About how long [s] takes to come out: typed, or said, which is slower ([after] waits for the voice itself). */
    private fun outMs(s: Say) = when {
        !animated && !voiceOn -> 0L
        !voiceOn -> Cadence.length(s.text)
        prefs.kaySound == "read" -> s.text.length * 200L
        else -> Babble.about(s.text, prefs.kayVoice(s.manner))
    }

    /** The bubble was tapped: the rest of the words at once; all there, the next thing it has to say. */
    private fun goOn() {
        val now = Motion.now()
        if (text.isEmpty()) return
        if (!hurried && speaking() == null && now < startedAt + (times.lastOrNull() ?: 0L)) { hurried = true; invalidate(); return }
        if (speaking() != null && !hurried) { hurried = true; invalidate(); return }
        if (ask != null) return
        if (queue.isNotEmpty()) { cancelLine(); speakNext() } else begin(mind.idle(moment()))
    }

    private fun speaking() = if (voiceOn && voiced.isNotEmpty()) voiceAt?.invoke(voiced) else null

    /** Only an accepted new topic can cancel the previous one. Touch down can still be a drag. */
    private fun cancelLine() {
        nextLine?.let { removeCallbacks(it) }
        nextLine = null
    }

    /** A replay can start in the middle of a joke. Wait for the end of the actual clip,
     * including its internal pauses, but never let a stalled reader block the page. */
    private fun after(ms: Long, action: () -> Unit) {
        cancelLine()
        val limit = Motion.now() + ms + 8000L
        nextLine = object : Runnable {
            override fun run() {
                if (nextLine !== this) return
                if (!isShown || windowVisibility != VISIBLE) { nextLine = null; return }
                val voice = speaking()
                if (voice != null && Motion.now() < limit) {
                    postDelayed(this, voice.nextMs.coerceIn(90L, 240L))
                    return
                }
                nextLine = null
                action()
            }
        }.also { postDelayed(it, ms) }
    }

    private fun quietAgain(ms: Long) {
        removeCallbacks(idleTick)
        if (canChatter && Motion.now() + ms - touchedAt < PLAY_MS) postDelayed(idleTick, ms)
    }

    /** Nobody has done anything for a while: it goes on with its own things. */
    private fun idle() {
        if (!isShown || windowVisibility != VISIBLE || !canChatter || Motion.now() - touchedAt >= PLAY_MS) return
        if (nextLine != null || speaking() != null || ask != null) { quietAgain(1000); return }
        if (rnd.nextInt(10) < 2 && !body.acting) move("roam")
        begin(mind.idle(moment()))
    }

    /** 朗读 turned on: what is in the bubble is said again from the start, out loud; else a hello. */
    fun voiceTurnedOn() {
        val s = said
        if (s != null && saying) {
            // the rest of the speech goes on after it, and a question stays a question
            voiced = text; hurried = false; from = 0
            times = Cadence.times(text); startedAt = Motion.now()
            until = startedAt + Cadence.length(text) + s.holdMs
            speak?.invoke(text, s.manner)
            bubble.show(text, 0, quiet = s.manner == Manner.LOW || s.manner == Manner.HUM, widths = emptyList(), animated = animated)
            if (ask != null) { ask = null; after(outMs(s)) { spoken() } }
            else if (nextLine == null && queue.isEmpty()) quietAgain(outMs(s) + 5000L)
        } else if (nextLine == null) begin(Speech(Say.of(SharkTalk.deal(SharkTalk.VOICE_ON), holdMs = 2600L)))
        invalidate()
    }

    // ---- what is done to it ----

    private var sleepingAtDown = false
    private fun touchStarted() {
        val now = Motion.now()
        // Snapshot before touch resets the idle clock. Recovery also closes the eyes but cannot be interrupted.
        sleepingAtDown = animated && now >= recoverAt && (now - touchedAt >= PLAY_MS ||
            reelPose(now)?.face == Shark.Face.SLEEP || SharkLife.sleeping(now))
        touchedAt = now; activeAt = touchedAt
        removeCallbacks(idleTick)
        removeCallbacks(release)
        removeCallbacks(longPress)
        longFired = false
    }

    private fun stopCallbacks() {
        pendingScene = null
        cancelLine(); queue.clear(); ask = null
        removeCallbacks(idleTick); removeCallbacks(release); removeCallbacks(longPress)
        pressed = null; longFired = false; stroking = false; pressT.set(0f)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) stopCallbacks()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopCallbacks()
    }

    private var lastPat = 0L

    /** Woken: a start, and the end of a dream. */
    fun wake() {
        touchStarted()
        sleepingAtDown = false
        reel = emptyList()
        rhythm.reset(); lastPat = 0L
        mind.freshPokes()
        SharkLife.startle(Motion.now())
        if (!privatePage) {
            val scene = SharkTalk.deal(SharkTalk.WOKE)
            hold(Shark.Pose(Shark.Face.SURPRISED), 420)
            begin(Speech(listOf(Say(scene.one, holdMs = 2600L, scene = scene)), gapMs = 6000L))
        }
        move("hop")
        onPoke?.invoke()
        invalidate()
    }

    private fun poke() {
        val t = Motion.now()
        if (t < recoverAt) return
        if (sleepingAtDown && !privatePage) { wake(); return }
        hold(Shark.Pose(Shark.Face.PAT, blush = true), 520)
        val beat = rhythm.tap(t)
        if (beat == 0) return
        val before = lastPat
        val fast = t - before < 400L
        lastPat = t
        // poked fast, again and again: dizzy
        if (beat == 5) {
            begin(Speech(Say.of(SharkTalk.deal(SharkTalk.DIZZY), Manner.DROWSY, holdMs = 1550L), move = "dizzy", gapMs = 4000L))
            onPoke?.invoke()
            return
        }
        // Let the first line finish instead of restarting audio on every tap.
        val scene = pendingScene?.takeIf { !privatePage && t - sceneAt in 0L..8500L }
        if ((beat > 1 && fast) || (scene != null && t - sceneAt < 600L) || ask != null) {
            move(if (beat == 2) "wiggle" else "shake")
            onPoke?.invoke()
            return
        }
        if (before == 0L || t - before > 8500L) mind.freshPokes()
        val broken = speech?.thread == true && queue.isNotEmpty()
        // The finger gets an immediate response. A second line waits for the first if that is
        // still being said, even for a slow phone reader or repeated touches.
        if (scene != null && speaking() != null) {
            after(100L) { if (pendingScene == scene && !privatePage) begin(mind.poked(moment(), scene, false)) }
        } else begin(mind.poked(moment(), scene, broken))
        onPoke?.invoke()
    }

    /** Held: today's fortune. */
    private fun fortune() = begin(mind.fortune(moment(), animated))

    private fun move(kind: String) {
        if (!animated) return
        body.move(kind, Motion.now(), area.width(), area.height())
        invalidate()
    }

    /** A face held for a moment over the one that goes with the words. */
    private var held: Shark.Pose? = null
    private var heldUntil = 0L
    private fun hold(pose: Shark.Pose, ms: Long) { held = pose; heldUntil = Motion.now() + ms; invalidate() }

    /** A little film of something it does. */
    private var reel: List<Pair<Shark.Pose, Int>> = emptyList()
    private var reelAt = 0L
    private fun reel(name: String) { reel = SharkLife.film(name); reelAt = Motion.now(); invalidate() }
    private fun reelPose(now: Long): Shark.Pose? {
        var t = now - reelAt
        for ((p, ms) in reel) { if (t < ms) return p; t -= ms }
        reel = emptyList()
        return null
    }
    private fun reelWait(now: Long): Long {
        var t = now - reelAt
        for ((_, ms) in reel) { if (t < ms) return ms - t; t -= ms }
        return Long.MAX_VALUE
    }

    /** How far along item [i] of the cascade is (0 to 1), eased. */
    private fun stage(i: Int): Float {
        val p = ((appear.value - i * 0.12f) / 0.55f).coerceIn(0f, 1f)
        return Motion.ENTER.getInterpolation(p)
    }

    private val area = RectF()
    private var sharkX = 0f; private var sharkY = 0f; private var sharkSize = 0f

    override fun onDraw(c: Canvas) {
        val t = theme
        c.drawColor(t.background)
        hits.clear()
        val now = Motion.now()
        val animate = animated
        val resting = now - touchedAt >= PLAY_MS
        if (!animate) appear.set(1f)
        val pad = dp(Ui.EDGE + 2f)
        val w = width.toFloat(); val h = height.toFloat()
        // the right side: narrow; a quiet line on top (where the internet sees us, the model), the three below
        val colW = minOf(dp(150f), w * 0.36f)
        val colR = w - pad; val colL = colR - colW
        drawInfo(c, pad, colR, w)
        drawCards(c, colL, colR, h, now)
        // the left side: 小K, its words over it
        area.set(pad, dp(26f), colL - dp(10f), h - dp(10f))
        val s0 = stage(0)
        val size = minOf(dp(96f), area.width() * 0.47f, area.height() * 0.5f)
        // breathing: a slow rise and fall while something happens on the page (it talks, it is
        // touched); a while after that it settles and the page stops redrawing until it acts again
        val calm = if (!animate || resting) 0f else ((BREATH_MS - (now - activeAt)) / BREATH_FADE_MS.toFloat()).coerceIn(0f, 1f)
        val slow = if (mind.mood == "困") 3400L else 2600L
        val breath = sin(2 * PI.toFloat() * (now % slow) / slow) * calm

        // said out loud: the words come out with the voice, and the bubble stays while it talks
        val vo = if (voiced.isNotEmpty()) voiceAt?.invoke(voiced) else null
        val hold = said?.holdMs ?: 0L
        if (voiced.isNotEmpty() && vo == null) { voiced = ""; until = maxOf(until, now + hold); hurried = true }
        if (vo != null) until = maxOf(until, now + hold)
        val live = !resting && text.isNotEmpty() && now < until
        val fresh = text.length - from
        val out = when {
            !live -> 0
            hurried || !animate && vo == null -> text.length
            vo != null -> from + (if (vo.preparing) 0 else vo.upto)
            else -> { var k = 0; while (k < fresh && times[k] <= now - startedAt) k++; from + k }
        }.coerceIn(0, text.length)
        val typing = live && out < text.length
        val sounding = animate && live && (vo?.voiced ?: (typing && out > from && !Babbled.mark(text[out - 1])))

        body.step(now, area.centerX(), area.bottom - size * 0.58f + (1 - s0) * dp(18f), size, breath, sounding, animate, area.width(), area.height())
        val x = body.x; val y = body.y
        sharkX = x; sharkY = y; sharkSize = size

        // the face: what is done to it, then what it is doing, then what it says, then just being there
        val (pose0, poseWait) = when {
            !animate -> Shark.Pose() to Long.MAX_VALUE
            resting -> Shark.Pose(Shark.Face.SLEEP, extra = Shark.Extra.Z, phase = 2) to Long.MAX_VALUE
            else -> SharkLife.frame(now, hour(), still = true)
        }
        if (now >= heldUntil) held = null
        val film = reelPose(now)
        val script = said?.script
        val worded = if (live && script != null && (typing || now < until - hold + FACE_MS || ask != null)) Script.FACES[script.faceAt(out - from)] else null
        val base = when {
            now < recoverAt -> when {
                recoverAt - now > 1750 -> Shark.Pose(Shark.Face.SURPRISED, extra = Shark.Extra.BANG)
                recoverAt - now > 800 -> Shark.Pose(Shark.Face.SLEEP)
                else -> Shark.Pose(Shark.Face.WINK, blush = true, wave = true)
            }
            stroking -> Shark.Pose(if (now / 900 % 3 == 2L) Shark.Face.HAPPY else Shark.Face.BLINK, blush = true, squash = animate && now / 450 % 2 == 0L, extra = if (strokeHearts) Shark.Extra.HEART else Shark.Extra.NONE)
            pressed == "poke" && !longFired -> Shark.Pose(Shark.Face.PAT, blush = true)
            else -> held ?: film ?: worded?.let { if (it.face == Shark.Face.CALM && pose0.face == Shark.Face.BLINK) it.copy(face = Shark.Face.BLINK) else it } ?: pose0
        }
        var pose = base.copy(flip = base.flip xor body.facingLeft)
        // talking, the mouth opens and shuts with the sounds, on whatever face it is making
        if (animate && (typing || sounding) && film == null && pose.face in TALKING)
            pose = pose.copy(mouth = if (sounding && (vo?.open ?: if (vo != null) now / 95 % 2 == 0L else (out - from) % 2 == 1)) Shark.Mouth.OPEN else Shark.Mouth.SHUT)
        // the bubble says it: no mark beside its head as well
        if (live && (pose.extra == Shark.Extra.BANG || pose.extra == Shark.Extra.Z)) pose = pose.copy(extra = Shark.Extra.NONE)
        // a finger somewhere else on the page: it looks over there
        if (pressed != null && pressed != "poke" && !stroking && pose.look == 0 && pressed != "say") pose = pose.copy(look = if (body.facingLeft) -1 else 1)
        // Its shadow stays on the seabed as it hops.
        val homeY = area.bottom - size * 0.58f
        val shadow = size * 0.41f * (1f - ((homeY - y) / size.coerceAtLeast(1f)).coerceIn(0f, 0.38f))
        bg.color = Colors.fade(t.accent, 0.11f * s0)
        c.drawOval(x - shadow, area.bottom - dp(6f), x + shadow, area.bottom + dp(1f), bg)
        c.save()
        c.translate(x, y + size * 0.4f); c.rotate(body.rot); c.scale(body.sx, body.sy); c.translate(0f, -size * 0.4f)
        Shark.drawCrisp(c, 0f, 0f, size, pose, alpha = (255 * s0).toInt())
        c.restore()
        // 朗读, in the corner below 小K: crossed out (quiet) until it is turned on
        val vs = dp(Ui.CHIP_H)
        r.set(area.left, area.bottom - vs, area.left + vs, area.bottom)
        drawChip(c, r, "", if (voiceOn) ChipStyle.ACTIVE else ChipStyle.SOFT, pressed = pressed == "voice",
            icon = if (voiceOn) "speaker" else "mute", alpha = s0)
        if (s0 > 0f) hits.add("poke", x - size * 0.7f, y - size * 0.65f, x + size * 0.7f, y + size * 0.6f)
        hits.add("voice", r, slop = dp(6f))
        // the words
        if (!live && bubble.visible) { bubble.hide(if (animate) 200L else 0L); if (resting) queue.clear() }
        val more = live && !typing && queue.isNotEmpty() && queue.first().more
        // a hop bumps it up a little; its place is over the shark's head at rest
        val rest = homeY - size * 0.62f
        bubble.draw(c, area, x + size * 0.03f, rest - (homeY - y).coerceAtLeast(0f) * 0.45f, rest, if (live) out else text.length, more, now, s0)
        if (live && bubble.visible) {
            hits.add("say", bubble.rect, slop = dp(4f))
            val a = ask
            if (a != null) for ((i, chip) in bubble.chipRects.withIndex()) {
                val id = "pick:$i"
                drawChip(c, chip, a.options[i].label, ChipStyle.ACTIVE, pressed = pressed == id, textSp = Ui.LABEL)
                hits.add(id, chip, slop = dp(5f))
            }
        }
        if (animate && (appear.running || pressT.running || body.moving || bubble.moving || stroking)) { postShortFrame(); return }
        // at rest: the next frame comes when something changes — a blink, the next character of
        // the bubble, its end, a held face ending — and while it breathes, 15 frames a second
        var wait = poseWait
        if (vo != null) wait = minOf(wait, if (vo.nextMs > 0) minOf(vo.nextMs, 95L) else 95L)
        else if (typing) wait = minOf(wait, (times[(out - from).coerceIn(0, times.lastIndex)] - (now - startedAt)).coerceAtLeast(1L))
        if (bubble.rising || body.bobbing) wait = minOf(wait, 33L)
        if (more) wait = minOf(wait, SpeechBubble.DOT_MS)
        if (now < recoverAt) wait = minOf(wait, when (val left = recoverAt - now) { in 1..800 -> left; in 801..1750 -> left - 800; else -> left - 1750 })
        if (live) { wait = minOf(wait, until - now); if (worded != null && ask == null) wait = minOf(wait, (until - hold + FACE_MS - now).coerceAtLeast(16L)) }
        if (held != null) wait = minOf(wait, heldUntil - now)
        if (film != null) wait = minOf(wait, reelWait(now))
        body.homeIn(now)?.let { wait = minOf(wait, it) }
        if (calm > 0f) wait = minOf(wait, 66L)
        if (animate && !resting) wait = minOf(wait, PLAY_MS - (now - touchedAt))
        if (wait != Long.MAX_VALUE) invalidateIn(wait.coerceIn(16L, 60_000L))
    }

    /** The quiet line on top: the way back to the conversation, and who answers. */
    private fun drawInfo(c: Canvas, left: Float, right: Float, w: Float) {
        val t = theme
        tp.textSize = sp(Ui.CAPTION); tp.typeface = Ui.regular; tp.color = t.hint
        val top = dp(18f)
        val info = listOfNotNull(place, provider.takeIf { it.isNotEmpty() }).joinToString("  ·  ")
        if (!aiReady) {
            // said once for the two that need it, where the service's name will stand
            tp.textAlign = Paint.Align.RIGHT; tp.color = t.accent
            val s = "先设置 AI ›"
            c.drawText(s, right, top, tp)
            hits.add("setup", right - tp.measureText(s) - dp(8f), top - dp(18f), w, top + dp(8f))
        } else if (info.isNotEmpty()) {
            tp.textAlign = Paint.Align.RIGHT
            val shown = TextUtils.ellipsize(info, tp, w * 0.6f, TextUtils.TruncateAt.END).toString()
            c.drawText(shown, right, top, tp)
            if (place != null) {
                val dx = right - tp.measureText(shown) - dp(7f)
                bg.color = when (placeOk) { true -> t.good; false -> t.caution; null -> t.hint }
                c.drawCircle(dx, top - dp(4f), dp(2.6f), bg)
            }
        }
        if (talks > 0) {
            tp.textAlign = Paint.Align.LEFT; tp.color = t.accent
            val s = "对话 $talks 句 ›"
            c.drawText(s, left, top, tp)
            hits.add("all", left - dp(6f), top - dp(16f), left + tp.measureText(s) + dp(6f), top + dp(8f))
        }
    }

    private fun drawCards(c: Canvas, colL: Float, colR: Float, h: Float, now: Long) {
        val t = theme
        val gap = dp(8f)
        val rowH = minOf(dp(50f), (h - dp(40f) - 2 * gap) / 3)
        val colT = dp(28f) + ((h - dp(40f)) - 3 * rowH - 2 * gap) / 2
        val rad = Ui.radiusLarge(dp(prefs.keyRadiusDp), dp(1f))
        for ((i, card) in cards.withIndex()) {
            val s = stage(1 + i)
            if (s <= 0f) continue
            val y = colT + i * (rowH + gap)
            r.set(colL, y, colR, y + rowH)
            val press = if (pressed == card.id) pressT.value else 0f
            val sc = 1f - 0.04f * press
            c.save()
            c.translate((1 - s) * dp(20f), 0f)
            c.scale(sc, sc, r.centerX(), r.centerY())
            if (borders) face.shadow(c, r, rad, t, paper, s * (1f - press))
            face.fill(c, r, rad, t, paper, alpha = s)
            if (press > 0.01f) { bg.color = Colors.fade(t.accentSoft, 0.6f * press * s); c.drawRoundRect(r, rad, rad, bg) }
            val dim = !aiReady && card.id != "translate"
            ip.color = Colors.fade(if (dim) t.hint else t.accent, s); ip.strokeWidth = dp(1.6f)
            val iconX = r.left + dp(18f)
            Icons.draw(c, card.icon, iconX, r.centerY(), dp(19f), ip)
            tp.textAlign = Paint.Align.LEFT; tp.textSize = sp(Ui.BODY); tp.typeface = Ui.medium
            tp.color = Colors.fade(if (dim) t.inkSoft else t.ink, s)
            val tx = iconX + dp(17f)
            c.drawText(card.title, tx, r.centerY() - dp(1f), tp)
            tp.textSize = sp(Ui.HINT); tp.typeface = Ui.regular; tp.color = Colors.fade(t.hint, s)
            c.drawText(TextUtils.ellipsize(card.sub, tp, (r.right - tx - dp(8f)).coerceAtLeast(0f), TextUtils.TruncateAt.END).toString(), tx, r.centerY() + dp(14f), tp)
            c.restore()
            hits.add(card.id, r)
        }
    }

    private fun choose(id: String) {
        when {
            id == "poke" -> poke()
            id == "say" -> goOn()
            id.startsWith("pick:") -> ask?.let { a ->
                val i = id.drop(5).toInt()
                if (i in a.options.indices) { ask = null; move("nod"); begin(mind.answer(moment(), a, i)); onPoke?.invoke() }
            }
            id == "voice" -> { onVoice?.invoke(); readerChanged() }
            else -> { cancelLine(); onChoose?.invoke(if (id != "translate" && id != "all" && !aiReady) "setup" else id) }
        }
    }

    // ---- touch ----

    private val release = Runnable { pressed = null; invalidate() }
    private var downX = 0f; private var downY = 0f; private var lastX = 0f; private var lastY = 0f
    /** A hand going back and forth over it. */
    private var stroking = false
    private var strokeHearts = false
    private var stroked = 0f
    private var purrAt = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchStarted()
                pressed = hits.at(e.x, e.y)
                downX = e.x; downY = e.y; lastX = e.x; lastY = e.y
                stroking = false; stroked = 0f; purrAt = 0f; strokeHearts = false
                if (pressed == "poke") {
                    body.press(true, animated)
                    if (!sleepingAtDown && Motion.now() >= recoverAt) postDelayed(longPress, LongPress.delay(520))
                }
                if (pressed != null) {
                    onFeedback?.invoke()
                    if (cards.any { pressed == it.id }) {
                        pressT.set(0f); pressT.animateTo(1f, if (animated) dur(90) else 0L, Motion.ENTER)
                    }
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val step = hypot(e.x - lastX, e.y - lastY)
                lastX = e.x; lastY = e.y
                if (pressed == "poke" && !longFired) {
                    val near = abs(e.x - sharkX) < sharkSize * 0.95f && abs(e.y - sharkY) < sharkSize * 0.95f
                    if (near) {
                        if (!stroking && hypot(e.x - downX, e.y - downY) > dp(10f) && !sleepingAtDown && Motion.now() >= recoverAt) startStroking()
                        if (stroking) stroke(e.x, step)
                    } else if (stroking) endStroking() else { removeCallbacks(longPress); pressed = null; body.press(false, animated) }
                    invalidate()
                } else if (pressed != null && hits.at(e.x, e.y) != pressed) {
                    removeCallbacks(longPress)
                    pressed = null; pressT.set(0f); invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                val p = pressed
                if (p == "poke") body.press(false, animated)
                if (stroking) { endStroking(); return true }
                if (longFired) { longFired = false; pressed = null; invalidate(); return true }
                if (p != null && hits.at(e.x, e.y) == p) choose(p)
                else if (nextLine == null && queue.isEmpty()) quietAgain(6000)
                if (animated && cards.any { p == it.id }) {
                    pressT.animateTo(0f, dur(160), Motion.ENTER)
                    postDelayed(release, dur(160))
                } else {
                    pressed = null; pressT.set(0f)
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(longPress); longFired = false
                if (pressed == "poke") body.press(false, animated)
                if (stroking) endStroking()
                pressed = null; pressT.set(0f)
                if (nextLine == null && queue.isEmpty()) quietAgain(6000)
                invalidate()
            }
        }
        return true
    }

    /** The finger goes back and forth on its head: eyes shut, it leans after the hand and purrs. */
    private fun startStroking() {
        removeCallbacks(longPress)
        stroking = true
        // what was asked waits; anything else it was saying can go
        if (ask == null) begin(Speech(Say.of(SharkTalk.deal(SharkTalk.PURR), Manner.LOW, holdMs = 60_000L), gapMs = 60_000L))
    }

    private fun stroke(x: Float, step: Float) {
        touchedAt = Motion.now(); activeAt = touchedAt
        stroked += step
        body.stroke((x - area.centerX()) / (sharkSize * 0.6f).coerceAtLeast(1f), animated)
        if (stroked - purrAt > dp(64f)) {
            purrAt = stroked
            onPoke?.invoke()
            strokeHearts = !strokeHearts && stroked > dp(150f)
        }
    }

    private fun endStroking() {
        stroking = false; strokeHearts = false; pressed = null
        body.stroke(null, animated); body.press(false, animated)
        if (ask == null) {
            hold(Shark.Pose(Shark.Face.HAPPY, blush = true), 500)
            begin(Speech(Say.of(SharkTalk.deal(SharkTalk.RUBBED), Manner.LOW), gapMs = 4200L))
        }
        invalidate()
    }

    private var longFired = false
    private val longPress = Runnable {
        if (pressed == "poke" && isShown && windowVisibility == VISIBLE) {
            longFired = true
            body.press(false, animated)
            onPoke?.invoke(); fortune()
        }
    }

    private companion object {
        /** How long after the last thing on the page 小K keeps breathing, and how long it takes to settle. */
        const val BREATH_MS = 6_000L
        const val BREATH_FADE_MS = 2_000L
        /** How long it goes on by itself after the last touch. */
        const val PLAY_MS = 75_000L
        /** How long the last face stays after the last word. */
        const val FACE_MS = 1_500L
        /** How long a question waits. */
        const val ASK_MS = 14_000L
        /** Faces whose mouth can talk; the others have one that says enough. */
        val TALKING = setOf(Shark.Face.CALM, Shark.Face.BLINK, Shark.Face.HAPPY, Shark.Face.DOWN, Shark.Face.LOOKUP, Shark.Face.WINK, Shark.Face.STAR, Shark.Face.SMUG, Shark.Face.PAT, Shark.Face.SAD, Shark.Face.SURPRISED)
    }
}

/** What makes no sound. */
internal object Babbled {
    fun mark(ch: Char) = !ch.isLetterOrDigit()
}
