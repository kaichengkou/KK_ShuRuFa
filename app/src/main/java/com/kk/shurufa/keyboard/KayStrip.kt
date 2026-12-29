package com.kk.shurufa.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import com.kk.shurufa.Prefs
import kotlin.math.abs
import kotlin.math.sign

/**
 * 小K's strip over the bar: 改写, 翻译 and 聊天 in one frame. Everything has one place in all three.
 * On top the switch, who answers, and 收起; then the row of choices, what came back, and at the
 * bottom, next to the keys, the text being typed with the one thing to do next at its end.
 *
 * The three lie side by side. A tap on the switch turns to another, and so does a finger sliding
 * along the switch or swiping the page sideways, which follows it. Pulled up the strip shows more
 * of the answer, pulled down it goes away.
 */
@SuppressLint("ViewConstructor")
class KayStrip(context: Context, prefs: Prefs) : KbView(context, prefs) {
    /** Another way is chosen: the host answers with [show]. */
    var onMode: ((String) -> Unit)? = null
    /** A choice of the row (or of its list) is taken; "del:<id>" is the ✕ on one of the user's own. */
    var onChoice: ((String) -> Unit)? = null
    /** A button: the one at the end of the text line, or one under the answer. */
    var onAct: ((String) -> Unit)? = null
    var onEngine: ((String) -> Unit)? = null
    /** The service was tapped and there is none to choose from. */
    var onNoEngine: (() -> Unit)? = null
    var onClear: (() -> Unit)? = null
    var onCaret: ((offset: Int) -> Unit)? = null
    var onClose: (() -> Unit)? = null
    var onFeedback: (() -> Unit)? = null
    /** The page of another way, for a swipe that begins to uncover it. */
    var peek: ((String) -> StripPage)? = null
    /** A way where something new came while another was open: a dot on the switch says so. */
    var unread = ""
        set(v) { if (field != v) { field = v; invalidate(); readerChanged() } }

    /** The ways on the switch, in order: (id, name). */
    var modes: List<Pair<String, String>> = emptyList()

    /** The most height there is room for. */
    var maxStripHeight = Int.MAX_VALUE
        set(v) { if (field != v) { field = v; requestLayout() } }

    /** A page and what drawing it leaves behind. */
    private class Drawn(var page: StripPage, val answer: ChatTimeline) {
        var line: StaticLayout? = null
        /** How far its row of choices is pushed to the left, and how far it goes; [chipOn] is the one brought into view last. */
        val chips = Spring(0f, stiffness = 420f, dampingRatio = 1f)
        var chipMax = 0f
        var chipOn: String? = null
    }

    private val answers = HashMap<String, ChatTimeline>()
    private fun drawn(p: StripPage) = Drawn(p, answers.getOrPut(p.id) { ChatTimeline(this) }.also { it.submit(p.messages, p.exchange) })

    private var here = drawn(StripPage("translate"))
    private var other: Drawn? = null
    /** [here] lies this many pages off its place; [other] is one page to its right (1) or left (-1). */
    private val off = Spring(0f, stiffness = 640f, dampingRatio = 1f)
    private var side = 1
    private var fling = 0f

    val page get() = here.page

    private fun indexOf(id: String) = modes.indexOfFirst { it.first == id }

    /** Shows [p]. Another way than now: it comes in from its side, or goes on from where the finger let go. */
    fun show(p: StripPage) {
        val was = here.page
        if (p.id == was.id) {
            here.page = p
            here.answer.submit(p.messages, p.exchange)
            if (p.source != was.source || (p.source.isEmpty() && p.placeholder != was.placeholder)) here.line = null
            if (p.source != was.source || p.caret != was.caret) caretSince = SystemClock.uptimeMillis()
            // emptied: the strip is as low as it was at first
            if (p.empty && !was.empty) held = 0f
            other?.let { if (it.page.id != p.id && !swiping) it.page = peek?.invoke(it.page.id) ?: it.page }
        } else {
            menu = null
            val before = here
            val uncovered = other?.takeIf { it.page.id == p.id }
            here = (uncovered ?: drawn(p)).also { it.page = p; it.line = null; it.answer.submit(p.messages, p.exchange) }
            if (uncovered != null) { off.drag(off.value + side); side = -side }
            else { side = if (indexOf(p.id) > indexOf(was.id)) -1 else 1; off.snap(-side.toFloat()) }
            other = before
            off.enabled = Motion.on(prefs)
            off.animateTo(0f, fling)
            fling = 0f
            caretSince = SystemClock.uptimeMillis()
        }
        if (isLaidOut && restFor(width) != rest) requestLayout()
        invalidate()
        readerChanged()
    }

