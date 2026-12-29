package com.kk.shurufa.keyboard

import android.graphics.Canvas
import android.graphics.Paint
import java.time.LocalDate

private typealias P = Shark.Pose
private typealias F = Shark.Face

/**
 * 小K, the little shark: a pixel sprite whose faces are kaomoji — (・ω・) (^ω^) (>ω<) (ﾟдﾟ)!
 * (╥ω╥) (☆ω☆) (￣▽￣) (˘ω˘)zZ (/ω＼) — and whose few moves are made of whole pixels. Its own
 * colours (shark blue, white belly) never follow the theme: it is a character, not a control.
 *
 * The sprite is 14 × 13 on a 18 × 17 grid (room above for !, z and what it wears on a
 * festival or a solar term), drawn in whole pixels so it stays crisp at any size.
 */
object Shark {
    enum class Face(val kaomoji: String) {
        CALM("(・ω・)"), BLINK("(－ω－)"), HAPPY("(^ω^)"), PAT("(>ω<)"), SURPRISED("(ﾟдﾟ)!"), SAD("(╥ω╥)"),
        STAR("(☆ω☆)"), SMUG("(￣▽￣)"), SLEEP("(˘ω˘)zZ"), COVER("(/ω＼)"), YAWN("(´ρ`)"), LOOKUP("(・ω・)?"),
        CHOMP("(>▽<)嗷"), BITE("(>ω<)"), DOWN("(・ω・)…"), SING("(ˊoˋ)♪"), COOL("(⌐■_■)"), WINK("(^ω・)")
    }
    enum class Extra { NONE, BANG, HEART, Z }
    /** While it talks its mouth opens and shuts on the face it is making; else the face has its own. */
    enum class Mouth { OWN, OPEN, SHUT }
    /** What it holds or has on for a longer act. */
    enum class Prop { NONE, LAPTOP, NOTES, SHADES, FISH, DUMBBELL }

    /** One frame: a face and how the body is held. */
    data class Pose(
        val face: Face = Face.CALM, val dy: Int = 0, val squash: Boolean = false, val wave: Boolean = false,
        val blush: Boolean = false, val extra: Extra = Extra.NONE, val phase: Int = 0, val flick: Boolean = false,
        /** Where the eyes look (−1 left, 1 right), how far it has moved (whole pixels), facing the other way. */
        val look: Int = 0, val dx: Int = 0, val flip: Boolean = false,
        val prop: Prop = Prop.NONE, val waveLeft: Boolean = false, val mouth: Mouth = Mouth.OWN,
    )

    private const val BODY = 0xFF7096BA.toInt()
    private const val DARK = 0xFF54769C.toInt()
    private const val BELLY = 0xFFFAF9F4.toInt()
    private const val EYE = 0xFF1E232B.toInt()
    private const val SHINE = 0xFFFFFFFF.toInt()
    private const val BLUSH = 0xFFF6A0B0.toInt()
    private const val TEAR = 0xFF78BEF0.toInt()
    private const val STAR = 0xFFFFE27A.toInt()
    private const val RED = 0xFFE6505A.toInt()
    private const val ZZZ = 0xFFAAB4C4.toInt()

    private val SPRITE = arrayOf(
        "......h.......",
        ".....hh.......",
        "...HHHHHHHH...",
        "..HHHHHHHHHH..",
        ".HHHHHHHHHHHH.",
        ".HHHHHHHHHHHH.",
        "HHHHHHHHHHHHHH",
        "hHHWWWWWWWWHHh",
        "hhWWWWWWWWWWhh",
        ".HWWWWWWWWWWH.",
        ".HHWWWWWWWWHH.",
        "..HHHHHHHHHHhh",
        "............h.",
    )
    private const val OX = 2
    private const val OY = 4
    const val GRID_W = 18
    const val GRID_H = 17

    private val paint = Paint()
    private var cell = 1f
    private var left = 0f
    private var top = 0f
    private lateinit var canvas: Canvas
    private var alpha = 255

    private var shiftX = 0
    private var mirror = false

    private fun px(x0: Int, y: Int, color: Int) {
        val x = (if (mirror) 2 * OX + 13 - x0 else x0) + shiftX
        paint.color = color; paint.alpha = (Color8.alpha(color) * alpha / 255)
        canvas.drawRect(left + x * cell, top + y * cell, left + (x + 1) * cell, top + (y + 1) * cell, paint)
    }

    /** The size of one pixel of 小K when drawn [size] tall. */
    fun cellFor(size: Float) = maxOf(1f, kotlin.math.floor(size / 13f))

    /**
     * 小K as a toolbar icon: the same 14 × 13 pixels in the one color of the icons around it, the
     * belly left open and the eyes cut out of the head, so the door to 小K is 小K and not a drawing
     * of some other fish. As wide as the other icons' ink, its edges on device pixels so it stays
     * as crisp as the sprite; [t] (0 → 1 after a tap) is a hop of one pixel and a blink, moves
     * made of whole pixels like its others.
     */
    fun icon(c: Canvas, cx: Float, cy: Float, size: Float, paint: Paint, t: Float = 1f) {
        val cell = size * 0.8f / 14f
        val moving = t >= 0f && t < 1f
        val hop = if (moving && t in 0.06f..0.4f) 1 else 0
        val blink = moving && t in 0.5f..0.74f
        val left = cx - cell * 7f
        val top = cy - cell * (6.5f + hop)
        fun ex(x: Int) = kotlin.math.round(left + x * cell)
        fun ey(y: Int) = kotlin.math.round(top + y * cell)
        val style = paint.style
        paint.style = Paint.Style.FILL
        for (y in SPRITE.indices) {
            val line = SPRITE[y]
            var run = -1
            for (x in 0..line.length) {
                val ink = x < line.length && (line[x] == 'H' || line[x] == 'h') && !iconEye(x, y, blink) || iconMouth(x, y)
                if (ink && run < 0) run = x
                if (!ink && run >= 0) {
                    c.drawRect(ex(run), ey(y), ex(x), ey(y + 1), paint)
                    run = -1
                }
            }
        }
        paint.style = style
    }

