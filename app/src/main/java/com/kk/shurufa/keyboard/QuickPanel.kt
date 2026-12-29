package com.kk.shurufa.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import com.kk.shurufa.Prefs
import kotlin.math.roundToInt

/**
 * 快捷面板: everything on one page, in the order it is reached for. Switches first, as tiles of a
 * key's own face that take the accent's tint when on (the tile is the state): a line icon over a
 * name, all of one size, whatever the name's length. Then rows of things to insert or open, each
 * row named at its start, and links to the settings last. Every row runs from margin to margin.
 * The keyboard scrolls this page when the content needs more height than the space available.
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
    /** The tile last tapped: its icon gives a little jump. */
    private var tapped: String? = null
    private val tapT = Tween(1f)

    private val appear = Tween(1f)
    private val r = RectF()

    fun animateIn() {
        if (Motion.on(prefs)) { appear.set(0f); appear.animateTo(1f, dur(Motion.PANEL), Motion.ENTER) }
        invalidate()
    }

    private class Placement(val tile: Tile, val bounds: RectF, val kind: Kind, val glyph: String?)
    private class Heading(val title: String, val y: Float)
    private class Page(val placements: List<Placement>, val headings: List<Heading>, val nameSize: Float, val height: Float)
    private var page = Page(emptyList(), emptyList(), 0f, 0f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        page = layoutPage(width.toFloat())
        setMeasuredDimension(width, resolveSize(page.height.roundToInt(), heightMeasureSpec))
    }

    private fun layoutPage(width: Float): Page {
        val placements = ArrayList<Placement>()
        val headings = ArrayList<Heading>()
        val pad = dp(Ui.EDGE)
        val gap = dp(7f)
        val right = width - pad
        var y = dp(7f)
        var nameSize = sp(Ui.SMALL)
        for (section in sections) {
            if (section.tiles.isEmpty()) continue
            if (section.kind == Kind.SWITCHES) {
                // full rows where the count allows: 5 in one, 6 as three and three
                val n = section.tiles.size
                val cols = when (n) { 5 -> 5; 6 -> 3; else -> 4 }
                val h = dp(TILE_H)
                val w = ((width - 2 * pad - (cols - 1) * gap) / cols).coerceAtLeast(1f)
                section.tiles.forEachIndexed { i, tile ->
                    val x = pad + i % cols * (w + gap)
                    val top = y + i / cols * (h + gap)
                    placements += Placement(tile, RectF(x, top, x + w, top + h), section.kind, null)
                }
                // the longest name sets the size for all of them, in the weight it has when on
                tp.typeface = Ui.medium; tp.textSize = nameSize
                val longest = section.tiles.maxOf { tp.measureText(nameOf(it)) }
                if (longest > w - dp(8f)) nameSize *= (w - dp(8f)) / longest
                y += ((n + cols - 1) / cols) * (h + gap) + dp(3f)
                continue
            }

            val footer = section.kind == Kind.FOOTER
            val rowH = dp(if (footer) 34f else 36f)
            val between = dp(if (footer) 2f else 6f)
            if (section.label.isNotEmpty()) headings += Heading(section.label, y + rowH / 2)
            val left = pad + if (section.label.isNotEmpty()) dp(38f) else 0f
            tp.typeface = Ui.regular
            tp.textSize = sp(if (footer) Ui.SMALL else Ui.LABEL)
            val widths = section.tiles.map { tile ->
                val icon = glyphOf(tile.id)?.takeIf { it == Icons.KAY || it in Icons.all }
                val extra = if (icon != null) dp(if (footer) 36f else 42f) else dp(26f)
                (tp.measureText(tile.title) + extra).coerceAtMost((right - left).coerceAtLeast(1f))
            }
            // a row that fits is spread to the margins: chips grow a little, links stand apart
            val free = right - left - widths.sum() - between * (widths.size - 1)
            val grow = if (free > 0f && !footer) minOf(free / widths.size, dp(24f)) else 0f
            val apart = if (free > 0f && footer && widths.size > 1) free / (widths.size - 1) else 0f
            var x = left
            section.tiles.forEachIndexed { i, tile ->
                val icon = glyphOf(tile.id)?.takeIf { it == Icons.KAY || it in Icons.all }
                val w = widths[i] + grow
                if (x != left && x + w > right + 1f) {
                    x = left
                    y += rowH + dp(4f)
                }
                placements += Placement(tile, RectF(x, y, x + w, y + rowH), section.kind, icon)
                x += w + between + apart
            }
            y += rowH + gap
        }
        return Page(placements, headings, nameSize, y)
    }

    private fun nameOf(t: Tile) = if (t.sub.isNotEmpty()) "${t.title} ${t.sub}" else t.title

    override fun onDraw(c: Canvas) {
        val t = theme
        c.drawColor(t.background)
        hits.clear()
        val a = appear.value
        val again = appear.running
        var brief = press.running || tapT.running
        val bottomSpace = (height - page.height).coerceAtLeast(0f)
        tp.textAlign = Paint.Align.LEFT
        tp.typeface = Ui.regular
        tp.textSize = sp(Ui.SMALL)
        tp.color = Colors.fade(t.hint, a)
        page.headings.forEach { drawText(c, it.title, dp(Ui.EDGE + 2f), it.y, tp) }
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
                    if (fill?.running == true) brief = true
                    drawSwitch(c, tile, r, fill?.value ?: 0f, alpha)
                }
                Kind.ROW -> drawChip(c, tile, r, p.glyph, alpha)
                Kind.FOOTER -> drawLink(c, tile, r, p.glyph, alpha)
            }
            hits.add(tile.id, p.bounds.left, p.bounds.top + shift, p.bounds.right, p.bounds.bottom + shift)
        }
        if (again) postInvalidateOnAnimation() else if (brief) postShortFrame()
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
        val rad = Ui.radiusLarge(dp(prefs.keyRadiusDp), dp(1f)).coerceAtMost(rr.height() / 2)
        val paper = prefs.style == "paper"
        rr.inset(pv * dp(1f), pv * dp(1f))
        // on is a state, so it takes the accent's tint, as a selected tab or tool does; the solid
        // accent is kept for the one thing a tap does (回车), and four of them here would shout
        val off = (1f - on) * alpha
        if (off > 0.01f) {
            if (prefs.keyBorders) face.shadow(c, rr, rad, t, paper, off * (1f - pv))
            face.fill(c, rr, rad, t, paper, alpha = off)
            if (pv > 0.01f) { bg.color = Colors.fade(t.surfacePressed, off * pv); c.drawRoundRect(rr, rad, rad, bg) }
        }
        if (on > 0.01f) {
            bg.color = Colors.fade(Colors.blend(t.accentSoft, t.accent, 0.2f * pv), on * alpha)
            c.drawRoundRect(rr, rad, rad, bg)
        }
        val t0 = if (tile.id == tapped) tapT.value else 1f
        glyphOf(tile.id)?.let { drawGlyph(c, it, rr.centerX(), rr.top + dp(20f), dp(21f), Colors.fade(Colors.blend(t.inkSoft, t.accent, on), alpha), t0) }
        tp.textAlign = Paint.Align.CENTER; tp.typeface = if (on > 0.5f) Ui.medium else Ui.regular; tp.textSize = page.nameSize
        tp.color = Colors.fade(Colors.blend(t.ink, t.accent, on), alpha)
        drawText(c, nameOf(tile), rr.centerX(), rr.bottom - dp(14f), tp)
        tp.typeface = Ui.regular
    }

    private fun drawChip(c: Canvas, tile: Tile, rr: RectF, glyph: String?, alpha: Float) {
        val t = theme
        val pv = pressOf(tile.id)
        bg.color = Colors.fade(Colors.blend(t.soft, t.softPressed, pv), alpha)
        c.drawRoundRect(rr, rr.height() / 2, rr.height() / 2, bg)
        tp.textAlign = Paint.Align.LEFT; tp.typeface = Ui.regular; tp.textSize = sp(Ui.LABEL); tp.color = Colors.fade(t.ink, alpha)
        val lead = if (glyph != null) dp(20f) else 0f
        val shown = android.text.TextUtils.ellipsize(tile.title, tp,
            (rr.width() - lead - dp(16f)).coerceAtLeast(0f), android.text.TextUtils.TruncateAt.END)
        val x = rr.centerX() - (lead + tp.measureText(shown, 0, shown.length)) / 2
        val ink = tp.color
        if (glyph != null) drawGlyph(c, glyph, x + dp(7.5f), rr.centerY(), dp(15f), Colors.fade(t.inkSoft, alpha))
        tp.textAlign = Paint.Align.LEFT; tp.textSize = sp(Ui.LABEL); tp.color = ink
        drawText(c, shown, x + lead, rr.centerY(), tp)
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
    private fun drawGlyph(c: Canvas, glyph: String, cx: Float, cy: Float, size: Float, color: Int, t: Float = 1f) {
        if (glyph == Icons.KAY || glyph in Icons.all) {
            ip.color = color
            Icons.draw(c, glyph, cx, cy, size, ip, t = t)
        } else {
            // a 汉字 fills its box where an icon leaves a margin in it, a small letter fills half of it
            tp.textAlign = Paint.Align.CENTER; tp.typeface = Ui.regular; tp.color = color
            tp.textSize = size * if (glyph[0].code < 0x2E80) 1.06f else 0.86f
            val pop = 1f + 0.16f * kotlin.math.sin(Math.PI.toFloat() * t.coerceIn(0f, 1f))
            c.save(); c.scale(pop, pop, cx, cy)
            drawText(c, glyph, cx, cy, tp)
            c.restore()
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
                if (id != null && id == pressed) {
                    if (Motion.on(prefs)) { tapped = id; tapT.set(0f); tapT.animateTo(1f, dur(420), Motion.LINEAR) }
                    onTile?.invoke(id)
                }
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
        private const val TILE_H = 54f

        /**
         * Tile id → an icon name, or a short text glyph. A glyph shows what the switch does rather
         * than its name again: 國 (国 as 繁体 writes it, and square like an icon) over 繁体, ā over 拼音模式.
         */
        val GLYPHS = mapOf(
            "trad" to "國", "emoji" to "emoji", "predict" to "predict", "correct" to "correct", "pinyin" to "ā", "stress" to "á",
            "theme" to "moon", "vibrate" to "vibrate", "sound" to "speaker",
            "ai" to "ai", "mic" to "mic", "translate" to "translate", "cursor" to "cursor", "clipboard" to "clipboard",
            "symbols" to "§", "math" to "π", "undo" to "undo", "emoji_panel" to "emoji",
            "picker" to "abc", "settings" to "settings", "toolbar" to "grid",
            "incognito" to "incognito",
        )
    }
}