    /** The strip opens, with nothing of the last time left; [tall]: pulled up, to read. */
    fun opened(p: StripPage, tall: Boolean = false) {
        menu = null; other = null; off.snap(0f); held = 0f; sized = false; grabbed = false
        this.tall = tall
        answers.values.forEach { it.cancelTouch(); it.showLatest() }
        here = drawn(p)
        caretSince = SystemClock.uptimeMillis()
        requestLayout(); invalidate(); readerChanged()
    }

    // ---- the list over the page: who answers, or what a choice opens ----
    private val list = PickList(this).apply { rowDp = 38f }
    private var menu: String? = null

    /** Opens the list "engine" or that of the choice [id]; null closes it. */
    fun open(id: String?) {
        menu = id
        if (id == "engine") { list.items = page.engines; list.current = page.engine }
        else page.choices.firstOrNull { it.id == id }?.let { list.items = it.menu; list.current = it.current }
        if (id != null) list.reveal()
        requestLayout(); invalidate(); readerChanged()
    }

    fun closeLists(): Boolean {
        if (menu == null) return false
        list.cancelTouch()
        open(null)
        return true
    }

    // ---- height ----
    private val h = Spring(1f, stiffness = 760f, dampingRatio = 1f)
    private var sized = false
    private var tall = false
    private var grabbed = false
    private var rest = 0f
    /** The tallest it has needed since it opened: neither typing nor turning a page makes it jump up and down. */
    private var held = 0f

    /** Pulled by a finger, or still on its way: the app below makes room once, not frame by frame. */
    val moving get() = grabbed || h.running
    /** The height it will come to rest at. */
    val restHeight get() = rest.toInt()

    /** Pulled up; false when it was not and nothing changed. */
    fun collapse(): Boolean {
        if (!tall) return false
        tall = false
        requestLayout(); invalidate(); readerChanged()
        return true
    }

    // from the top: the switch, the choices, the answer, what can be done with it, the text line
    private val headH get() = dp(43f)
    private val rowH get() = dp(35f)
    private val moreH get() = dp(27f)
    private val lineH get() = dp(44f)

    /** What is on the page now needs this much; more is reached by scrolling or by pulling the strip up. */
    private fun low(w: Int): Float {
        val p = here.page
        val inner = w - 2 * dp(Ui.EDGE) - 2 * dp(14f)
        val said = if (p.messages.isEmpty()) 0f else here.answer.layout(inner.toInt()) + dp(2f)
        val need = dp(6f) + headH + rowH + said.coerceIn(dp(34f), dp(132f)) + (if (moreRow(p)) moreH else dp(4f)) + lineH + dp(8f)
        held = maxOf(held, need)
        return minOf(held, maxStripHeight.toFloat())
    }

    private fun high() = minOf(dp(TALL_DP), maxStripHeight.toFloat())
    private fun restFor(w: Int): Float {
        val low = low(w)
        return when {
            menu != null -> maxOf(low, minOf(dp(244f), maxStripHeight.toFloat()))
            tall -> maxOf(low, high())
            else -> low
        }
    }

