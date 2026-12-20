package com.kk.shurufa.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import com.kk.shurufa.Prefs
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * 小K's page, where the keyboard was when the 小K key is tapped: 小K on the left, large and
 * alive, its words in a bubble over it; on the right, small, the three things it does (改写,
 * 翻译, 聊天). Picking one brings the keyboard back with 小K's strip above it.
 *
 * It breathes, leans into a turn, crouches before a hop and squashes when it lands. Tap the
 * shark to talk, or pop its bubble for a silent wink. After a little while it settles to sleep.
 */
@SuppressLint("ViewConstructor")
class KayHome(context: Context, prefs: Prefs) : KbView(context, prefs) {
    /** "rewrite", "translate", "chat", "all" (the conversation), "setup". */
    var onChoose: ((String) -> Unit)? = null
    var onFeedback: (() -> Unit)? = null
    /** 小K was poked (for a buzz). */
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
    /** Says [words] out loud. */
    var speak: ((String) -> Unit)? = null
    /** Where the voice is in [words] (null: not saying them, or done). */
    var voiceAt: ((String) -> Voice?)? = null
    /** [upto] characters said; [nextMs] until that changes (0: it says when); [voiced]: a sound, not a pause. */
    class Voice(val upto: Int, val preparing: Boolean, val nextMs: Long, val voiced: Boolean)
    /** What the voice is saying of [bubble] (from [bubbleFrom] on), and how long the bubble stays after. */
    private var voiced = ""
    private var voicedHold = 0L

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
    private val animated get() = Motion.on(prefs) && !SharkLife.saver && !prefs.powerSave()
    private val privatePage get() = SharkLife.privateInput || prefs.incognito
    private val canChatter get() = animated && !privatePage

    init {
        readable {
            hits.all().map { (id, rect) ->
                val label = when (id) {
                    "poke" -> if (Motion.now() < bubbleUntil) "$kayName，$bubble，摸摸头" else "摸摸$kayName 的头"
                    "pop" -> "戳破小泡泡"
                    "all" -> "查看对话，共 $talks 句"
                    "voice" -> if (voiceOn) "关闭朗读" else "开启朗读"
                    else -> cards.first { it.id == id }.let { card ->
                        if (!aiReady && id != "translate") "${card.title}，先设置 AI" else "${card.title}，${card.sub}"
                    }
                }
                Readable(label, rect) { touchStarted(); choose(id) }
            }
        }
    }

    // ---- 小K's motion on this page ----

    /** Where it is, as an offset from its place (px). */
    private val posX = Tween(0f)
    private val posY = Tween(0f)
    private var facingLeft = false
    private var act: String? = null
    private var actAt = 0L
    private var actMs = 0L
    /** When it goes back to its place after wandering off. */
    private var homeAt = 0L
    private var lean = 0f
    private var lastX = 0f
    private var lastFrame = 0L
    private val area = RectF()

    // ---- what it says ----

    private var bubble = ""
    /** Characters of [bubble] already said (a joke's answer goes on after its set-up). */
    private var bubbleFrom = 0
    private var bubbleAt = 0L
    private var bubbleUntil = 0L
    /** When something last happened on the page (opened, a word said, a touch). */
    private var activeAt = 0L
    /** Dialogue can keep it breathing for a few seconds. Only the person can renew playtime. */
    private var touchedAt = 0L
    private var popAt = -1L
    private var bubblePop = 0L
    private var thread: List<String> = emptyList()
    private var threadAt = 0
    private var threads = 0
    private var joking = false
    private var pokes = 0
    private val idleTick = Runnable { idle() }
    private var nextLine: Runnable? = null

    /** The page comes into view: the cascade plays, and 小K starts with its line of the day. */
    fun entered() {
        stopCallbacks()
        if (animated) { appear.set(0f); appear.animateTo(1f, dur(520), Motion.LINEAR) } else appear.set(1f)
        posX.set(0f); posY.set(0f); act = null; homeAt = 0L; facingLeft = false
        thread = emptyList(); threadAt = 0; threads = 0; joking = false; pokes = 0
        bubble = ""; voiced = ""; bubbleUntil = 0L; pokeTimes.clear(); override = null
        lastFrame = 0L; lean = 0f; popAt = -1L; dozing = false; turned = false
        activeAt = Motion.now(); touchedAt = activeAt
        if (animated) after(380) { say(opener(), 4200) } else say(opener(), 4200)
        quietAgain(9000)
        invalidate()
    }