    /** The eyes, cut out of the head: (・ω・) open, a line shut. */
    private fun iconEye(x: Int, y: Int, shut: Boolean) =
        if (shut) y == 5 && (x in 3..5 || x in 8..10) else (y == 4 || y == 5) && (x == 4 || x == 9)

    /** The ω of the mouth, on the open belly. */
    private fun iconMouth(x: Int, y: Int) = (y == 8 && (x == 5 || x == 8)) || (y == 9 && (x == 6 || x == 7))

    /**
     * Draws [pose] centred at ([cx], [cy]) at most [size] tall (in whole pixels, so it stays crisp),
     * [alpha] for fading with what it sits on; [wear] is what it has on today.
     */
    fun draw(c: Canvas, cx: Float, cy: Float, size: Float, pose: Pose, alpha: Int = 255, wear: Wear? = wearToday()) {
        canvas = c; this.alpha = alpha
        // [size] is the body's height (13 rows); what goes above may reach past it
        cell = maxOf(1f, kotlin.math.floor(size / 13f))
        left = kotlin.math.round(cx - cell * GRID_W / 2); top = kotlin.math.round(cy - cell * 10.5f)
        shiftX = pose.dx; mirror = pose.flip
        val dy = pose.dy + if (pose.squash) 1 else 0
        // the body: squashed, one row of the middle is left out
        var row = 0
        for (y in SPRITE.indices) {
            if (pose.squash && y == 6) continue
            val line = SPRITE[y]
            for (x in line.indices) {
                var ch = line[x]
                if (pose.flick && y <= 1) ch = if (y == 0 && x == 6) '.' else if (y == 0 && x == 7) 'h' else ch
                if (pose.face == Face.COVER && (y == 7 || y == 8) && (x == 0 || x == 13)) ch = if (y == 7) 'H' else '.'
                when (ch) {
                    'H' -> px(x + OX, row + OY + dy, BODY)
                    'h' -> px(x + OX, row + OY + dy, DARK)
                    'W' -> px(x + OX, row + OY + dy, BELLY)
                }
            }
            row++
        }
        val sq = if (pose.squash) -1 else 0
        fun at(x: Int, y: Int, color: Int) = px(x + OX, y + OY + dy + (if (y >= 7) sq else 0), color)
        // the face
        for (i in 0..1) {
            val side = if (i == 0) -1 else 1
            val ex = (if (i == 0) 4 else 9) + pose.look
            val ey = 5
            when (pose.face) {
                Face.CALM, Face.COOL -> { at(ex, ey, EYE); at(ex, ey - 1, EYE) }
                Face.WINK -> if (side < 0) {
                    at(ex - 1, ey, EYE); at(ex, ey - 1, EYE); at(ex + 1, ey, EYE)
                } else { at(ex, ey, EYE); at(ex, ey - 1, EYE) }
                Face.DOWN -> { at(ex, ey + 1, EYE); at(ex, ey, EYE) }
                Face.SING -> { at(ex - 1, ey, EYE); at(ex, ey - 1, EYE); at(ex + 1, ey, EYE) }
                Face.LOOKUP -> { at(ex, ey - 1, EYE); at(ex, ey - 2, EYE) }
                Face.BLINK, Face.SLEEP -> { at(ex - 1, ey, EYE); at(ex, ey + (if (pose.face == Face.SLEEP) 1 else 0), EYE); at(ex + 1, ey, EYE) }
                Face.HAPPY -> { at(ex - 1, ey, EYE); at(ex, ey - 1, EYE); at(ex + 1, ey, EYE) }
                Face.PAT, Face.CHOMP, Face.BITE -> { at(ex - side, ey - 1, EYE); at(ex, ey, EYE); at(ex - side, ey + 1, EYE) }
                Face.SURPRISED -> { at(ex, ey, EYE); at(ex + side, ey, EYE); at(ex, ey + 1, EYE); at(ex + side, ey + 1, EYE); at(ex, ey - 1, SHINE); at(ex + side, ey - 1, EYE) }
                Face.SAD -> { at(ex, ey - 1, EYE); at(ex, ey, EYE); at(ex, ey + 1, TEAR); at(ex, ey + 2, TEAR) }
                Face.STAR -> { at(ex, ey, STAR); at(ex - 1, ey, STAR); at(ex + 1, ey, STAR); at(ex, ey - 1, STAR); at(ex, ey + 1, STAR) }
                Face.SMUG -> { at(ex - 1, ey - 1, EYE); at(ex, ey - 1, EYE); at(ex + 1, ey - 1, EYE); at(ex, ey, EYE) }
                Face.YAWN -> { at(ex - 1, ey, EYE); at(ex, ey, EYE); at(ex + 1, ey, EYE) }
                Face.COVER -> {
                    // eyes squeezed shut, both fins up beside the face: 不看不看
                    at(ex - side, ey - 1, EYE); at(ex, ey, EYE); at(ex - side, ey + 1, EYE)
                    val fx = if (side < 0) -1 else 14
                    at(fx, 5, BODY); at(fx + (if (side < 0) -1 else 1), 4, BODY); at(fx, 4, DARK); at(fx + (if (side < 0) -1 else 1), 3, DARK)
                }
            }
            if (pose.blush) at(ex + side, 7, BLUSH)
        }
        // the mouth
        if (pose.mouth != Mouth.OWN) {
            at(5, 8, EYE); at(6, 9, EYE); at(7, 9, EYE); at(8, 8, EYE)
            if (pose.mouth == Mouth.OPEN) { at(6, 8, BLUSH); at(7, 8, BLUSH) }
        } else when (pose.face) {
            Face.SURPRISED -> { at(6, 8, EYE); at(7, 8, EYE); at(6, 9, EYE); at(7, 9, EYE) }
            Face.CHOMP -> { for (x in 5..8) { at(x, 8, EYE); at(x, 10, EYE) }; at(5, 9, EYE); at(8, 9, EYE); at(6, 9, BLUSH); at(7, 9, BLUSH) }
            Face.BITE -> { at(5, 8, EYE); at(6, 9, EYE); at(7, 8, EYE); at(8, 9, EYE) }
            Face.SING -> if (pose.phase % 2 == 0) { at(6, 8, EYE); at(7, 8, EYE); at(6, 9, BLUSH); at(7, 9, BLUSH); at(6, 10, EYE); at(7, 10, EYE) } else { at(6, 9, EYE); at(7, 9, EYE) }
            Face.DOWN -> { at(6, 9, EYE); at(7, 9, EYE) }
            Face.YAWN -> { for (x in 5..8) at(x, 8, EYE); at(5, 9, EYE); at(6, 9, BLUSH); at(7, 9, BLUSH); at(8, 9, EYE); for (x in 6..7) at(x, 10, EYE) }
            Face.SAD -> { at(5, 9, EYE); at(6, 8, EYE); at(7, 8, EYE); at(8, 9, EYE) }
            Face.COVER -> { at(5, 9, EYE); at(6, 8, EYE); at(7, 9, EYE); at(8, 8, EYE) }
            Face.SLEEP, Face.BLINK -> { at(6, 8, EYE); at(7, 8, EYE) }
            Face.SMUG -> { at(6, 8, EYE); at(7, 8, EYE); at(8, 7, EYE) }
            Face.HAPPY, Face.PAT, Face.STAR, Face.WINK -> { at(5, 8, EYE); at(6, 9, EYE); at(7, 9, EYE); at(8, 8, EYE); at(6, 8, BLUSH); at(7, 8, BLUSH) }
            else -> { at(5, 8, EYE); at(6, 9, EYE); at(7, 9, EYE); at(8, 8, EYE) }
        }
        // a fin raised to wave, on the right (and the left, for 做操)
        if (pose.wave) { px(14 + OX, 3 + OY + dy, BODY); px(15 + OX, 2 + OY + dy, BODY); px(15 + OX, 3 + OY + dy, DARK) }
        if (pose.waveLeft) { px(-1 + OX, 3 + OY + dy, BODY); px(-2 + OX, 2 + OY + dy, BODY); px(-2 + OX, 3 + OY + dy, DARK) }
        drawProp(pose, dy, ::at)
        // what goes above
        when (pose.extra) {
            Extra.BANG -> { px(16, 0 + dy, RED); px(16, 1 + dy, RED); px(16, 3 + dy, RED) }
            Extra.HEART -> for ((x, y) in HEART) px(x, y, RED)
            Extra.Z -> {
                val rise = pose.phase % 3
                for ((x, y) in ZED) px(x, y + 2 - rise, ZZZ)
            }
            Extra.NONE -> {}
        }
        // worn on the head, beside the fin
        if (wear != null && pose.extra != Extra.Z) for ((x, y, color) in wear.pixels) px(x + 2, y + 1 + dy, color)
    }

