package com.kk.shurufa.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import com.kk.shurufa.Prefs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 快捷面板: everything on one page, in the order it is reached for. Switches first, as chips that
 * take the accent's tint when on (the chip is the state); then rows of things to insert or open,
 * each row named at its start; links to the settings last. The keyboard scrolls this page when
 * the content needs more height than the space available.
 */
@SuppressLint("ViewConstructor")
class QuickPanel(context: Context, prefs: Prefs) : KbView(context, prefs) {
    /** [on] is null for actions and true/false for switches; [sub] is a value shown after the name. */
    data class Tile(val id: String, val title: String, val sub: String = "", val on: Boolean? = null)

    enum class Kind { SWITCHES, ROW, FOOTER }
    class Section(val kind: Kind, val label: String, val tiles: List<Tile>)

    var onTile: ((String) -> Unit)? = null
    var onPress: (() -> Unit)? = null
    var sections: List<Section> = emptyList()
        set(v) {
            // a switch that changes fades into its new state instead of jumping
            v.flatMap { it.tiles }.forEach { t -> fills.getOrPut(t.id) { Tween(if (t.on == true) 1f else 0f) }.animateTo(if (t.on == true) 1f else 0f, dur(Motion.SWAP + 60)) }
            field = v
            requestLayout()
            invalidate()
            readerChanged()
        }

    // ---- 读屏: each tile by its name, its value, and a switch's state ----
    init {
        readable {
            val tiles = sections.flatMap { it.tiles }.associateBy { it.id }
            hits.all().mapNotNull { (id, r) ->
                val t = tiles[id] ?: return@mapNotNull null
                val sub = if (t.sub.isNotEmpty()) "，${t.sub}" else ""
                val state = when (t.on) { true -> "，已开启"; false -> "，已关闭"; null -> "" }
                Readable(t.title + sub + state, r) { onPress?.invoke(); onTile?.invoke(id) }
            }
        }
    }

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val ip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hits = Hits()
    private val fills = HashMap<String, Tween>()
    private var pressed: String? = null
    private val press = Tween(0f)
    private val appear = Tween(1f)
    private val r = RectF()

    fun animateIn() {
        if (Motion.on(prefs)) { appear.set(0f); appear.animateTo(1f, dur(Motion.PANEL), Motion.ENTER) }
        invalidate()
    }

    private class Placement(val tile: Tile, val bounds: RectF, val kind: Kind, val glyph: String?)
    private class Heading(val title: String, val y: Float)
    private class Page(val placements: List<Placement>, val headings: List<Heading>, val footerTop: Float?, val height: Float)
    private var page = Page(emptyList(), emptyList(), null, 0f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        page = layoutPage(width.toFloat())
        setMeasuredDimension(width, resolveSize(page.height.roundToInt(), heightMeasureSpec))
    }

    private fun layoutPage(width: Float): Page {
        val placements = ArrayList<Placement>()
        val headings = ArrayList<Heading>()
        val pad = dp(12f)
        val gap = dp(8f)
        val right = width - pad
        var y = dp(10f)
        var footerTop: Float? = null
        for (section in sections) {
            if (section.tiles.isEmpty()) continue
            if (section.kind == Kind.SWITCHES) {
                val h = dp(40f)
                val w = ((width - 2 * pad - 3 * gap) / 4).coerceAtLeast(1f)
                section.tiles.forEachIndexed { i, tile ->
                    val x = pad + i % 4 * (w + gap)
                    val top = y + i / 4 * (h + gap)
                    placements += Placement(tile, RectF(x, top, x + w, top + h), section.kind, null)
                }
                y += ((section.tiles.size + 3) / 4) * (h + gap) + dp(2f)
                continue
            }

            val footer = section.kind == Kind.FOOTER
            if (footer) footerTop = y
            val rowH = dp(if (footer) 34f else 36f)
            if (section.label.isNotEmpty()) headings += Heading(section.label, y + rowH / 2)
            val left = pad + if (section.label.isNotEmpty()) dp(40f) else 0f
            var x = left
            tp.typeface = Ui.regular
            tp.textSize = sp(if (footer) Ui.SMALL else Ui.LABEL)
            for (tile in section.tiles) {
                val glyph = glyphOf(tile.id)?.takeIf { it == Icons.KAY || it in Icons.all }
                val extra = if (glyph != null) dp(if (footer) 36f else 42f) else dp(26f)
                val w = (tp.measureText(tile.title) + extra).coerceAtMost((right - left).coerceAtLeast(1f))
                if (x != left && x + w > right) {
                    x = left
                    y += rowH + dp(4f)
                }
                placements += Placement(tile, RectF(x, y, x + w, y + rowH), section.kind, glyph)
                x += w + dp(5f)
            }
            y += rowH + gap
        }
        return Page(placements, headings, footerTop, y)
    }

