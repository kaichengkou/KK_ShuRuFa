package com.kk.shurufa.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.kk.shurufa.Prefs
import com.kk.shurufa.SpaceSwipe
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

interface KeyboardListener {
    /** A character key was tapped or flicked. [output] is what to type. */
    fun onOutput(key: Key, output: Output)
    /** What the flick will type with the current language and Shift state. */
    fun flickLabel(key: Key, output: Output): String = output.label
    /** A function key (shift, backspace, enter …) was tapped. */
    fun onFunction(key: Key)
    /** Options for the long-press popup. */
    fun longOptions(key: Key): List<Output>
    /** Long-press options in rows: the first row sits right above the key. */
    fun longOptionRows(key: Key): List<List<Output>> = listOf(longOptions(key))
    fun onOption(key: Key, option: Output)
    fun onCursorMove(dx: Int, dy: Int)
    fun onCursorMode(active: Boolean)
    /** Space was swiped; return the new space label so the bar can animate to it. */
    fun onSwitchLanguage(direction: Int): String?
    fun onBackspaceRepeat()
    /** Backspace swiped up (clear) or down (undo), and let go. */
    fun onBackspaceGesture(action: BackspaceSwipe)
    fun onPress(key: Key)
    fun onRelease() {}
    /** A long-press popup opened or a gesture was armed; used for haptics. */
    fun onFeedback(kind: Feel) {}
    fun shiftState(): Shift
    fun spaceLabel(): String
    /** The tool above the keys already holds the primary action. */
    fun stripActionActive(): Boolean = false
    /** Whether 小K sits on the space key, before the language. */
    fun kayOnSpace(): Boolean = false
    /** 小K covers its eyes and keeps still (临时模式, passwords). */
    fun kayShy(): Boolean = false
    /** What 回车 does in this field now: its key shows it, so nobody sends a message meaning a new line. */
    fun enterAction(): EnterAction = EnterAction.NEWLINE
    /** A word [key] shows while it does something more particular than its label says (' parts syllables while pinyin is typed). */
    fun keyWord(key: Key): String? = null
    /** 智能落点: what the letters typed so far say about the next one; null where a tap is read by the keys alone. */
    fun nextLetters(): LetterOdds? = null
}

/**
 * The key area: draws every key itself and turns touches into taps, flicks, long-press
 * selections and the space/backspace gestures. Popups are drawn on [overlay], which covers
 * the whole input view so they can rise above the top row.
 */
@SuppressLint("ViewConstructor")
class KeyboardView(context: Context, prefs: Prefs) : KbView(context, prefs) {

    var listener: KeyboardListener? = null
    /** 落点自适应: where this person's taps land on each letter; null reads taps by the key shapes alone. */
    var touch: TouchModel? = null
    /** Whether taps teach the touch model where this person hits the keys (not in 临时模式 or passwords). */
    var learnTaps = true
    var overlay: PopupOverlay? = null
    /** Math keys show four-direction hints and use a math font. */
    var mathMode = false
        private set
    /** State of the symbol panel's lock key. */
    var lockOn = false
        set(v) { if (field != v) { field = v; invalidate() } }
    /** Height of one key, as a fraction of the configured height (smaller grids use less). */
    var heightScale = 1f
    /** Space above the first row and below the last; stacked keyboards use less. */
    var padTopDp = 6f
    var padBottom = true
    /** Overrides the space swipe setting for this keyboard ("cursor" on the academic panel). */
    var spaceSwipeOverride: SpaceSwipe? = null

    private var rows: List<List<Key>> = emptyList()
    private var preparedRows = false
    /** Where the spacer keys are (space left for another view, like the number pad's operator strip). */
    val spacerRects = mutableListOf<RectF>()
    var onLaidOut: (() -> Unit)? = null
    private val keys = mutableListOf<Key>()
    private val rects = mutableListOf<RectF>()

    /** Where the first key matching [pred] is laid out, if any. */
    fun keyRect(pred: (Key) -> Boolean): RectF? = keys.indexOfFirst(pred).takeIf { it >= 0 }?.let { rects[it] }

    // ---- 读屏 ---------------------------------------------------------------------------

    init { readable { placed.map { (k, r) -> Readable(said(k), r) { tap(k) } } } }

    /** The keys on screen and where they are, in reading order. */
    internal val placed: List<Pair<Key, RectF>> get() = keys.zip(rects)

    /** What a screen reader says for [k]: what it types, or what it does and how it stands. */
    internal fun said(k: Key): String {
        val fn = k.fn ?: return displayLabel(k)
        return when (fn) {
            Fn.ENTER -> listener?.keyWord(k) ?: (listener?.enterAction() ?: EnterAction.NEWLINE).said
            Fn.SPACE -> listener?.spaceLabel()?.takeIf { it.isNotBlank() }?.let { "${fn.said}，$it" } ?: fn.said
            Fn.SHIFT -> when (listener?.shiftState() ?: Shift.OFF) {
                Shift.OFF -> fn.said
                Shift.ONCE -> "${fn.said}，已开启"
                Shift.LOCKED -> "大写锁定"
            }
            Fn.LOCK -> if (lockOn) "已锁定" else fn.said
            else -> if (fn == openFn) "${fn.said}，已选中" else fn.said
        }
    }

    /** [k] tapped without a finger on it: a screen reader's double tap. */
    internal fun tap(k: Key) {
        listener?.onPress(k)
        val main = k.main
        if (main != null) listener?.onOutput(k, main) else { tapped(k); listener?.onFunction(k) }
    }

    /**
     * A key going down and coming back up: how far down it is, and the ink that spreads from where
     * the finger landed and dries when it lifts. [layer] is the small view it is drawn on; null
     * when it is drawn on the board with the others.
     */
    private class Press(val layer: PressLayer?) {
        val down = Tween()
        val spread = Tween(1f)
        val ink = Tween()
        var x = 0f
        var y = 0f
    }
    private val presses = HashMap<Key, Press>()

    /** Something of [k]'s press is still to be drawn: it moves, or its icon plays its little motion. */
    private fun moving(k: Key, p: Press) = p.down.running || p.spread.running || p.ink.running || (k === tappedKey && keyTapT.running)

    private fun repaint(p: Press?) { val l = p?.layer; if (l != null) l.invalidate() else invalidate() }

    private fun lift(k: Key) {
        val p = presses[k] ?: return
        p.down.animateTo(0f, dur(Motion.RELEASE), Motion.ENTER)
        p.ink.animateTo(0f, dur(Motion.INK), Motion.FADE)
        repaint(p)
    }

    /** No key is down any more, at once (new keys, the view gone). */
    private fun dropPresses() {
        presses.clear()
        for (l in layers) if (l.key != null) { l.key = null; l.invalidate() }
    }

    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val handler = Handler(Looper.getMainLooper())

    // 小K's pace as set now (the input method keeps it up to date while it runs)
    init { SharkLife.tune = prefs.kayTune() }

    // ---- layout -------------------------------------------------------------------------

    /** Keep the board anchored while the new alphabet settles into place. */
    private val fadePaint = Paint()
    private var ghost: android.graphics.Bitmap? = null
    private var takingSnapshot = false
    private var paintedSpaceLabel: String? = null
    /** Reuse the bitmap during a burst of switches, never throughout an idle session. */
    private var spare: android.graphics.Bitmap? = null
    private val dropSpare = Runnable { spare = null }
    private val swap = Tween(1f)

    // a function key's icon plays its little motion after a tap (删除 nudges, 回车 pushes …)
    private var tappedKey: Key? = null
    private val keyTapT = Tween(1f)
    private fun tapped(k: Key) {
        // only a key drawn as an icon with a motion of its own (删除, 回车, Shift …): the space
        // key and keys with a word on them have none, and would redraw the board for nothing
        val fn = k.fn ?: return
        if (!Motion.on(prefs) || !(fn == Fn.SHIFT || (k.label == null && Icons.hasTapMotion(iconOf(fn))))) return
        tappedKey = k; keyTapT.set(0f); keyTapT.animateTo(1f, dur(KEY_TAP_MS), Motion.LINEAR); repaint(presses[k])
    }

    /** The way in that is open now (最近 beside the emoji): its key wears the tint of a selected tab. */
    var openFn: Fn? = null
        set(v) { if (field != v) { field = v; invalidate(); readerChanged() } }

    /** The icon a function key shows: its own, or for 回车 what it does in this field. */
    private fun iconOf(fn: Fn) = if (fn == Fn.ENTER) (listener?.enterAction() ?: EnterAction.NEWLINE).icon else fn.id
    private fun tapOf(k: Key) = if (k === tappedKey) keyTapT.value else 1f