    /**
     * Draws 小K as it is now ([SharkLife]) and returns how many milliseconds until it changes
     * (0: keep animating). [still]: no floating, -1 if asleep until the next key.
     */
    fun drawLive(c: Canvas, cx: Float, cy: Float, size: Float, alpha: Int = 255, still: Boolean = false): Long {
        val (pose, wait) = SharkLife.frame(Motion.now(), java.time.LocalTime.now().hour, still)
        drawCrisp(c, cx, cy, size, pose, alpha)
        if (still && wait == SharkLife.REST) return -1L
        return if (wait <= 20) 0L else wait
    }

    private const val SP = 28
    private val sprite by lazy { android.graphics.Bitmap.createBitmap(SP, SP, android.graphics.Bitmap.Config.ARGB_8888) }
    private val spriteCanvas by lazy { Canvas(sprite) }
    private val blit = Paint().apply { isFilterBitmap = false; isAntiAlias = false; isDither = false }
    private val dst = android.graphics.RectF()
    private var spritePose: Pose? = null
    private var spriteWear: Wear? = null

    /**
     * [draw], as one picture: 小K is drawn at one pixel per cell and the picture scaled up without
     * smoothing. No seam shows between cells, however it is moved, turned or faded, and it moves
     * by fractions of a pixel, smoothly.
     */
    fun drawCrisp(c: Canvas, cx: Float, cy: Float, size: Float, pose: Pose, alpha: Int = 255, wear: Wear? = wearToday()) {
        // the picture is made again only when the pose changes (most frames move it, not change it)
        if (pose != spritePose || wear !== spriteWear) {
            sprite.eraseColor(0)
            draw(spriteCanvas, SP / 2f, SP / 2f + 0.5f, 13f, pose, 255, wear)
            spritePose = pose; spriteWear = wear
        }
        val cellPx = cellFor(size)
        dst.set(cx - SP / 2f * cellPx, cy - (SP / 2f + 0.5f) * cellPx, cx + SP / 2f * cellPx, cy + (SP / 2f - 0.5f) * cellPx)
        blit.alpha = alpha
        c.drawBitmap(sprite, null, dst, blit)
    }

    private const val GREY = 0xFF9AA3AF.toInt()
    private const val GREY_D = 0xFF6B7380.toInt()
    private const val SCREEN = 0xFFBFE3F5.toInt()
    private const val ORANGE = 0xFFF4A340.toInt()
    private const val NOTE = 0xFF6C7BD8.toInt()

