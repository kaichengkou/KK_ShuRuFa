package com.kk.shurufa.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import com.kk.shurufa.Prefs

/**
 * 文字编辑: a round direction pad with 选择 in its middle, 开头 · 全选 · 结尾 under it (of the whole
 * text, which on a phone is what is usually meant; held, of this line), and
 * 删除 / 复制 / 剪切 / 粘贴 down the right side; on the left one switch, whether a copy keeps its
 * formatting. The pad's four sectors and the side keys use the
 * keyboard's own soft and solid fills. Arrows and 删除 repeat while held (sliding to another
 * sector keeps going in the new direction). 复制 and 剪切 are dimmed while nothing is selected.
 */
@SuppressLint("ViewConstructor")
class EditPanel(context: Context, prefs: Prefs) : KbView(context, prefs) {
    /** 开头 or 结尾 (true) held: the caret goes to this line's. */
    var onLineEdge: ((Boolean) -> Unit)? = null
    var onAction: ((Fn) -> Unit)? = null
    var onFormat: ((Boolean) -> Unit)? = null
    var plain = prefs.clipPlain
        set(v) { if (field != v) { field = v; formatPos.animateTo(if (v) 1f else 0f, dur(200)); readerChanged(); invalidate() } }
    private val formatPos = Tween(if (plain) 1f else 0f)
    private val formatBox = RectF()
    private val formatRows = arrayOf(RectF(), RectF())
    private var formatDown = -1
    var onFeedback: ((Feel) -> Unit)? = null
    var selecting = false
        set(v) { if (field != v) { field = v; selAnim.animateTo(if (v) 1f else 0f, dur(180), Motion.MOVE) }; invalidate() }
    var hasSelection = false
        set(v) { if (field != v) { field = v; readerChanged(); invalidate() } }
    /** "icon", "both" or "text" (光标面板标签). */
    var labels = "both"

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val ip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val selAnim = Tween(0f)
    private val handler = Handler(Looper.getMainLooper())

    private enum class Kind { ARROW, SELECT, SOFT }
    private class Btn(val fn: Fn, val icon: String, val text: String, val kind: Kind, val repeat: Boolean) {
        val r = RectF()
        val press = Tween(0f)
    }