    private fun finishSwap() {
        val old = ghost ?: return
        spare = old
        ghost = null
        swap.set(1f)
        handler.postDelayed(dropSpare, 3_000L)
    }

    fun setRows(newRows: List<List<Key>>, math: Boolean = false, slide: Int = 0) {
        if (slide != 0 && newRows !== rows && Motion.on(prefs) && isAttachedToWindow && width > 0 && height > 0) {
            handler.removeCallbacks(dropSpare)
            val old = ghost ?: spare
            // not drawn into itself: while the snapshot is taken there is no ghost
            ghost = null; spare = null
            ghost = runCatching {
                val b = old?.takeIf { it.width == width && it.height == height && !it.isRecycled }
                    ?: run { old?.recycle(); android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888) }
                b.eraseColor(0)
                takingSnapshot = true
                try { draw(Canvas(b)) } finally { takingSnapshot = false }
                b
            }.getOrNull()
            swap.set(0f); swap.animateTo(1f, dur(148), Motion.ENTER)
        } else if (newRows !== rows) finishSwap()
        val changed = newRows !== rows
        rows = newRows
        mathMode = math
        dropPresses()
        // The next down event can arrive before Android runs layout. Update hit testing
        // and the virtual keys immediately, using the current bounds until those change.
        preparedRows = changed && width > 0 && height > 0
        if (preparedRows) rebuildKeys()
        requestLayout()
        if (changed && isAttachedToWindow && Motion.on(prefs) && ghost == null) {
            // a new set of keys: the labels arrive, the key shapes stay where they are
            labelsAlpha.set(0.35f)
            labelsAlpha.animateTo(1f, dur(Motion.SWAP), Motion.ENTER)
        }
        invalidate()
    }

    private val keyH get() = dp(prefs.keyHeightDp.toFloat() * heightScale)
    private val gap get() = dp(prefs.keyGapDp)
    private val rowGap get() = dp(prefs.rowGapDp)
    private val padTop get() = dp(padTopDp)
    private val padBottomPx get() = if (padBottom) dp(prefs.bottomPaddingDp.toFloat() + 2f) else 0f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val n = rows.size
        val natural = (padTop + padBottomPx + n * keyH + max(0, n - 1) * rowGap).roundToInt()
        val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else natural
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (!preparedRows || changed) rebuildKeys()
        preparedRows = false
        onLaidOut?.invoke()
    }

    private fun rebuildKeys() {
        keys.clear(); rects.clear(); spacerRects.clear()
        val side = dp(4f)
        val avail = width - 2 * side
        val n = rows.size
        val g = gap
        // keys fill the height the parent gives: taller than natural stretches them, shorter (five
        // number rows in the letters' height) makes them a little shorter instead of cutting a row off
        val rg = rowGap
        val kh = if (n > 0 && height > 0) ((height - padTop - padBottomPx - (n - 1) * rg) / n).coerceAtLeast(dp(24f)) else keyH
        var y = padTop
        for (row in rows) {
            val total = row.sumOf { it.width.toDouble() }.toFloat()
            val unit = (avail - g * (row.size - 1)) / total
            var x = side
            for (k in row) {
                val w = unit * k.width
                if (!k.spacer) { keys += k; rects += RectF(x, y, x + w, y + kh) } else spacerRects += RectF(x, y, x + w, y + kh)
                x += w + g
            }
            y += kh + rg
        }
        face.clear()
        sizeLayers()
        readerChanged()
    }

    // ---- a key under the finger, on a small view of its own ------------------------------

    /**
     * Typing is mostly one key going down and coming back up, a dozen frames each time. Drawn on
     * the board, every one of those frames would paint all the other keys again. So a pressed key
     * is drawn on a view just its size, laid over the board: first the ground, which hides the
     * resting key below, then the key as the finger has it. The board itself is not touched until
     * something on it really changes. Three of them, for thumbs that overlap.
     */
    private inner class PressLayer : View(context) {
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO; isClickable = false; isFocusable = false }
        var key: Key? = null
        private val ground = Paint()

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent) = false

        /** Moves over the key drawn in [r]. */
        fun over(r: RectF) {
            val m = layerMargin
            val tx = this@KeyboardView.left + this@KeyboardView.translationX + r.left - m
            val ty = this@KeyboardView.top + this@KeyboardView.translationY + r.top - m
            if (translationX != tx) translationX = tx
            if (translationY != ty) translationY = ty
        }

        override fun onDraw(c: Canvas) {
            val k = key ?: return
            val i = keys.indexOf(k)
            val p = presses[k]
            if (i < 0 || p == null || p.layer !== this) { key = null; return }
            val r = rects[i]
            over(r)
            readLook()
            c.save()
            c.translate(layerMargin - r.left, layerMargin - r.top)
            // whole pixels: half a pixel of it would lie over the paper's grain as a seam
            val l = floor(r.left - dp(0.4f) - 1f); val t = floor(r.top - 1f)
            val e = ceil(r.right + dp(0.4f) + 1f); val b = ceil(r.bottom + face.reach(look.paper) + 1f)
            ground.color = theme.background
            c.drawRect(l, t, e, b, ground)
            if (look.paper) Paper.grain(c, l, t, e, b, theme.dark)
            drawKey(c, i, p)
            c.restore()
            when {
                moving(k, p) -> postInvalidateOnAnimation()
                // back at rest: the board's own key shows again
                k !== active -> { presses.remove(k); key = null; postInvalidateOnAnimation() }
            }
        }
    }

    private val layers = ArrayList<PressLayer>()
    /** Room around a key on its layer: for its shadow, never as far as the next key. */
    private val layerMargin get() = dp(4f)

    private val addLayers = Runnable {
        val host = parent as? android.widget.FrameLayout ?: return@Runnable
        // the number pad lays its own two children out by hand
        if (host is NumPadView || !isAttachedToWindow || keys.isEmpty()) return@Runnable
        while (layers.size < 3) layers += PressLayer()
        val at = host.indexOfChild(this) + 1
        for (l in layers) if (l.parent !== host) {
            (l.parent as? android.view.ViewGroup)?.removeView(l)
            host.addView(l, at, android.widget.FrameLayout.LayoutParams(1, 1, android.view.Gravity.TOP or android.view.Gravity.LEFT))
        }
        sizeLayers()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // the parent is still adding this view: its other children wait a moment
        handler.post(addLayers)
    }

    /** One size for all of them, the widest key's, so that a press only moves a layer and never lays anything out. */
    private fun sizeLayers() {
        if (layers.isEmpty()) return
        var w = 0f; var h = 0f
        for (i in keys.indices) if (keys[i].fn != Fn.SPACE) { w = max(w, rects[i].width()); h = max(h, rects[i].height()) }
        val lw = (w + 2 * layerMargin).toInt() + 1; val lh = (h + 2 * layerMargin).toInt() + 1
        for (l in layers) {
            val lp = l.layoutParams ?: continue
            if (lp.width != lw || lp.height != lh) { lp.width = lw; lp.height = lh; handler.post { if (l.layoutParams === lp) l.layoutParams = lp } }
        }
    }

    /** A free layer for the key in [r], or null when it is drawn on the board: the board moves as a whole now, or there is none ready. */
    private fun layerFor(k: Key, r: RectF): PressLayer? {
        if (k.fn == Fn.SPACE || ghost != null || trackpad.value > 0f || labelsAlpha.running || alpha < 1f) return null
        val need = layerMargin * 2
        val ready = layers.filter { it.parent === parent && it.isLaidOut && it.width >= r.width() + need && it.height >= r.height() + need }
        // all three busy: the one whose key is only drying gives way
        val l = ready.firstOrNull { it.key == null } ?: ready.firstOrNull { it.key !== active } ?: return null
        l.key?.let { presses.remove(it) }
        l.key = k
        l.over(r)
        return l
    }

    // ---- drawing ------------------------------------------------------------------------

    private val labelsAlpha = Tween(1f)
    /** 0 normally, 1 while space works as a trackpad: every key turns into one quiet surface. */
    private val trackpad = Tween(0f)
    private val spaceOffset = Spring(0f, stiffness = 900f, dampingRatio = 0.8f)
    private var oldSpaceLabel: String? = null
    private var spaceSwapDir = 0
    private val spaceSwap = Tween(1f)
    /** What a swipe on backspace will do if let go here; null while it would do nothing. */
    private var bsArmed: BackspaceSwipe? = null
    private val tmpRect = RectF()
    private val bounds = Rect()


    private val shaderMatrix = android.graphics.Matrix()

    /** The settings the keys are drawn with, read once a frame (not once a key). */
    private class Look {
        var hintMode = "all"; var labelScale = 1f; var hintScale = 1f; var showAllHints = false; var saySize = 1f
        var paper = false; var borders = true; var radius = 0f; var pressedFace = 0
        /** How far the keys have melted into the trackpad, and how strong their labels are. */
        var pad = 0f; var labels = 1f
    }
    private val look = Look()

    private fun readLook() {
        val t = theme
        look.hintMode = prefs.hintMode; look.labelScale = prefs.labelScale; look.hintScale = prefs.hintScale; look.showAllHints = prefs.showAllHints
        look.saySize = prefs.kaySaySize
        look.paper = prefs.style == "paper"
        look.radius = dp(prefs.keyRadiusDp)
        look.borders = prefs.keyBorders

        // Pressed keys pick up a little of the custom ink. Keep enough contrast for a dark keyboard.
        look.pressedFace = Colors.blend(t.surfacePressed, t.accent, if (t.dark) 0.10f else 0.06f)
        look.pad = trackpad.value
        look.labels = labelsAlpha.value * (1f - 0.88f * look.pad)
    }

    override fun onDraw(c: Canvas) {
        val t = theme
        readLook()
        c.drawColor(t.background)
        if (look.paper) Paper.grain(c, 0f, 0f, width.toFloat(), height.toFloat(), t.dark)
        val g = ghost
        val sp = swap.value
        if (g != null) {
            fadePaint.alpha = ((1f - sp) * (1f - sp) * 255).toInt().coerceIn(0, 255)
            c.drawBitmap(g, 0f, 0f, fadePaint)
            c.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (sp * 255).toInt().coerceIn(0, 255))
            c.translate(0f, dp(3f) * (1f - sp))
        }
        // what moves for long (the trackpad, the space key's swipe, a language sliding in) asks for the
        // screen's highest rate; a key's press and an icon's tap motion are short and do not
        var moving = trackpad.running || spaceSwap.running
        var animating = labelsAlpha.running
        if (spaceOffset.running) { spaceOffset.step(); moving = true }
        for (i in keys.indices) {
            val k = keys[i]
            val press = presses[k]
            // one with a layer of its own is at rest here: its layer lies over it
            drawKey(c, i, press?.takeIf { it.layer == null })
            if (press == null) continue
            if (press.layer != null) press.layer.invalidate()
            else if (moving(k, press)) animating = true
            else if (k !== active) presses.remove(k)
        }
        if (g != null) {
            c.restore()
            if (sp < 1f) moving = true else finishSwap()
        }
        if (moving) postInvalidateOnAnimation() else if (animating) postShortFrame()
    }

    /** Draws key [i] as [press] has it (null: at rest). */
    private fun drawKey(c: Canvas, i: Int, press: Press?) {
        val t = theme
        val k = keys[i]
        val rect = rects[i]
        val r = look.radius
        val tp = look.pad
        val pv = press?.down?.value ?: 0f
        val armed = press != null && k.fn == Fn.BACKSPACE && bsArmed != null
        val alternate = if (press != null && k === active && mode == Mode.PRESS) flick?.let { k.flicks[it] } else null
        val style = when {
            armed || alternate != null -> KeyStyle.ACTION
            k.fn == Fn.SHIFT && shiftOn() || k.fn == Fn.LOCK && lockOn || k.fn != null && k.fn == openFn -> KeyStyle.TINT
            k.fn == Fn.ENTER && listener?.stripActionActive() == true -> KeyStyle.FUNC
            // 回车 lights up when it does something: sends, searches, goes on. A plain new line is
            // no news, and the one bright thing on the board should be. On paper it is the seal, always red
            k.fn == Fn.ENTER && !look.paper && (listener?.enterAction() ?: EnterAction.NEWLINE) == EnterAction.NEWLINE -> KeyStyle.TINT
            else -> k.style
        }
        // pressed, a key goes down onto the board: a little smaller, a little lower, its shadow gone
        val inset = dp(1.1f) * pv
        val sink = dp(0.7f) * pv
        val kr = tmpRect.apply { set(rect.left + inset, rect.top + inset + sink, rect.right - inset, rect.bottom - inset + sink) }
        var fill = when (style) {
            KeyStyle.NORMAL -> Colors.blend(t.surface, look.pressedFace, pv)
            KeyStyle.FUNC, KeyStyle.SOFT -> Colors.blend(t.soft, t.softPressed, pv)
            KeyStyle.ACTION -> if (alternate != null) t.accent else Colors.blend(t.accent, t.accentPressed, pv)
            KeyStyle.TINT -> Colors.blend(t.accentSoft, t.accent, pv * 0.3f)
        }
        // the trackpad: every key but space melts into the same soft surface
        val isSpace = k.fn == Fn.SPACE
        if (tp > 0f && !isSpace) fill = Colors.blend(fill, t.soft, tp)
        if ((style == KeyStyle.NORMAL || style == KeyStyle.ACTION) && look.borders && (tp < 1f || isSpace)) face.shadow(c, kr, r, t, look.paper, (if (isSpace) 1f else 1f - tp) * (1f - pv))
        // at rest, a solid key shows its material; pressed or melting, the plain fill
        val whole = style == KeyStyle.NORMAL && pv < 0.01f && tp < 0.01f
        if (whole) face.fill(c, kr, r, t, look.paper, rect.top, rect.height())
        else if (style == KeyStyle.ACTION && tp < 0.01f && alternate == null && !armed) face.accent(c, kr, r, t, look.paper, fill, rect.top, rect.height())
        else { keyPaint.color = fill; c.drawRoundRect(kr, r, r, keyPaint) }
        if (press != null && alternate == null && !armed) drawInk(c, kr, r, style, press)
        if (!whole && look.paper && style == KeyStyle.NORMAL && tp < 0.01f) face.edge(c, kr, r, t)
        val ink = when (style) {
            KeyStyle.ACTION -> t.onAccent
            KeyStyle.TINT -> t.accent
            KeyStyle.FUNC -> t.inkSoft
            else -> t.ink
        }
        when {
            isSpace -> drawSpace(c, kr, k.label, tp, base = rect, moving = takingSnapshot || (ghost != null && swap.value < 1f))
            alternate != null -> drawFlick(c, kr, flickLabel(k, alternate), look.labels)
            else -> drawKeyContent(c, k, kr, look.labels, ink, if (press != null) tapOf(k) else 1f)
        }
    }

    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var inkShader: android.graphics.RadialGradient? = null
    private var inkFor = 0

    /**
     * 落墨: a drop of ink where the finger landed, spreading into the key and drying as it lifts.
     * The accent's own tint on the modern keys, thinned ink on paper; under a thumb it is hardly
     * seen, and what is left as the thumb goes says which key took the tap.
     */
    private fun drawInk(c: Canvas, r: RectF, radius: Float, style: KeyStyle, p: Press) {
        val a = p.ink.value
        if (a < 0.01f) return
        val t = theme
        val color = when {
            style == KeyStyle.ACTION -> Colors.alpha(t.onAccent, 0x42)
            look.paper -> Colors.alpha(t.ink, if (t.dark) 0x2A else 0x24)
            else -> Colors.alpha(t.accent, if (t.dark) 0x4C else 0x30)
        }
        val sh = inkShader?.takeIf { inkFor == color } ?: android.graphics.RadialGradient(0f, 0f, 1f,
            intArrayOf(color, Colors.fade(color, 0.62f), Colors.alpha(color, 0)), floatArrayOf(0f, 0.55f, 1f), android.graphics.Shader.TileMode.CLAMP)
            .also { inkShader = it; inkFor = color }
        val reach = max(r.width(), r.height()) * (0.55f + 0.75f * p.spread.value)
        shaderMatrix.setScale(reach, reach)
        shaderMatrix.postTranslate(p.x.coerceIn(r.left, r.right), p.y.coerceIn(r.top, r.bottom))
        sh.setLocalMatrix(shaderMatrix)
        inkPaint.shader = sh
        inkPaint.alpha = (255 * a).toInt().coerceIn(0, 255)
        c.drawRoundRect(r, radius, radius, inkPaint)
        inkPaint.shader = null
    }

    private fun shiftOn() = listener?.shiftState()?.on == true

    private fun flickLabel(k: Key, output: Output) =
        if (!mathMode && shiftOn() && k.isLetter) listener?.flickLabel(k, output) ?: output.label else output.label

    fun displayLabel(k: Key): String {
        val m = k.main ?: return k.label ?: ""
        listener?.keyWord(k)?.let { return it }
        val s = k.label ?: m.label
        return if (!mathMode && k.isLetter && shiftOn()) s.uppercase() else s
    }

    /** While a valid flick is armed, the key itself shows exactly what release will type.
     * The preview bubble is optional. Returning to the center restores the ordinary key. */
    private fun drawFlick(c: Canvas, rect: RectF, label: String, alpha: Float) {
        val direction = flick ?: return
        val x = rect.centerX()
        val y = rect.centerY()
        textPaint.color = Colors.fade(theme.onAccent, alpha)
        textPaint.typeface = Ui.medium
        textPaint.textSize = min(sp(Ui.KEY * look.labelScale), rect.height() * 0.62f)
        fitText(label, rect.width() - dp(10f), textPaint)
        if (label.codePointCount(0, label.length) == 1 && !label[0].isLetterOrDigit()) {
            drawByBounds(c, label, x, y, textPaint)
        } else drawText(c, label, x, y, textPaint)
        val d = dp(3f)
        val half = minOf(rect.width(), rect.height()) * 0.15f
        val radius = dp(0.9f)
        keyPaint.color = Colors.fade(theme.onAccent, 0.72f * alpha)
        if (direction == Dir.UP || direction == Dir.DOWN) {
            val cy = if (direction == Dir.UP) rect.top + d else rect.bottom - d
            c.drawRoundRect(x - half, cy - radius, x + half, cy + radius, radius, radius, keyPaint)
        } else {
            val cx = if (direction == Dir.LEFT) rect.left + d else rect.right - d
            c.drawRoundRect(cx - radius, y - half, cx + radius, y + half, radius, radius, keyPaint)
        }
    }

    /** [motion] is how far the icon's little motion after a tap has run (1: at rest). */
    private fun drawKeyContent(c: Canvas, k: Key, rect: RectF, labelAlpha: Float, ink: Int, motion: Float) {
        val cx = rect.centerX()
        val cy = rect.centerY()
        val a = (255 * labelAlpha).toInt()
        textPaint.color = ink
        textPaint.alpha = a
        iconPaint.color = ink
        iconPaint.alpha = a
        val fn = k.fn
        val swipe = bsArmed
        if (fn != null) {
            when {
                fn == Fn.BACKSPACE && swipe != null -> {
                    textPaint.textSize = min(sp(Ui.KEY_WORD), rect.height() * 0.6f)
                    textPaint.typeface = Ui.medium
                    fitText(swipe.label, rect.width() - dp(5f), textPaint)
                    drawText(c, swipe.label, cx, cy, textPaint)
                }
                fn == Fn.SHIFT -> {
                    val st = listener?.shiftState() ?: Shift.OFF
                    if (st.on) { iconPaint.color = theme.accent; iconPaint.alpha = a }
                    Icons.draw(c, "shift", cx, cy, dp(Ui.KEY_ICON), iconPaint, filled = st.on, t = motion)
                    // caps lock: a bar under the arrow
                    if (st == Shift.LOCKED) c.drawRoundRect(cx - dp(6f), cy + dp(12f), cx + dp(6f), cy + dp(13.6f), dp(1f), dp(1f), iconPaint)
                }
                fn == Fn.LOCK -> {
                    if (lockOn) { iconPaint.color = theme.accent; iconPaint.alpha = a }
                    Icons.draw(c, if (lockOn) "lock" else "unlock", cx, cy, dp(Ui.KEY_ICON), iconPaint)
                }
                k.label != null || !Icons.all.containsKey(iconOf(fn)) || (fn == Fn.ENTER && listener?.keyWord(k) != null) -> {
                    val tint = k.style == KeyStyle.TINT
                    val label = k.label ?: listener?.keyWord(k) ?: fn.id
                    word(c, label, rect, if (tint) Ui.medium else Ui.regular)
                }
                else -> Icons.draw(c, iconOf(fn), cx, cy, dp(Ui.KEY_ICON), iconPaint, t = motion)
            }
            return
        }
        // a character key that says in a word what it does just now (分词)
        listener?.keyWord(k)?.let {
            textPaint.color = theme.accent; textPaint.alpha = a
            word(c, it, rect, Ui.medium)
            return
        }
        val label = displayLabel(k)
        val single = label.codePointCount(0, label.length) <= 1
        val mode = look.hintMode
        // 只第一排数字: a key's corner shows its digit only
        // , and . keep their flicks (、 ？) without saying so: two small marks at rest beside space
        val clean = label in CLEAN
        val hints = !clean && (mode == "all" || (mode == "digits" && k.flicks[Dir.UP]?.label?.singleOrNull()?.isDigit() == true))
        val fl = k.flicks
        val up = hints && fl.containsKey(Dir.UP)
        val fourWay = hints && look.showAllHints && mode == "all"
        val down = fourWay && fl.containsKey(Dir.DOWN)
        // Respect both size sliders. On compact keys give upper/lower hints separate bands,
        // then fit the main character between them rather than shrinking only by width.
        val h = rect.height()
        val hintSize = minOf(sp(Ui.HINT * look.hintScale), h * 0.24f, rect.width() * 0.42f)
        val reserve = hintSize + min(dp(4f), h * 0.08f)
        val dir = when {
            up == down -> 0
            up -> 1
            else -> -1
        }
        val labelY = cy + dir * max(dp(2f), reserve - h * 0.25f)
        val maxHeight = when {
            up && down -> h - 2 * reserve
            up || down -> h * 0.54f
            else -> h * 0.78f
        }
        textPaint.typeface = Ui.regular
        textPaint.textSize = sp(
            when {
                mathMode && label.length > 4 -> 12.5f
                mathMode && label.length > 2 -> 15f
                mathMode && label.singleOrNull()?.isDigit() == true -> 21f
                mathMode -> 18f
                single -> Ui.KEY
                else -> 16f
            } * look.labelScale
        )
        textPaint.textSize = min(textPaint.textSize, maxHeight)
        val sides = fourWay && (fl.containsKey(Dir.LEFT) || fl.containsKey(Dir.RIGHT))
        val sideWidth = min(rect.width() * 0.24f, hintSize + dp(3f))
        fitText(label, rect.width() - if (sides) 2 * sideWidth else dp(6f), textPaint)
        if (!mathMode && single && label.isNotEmpty() && !label[0].isLetterOrDigit()) drawByBounds(c, label, cx, labelY, textPaint)
        else drawText(c, label, cx, labelY, textPaint)

        if (!hints || fl.isEmpty()) return
        hintPaint.color = if (k.style == KeyStyle.ACTION) theme.onAccent else theme.hint
        hintPaint.alpha = a
        hintPaint.textSize = hintSize
        hintPaint.typeface = Ui.regular
        if (fourWay) {
            val w = rect.width() - dp(6f)
            fl[Dir.UP]?.let { drawHint(c, flickLabel(k, it), cx, rect.top + hintSize * 0.75f, w, hintSize) }
            fl[Dir.DOWN]?.let { drawHint(c, flickLabel(k, it), cx, rect.bottom - hintSize * 0.75f, w, hintSize) }
            fl[Dir.LEFT]?.let { drawHint(c, flickLabel(k, it), rect.left + sideWidth * 0.55f, cy, sideWidth * 0.8f, hintSize) }
            fl[Dir.RIGHT]?.let { drawHint(c, flickLabel(k, it), rect.right - sideWidth * 0.55f, cy, sideWidth * 0.8f, hintSize) }
        } else fl[Dir.UP]?.let {
            val h = hintLabel(flickLabel(k, it))
            val top = rect.top + reserve - hintSize * 0.5f
            // Thin punctuation needs slightly more ink than digits at this size.
            if (h == "'" || h == "’" || h == "‘" || h == "-" || h == "−" || h == "_") {
                hintPaint.typeface = Ui.medium
                hintPaint.textSize *= 1.12f
            }
            if (it.label == "——") {
                // 破折号: one unbroken stroke, clearly longer than a dash would be
                val right = rect.right - dp(6f)
                CjkMarks.dash(c, right - hintPaint.textSize * 1.3f, right, top, hintPaint)
            } else if (h == "_") {
                // an underscore is where it sits: under the line. Centered like the others it
                // would be one more dash (f and h, or c and v, showed two)
                hintPaint.getTextBounds(h, 0, h.length, bounds)
                val x = rect.right - max(bounds.width().toFloat(), hintPaint.textSize * 0.45f) / 2 - dp(6f)
                c.drawText(h, x + hintPaint.measureText(h) / 2 - bounds.exactCenterX(), baselineFor(top, hintPaint), hintPaint)
            } else if (h.codePointCount(0, h.length) == 1 && !h[0].isLetterOrDigit()) {
                // punctuation: center the ink, not the glyph box (、 and ， sit low in theirs)
                if (hintPaint.typeface === Ui.regular) hintPaint.textSize *= optical(h)
                hintPaint.getTextBounds(h, 0, h.length, bounds)
                val ink = max(bounds.width().toFloat(), hintPaint.textSize * 0.45f)
                drawByBounds(c, h, rect.right - ink / 2 - dp(6f), top, hintPaint)
            } else {
                val w = hintPaint.measureText(h)
                // too long for the corner (arcsin over sin): a dot says there is more
                if (w > rect.width() * 0.5f) c.drawCircle(rect.right - dp(7f), rect.top + dp(7f), dp(1.8f), hintPaint)
                else drawText(c, h, rect.right - w / 2 - dp(6f), top, hintPaint)
            }
        }
    }

    private val opticalSizes = HashMap<String, Float>()
    private var opticalFor: android.graphics.Typeface? = null

    /**
     * How much larger or smaller to draw the mark [s] in a key's corner so that all of them look
     * one size. A font makes ～ @ % as wide as a letter and “ * 、 specks beside them. Measured
     * against a digit, and only part of the way: a small mark stays the smaller one.
     */
    private fun optical(s: String): Float {
        if (opticalFor !== hintPaint.typeface) { opticalSizes.clear(); opticalFor = hintPaint.typeface }
        return opticalSizes.getOrPut(s) {
            hintPaint.getTextBounds("8", 0, 1, bounds)
            val digit = bounds.height().toFloat().coerceAtLeast(1f)
            hintPaint.getTextBounds(s, 0, s.length, bounds)
            val w = bounds.width() / digit; val h = bounds.height() / digit
            val over = max(w / 0.84f, h / 1.06f)
            val span = max(w, h)
            when {
                over > 1f -> Math.pow(over.toDouble(), -0.7).toFloat()
                span in 0.05f..0.64f -> Math.pow(0.64 / span, 0.5).toFloat().coerceAtMost(1.24f)
                else -> 1f
            }
        }
    }

    /** A word on a key, at the size every function key's word has. */
    private fun word(c: Canvas, s: String, rect: RectF, face: android.graphics.Typeface) {
        textPaint.textSize = min(sp(Ui.KEY_WORD * look.labelScale), rect.height() * 0.6f)
        textPaint.typeface = face
        fitText(s, rect.width() - dp(8f), textPaint)
        drawText(c, s, rect.centerX(), rect.centerY(), textPaint)
    }

    private fun drawHint(c: Canvas, value: String, x: Float, y: Float, w: Float, size: Float) {
        val label = hintLabel(value)
        hintPaint.textSize = size
        fitText(label, w, hintPaint)
        if (hintPaint.textSize < size * 0.55f) c.drawCircle(x, y, dp(1.4f), hintPaint)
        else drawText(c, label, x, y, hintPaint)
    }

    /** Shrinks [p]'s text size so [s] fits in [maxW]. */
    private fun fitText(s: String, maxW: Float, p: Paint) {
        val tw = p.measureText(s)
        if (tw > maxW && tw > 0f) p.textSize *= maxW.coerceAtLeast(1f) / tw
    }

    /** Short form of a hint so it stays in the key's corner (—— is shown as one dash). */
    private fun hintLabel(s: String) = if (s == "——") "—" else s

    /** Centers the ink of [s] (not its glyph box) on (x, y): punctuation sits off-center in its box. */
    private fun drawByBounds(c: Canvas, s: String, x: Float, y: Float, p: Paint) {
        p.getTextBounds(s, 0, s.length, bounds)
        // paint is center-aligned, bounds are relative to a left-aligned origin
        c.drawText(s, x + p.measureText(s) / 2 - bounds.exactCenterX(), y - bounds.exactCenterY(), p)
    }

    /** A width-aware threshold shared by feedback, the on-key indicator and release. */
    private fun switchAt(width: Float) = min(dp(24f), width * 0.36f)

    /**
     * The space key: the language's name (swapping when the language changes, sliding while the
     * finger swipes), and 小K before it. [base] is the key's place unpressed ([rect] is where it
     * is drawn now); [moving]: the whole keyboard is sliding (a layout change).
     */
    private fun drawSpace(c: Canvas, rect: RectF, fixedLabel: String?, tp: Float, base: RectF = rect, moving: Boolean = false) {
        var shark = false
        val fontSize = min(sp(13.5f * look.labelScale), rect.height() * 0.5f)
        textPaint.textSize = fontSize
        textPaint.typeface = Ui.regular
        c.save()
        c.clipRect(rect)
        val cx = rect.centerX(); val cy = rect.centerY()
        if (tp > 0f) {
            // the trackpad: where the caret goes, said once, quietly
            textPaint.color = theme.accent
            textPaint.alpha = (255 * tp).toInt()
            iconPaint.color = theme.accent
            iconPaint.alpha = textPaint.alpha
            val arrows = rect.width() >= dp(88f)
            val label = if (rect.width() < dp(116f)) "光标" else "拖动移动光标"
            fitText(label, rect.width() - dp(if (arrows) 48f else 8f), textPaint)
            val half = textPaint.measureText(label) / 2
            drawText(c, label, cx, cy, textPaint)
            if (arrows) {
                Icons.draw(c, "left", cx - half - dp(14f), cy, dp(16f), iconPaint)
                Icons.draw(c, "right", cx + half + dp(14f), cy, dp(16f), iconPaint)
            }
        }
        if (tp < 1f) {
            val fade = 1f - tp
            textPaint.textSize = fontSize
            textPaint.color = theme.inkSoft
            // The service has already changed languages when it requests the outgoing
            // snapshot. Use the label on the old keys, even for the globe-button switch.
            val label = when {
                fixedLabel != null -> fixedLabel
                takingSnapshot -> paintedSpaceLabel.orEmpty()
                else -> listener?.spaceLabel().orEmpty().also { paintedSpaceLabel = it }
            }
            val separator = label == "分隔" || label == "取消分隔"
            if (separator) {
                textPaint.color = theme.accent
                textPaint.typeface = Ui.medium
            }
            val off = spaceOffset.value
            val p = spaceSwap.value
            val old = oldSpaceLabel
            val kay = fixedLabel == null && listener?.kayOnSpace() == true && rect.width() > sharkFace() + dp(28f)
            val faceW = if (kay) sharkFace() + dp(5f) else 0f
            val room = rect.width() - faceW
            fitText(label, room - dp(12f), textPaint)
            val now = Motion.now()
            if (old != null && p < 1f) {
                // the names slide past each other; 小K glides from before the one to before the other
                fitText(old, room - dp(12f), textPaint)
                val og = if (kay) sharkGeometry(rect, old, 0f) else null
                val ng = if (kay) sharkGeometry(rect, label, 0f) else null
                textPaint.alpha = (255 * (1 - p) * fade).toInt()
                drawText(c, old, (og?.labelX ?: cx) + spaceSwapDir * p * rect.width() * 0.5f, cy, textPaint)
                textPaint.alpha = (255 * p * fade).toInt()
                drawText(c, label, (ng?.labelX ?: cx) - spaceSwapDir * (1 - p) * rect.width() * 0.5f, cy, textPaint)
                if (og != null && ng != null) {
                    shark = true
                    placeShark(c, rect, base, og.sharkX + (ng.sharkX - og.sharkX) * p, cx, (255 * fade).toInt(), moving, now)
                }
            } else {
                textPaint.alpha = (255 * fade * (1 - min(1f, abs(off) / rect.width()) * 0.5f)).toInt()
                if (kay) {
                    shark = true
                    val geo = sharkGeometry(rect, label, off)
                    // a nibble nudges the name
                    val push = if (listener?.kayShy() == true) 0f else SharkLife.push(now) * Shark.cellFor(geo.size)
                    drawText(c, label, geo.labelX + push, cy, textPaint)
                    placeShark(c, rect, base, geo.sharkX, cx + off, textPaint.alpha, moving, now)
                } else drawText(c, label, cx + off, cy, textPaint)
                if (mode == Mode.SPACE_SWIPE && abs(off) > dp(4f)) {
                    // The newly exposed side shows the swipe direction. The fill switches on
                    // at precisely the same distance as the haptic and the language change.
                    val threshold = switchAt(base.width())
                    val armed = abs(off) >= threshold
                    val x = if (off > 0) rect.left + dp(15f) else rect.right - dp(15f)
                    if (armed) {
                        keyPaint.color = Colors.fade(theme.accent, fade)
                        c.drawCircle(x, cy, dp(10f), keyPaint)
                    }
                    iconPaint.color = Colors.fade(if (armed) theme.onAccent else theme.accent, fade)
                    Icons.draw(c, if (off > 0) "right" else "left", x, cy, dp(15f), iconPaint)
                } else if (fixedLabel == null && !separator && label.isNotEmpty() && look.hintMode == "all" &&
                    (spaceSwipeOverride ?: prefs.spaceSwipe) == SpaceSwipe.LANGUAGE &&
                    room - textPaint.measureText(label) - 2 * abs(off) >= dp(54f)) {
                    // Pairs of quiet chevrons are reserved for a space key that actually slides.
                    iconPaint.color = Colors.fade(theme.hint, fade * 0.60f)
                    c.save(); c.rotate(90f, cx, cy)
                    val edge = rect.width() / 2 - dp(14f)
                    Icons.draw(c, "chevron", cx, cy + edge, dp(17f), iconPaint)
                    c.rotate(180f, cx, cy)
                    Icons.draw(c, "chevron", cx, cy + edge, dp(17f), iconPaint)
                    c.restore()
                }
            }
        }
        c.restore()
        if (!shark) sharkLayer(false)
    }

    // ---- 小K on the space key ----

    private class SharkGeo(val size: Float, val sharkX: Float, val labelX: Float)

    private fun sharkFace() = dp(17f) * look.labelScale

    private fun sharkGeometry(rect: RectF, label: String, off: Float): SharkGeo {
        val face = sharkFace()
        val gap = dp(5f)
        val cx = rect.centerX() + off
        val start = cx - (face + gap + textPaint.measureText(label)) / 2
        return SharkGeo(face * 0.9f, start + face / 2, cx + (face + gap) / 2)
    }

    /** Where 小K is drawn this frame, and whether the keyboard draws it or its own layer does. */
    private val SHY = Shark.Pose(Shark.Face.COVER)
    private val LOOK_LEFT = Shark.Pose(look = -1)
    private val LOOK_RIGHT = Shark.Pose(look = 1)
    private val sharkRect = RectF()
    private val sharkBase = RectF()
    private var sharkX = 0f
    private var sharkSubX = 0f
    private var sharkAlpha = 255
    private var lastPush = 0

    private fun placeShark(c: Canvas, rect: RectF, base: RectF, x: Float, subX: Float, alpha: Int, moving: Boolean, now: Long) {
        sharkRect.set(rect); sharkBase.set(base); sharkX = x; sharkSubX = subX; sharkAlpha = alpha
        // calm or pressed or swiped, it is drawn by its own small layer over the key (its frames then
        // repaint the space key alone); while the whole keyboard slides, here, so it slides along
        if (moving || parent !is android.widget.FrameLayout) {
            val wait = drawShark(c, now)
            if (wait >= 0L && !moving) invalidateIn(wait)
            sharkLayer(false)
        } else sharkLayer(true)
    }

    /** Milliseconds to the next change, zero for next frame, negative for no timer. */
    private fun drawShark(c: Canvas, now: Long): Long {
        val rect = sharkRect
        val gesture = when {
            listener?.kayShy() == true -> SHY
            mode != Mode.SPACE_SWIPE -> null
            spaceOffset.value < 0f -> LOOK_LEFT
            else -> LOOK_RIGHT
        }
        if (gesture != null) {
            Shark.drawCrisp(c, sharkX, rect.centerY(), sharkFace() * 0.9f, gesture, alpha = sharkAlpha)
            return -1L
        }
        val wait = Shark.drawLive(c, sharkX, rect.centerY(), sharkFace() * 0.9f, alpha = sharkAlpha, still = true)
        val words = SharkLife.saying(now) ?: return wait
        val show = SharkLife.sayingShown(now)
        hintPaint.color = theme.hint
        hintPaint.typeface = Ui.regular
        hintPaint.textSize = sp(Ui.HINT * look.hintScale * look.saySize)
        hintPaint.alpha = (sharkAlpha * 0.7f * show).toInt()
        fitText(words, rect.width() - dp(12f), hintPaint)
        drawText(c, words, sharkSubX, rect.bottom - dp(4f) - hintPaint.textSize * 0.6f, hintPaint)
        // fading in or out: a few steps, not every frame
        return if (show < 1f) (if (wait == 0L) 0L else minOf(wait, SharkLife.FADE_STEP_MS)) else wait
    }

    /**
     * The shark's own layer: a view the size of the space key over it, in the keyboard's parent.
     * Its frames invalidate it alone; the keyboard repaints only when a nibble nudges the name.
     * It stays in place once added: when the keyboard draws the shark itself, the layer draws
     * nothing (showing or hiding a view takes a frame more, and the two would not agree).
     */
    private inner class SharkLayer : View(context) {
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO; isClickable = false; isFocusable = false }
        var on = false
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent) = false
        private val tick = Runnable { invalidate() }
        override fun onDraw(c: Canvas) {
            removeCallbacks(tick)
            if (!on) return
            val now = Motion.now()
            c.save(); c.translate(-sharkBase.left, -sharkBase.top)
            c.clipRect(sharkRect)
            val wait = drawShark(c, now)
            c.restore()
            if (wait < 0L) return
            if (wait == 0L) postInvalidateOnAnimation() else postDelayed(tick, wait)
            val push = SharkLife.push(now)
            if (push != lastPush) { lastPush = push; this@KeyboardView.invalidate() }
        }
    }
    private var layer: SharkLayer? = null

    private fun sharkLayer(show: Boolean) {
        val l = layer
        val host = parent as? android.widget.FrameLayout
        if (!show || host == null || sharkBase.isEmpty) {
            if (l != null && l.on) { l.on = false; l.invalidate() }
            return
        }
        val layer = l ?: SharkLayer().also { layer = it }
        val w = sharkBase.width().toInt() + 1; val h = sharkBase.height().toInt() + 1
        if (layer.parent !== host) {
            // the hierarchy is not changed while drawing
            handler.post {
                if (layer.parent !== parent && parent is android.widget.FrameLayout) {
                    (layer.parent as? android.view.ViewGroup)?.removeView(layer)
                    (parent as android.widget.FrameLayout).addView(layer, android.widget.FrameLayout.LayoutParams(w, h))
                    invalidate()
                }
            }
            return
        }
        val lp = layer.layoutParams
        if (lp.width != w || lp.height != h) { lp.width = w; lp.height = h; handler.post { layer.layoutParams = lp } }
        val tx = left + translationX + sharkBase.left; val ty = top + translationY + sharkBase.top
        if (layer.translationX != tx) layer.translationX = tx
        if (layer.translationY != ty) layer.translationY = ty
        if (layer.alpha != alpha) layer.alpha = alpha
        if (layer.visibility != VISIBLE) layer.visibility = VISIBLE
        layer.on = true
        layer.invalidate()
    }

    /** 小K felt something (a key, a pat): only the shark is painted again, not the keys around it. */
    fun sharkChanged() {
        val l = layer
        if (l != null && l.on && l.parent === parent) l.invalidate() else if (listener?.kayOnSpace() == true) invalidate()
    }

    // ---- touch --------------------------------------------------------------------------

    private enum class Mode { NONE, PRESS, POPUP, CURSOR, SPACE_SWIPE, BS_GESTURE, BS_REPEAT, CANCELLED }

    private companion object {
        /** How long a function key's icon motion runs. */
        const val KEY_TAP_MS = 320L
        /** A drag that takes longer than this to go far is a change of mind, not a flick. */
        const val SLOW_DRAG_MS = 450L
        /** Marks whose key shows nothing but the mark. */
        val CLEAN = setOf("，", "。", ",", ".", "…", "……")
    }

    private var downTime = 0L
    private var mode = Mode.NONE
    private var active: Key? = null
    private var activeRect: RectF? = null
    private var pointerId = -1
    private var downX = 0f
    private var downY = 0f
    private var flick: Dir? = null
    private var cursorMode = false
    private var cursorAccX = 0f
    private var cursorAccY = 0f
    private var lastX = 0f
    private var lastY = 0f

    private val longPressRunnable = Runnable { onLongPress() }
    private val repeatRunnable = object : Runnable {
        override fun run() {
            // only while the key is still held on an attached view: deleting can rebuild the panel,
            // and a view that is taken off and put back never hears the finger lift
            if (mode != Mode.BS_REPEAT || active == null || !isAttachedToWindow) return
            listener?.onBackspaceRepeat()
            if (mode == Mode.BS_REPEAT && isAttachedToWindow) handler.postDelayed(this, prefs.backspaceRepeatMs.toLong())
        }
    }

    /** A letter key, whose taps are learned and read against where they land. */
    private fun learnable(k: Key) = k.fn == null && k.main?.text?.let { it.length == 1 && it[0].isLetter() } == true

    private val center = FloatArray(2)

    /** Only available synchronously while delivering this tap. No coordinates leave the view. */
    internal var edgeAlternative: Char? = null
        private set

    internal var otherEdge: Char? = null
        private set
    internal var edgeCosts = 0
        private set
    internal var edgeWeight = 0
        private set

    private fun edgeKey(active: Key): Char? {
        otherEdge = null
        edgeWeight = 0
        val model = touch ?: return null
        val hit = activeRect ?: return null
        if (!learnTaps || !learnable(active) || hit.width() <= 0 || hit.height() <= 0) return null
        model.center(active.main!!.text, hit, center)
        val dx = (downX - center[0]) / hit.width()
        val dy = (downY - center[1]) / hit.height()
        if (maxOf(abs(dx), abs(dy)) < 0.30f) return null
        var distance = (dx * dx + dy * dy + 0.65f).coerceAtMost(0.95f)
        var alternative: Char? = null
        var secondDistance = distance
        var nearIndex = -1
        var otherIndex = -1
        for (i in keys.indices) {
            val k = keys[i]
            if (k === active || !learnable(k)) continue
            val r = rects[i]
            if (abs(r.centerY() - downY) > hit.height() * 1.4f || abs(r.centerX() - downX) > hit.width() * 1.4f) continue
            model.center(k.main!!.text, r, center)
            val x = (downX - center[0]) / hit.width()
            val y = (downY - center[1]) / hit.height()
            val d = x * x + y * y
            if (d < distance) {
                secondDistance = distance
                otherIndex = nearIndex
                nearIndex = i
                otherEdge = alternative
                distance = d
                alternative = k.main.text.single()
            } else if (d < secondDistance) {
                secondDistance = d
                otherIndex = i
                otherEdge = k.main.text.single()
            }
        }
        if (alternative != null) {
            val delta = distance - dx * dx - dy * dy
            edgeWeight = when {
                delta < .09f -> 6
                delta < .26f -> 4
                delta < .44f -> 3
                else -> 2
            }
            if (secondDistance > distance + .35f) otherEdge = null
            val a = model.cost(hit, rects[nearIndex], downX, downY)
            val b = if (otherEdge != null) model.cost(hit, rects[otherIndex], downX, downY) else 46
            edgeCosts = (a + 1) or ((b + 1) shl 8)
        }
        return alternative
    }

    private fun keyAt(x: Float, y: Float): Int {
        val on = under(x, y)
        if (on < 0 || !learnable(keys[on])) return on
        val learned = adapted(on, x, y)
        val odds = listener?.nextLetters() ?: return learned
        return likelier(learned, x, y, odds)
    }

    /** 智能落点: [own], or the letter beside it that explains the tap better ([TapReader]). */
    private fun likelier(own: Int, x: Float, y: Float, odds: LetterOdds): Int {
        val r = rects[own]
        val w = r.width() + gap; val h = r.height() + rowGap
        if (TapReader.certain((x - r.centerX()) / w, (y - r.centerY()) / h)) return own
        var best = own; var top = Float.NEGATIVE_INFINITY
        for (i in rects.indices) {
            val k = keys[i]
            val q = rects[i]
            if (!learnable(k) || (i != own && !TapReader.reaches((x - q.centerX()) / w, (y - q.centerY()) / h))) continue
            center[0] = q.centerX(); center[1] = q.centerY()
            if (learnTaps) touch?.center(k.main!!.text, q, center)
            val s = TapReader.score((x - center[0]) / w, (y - center[1]) / h, odds.of(k.main!!.text[0]))
            if (s > top) { top = s; best = i }
        }
        return best
    }

    /** The key at ([x], [y]) by the shapes alone, or the nearest one to a tap in the gaps; -1 when none is near. */
    private fun under(x: Float, y: Float): Int {
        for (i in rects.indices) if (rects[i].contains(x, y)) return i
        // fall back to the nearest key so taps in the gaps still count
        var best = -1
        var bd = Float.MAX_VALUE
        for (i in rects.indices) {
            val r = rects[i]
            val dx = max(0f, max(r.left - x, x - r.right))
            val dy = max(0f, max(r.top - y, y - r.bottom))
            val d = dx * dx + dy * dy
            if (d < bd) { bd = d; best = i }
        }
        return if (best >= 0 && abs(rects[best].centerY() - y) < keyH) best else -1
    }

    /**
     * The key a tap inside [hit] is read as: of [hit] and its neighbours in the same row, the one
     * whose learned center is nearest across, in key widths. A neighbour only wins near the shared
     * edge (within [TouchModel.MAX_SHIFT] of a key width), and before anything is learned every
     * center is the key's own, so taps are read exactly by the key shapes.
     */
    private fun adapted(hit: Int, x: Float, y: Float): Int {
        if (!learnTaps) return hit
        val model = touch ?: return hit
        if (!learnable(keys[hit])) return hit
        val row = rects[hit]
        var best = hit; var bd = Float.MAX_VALUE
        for (i in rects.indices) {
            val r = rects[i]
            if (i != hit) {
                if (!learnable(keys[i]) || abs(r.centerY() - row.centerY()) > row.height() / 2) continue
                val m = r.width() * TouchModel.MAX_SHIFT
                if (x < r.left - m || x > r.right + m) continue
            }
            model.center(keys[i].main!!.text, r, center)
            val d = abs(x - center[0]) / r.width()
            if (d < bd) { bd = d; best = i }
        }
        return best
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> start(e, 0)
            MotionEvent.ACTION_POINTER_DOWN -> {
                // fast typing: a second finger finishes the first key as a tap (and ends a repeat)
                if (mode == Mode.PRESS) finish(commit = true) else if (mode != Mode.NONE) finish(commit = false)
                start(e, e.actionIndex)
            }
            MotionEvent.ACTION_MOVE -> {
                val i = e.findPointerIndex(pointerId)
                if (i >= 0) move(e.getX(i), e.getY(i))
            }
            MotionEvent.ACTION_POINTER_UP -> if (e.getPointerId(e.actionIndex) == pointerId) finish(commit = true)
            MotionEvent.ACTION_UP -> finish(commit = true)
            MotionEvent.ACTION_CANCEL -> finish(commit = false)
        }
        return true
    }

    private fun start(e: MotionEvent, index: Int) {
        // A fast typist should never have to wait for the incoming keys to settle.
        finishSwap()
        spaceSwap.set(1f)
        val x = e.getX(index)
        val y = e.getY(index)
        if (learnTaps) touch?.board(width, resources.displayMetrics.density)
        val hit = keyAt(x, y)
        if (hit < 0) return
        val k = keys[hit]
        touch?.let { m ->
            val now = SystemClock.uptimeMillis()
            if (!learnTaps) {} else if (k.fn == Fn.BACKSPACE) m.undone(now) else if (learnable(k)) m.tapped(k.main!!.text, rects[hit], x, y, now)
        }
        pointerId = e.getPointerId(index)
        active = k
        activeRect = rects[hit]
        downX = x; downY = y; lastX = x; lastY = y
        downTime = SystemClock.uptimeMillis()
        flick = null
        mode = Mode.PRESS
        val press = presses.getOrPut(k) { Press(layerFor(k, rects[hit])) }
        press.x = x; press.y = y
        press.down.animateTo(1f, dur(Motion.PRESS))
        if (Motion.on(prefs)) { press.spread.set(0f); press.spread.animateTo(1f, dur(Motion.INK), Motion.ENTER); press.ink.set(1f) }
        repaint(press)
        edgeAlternative = edgeKey(k)
        try { listener?.onPress(k) }
        finally { edgeAlternative = null; otherEdge = null; edgeWeight = 0; edgeCosts = 0 }
        if (k.main != null && prefs.keyPreview) overlay?.showPreview(previewRect(rects[hit]), displayLabel(k), null)
        val delay = LongPress.delay(if (k.fn == Fn.BACKSPACE) 420 else prefs.longPressMs)
        handler.postDelayed(longPressRunnable, delay)
    }

    private fun previewRect(r: RectF): RectF {
        locateIn(overlay)
        val w = max(r.width() * 1.12f, dp(48f))
        val h = keyH * 1.15f
        // the bubbles of q and p stay whole: pushed in from the edge instead of cut by it
        val edge = dp(3f)
        val left = (r.centerX() + layerOffset[0] - w / 2).coerceIn(edge, max(edge, layerOffset[0] + width - w - edge))
        val top = r.top + layerOffset[1] - h - dp(6f)
        return RectF(left, top, left + w, top + h)
    }

    private fun move(x: Float, y: Float) {
        val k = active ?: return
        val dx = x - downX
        val dy = y - downY
        val threshold = dp(prefs.flickDp)
        when (mode) {
            Mode.POPUP -> {
                locateIn(overlay)
                overlay?.moveSelection(x + layerOffset[0], y + layerOffset[1])
            }
            Mode.CURSOR -> {
                val step = dp(prefs.cursorStepDp)
                cursorAccX += x - lastX
                cursorAccY += y - lastY
                val sx = (cursorAccX / step).toInt()
                val sy = (cursorAccY / (step * 3.5f)).toInt()
                if (sx != 0 || sy != 0) {
                    listener?.onCursorMove(sx, sy)
                    cursorAccX -= sx * step
                    cursorAccY -= sy * step * 3.5f
                }
            }
            Mode.SPACE_SWIPE -> {
                val w = activeRect?.width() ?: width.toFloat()
                val prev = spaceOffset.value
                val next = (dx * 0.7f).coerceIn(-w * 0.45f, w * 0.45f)
                val threshold = switchAt(w)
                if (abs(prev) < threshold && abs(next) >= threshold) listener?.onFeedback(Feel.GESTURE)
                spaceOffset.drag(next)
                invalidate()
            }
            Mode.BS_GESTURE -> {
                val armed = when {
                    dy < -threshold && abs(dy) > abs(dx) -> BackspaceSwipe.CLEAR
                    dy > threshold && abs(dy) > abs(dx) -> BackspaceSwipe.UNDO
                    else -> null
                }
                if (armed != bsArmed) {
                    bsArmed = armed
                    if (armed != null) listener?.onFeedback(Feel.GESTURE)
                    repaint(presses[k])
                }
            }
            Mode.BS_REPEAT, Mode.CANCELLED, Mode.NONE -> {}
            Mode.PRESS -> {
                // 误触: a flick is quick, however long it is. Only a slow drag far away (the finger
                // wandering off to say "never mind") cancels the key.
                val w = activeRect?.width() ?: threshold
                val held = SystemClock.uptimeMillis() - downTime
                if (prefs.dragCancel && k.fn != Fn.SPACE && k.fn != Fn.BACKSPACE && held > SLOW_DRAG_MS &&
                    hypot(dx, dy) > max(threshold * 4f, w * 2.2f)) {
                    mode = Mode.CANCELLED
                    flick = null
                    overlay?.hidePreview()
                    lift(k)
                    listener?.onFeedback(Feel.CANCEL)
                    return
                }
                if (hypot(dx, dy) < threshold) {
                    if (flick != null) {
                        flick = null
                        repaint(presses[k])
                        if (k.main != null && prefs.keyPreview) overlay?.showPreview(previewRect(activeRect!!), displayLabel(k), null)
                    }
                } else {
                    handler.removeCallbacks(longPressRunnable)
                    when {
                        k.fn == Fn.SPACE && abs(dx) > abs(dy) -> when (spaceSwipeOverride ?: prefs.spaceSwipe) {
                            SpaceSwipe.LANGUAGE -> { mode = Mode.SPACE_SWIPE; move(x, y); return }
                            SpaceSwipe.CURSOR -> { enterCursor(); lastX = downX; move(x, y); return }
                            SpaceSwipe.NONE -> {}
                        }
                        k.fn == Fn.BACKSPACE && prefs.backspaceSwipe -> { mode = Mode.BS_GESTURE; move(x, y); return }
                        k.main != null -> {
                            val d = if (abs(dx) > abs(dy)) (if (dx > 0) Dir.RIGHT else Dir.LEFT) else (if (dy > 0) Dir.DOWN else Dir.UP)
                            if (d != flick) {
                                flick = d
                                repaint(presses[k])
                                val out = k.flicks[d]
                                if (prefs.keyPreview) overlay?.showPreview(previewRect(activeRect!!),
                                    out?.let { flickLabel(k, it) } ?: displayLabel(k), if (out != null) d else null)
                            }
                        }
                    }
                }
            }
        }
        lastX = x; lastY = y
    }

    private fun enterCursor() {
        mode = Mode.CURSOR
        cursorMode = true
        cursorAccX = 0f; cursorAccY = 0f
        overlay?.hidePreview()
        trackpad.animateTo(1f, dur(Motion.SWAP), Motion.ENTER)
        listener?.onCursorMode(true)
        invalidate()
    }

    private fun onLongPress() {
        val k = active ?: return
        if (mode != Mode.PRESS) return
        when {
            k.fn == Fn.SPACE -> if (prefs.spaceHoldMovesCaret) enterCursor()
            k.fn == Fn.BACKSPACE -> {
                mode = Mode.BS_REPEAT
                listener?.onBackspaceRepeat()
                handler.postDelayed(repeatRunnable, prefs.backspaceRepeatMs.toLong())
            }
            else -> {
                val opts = listener?.longOptionRows(k).orEmpty().filter { it.isNotEmpty() }
                if (opts.isEmpty()) return
                mode = Mode.POPUP
                overlay?.hidePreview()
                locateIn(overlay)
                overlay?.showOptionRows(onLayer(activeRect!!), keyH, opts, lastX + layerOffset[0], selectFirst = k.fn == null)
                if (k.fn == Fn.LANGUAGE) overlay?.finishMenu(this) { listener?.onOption(k, it) }
                listener?.onFeedback(Feel.POPUP)
            }
        }
    }

    private fun finish(commit: Boolean) {
        handler.removeCallbacks(longPressRunnable)
        handler.removeCallbacks(repeatRunnable)
        val k = active
        if (k != null) lift(k)
        overlay?.hidePreview()
        // held much longer than a tap without anything to pick: treated as a change of mind
        val heldTooLong = prefs.holdCancelMs > 0 && SystemClock.uptimeMillis() - downTime > prefs.holdCancelMs
        if (k != null && commit) when (mode) {
            Mode.PRESS -> if (!heldTooLong || flick != null) {
                val fl = flick
                val main = k.main
                if (main != null) {
                    if (fl == null) edgeAlternative = edgeKey(k)
                    try { listener?.onOutput(k, if (fl != null) k.flicks[fl] ?: main else main) }
                    finally { edgeAlternative = null; otherEdge = null; edgeWeight = 0; edgeCosts = 0 }
                } else { tapped(k); listener?.onFunction(k) }
            }
            Mode.POPUP -> {
                val popup = overlay
                if (k.fn == null) popup?.selected()?.let { listener?.onOption(k, it) }
                else if (k.fn == Fn.LANGUAGE) popup?.endLanguageHold(this)
                else popup?.finishMenu(this) { listener?.onOption(k, it) }
            }
            Mode.SPACE_SWIPE -> {
                val off = spaceOffset.value
                if (abs(off) >= switchAt(activeRect?.width() ?: width.toFloat())) {
                    val dir = if (off < 0) 1 else -1
                    oldSpaceLabel = listener?.spaceLabel()
                    val nl = listener?.onSwitchLanguage(dir)
                    if (nl != null) {
                        // The space label already travels with the whole keyboard when a
                        // snapshot is available. Only animate it separately on a fixed layout.
                        if (ghost == null) {
                            spaceSwapDir = if (off < 0) -1 else 1
                            spaceSwap.set(0f)
                            spaceSwap.animateTo(1f, dur(240), Motion.MOVE)
                        }
                        spaceOffset.snap(0f)
                    }
                }
            }
            Mode.BS_GESTURE -> bsArmed?.let { listener?.onBackspaceGesture(it) }
            else -> {}
        }
        listener?.onRelease()
        bsArmed = null
        if (mode == Mode.POPUP && !commit) overlay?.dismissMenu(this)
        if (mode == Mode.POPUP && (!commit || k?.fn == null)) overlay?.hideOptions()
        // the label springs home from wherever the finger left it
        spaceOffset.enabled = Motion.on(prefs)
        if (spaceOffset.value != 0f) spaceOffset.animateTo(0f)
        val board = cursorMode || k?.fn == Fn.SPACE
        if (cursorMode) {
            cursorMode = false
            trackpad.animateTo(0f, dur(Motion.RELEASE), Motion.ENTER)
            listener?.onCursorMode(false)
        }
        mode = Mode.NONE
        active = null
        activeRect = null
        pointerId = -1
        // a key's way back up is its own layer's business; space and the trackpad are the board's
        if (board || k == null) invalidate() else repaint(presses[k])
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        listener?.onRelease()
        // gone with the keyboard (removed from the parent along with it, or hidden till it is back)
        layer?.visibility = GONE
        touch?.save()
        ghost?.recycle(); ghost = null
        spare?.recycle(); spare = null
        paintedSpaceLabel = null
        if (mode != Mode.NONE) finish(commit = false)
        dropPresses()
        handler.removeCallbacksAndMessages(null)
    }
}
