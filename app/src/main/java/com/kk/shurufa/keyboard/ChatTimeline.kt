package com.kk.shurufa.keyboard

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.util.TypedValue
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.roundToInt

/** What came back, read in place: a tool's one answer, or a conversation with the questions on the right. It scrolls on its own, so the text line stays in reach. */
internal class ChatTimeline(private val host: KbView) {
    /** [styled]: shown as it is (a rewrite with its changes marked); otherwise the reply's own markup is. */
    data class Message(val mine: Boolean, val text: String, val styled: CharSequence? = null)

    private class Block(val layout: StaticLayout, val top: Float, val mine: Boolean, val pad: Float) {
        val bottom get() = top + layout.height + 2 * pad
        /** As wide as its longest line, not as the room it had. */
        val textWidth = if (mine) (0 until layout.lineCount).maxOf { layout.getLineWidth(it) } else 0f
    }

    private val metrics = host.resources.displayMetrics
    private fun dp(value: Float) = value * metrics.density
    private fun sp(value: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, metrics)
    private val viewport = RectF()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scroller = OverScroller(host.context)
    private val slop = ViewConfiguration.get(host.context).scaledTouchSlop
    private val minimumVelocity = ViewConfiguration.get(host.context).scaledMinimumFlingVelocity
    private val maximumVelocity = ViewConfiguration.get(host.context).scaledMaximumFlingVelocity
    private var velocity: VelocityTracker? = null
    private var downY = 0f
    private var lastY = 0f
    private var dragging = false
    private var scroll = 0f
    private var maxScroll = 0f
    private var scrollToLatest = true
    private var messages = emptyList<Message>()
    private var blocks = emptyList<Block>()
    private val layouts = HashMap<Message, StaticLayout>()
    private var revision = -1
    private var layoutWidth = 0
    private var dirty = true
    val canScroll get() = maxScroll > 0f
    val hasMessages get() = messages.isNotEmpty()
    val latestVisible get() = blocks.lastOrNull()?.let {
        !it.mine && it.top + minOf(dp(12f), it.layout.height.toFloat()) <= scroll + viewport.height()
    } == true

    fun submit(new: List<Message>, exchange: Int) {
        if (revision != exchange) {
            revision = exchange
            showLatest()
        }
        if (messages != new) {
            layouts.keys.retainAll(new.toSet())
            messages = new
            dirty = true
        }
    }

    fun showLatest() {
        scroller.forceFinished(true)
        scrollToLatest = true
        host.invalidate()
    }

    fun invalidateLayouts() {
        layouts.clear()
        dirty = true
    }

    private val padX get() = dp(10f)

