package com.kk.shurufa.keyboard

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import android.util.TypedValue

/**
 * What 小K says, in a bubble that points at it. To you: a sheet of the theme with a curved tail. To
 * itself: a paler, lighter one on two dots. It has its full size before the first word is out, so
 * no line jumps while they come; from one line to the next it springs over to the new size; and
 * when 小K moves, it follows a little behind.
 */
internal class SpeechBubble(private val host: KbView) {
    private val metrics = host.resources.displayMetrics
    private fun dp(v: Float) = v * metrics.density
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, metrics)

    var text = ""
        private set
    private var low = false
    private var chips: List<Float> = emptyList()
    /** When each character was first drawn, for it to rise into place ([instant]: it just stands there). */
    private var seen = LongArray(0)
    private var instant = false
    private var shown = 0
    private var bornAt = 0L
    private var leaving = false

    private val pop = Spring(0f, stiffness = 520f, dampingRatio = 0.62f)
    private val fade = Tween(0f)
    private val bw = Spring(0f, stiffness = 460f, dampingRatio = 0.8f)
    private val bh = Spring(0f, stiffness = 460f, dampingRatio = 0.8f)
    private val bx = Spring(0f, stiffness = 210f, dampingRatio = 0.86f)
    private var placed = false

    /** The lines as (start, end), and whether the last one lost its end. */
    private var lines: List<IntArray> = emptyList()
    private var cut = false
    private var lineH = 0f; private var baseline = 0f; private var textW = 0f
    private var laidFor = ""; private var laidW = 0f; private var laidLow = false; private var laidH = 0f
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    /** The sheet, where it is now, and the chips in it. */
    val rect = RectF()
    val chipRects = ArrayList<RectF>()

    val visible get() = text.isNotEmpty() && (!leaving || fade.running)
    val moving get() = visible && (pop.running || fade.running || bw.running || bh.running || bx.running)
    /** The last characters are still coming up. */
    var rising = false
        private set

    /** [words] go in, from character [from] on new. [quiet]: to itself. [widths]: the chips under them. */
    fun show(words: String, from: Int, quiet: Boolean, widths: List<Float>, animated: Boolean) {
        val fresh = !visible || leaving
        for (s in listOf(pop, bw, bh, bx)) s.enabled = animated
        if (from == 0 || fresh) { shown = 0; seen = LongArray(words.length) } else seen = seen.copyOf(words.length)
        text = words; low = quiet; chips = widths; instant = !animated
        leaving = false
        if (fresh) {
            bornAt = Motion.now(); placed = false
            pop.snap(if (animated) 0.55f else 1f); pop.animateTo(1f, 0f)
        }
        fade.set(1f)
    }

    fun offer(widths: List<Float>) { chips = widths }

    fun hide(ms: Long) {
        if (leaving || text.isEmpty()) return
        leaving = true
        chips = emptyList()
        if (ms > 0) { fade.set(1f); fade.animateTo(0f, ms, Motion.EXIT) } else clear()
    }

    fun clear() { text = ""; leaving = false; placed = false; chips = emptyList(); chipRects.clear(); fade.set(0f); pop.snap(0f); shown = 0 }

    /** The words set at most [maxW] wide and [maxH] high: long ones get smaller type before they lose their end. */
    private fun lay(maxW: Float, maxH: Float) {
        if (laidFor == text && laidW == maxW && laidLow == low && laidH == maxH) return
        laidFor = text; laidW = maxW; laidLow = low; laidH = maxH
        var size = if (low) Ui.LABEL else Ui.BODY
        while (true) {
            tp.textSize = sp(size); tp.typeface = Ui.regular
            val m = tp.fontMetrics
            lineH = (m.descent - m.ascent) * 1.14f
            baseline = (lineH - (m.descent - m.ascent)) / 2 - m.ascent
            lines = Wrap.lines(text, maxW) { a, b -> tp.measureText(text, a, b) }
            if (lines.size * lineH <= maxH + 1f || size <= Ui.SMALL) break
            size -= 1f
        }
        val fit = ((maxH + 1f) / lineH).toInt().coerceAtLeast(1)
        cut = lines.size > fit
        if (cut) lines = lines.take(fit)
        textW = lines.maxOf { (a, b) -> tp.measureText(text, a, b) }
    }

    /**
     * Draws it inside [room], its tail at ([tipX], [tipY]) ([restY] when 小K stands still), with [count]
     * characters out. [breath]: there is more to come, and three small dots say so. The chips are
     * the caller's to draw, in [chipRects].
     */
    fun draw(c: Canvas, room: RectF, tipX: Float, tipY: Float, restY: Float, count: Int, breath: Boolean, now: Long, alpha: Float) {
        chipRects.clear()
        if (!visible) return
        val t = host.theme
        val padX = dp(14f); val padY = dp(if (low) 8f else 10f)
        val tail = dp(if (low) 13f else 10f)
        val chipH = if (chips.isEmpty()) 0f else dp(CHIP)
        val chipGap = dp(6f); val over = if (chipH > 0f) chipH + dp(7f) else 0f
        lay((room.width() - 2 * padX).coerceAtLeast(1f), (restY - tail - room.top - 2 * padY - over).coerceAtLeast(1f))
        // three choices on a narrow phone sit closer
        val tight = if (chips.isEmpty()) 0f else ((chips.sum() + chipGap * (chips.size - 1) - (room.width() - 2 * padX)) / chips.size).coerceAtLeast(0f)
        val chipsW = if (chips.isEmpty()) 0f else chips.sum() + chipGap * (chips.size - 1) - tight * chips.size
        val w = (maxOf(textW, chipsW) + 2 * padX).coerceIn(dp(44f), room.width())
        val h = lines.size * lineH + 2 * padY + over
        // a little to one side of its head, as in a drawing, and never outside its room
        val left = (tipX - w * 0.42f).coerceIn(room.left, maxOf(room.left, room.right - w))
        if (!placed) { placed = true; bw.snap(w); bh.snap(h); bx.snap(left) }
        else {
            if (bw.target != w) bw.animateTo(w)
            if (bh.target != h) bh.animateTo(h)
            if (bx.target != left) bx.animateTo(left)
        }
        bw.step(); bh.step(); bx.step(); pop.step()
        val bottom = tipY - tail
        rect.set(bx.value, bottom - bh.value, bx.value + bw.value, bottom)
        val a = (alpha * fade.value * (if (leaving) 1f else (pop.value * 2f - 0.9f).coerceIn(0f, 1f))).coerceIn(0f, 1f)
        val scale = if (leaving) 0.96f + 0.04f * fade.value else pop.value
        c.save()
        c.scale(scale, scale, tipX, tipY)
        val paper = host.paper
        val rad = minOf(dp(17f), rect.height() / 2)
        if (low) {
            bg.color = Colors.fade(t.surface, 0.72f * a)
            c.drawRoundRect(rect, rad, rad, bg)
            // two dots, smaller towards its head
            val x0 = (tipX + (rect.centerX() - tipX) * 0.35f).coerceIn(rect.left + rad, rect.right - rad)
            c.drawCircle(x0, rect.bottom + dp(5.5f), dp(3.2f), bg)
            c.drawCircle(x0 + (tipX - x0) * 0.6f, rect.bottom + dp(11f), dp(1.9f), bg)
        } else {
            shape(tipX, tipY - dp(0.5f), rad)
            host.face.sheet(c, path, t, paper, a, host.borders)
        }
        // the words, line by line as far as they are out; the last ones still rising into place
        if (count > shown) { for (i in shown until minOf(count, seen.size)) seen[i] = if (instant) now - RISE_MS else now; shown = count }
        val ink = if (low) t.inkSoft else t.ink
        val x = rect.left + padX; val y = rect.top + padY
        c.save()
        c.clipRect(rect.left, rect.top, rect.right, rect.bottom)
        rising = false
        for ((i, line) in lines.withIndex()) {
            val s = line[0]
            if (s >= count) break
            // the last one there is room for gives its end for the dots
            val dots = cut && i == lines.lastIndex
            val e = minOf(if (dots) maxOf(s, line[1] - 1) else line[1], count)
            val base = y + i * lineH + baseline
            var solid = e
            while (solid > s && now - seen[solid - 1] < RISE_MS) solid--
            // half of a pair is never drawn alone
            if (solid in 1 until text.length && text[solid - 1].isHighSurrogate()) solid--
            tp.color = Colors.fade(ink, a)
            if (solid > s) c.drawText(text, s, solid, x, base, tp)
            var k = solid
            while (k < e) {
                val n = if (text[k].isHighSurrogate() && k + 1 < e) 2 else 1
                val p = ((now - seen[k]).toFloat() / RISE_MS).coerceIn(0f, 1f)
                rising = true
                tp.color = Colors.fade(ink, a * p)
                c.drawText(text, k, k + n, x + tp.measureText(text, s, k), base + dp(2.5f) * (1f - p), tp)
                k += n
            }
            if (dots && e == line[1] - 1) { tp.color = Colors.fade(ink, a); c.drawText("…", x + tp.measureText(text, s, e), base, tp) }
        }
        c.restore()
        if (breath && chips.isEmpty()) {
            val step = ((now - bornAt) / DOT_MS % 4).toInt()
            for (i in 0..2) {
                bg.color = Colors.fade(t.accent, a * (if (i == step) 0.85f else 0.28f))
                c.drawCircle(rect.right - dp(9f) - (2 - i) * dp(5f), rect.bottom - dp(6f), dp(1.35f), bg)
            }
        }
        if (chipH > 0f && !leaving) {
            var cx = rect.left + padX
            val top = rect.bottom - padY - chipH + dp(1f)
            for (cw in chips) { chipRects += RectF(cx, top, cx + cw - tight, top + chipH); cx += cw - tight + chipGap }
        }
        c.restore()
    }

    /** The sheet and its tail in one outline, so one shadow falls under both. */
    private fun shape(tipX: Float, tipY: Float, rad: Float) {
        val r = rect
        val half = dp(9f)
        val from = (tipX + (r.centerX() - tipX) * 0.3f).coerceIn(r.left + rad + half, maxOf(r.left + rad + half, r.right - rad - half))
        path.rewind()
        path.moveTo(r.left + rad, r.top)
        path.lineTo(r.right - rad, r.top)
        path.arcTo(r.right - 2 * rad, r.top, r.right, r.top + 2 * rad, -90f, 90f, false)
        path.lineTo(r.right, r.bottom - rad)
        path.arcTo(r.right - 2 * rad, r.bottom - 2 * rad, r.right, r.bottom, 0f, 90f, false)
        path.lineTo(from + half, r.bottom)
        path.cubicTo(from + half * 0.35f, r.bottom, tipX + dp(1.6f), tipY - dp(3f), tipX, tipY)
        path.cubicTo(tipX - dp(3f), tipY - dp(3f), from - half * 0.55f, r.bottom, from - half, r.bottom)
        path.lineTo(r.left + rad, r.bottom)
        path.arcTo(r.left, r.bottom - 2 * rad, r.left + 2 * rad, r.bottom, 90f, 90f, false)
        path.lineTo(r.left, r.top + rad)
        path.arcTo(r.left, r.top, r.left + 2 * rad, r.top + 2 * rad, 180f, 90f, false)
        path.close()
    }

    companion object {
        /** A character rises into place in this long. */
        private const val RISE_MS = 110L
        /** The dots pass the light on this often. */
        const val DOT_MS = 260L
        /** A chip in it is this high (dp). */
        const val CHIP = 28f
    }
}