    /**
     * The first thing it says: the line of the day the first time today; after that, by chance,
     * something for the hour, its mood this time, or (back soon) that you are back.
     */
    private fun opener(): String {
        if (privatePage) return "我在这儿安静地漂一会儿"
        val st = prefs.state
        val today = java.time.LocalDate.now().toString()
        val now = System.currentTimeMillis()
        val last = st.getLong(LAST_OPEN, 0L)
        st.edit().putLong(LAST_OPEN, now).apply()
        if (line.isNotEmpty() && st.getString(LINE_SAID, "") != today) { st.edit().putString(LINE_SAID, today).apply(); return line }
        mood = SharkTalk.MOODS.keys.random()
        if (now - last < 15 * 60_000L && rnd.nextInt(10) < 6) return SharkTalk.deal(SharkTalk.AGAIN)
        return when (rnd.nextInt(10)) {
            in 0..3 -> SharkTalk.deal(SharkTalk.MOODS.getValue(mood))
            in 4..7 -> SharkTalk.deal(when (java.time.LocalTime.now().hour) { in 5..10 -> SharkTalk.MORNING; in 11..13 -> SharkTalk.NOON; in 14..17 -> SharkTalk.AFTERNOON; in 18..22 -> SharkTalk.EVENING; else -> SharkTalk.NIGHT })
            8 -> if (line.isNotEmpty()) "今天的一言：$line" else SharkTalk.deal(SharkTalk.AGAIN)
            else -> SharkTalk.deal(SharkTalk.THREADS).first()
        }
    }
    private var mood = "开心"

    /** A face held for a while over what it would do (dozing, a sneeze, dizzy). */
    private var override: Shark.Pose? = null
    private var overrideUntil = 0L
    private fun hold(pose: Shark.Pose, ms: Long) { override = pose; overrideUntil = Motion.now() + ms; invalidate() }
    private var dozing = false

    private fun quietAgain(ms: Long) {
        removeCallbacks(idleTick)
        if (canChatter && Motion.now() + ms - touchedAt < PLAY_MS) postDelayed(idleTick, ms)
    }

    /** Only one punchline, fortune or greeting can be waiting. A new gesture takes precedence. */
    private fun after(ms: Long, action: () -> Unit) {
        nextLine?.let { removeCallbacks(it) }
        nextLine = Runnable {
            nextLine = null
            if (isShown && windowVisibility == VISIBLE) action()
        }.also { postDelayed(it, ms) }
    }

    private fun touchStarted() {
        touchedAt = Motion.now(); activeAt = touchedAt
        nextLine?.let { removeCallbacks(it) }; nextLine = null
        removeCallbacks(idleTick)
        removeCallbacks(release)
        removeCallbacks(longPress)
        longFired = false
        joking = false
    }