    override fun onDraw(c: Canvas) {
        val t = theme
        c.drawColor(t.background)
        hits.clear()
        val a = appear.value
        var again = appear.running || press.running
        val bottomSpace = (height - page.height).coerceAtLeast(0f)
        page.footerTop?.let { top ->
            bg.color = t.divider
            c.drawRect(dp(12f), top + bottomSpace - dp(3f), width - dp(12f), top + bottomSpace - dp(3f) + dp(1f), bg)
        }
        tp.textAlign = Paint.Align.LEFT
        tp.typeface = Ui.medium
        tp.textSize = sp(Ui.SMALL)
        tp.color = t.hint
        page.headings.forEach { drawText(c, it.title, dp(14f), it.y, tp) }
        page.placements.forEachIndexed { i, p ->
            val tile = p.tile
            val shift = if (p.kind == Kind.FOOTER) bottomSpace else 0f
            val alpha = alpha(a, i + 1)
            if (alpha <= 0f) return@forEachIndexed
            r.set(p.bounds)
            r.offset(0f, shift + rise(a, i))
            when (p.kind) {
                Kind.SWITCHES -> {
                    val fill = fills[tile.id]
                    if (fill?.running == true) again = true
                    drawSwitch(c, tile, r, fill?.value ?: 0f, alpha)
                }
                Kind.ROW -> drawChip(c, tile, r, p.glyph, alpha)
                Kind.FOOTER -> drawLink(c, tile, r, p.glyph, alpha)
            }
            hits.add(tile.id, r)
        }
        if (again) postInvalidateOnAnimation()
    }

    /** Things arrive one after another, from a little lower. */
    private fun rise(a: Float, i: Int): Float = (1f - stagger(a, i)) * dp(8f)
    private fun alpha(a: Float, i: Int) = stagger(a, i)
    private fun stagger(a: Float, i: Int): Float { val d = (i * 0.03f).coerceAtMost(0.4f); return ((a - d) / (1 - d)).coerceIn(0f, 1f) }

    private fun glyphOf(id: String) = if (id == "tool:ai") prefs.kayIcon else GLYPHS[id] ?: GLYPHS[id.removePrefix("tool:")]

    private fun pressOf(id: String) = if (pressed == id) press.value else 0f

    private fun drawSwitch(c: Canvas, tile: Tile, rr: RectF, on: Float, alpha: Float) {
        val t = theme
        val pv = pressOf(tile.id)
        val rad = min(rr.height() / 2, dp(14f))
        rr.inset(pv * dp(1f), pv * dp(1f))
        // on is a state, so it takes the accent's tint, as a selected tab or tool does; the solid
        // accent is kept for the one thing a tap does (回车), and four of them here would shout
        val off = Colors.blend(t.soft, t.softPressed, pv)
        val lit = Colors.blend(t.accentSoft, t.accent, 0.25f * pv)
        bg.color = Colors.fade(Colors.blend(off, lit, on), alpha)
        c.drawRoundRect(rr, rad, rad, bg)
        val ink = Colors.fade(Colors.blend(t.ink, t.accent, on), alpha)
        val glyph = glyphOf(tile.id)
        val gx = rr.left + dp(18f)
        if (glyph != null) drawGlyph(c, glyph, gx, rr.centerY(), dp(16f), ink, filled = glyph == "ai" && on > 0.5f)
        tp.textAlign = Paint.Align.LEFT; tp.typeface = if (on > 0.5f) Ui.medium else Ui.regular; tp.textSize = sp(Ui.LABEL)
        tp.color = ink
        val title = if (tile.sub.isNotEmpty()) "${tile.title} ${tile.sub}" else tile.title
        val left = if (glyph != null) gx + dp(14f) else rr.left + dp(12f)
        val maxW = rr.right - dp(8f) - left
        val tw = tp.measureText(title)
        if (tw > maxW) tp.textSize *= maxW / tw
        drawText(c, title, left, rr.centerY(), tp)
        tp.typeface = Ui.regular
    }