    private val buttons = listOf(
        Btn(Fn.HOME, "home", "开头", Kind.SOFT, false),
        Btn(Fn.SELECT_ALL, "select_all", "全选", Kind.SOFT, false),
        Btn(Fn.END, "end", "结尾", Kind.SOFT, false),
        Btn(Fn.BACKSPACE, "backspace", "删除", Kind.SOFT, true),
        Btn(Fn.COPY, "copy", "复制", Kind.SOFT, false),
        Btn(Fn.CUT, "cut", "剪切", Kind.SOFT, false),
        Btn(Fn.PASTE, "paste", "粘贴", Kind.SOFT, false),
    )
    // the dial: its four sectors and the center are buttons too, hit by angle and distance
    private val arrows = mapOf(
        Dir.UP to Btn(Fn.UP, "up", "", Kind.ARROW, true),
        Dir.DOWN to Btn(Fn.DOWN, "down", "", Kind.ARROW, true),
        Dir.LEFT to Btn(Fn.LEFT, "left", "", Kind.ARROW, true),
        Dir.RIGHT to Btn(Fn.RIGHT, "right", "", Kind.ARROW, true),
    )
    private val center = Btn(Fn.SELECT, "cursor", "选择", Kind.SELECT, false)
    private var dcx = 0f
    private var dcy = 0f
    private var dr = 0f
    private val innerR get() = dr * 0.4f
    private var pressed: Btn? = null
    private val tmp = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = layoutButtons()

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelGesture()
    }

    fun cancelGesture() {
        handler.removeCallbacks(repeatRunnable); handler.removeCallbacks(holdEdge)
        formatDown = -1
        pressed?.press?.set(0f)
        pressed = null
    }

    private fun layoutButtons() {
        // the keyboard's own margins, so the edges line up with the letters
        val side = dp(4f); val top = dp(6f); val bottom = height - dp(prefs.bottomPaddingDp + 2f)
        val g = dp(prefs.keyGapDp)
        val colW = (width - 2 * side - g) * 0.24f
        val leftW = width - 2 * side - g - colW
        val stripH = ((bottom - top) * 0.25f).coerceIn(dp(38f), dp(52f))
        val sw = (leftW - 2 * g) / 3
        for (i in 0 until 3) {
            val x = side + i * (sw + g)
            buttons[i].r.set(x, bottom - stripH, x + sw, bottom)
        }
        val rx = side + leftW + g
        val rh = (bottom - top - 3 * g) / 4
        for (i in 0 until 4) {
            val y = top + i * (rh + g)
            buttons[3 + i].r.set(rx, y, rx + colW, y + rh)
        }
        val areaBottom = bottom - stripH - g
        val rail = (leftW * .25f).coerceIn(dp(54f), dp(84f))
        dcx = side + (leftW + rail + g) / 2
        dcy = (top + areaBottom) / 2
        dr = minOf(leftW - rail - 2 * g, areaBottom - top) / 2
        val h = minOf(dp(46f), (areaBottom - top) / 2)
        formatRows[0].set(side, dcy - h, side + rail, dcy)
        formatRows[1].set(side, dcy, side + rail, dcy + h)
        formatBox.set(side, dcy - h, side + rail, dcy + h)
    }

    private fun enabled(b: Btn) = when (b.fn) { Fn.COPY, Fn.CUT -> hasSelection; else -> true }

    // ---- 读屏: the buttons, and the dial's sectors and center as boxes ----
    init { readable { readables() } }

    private fun readables(): List<Readable> {
        val i = innerR
        val dial = listOf(
            arrows.getValue(Dir.UP) to RectF(dcx - i, dcy - dr, dcx + i, dcy - i),
            arrows.getValue(Dir.DOWN) to RectF(dcx - i, dcy + i, dcx + i, dcy + dr),
            arrows.getValue(Dir.LEFT) to RectF(dcx - dr, dcy - i, dcx - i, dcy + i),
            arrows.getValue(Dir.RIGHT) to RectF(dcx + i, dcy - i, dcx + dr, dcy + i),
            center to RectF(dcx - i, dcy - i, dcx + i, dcy + i),
        )
        return (dial + buttons.map { it to it.r }).map { (b, r) ->
            val name = when {
                b === center && selecting -> "${b.fn.said}，已开启"
                !enabled(b) -> "${b.fn.said}，先选中文字"
                b.fn == Fn.HOME -> "全文开头，长按到本行开头"
                b.fn == Fn.END -> "全文结尾，长按到本行末尾"
                else -> b.fn.said
            }
            Readable(name, RectF(r)) { fire(b) }
        } + formatRows.mapIndexed { index, rect ->
            val label = if (index == 0) "保留格式" else "纯文本"
            Readable(label + if (plain == (index == 1)) "，已选中" else "", RectF(rect)) { setFormat(index) }
        }
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(theme.background)
        var again = selAnim.running || formatPos.running
        val rad = dp(prefs.keyRadiusDp)
        val s = selAnim.value
        again = drawDial(c, s) || again
        // one of two, never both: a single switch whose tint slides from one to the other
        bg.color = theme.soft
        c.drawRoundRect(formatBox, rad, rad, bg)
        val fp = formatPos.value
        val pad = dp(3f)
        tmp.set(formatBox.left + pad, formatBox.top + pad, formatBox.right - pad, formatRows[0].bottom - pad)
        tmp.offset(0f, formatRows[0].height() * fp)
        bg.color = theme.accentSoft
        c.drawRoundRect(tmp, (rad - pad).coerceAtLeast(dp(3f)), (rad - pad).coerceAtLeast(dp(3f)), bg)
        for ((index, row) in formatRows.withIndex()) {
            val near = if (index == 0) 1f - fp else fp
            tp.typeface = if (near > 0.5f) Ui.medium else Ui.regular
            tp.textSize = minOf(sp(Ui.SMALL), (row.width() - dp(12f)) / 4)
            tp.color = blend(blend(theme.inkSoft, theme.ink, if (formatDown == index) 1f else 0f), theme.accent, near)
            text(c, if (index == 0) "保留格式" else "纯文本", row.centerX(), row.centerY())
        }
        tp.typeface = Ui.regular
        for (b in buttons) {
            val pv = b.press.value
            if (b.press.running) again = true
            val inset = dp(1.6f) * pv
            val r = tmp.apply { set(b.r.left + inset, b.r.top + inset, b.r.right - inset, b.r.bottom - inset) }
            when (b.kind) {
                Kind.ARROW -> {
                    if (prefs.keyBorders) { bg.color = theme.shadow; c.drawRoundRect(r.left, r.top + dp(1.2f), r.right, r.bottom + dp(1.2f), rad, rad, bg) }
                    bg.color = blend(theme.surface, theme.surfacePressed, pv)
                }
                Kind.SELECT -> bg.color = blend(blend(theme.soft, theme.accent, s), if (s > 0.5f) theme.accentPressed else theme.softPressed, pv)
                Kind.SOFT -> bg.color = blend(theme.soft, theme.softPressed, pv)
            }
            c.drawRoundRect(r, rad, rad, bg)
            drawLabel(c, b, r, s)
        }
        if (again) postShortFrame()
    }


    private val sector = android.graphics.Path()
    private val ring = RectF()
    private val core = RectF()

    /** Returns true while something on the dial is still animating. */
    private fun drawDial(c: Canvas, s: Float): Boolean {
        var again = false
        bg.color = theme.soft
        c.drawCircle(dcx, dcy, dr, bg)
        ring.set(dcx - dr, dcy - dr, dcx + dr, dcy + dr)
        core.set(dcx - innerR, dcy - innerR, dcx + innerR, dcy + innerR)
        for ((d, b) in arrows) {
            val pv = b.press.value
            if (b.press.running) again = true
            if (pv > 0.01f) {
                val start = when (d) { Dir.RIGHT -> -45f; Dir.DOWN -> 45f; Dir.LEFT -> 135f; Dir.UP -> 225f }
                sector.reset()
                sector.arcTo(ring, start, 90f, true)
                sector.arcTo(core, start + 90f, -90f)
                sector.close()
                bg.color = theme.accentSoft; bg.alpha = (255 * pv).toInt()
                c.drawPath(sector, bg)
                bg.alpha = 255
            }
            val mid = (dr + innerR) / 2
            val (x, y) = when (d) { Dir.UP -> dcx to dcy - mid; Dir.DOWN -> dcx to dcy + mid; Dir.LEFT -> dcx - mid to dcy; Dir.RIGHT -> dcx + mid to dcy }
            ip.color = blend(blend(theme.inkSoft, theme.accent, s), theme.accent, pv)
            Icons.draw(c, b.icon, x, y, dp(24f), ip)
        }
        // center: the selection toggle, solid like a key, accent while selecting
        val pv = center.press.value
        if (center.press.running) again = true
        val coreR = innerR - dp(3f) - dp(1.5f) * pv
        if (prefs.keyBorders) face.shadow(c, ring.apply { set(dcx - coreR, dcy - coreR, dcx + coreR, dcy + coreR) }, coreR, theme, prefs.style == "paper", (1f - pv) * (1f - s))
        bg.color = blend(blend(theme.surface, theme.accent, s), if (s > 0.5f) theme.accentPressed else theme.surfacePressed, pv)
        c.drawCircle(dcx, dcy, coreR, bg)
        tp.color = blend(theme.ink, theme.onAccent, s)
        tp.textSize = sp(Ui.BODY); tp.typeface = Ui.medium
        if (selecting && tp.measureText("选择中") > innerR * 1.65f) tp.textSize *= innerR * 1.65f / tp.measureText("选择中")
        text(c, if (selecting) "选择中" else "选择", dcx, dcy)
        tp.typeface = Ui.regular
        return again
    }

    private fun dialAt(x: Float, y: Float): Btn? {
        val dx = x - dcx; val dy = y - dcy
        val dist = kotlin.math.hypot(dx, dy)
        if (dist > dr + dp(6f)) return null
        if (dist < innerR) return center
        val deg = Math.toDegrees(kotlin.math.atan2(dy.toDouble(), dx.toDouble()))
        return arrows[when {
            deg >= -45 && deg < 45 -> Dir.RIGHT
            deg >= 45 && deg < 135 -> Dir.DOWN
            deg >= -135 && deg < -45 -> Dir.UP
            else -> Dir.LEFT
        }]
    }

    private fun drawLabel(c: Canvas, b: Btn, r: RectF, s: Float) {
        val alpha = if (enabled(b)) 255 else 90
        when (b.kind) {
            Kind.ARROW -> {
                ip.color = blend(theme.ink, theme.accent, s); ip.alpha = alpha
                Icons.draw(c, b.icon, r.centerX(), r.centerY(), dp(24f), ip)
            }
            Kind.SELECT -> {
                tp.color = blend(theme.ink, theme.onAccent, s)
                tp.textSize = sp(Ui.BODY); tp.typeface = Ui.medium
                text(c, if (selecting) "结束选择" else "开始选择", r.centerX(), r.centerY())
                tp.typeface = Ui.regular
            }
            Kind.SOFT -> {
                ip.color = theme.inkSoft; ip.alpha = alpha
                tp.color = theme.inkSoft; tp.alpha = alpha
                when (labels) {
                    "icon" -> Icons.draw(c, b.icon, r.centerX(), r.centerY(), dp(22f), ip)
                    "text" -> { tp.textSize = sp(Ui.BODY); text(c, b.text, r.centerX(), r.centerY()) }
                    else -> if (r.height() > dp(50f)) {
                        Icons.draw(c, b.icon, r.centerX(), r.centerY() - dp(9f), dp(20f), ip)
                        tp.textSize = sp(Ui.CAPTION)
                        text(c, b.text, r.centerX(), r.centerY() + dp(12f))
                    } else {
                        tp.textSize = sp(Ui.SMALL)
                        val tw = tp.measureText(b.text)
                        Icons.draw(c, b.icon, r.centerX() - tw / 2 - dp(5f), r.centerY(), dp(17f), ip)
                        text(c, b.text, r.centerX() + dp(9f), r.centerY())
                    }
                }
                tp.alpha = 255; ip.alpha = 255
            }
        }
    }

    private fun text(c: Canvas, s: String, x: Float, y: Float) = drawText(c, s, x, y, tp)

    private fun blend(a: Int, b: Int, t: Float) = Colors.blend(a, b, t)

    // ---- touch ----
    private val holdEdge = Runnable {
        val b = pressed ?: return@Runnable
        if (b.fn != Fn.HOME && b.fn != Fn.END) return@Runnable
        pressed = null
        release(b)
        onFeedback?.invoke(Feel.POPUP)
        onLineEdge?.invoke(b.fn == Fn.END)
    }
    private var repeats = 0
    private val repeatRunnable = object : Runnable {
        override fun run() {
            val b = pressed ?: return
            fire(b, repeat = true)
            repeats++
            // speeds up a little the longer it is held
            handler.postDelayed(this, if (repeats < 6) 90 else if (repeats < 20) 55 else 35)
        }
    }

    private fun fire(b: Btn, repeat: Boolean = false) {
        if (!enabled(b)) return
        onFeedback?.invoke(if (repeat) Feel.REPEAT else Feel.PRESS)
        onAction?.invoke(b.fn)
    }

    private fun release(b: Btn?) {
        b?.press?.animateTo(0f, dur(Motion.RELEASE), Motion.ENTER); invalidate()
    }

    private fun setFormat(index: Int) {
        plain = index == 1
        onFeedback?.invoke(Feel.PRESS)
        onFormat?.invoke(plain)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                formatDown = formatRows.indexOfFirst { it.contains(e.x, e.y) }
                if (formatDown >= 0) { invalidate(); return true }
                val half = dp(prefs.keyGapDp) / 2
                val b = dialAt(e.x, e.y) ?: buttons.firstOrNull { RectF(it.r).apply { inset(-half, -half) }.contains(e.x, e.y) } ?: return true
                pressed = b; repeats = 0
                if (b.fn == Fn.HOME || b.fn == Fn.END) handler.postDelayed(holdEdge, LongPress.delay(420))
                b.press.animateTo(1f, dur(Motion.PRESS))
                if (b.repeat) { fire(b); handler.postDelayed(repeatRunnable, 380) }
                else onFeedback?.invoke(Feel.TOUCH)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (formatDown >= 0 && !formatRows[formatDown].contains(e.x, e.y)) { formatDown = -1; invalidate() }
                val b = pressed ?: return true
                if (b.kind == Kind.ARROW) {
                    // sliding round the dial turns the repeat to the new direction
                    val n = dialAt(e.x, e.y)
                    if (n != null && n !== b && n.kind == Kind.ARROW) {
                        b.press.animateTo(0f, dur(120)); n.press.animateTo(1f, dur(Motion.PRESS))
                        pressed = n; fire(n); invalidate()
                    } else if (n == null || n === center) { handler.removeCallbacks(repeatRunnable); handler.removeCallbacks(holdEdge); pressed = null; release(b) }
                    return true
                }
                if (b === center && dialAt(e.x, e.y) === center) return true
                if (!RectF(b.r).apply { inset(-dp(16f), -dp(16f)) }.contains(e.x, e.y)) {
                    handler.removeCallbacks(repeatRunnable); handler.removeCallbacks(holdEdge); pressed = null; release(b)
                }
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(repeatRunnable); handler.removeCallbacks(holdEdge)
                val index = formatDown
                formatDown = -1
                if (index >= 0) {
                    if (formatRows[index].contains(e.x, e.y)) setFormat(index)
                    invalidate()
                    return true
                }
                val b = pressed
                pressed = null
                if (b != null && !b.repeat) fire(b)
                release(b)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> { cancelGesture(); invalidate() }
        }
        return true
    }
}
