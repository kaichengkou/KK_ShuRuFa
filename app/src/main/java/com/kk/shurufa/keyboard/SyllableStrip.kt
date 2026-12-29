package com.kk.shurufa.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import com.kk.shurufa.Prefs
import kotlin.math.abs

/**
 * 逐字选's row over the opened candidates: 词组, then a cell for every syllable typed, its character
 * over its pinyin. A character still Rime's own guess is in a softer ink than one picked by hand.
 * The highlight glides to the cell being chosen for; while one is, 上屏 waits at the end.
 */
@SuppressLint("ViewConstructor")
class SyllableStrip(context: Context, prefs: Prefs) : KbView(context, prefs) {
    /** [toned]: the words below are narrowed by this syllable's tone. */
    class Cell(val text: String, val pinyin: String, val picked: Boolean, val toned: Boolean = false)

    /** 词组 (again: every tone let go), a cell, 上屏. */
    var onWords: (() -> Unit)? = null
    var onCell: ((Int) -> Unit)? = null
    var onDone: (() -> Unit)? = null
    var onFeedback: (() -> Unit)? = null
    /** A vertical drag moves the sheet the row sits in, as on [TabStrip]. */
    var onVerticalDrag: ((phase: Int, rawY: Float, velocity: Float) -> Unit)? = null

    private var cells: List<Cell> = emptyList()
    /** The cell being chosen for; -1 while the words are shown. */
    private var at = -1
    /** Where the highlight is: 0 on 词组, 1… on the cells. */
    private val pill = Spring(0f, stiffness = 1000f, dampingRatio = 0.76f)
    private val done = Tween(0f)
    private var scrollX = 0f
    private val scroller = OverScroller(context, DecelerateInterpolator())

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val r = RectF()
    private var fade: LinearGradient? = null
    private var fadeAt = 0f

    fun set(list: List<Cell>, open: Int) {
        val fresh = cells.size != list.size
        cells = list
        pill.enabled = Motion.on(prefs)
        if (fresh) { pill.snap(open + 1f); done.set(if (open >= 0) 1f else 0f); scroller.forceFinished(true); scrollX = 0f }
        else if (open != at) {
            pill.animateTo(open + 1f)
            done.animateTo(if (open >= 0) 1f else 0f, dur(Motion.SWAP), Motion.ENTER)
        }
        val moved = open != at
        at = open
        if (moved && width > 0) reveal()
        invalidate()
        readerChanged()
    }

    init {
        readable {
            buildList {
                add(Readable(if (at < 0) "词组，已选中" else "词组", cellRect(0)) { onFeedback?.invoke(); onWords?.invoke() })
                cells.forEachIndexed { i, c ->
                    add(Readable("第${i + 1}字，${c.text}，${c.pinyin}" + if (i == at) "，已选中" else "", cellRect(i + 1)) { onFeedback?.invoke(); onCell?.invoke(i) })
                }
                if (at >= 0) add(Readable("上屏", doneRect()) { onFeedback?.invoke(); onDone?.invoke() })
            }
        }
    }