    private fun drawChip(c: Canvas, tile: Tile, rr: RectF, glyph: String?, alpha: Float) {
        val t = theme
        val pv = pressOf(tile.id)
        bg.color = Colors.fade(Colors.blend(Colors.fade(t.soft, 0.52f), t.softPressed, pv), alpha)
        val radius = dp(10f)
        c.drawRoundRect(rr, radius, radius, bg)
        val ink = Colors.fade(t.ink, alpha)
        var tx = rr.left + dp(13f)
        if (glyph != null) { drawGlyph(c, glyph, rr.left + dp(19f), rr.centerY(), dp(15f), Colors.fade(t.inkSoft, alpha)); tx = rr.left + dp(31f) }
        tp.textAlign = Paint.Align.LEFT; tp.typeface = Ui.regular; tp.textSize = sp(Ui.LABEL); tp.color = ink
        val shown = android.text.TextUtils.ellipsize(tile.title, tp,
            (rr.right - tx - dp(5f)).coerceAtLeast(0f), android.text.TextUtils.TruncateAt.END)
        drawText(c, shown, tx, rr.centerY(), tp)
    }

    private fun drawLink(c: Canvas, tile: Tile, rr: RectF, glyph: String?, alpha: Float) {
        val t = theme
        val pv = pressOf(tile.id)
        if (pv > 0.01f) { bg.color = Colors.fade(t.soft, alpha * pv); c.drawRoundRect(rr, rr.height() / 2, rr.height() / 2, bg) }
        val ink = Colors.fade(t.inkSoft, alpha)
        var tx = rr.left + dp(10f)
        if (glyph != null) { drawGlyph(c, glyph, rr.left + dp(16f), rr.centerY(), dp(14f), ink); tx = rr.left + dp(26f) }
        tp.textAlign = Paint.Align.LEFT; tp.typeface = Ui.regular; tp.textSize = sp(Ui.SMALL); tp.color = ink
        val shown = android.text.TextUtils.ellipsize(tile.title, tp,
            (rr.right - tx - dp(5f)).coerceAtLeast(0f), android.text.TextUtils.TruncateAt.END)
        drawText(c, shown, tx, rr.centerY(), tp)
    }

    /** An icon by name, or a short text glyph (繁, 日, 壹 …). */
    private fun drawGlyph(c: Canvas, glyph: String, cx: Float, cy: Float, size: Float, color: Int, filled: Boolean = false) {
        if (glyph == Icons.KAY || glyph in Icons.all) {
            ip.color = color
            Icons.draw(c, glyph, cx, cy, size, ip, filled = filled)
        } else {
            tp.textAlign = Paint.Align.CENTER; tp.typeface = Ui.medium; tp.textSize = size * 0.95f; tp.color = color
            drawText(c, glyph, cx, cy, tp)
            tp.typeface = Ui.regular
        }
    }

    // ---- touch: a tap on a chip ----
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = hits.at(e.x, e.y)
                if (pressed != null) { onPress?.invoke(); press.set(0f); press.animateTo(1f, dur(Motion.PRESS)) }
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                val id = hits.at(e.x, e.y)
                if (id != null && id == pressed) onTile?.invoke(id)
                press.animateTo(0f, dur(Motion.RELEASE))
                val released = pressed
                postDelayed({ if (pressed == released && press.target == 0f) pressed = null; invalidate() }, dur(Motion.RELEASE))
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { pressed = null; invalidate() }
        }
        return true
    }

    companion object {
        /**
         * Tile id → an icon name, or a short text glyph. A glyph shows what the switch does rather
         * than its name again: 體 (体 as 繁体 writes it) before 繁体, ā before 拼音模式.
         */
        val GLYPHS = mapOf(
            "trad" to "體", "emoji" to "emoji", "predict" to "ai", "correct" to "check", "pinyin" to "ā", "stress" to "á",
            "theme" to "moon", "vibrate" to "vibrate", "sound" to "speaker",
            "ai" to "ai", "mic" to "mic", "translate" to "translate", "cursor" to "cursor", "clipboard" to "clipboard",
            "symbols" to "§", "math" to "π", "undo" to "undo", "emoji_panel" to "emoji",
            "picker" to "abc", "settings" to "settings", "toolbar" to "grid",
            "incognito" to "隐", "date" to "日", "time" to "时", "week" to "周", "lunar" to "农", "calc" to "壹",
        )
    }
}
