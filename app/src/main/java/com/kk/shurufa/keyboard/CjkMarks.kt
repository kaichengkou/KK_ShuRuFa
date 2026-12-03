package com.kk.shurufa.keyboard

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect

/**
 * 破折号 —— and 省略号 …… as Chinese type sets them. The keyboard's Latin font has both marks, so
 * the Chinese font never gets to draw them: two em dashes with a gap between (— —) where there
 * should be one unbroken stroke, and two ellipses on the baseline (......) where six dots should
 * sit at the middle of the character. Standing alone (on a key, in a cell, as an option) they
 * are drawn here instead: in the paint's color and weight, exactly as wide as the text would be.
 */
object CjkMarks {
    private const val DASH = "——"
    private const val DOTS = "……"
    private val bounds = Rect()

    /** Draws [s] if it is one of the two marks, centered on [cy] like [KbView.drawText]; false otherwise. */
    fun draw(c: Canvas, s: CharSequence, x: Float, cy: Float, p: Paint): Boolean {
        val dash = DASH.contentEquals(s)
        if (!dash && !DOTS.contentEquals(s)) return false
        val w = p.measureText(s, 0, s.length)
        val left = when (p.textAlign) { Paint.Align.CENTER -> x - w / 2; Paint.Align.RIGHT -> x - w; else -> x }
        if (dash) dash(c, left, left + w, cy, p) else dots(c, left, left + w, cy, p)
        return true
    }

    /** One unbroken stroke from [l] to [r] through [cy], as thick as the font's own dash. */
    fun dash(c: Canvas, l: Float, r: Float, cy: Float, p: Paint) {
        p.getTextBounds("—", 0, 1, bounds)
        val half = maxOf(bounds.height(), 1) / 2f
        val inset = p.textSize * 0.04f
        c.drawRect(l + inset, cy - half, r - inset, cy + half, p)
    }

    /** Six dots across [l]…[r], at the middle of the character: three to each em. */
    private fun dots(c: Canvas, l: Float, r: Float, cy: Float, p: Paint) {
        p.getTextBounds(".", 0, 1, bounds)
        val radius = maxOf(bounds.width(), 1) * 0.45f
        val step = (r - l) / 6
        for (k in 0 until 6) c.drawCircle(l + step * (k + 0.5f), cy, radius, p)
    }
}
