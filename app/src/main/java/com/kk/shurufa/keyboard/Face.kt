package com.kk.shurufa.keyboard

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader

/**
 * What a solid key is made of, the same wherever one is drawn (letters, symbols, the tiles of the
 * 快捷面板): light from above, so its face is a touch brighter at the top than at the bottom, a few
 * percent, felt more than seen, with a hairline of light along its top edge at night. It stands on
 * a shadow in two parts: a close, firm one where it touches the board and a faint one falling
 * further, which is how a real edge looks and what a single band never quite does. 纸墨 is matte
 * paper instead: no sheen, one thin shadow, and the edge of a sheet.
 */
internal class Face(private val density: Float) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shader: LinearGradient? = null
    private var shaderFor = 0
    private val matrix = Matrix()

    /** How far below a key its shadow reaches. */
    fun reach(paper: Boolean) = density * if (paper) 0.6f else 2.6f

    fun clear() { shader = null; lit = null }

    /** The shadow of [r], at [strength] (0 while the key is pressed down onto the board). */
    fun shadow(c: Canvas, r: RectF, radius: Float, t: KbTheme, paper: Boolean, strength: Float) {
        if (strength <= 0.01f) return
        if (!paper) {
            val far = 2.4f * density * strength
            paint.color = Colors.fade(t.shadow, 0.36f * strength)
            c.drawRoundRect(r.left - 0.4f * density, r.top + far, r.right + 0.4f * density, r.bottom + far, radius, radius, paint)
        }
        val near = density * strength * if (paper) 0.6f else 1f
        paint.color = Colors.fade(t.shadow, strength)
        c.drawRoundRect(r.left, r.top + near, r.right, r.bottom + near, radius, radius, paint)
    }

    /** The face of [r] at rest, its light running over [top]..[top]+[height] (the key's own box). */
    fun fill(c: Canvas, r: RectF, radius: Float, t: KbTheme, paper: Boolean, top: Float = r.top, height: Float = r.height(), alpha: Float = 1f) {
        val sh = shader(t, height, paper)
        matrix.setTranslate(0f, top); sh.setLocalMatrix(matrix)
        paint.color = Color.BLACK
        paint.alpha = (255 * alpha).toInt().coerceIn(0, 255)
        paint.shader = sh
        c.drawRoundRect(r, radius, radius, paint)
        paint.shader = null
        if (t.dark && !paper) {
            paint.color = Colors.alpha(Color.WHITE, (0x12 * alpha).toInt())
            c.drawRoundRect(r.left + radius * 0.6f, r.top, r.right - radius * 0.6f, r.top + density, density / 2, density / 2, paint)
        }
        if (paper) edge(c, r, radius, t, alpha)
    }

    private var lit: LinearGradient? = null
    private var litFor = 0

    /** The one key filled with the accent (回车): the same light falls on it. On paper it is a seal's flat red. */
    fun accent(c: Canvas, r: RectF, radius: Float, t: KbTheme, paper: Boolean, color: Int, top: Float, height: Float) {
        if (paper) { paint.color = color; c.drawRoundRect(r, radius, radius, paint); return }
        val key = color * 31 + height.toInt()
        val sh = lit?.takeIf { litFor == key } ?: LinearGradient(0f, 0f, 0f, height, Colors.blend(color, Color.WHITE, if (t.dark) 0.08f else 0.09f), color, Shader.TileMode.CLAMP)
            .also { lit = it; litFor = key }
        matrix.setTranslate(0f, top); sh.setLocalMatrix(matrix)
        paint.color = Color.BLACK
        paint.shader = sh
        c.drawRoundRect(r, radius, radius, paint)
        paint.shader = null
    }

    /** The same material in a shape that is no key: 小K's bubble. */
    fun sheet(c: Canvas, shape: Path, t: KbTheme, paper: Boolean, alpha: Float, shadow: Boolean) {
        if (alpha <= 0.01f) return
        fun under(by: Float, color: Int) { c.save(); c.translate(0f, by); paint.color = color; c.drawPath(shape, paint); c.restore() }
        if (shadow) {
            if (!paper) under(2.4f * density, Colors.fade(t.shadow, 0.36f * alpha))
            under(density * if (paper) 0.6f else 1f, Colors.fade(t.shadow, alpha))
        }
        paint.color = Colors.fade(t.surface, alpha)
        c.drawPath(shape, paint)
        if (paper) {
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 0.75f * density
            paint.color = Colors.fade(if (t.dark) 0x0AECE5D8 else 0x165B4A36, alpha)
            c.drawPath(shape, paint)
            paint.style = Paint.Style.FILL
        }
    }

    /** The edge of a sheet of paper: a hairline, warm, instead of a plastic shine. */
    fun edge(c: Canvas, r: RectF, radius: Float, t: KbTheme, alpha: Float = 1f) {
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 0.75f * density
        paint.color = Colors.fade(if (t.dark) 0x0AECE5D8 else 0x165B4A36, alpha)
        c.drawRoundRect(r, radius, radius, paint)
        paint.style = Paint.Style.FILL
    }

    /** One gradient serves every key of a height; it is moved to each. */
    private fun shader(t: KbTheme, h: Float, paper: Boolean): Shader {
        val key = ((t.surface * 31 + t.background) * 31 + h.toInt()) * 2 + if (paper) 1 else 0
        shader?.let { if (shaderFor == key) return it }
        val top = if (t.dark) Colors.blend(t.surface, Color.WHITE, if (paper) 0.04f else 0.06f) else t.surface
        val bottom = when {
            t.dark -> t.surface
            else -> Colors.blend(t.surface, t.background, if (paper) 0.04f else 0.2f)
        }
        return LinearGradient(0f, 0f, 0f, h, top, bottom, Shader.TileMode.CLAMP).also { shader = it; shaderFor = key }
    }
}