    /** The props of the longer acts, drawn in front of it. */
    private fun drawProp(pose: Pose, dy: Int, at: (Int, Int, Int) -> Unit) {
        val ph = pose.phase
        when (pose.prop) {
            Prop.LAPTOP -> {
                // a little laptop, its lid towards us, a light on the lid; the fins tap the keys in turn
                for (x in 3..10) for (y in 8..10) at(x, y, GREY)
                at(6, 9, if (ph % 4 < 2) SCREEN else 0xFFFFFFFF.toInt()); at(7, 9, if (ph % 4 < 2) SCREEN else 0xFFFFFFFF.toInt())
                for (x in 2..11) at(x, 11, GREY_D)
                at(if (ph % 2 == 0) 1 else 2, 10, BODY); at(if (ph % 2 == 0) 12 else 11, 10, if (ph % 2 == 0) BODY else DARK)
            }
            Prop.NOTES -> {
                // notes float up to the right, one after another
                for ((i, base) in intArrayOf(0, 2).withIndex()) {
                    val y = 3 - ((ph + base) % 4) + if (i == 1) 1 else 0
                    val x = 14 + i * 2
                    px(x + OX, y + OY + dy, NOTE); px(x + OX, y + 1 + OY + dy, NOTE); px(x - 1 + OX, y + 2 + OY + dy, NOTE); px(x + OX, y + 2 + OY + dy, NOTE); px(x + 1 + OX, y + OY + dy, NOTE)
                }
            }
            Prop.SHADES -> {
                for (x in 2..6) at(x, 4, EYE); for (x in 7..11) at(x, 4, EYE)
                for (x in 3..5) at(x, 5, EYE); for (x in 8..10) at(x, 5, EYE)
                at(3, 4, SHINE); at(8, 4, SHINE)
            }
            Prop.FISH -> {
                // a little dried fish, going in bite by bite
                val left = 1 + ph
                for (x in left..(left + 2)) if (x < 6) at(x, 8, ORANGE)
                if (left - 1 < 6) { at(left - 1, 7, ORANGE); at(left - 1, 9, ORANGE) }
            }
            Prop.DUMBBELL -> {
                val up = ph % 2 == 0
                val y = if (up) 2 else 4
                for (x in -2..15) if (x !in 0..13 || y < 2) px(x + OX, y + OY + dy, GREY_D)
                for (dyy in -1..1) { px(-3 + OX, y + dyy + OY + dy, GREY); px(16 + OX, y + dyy + OY + dy, GREY) }
            }
            Prop.NONE -> {}
        }
    }

    private val HEART = listOf(14 to 0, 16 to 0, 13 to 1, 14 to 1, 15 to 1, 16 to 1, 17 to 1, 14 to 2, 15 to 2, 16 to 2, 15 to 3)
    private val ZED = listOf(14 to 0, 15 to 0, 16 to 0, 16 to 1, 15 to 2, 14 to 3, 15 to 3, 16 to 3)

    // ---- what it wears: a little something on the days that have a name ----

    class Wear(val name: String, val pixels: List<Triple<Int, Int, Int>>)

    private fun item(name: String, color: Int, vararg cells: Pair<Int, Int>) = Wear(name, cells.map { Triple(it.first, it.second, color) })

    private val SNOW = item("雪花", 0xFFFFFFFF.toInt(), 10 to 3, 9 to 4, 10 to 4, 11 to 4, 10 to 5)
    private val FLOWER = Wear("小花", listOf(Triple(9, 3, 0xFFF6A0B0.toInt()), Triple(11, 3, 0xFFF6A0B0.toInt()), Triple(10, 4, 0xFFFFD54F.toInt()),
        Triple(9, 5, 0xFFF6A0B0.toInt()), Triple(11, 5, 0xFFF6A0B0.toInt())))
    private val LEAF = Wear("落叶", listOf(Triple(10, 3, 0xFFE0903A.toInt()), Triple(9, 4, 0xFFE0903A.toInt()), Triple(10, 4, 0xFFC8702A.toInt()), Triple(11, 4, 0xFFE0903A.toInt())))
    private val LANTERN = Wear("灯笼", listOf(Triple(11, 2, 0xFFFFD54F.toInt()), Triple(10, 3, RED), Triple(11, 3, RED), Triple(12, 3, RED), Triple(10, 4, RED), Triple(11, 4, RED), Triple(12, 4, RED), Triple(11, 5, 0xFFFFD54F.toInt())))
    private val MOON = item("月亮", 0xFFFFE27A.toInt(), 11 to 1, 10 to 2, 10 to 3, 11 to 4)
    private val SUN = item("小太阳", 0xFFFFD54F.toInt(), 10 to 3, 11 to 3, 10 to 4, 11 to 4, 9 to 2, 12 to 2, 9 to 5, 12 to 5)

    private var wearDay: LocalDate? = null
    private var wearCached: Wear? = null

    /** Today's: for festivals and the solar terms of each season; nothing on ordinary days. */
    fun wearToday(today: LocalDate = LocalDate.now()): Wear? {
        if (today == wearDay) return wearCached
        wearDay = today
        wearCached = wearFor(today)
        return wearCached
    }

    fun wearFor(d: LocalDate): Wear? {
        when (com.kk.shurufa.ime.KayLines.festival(d)) {
            "春节", "除夕", "元宵" -> return LANTERN
            "中秋" -> return MOON
        }
        return when (com.kk.shurufa.ime.SolarTerms.on(d)) {
            "小雪", "大雪", "冬至", "小寒", "大寒", "立冬" -> SNOW
            "立春", "雨水", "惊蛰", "春分", "清明", "谷雨" -> FLOWER
            "立夏", "小满", "芒种", "夏至", "小暑", "大暑" -> SUN
            "立秋", "处暑", "白露", "秋分", "寒露", "霜降" -> LEAF
            else -> null
        }
    }