    override fun onThemeChanged() { fade = null }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { fade = null; scrollX = scrollX.coerceIn(0f, maxScroll) }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), dp(46f).toInt())
    }

    // ---- where things are ----
    private val wordsW get() = chipWidth(WORDS, textSp = Ui.LABEL) - dp(4f)
    private val cellW get() = dp(38f)
    private val gap get() = dp(2f)

    /** Edges of place [i] (0: 词组, 1…: the cells), before scrolling. */
    private fun left(i: Int): Float = if (i == 0) dp(Ui.EDGE - 4f) else dp(Ui.EDGE - 4f) + wordsW + dp(4f) + (i - 1) * (cellW + gap)
    private fun right(i: Int): Float = left(i) + if (i == 0) wordsW else cellW
    private fun cellRect(i: Int) = RectF(left(i) - scrollX, dp(3f), right(i) - scrollX, height - dp(3f))

    private fun doneRect() = RectF(width - dp(Ui.EDGE) - chipWidth(DONE, textSp = Ui.LABEL), height / 2f - dp(Ui.CHIP_H) / 2, width - dp(Ui.EDGE), height / 2f + dp(Ui.CHIP_H) / 2)
    /** The row ends where 上屏 begins. */
    private val viewRight get() = if (at >= 0) width - dp(Ui.EDGE) - chipWidth(DONE, textSp = Ui.LABEL) - dp(6f) else width.toFloat()
    private val maxScroll get() = (right(cells.size) + dp(Ui.EDGE) - viewRight).coerceAtLeast(0f)

    /** The open cell comes into view, and a little of the one after it. */
    private fun reveal() {
        val i = at + 1
        val l = left(i) - dp(24f); val e = right(i) + dp(30f)
        val to = when {
            i == 0 -> 0f
            l < scrollX -> l
            e > scrollX + viewRight -> e - viewRight
            else -> scrollX
        }.coerceIn(0f, maxScroll)
        if (abs(to - scrollX) < 1f) return
        if (!Motion.on(prefs)) { scrollX = to; return }
        scroller.forceFinished(true)
        scroller.startScroll(scrollX.toInt(), 0, (to - scrollX).toInt(), 0, dur(Motion.PANEL).toInt())
    }

    private fun glide(f: (Int) -> Float): Float {
        val p = pill.value.coerceIn(0f, cells.size.toFloat())
        val i = p.toInt()
        val k = p - i
        return if (k == 0f) f(i) else f(i) + (f(minOf(i + 1, cells.size)) - f(i)) * k
    }

    override fun onDraw(c: Canvas) {
        val t = theme
        c.drawColor(t.background)
        if (cells.isEmpty()) return
        if (scroller.computeScrollOffset()) { scrollX = scroller.currX.toFloat().coerceIn(0f, maxScroll); postInvalidateOnAnimation() }
        if (pill.running) { pill.step(); postInvalidateOnAnimation() }
        val shown = done.value
        if (done.running) postInvalidateOnAnimation()
        val radius = dp(prefs.keyRadiusDp)
        c.save()
        c.translate(-scrollX, 0f)
        // 词组 is the resting state: the highlight comes up as a syllable is opened
        r.set(glide(::left), dp(3f), glide(::right), height - dp(3f))
        bg.color = Colors.fade(t.accentSoft, pill.value.coerceIn(0f, 1f))
        c.drawRoundRect(r, radius, radius, bg)
        fun near(i: Int) = (1f - abs(pill.value - i)).coerceIn(0f, 1f)
        tp.textSize = sp(Ui.LABEL)
        near(0).let { k -> tp.typeface = if (k > 0.5f) Ui.medium else Ui.regular; tp.color = Colors.blend(t.inkSoft, t.accent, k) }
        drawText(c, WORDS, (left(0) + right(0)) / 2, height / 2f, tp)
        for ((i, cell) in cells.withIndex()) {
            val l = left(i + 1)
            if (l - scrollX > width || l + cellW < scrollX) continue
            val k = near(i + 1)
            val x = l + cellW / 2
            tp.typeface = if (cell.picked) Ui.medium else Ui.regular
            tp.textSize = sp(Ui.CANDIDATE)
            tp.color = Colors.blend(if (cell.picked) t.ink else t.inkSoft, t.accent, k)
            drawText(c, cell.text, x, dp(17f), tp)
            tp.typeface = Ui.regular
            tp.textSize = sp(Ui.HINT)
            tp.color = Colors.blend(if (cell.toned) t.accent else t.hint, t.accent, k)
            val w = tp.measureText(cell.pinyin)
            if (w > cellW - dp(2f)) tp.textSize *= (cellW - dp(2f)) / w
            drawText(c, cell.pinyin, x, height - dp(11f), tp)
        }
        c.restore()
        if (shown > 0f) {
            val b = doneRect()
            val edge = b.left - dp(8f)
            if (fade == null || fadeAt != edge) {
                fadeAt = edge
                fade = LinearGradient(edge - dp(18f), 0f, edge, 0f, Colors.alpha(t.background, 0), t.background, Shader.TileMode.CLAMP)
            }
            if (right(cells.size) - scrollX > edge - dp(18f)) drawFade(c, fade!!, edge - dp(18f), 0f, width.toFloat(), height.toFloat(), shown)
            b.offset((1f - shown) * dp(10f), 0f)
            drawChip(c, b, DONE, ChipStyle.PRIMARY, pressed = pressed == DONE_AT, textSp = Ui.LABEL, alpha = shown)
        }
    }

    // ---- touch ----
    private var pressed = NONE
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var drag = 0   // 0 undecided, 1 along the row, 2 the sheet
    private var vt: VelocityTracker? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    private fun placeAt(x: Float): Int {
        if (at >= 0 && x >= doneRect().left - dp(6f)) return DONE_AT
        val p = x + scrollX
        return (0..cells.size).firstOrNull { p >= left(it) - dp(3f) && p < right(it) + dp(3f) } ?: NONE
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                scroller.forceFinished(true)
                downX = e.x; downY = e.y; lastX = e.x; drag = 0
                pressed = placeAt(e.x)
                vt?.recycle(); vt = VelocityTracker.obtain().also { it.addMovement(e) }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                val dx = e.x - downX; val dy = e.y - downY
                if (drag == 0 && (abs(dx) > slop || abs(dy) > slop)) {
                    drag = if (abs(dx) >= abs(dy)) 1 else 2
                    pressed = NONE
                    parent?.requestDisallowInterceptTouchEvent(true)
                    if (drag == 2) onVerticalDrag?.invoke(0, e.rawY - dy, 0f)
                }
                if (drag == 1) { scrollX = (scrollX - (e.x - lastX)).coerceIn(0f, maxScroll); invalidate() }
                if (drag == 2) onVerticalDrag?.invoke(1, e.rawY, 0f)
                lastX = e.x
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                vt?.addMovement(e); vt?.computeCurrentVelocity(1000)
                val up = e.actionMasked == MotionEvent.ACTION_UP
                when (drag) {
                    1 -> if (up) { scroller.fling(scrollX.toInt(), 0, -(vt?.xVelocity ?: 0f).toInt(), 0, 0, maxScroll.toInt(), 0, 0); postInvalidateOnAnimation() }
                    2 -> onVerticalDrag?.invoke(2, e.rawY, if (up) vt?.yVelocity ?: 0f else 0f)
                    else -> if (up && pressed != NONE && pressed == placeAt(e.x)) {
                        val p = pressed
                        pressed = NONE
                        onFeedback?.invoke()
                        when (p) { DONE_AT -> onDone?.invoke(); 0 -> onWords?.invoke(); else -> onCell?.invoke(p - 1) }
                    }
                }
                vt?.recycle(); vt = null; drag = 0; pressed = NONE
                invalidate()
            }
        }
        return true
    }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); scroller.forceFinished(true); vt?.recycle(); vt = null }

    private companion object {
        const val WORDS = "词组"
        const val DONE = "上屏"
        const val NONE = -2
        const val DONE_AT = -1
    }
}
