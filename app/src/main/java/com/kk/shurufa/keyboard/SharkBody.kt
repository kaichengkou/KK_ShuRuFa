package com.kk.shurufa.keyboard

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * How 小K is held on its page: where it is, how it leans into a turn, crouches before a hop and
 * squashes when it lands; how it gives under a finger and wobbles back, sways after a hand that
 * strokes it, and bobs a little while it talks. [step] sets [x], [y], [rot], [sx] and [sy].
 */
internal class SharkBody(private val dp: (Float) -> Float, private val rnd: java.util.Random) {
    /** Off its place (px), when it wanders. */
    val posX = Tween(0f)
    val posY = Tween(0f)
    var facingLeft = false
        private set
    private var act: String? = null
    private var actAt = 0L
    private var actMs = 0L
    private var turned = false
    /** When it goes back to its place after wandering off. */
    private var homeAt = 0L
    /** Pressed in at 1; let go, it wobbles back like jelly. */
    private val jelly = Spring(0f, stiffness = 760f, dampingRatio = 0.26f)
    /** After the hand that strokes it: −1 at the left, 1 at the right. */
    private val sway = Spring(0f, stiffness = 260f, dampingRatio = 0.4f)
    private var lean = 0f
    private var lastX = 0f
    private var lastFrame = 0L
    private var talk = 0f

    var x = 0f; private set
    var y = 0f; private set
    var rot = 0f; private set
    var sx = 1f; private set
    var sy = 1f; private set

    val acting get() = act != null
    val moving get() = act != null || posX.running || posY.running || jelly.running || sway.running || abs(lean) > 0.3f
    /** Bobbing as it talks: a few frames a second do. */
    val bobbing get() = talk > 0f

    fun settle() {
        posX.set(0f); posY.set(0f); act = null; homeAt = 0L; facingLeft = false; turned = false
        jelly.snap(0f); sway.snap(0f); lean = 0f; lastFrame = 0L; talk = 0f
    }

    /** A finger comes down on it, and goes up again. */
    fun press(down: Boolean, animated: Boolean) {
        jelly.enabled = animated
        if (down) { jelly.stiffness = 1500f; jelly.dampingRatio = 0.9f; jelly.animateTo(1f) }
        else { jelly.stiffness = 620f; jelly.dampingRatio = 0.24f; jelly.animateTo(0f) }
    }

    /** The hand is [at] (−1 … 1) on it; null: gone. */
    fun stroke(at: Float?, animated: Boolean) {
        sway.enabled = animated
        sway.stiffness = if (at == null) 180f else 320f
        sway.dampingRatio = if (at == null) 0.3f else 0.8f
        sway.animateTo(at?.coerceIn(-1f, 1f) ?: 0f)
    }

    /** One of its moves, in a room [w] wide and [h] high. */
    fun move(kind: String, now: Long, w: Float, h: Float) {
        act = kind; actAt = now; turned = false
        actMs = when (kind) { "wiggle" -> 760L; "hop" -> 640L; "turn" -> 620L; "shake" -> 640L; "dance" -> 1200L; "nod" -> 420L; "dizzy" -> 2200L; else -> 820L }
        when (kind) {
            "roam" -> {
                // somewhere else in its corner, facing where it goes, back home in a while
                val maxX = (w / 2 - dp(36f)).coerceAtLeast(0f)
                val tx = (rnd.nextFloat() * 2 - 1) * maxX
                val ty = -rnd.nextFloat() * h * 0.1f
                facingLeft = tx < posX.value
                posX.animateTo(tx, actMs, Motion.MOVE); posY.animateTo(ty, actMs, Motion.MOVE)
                homeAt = now + actMs + 2600L + rnd.nextInt(1800)
            }
            "home" -> {
                facingLeft = posX.value > 0f
                posX.animateTo(0f, actMs, Motion.MOVE); posY.animateTo(0f, actMs, Motion.MOVE)
                // back in its place it turns round to face you again
                homeAt = if (facingLeft) now + actMs + 700L else 0L
            }
            "turn" -> if (posX.value == 0f) homeAt = now + 2400L
        }
    }