    private object Color8 { fun alpha(c: Int) = (c ushr 24) and 0xFF }
}

/**
 * 小K's life as the keyboard feels it, and the moves it makes. Most of the time it floats (a pixel
 * up, a pixel down, slowly), blinks at irregular times and flicks its fin now and then. Things
 * that happen play a few frames, a second at most:
 *
 * - typing fast: (￣▽￣), keeping up; a run of deletes: fins over its eyes (/ω＼), then a peek
 * - held (摸摸头): squished, (>ω<), a heart; the message sent: a jump, (☆ω☆)
 * - the keyboard after a long while: woken with a start (ﾟдﾟ)!; the line of the day: rising up, a wave
 * - thinking (the AI on its way): looking up; nothing typed for a while: (˘ω˘)zZ, and after
 *   five minutes it sinks a pixel lower, asleep; late at night, a yawn now and then
 *
 * And when typing stops for a moment, now and then something of its own: it looks left and right,
 * swims over and nibbles the language's name (which shakes), waves a fin, turns to look the
 * other way, stretches, or says a small odd thing in place of the name. Never while typing.
 *
 * Nothing here is stored. Between frames nothing is redrawn: [frame] says when the next change is.
 */
object SharkLife {
    private val keys = LongArray(24)
    private var keyAt = 0
    private val dels = LongArray(10)
    private var delAt = 0
    @Volatile var lastKey = 0L; private set
    @Volatile var thinking = false
    private var lastCover = 0L
    private val rnd = java.util.Random()

    private var anim: List<Pair<Shark.Pose, Int>> = emptyList()
    private var animAt = 0L
    private var animMs = 0L
    private val rhythm = PatRhythm()
    private var patAt = 0L
    private var pats = 0
    private var blinkAt = 0L
    private var flickAt = 0L
    private var yawnAt = 0L

    /** Its pace, from the settings (小K page). */
    data class Tune(
        /** Seconds between the things it does of its own, about. */
        val actEvery: Int = 8,
        /** Of those, the share (%) that are longer acts. */
        val longShare: Int = 35,
        /** How fast it moves when it plays by itself (%; less is slower). */
        val speed: Int = 70,
        /** Seconds between sayings, about. */
        val sayEvery: Int = 40,
        /** Seconds a saying stays. */
        val saySec: Int = 12,
    )
    @Volatile var tune = Tune()
    /** The phone is in 省电模式 (set when the keyboard opens). */
    @Volatile var saver = false
        set(value) {
            if (value && !field) settle()
            field = value
        }
    /** Even the rhythm of private input must not carry over to another field. */
    @Volatile var privateInput = false
        set(value) {
            if (field != value) settle()
            field = value
        }

    private fun settle() {
        keys.fill(0L); dels.fill(0L)
        keyAt = 0; delAt = 0; lastKey = 0L; lastCover = 0L
        patAt = 0L; pats = 0; rhythm.reset()
        anim = emptyList(); animMs = 0L; long = false; pushFrames = emptySet()
        sayText = null; sayUntil = 0L; lastSay = 0L
        nextAct = 0L; nextSay = 0L
    }

    internal const val REST = 60_000L
    /** How long after the last key it still plays and talks by itself. */
    private const val PLAY_MS = 30_000L
    /** Asleep, the z rises a step this often. */
    private const val Z_MS = 3000L

    /** A longer act (唱歌, 敲电脑 …) plays to its end: typing does not cut it short; only a pat does. */
    private var long = false
    private fun play(now: Long, frames: List<Pair<Shark.Pose, Int>>, longAct: Boolean = false, force: Boolean = false, own: Boolean = false) {
        if (long && playing(now) && !force) return
        // what it does of its own goes at its own pace; reactions stay quick
        val k = if (own) 100f / tune.speed.coerceIn(20, 300) else 1f
        anim = if (k == 1f) frames else frames.map { (p, ms) -> p to (ms * k).toInt() }
        animMs = anim.sumOf { it.second.toLong() }
        animAt = now; long = longAct
    }

    // ---- what it does by itself, when typing pauses ----

    private var nextAct = 0L
    private var nextSay = 0L
    private var lastSay = 0L
    private var sayText: String? = null
    private var sayUntil = 0L
    /** While nibbling: how far (in its pixels) the language's name is pushed, during these frames. */
    private var pushFrames: Set<Int> = emptySet()

    /** The words it says on the space key now, if it is saying something. */
    fun saying(now: Long): String? = sayText?.takeIf { !privateInput && !saver && now < sayUntil && now >= sayUntil - sayMs }
    /** How far the saying is shown: it comes in and goes out over a quarter second. */
    fun sayingShown(now: Long): Float {
        val inF = ((now - (sayUntil - sayMs)) / 300f).coerceIn(0f, 1f)
        val outF = ((sayUntil - now) / 300f).coerceIn(0f, 1f)
        // in four steps: a fade this small needs no more frames than that
        return kotlin.math.ceil(minOf(inF, outF) * 4f) / 4f
    }
    const val FADE_STEP_MS = 75L

    /** How many of its pixels the name beside it is nudged now (a nibble). */
    fun push(now: Long): Int {
        if (pushFrames.isEmpty() || !playing(now)) return 0
        var t = now - animAt
        for ((i, f) in anim.withIndex()) { if (t < f.second) return if (i in pushFrames) 1 else 0; t -= f.second }
        return 0
    }

    /** A word about what it is busy with today ([SharkDays]), set when the keyboard opens. */
    @Volatile var aside = ""
        set(v) { if (v != field) asideSaid = 0; field = v }
    private var asideSaid = 0