    private fun stopCallbacks() {
        nextLine?.let { removeCallbacks(it) }; nextLine = null
        removeCallbacks(idleTick); removeCallbacks(release); removeCallbacks(longPress)
        pressed = null; longFired = false; pressT.set(0f)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) stopCallbacks()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopCallbacks()
    }

    /** [text] in the bubble, typed out from character [from] (what is before it stays). */
    private fun say(text: String, holdMs: Long = 3200, from: Int = 0) {
        val now = Motion.now()
        if (from == 0 || bubble.isEmpty() || now > bubbleUntil) bubblePop = now
        bubble = text; bubbleFrom = from.coerceAtMost(text.length)
        bubbleAt = now; activeAt = now
        bubbleUntil = now + (if (animated) (text.length - bubbleFrom) * CHAR_MS else 0L) + holdMs
        voiced = ""
        if (voiceOn) {
            val words = text.substring(bubbleFrom)
            if (words.isNotBlank()) { voiced = words; voicedHold = holdMs; speak?.invoke(words) }
        }
        readerChanged(); invalidate()
    }

    /** About how long [text] takes to come out: typed, or (朗读 on) said, which is slower. */
    private fun sayTime(text: String) = if (voiceOn) text.length * VOICE_MS + 700L else text.length * CHAR_MS

    /** 朗读 turned on: what is in the bubble is said again from the start, out loud; else a hello. */
    fun voiceTurnedOn() {
        if (bubble.isNotEmpty() && Motion.now() < bubbleUntil) say(bubble, 3200)
        else say(SharkTalk.VOICE_ON.random(), 2600)
        quietAgain(9000)
    }

    /** Nobody has done anything for a while: it talks in threads; out of threads, it tells jokes. */
    private fun idle() {
        if (!isShown || windowVisibility != VISIBLE || !canChatter || Motion.now() - touchedAt >= PLAY_MS) return
        if (voiceOn && voiced.isNotEmpty() && voiceAt?.invoke(voiced) != null) {
            quietAgain(1000)
            return
        }
        if (threadAt < thread.size) {
            // the thread goes on: the next line follows the last after a breath
            val l = thread[threadAt++]
            say(l)
            if (l == "……") move("wiggle")
            quietAgain(sayTime(l) + 1600L + rnd.nextInt(900))
            return
        }
        // between threads, now and then, something of its own
        if (!joking && thread.isNotEmpty() && rnd.nextInt(100) < 22) { chance(); thread = emptyList(); return }
        if (!joking && threads < THREADS_BEFORE_JOKES) {
            val extra = extraLines.map { listOf(it) }
            thread = SharkTalk.deal(SharkTalk.THREADS, extra); threadAt = 0; threads++
            if (rnd.nextInt(10) < 4) move(listOf("roam", "hop", "shake").random())
            idle()
            return
        }
        if (!joking) {
            joking = true
            val l = SharkTalk.deal(SharkTalk.JOKES_START)
            say(l, 1800); move("hop")
            quietAgain(sayTime(l) + 2200)
            return
        }
        val j = SharkTalk.deal(SharkTalk.JOKES)
        val setUp = j.substringBefore('|'); val answer = j.substringAfter('|', "")
        say(setUp, 6000)
        val pause = sayTime(setUp) + 1900L
        after(pause) {
            val both = "$setUp\n——$answer"
            say(both, 3600, from = setUp.length)
            move(listOf("wiggle", "hop", "turn").random())
            if (rnd.nextInt(10) < 5) after(sayTime(answer) + 2600L) { say(SharkTalk.deal(SharkTalk.JOKE_AFTER), 2600) }
        }
    }

    /** Something it does by itself: a sneeze, a doze, a bubble, a stretch. */
    private fun chance() {
        when (rnd.nextInt(4)) {
            0 -> {
                val (a, b) = SharkTalk.deal(SharkTalk.SNEEZE).split('|').let { it[0] to it.getOrElse(1) { "" } }
                hold(Shark.Pose(Shark.Face.SURPRISED, squash = true), 500); move("shake"); say(a, 900)
                after(sayTime(a) + 700L) { say("$a\n$b", 2600, from = a.length) }
                quietAgain(sayTime(a) + sayTime(b) + 6000L)
            }
            1 -> {
                // it nods off until poked, or wakes by itself a while later
                dozing = true
                hold(Shark.Pose(Shark.Face.SLEEP, extra = Shark.Extra.Z, phase = 1), 7000)
                say(SharkTalk.deal(SharkTalk.DOZE), 5000)
                after(7000) { dozing = false; override = null; move("hop"); say(SharkTalk.deal(SharkTalk.WOKE)) }
                quietAgain(12000)
            }
            2 -> {
                hold(Shark.Pose(Shark.Face.LOOKUP, extra = Shark.Extra.BUBBLES, phase = 3), 2200)
                say(SharkTalk.deal(SharkTalk.BUBBLE)); quietAgain(7000)
            }
            else -> {
                hold(Shark.Pose(Shark.Face.HAPPY, squash = true), 300); move("hop")
                say(listOf("伸个懒腰～", "（活动一下鳍）", "坐久了要动一动").random()); quietAgain(7000)
            }
        }
    }

    /** Held: today's fortune, drawn once a day (asked again, it says what came out). */
    private fun fortune() {
        val st = prefs.state
        val today = java.time.LocalDate.now().toString()
        val had = if (privatePage) "" else st.getString(FORTUNE, "").orEmpty()
        joking = false
        if (had.substringBefore('\t') == today) {
            val f = had.substringAfter('\t')
            say("今天已经抽过啦：${f.substringBefore('|')}\n${f.substringAfter('|')}", 4200); move("wiggle")
            quietAgain(8000); return
        }
        val f = SharkTalk.deal(SharkTalk.FORTUNES)
        if (!privatePage) st.edit().putString(FORTUNE, "$today\t$f").apply()
        val result = "今日运势：${f.substringBefore('|')}\n${f.substringAfter('|')}"
        if (animated) {
            say(SharkTalk.DRAWING, 1200); move("dance")
            after(1500) { say(result, 5200); move("hop") }
        } else say(result, 5200)
        quietAgain(10000)
    }
    private val pokeTimes = ArrayDeque<Long>()

    /** Poked: something to do, and an answer that knows how often it was poked. */
    private fun poke() {
        val inThread = threadAt in 1 until thread.size
        thread = emptyList(); threadAt = 0
        hold(Shark.Pose(Shark.Face.PAT, blush = true), 620)
        // woken from a doze
        if (dozing) { dozing = false; override = null; move("hop"); say(SharkTalk.deal(SharkTalk.WOKE)); onPoke?.invoke(); quietAgain(6500); return }
        // poked fast, again and again: dizzy
        val t = Motion.now()
        pokeTimes.addLast(t); while (pokeTimes.isNotEmpty() && t - pokeTimes.first() > 2200) pokeTimes.removeFirst()
        if (pokeTimes.size >= 4) {
            pokeTimes.clear(); pokes++
            hold(Shark.Pose(Shark.Face.SURPRISED, extra = Shark.Extra.BANG), 1600); move("dizzy")
            say(SharkTalk.deal(SharkTalk.DIZZY), 2600); onPoke?.invoke(); quietAgain(6500); return
        }
        // a rare line, now and then
        if (rnd.nextInt(100) < 4) { pokes++; move("dance"); say(SharkTalk.deal(SharkTalk.RARE), 3000); onPoke?.invoke(); quietAgain(6500); return }
        pokes++
        joking = false
        move(listOf("wiggle", "hop", "roam", "turn", "shake", "dance").random())
        val tier = SharkTalk.POKED[(pokes - 1).coerceAtMost(SharkTalk.POKED.size - 1)]
        val l = if (inThread && rnd.nextInt(10) < 6) SharkTalk.deal(SharkTalk.INTERRUPTED) else SharkTalk.deal(tier)
        // a line and its follow-up: the second goes on after the first
        val first = l.substringBefore('|'); val then = l.substringAfter('|', "")
        say(first, if (then.isEmpty()) 2800 else 1000)
        if (then.isNotEmpty()) after(sayTime(first) + 900L) { say("$first\n$then", 2800, from = first.length) }
        onPoke?.invoke()
        quietAgain(6500)
    }

    private fun move(kind: String) {
        if (!animated) return
        val now = Motion.now()
        act = kind; actAt = now
        actMs = when (kind) { "wiggle" -> 760L; "hop" -> 640L; "turn" -> 620L; "shake" -> 640L; "dance" -> 1200L; "home" -> 820L; "dizzy" -> 1500L; else -> 820L }
        when (kind) {
            "roam" -> {
                // somewhere else in its corner, facing where it goes, back home in a while
                val maxX = (area.width() / 2 - dp(36f)).coerceAtLeast(0f)
                val tx = (rnd.nextFloat() * 2 - 1) * maxX
                val ty = -rnd.nextFloat() * area.height() * 0.18f
                facingLeft = tx < posX.value
                posX.animateTo(tx, actMs, Motion.MOVE); posY.animateTo(ty, actMs, Motion.MOVE)
                homeAt = now + actMs + 2600L + rnd.nextInt(1800)
            }
            "home" -> {
                facingLeft = posX.value > 0f
                posX.animateTo(0f, actMs, Motion.MOVE); posY.animateTo(0f, actMs, Motion.MOVE)
                homeAt = 0L
            }
            "turn" -> homeAt = if (posX.value != 0f) homeAt else now + 2400L
        }
        invalidate()
    }

    /** How far along item [i] of the cascade is (0 to 1), eased. */
    private fun stage(i: Int): Float {
        val p = ((appear.value - i * 0.12f) / 0.55f).coerceIn(0f, 1f)
        return Motion.ENTER.getInterpolation(p)
    }

    /** A little air bubble off its fin. It shares the breathing clock and never ticks on its own. */
    private fun drawPearl(c: Canvas, cx: Float, cy: Float, alpha: Float, now: Long, animate: Boolean) {
        val age = now - popAt
        val popping = animate && popAt >= 0L && age in 0L until POP_MS
        val ink = theme.accent
        val radius = dp(if (pressed == "pop") 9f else 11f)
        if (popping && age < 400L) {
            val p = age / 400f
            ip.strokeWidth = dp(1.6f)
            ip.color = Colors.fade(ink, alpha * 0.7f * (1f - p))
            c.drawCircle(cx, cy, radius * (1f + p * 0.65f), ip)
            c.save()
            c.rotate(18f, cx, cy)
            repeat(6) {
                val distance = radius * (1.1f + p * 0.82f)
                c.drawLine(cx, cy - distance, cx, cy - distance - dp(4f) * (1f - p), ip)
                c.rotate(60f, cx, cy)
            }
            c.restore()
            return
        }
        val scale = if (popping) Motion.ENTER.getInterpolation((age - 400L) / (POP_MS - 400L).toFloat()) else 1f
        c.save()
        c.scale(scale, scale, cx, cy + radius)
        bg.color = Colors.fade(ink, 0.11f * alpha)
        c.drawCircle(cx, cy, radius, bg)
        ip.strokeWidth = dp(1.45f)
        ip.color = Colors.fade(ink, 0.57f * alpha)
        c.drawCircle(cx, cy, radius, ip)
        c.drawCircle(cx - dp(12f), cy + dp(16f), dp(3f), ip)
        val edge = radius * 0.66f
        ip.color = Colors.fade(if (theme.dark) ink else theme.surface, alpha)
        ip.strokeWidth = dp(2.2f)
        c.drawArc(cx - edge, cy - edge, cx + edge, cy + edge, 202f, 62f, false, ip)
        c.restore()
    }

    override fun onDraw(c: Canvas) {
        val t = theme
        c.drawColor(t.background)
        hits.clear()
        val now = Motion.now()
        val animate = animated
        val resting = now - touchedAt >= PLAY_MS
        if (!animate) {
            appear.set(1f); posX.set(0f); posY.set(0f)
            act = null; homeAt = 0L; lean = 0f
        }
        val pad = dp(Ui.EDGE + 2f)
        val w = width.toFloat(); val h = height.toFloat()
        // the right side: narrow; a quiet line on top (where the internet sees us, the model), the three below
        val colW = minOf(dp(150f), w * 0.36f)
        val colR = w - pad; val colL = colR - colW
        tp.textSize = sp(Ui.CAPTION); tp.typeface = Ui.regular; tp.color = t.hint
        val top = dp(18f)
        val info = listOfNotNull(place, provider.takeIf { it.isNotEmpty() }).joinToString("  ·  ")
        if (info.isNotEmpty()) {
            tp.textAlign = Paint.Align.RIGHT
            val shown = TextUtils.ellipsize(info, tp, w * 0.6f, TextUtils.TruncateAt.END).toString()
            c.drawText(shown, colR, top, tp)
            if (place != null) {
                val dx = colR - tp.measureText(shown) - dp(7f)
                bg.color = when (placeOk) { true -> t.good; false -> t.caution; null -> t.hint }
                c.drawCircle(dx, top - dp(4f), dp(2.6f), bg)
            }
        }
        if (talks > 0) {
            tp.textAlign = Paint.Align.LEFT; tp.color = t.accent
            val s = "对话 $talks 句 ›"
            c.drawText(s, pad, top, tp)
            hits.add("all", pad - dp(6f), top - dp(16f), pad + tp.measureText(s) + dp(6f), top + dp(8f))
        }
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
            bg.color = if (pressed == card.id) Colors.blend(t.surface, t.accentSoft, 0.5f * press) else t.surface
            bg.alpha = (255 * s).toInt()
            c.drawRoundRect(r, rad, rad, bg)
            val dim = !aiReady && card.id != "translate"
            ip.color = Colors.fade(if (dim) t.hint else t.accent, s); ip.strokeWidth = dp(1.6f)
            val iconX = r.left + dp(18f)
            Icons.draw(c, card.icon, iconX, r.centerY(), dp(19f), ip)
            tp.textAlign = Paint.Align.LEFT; tp.textSize = sp(Ui.BODY); tp.typeface = Ui.medium
            tp.color = Colors.fade(if (dim) t.inkSoft else t.ink, s)
            val tx = iconX + dp(17f)
            c.drawText(card.title, tx, r.centerY() - dp(1f), tp)
            tp.textSize = sp(Ui.HINT); tp.typeface = Ui.regular; tp.color = Colors.fade(t.hint, s)
            c.drawText(TextUtils.ellipsize(if (dim) "先设置 AI" else card.sub, tp, (r.right - tx - dp(8f)).coerceAtLeast(0f), TextUtils.TruncateAt.END).toString(), tx, r.centerY() + dp(14f), tp)
            c.restore()
            hits.add(card.id, r)
        }
        // the left side: 小K, its words over it
        area.set(pad, dp(26f), colL - dp(10f), h - dp(10f))
        if (homeAt in 1..now && act == null) move("home")
        val s0 = stage(0)
        val face = minOf(dp(96f), area.width() * 0.47f, area.height() * 0.5f)
        val homeX = area.centerX(); val homeY = area.bottom - face * 0.58f
        // breathing: a slow rise and fall while something happens on the page (it talks, it is
        // touched); a while after that it settles and the page stops redrawing until it acts again
        val calm = if (!animate || resting) 0f else ((BREATH_MS - (now - activeAt)) / BREATH_FADE_MS.toFloat()).coerceIn(0f, 1f)
        val breath = sin(2 * PI.toFloat() * (now % 2600L) / 2600f) * calm
        var x = homeX + posX.value
        var y = homeY + posY.value + (1 - s0) * dp(18f) + breath * dp(2.2f)
        var rot = 0f; var sx = 1f; var sy = 1f + breath * 0.015f
        val a = act
        if (a != null) {
            val p = ((now - actAt).toFloat() / actMs).coerceIn(0f, 1f)
            fun hop(q: Float, height: Float) {
                // crouch, spring up stretched, land squashed, settle
                when {
                    q < 0.18f -> { val k = q / 0.18f; sy *= 1f - 0.12f * k; sx *= 1f + 0.08f * k }
                    q < 0.78f -> { val k = (q - 0.18f) / 0.6f; y -= height * sin(PI.toFloat() * k); sy *= 1f + 0.08f * sin(PI.toFloat() * k); sx *= 1f - 0.05f * sin(PI.toFloat() * k) }
                    else -> { val k = (q - 0.78f) / 0.22f; val d = sin(PI.toFloat() * k); sy *= 1f - 0.1f * d; sx *= 1f + 0.07f * d }
                }
            }
            when (a) {
                "wiggle" -> { rot = 11f * sin(2 * PI.toFloat() * 2.5f * p) * (1 - p); sx *= 1f + 0.03f * sin(2 * PI.toFloat() * 5 * p) * (1 - p) }
                "hop" -> hop(p, dp(22f))
                "turn" -> { hop(p, dp(10f)); if (p >= 0.5f && !turned) { facingLeft = !facingLeft; turned = true } }
                "shake" -> { x += dp(7f) * sin(2 * PI.toFloat() * 3.5f * p) * (1 - p); rot = -4f * sin(2 * PI.toFloat() * 3.5f * p) * (1 - p) }
                "dance" -> { hop((p * 2f) % 1f, dp(12f)); rot = 9f * sin(2 * PI.toFloat() * 2 * p) }
                "roam", "home" -> y -= dp(6f) * sin(PI.toFloat() * p)
                "dizzy" -> { rot = 18f * sin(2 * PI.toFloat() * 3 * p) * (1 - p * 0.6f); x += dp(5f) * sin(2 * PI.toFloat() * 1.5f * p) }
            }
            if (p >= 1f) { act = null; turned = false }
        }
        // leaning into where it goes, smoothed
        val dt = (now - lastFrame).coerceIn(1L, 100L).toFloat()
        val v = if (!animate || lastFrame == 0L) 0f else (x - lastX) / dt
        lean += ((v * 18f).coerceIn(-12f, 12f) - lean) * 0.25f
        lastX = x; lastFrame = now
        rot += lean
        val (pose0, poseWait) = when {
            !animate -> Shark.Pose() to Long.MAX_VALUE
            resting -> Shark.Pose(Shark.Face.SLEEP, extra = Shark.Extra.Z, phase = 2) to Long.MAX_VALUE
            else -> SharkLife.frame(now, java.time.LocalTime.now().hour, still = true)
        }
        // said out loud: the words come out with the voice, and the bubble stays while it talks
        val vo = if (voiced.isNotEmpty()) voiceAt?.invoke(voiced) else null
        if (voiced.isNotEmpty() && vo == null) { voiced = ""; bubbleUntil = now + voicedHold }
        if (vo != null) bubbleUntil = maxOf(bubbleUntil, now + voicedHold)
        val typing = animate && (vo?.voiced ?: (bubble.isNotEmpty() && now < bubbleAt + (bubble.length - bubbleFrom) * CHAR_MS))
        val held = override?.takeIf { now < overrideUntil }
        if (held == null) override = null
        val gesture = when {
            pressed == "pop" -> Shark.Pose(Shark.Face.LOOKUP, look = if (facingLeft) -1 else 1)
            pressed == "poke" && !longFired -> Shark.Pose(Shark.Face.PAT, blush = true, squash = animate)
            else -> held ?: pose0
        }
        var pose = gesture.copy(flip = gesture.flip xor facingLeft)
        // talking, the mouth opens and closes; a card pressed, it looks over there
        if (typing && pose.face == Shark.Face.CALM) pose = pose.copy(face = if ((now / 150) % 2 == 0L) Shark.Face.HAPPY else Shark.Face.CALM)
        if (pressed != null && pressed != "poke" && pose.look == 0) pose = pose.copy(look = if (facingLeft) -1 else 1)
        // Its shadow stays on the seabed as it hops. The air bubble has a fixed touch target.
        val shadow = face * 0.41f * (1f - ((homeY - y) / face.coerceAtLeast(1f)).coerceIn(0f, 0.38f))
        bg.color = Colors.fade(t.accent, 0.11f * s0)
        c.drawOval(x - shadow, area.bottom - dp(6f), x + shadow, area.bottom + dp(1f), bg)
        val pearlX = area.right - dp(21f)
        val pearlY = homeY - face * 0.16f
        val pearlVisible = area.width() >= dp(148f) && x + face * 0.54f < pearlX - dp(12f)
        if (pearlVisible) drawPearl(c, pearlX, pearlY - breath * dp(3f), s0, now, animate)
        c.save()
        c.translate(x, y + face * 0.4f); c.rotate(rot); c.scale(sx, sy); c.translate(0f, -face * 0.4f)
        Shark.drawCrisp(c, 0f, 0f, face, pose, alpha = (255 * s0).toInt())
        c.restore()
        if (s0 > 0f) {
            hits.add("poke", x - face * 0.7f, y - face * 0.65f, x + face * 0.7f, y + face * 0.6f)
            if (pearlVisible) hits.add("pop", pearlX - dp(22f), pearlY - dp(22f), pearlX + dp(22f), pearlY + dp(22f))
        }
        // 朗读, in the corner below 小K: crossed out (quiet) until it is turned on
        val vs = dp(Ui.CHIP_H)
        r.set(area.left, area.bottom - vs, area.left + vs, area.bottom)
        drawChip(c, r, "", if (voiceOn) ChipStyle.ACTIVE else ChipStyle.SOFT, pressed = pressed == "voice",
            icon = if (voiceOn) "speaker" else "mute", alpha = s0)
        hits.add("voice", r, slop = dp(6f))
        // the bubble, its words a character at a time
        if (bubble.isNotEmpty() && now < bubbleUntil) {
            var shown = (when {
                vo != null -> bubbleFrom + (if (vo.preparing) 0 else vo.upto)
                !animate -> bubble.length
                else -> bubbleFrom + ((now - bubbleAt) / CHAR_MS).toInt()
            }).coerceIn(1, bubble.length)
            if (shown < bubble.length && bubble[shown - 1].isHighSurrogate() && bubble[shown].isLowSurrogate()) shown++
            tp.textAlign = Paint.Align.LEFT; tp.textSize = sp(Ui.LABEL); tp.typeface = Ui.regular; tp.color = t.ink
            val maxW = (area.width() - dp(16f)).toInt().coerceAtLeast(1)
            // laid out once per bubble (its size) and once per character that comes out, not per frame
            if (fullFor != bubble || fullW != maxW) {
                fullFor = bubble; fullW = maxW
                fullLay = StaticLayout.Builder.obtain(bubble, 0, bubble.length, tp, maxW).setMaxLines(4).setEllipsize(TextUtils.TruncateAt.END).build()
                fullLineW = (0 until fullLay!!.lineCount).maxOfOrNull { fullLay!!.getLineWidth(it) } ?: 0f
                partFor = -1
            }
            val full = fullLay!!
            val lw = fullLineW
            if (partFor != shown) {
                partFor = shown
                partLay = if (shown == bubble.length) full else StaticLayout.Builder.obtain(bubble, 0, shown, tp, maxW)
                    .setMaxLines(4).setEllipsize(TextUtils.TruncateAt.END).build()
            }
            val lay = partLay!!
            val bw = lw + dp(20f); val bh = full.height + dp(12f)
            val fade = if (animate) ((bubbleUntil - now) / 260f).coerceIn(0f, 1f) else 1f
            val pop = if (animate) Motion.POP.getInterpolation(((now - bubblePop) / 220f).coerceIn(0f, 1f)) else 1f
            val minX = area.left
            val bx = (x - bw / 2).coerceIn(minX, maxOf(minX, area.right - bw))
            val by = (y - face * 0.6f - dp(10f) - bh).coerceAtLeast(dp(24f))
            val inset = minOf(dp(12f), bw / 2)
            val tailX = x.coerceIn(bx + inset, bx + bw - inset)
            c.save()
            c.scale(0.8f + 0.2f * pop, 0.8f + 0.2f * pop, tailX, by + bh)
            bg.color = t.surface; bg.alpha = (255 * fade * pop.coerceAtMost(1f)).toInt()
            r.set(bx, by, bx + bw, by + bh)
            c.drawRoundRect(r, Ui.radiusLarge(dp(prefs.keyRadiusDp), dp(1f)), Ui.radiusLarge(dp(prefs.keyRadiusDp), dp(1f)), bg)
            tail.rewind(); tail.moveTo(tailX - dp(5f), r.bottom - 0.5f); tail.lineTo(tailX, r.bottom + dp(6f)); tail.lineTo(tailX + dp(5f), r.bottom - 0.5f); tail.close()
            c.drawPath(tail, bg)
            tp.alpha = (255 * fade).toInt()
            c.translate(bx + dp(10f), by + dp(6f)); lay.draw(c)
            c.restore()
            tp.alpha = 255
        }
        // alive: while something moves, every frame
        val moving = act != null || appear.running || pressT.running || posX.running || posY.running || abs(lean) > 0.3f
        if (animate && moving) { postShortFrame(); return }
        // at rest: the next frame comes when something changes — a blink, the next character of
        // the bubble, its fade, a held face ending — and while it breathes, 15 frames a second
        var wait = poseWait
        if (vo != null) wait = minOf(wait, if (vo.nextMs > 0) vo.nextMs else 250L)
        else if (typing) wait = minOf(wait, CHAR_MS)
        if (bubble.isNotEmpty() && now < bubbleUntil) wait = minOf(wait, bubbleUntil - now - if (animate) 260L else 0L)
        if (held != null) wait = minOf(wait, overrideUntil - now)
        if (homeAt > now) wait = minOf(wait, homeAt - now)
        if (calm > 0f) wait = minOf(wait, 66L)
        if (animate && !resting) {
            wait = minOf(wait, PLAY_MS - (now - touchedAt))
            if (popAt >= 0L && now - popAt < POP_MS) wait = minOf(wait, 32L)
        }
        if (wait != Long.MAX_VALUE) invalidateIn(wait.coerceIn(16L, 60_000L))
    }
    private var turned = false
    private var fullFor = ""; private var fullW = 0; private var fullLay: StaticLayout? = null; private var fullLineW = 0f
    private var partFor = -1; private var partLay: StaticLayout? = null
    private val tail = Path()

    private fun choose(id: String) {
        when (id) {
            "poke" -> poke()
            "pop" -> {
                dozing = false
                popAt = Motion.now()
                hold(Shark.Pose(Shark.Face.WINK, blush = true, wave = true), 1050)
                move("wiggle")
                quietAgain(9500)
            }
            "voice" -> {
                onVoice?.invoke()
                if (!voiceOn) quietAgain(9000)
                readerChanged()
            }
            "rewrite", "chat" -> onChoose?.invoke(if (aiReady) id else "setup")
            else -> onChoose?.invoke(id)
        }
    }

    private val release = Runnable { pressed = null; invalidate() }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchStarted()
                pressed = hits.at(e.x, e.y)
                if (pressed == "poke") postDelayed(longPress, LongPress.delay(520))
                if (pressed != null) {
                    onFeedback?.invoke()
                    if (cards.any { pressed == it.id }) {
                        pressT.set(0f); pressT.animateTo(1f, if (animated) dur(90) else 0L, Motion.ENTER)
                    }
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> if (pressed != null && hits.at(e.x, e.y) != pressed) {
                removeCallbacks(longPress)
                pressed = null; pressT.set(0f); invalidate()
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                val p = pressed
                if (longFired) { longFired = false; pressed = null; invalidate(); return true }
                if (p != null && hits.at(e.x, e.y) == p) choose(p) else quietAgain(8000)
                if (animated && cards.any { p == it.id }) {
                    pressT.animateTo(0f, dur(160), Motion.ENTER)
                    postDelayed(release, dur(160))
                } else {
                    pressed = null; pressT.set(0f)
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(longPress); longFired = false; pressed = null; pressT.set(0f); invalidate()
            }
        }
        return true
    }
    private var longFired = false
    private val longPress = Runnable {
        if (pressed == "poke" && isShown && windowVisibility == VISIBLE) {
            longFired = true; dozing = false; override = null
            onPoke?.invoke(); fortune()
        }
    }

    private companion object {
        /** A character of a bubble comes out every this many ms. */
        const val CHAR_MS = 55L
        /** About how long a character takes said out loud. */
        const val VOICE_MS = 240L
        /** How long after the last thing on the page 小K keeps breathing, and how long it takes to settle. */
        const val BREATH_MS = 6_000L
        const val BREATH_FADE_MS = 2_000L
        const val POP_MS = 860L
        const val PLAY_MS = 42_000L
        const val THREADS_BEFORE_JOKES = 3
        const val LAST_OPEN = "kay_home_last_open"
        const val LINE_SAID = "kay_home_line_said"
        const val FORTUNE = "kay_fortune"
    }
}
