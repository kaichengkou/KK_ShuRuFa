package com.kk.shurufa.keyboard

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.TypedValue
import android.view.MotionEvent
import com.kk.shurufa.Prefs
import com.kk.shurufa.ime.isCjk
import kotlin.math.abs
import kotlin.math.max

/**
 * What was just written, on the line under the microphone, to look over. The characters the
 * recognizer nearly wrote otherwise are underlined, and any character can be changed: a finger on
 * the line takes the character under it (shown large above the finger; an underlined one is easier
 * to catch), slides along to another, and lets go to see what else it may have been. A long line
 * moves along when the finger comes to its end, and by itself to a character worth a look.
 */
internal class HeardLine(private val host: KbView, private val prefs: Prefs) {
    var text = ""
        private set
    var marks: Set<Int> = emptySet()
        private set
    val shown get() = text.isNotEmpty()

    /** The character under the finger, or −1. */
    var held = -1
        private set
    /** The character whose others are on offer now, or −1. */
    var open = -1
        set(v) { field = v; host.invalidate() }
    /** The finger came to another character. */
    var onTick: (() -> Unit)? = null

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, host.resources.displayMetrics)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fm = Paint.FontMetrics()

    // where each character begins, and past the last one the width of it all
    private var edges = FloatArray(1)
    private var measured = false
    private var left = 0f
    private var right = 0f
    private var cy = 0f
    private var slack = 0f
    /** How far the line is moved to the left, when it is longer than the panel is wide. */
    private val scroll = Spring(0f, stiffness = 260f, dampingRatio = 1f)
    /** When it sets off for the next marked character that is out of sight (0: it does not). */
    private var glideAt = 0L
    /** A character just changed comes in with a little growth. */
    private var fresh = -1
    private val grown = Tween(1f)
    private val markIn = Tween(1f)

    /**
     * Shows [text]. When all that changed is one character, or what is marked, the line stays
     * where it is; so it does under a finger or an open choice when a sentence is added to it.
     */
    fun set(text: String, marks: Set<Int>) {
        val before = this.text
        val changed = text.indices.filter { text[it] != before.getOrNull(it) }
        val same = text.length == before.length && changed.size <= 1
        val busy = (held >= 0 || open >= 0) && text.startsWith(before)
        val news = !same || marks.any { it !in this.marks }
        this.text = text
        this.marks = marks
        measured = false
        if (!same && !busy) { held = -1; open = -1; pendingEnd = true }
        fresh = if (same) changed.firstOrNull() ?: -1 else -1
        if (fresh >= 0) { grown.set(0f); grown.animateTo(1f, Motion.dur(prefs, Motion.SWAP + 80), Motion.ENTER) }
        if (news && marks.isNotEmpty()) { markIn.set(0f); markIn.animateTo(1f, Motion.dur(prefs, 260), Motion.ENTER) }
        glideAt = if (marks.isEmpty()) 0L else Motion.now() + if (same) 260L else 420L
        host.invalidate()
    }

    fun clear() {
        if (!shown && open < 0) return
        text = ""; marks = emptySet(); held = -1; open = -1; glideAt = 0L; measured = false
        host.invalidate()
    }

    private var pendingEnd = false

    private fun layout(l: Float, r: Float, size: Float) {
        if (measured && l == left && r == right && size == tp.textSize) return
        left = l; right = r
        tp.textSize = size; tp.typeface = Ui.regular
        val widths = FloatArray(text.length)
        if (text.isNotEmpty()) tp.getTextWidths(text, widths)
        edges = FloatArray(text.length + 1)
        for (i in widths.indices) edges[i + 1] = edges[i] + widths[i]
        slack = max(0f, edges.last() - (r - l))
        scroll.enabled = Motion.on(prefs)
        // the end is what was heard last
        if (pendingEnd) { scroll.snap(slack); pendingEnd = false } else if (scroll.target > slack) scroll.snap(slack)
        measured = true
    }

    private val origin get() = if (slack > 0f) left - scroll.value else (left + right - edges.last()) / 2

    /** The character's place on the panel. */
    fun rect(i: Int): RectF {
        val h = tp.textSize * .72f
        return RectF(origin + edges[i], cy - h, origin + edges[i + 1], cy + h)
    }

    /** Whether the character is wholly in sight. */
    private fun inSight(i: Int) = slack <= 0f || (edges[i] - scroll.target >= dp(14f) && edges[i + 1] - scroll.target <= right - left - dp(14f))

    /** Draws the line centered on [at]; true while something moves. */
    fun draw(c: Canvas, l: Float, r: Float, at: Float, sizePx: Float): Boolean {
        val t = host.theme
        cy = at
        layout(l, r, sizePx)
        var moving = follow()
        if (scroll.running) { scroll.step(); moving = true }
        if (glideAt != 0L && held < 0 && open < 0) {
            val wait = glideAt - Motion.now()
            if (wait <= 0) {
                glideAt = 0L
                marks.filter { it < text.length && !inSight(it) }.maxOrNull()?.takeIf { marks.none(::inSight) }?.let {
                    scroll.animateTo(((edges[it] + edges[it + 1] - (right - left)) / 2).coerceIn(0f, slack)); moving = true
                }
            } else if (slack > 0f) host.invalidateIn(wait) else glideAt = 0L
        }
        val x0 = origin
        c.save()
        if (slack > 0f) c.clipRect(left, cy - tp.textSize * 1.3f, right, cy + tp.textSize * 1.3f)
        tp.getFontMetrics(fm)
        val base = cy - (fm.ascent + fm.descent) / 2
        val on = if (held >= 0) held else open
        if (on in text.indices) {
            val b = rect(on); b.inset(-dp(2.5f), -dp(1f))
            bg.color = t.accentSoft
            c.drawRoundRect(b, dp(6f), dp(6f), bg)
        }
        val apart = listOf(on, if (grown.running) fresh else -1).filter { it in text.indices }.distinct().sorted()
        var from = 0
        tp.color = t.ink
        for (i in apart + text.length) {
            if (i > from) c.drawText(text, from, i, x0 + edges[from], base, tp)
            from = i + 1
        }
        for (i in apart) {
            val g = if (i == fresh) grown.value else 1f
            tp.color = if (i == on) t.accent else Colors.blend(t.accent, t.ink, g)
            val mid = x0 + (edges[i] + edges[i + 1]) / 2
            c.save()
            val s = .7f + .3f * g
            c.scale(s, s, mid, cy)
            c.drawText(text, i, i + 1, x0 + edges[i], base, tp)
            c.restore()
        }
        // under a character worth a second look: a short stroke that draws itself from the left
        val m = markIn.value
        val y = cy + tp.textSize * .74f
        bg.color = t.accent
        for (i in marks) if (i < text.length) {
            val a = x0 + edges[i] + dp(1.5f); val b = x0 + edges[i + 1] - dp(1.5f)
            if (b < left || a > right) continue
            c.drawRoundRect(a, y - dp(.9f), a + (b - a) * m, y + dp(.9f), dp(.9f), dp(.9f), bg)
        }
        c.restore()
        if (slack > 0f) {
            val w = dp(22f)
            if (scroll.value > .5f) fade(c, left, left + w, true)
            if (scroll.value < slack - .5f) fade(c, right - w, right, false)
        }
        return moving || grown.running || markIn.running
    }

    private val fadePaint = Paint()
    private fun fade(c: Canvas, a: Float, b: Float, leftSide: Boolean) {
        val solid = host.theme.background; val clear = Colors.alpha(solid, 0)
        fadePaint.shader = LinearGradient(a, 0f, b, 0f, if (leftSide) solid else clear, if (leftSide) clear else solid, Shader.TileMode.CLAMP)
        c.drawRect(a, cy - tp.textSize * 1.3f, b, cy + tp.textSize * 1.3f, fadePaint)
    }

    // ---- the finger ----
    private var fingerX = 0f
    private var downX = 0f
    private var slid = false
    private var frameAt = 0L

    /** The Chinese character nearest to [x], or −1. */
    private fun at(x: Float): Int {
        val pull = dp(if (slid) 4f else 15f)
        var best = -1
        var least = dp(30f)
        for (i in text.indices) {
            if (!isCjk(text[i])) continue
            val mid = origin + (edges[i] + edges[i + 1]) / 2
            if (slack > 0f && (mid < left || mid > right)) continue
            val d = abs(mid - x) - if (i in marks) pull else 0f
            if (d < least) { least = d; best = i }
        }
        return best
    }

    /** At the end of a long line the finger draws the rest of it in. */
    private fun follow(): Boolean {
        if (held < 0 || slack <= 0f || !slid) { frameAt = 0L; return false }
        val zone = dp(30f)
        val pull = when {
            fingerX < left + zone -> -((left + zone - fingerX) / zone).coerceIn(0f, 1f)
            fingerX > right - zone -> ((fingerX - right + zone) / zone).coerceIn(0f, 1f)
            else -> 0f
        }
        val now = Motion.now()
        val dt = if (frameAt == 0L) 0f else ((now - frameAt) / 1000f).coerceAtMost(.05f)
        frameAt = now
        if (pull == 0f) return false
        val to = (scroll.value + pull * dp(420f) * dt).coerceIn(0f, slack)
        val still = to == scroll.value && dt > 0f
        scroll.snap(to)
        take(fingerX)
        return !still
    }

    private fun take(x: Float) {
        val i = at(x)
        if (i < 0 || i == held) return
        held = i
        onTick?.invoke()
    }

    /** Takes hold of the character under the finger; false when there is none. */
    fun down(x: Float): Boolean {
        if (!shown || !measured) return false
        fingerX = x; downX = x; slid = false; glideAt = 0L
        held = at(x)
        host.invalidate()
        return held >= 0
    }

    fun move(e: MotionEvent) {
        fingerX = e.x
        if (abs(e.x - downX) > dp(6f)) slid = true
        if (slid) take(e.x)
        host.invalidate()
    }

    /** Lets go; the character that was held. */
    fun up(): Int = held.also { held = -1; host.invalidate() }
}