    /** Its small odd sayings, dealt like cards: none comes again until all have been said. */
    private val WORDS get() = SharkWords.IDLE
    private val deck = ArrayList<String>()
    private fun nextWords(): String {
        // its own day shows here too, twice at most
        if (aside.isNotEmpty() && asideSaid < 2 && rnd.nextInt(6) == 0) { asideSaid++; return aside }
        if (deck.isEmpty()) {
            deck.addAll(WORDS); deck.shuffle(rnd)
            if (deck.last() == lastWord) java.util.Collections.swap(deck, 0, deck.lastIndex)
        }
        return deck.removeAt(deck.lastIndex).also { lastWord = it }
    }
    private var lastWord = ""

    private fun idleAct(now: Long) {
        pushFrames = emptySet()
        if (rnd.nextInt(100) < tune.longShare) return longAct(now)
        when (val r = rnd.nextInt(100)) {
            in 0..29 -> play(now, listOf(P(look = -1) to 420, P() to 140, P(look = 1) to 420, P() to 140, P(F.BLINK) to 110, P() to 150), own = true)
            in 30..49 -> {
                // swims over to the name and has a nibble; the name shakes a little
                pushFrames = setOf(3, 5, 7)
                play(now, listOf(P(look = 1) to 200, P(look = 1, dx = 1) to 120, P(F.CHOMP, dx = 2) to 110, P(F.BITE, dx = 2) to 110,
                    P(F.CHOMP, dx = 2) to 110, P(F.BITE, dx = 2) to 110, P(F.CHOMP, dx = 2) to 110, P(F.BITE, dx = 2) to 140,
                    P(F.HAPPY, dx = 1, blush = true) to 360, P() to 150), own = true)
                if (canSay(now) && rnd.nextInt(3) == 0) say(now + 900, SharkWords.NIBBLE.random(rnd.asKotlin()), sayMs())
            }
            in 50..64 -> play(now, listOf(P(F.LOOKUP) to 400, P(F.WINK, wave = true) to 650, P() to 150), own = true)
            in 65..79 -> play(now, listOf(P(flip = true) to 650, P(F.BLINK, flip = true) to 110, P(flip = true, look = 1) to 450, P() to 150), own = true)
            in 80..89 -> play(now, listOf(P(squash = true) to 160, P(F.BLINK, dy = -1) to 260, P(F.HAPPY) to 260, P() to 120), own = true)
            else -> play(now, listOf(P(F.HAPPY) to 300, P(F.BLINK) to 120, P(F.HAPPY, blush = true) to 600, P() to 300), own = true)
        }
    }

    private var sayMs = 1L
    private fun canSay(now: Long) = now >= sayUntil && (lastSay == 0L || now >= nextSay)
    private fun say(at: Long, text: String, ms: Long) {
        sayText = text; sayUntil = at + ms; sayMs = ms; lastSay = at
        // A nibble, a song and idle chatter share one clock. Leave a quiet gap even with a long hold.
        nextSay = maxOf(at + spread(tune.sayEvery), sayUntil + 2_500L)
    }
    /** How long a saying stays under the name. */
    private fun sayMs() = tune.saySec.coerceAtLeast(1) * 1000L

    /** The longer acts: a few seconds each, with a word under the name. */
    fun longAct(now: Long, which: Int = rnd.nextInt(5)) {
        if (saver || privateInput || (long && playing(now))) return
        pushFrames = emptySet()
        val name = ACTS[which.coerceIn(0, ACTS.lastIndex)]
        play(now, film(name) + (P() to 200), longAct = true, own = true)
        val words = when (name) { "sing" -> SharkWords.SING; "laptop" -> SharkWords.LAPTOP; "sun" -> SharkWords.SUN; "fish" -> SharkWords.FISH; else -> SharkWords.EXERCISE }
        if (canSay(now)) say(now + 200, words.random(rnd.asKotlin()), maxOf(sayMs(), animMs))
    }

    private val ACTS = listOf("sing", "laptop", "sun", "fish", "gym")

    /** The frames of something it does, on the space key and large on its page. */
    internal fun film(name: String): List<Pair<Shark.Pose, Int>> = buildList {
        when (name) {
            // 唱歌: sways, mouth opening and closing, notes rising
            "sing" -> for (i in 0 until 14) add(P(F.SING, phase = i, look = if (i % 4 < 2) -1 else 1, prop = Shark.Prop.NOTES) to 260)
            // 敲电脑: a laptop out, eyes down, fins tapping
            "laptop" -> {
                add(P(F.CALM, prop = Shark.Prop.LAPTOP, phase = 0) to 400)
                for (i in 0 until 22) add(P(if (i % 9 == 8) F.BLINK else F.DOWN, prop = Shark.Prop.LAPTOP, phase = i) to 150)
                add(P(F.HAPPY, prop = Shark.Prop.LAPTOP) to 500)
            }
            // 晒太阳: shades on, leaning back
            "sun" -> {
                add(P(F.COOL, prop = Shark.Prop.SHADES) to 300)
                for (i in 0 until 6) add(P(F.COOL, dy = 1, prop = Shark.Prop.SHADES, flick = i % 3 == 1) to 600)
                add(P(F.HAPPY) to 300)
            }
            // 小鱼干: bite by bite
            "fish" -> {
                for (i in 0 until 5) { add(P(F.CHOMP, prop = Shark.Prop.FISH, phase = i) to 240); add(P(F.BITE, prop = Shark.Prop.FISH, phase = i) to 240) }
                add(P(F.HAPPY, blush = true) to 700)
            }
            // 做操: fins up left and right, a little lifting
            "gym" -> {
                for (i in 0 until 8) add(P(F.HAPPY, wave = i % 2 == 0, waveLeft = i % 2 == 1, squash = i % 4 == 3) to 330)
                for (i in 0 until 4) add(P(F.PAT, prop = Shark.Prop.DUMBBELL, phase = i, dy = if (i % 2 == 0) -1 else 0) to 380)
                add(P(F.HAPPY) to 300)
            }
            // it nods off, and the z rises
            "nap" -> { add(P(F.YAWN) to 700); add(P(F.BLINK) to 300); for (i in 0 until 5) add(P(F.SLEEP, extra = Shark.Extra.Z, phase = i) to 1200) }
            "sneeze" -> { add(P(F.YAWN, dy = -1) to 260); add(P(F.SURPRISED, squash = true) to 420) }
            "wave" -> for (i in 0 until 5) add(P(F.HAPPY, wave = i % 2 == 0) to 300)
            "stretch" -> { add(P(squash = true) to 220); add(P(F.YAWN, dy = -1) to 520); add(P(F.HAPPY) to 260) }
        }
    }