    /** Room is kept for the buttons from the first letter on, so that the answer does not push the strip up when it comes. */
    private fun moreRow(p: StripPage) = p.messages.isNotEmpty() || p.more.isNotEmpty() || (p.waiting && !p.shark)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) Float.MAX_VALUE else MeasureSpec.getSize(heightMeasureSpec).toFloat()
        if (!grabbed) {
            rest = minOf(restFor(w), limit)
            h.enabled = Motion.on(prefs)
            if (!sized || !isLaidOut) { h.snap(rest); sized = true }
            else if (h.target != rest) { h.animateTo(rest); postInvalidateOnAnimation() }
        }
        setMeasuredDimension(w, minOf(h.value, limit).toInt().coerceAtLeast(1))
    }

    // ---- drawing ----
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val r = RectF()
    private val card = RectF()
    private val switchBox = RectF()
    private val rowBox = RectF()
    private val chipsBox = RectF()
    private val answerBox = RectF()
    private val lineBox = RectF()
    private var lineX = 0f
    private var lineY = 0f
    private val hits = Hits()
    private val names = HashMap<String, String>()
    private var pressed: String? = null
    /** Only the page in place is tapped; what slides out is not. */
    private var live = false
    private var shift = 0f

    private fun hit(id: String, name: String, a: RectF, slop: Float = 0f) = hit(id, name, a.left, a.top, a.right, a.bottom, slop)
    private fun hit(id: String, name: String, l: Float, t: Float, rr: Float, b: Float, slop: Float = 0f) {
        if (!live) return
        hits.add(id, l + shift, t, rr + shift, b, slop)
        names[id] = name
    }

    init {
        readable { if (menu != null) list.readables { picked(it) } + nodes("engine", "close") else nodes() }
    }
    private fun nodes(vararg only: String) = hits.all().filter { only.isEmpty() || it.first in only }
        .map { (id, at) -> Readable(names[id] ?: id, at) { act(id, at.centerX(), at.centerY()) } }

    override fun onThemeChanged() {
        here.line = null; other?.line = null; rowFades = null
        answers.values.forEach { it.invalidateLayouts() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w != oldw) { here.line = null; other?.line = null; rowFades = null }
    }

    override fun onDetachedFromWindow() {
        answers.values.forEach { it.cancelTouch() }
        vt?.recycle(); vt = null; grabbed = false; drag = Drag.NONE
        super.onDetachedFromWindow()
    }

    /** When something on the strip wants drawing again: the caret, the growing dots, 小K. The soonest counts. */
    private var next = Long.MAX_VALUE
    private fun again(ms: Long) { next = minOf(next, ms) }

    override fun onDraw(c: Canvas) {
        next = Long.MAX_VALUE
        drawStrip(c)
        if (next != Long.MAX_VALUE) invalidateIn(next)
    }

    private fun drawStrip(c: Canvas) {
        val t = theme
        c.drawColor(t.background)
        hits.clear()
        if (h.running) {
            h.step()
            // the last half pixel is not worth a layout
            if (abs(h.value - h.target) < 0.5f && abs(h.velocity) < 30f) h.snap(h.target)
            requestLayout()
        }
        if (off.running) { off.step(); postInvalidateOnAnimation() }
        if (!off.running && off.value == 0f && !swiping) other = null
        val rad = Ui.radiusLarge(dp(prefs.keyRadiusDp), dp(1f))
        // pushed below its height it keeps its shape and sinks behind the bar
        val full = maxOf(height.toFloat(), if (grabbed) minOf(held, maxStripHeight.toFloat()) else 0f)
        card.set(dp(Ui.EDGE), dp(6f), width - dp(Ui.EDGE), full - dp(4f))
        drawSheet(c, card, rad)
        live = true; shift = 0f
        drawHead(c)
        val top = card.top + headH
        if (menu != null) {
            r.set(card.left + dp(4f), top, card.right - dp(4f), card.bottom - dp(4f))
            if (list.draw(c, r, t, rad)) postInvalidateOnAnimation()
            return
        }
        c.save()
        c.clipRect(card.left, top, card.right, height.toFloat())
        other?.let { live = false; shift = (off.value + side) * card.width(); if (abs(shift) < card.width()) drawPage(c, it, top) }
        live = true; shift = off.value * card.width()
        drawPage(c, here, top)
        c.restore()
        shift = 0f
        // the line between the answer and the text belongs to the frame: it stays while pages turn
        bg.color = t.divider
        c.drawRect(card.left + dp(14f), lineTop - dp(0.8f), card.right - dp(14f), lineTop, bg)
    }

    private val lineTop get() = card.bottom - dp(4f) - lineH

    private fun drawHead(c: Canvas) {
        val t = theme
        // the grip, quiet: the strip can be pulled
        val gw = dp(if (grabbed) 34f else 26f)
        bg.color = if (grabbed) t.accent else Colors.alpha(t.hint, 90)
        c.drawRoundRect(card.centerX() - gw / 2, card.top + dp(3.5f), card.centerX() + gw / 2, card.top + dp(6.5f), dp(1.5f), dp(1.5f), bg)
        hit("grip", if (tall) "收起一些" else "拉高", card.centerX() - dp(26f), card.top, card.centerX() + dp(26f), card.top + dp(10f))
        val y = card.top + dp(11f); val ch = dp(28f); val cy = y + ch / 2
        // the switch: its highlight is where the pages are
        val seg = dp(50f)
        switchBox.set(card.left + dp(8f), y, card.left + dp(8f) + seg * modes.size, y + ch)
        bg.color = t.soft
        c.drawRoundRect(switchBox, ch / 2, ch / 2, bg)
        val i = indexOf(here.page.id).coerceAtLeast(0)
        val j = other?.let { indexOf(it.page.id) } ?: i
        val at = i + (j - i) * abs(off.value).coerceAtMost(1f)
        val inset = dp(3f)
        r.set(switchBox.left + at * seg + inset, y + inset, switchBox.left + (at + 1) * seg - inset, y + ch - inset)
        bg.color = t.accentSoft
        c.drawRoundRect(r, r.height() / 2, r.height() / 2, bg)
        tp.textSize = sp(Ui.BODY); tp.textAlign = Paint.Align.CENTER
        modes.forEachIndexed { k, (id, name) ->
            val near = (1f - abs(at - k)).coerceIn(0f, 1f)
            tp.typeface = if (near > 0.5f) Ui.medium else Ui.regular
            tp.color = Colors.blend(if (pressed == "mode:$id") t.ink else t.inkSoft, t.accent, near)
            val l = switchBox.left + k * seg
            drawText(c, name, l + seg / 2, cy, tp)
            // an answer that came while another way was open
            if (id == unread && k != i) {
                bg.color = t.accent
                c.drawCircle(l + seg - dp(7f), y + dp(7f), dp(2.5f), bg)
            }
            hit("mode:$id", if (k == i) "$name，已选中" else if (id == unread) "$name，有新回复" else name, l, y - dp(4f), l + seg, y + ch + dp(4f))
        }
        val closeL = card.right - dp(40f)
        r.set(closeL, y, card.right - dp(6f), y + ch)
        drawChip(c, r, "", ChipStyle.GHOST, pressed = pressed == "close", icon = "close")
        hit("close", "收起", r, slop = dp(4f))
        // who answers, as much of the name as fits, with the mark of a list
        tp.textSize = sp(Ui.SMALL); tp.textAlign = Paint.Align.LEFT; tp.typeface = Ui.regular
        tp.color = if (menu == "engine" || pressed == "engine") t.accent else t.inkSoft
        val room = closeL - switchBox.right - dp(30f)
        if (room > dp(24f) && page.engineName.isNotEmpty()) {
            val name = TextUtils.ellipsize(page.engineName, tp, room, TextUtils.TruncateAt.END)
            val end = closeL - dp(4f)
            val l = end - dp(13f) - tp.measureText(name, 0, name.length)
            drawText(c, name, l, cy, tp)
            chipIcon.color = tp.color
            Icons.draw(c, "chevron", end - dp(5f), cy + dp(0.5f), dp(13f), chipIcon)
            hit("engine", "用的是${page.engineName}，换一个", l - dp(8f), y - dp(4f), end + dp(2f), y + ch + dp(4f))
        }
    }

    private fun drawPage(c: Canvas, d: Drawn, top: Float) {
        c.save()
        c.translate(shift, 0f)
        val p = d.page
        val l = card.left + dp(14f); val e = card.right - dp(14f)
        val lt = lineTop
        drawLine(c, d, l, lt, e)
        var y = top
        if (p.choices.isNotEmpty() && lt - top > rowH + dp(24f)) {
            if (live) rowBox.set(card.left + shift, y, card.right + shift, y + rowH)
            drawChoices(c, d, l, y, card.right - dp(4f))
            y += rowH
        } else if (live) rowBox.setEmpty()
        val more = moreRow(p) && lt - y > dp(60f)
        val bottom = lt - if (more) moreH else dp(4f)
        if (live) answerBox.set(l + shift, y, e + shift, bottom)
        if (p.messages.isEmpty()) drawNote(c, p, l, y + minOf((bottom - y) / 2, dp(17f)), e, Ui.BODY, dp(30f).coerceAtMost(bottom - y))
        else {
            r.set(l, y + dp(2f), e, bottom)
            // the answer to the text before the last change waits, faded, for the new one
            if (p.stale) c.saveLayerAlpha(r, 90)
            d.answer.draw(c, r)
            if (p.stale) c.restore()
        }
        if (more) drawMore(c, d, l, bottom, e)
        c.restore()
    }

    /** What will be here, that it is on its way, or what went wrong; 小K stands beside what it says itself. */
    private fun drawNote(c: Canvas, p: StripPage, l: Float, cy: Float, e: Float, textSp: Float, kay: Float) {
        if (p.note.isEmpty()) return
        var x = l
        if (p.shark) {
            val wait = Shark.drawLive(c, l + kay / 2 - dp(2f), cy, kay)
            if (live && wait >= 0) again(wait)
            x += kay + dp(4f)
        }
        tp.textAlign = Paint.Align.LEFT; tp.typeface = Ui.regular; tp.textSize = sp(textSp)
        tp.color = if (p.waiting) theme.inkSoft else theme.hint
        val dots = if (p.waiting) { if (live) again(DOT_MS); ".".repeat(1 + (SystemClock.uptimeMillis() / DOT_MS % 3).toInt()) } else ""
        val said = TextUtils.ellipsize(p.note, tp, (e - x - dp(14f)).coerceAtLeast(1f), TextUtils.TruncateAt.END).toString()
        drawText(c, said + dots, x, cy, tp)
    }

    private fun drawMore(c: Canvas, d: Drawn, l: Float, t: Float, e: Float) {
        val p = d.page
        val ch = dp(25f)
        val y = t
        var right = e + dp(6f)
        // an older exchange is being read: its end is not what the buttons would take
        val shown = if (p.id == "chat" && p.more.isNotEmpty() && !d.answer.latestVisible)
            listOf(StripPage.Act("latest", "回到最新", strong = false)) else p.more
        for (a in shown) {
            val w = chipWidth(a.label, icon = a.icon, textSp = Ui.SMALL) - dp(10f)
            r.set(right - w, y, right, y + ch)
            if (r.left < l) break
            drawChip(c, r, a.label, ChipStyle.GHOST, pressed = pressed == "act:${a.id}", icon = a.icon, textSp = Ui.SMALL)
            hit("act:${a.id}", a.said, r, slop = dp(3f))
            right = r.left
        }
        // under an answer that goes on being read: the next one is on its way, or what went wrong
        if (p.messages.isNotEmpty()) drawNote(c, p, l, y + ch / 2, right - dp(4f), Ui.SMALL, dp(24f))
    }

    // ---- the row of choices ----
    private fun choiceWidth(o: StripPage.Choice): Float = when {
        o.label.isEmpty() -> dp(34f)
        else -> chipWidth(if (o.mine) o.label + "　" else o.label, icon = o.icon, chevron = o.menu.isNotEmpty(), textSp = Ui.LABEL) - dp(4f)
    }

    private fun drawChoices(c: Canvas, d: Drawn, l: Float, t: Float, e: Float) {
        val p = d.page
        val gap = dp(6f); val ch = dp(27f)
        val y = t + (rowH - ch) / 2 - dp(1f)
        var x = l - if (p.choices.first().quiet) dp(12f) else 0f
        for (o in p.choices.take(p.fixed)) { drawChoice(c, o, x, y, ch, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY); x += choiceWidth(o) + dp(2f) }
        val from = x
        val rest = p.choices.drop(p.fixed)
        val room = e - dp(10f) - from
        d.chipMax = (rest.sumOf { (choiceWidth(it) + gap).toDouble() }.toFloat() - gap - room).coerceAtLeast(0f)
        // the one in use is in view when the page opens, and comes into view when another is picked
        val on = rest.firstOrNull { it.on }
        if (on?.id != d.chipOn) {
            if (on != null) {
                val at = rest.takeWhile { it !== on }.sumOf { (choiceWidth(it) + gap).toDouble() }.toFloat()
                val w = choiceWidth(on)
                val v = d.chips.target
                val to = if (at < v + dp(20f)) at - dp(48f) else if (at + w > v + room - dp(20f)) at + w - room + dp(48f) else v
                d.chips.enabled = Motion.on(prefs)
                if (d.chipOn == null) d.chips.snap(to.coerceIn(0f, d.chipMax)) else d.chips.animateTo(to.coerceIn(0f, d.chipMax))
            }
            d.chipOn = on?.id
        }
        if (d.chips.running) { d.chips.step(); postInvalidateOnAnimation() }
        val scroll = d.chips.value.coerceIn(0f, d.chipMax)
        c.save()
        c.clipRect(from - dp(2f), t, e, t + rowH)
        x -= scroll
        for (o in rest) {
            val w = choiceWidth(o)
            if (x + w > from && x < e) drawChoice(c, o, x, y, ch, from - dp(2f), e)
            x += w + gap
        }
        c.restore()
        if (live) chipsBox.set(from, t, e, t + rowH)
        // a soft edge where the row goes on
        val f = rowFades?.takeIf { it.at == from && it.end == e } ?: Fades(from, e).also { rowFades = it }
        if (scroll > 1f) drawFade(c, f.left, from - dp(2f), t, from + dp(18f), t + rowH)
        if (scroll < d.chipMax - 1f) drawFade(c, f.right, e - dp(24f), t, e, t + rowH)
    }

    private inner class Fades(val at: Float, val end: Float) {
        private val none = Colors.alpha(theme.surface, 0)
        val left = LinearGradient(at - dp(2f), 0f, at + dp(18f), 0f, theme.surface, none, Shader.TileMode.CLAMP)
        val right = LinearGradient(end - dp(24f), 0f, end, 0f, none, theme.surface, Shader.TileMode.CLAMP)
    }
    private var rowFades: Fades? = null

    private fun drawChoice(c: Canvas, o: StripPage.Choice, x: Float, y: Float, ch: Float, min: Float, max: Float) {
        r.set(x, y, x + choiceWidth(o), y + ch)
        val style = if (o.on) ChipStyle.ACTIVE else if (o.quiet) ChipStyle.GHOST else ChipStyle.SOFT
        // one of the user's own makes room for its ✕ at the end
        drawChip(c, r, if (o.mine) o.label + "　" else o.label, style, pressed = pressed == "pick:${o.id}", icon = o.icon, chevron = o.menu.isNotEmpty(), textSp = Ui.LABEL)
        val l = maxOf(r.left, min); val e = minOf(r.right, max)
        if (e - l < dp(10f)) return
        hit("pick:${o.id}", if (o.on) "${o.said}，已选中" else o.said, l, y - dp(4f), e, y + ch + dp(4f))
        if (o.mine) {
            val cx = r.right - dp(14f); val cy = r.centerY(); val k = dp(3.2f)
            cross.color = if (pressed == "del:${o.id}") theme.accent else theme.hint; cross.strokeWidth = dp(1.4f)
            c.drawLine(cx - k, cy - k, cx + k, cy + k, cross); c.drawLine(cx - k, cy + k, cx + k, cy - k, cross)
            if (cx + dp(8f) <= max && cx - dp(12f) >= min) hit("del:${o.id}", "删除${o.said}", cx - dp(12f), y - dp(4f), r.right, y + ch + dp(4f))
        }
    }

    // ---- the text line ----
    /** The caret blinks from the last change: two redraws a second, none while the strip is away. */
    private var caretSince = 0L

    private fun drawLine(c: Canvas, d: Drawn, l: Float, t: Float, e: Float) {
        val p = d.page; val k = theme
        val cy = t + lineH / 2
        var right = e
        p.main?.let { a ->
            val w = chipWidth(a.label, icon = a.icon, textSp = Ui.LABEL)
            r.set(e - w, cy - dp(Ui.CHIP_H) / 2, e, cy + dp(Ui.CHIP_H) / 2)
            val style = if (!a.strong) ChipStyle.SOFT else if (a.ready) ChipStyle.PRIMARY else ChipStyle.ACTIVE
            drawChip(c, r, a.label, style, pressed = pressed == "act:${a.id}", icon = a.icon, textSp = Ui.LABEL, alpha = if (a.ready || !a.strong) 1f else 0.55f)
            hit("act:${a.id}", a.said, r, slop = dp(6f))
            right = r.left - dp(8f)
        }
        if (p.source.isNotEmpty()) {
            // the text line's own clear: a small filled disc with a cross, as search boxes have
            val cx = right - dp(10f); val s = dp(3.4f)
            bg.color = Colors.fade(k.hint, if (pressed == "clear") 0.55f else 0.32f)
            c.drawCircle(cx, cy, dp(8.5f), bg)
            cross.color = k.surface; cross.strokeWidth = dp(1.5f)
            c.drawLine(cx - s, cy - s, cx + s, cy + s, cross); c.drawLine(cx - s, cy + s, cx + s, cy - s, cross)
            hit("clear", "清空文字", cx - dp(16f), t, cx + dp(13f), t + lineH)
            right = cx - dp(14f)
        }
        val w = (right - l - dp(4f)).toInt().coerceAtLeast(1)
        val text = p.source.ifEmpty { p.placeholder }
        tp.textSize = sp(Ui.BODY); tp.typeface = Ui.regular; tp.textAlign = Paint.Align.LEFT
        // the whole text, laid out once; two lines of it in view, the caret's among them
        val lay = d.line?.takeIf { it.width == w } ?: run {
            val ink = TextPaint(tp).apply { color = if (p.source.isEmpty()) k.hint else k.ink }
            val shown = if (p.source.isEmpty()) TextUtils.ellipsize(text, ink, w - dp(8f), TextUtils.TruncateAt.END) else text
            StaticLayout.Builder.obtain(shown, 0, shown.length, ink, w).setLineSpacing(0f, 1.05f).build().also { d.line = it }
        }
        val at = if (p.source.isEmpty()) 0 else if (p.caret in 0..p.source.length) p.caret else p.source.length
        val caretLine = lay.getLineForOffset(at)
        val first = (caretLine - 1).coerceIn(0, maxOf(0, lay.lineCount - 2))
        val shownH = (lay.getLineBottom(minOf(lay.lineCount - 1, first + 1)) - lay.getLineTop(first)).toFloat()
        val y = t + (lineH - shownH) / 2 - lay.getLineTop(first)
        // the placeholder stands just after the caret, not under it
        val x = l + if (p.source.isEmpty()) dp(5f) else 0f
        c.save(); c.clipRect(l - dp(2f), t + dp(2f), right, t + lineH - dp(2f)); c.translate(x, y); lay.draw(c); c.restore()
        if (!live) return
        lineBox.set(l + shift, t, right + shift, t + lineH); lineX = x + shift; lineY = y
        if (p.source.isNotEmpty()) hit("src", p.source, l, t, right, t + lineH)
        val since = SystemClock.uptimeMillis() - caretSince
        again(BLINK_MS - since % BLINK_MS)
        if (since / BLINK_MS % 2 == 0L) {
            val cx = l + if (p.source.isEmpty()) 0f else lay.getPrimaryHorizontal(at) + if (at == p.source.length) dp(1.5f) else 0f
            bg.color = k.accent
            c.drawRect(cx, y + lay.getLineTop(caretLine) + dp(2f), cx + dp(1.6f), y + lay.getLineBottom(caretLine) - dp(2f), bg)
        }
    }

    // ---- what a tap does ----
    private fun act(id: String, x: Float, y: Float) {
        when {
            id == "grip" -> { tall = !tall; requestLayout(); invalidate(); readerChanged() }
            id == "close" -> if (!closeLists()) onClose?.invoke()
            id == "engine" -> if (menu == "engine") closeLists() else if (page.engines.isEmpty()) onNoEngine?.invoke() else open("engine")
            id.startsWith("mode:") -> { closeLists(); id.removePrefix("mode:").let { if (it != page.id) onMode?.invoke(it) } }
            id.startsWith("pick:") -> {
                val pick = id.removePrefix("pick:")
                if (page.choices.firstOrNull { it.id == pick }?.menu?.isNotEmpty() == true) open(pick) else onChoice?.invoke(pick)
            }
            id.startsWith("del:") -> onChoice?.invoke(id)
            id == "act:latest" -> here.answer.showLatest()
            id.startsWith("act:") -> onAct?.invoke(id.removePrefix("act:"))
            id == "clear" -> onClear?.invoke()
            id == "src" -> here.line?.let { l ->
                val line = l.getLineForVertical((y - lineY).toInt())
                onCaret?.invoke(l.getOffsetForHorizontal(line, x - lineX).coerceIn(0, page.source.length))
            }
        }
    }

    private fun picked(id: String) {
        val engine = menu == "engine"
        open(null)
        if (engine) onEngine?.invoke(id) else onChoice?.invoke(id)
    }

    // ---- touch: a tap, or the one thing the first few pixels of a movement decide on ----
    private enum class Drag { NONE, SWITCH, CHIPS, PAGES, ANSWER, SHEET }
    private var drag = Drag.NONE
    private val swiping get() = drag == Drag.PAGES
    private var downX = 0f
    /** Where the finger came down: on the screen, and in this view. */
    private var downY = 0f
    private var downIn = 0f
    private var lastX = 0f
    private var offAtDown = 0f
    private var grabH = 0f
    private var vt: VelocityTracker? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    /** The view's top moves with its height: speed is measured on the screen. */
    private fun track(e: MotionEvent) {
        val raw = MotionEvent.obtain(e)
        raw.offsetLocation(e.rawX - e.x, e.rawY - e.y)
        vt?.addMovement(raw)
        raw.recycle()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (menu != null && (list.busy || (e.actionMasked == MotionEvent.ACTION_DOWN && list.contains(e.x, e.y)))) {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) onFeedback?.invoke()
            list.onTouch(e)?.let(::picked)
            invalidate()
            return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                vt?.recycle(); vt = VelocityTracker.obtain(); track(e)
                downX = e.x; downY = e.rawY; downIn = e.y; lastX = e.x; offAtDown = off.value; drag = Drag.NONE
                pressed = hits.at(e.x, e.y)
                if (menu == null) here.answer.touch(e)
                if (pressed != null) onFeedback?.invoke()
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                track(e)
                val dx = e.x - downX; val dy = e.rawY - downY
                if (drag == Drag.NONE && maxOf(abs(dx), abs(dy)) > slop) {
                    drag = decide(dx, dy)
                    pressed = null
                    parent?.requestDisallowInterceptTouchEvent(true)
                    if (drag != Drag.ANSWER) here.answer.cancelTouch()
                    if (drag == Drag.SHEET) { grabbed = true; grabH = h.value; closeLists(); onFeedback?.invoke() }
                }
                when (drag) {
                    Drag.SWITCH -> modes.getOrNull(((e.x - switchBox.left) / (switchBox.width() / modes.size)).toInt())
                        ?.let { if (it.first != page.id) { onFeedback?.invoke(); onMode?.invoke(it.first) } }
                    Drag.CHIPS -> { here.chips.drag((here.chips.value - (e.x - lastX)).coerceIn(0f, here.chipMax)); invalidate() }
                    Drag.PAGES -> turn(offAtDown + dx / card.width())
                    Drag.ANSWER -> here.answer.touch(e)
                    Drag.SHEET -> pull(grabH - dy)
                    Drag.NONE -> Unit
                }
                lastX = e.x
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                track(e); vt?.computeCurrentVelocity(1000)
                val vx = vt?.xVelocity ?: 0f; val vy = vt?.yVelocity ?: 0f
                val up = e.actionMasked == MotionEvent.ACTION_UP
                val was = drag
                drag = Drag.NONE
                when (was) {
                    // the row runs on a little after the finger
                    Drag.CHIPS -> {
                        here.chips.enabled = Motion.on(prefs)
                        here.chips.animateTo((here.chips.value - vx * 0.16f).coerceIn(0f, here.chipMax), -vx)
                    }
                    Drag.PAGES -> letGo(if (up) vx else 0f)
                    Drag.ANSWER -> here.answer.touch(e)
                    Drag.SHEET -> drop(if (up) vy else 0f)
                    Drag.NONE -> {
                        here.answer.cancelTouch()
                        val id = pressed?.takeIf { up && it == hits.at(e.x, e.y) }
                        pressed = null
                        if (id != null) act(id, e.x, e.y) else if (up && menu != null) closeLists()
                    }
                    else -> Unit
                }
                vt?.recycle(); vt = null
                pressed = null
                invalidate()
            }
        }
        return true
    }

    private fun decide(dx: Float, dy: Float): Drag = when {
        abs(dx) >= abs(dy) -> when {
            menu != null -> Drag.SHEET
            switchBox.contains(downX, downIn) -> Drag.SWITCH
            chipsBox.contains(downX, downIn) && !rowBox.isEmpty && here.chipMax > 0f -> Drag.CHIPS
            else -> Drag.PAGES
        }
        menu == null && answerBox.contains(downX, downIn) && here.answer.canScroll -> Drag.ANSWER
        else -> Drag.SHEET
    }

    /** The pages follow the finger; past the first and the last they give only a little. */
    private fun turn(to: Float) {
        val i = indexOf(page.id)
        val n = modes.getOrNull(if (to < 0) i + 1 else i - 1)
        val s = if (to < 0) 1 else -1
        if (n == null) { other = null; off.drag(to * 0.16f) }
        else {
            if (other?.page?.id != n.first) other = peek?.invoke(n.first)?.let(::drawn)
            side = s
            off.drag(to.coerceIn(-1f, 1f))
        }
        invalidate()
    }

    private fun letGo(vx: Float) {
        val o = other
        val v = off.value
        val go = o != null && v != 0f && (if (abs(vx) > dp(420f)) sign(vx) == sign(v) else abs(v) > 0.36f)
        if (go) { fling = vx / card.width(); onFeedback?.invoke(); onMode?.invoke(o!!.page.id) }
        // stayed (or the host did not turn): back to its place
        if (!go || off.target != 0f) { off.enabled = Motion.on(prefs); off.animateTo(0f, if (go) 0f else vx / card.width()) }
        if (!off.running) other = null
        fling = 0f
        invalidate()
    }

    private fun pull(to: Float) {
        val high = maxOf(high(), held)
        // past its tallest it stretches less the further it is pulled
        val v = if (to > high) { val lim = dp(40f); high + lim * (1f - 1f / ((to - high) / lim * 0.6f + 1f)) } else to
        h.drag(v.coerceAtLeast(dp(56f)))
        requestLayout(); invalidate()
    }

    private fun drop(vy: Float) {
        grabbed = false
        val low = low(width); val high = maxOf(high(), low)
        val fast = abs(vy) > dp(640f)
        when {
            // pushed down from where it rests low: put away
            h.value < low * 0.66f || (fast && vy > 0 && h.value < low - dp(8f)) -> { onClose?.invoke(); return }
            fast -> tall = vy < 0 && high > low + dp(24f)
            else -> tall = h.value > (low + high) / 2 && high > low + dp(24f)
        }
        val to = restFor(width)
        rest = to
        h.enabled = Motion.on(prefs)
        h.animateTo(to, -vy)
        requestLayout(); invalidate(); readerChanged()
    }

    internal companion object {
        /** Pulled up. */
        const val TALL_DP = 396f
        private const val BLINK_MS = 530L
        private const val DOT_MS = 380L
    }
}