    /** Lays it out for [room]; its whole height. */
    fun layout(room: Int): Float {
        val theme = host.theme
        val padY = dp(5f)
        val width = (room - dp(7f)).toInt().coerceAtLeast(1)
        if (width != layoutWidth) { layoutWidth = width; invalidateLayouts() }
        if (dirty) {
            var y = dp(3f)
            blocks = messages.map { message ->
                // The question stands on the right in a bubble of its own size, as in every chat.
                // Keep the answer at the full column width so the first screen still contains
                // useful text on a 320 dp device.
                val layout = layouts.getOrPut(message) {
                    val styled = message.styled ?: if (message.mine) message.text else chatDisplayText(chatBody(message.text))
                    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                        textSize = sp(if (message.mine) Ui.SMALL else Ui.EMPHASIS)
                        color = if (message.mine) theme.inkSoft else theme.ink
                        typeface = Ui.regular
                    }
                    val w = if (message.mine) (width * 0.84f - 2 * padX).toInt().coerceAtLeast(1) else width
                    StaticLayout.Builder.obtain(styled, 0, styled.length, paint, w)
                        .setLineSpacing(dp(2f), 1f).setIncludePad(false).build()
                }
                Block(layout, y, message.mine, if (message.mine) padY else 0f).also { y = it.bottom + dp(if (it.mine) 8f else 14f) }
            }
            dirty = false
        }
        return (blocks.lastOrNull()?.bottom ?: 0f) + dp(3f)
    }

    fun draw(c: Canvas, bounds: RectF) {
        viewport.set(bounds)
        if (bounds.isEmpty) return
        val theme = host.theme
        maxScroll = (layout(bounds.width().toInt()) - bounds.height()).coerceAtLeast(0f)
        val width = layoutWidth
        if (scrollToLatest) {
            // the last question with its reply; a line of 小K's own is read by itself
            val last = blocks.lastIndex
            val latest = if (last > 0 && !blocks[last].mine && blocks[last - 1].mine) last - 1 else last
            val question = blocks.getOrNull(latest)
            val reply = blocks.getOrNull(latest + 1)
            val start = question?.top ?: 0f
            val top = if (question?.mine == true && reply != null && reply.top - start > bounds.height() / 2)
                reply.top else start
            scroll = (top - dp(3f)).coerceIn(0f, maxScroll)
            scrollToLatest = false
        }
        if (scroller.computeScrollOffset()) {
            scroll = scroller.currY.toFloat()
            if (!scroller.isFinished) host.postInvalidateOnAnimation()
        }
        scroll = scroll.coerceIn(0f, maxScroll)
        c.save()
        c.clipRect(bounds)
        c.translate(bounds.left, bounds.top - scroll)
        for (block in blocks) {
            if (block.bottom < scroll || block.top > scroll + bounds.height()) continue
            val left = if (block.mine) width - block.textWidth - padX else 0f
            if (block.mine) {
                val round = minOf(dp(12f), (block.bottom - block.top) / 2)
                fill.color = theme.soft
                c.drawRoundRect(left - padX, block.top, width.toFloat(), block.bottom, round, round, fill)
            }
            c.save()
            c.translate(left, block.top + block.pad)
            block.layout.draw(c)
            c.restore()
        }
        c.restore()
        if (maxScroll > 0f) {
            val range = bounds.height()
            val handle = (range * range / (range + maxScroll)).coerceIn(minOf(dp(12f), range), range)
            val y = bounds.top + (range - handle) * (scroll / maxScroll)
            fill.color = Colors.blend(theme.surface, theme.inkSoft, 0.36f)
            c.drawRoundRect(bounds.right - dp(2f), y, bounds.right, y + handle, dp(1f), dp(1f), fill)
        }
    }

    fun touch(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (!viewport.contains(event.x, event.y)) return false
            scroller.forceFinished(true)
            velocity?.recycle()
            velocity = VelocityTracker.obtain()
            downY = event.y; lastY = downY; dragging = false
        }
        val tracker = velocity ?: return false
        tracker.addMovement(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(event.y - downY) > slop) { dragging = true; lastY = downY }
                if (dragging) {
                    scroll = (scroll + lastY - event.y).coerceIn(0f, maxScroll)
                    host.invalidate()
                    lastY = event.y
                }
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    tracker.computeCurrentVelocity(1000, maximumVelocity.toFloat())
                    if (abs(tracker.yVelocity) > minimumVelocity) {
                        scroller.fling(0, scroll.roundToInt(), 0, -tracker.yVelocity.roundToInt(), 0, 0, 0, maxScroll.roundToInt())
                        host.postInvalidateOnAnimation()
                    }
                }
                cancelTouch()
            }
            MotionEvent.ACTION_CANCEL -> cancelTouch()
        }
        return true
    }

    fun cancelTouch() {
        velocity?.recycle(); velocity = null
        dragging = false
    }
}

private val chatHeading = Regex("^#{1,6}\\s+(.+)")
private val chatListItem = Regex("^\\s*[-*]\\s+(.+)")
private val chatInline = Regex("\\*\\*(?=\\S)([^*\\n]+?)\\*\\*|(?<!\\*)\\*(?=\\S)([^*\\n]+?)\\*(?!\\*)|`([^`\\n]+)`")

// Only suppress a short standalone shark stage direction before actual text. Preserve
// italic headings, ordinary emphasis, arithmetic and code. The original remains in history.
private val sharkAside = Regex("""^\*[^*\r\n]{0,40}(?:游过来|吐.{0,4}泡泡|摇.{0,3}尾巴|[甩挥].{0,3}鳍)[^*\r\n]{0,24}\*[ \t]*\r?\n""")

internal fun chatBody(reply: String): String {
    val aside = sharkAside.find(reply) ?: return reply
    return reply.substring(aside.range.last + 1).trimStart('\r', '\n').ifBlank { reply }
}

/** Common reply markup for display and plain-text insertion. */
internal fun chatDisplayText(reply: String): CharSequence {
    val shown = SpannableStringBuilder()
    var code = false
    var hasLine = false
    fun span(style: Any, start: Int) {
        if (shown.length > start) shown.setSpan(style, start, shown.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    for (line in reply.lineSequence()) {
        if (line.trimStart().startsWith("```")) { code = !code; continue }
        if (hasLine) shown.append('\n')
        hasLine = true
        val start = shown.length
        if (code) { shown.append(line); span(TypefaceSpan("monospace"), start); continue }
        val heading = chatHeading.matchEntire(line)
        val item = chatListItem.matchEntire(line)
        val value = heading?.groupValues?.get(1) ?: item?.let { "• ${it.groupValues[1]}" } ?: line
        var from = 0
        for (part in chatInline.findAll(value)) {
            shown.append(value, from, part.range.first)
            val at = shown.length
            when {
                part.groups[1] != null -> { shown.append(part.groupValues[1]); span(StyleSpan(Typeface.BOLD), at) }
                part.groups[2] != null -> { shown.append(part.groupValues[2]); span(StyleSpan(Typeface.ITALIC), at) }
                else -> { shown.append(part.groupValues[3]); span(TypefaceSpan("monospace"), at) }
            }
            from = part.range.last + 1
        }
        shown.append(value, from, value.length)
        if (heading != null) span(StyleSpan(Typeface.BOLD), start)
    }
    return shown
}