    /** [sec] seconds, give or take a third, in ms. */
    private fun spread(sec: Int): Long { val ms = sec.coerceAtLeast(1) * 1000L; return ms * 2 / 3 + (rnd.nextDouble() * ms * 2 / 3).toLong() }

    private fun java.util.Random.asKotlin() = kotlin.random.Random(nextLong())
    private fun playing(now: Long) = anim.isNotEmpty() && now - animAt in 0 until animMs

    private fun typing(now: Long) {
        lastKey = now
        // Let the little film finish as configured, but give the space key back its quiet label.
        sayText = null; sayUntil = 0L
    }

    fun key(now: Long) {
        if (privateInput || saver) return
        keys[keyAt] = now; keyAt = (keyAt + 1) % keys.size
        typing(now)
    }

    fun delete(now: Long) {
        if (privateInput || saver) return
        dels[delAt] = now; delAt = (delAt + 1) % dels.size
        typing(now)
        // a run of deletes: it covers its eyes, then peeks
        if (dels.count { it > 0 && now - it < 3500 } >= 6 && now - lastCover > 8000 && !playing(now)) {
            lastCover = now
            play(now, listOf(Shark.Pose(Shark.Face.SURPRISED, extra = Shark.Extra.BANG, dy = -1) to 180, Shark.Pose(Shark.Face.COVER) to 900,
                Shark.Pose(Shark.Face.SAD) to 400, Shark.Pose() to 100))
        }
    }

    fun sleeping(now: Long) = !privateInput && !saver && !thinking && !playing(now) &&
        lastKey > 0 && now - lastKey >= 90_000

    /** Wake is not the first tap of a dizzy streak. The toolbar and home share this clock. */
    fun startle(now: Long) {
        if (privateInput || saver || now < rhythm.recoverAt) return
        typing(now)
        rhythm.reset(); pats = 0; patAt = 0L; pushFrames = emptySet()
        nextAct = now + spread(tune.actEvery)
        play(now, force = true, frames = listOf(
            P(F.SURPRISED, dy = -2, extra = Shark.Extra.BANG) to 155,
            P(F.BLINK, squash = true) to 105, P(F.LOOKUP, look = 1) to 205,
            P(F.HAPPY, blush = true, wave = true) to 530))
    }

    fun pat(now: Long) {
        if (privateInput) return
        if (sleeping(now)) return startle(now)
        typing(now)
        val beat = rhythm.tap(now)
        if (beat == 0) return
        pushFrames = emptySet()
        pats = if (patAt != 0L && now - patAt in 1..3000L) (pats + 1) % 3 else 0
        patAt = if (beat == 5) 0L else now
        val answer = when {
            saver -> listOf(P(F.HAPPY, blush = true) to 900)
            beat == 5 -> listOf(P(F.SURPRISED, extra = Shark.Extra.BANG, dy = -1) to 220,
                P(F.BLINK, dy = 1) to 140, P(F.SLEEP, dy = 2, squash = true) to 1040,
                P(F.BLINK, dy = 1) to 180, P(F.WINK, wave = true) to 470, P(F.HAPPY, blush = true) to 350)
            pats == 1 -> listOf(P(F.BLINK, squash = true) to 100, P(F.WINK, wave = true, blush = true) to 580,
                P(F.HAPPY, blush = true, flick = true) to 360)
            pats == 2 -> listOf(P(F.PAT, squash = true) to 130, P(F.STAR, wave = true, waveLeft = true, dy = -1) to 260,
                P(F.HAPPY, wave = true, waveLeft = true, extra = Shark.Extra.HEART) to 420, P(F.BLINK, blush = true) to 280)
            else -> listOf(P(F.PAT, squash = true, blush = true) to 120, P(F.PAT, dy = -2, blush = true, extra = Shark.Extra.HEART) to 200,
                P(F.PAT, blush = true, extra = Shark.Extra.HEART) to 520, P(F.HAPPY, blush = true) to 700)
        }
        play(now, force = true, frames = answer)
    }

    /** A message went out (the field's 发送). */
    fun sent(now: Long) {
        if (privateInput || saver) return
        typing(now)
        play(now, listOf(Shark.Pose(squash = true) to 90, Shark.Pose(Shark.Face.STAR, dy = -2) to 140, Shark.Pose(Shark.Face.STAR, dy = -1, wave = true) to 220,
            Shark.Pose(Shark.Face.STAR, wave = true) to 260, Shark.Pose(Shark.Face.HAPPY) to 300))
        if (canSay(now) && rnd.nextInt(8) == 0) say(now + 300, SharkWords.SENT.random(rnd.asKotlin()), minOf(sayMs(), 4000L))
    }

    /** The keyboard came up: after a long while, it wakes with a start. */
    fun woke(now: Long) {
        if (privateInput || saver) return
        val away = lastKey == 0L || now - lastKey > 5 * 60_000
        lastKey = now
        if (away) play(now, listOf(Shark.Pose(Shark.Face.SLEEP, dy = 1) to 200, Shark.Pose(Shark.Face.SURPRISED, dy = -1, extra = Shark.Extra.BANG) to 220,
            Shark.Pose(Shark.Face.SURPRISED) to 260, Shark.Pose(Shark.Face.BLINK) to 90, Shark.Pose() to 200))
    }