    /** Milliseconds until it goes home, or null when it is there. */
    fun homeIn(now: Long): Long? = if (homeAt > now) homeAt - now else null

    /**
     * This frame, for a body [size] high whose place is ([homeX], [homeY]). [breath] rises and falls
     * between −1 and 1; [talking]: a sound is coming out.
     */
    fun step(now: Long, homeX: Float, homeY: Float, size: Float, breath: Float, talking: Boolean, animate: Boolean, w: Float, h: Float) {
        if (!animate) { posX.set(0f); posY.set(0f); act = null; homeAt = 0L; lean = 0f; talk = 0f; jelly.snap(0f); sway.snap(0f) }
        if (homeAt in 1..now && act == null) {
            if (posX.value != 0f) move("home", now, w, h) else { homeAt = 0L; if (facingLeft) move("turn", now, w, h).also { homeAt = 0L } }
        }
        talk += ((if (talking) 1f else 0f) - talk) * 0.3f
        if (!talking && talk < 0.02f) talk = 0f
        x = homeX + posX.value
        y = homeY + posY.value + breath * dp(2.2f) - talk * dp(1.6f) * abs(sin(PI.toFloat() * (now % 340L) / 340f))
        rot = 0f; sx = 1f; sy = 1f + breath * 0.015f
        val a = act
        if (a != null) {
            val p = ((now - actAt).toFloat() / actMs).coerceIn(0f, 1f)
            when (a) {
                "wiggle" -> { rot = 11f * wave(2.5f * p) * (1 - p); sx *= 1f + 0.03f * wave(5 * p) * (1 - p) }
                "hop" -> hop(p, dp(22f))
                "turn" -> { hop(p, dp(10f)); if (p >= 0.5f && !turned) { facingLeft = !facingLeft; turned = true } }
                "shake" -> { x += dp(7f) * wave(3.5f * p) * (1 - p); rot = -4f * wave(3.5f * p) * (1 - p) }
                "dance" -> { hop((p * 2f) % 1f, dp(12f)); rot = 9f * wave(2 * p) }
                "nod" -> { val k = sin(PI.toFloat() * p); y += dp(3.5f) * k; sy *= 1f - 0.05f * k }
                "roam", "home" -> y -= dp(6f) * sin(PI.toFloat() * p)
                "dizzy" -> {
                    val fall = ((p - .20f) / .20f).coerceIn(0f, 1f)
                    val rise = ((p - .68f) / .32f).coerceIn(0f, 1f)
                    val slump = Motion.ENTER.getInterpolation(fall) - Motion.POP.getInterpolation(rise)
                    rot = 13f * sin(PI.toFloat() * 8 * p) * (1 - fall) + 32f * slump
                    sy *= 1f - .15f * slump
                    // on its side it is wider than it was high: up a little, or its tail is under the sand
                    y -= dp(8f) * slump
                }
            }
            if (p >= 1f) act = null
        }
        // leaning into where it goes, smoothed
        val dt = (now - lastFrame).coerceIn(1L, 100L).toFloat()
        val v = if (!animate || lastFrame == 0L) 0f else (homeX + posX.value - lastX) / dt
        lean += ((v * 18f).coerceIn(-12f, 12f) - lean) * 0.25f
        lastX = homeX + posX.value; lastFrame = now
        val j = jelly.step(); val s = sway.step()
        sy *= 1f - 0.13f * j; sx *= 1f + 0.09f * j
        x += s * size * 0.07f
        rot += lean + s * 9f
    }

    private fun wave(turns: Float) = sin(2 * PI.toFloat() * turns)

    /** Crouch, spring up stretched, land squashed, settle. */
    private fun hop(q: Float, height: Float) {
        when {
            q < 0.18f -> { val k = q / 0.18f; sy *= 1f - 0.12f * k; sx *= 1f + 0.08f * k }
            q < 0.78f -> { val k = sin(PI.toFloat() * (q - 0.18f) / 0.6f); y -= height * k; sy *= 1f + 0.08f * k; sx *= 1f - 0.05f * k }
            else -> { val k = sin(PI.toFloat() * (q - 0.78f) / 0.22f); sy *= 1f - 0.1f * k; sx *= 1f + 0.07f * k }
        }
    }
}