    /** The line of the day: it rises into view and waves. */
    fun greet(now: Long) {
        if (privateInput || saver) return
        lastKey = now
        play(now, listOf(Shark.Pose(dy = 4) to 70, Shark.Pose(dy = 2) to 70, Shark.Pose(Shark.Face.HAPPY, dy = -1, wave = true) to 200,
            Shark.Pose(Shark.Face.HAPPY, wave = true) to 260, Shark.Pose(Shark.Face.HAPPY) to 220, Shark.Pose(Shark.Face.HAPPY, wave = true) to 260, Shark.Pose() to 200))
    }

    /**
     * The pose for [now] and how many milliseconds until it changes (0: keep animating).
     * [still]: no floating (where a moving thing would distract).
     */
    fun frame(now: Long, hour: Int, still: Boolean = false): Pair<Shark.Pose, Long> {
        if (privateInput) return P() to REST
        if (playing(now)) {
            var t = now - animAt
            for ((p, ms) in anim) { if (t < ms) return p to (ms - t); t -= ms }
        }
        if (anim.isNotEmpty()) { anim = emptyList(); pushFrames = emptySet() }
        // 省电模式: it still answers a pat or a message sent (above), and otherwise keeps still
        if (saver) return P() to REST
        if (thinking) return Shark.Pose(Shark.Face.LOOKUP, look = if (now / 820 % 2 == 0L) -1 else 1) to (820 - now % 820)
        val idle = if (lastKey == 0L) 0L else now - lastKey
        // asleep: the z rises a step every few seconds; after five minutes it sinks a pixel
        if (idle >= 90_000) {
            // after five minutes it sinks a pixel and lies still: nothing to redraw until a key wakes it
            if (idle >= 5 * 60_000) return Shark.Pose(Shark.Face.SLEEP, dy = 1, extra = Shark.Extra.Z, phase = 2) to REST
            return Shark.Pose(Shark.Face.SLEEP, extra = Shark.Extra.Z, phase = ((now / Z_MS) % 3).toInt()) to minOf(Z_MS - now % Z_MS, 5 * 60_000 - idle)
        }
        // left alone for a while, it stops playing by itself: it only blinks now and then until it dozes off
        val playful = lastKey > 0 && idle in 1200L until PLAY_MS
        // A quiet interval before starting a new act keeps a burst of typing undisturbed.
        if (nextSay == 0L) nextSay = now + spread(tune.sayEvery) / 2
        if (nextAct == 0L) nextAct = now + spread(tune.actEvery) / 2
        if (now >= nextAct && playful) {
            idleAct(now)
            nextAct = now + spread(tune.actEvery) + animMs
            if (playing(now)) return frame(now, hour, still)
        }
        if (now >= nextSay && playful && canSay(now)) say(now, nextWords(), sayMs())
        // blinking, flicking the fin, yawning at night: planned at irregular times
        if (blinkAt + 140 < now) blinkAt = now + 2800 + rnd.nextInt(4200)
        if (flickAt + 320 < now) flickAt = now + 7000 + rnd.nextInt(9000)
        val night = hour in 0..4 || hour == 23
        if (!night) yawnAt = 0L
        else if (yawnAt == 0L || yawnAt + 900 < now) yawnAt = now + 25_000L + rnd.nextInt(20_000)
        val fast = keys.count { it > 0 && now - it < 6000 } >= 18
        val float = if (still) 0 else if ((now / 1700) % 2 == 0L) 0 else 1
        val face = when {
            night && now in yawnAt..(yawnAt + 900) -> Shark.Face.YAWN
            now in blinkAt..(blinkAt + 140) -> Shark.Face.BLINK
            fast -> Shark.Face.SMUG
            else -> Shark.Face.CALM
        }
        val pose = Shark.Pose(face, dy = float, flick = now in flickAt..(flickAt + 320))
        // until the next of: a blink, a flick, a yawn, the next float, the end of fast typing, dozing off
        val events = listOfNotNull(
            if (now < blinkAt) blinkAt - now else blinkAt + 140 - now,
            if (now < flickAt) flickAt - now else flickAt + 320 - now,
            if (!night) null else if (now < yawnAt) yawnAt - now else yawnAt + 900 - now,
            if (still) null else 1700 - now % 1700,
            if (fast) 1000L else null,
            if (lastKey > 0) 90_000 - idle else null,
            if (lastKey > 0 && idle < 1200L) 1200L - idle else null,
            if (playful) nextAct - now else null,
            if (playful) nextSay - now else null,
            if (playful) PLAY_MS - idle else null,
            sayUntil - now,
            sayUntil - 300 + FADE_STEP_MS - now,
            sayUntil - sayMs - now,
        ).filter { it > 0 }
        return pose to (events.minOrNull() ?: 1000L).coerceIn(16L, 60_000L)
    }
}

/** Shared by the space key and home. Count real taps in a rolling window, then
 * allow a complete recovery even if the finger keeps tapping. */
internal class PatRhythm {
    private val taps = ArrayDeque<Long>()
    var recoverAt = 0L
        private set
    fun reset() { taps.clear(); recoverAt = 0L }
    fun tap(now: Long): Int {
        if (now < recoverAt || taps.lastOrNull()?.let { now - it < 65 } == true) return 0
        while (taps.isNotEmpty() && now - taps.first() > 1450) taps.removeFirst()
        taps.addLast(now)
        val count = taps.size
        if (count == 5) { recoverAt = now + 2400; taps.clear() }
        return count
    }
}
