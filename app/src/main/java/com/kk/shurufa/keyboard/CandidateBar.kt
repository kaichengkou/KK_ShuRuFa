package com.kk.shurufa.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.OverScroller
import com.kk.shurufa.Prefs
import com.kk.shurufa.Tool
import kotlin.math.abs
import kotlin.math.max

/**
 * The strip above the keys: the toolbar when idle, pinyin and candidates while composing,
 * associations after a word, a paste chip after copying, the number keyboard's bar, or a
 * status line.
 */
@SuppressLint("ViewConstructor")
class CandidateBar(context: Context, prefs: Prefs) : KbView(context, prefs) {

    interface Listener {
        fun onTool(tool: Tool)
        fun onCandidate(index: Int)
        fun canRevise(word: String): Boolean = false
        fun onRevise(word: String, from: Int, to: Int) {}
        fun onExpand()
        /** The candidate row was scrolled near the end of what it has: fetch more if there are. */
        fun onMoreCandidates() {}
        fun onMathFormat(format: String)
        fun onResultChip(text: String)
        /** 大写金额: the chip offering [number] written out as [words] was tapped. */
        fun onMoneyChip(number: String, words: String) {}
        fun onClipChip(text: String) {}
        fun onNumMode(mode: String) {}
        fun onDismissSuggestions() {}
        fun candidateOptions(index: Int): List<Output> = emptyList()
        fun onCandidateOption(index: Int, option: Output) {}
        /** The pinyin line was tapped at character [index] of the preedit. */
        fun onPreeditTap(index: Int) {}
        /** In pinyin editing, the caret was moved to [pos] (a position in the typed letters). */
        fun onEditCaret(pos: Int) {}
        fun onEditDone() {}
        /** The action button of an open query (执行) was tapped. */
        fun onQueryAction() {}
        /** The status line was tapped (it offered an action, like 重试). */
        fun onMessageTap() {}
        /** [Feel.PRESS] when a candidate, chip or button is touched, [Feel.POPUP] when a menu opens. */
        fun onFeedback(kind: Feel) {}
        /** 小K was held (摸摸头). */
        fun onKayPat() {}
        /** The greeting's 接着聊 ("chat"), or 已阅 / a tap anywhere else on it ("seen"). */
        fun onGreeting(action: String) {}
    }

    var listener: Listener? = null
    var overlay: PopupOverlay? = null

    /** Toolbar button whose panel is open: it sits on the sliding accent indicator. */
    var activeTool: Tool? = null
        set(v) {
            if (field == v) return
            val from = field?.let { tools.indexOf(it) } ?: -1
            val to = v?.let { tools.indexOf(it) } ?: -1
            field = v
            indicator.enabled = Motion.on(prefs)
            when {
                to < 0 -> indicatorAlpha.animateTo(0f, dur(Motion.POP_OUT), Motion.EXIT)
                from < 0 || indicatorAlpha.value < 0.05f -> { indicator.snap(to.toFloat()); indicatorAlpha.animateTo(1f, dur(Motion.POP_IN), Motion.ENTER) }
                else -> { indicator.animateTo(to.toFloat()); indicatorAlpha.animateTo(1f, dur(Motion.POP_IN)) }
            }
            invalidate()
        }

    enum class Mode { TOOLBAR, CANDIDATES, PREDICTIONS, CLIP, MATH, MESSAGE, EDIT, QUERY, GREETING }

    /** When set, vertical drags on the toolbar resize the open panel (phase 0 start, 1 move, 2 end). */
    var onVerticalDrag: ((phase: Int, rawY: Float, velocityY: Float) -> Unit)? = null

    var mode = Mode.TOOLBAR
        private set
    /** The candidate grid is open: the arrow at the end of the row points up. */
    var expanded = false
        set(v) { if (field != v) { field = v; invalidate() } }

    private var editInput = ""
    private var editPreview = ""
    private var editTextEnd = 0f
    private var editCaret = 0
    private var editGaps: Set<Int> = emptySet()
    private val editPos = mutableListOf<Float>()   // x of each caret position 0..len
    private val editGlyphX = mutableListOf<Float>()

    private var preedit = ""
    private var caret = -1          // caret position in the preedit, -1 when at the end
    private var candidates: List<String> = emptyList()
    private var markedCandidate = -1
    private var markedCharacter = -1
    // Positions live in the row's coordinates. Drawing, touch and TalkBack share the same cells.
    // Retain only geometry between lists, never the text of the previous composition.
    private class Cell {
        val bounds = RectF()
        var wordLeft = 0f
        var wordWidth = 0f
        var noteWidth = 0f
        var badge = false
    }
    private val cells = ArrayList<Cell>()
    private var candCount = 0
    private var measuredSize = 0f
    private var measuredNoteSize = 0f
    private var measuredFace: android.graphics.Typeface? = null

    /** A new page only needs measurements for the words appended to the strip. */
    private fun measureCandidates(size: Float, noteSize: Float) {
        if (measuredSize != size || measuredNoteSize != noteSize || measuredFace !== Ui.regular) {
            candCount = 0
            measuredSize = size; measuredNoteSize = noteSize; measuredFace = Ui.regular
        }
        if (candCount == candidates.size) return
        val top = dp(if (mode == Mode.CANDIDATES) 18f else 16f)
        var x = if (candCount == 0) dp(4f) else cells[candCount - 1].bounds.right
        tp.typeface = Ui.regular
        tp.textSize = size
        for (i in candCount until candidates.size) {
            if (cells.size == i) cells.add(Cell())
            val cell = cells[i]
            cell.wordWidth = tp.measureText(candidates[i])
            var w = cell.wordWidth + dp(24f)
            val note = notes.getOrNull(i).orEmpty()
            cell.badge = note.isNotEmpty() && (sourceName(note) != null || isCorrection(note))
            if (note.isNotEmpty()) {
                tp.textSize = noteSize
                cell.noteWidth = tp.measureText(note)
                tp.textSize = size
                w += cell.noteWidth + dp(if (cell.badge) 12f else 5f)
            }
            val right = x + max(w, dp(44f))
            cell.bounds.set(x, top, right, height - dp(3f))
            x = right
        }
        candCount = candidates.size
        contentW = x + dp(4f)
    }

    /** Index of the first cell whose right edge is beyond [x], or candCount. */
    private fun firstAfter(x: Float): Int {
        var low = 0
        var high = candCount
        while (low < high) {
            val mid = (low + high) ushr 1
            if (cells[mid].bounds.right > x) high = mid else low = mid + 1
        }
        return low
    }
    private var notes: List<String> = emptyList()
    private var predictionLabel = ""
    private var mathFormat = "uni"
    private var simpleNum = false
    private var resultChip: String? = null
    private var clipText = ""
    private var clipCopy = 0
    private var clipKind = ""
    private var message = ""

    /** The user's toolbar (settings → 工具栏); 快捷面板 is always last. */
    private val tools: List<Tool> get() {
        // parsed again only when the setting changed (it is read on every frame of the toolbar)
        val raw = prefs.sp.getString(Prefs.TOOLBAR_ITEMS, null)
        if (raw != toolsFor || toolsCache == null) { toolsFor = raw; toolsCache = prefs.toolbar + Tool.QUICK }
        return toolsCache!!
    }
    private var toolsFor: String? = null
    private var toolsCache: List<Tool>? = null

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ellipsizer = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG)

    private val fade = Tween(1f)
    private val indicator = Spring(0f, stiffness = 1000f, dampingRatio = 0.72f)
    private val indicatorAlpha = Tween(0f)
    private var scrollX0 = 0f
    private val scroller = OverScroller(context)
    private val hits = Hits()
    private val preeditRect = RectF()
    private var preeditLeft = 0f
    private var preeditRight = 0f
    private var preeditCursor = 0f
    private var headerSize = 0f
    private var clippedLabel: String? = null
    /** The toolbar button last tapped, and how far its motion has run. */
    private var tappedTool: Tool? = null
    private val tapT = Tween(1f)
    private var contentW = 0f
    private val handler = Handler(Looper.getMainLooper())

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), dp(HEIGHT_DP).toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (mode != Mode.CANDIDATES && mode != Mode.PREDICTIONS) return
        cancelCandidateTouch()
        scroller.forceFinished(true)
        scrollX0 = scrollX0.coerceIn(0f, scrollMax)
        if (h != oldh) candCount = 0
        preeditRect.setEmpty()
        clippedLabel = null
        hits.clear()
        rowReaderDirty = true
    }

    private fun switchTo(m: Mode) {
        if (m != Mode.TOOLBAR) dismissUndo()
        if (m != mode) {
            cancelCandidateTouch()
            hits.clear()
            if (m != Mode.PREDICTIONS && (mode == Mode.CANDIDATES || mode == Mode.PREDICTIONS)) {
                resetRow()
                candidates = emptyList(); notes = emptyList(); preedit = ""; predictionLabel = ""
            }
            swap()
        }
        mode = m
        invalidate()
        if (m == Mode.PREDICTIONS) rowReaderDirty = true else readerChanged()
    }

    /**
     * One line of the bar gives way to another. The new one is half there at once: this happens at
     * every word, and a start from nothing would blink an empty bar each time.
     */
    private fun swap() { if (Motion.on(prefs)) { fade.set(0.5f); fade.animateTo(1f, dur(Motion.SWAP), Motion.ENTER) } else fade.set(1f) }

    // ---- 读屏 ----
    init { readable { readables() } }

    /** What a screen reader finds on the bar: the pinyin, the candidates in view, and the buttons. */
    private fun readables(): List<Readable> {
        val out = ArrayList<Readable>()
        val list = mode == Mode.CANDIDATES || mode == Mode.PREDICTIONS
        if (mode == Mode.CANDIDATES && !revisableDraft && !preeditRect.isEmpty) out += Readable("拼音 $preedit", RectF(preeditRect)) {
            listener?.onPreeditTap(if (caret < 0) preedit.length else caret)
        }
        if (mode == Mode.EDIT) {
            val label = "编辑拼音 $editInput" + if (editPreview.isEmpty()) "" else "，首选 $editPreview"
            out += Readable(label, RectF(0f, 0f, editLimit, height.toFloat())) { listener?.onEditCaret(editInput.length) }
        }
        if (list) {
            val next = mode == Mode.PREDICTIONS
            for (i in firstAfter(scrollX0) until candCount) {
                val r = RectF(cells[i].bounds).apply { offset(-scrollX0, 0f) }
                if (r.left >= rowRight) break
                r.left = max(0f, r.left)
                r.right = minOf(r.right, rowRight)
                val mark = notes.getOrNull(i).orEmpty()
                val note = sourceName(mark) ?: mark.replace("→", "改为").replace("⇄", "调换为")
                val detail = if (!next && i == markedCandidate && markedCharacter >= 0)
                    "，第" + (markedCharacter + 1) + "字为" + candidates[i][markedCharacter] else ""
                val name = if (next && predictionLabel.contains("「") && predictionLabel.contains("」")) "$predictionLabel，换成" + candidates[i]
                else if (note.isEmpty()) candidates[i] else "${candidates[i]}，$note" + detail
                val word = candidates[i]
                val changes = if (!next && !expanded && i < 3 && listener?.canRevise(word) == true)
                    word.indices.take(16).map { at ->
                        ("改第" + (at + 1) + "字「" + word[at] + "」") to { listener?.onRevise(word, at, at); Unit }
                    } else emptyList()
                out += Readable(name, r, changes) { listener?.onCandidate(listenerIndex(i)) }
            }
        }
        for ((id, r) in hits.all()) said(id)?.let { out += Readable(it, r) { tap(id) } }
        return out
    }

    /** What a screen reader calls the button [id]; null for one it does not need to find. */
    private fun said(id: String): String? = when {
        id.startsWith("tool:") -> Tool.of(id.removePrefix("tool:"))?.title(prefs)
        id == "expand" -> if (expanded) "收起候选" else "更多候选"
        id == "dismiss" -> if (mode == Mode.CANDIDATES && revisableDraft) "取消改字" else "关闭"
        id == "greet:seen" -> greetText
        id == "greet:seen2" -> "已阅"
        id == "greet:chat" -> "接着聊"
        id == "query" -> "执行"
        id == "clip" -> if (clipText.isEmpty()) "粘贴图片" else "粘贴$clipKind，$clipText"
        id.startsWith("seg:") -> MODES.getOrNull(id.removePrefix("seg:").toInt())
        id.startsWith("fmt:") -> FORMATS.getOrNull(id.removePrefix("fmt:").toInt())
        id == "result" -> resultChip?.let { "填入结果 $it" }
        id == "money" -> moneyChip?.let { "大写金额 ${it.second}" }
        id == "done" -> "完成"
        id == "toolUndo" -> "$undoLabel，撤销"
        id == "hideUndo" -> "关闭撤销提示"
        id == "message" -> message
        id.startsWith("hint:") -> "知道了"
        else -> null
    }

    fun showToolbar() = switchTo(Mode.TOOLBAR)

    private var undoLabel = ""
    private var undoAction: (() -> Unit)? = null
    private val expireUndo = Runnable { dismissUndo() }

    fun offerUndo(label: String, action: () -> Unit) {
        cancelCandidateTouch()
        showToolbar()
        undoLabel = label
        undoAction = action
        handler.removeCallbacks(expireUndo)
        handler.postDelayed(expireUndo, 4000)
        readerChanged()
    }

    fun dismissUndo() {
        if (undoAction == null) return
        handler.removeCallbacks(expireUndo)
        undoAction = null
        undoLabel = ""
        invalidate()
        readerChanged()
    }

    private fun drawUndo(c: Canvas, a: Float) {
        val cy = height / 2f
        val size = dp(34f)
        val r = tmp.apply { set(width - dp(46f), cy - size / 2, width - dp(8f), cy + size / 2) }
        drawChip(c, r, "", ChipStyle.GHOST, icon = "close", pressed = pressedTarget == "hideUndo", alpha = a)
        hits.add("hideUndo", r, slop = dp(3f))
        val right = r.left - dp(6f)
        r.set(right - chipWidth("撤销", icon = "undo"), r.top, right, r.bottom)
        drawChip(c, r, "撤销", ChipStyle.ACTIVE, icon = "undo", pressed = pressedTarget == "toolUndo", alpha = a)
        hits.add("toolUndo", r, slop = dp(3f))
        tp.textSize = sp(Ui.BODY); tp.textAlign = Paint.Align.LEFT; tp.color = Colors.fade(theme.inkSoft, a)
        ellipsizer.set(tp)
        val label = android.text.TextUtils.ellipsize(undoLabel, ellipsizer, (r.left - dp(24f)).coerceAtLeast(0f), android.text.TextUtils.TruncateAt.END)
        drawText(c, label, dp(16f), cy, tp)
    }

    // ---- 小K's greeting: one line where the toolbar is, with 接着聊 and 已阅 ----
    private var greetText = ""
    private var greetChat = false
    /** 小K's line of the day; [canChat] when an AI service is there to talk on. */
    fun showGreeting(text: String, canChat: Boolean) { greetText = text; greetChat = canChat; switchTo(Mode.GREETING) }

    private fun drawGreeting(c: Canvas, a: Float): Boolean {
        val cy = lineCy
        // a tap anywhere on the line puts it away; the chips, added after, come first
        hits.add("greet:seen", 0f, 0f, width.toFloat(), height.toFloat())
        val face = dp(24f)
        val fx = dp(12f) + face / 2
        val wait = Shark.drawLive(c, fx, cy, face, alpha = (255 * a).toInt())
        val ch = dp(Ui.CHIP_H)
        var right = width - dp(10f)
        val seenW = chipWidth("已阅", textSp = Ui.LABEL)
        val r = RectF(right - seenW, cy - ch / 2, right, cy + ch / 2)
        drawChip(c, r, "已阅", ChipStyle.GHOST, pressed = pressedGreet == "seen", textSp = Ui.LABEL)
        hits.add("greet:seen2", r, slop = dp(4f))
        right = r.left - dp(4f)
        if (greetChat) {
            val w = chipWidth("接着聊", textSp = Ui.LABEL)
            r.set(right - w, cy - ch / 2, right, cy + ch / 2)
            drawChip(c, r, "接着聊", ChipStyle.ACTIVE, pressed = pressedGreet == "chat", textSp = Ui.LABEL)
            hits.add("greet:chat", r, slop = dp(4f))
            right = r.left - dp(6f)
        }
        tp.textAlign = Paint.Align.LEFT; tp.typeface = Ui.regular; tp.textSize = sp(Ui.EMPHASIS)
        tp.color = Colors.fade(theme.ink, a)
        ellipsizer.set(tp)
        val x = fx + face / 2 + dp(8f)
        drawText(c, android.text.TextUtils.ellipsize(greetText, ellipsizer, right - x, android.text.TextUtils.TruncateAt.END), x, cy, tp)
        if (wait > 0) invalidateIn(wait)
        return wait == 0L
    }
    private var pressedGreet: String? = null

    /** The service inserts online answers after the first local word. While a finger, menu or
     * fling owns the old row, keep its geometry but address the service's new indices. Only
     * an exact insertion is safe. A change to any previous word or note cancels as usual. */
    private class Insertion(val words: List<String>, val marks: List<String>, val count: Int)
    private var insertion: Insertion? = null

    private fun listenerIndex(cell: Int): Int {
        val i = if (cell == 0) 0 else cell + (insertion?.count ?: 0)
        return if (mode == Mode.PREDICTIONS) -1 - i else i
    }

    private fun stageInsertion(words: List<String>, marks: List<String>, source: String): Boolean {
        if (candCount == 0 || words.size <= candidates.size || marks.getOrNull(1) != source || source in notes) return false
        var n = 1
        while (marks.getOrNull(1 + n) == source) n++
        if (words.size - n < candidates.size) return false
        for (i in candidates.indices) {
            val j = if (i == 0) 0 else i + n
            if (words[j] != candidates[i] || marks.getOrNull(j).orEmpty() != notes.getOrNull(i).orEmpty()) return false
        }
        // A newly fetched local page can still extend the row during a drag.
        if (words.size - n > candidates.size) {
            candidates = words.take(1) + words.drop(n + 1)
            notes = marks.take(1) + marks.drop(n + 1)
        }
        insertion = Insertion(words, marks, n)
        rowReaderDirty = true
        invalidate()
        return true
    }

    internal fun acceptsLateWord() = !rowGesture && !pressedPreedit && pressedTarget == null &&
        !dragging && !menuOpen && overlay?.sticky != true && scroller.isFinished && scrollX0 == 0f

    private fun applyInsertion(size: Float, noteSize: Float) {
        val add = insertion ?: return
        if (rowGesture || pressedPreedit || pressedTarget != null || dragging || menuOpen ||
            overlay?.sticky == true || !scroller.isFinished) return
        insertion = null
        // Preserve the local word being read farther along the strip. At rest on the left,
        // keep the first word fixed so a fresh AI suggestion is immediately visible.
        val anchor = if (scrollX0 > 0f && candCount > 1) firstAfter(scrollX0).coerceIn(1, candCount - 1) else 0
        val oldX = if (anchor > 0) cells[anchor].bounds.left else 0f
        if (markedCandidate > 0) markedCandidate += add.count
        if (moreAskedAt == candidates.size) moreAskedAt += add.count
        candidates = add.words
        notes = add.marks
        candCount = 0
        measureCandidates(size, noteSize)
        if (anchor > 0) scrollX0 = (scrollX0 + cells[anchor + add.count].bounds.left - oldX).coerceIn(0f, scrollMax)
        rowReaderDirty = true
    }

    private fun resetRow() {
        insertion = null
        handler.removeCallbacks(requestPage)
        moreAskedAt = -1
        scroller.forceFinished(true)
        scrollX0 = 0f
        candCount = 0
        contentW = 0f
        preeditRect.setEmpty()
        clippedLabel = null
        hits.clear()
        rowReaderDirty = true
    }

    /** Updates the candidates. Only the first switch into this mode fades; later updates are instant. */
    internal var onCandidateFrame: (() -> Unit)? = null
    internal data class Target(val pre: String, val word: String, val note: String, val comment: String) {
        fun locate(next: String, words: List<String>, notes: List<String>, comments: List<String>): Int? {
            if (next != pre) {
                val old = pre.filterNot { it == ' ' || it == '\'' }
                val code = next.filterNot { it == ' ' || it == '\'' }
                if (old.isEmpty() || code.length <= old.length || !code.startsWith(old) ||
                    code.any { it !in 'a'..'z' } || note == "AI") return null
            }
            return words.indices.singleOrNull { words[it] == word && notes.getOrNull(it).orEmpty() == note &&
                comments.getOrNull(it).orEmpty() == comment }
        }
    }
    private var readings = emptyList<String>()
    private var revisableDraft = false
    internal fun target(i: Int): Target? {
        if (mode != Mode.CANDIDATES || i !in candidates.indices) return null
        return Target(preedit, candidates[i], notes.getOrNull(i).orEmpty(), readings.getOrNull(i).orEmpty())
            .takeIf { it.locate(preedit, candidates, notes, readings) == i }
    }
    internal fun resolve(t: Target): Int? = if (mode == Mode.CANDIDATES)
        t.locate(preedit, candidates, notes, readings) else null

    fun showCandidates(pre: String, cands: List<String>, annotations: List<String> = emptyList(),
                       caretIndex: Int = -1, comments: List<String> = emptyList(), draft: Boolean = false) {
        revisableDraft = draft
        dismissUndo()
        val entering = mode != Mode.CANDIDATES
        if (!entering && pre == preedit && caretIndex == caret && stageInsertion(cands, annotations, "AI")) {
            readings = comments
            return
        }
        insertion = null
        // A service refresh, including an exhausted next page, must not rewind the strip or
        // ask for the same page again. A changed annotation can move a word under the finger.
        val sameRow = !entering && pre == preedit && caretIndex == caret && cands.size >= candidates.size &&
            candidates.indices.all { comments.getOrNull(it).orEmpty() == readings.getOrNull(it).orEmpty() } &&
            candidates.indices.all { cands[it] == candidates[it] && annotations.getOrNull(it).orEmpty() == notes.getOrNull(it).orEmpty() }
        if (!sameRow) {
            val held = if (movedTap >= 0) movedTap else pressedCand
            val target = if (!entering && caret == caretIndex && !dragging && !revising && !menuOpen)
                target(held)?.locate(pre, cands, annotations, comments) else null
            cancelCandidateTouch()
            movedTap = target ?: -1
            resetRow()
            // The AI slot may sit between the two Mandarin readings. Only
            // underline a single proven difference, never a partial word.
            markedCandidate = (0 until minOf(3, cands.size)).firstOrNull {
                annotations.getOrNull(it) == "整句" || annotations.getOrNull(it) == "习惯"
            } ?: -1
            markedCharacter = -1
            if (markedCandidate >= 0) {
                val word = cands[markedCandidate]
                val other = cands.getOrNull(when {
                    markedCandidate != 0 -> 0
                    annotations.getOrNull(1) == "AI" -> 2
                    else -> 1
                })
                if (other != null && word.length == other.length && word.length in 2..24)
                    markedCharacter = word.indices.singleOrNull { word[it] != other[it] } ?: -1
            }
        }
        if (caretIndex != caret) preeditRect.setEmpty()
        readings = comments
        preedit = pre; candidates = cands; notes = annotations; caret = caretIndex; predictionLabel = ""
        if (entering) swap()
        mode = Mode.CANDIDATES
        invalidate()
        rowReaderDirty = true
    }

    fun showPredictions(words: List<String>, label: String = "", marks: List<String> = emptyList()) {
        if (mode == Mode.PREDICTIONS && label == predictionLabel && stageInsertion(words, marks, "云")) return
        insertion = null
        if (mode != Mode.PREDICTIONS || words != candidates || marks != notes || label != predictionLabel) {
            cancelCandidateTouch()
            resetRow()
        }
        preedit = ""; candidates = words; notes = marks; predictionLabel = label
        switchTo(Mode.PREDICTIONS)
    }

    fun showClip(text: String, kind: String, copy: Int = 0) {
        val label = text.clipPrefix(96).replace('\n', ' ').replace('\r', ' ').trim()
        if (clipCopy != copy || clipText != label || clipKind != kind) cancelCandidateTouch()
        clipText = label; clipKind = kind; clipCopy = copy; switchTo(Mode.CLIP)
    }

    /** The number keyboard's bar: the 标准/学术 switch first, then the calculator line or the format switch. */
    fun showMath(format: String, simple: Boolean) {
        val keepResult = simple == simpleNum && mode == Mode.MATH
        // the switches slide when they change while the bar stays on screen, and jump otherwise
        val seg = if (simple) 0f else 1f
        val fmt = if (format == "tex") 1f else 0f
        if (mode == Mode.MATH) {
            if (seg != segPos.target) segPos.animateTo(seg, dur(220))
            if (fmt != fmtPos.target) fmtPos.animateTo(fmt, dur(220))
        } else { segPos.set(seg); fmtPos.set(fmt) }
        mathFormat = format; simpleNum = simple
        if (!keepResult) resultChip = null
        switchTo(Mode.MATH)
    }

    fun showResult(text: String?) { resultChip = text; invalidate() }

    private var moneyChip: Pair<String, String>? = null
    /** 大写金额 for the number before the caret (number to words), or null. */
    fun showMoney(m: Pair<String, String>?) { if (m != moneyChip) { moneyChip = m; invalidate() } }

    /**
     * A status line; with [tappable] the whole bar answers a tap ([Listener.onMessageTap]); with
     * [busy] a thin line under it says the work is still going.
     */
    private var queryLabel = ""
    private var queryText = ""
    private var queryHint = ""
    private var queryAction: String? = null
    private var queryChanged = 0L

    /**
     * A query typed with the keys below (AI 指令, 查找表情): its name small on the pinyin line, and on
     * the words' line a field — the text with a blinking caret, or [hint] while empty — with the
     * [action] button on the right when there is something to act on.
     */
    fun showQuery(label: String, text: String, hint: String, action: String?) {
        if (text != queryText) queryChanged = Motion.now()
        queryLabel = label; queryText = text; queryHint = hint; queryAction = action
        switchTo(Mode.QUERY)
    }

    fun showMessage(text: String, tappable: Boolean = false, busy: Boolean = false) {
        message = text; messageTap = tappable
        if (busy && !messageBusy) busySince = Motion.now()
        messageBusy = busy
        switchTo(Mode.MESSAGE)
    }

    private var messageTap = false
    private var messageBusy = false
    private var busySince = 0L

    /** 拼音编辑: the typed letters, large, with a caret that can be dragged letter by letter. */
    fun showEdit(input: String, caretPos: Int, gapsBefore: Set<Int>, preview: String = "") {
        editPreview = preview
        if (mode != Mode.EDIT) editScroll = 0f
        editInput = input; editCaret = caretPos.coerceIn(0, input.length); editGaps = gapsBefore
        switchTo(Mode.EDIT)
    }

    fun moveEditCaret(pos: Int) {
        editCaret = pos.coerceIn(0, editInput.length)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        cancelCandidateTouch()
        moreAskedAt = -1
        scroller.forceFinished(true)
        vt?.recycle(); vt = null
        super.onDetachedFromWindow()
        dismissUndo()
        handler.removeCallbacksAndMessages(null)
    }

    // ---- drawing ----

    override fun onDraw(c: Canvas) {
        c.drawColor(theme.background)
        hits.clear()
        val a = fade.value
        // what travels is drawn at the screen's highest rate; a fade or an icon's little motion is
        // over before it would matter, and asking at every word costs more than it shows
        var again = false
        var brief = fade.running
        if (scroller.computeScrollOffset()) { scrollX0 = scroller.currX.toFloat(); again = true }
        tp.typeface = Ui.regular
        if (a > 0.01f) when (mode) {
            Mode.TOOLBAR -> if (undoAction != null) drawUndo(c, a) else {
                again = drawToolbar(c, a) || again
                brief = brief || indicatorAlpha.running || tapT.running
            }
            Mode.GREETING -> again = drawGreeting(c, a) || again
            Mode.CANDIDATES, Mode.PREDICTIONS -> {
                drawCandidates(c, a)
                if (mode == Mode.CANDIDATES) onCandidateFrame?.invoke()
            }
            Mode.CLIP -> drawClip(c, a)
            Mode.MATH -> again = drawMath(c, a) || again
            Mode.EDIT -> drawEdit(c, a)
            Mode.QUERY -> drawQuery(c, a)
            Mode.MESSAGE -> {
                tp.color = if (messageTap) theme.accent else theme.hint; tp.alpha = (255 * a).toInt(); tp.textSize = sp(Ui.BODY); tp.textAlign = Paint.Align.CENTER
                if (messageTap) tp.typeface = Ui.medium
                ellipsizer.set(tp)
                drawText(c, android.text.TextUtils.ellipsize(message, ellipsizer, width - dp(32f), android.text.TextUtils.TruncateAt.END), width / 2f, lineCy, tp)
                tp.typeface = Ui.regular
                if (messageTap) hits.add("message", 0f, 0f, width.toFloat(), height.toFloat())
                if (messageBusy) {
                    val animate = Motion.on(prefs)
                    drawBusy(c, a, animate)
                    // This slow status cue should not hold an adaptive display at peak refresh.
                    if (animate && !again && !brief) invalidateIn(32)
                }
            }
        }
        if (again) postInvalidateOnAnimation() else if (brief) postShortFrame()
    }

    /** An indeterminate line under a status that is still in progress: a short segment gliding across. */
    private fun drawBusy(c: Canvas, a: Float, animate: Boolean) {
        val track = dp(120f)
        val y = lineCy + dp(13f)
        val left = (width - track) / 2
        bg.color = Colors.fade(theme.divider, a)
        c.drawRoundRect(left, y - dp(1f), left + track, y + dp(1f), dp(1f), dp(1f), bg)
        // one sweep every 1.4 s, eased at both ends
        val t = ((Motion.now() - busySince) % 1400L) / 1400f
        val p = if (animate) Motion.MOVE.getInterpolation(if (t < 0.5f) t * 2 else 2 - t * 2) else 0.5f
        val seg = track * 0.32f
        val x = left + (track - seg) * p
        bg.color = Colors.fade(theme.accent, a)
        c.drawRoundRect(x, y - dp(1f), x + seg, y + dp(1f), dp(1f), dp(1f), bg)
    }

    /** Returns true while the indicator is still moving. */
    private val lineCy get() = dp(LINE_DP)

    private fun drawToolbar(c: Canvas, a: Float): Boolean {
        val list = tools
        val slot = width / list.size.toFloat()
        val cy = lineCy
        val ia = indicatorAlpha.value
        if (indicator.running) indicator.step()
        // the open panel's button sits on a pill that glides from button to button
        if (ia > 0.01f && activeTool != null) {
            val cx = slot * indicator.value + slot / 2
            val w = minOf(dp(50f), slot - dp(10f)) * (0.85f + 0.15f * ia)
            val h = dp(32f) * (0.85f + 0.15f * ia)
            bg.color = Colors.fade(theme.accentSoft, ia * a)
            c.drawRoundRect(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, h / 2, h / 2, bg)
        }
        list.forEachIndexed { i, tool ->
            val cx = slot * i + slot / 2
            val active = tool == activeTool
            if (pressedTool == tool && !active) {
                bg.color = Colors.fade(theme.soft, a)
                val w = minOf(dp(50f), slot - dp(10f)); val h = dp(32f)
                c.drawRoundRect(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, h / 2, h / 2, bg)
            }
            val ink = Colors.fade(if (active) theme.accent else theme.inkSoft, a)
            val glyph = tool.glyph
            // the tapped tool plays its little motion
            val t = if (tool == tappedTool) tapT.value else 1f
            if (tool == Tool.AI) {
                // 小K's door: an icon like the others; 小K itself lives on the space key
                ip.color = ink
                Icons.draw(c, prefs.kayIcon, cx, cy, dp(Ui.TOOL_ICON + 1f), ip, t = t)
            } else if (glyph != null) {
                tp.textAlign = Paint.Align.CENTER; tp.typeface = Ui.medium; tp.textSize = sp(Ui.GLYPH)
                tp.color = ink
                val pop = 1f + 0.22f * kotlin.math.sin(Math.PI.toFloat() * t)
                c.save(); c.scale(pop, pop, cx, cy)
                drawText(c, glyph, cx, cy, tp)
                c.restore()
                tp.typeface = Ui.regular
            } else {
                ip.color = ink
                val size = when (tool) {
                    Tool.TRANSLATE -> Ui.TOOL_ICON - 1f
                    Tool.QUICK, Tool.MIC -> Ui.TOOL_ICON + 1f
                    else -> Ui.TOOL_ICON
                }
                Icons.draw(c, tool.id, cx, cy, dp(size), ip, t = t)
            }
            hits.add("tool:${tool.id}", cx - slot / 2, 0f, cx + slot / 2, height.toFloat())
        }
        return indicator.running
    }

    companion object {
        /** How long a toolbar icon's tap motion runs. */
        const val TAP_MS = 560L
        const val HEIGHT_DP = 52f
        /**
         * Where everything in the bar is centered: tool icons, words, chips, the end button. The
         * top 16 dp hold the pinyin while typing; keeping every mode on this one line means the
         * words come up exactly where the icons were, and nothing jumps when typing starts.
         */
        const val LINE_DP = 33.5f
        /** The end button of the candidate row (expand, or close). */
        private const val END_DP = 46f
        private val MODES = arrayOf("标准", "学术")
        private val FORMATS = arrayOf("文本", "LaTeX")
    }

    private var pressedTool: Tool? = null

    /** One vocabulary for both the compact printed labels and TalkBack. */
    private fun sourceName(mark: String): String? = when (mark) {
        "云" -> "云联想"
        "AI" -> "AI 候选"
        "原" -> "恢复原词"
        "换" -> "切换英俄键位"
        "整句" -> "整句候选"
        "习惯" -> "个人习惯"
        "英" -> "英语候选"
        "俄" -> "俄语候选"
        else -> null
    }

    private fun isCorrection(note: String) = note.contains('→') || note.contains('⇄') ||
        note.startsWith("多") || note.startsWith("漏")

    // At very large system font scales keep both lines inside the fixed-height bar.
    private val preeditSize get() = minOf(sp(Ui.SMALL), dp(14f))

    /** The header stays still during a fling. Shape and clip it only when its layout changes. */
    private fun drawHeader(c: Canvas, a: Float, composing: Boolean) {
        if (preedit.isEmpty() && predictionLabel.isEmpty()) return
        val size = preeditSize
        if (headerSize != size || measuredFace !== Ui.regular) {
            preeditRect.setEmpty()
            clippedLabel = null
            headerSize = size
        }
        tp.textAlign = Paint.Align.LEFT; tp.textSize = size; tp.typeface = Ui.regular
        tp.color = Colors.fade(if (composing) theme.inkSoft else theme.accent, a)
        val x0 = dp(12f)
        val room = (rowRight - 2 * x0).coerceAtLeast(0f)
        if (!composing) {
            val label = clippedLabel ?: run {
                ellipsizer.set(tp)
                android.text.TextUtils.ellipsize(predictionLabel, ellipsizer, room, android.text.TextUtils.TruncateAt.END)
                    .toString().also { clippedLabel = it }
            }
            c.drawText(label, x0, dp(14f), tp)
            return
        }
        if (preeditRect.isEmpty) {
            val full = tp.measureText(preedit)
            val cursor = if (caret >= 0) preeditAdvance(caret) else full
            // While editing a long line leave context on both sides of the caret.
            preeditLeft = x0 - (cursor - room / 2f).coerceIn(0f, (full - room).coerceAtLeast(0f))
            preeditRight = preeditLeft + full
            preeditCursor = preeditLeft + cursor
            preeditRect.set(0f, 0f, minOf(rowRight, full + x0 * 2), dp(18f))
        }
        c.save(); c.clipRect(0f, 0f, rowRight, dp(18f))
        c.drawText(preedit, preeditLeft, dp(14f), tp)
        drawEdges(c, 0f, dp(18f), preeditLeft < 0f, preeditRight > rowRight)
        if (caret in 0 until preedit.length) {
            bg.color = Colors.fade(theme.accent, a)
            c.drawRect(preeditCursor - dp(0.8f), dp(3.5f), preeditCursor + dp(0.8f), dp(16f), bg)
        }
        c.restore()
    }

    private fun drawCandidates(c: Canvas, a: Float) {
        val endW = dp(END_DP)
        val composing = mode == Mode.CANDIDATES
        drawHeader(c, a, composing)
        // one line for the pinyin is always kept, so the words sit at the same height whether they
        // are candidates, predictions, or follow a deletion
        val top = dp(if (composing) 18f else 16f)
        val size = minOf(sp(Ui.CANDIDATE * prefs.candidateScale), dp(27f))
        val noteSize = minOf(sp(Ui.HINT), dp(14f))
        val r = dp(prefs.keyRadiusDp)
        applyInsertion(size, noteSize)
        measureCandidates(size, noteSize)
        c.save()
        c.clipRect(0f, top, rowRight, height.toFloat())
        c.translate(-scrollX0, 0f)
        val stop = scrollX0 + rowRight
        for (i in firstAfter(scrollX0) until candCount) {
            val cell = cells[i]
            val rect = cell.bounds
            if (rect.left >= stop) break
            // Space commits this word. Keep the accent visible even with a custom low-contrast font.
            val first = i == 0 && composing
            val pressed = i == pressedCand
            if (first || pressed) {
                // under the finger a word is tinted, the first one a shade deeper: a tap here comes
                // with every word, and a solid block flashing each time would be the loudest thing on screen
                bg.color = Colors.fade(when {
                    !pressed -> theme.accentSoft
                    first -> Colors.blend(theme.accentSoft, theme.accent, 0.22f)
                    else -> Colors.blend(theme.accentSoft, theme.accent, 0.06f)
                }, a)
                c.drawRoundRect(rect.left + dp(2f), rect.top, rect.right - dp(2f), rect.bottom, r, r, bg)
            }
            val note = notes.getOrNull(i).orEmpty()
            // Put a long phrase's source at the leading edge, not a screenful away.
            val leading = cell.badge && rect.width() + dp(8f) > rowRight
            val wordX = when {
                note.isEmpty() -> rect.centerX()
                leading -> rect.left + dp(24f) + cell.noteWidth
                else -> rect.left + dp(12f)
            }
            tp.textSize = size
            tp.textAlign = if (note.isEmpty()) Paint.Align.CENTER else Paint.Align.LEFT
            tp.color = Colors.fade(if (pressed || first) theme.accent else theme.ink, a)
            cell.wordLeft = if (note.isEmpty()) wordX - cell.wordWidth / 2 else wordX
            if (pressed && revising) {
                val unit = cell.wordWidth / candidates[i].length
                val x = cell.wordLeft + minOf(reviseAt, reviseEnd) * unit
                val end = cell.wordLeft + (maxOf(reviseAt, reviseEnd) + 1) * unit
                bg.color = theme.accent
                c.drawRoundRect(x, rect.top + dp(1f), end, rect.bottom - dp(1f), dp(4f), dp(4f), bg)
            }
            drawText(c, candidates[i], wordX, lineCy, tp)
            if (pressed && revising) {
                val firstChar = minOf(reviseAt, reviseEnd)
                val part = candidates[i].substring(firstChar, maxOf(reviseAt, reviseEnd) + 1)
                tp.color = theme.background
                tp.textAlign = Paint.Align.LEFT
                drawText(c, part, cell.wordLeft + firstChar * cell.wordWidth / candidates[i].length, lineCy, tp)
            }
            if (composing && i == markedCandidate && markedCharacter >= 0) {
                val word = candidates[i]
                val left = wordX + tp.measureText(word, 0, markedCharacter)
                val width = tp.measureText(word, markedCharacter, markedCharacter + 1)
                val y = minOf(rect.bottom - dp(2.2f), lineCy + size * .57f)
                bg.color = Colors.fade(theme.accent, a)
                c.drawRoundRect(left + width * .12f, y, left + width * .88f, y + dp(1.4f), dp(1f), dp(1f), bg)
            }
            if (note.isNotEmpty()) {
                // Readings sit beside the word, never on top of the pinyin. Source/correction
                // marks have a tinted label so a correction cannot be mistaken for more input.
                val right = if (leading) wordX - dp(4f) else rect.right - dp(12f)
                val x = right - cell.noteWidth - if (cell.badge) dp(4f) else 0f
                if (cell.badge) {
                    val h = noteSize / 2 + dp(3f)
                    // The first word already has a tinted surface. An inset label keeps the
                    // source distinct from a short word or the end of a long mixed-language line.
                    bg.color = if (first || pressed) Colors.fade(theme.surface, a * 0.78f) else Colors.fade(theme.accentSoft, a)
                    c.drawRoundRect(x - dp(4f), lineCy - h, right, lineCy + h, dp(4f), dp(4f), bg)
                }
                tp.textSize = noteSize
                tp.color = Colors.fade(if (cell.badge) theme.accent else theme.inkSoft, a)
                drawText(c, note, x, lineCy, tp)
            }
        }
        // within a screen of the end: ask for more, once for each length of the list
        if (composing && candCount > 0 && candCount != moreAskedAt && scrollX0 > contentW - 2 * rowRight) {
            moreAskedAt = candidates.size
            handler.post(requestPage)
        }
        tp.typeface = Ui.regular
        c.restore()
        drawEdges(c, top, height.toFloat(), scrollX0 > 1f, scrollX0 < scrollMax - 1f)
        val ex = width - endW / 2
        val action = if (composing && !revisableDraft) "expand" else "dismiss"
        if (pressedTarget == action) {
            bg.color = Colors.fade(theme.softPressed, a)
            c.drawCircle(ex, lineCy, dp(16f), bg)
        }
        ip.color = Colors.fade(theme.inkSoft, a)
        if (action == "expand") Icons.draw(c, if (expanded) "expand" else "collapse", ex, lineCy, dp(20f), ip)
        else Icons.draw(c, "close", ex, lineCy, dp(18f), ip)
        hits.add(action, rowRight, 0f, width.toFloat(), height.toFloat())
        // Publish the new targets after layout. During a fling wait for the words to settle.
        if (!dragging && scroller.isFinished && (rowReaderDirty || spokenScroll != scrollX0)) {
            rowReaderDirty = false
            spokenScroll = scrollX0
            readerChanged()
        }
    }

    private fun drawQuery(c: Canvas, a: Float) {
        val endW = dp(END_DP)
        // the name of what is being typed, on the pinyin line
        tp.textAlign = Paint.Align.LEFT; tp.textSize = sp(Ui.SMALL); tp.typeface = Ui.medium
        tp.color = theme.accent; tp.alpha = (255 * a).toInt()
        c.drawText(queryLabel, dp(12f), dp(14f), tp)
        tp.typeface = Ui.regular
        // the action, then the close button
        var right = width - endW
        val act = queryAction
        if (act != null) {
            val w = chipWidth(act)
            val r = tmp.apply { set(right - w - dp(4f), lineCy - dp(Ui.CHIP_H / 2), right - dp(4f), lineCy + dp(Ui.CHIP_H / 2)) }
            drawChip(c, r, act, ChipStyle.PRIMARY, pressed = pressedQuery, alpha = a)
            hits.add("query", r, slop = dp(4f))
            right = r.left - dp(8f)
        }
        // the field: text and caret, or the hint after the caret
        val x0 = dp(12f)
        val empty = queryText.isEmpty()
        tp.textSize = sp(if (empty) Ui.BODY else Ui.TITLE)
        tp.color = if (empty) theme.hint else theme.ink; tp.alpha = (255 * a).toInt()
        ellipsizer.set(tp)
        val room = (right - x0 - dp(10f)).coerceAtLeast(0f)
        val shown = android.text.TextUtils.ellipsize(if (empty) queryHint else queryText, ellipsizer, room,
            if (empty) android.text.TextUtils.TruncateAt.END else android.text.TextUtils.TruncateAt.START).toString()
        val textX = if (empty) x0 + dp(6f) else x0
        drawText(c, shown, textX, lineCy, tp)
        val since = Motion.now() - queryChanged
        if ((since / 530) % 2 == 0L) {
            val cx = if (empty) x0 else x0 + tp.measureText(shown) + dp(1.5f)
            bg.color = Colors.fade(theme.accent, a)
            val h = sp(Ui.TITLE) * 0.62f
            c.drawRect(cx, lineCy - h, cx + dp(1.6f), lineCy + h, bg)
        }
        invalidateIn(530 - since % 530)
        ip.color = Colors.fade(theme.inkSoft, a)
        Icons.draw(c, "close", width - endW / 2, lineCy, dp(18f), ip)
        hits.add("dismiss", width - endW, 0f, width.toFloat(), height.toFloat())
    }

    private var pressedQuery = false
    private var rowReaderDirty = false
    private var spokenScroll = 0f
    /** How many candidates there were when more were last asked for. */
    private var moreAskedAt = -1
    private val requestPage = Runnable {
        if (mode == Mode.CANDIDATES && moreAskedAt == candidates.size) listener?.onMoreCandidates()
    }

    private var edgeL: LinearGradient? = null
    private var edgeR: LinearGradient? = null
    private var edgeAt = 0f

    override fun onThemeChanged() { edgeL = null; edgeR = null }

    /** The pinyin and the words scroll independently but use the same pair of edge fades. */
    private fun drawEdges(c: Canvas, top: Float, bottom: Float, left: Boolean, right: Boolean) {
        val fw = dp(18f)
        val clipR = rowRight
        if (left) {
            val sh = edgeL ?: LinearGradient(0f, 0f, fw, 0f, theme.background, Colors.alpha(theme.background, 0), Shader.TileMode.CLAMP).also { edgeL = it }
            drawFade(c, sh, 0f, top, fw, bottom)
        }
        if (right) {
            if (edgeAt != clipR) { edgeR = null; edgeAt = clipR }
            val sh = edgeR ?: LinearGradient(clipR - fw, 0f, clipR, 0f, Colors.alpha(theme.background, 0), theme.background, Shader.TileMode.CLAMP).also { edgeR = it }
            drawFade(c, sh, clipR - fw, top, clipR, bottom)
        }
    }

    private val tmp = RectF()

    private fun drawClip(c: Canvas, a: Float) {
        val closeW = dp(END_DP)
        val tag = "粘贴" + if (clipKind.isNotEmpty()) " · $clipKind" else ""
        tp.textAlign = Paint.Align.LEFT
        tp.textSize = sp(Ui.SMALL); tp.typeface = Ui.medium
        val tagW = tp.measureText(tag)
        tp.textSize = sp(Ui.BODY); tp.typeface = Ui.regular
        val maxText = (width - 2 * closeW - tagW - dp(40f)).coerceAtLeast(0f)
        ellipsizer.set(tp)
        val shown = android.text.TextUtils.ellipsize(clipText, ellipsizer, maxText, android.text.TextUtils.TruncateAt.END).toString()
        val w = tagW + tp.measureText(shown) + dp(40f)
        // centered in the bar, between equal margins
        val left = (width - w) / 2
        val r = tmp.apply { set(left, lineCy - dp(Ui.CHIP_H / 2), left + w, lineCy + dp(Ui.CHIP_H / 2)) }
        bg.color = Colors.fade(if (pressedClip) Colors.blend(theme.accentSoft, theme.accent, 0.2f) else theme.accentSoft, a)
        c.drawRoundRect(r, r.height() / 2, r.height() / 2, bg)
        tp.color = theme.accent; tp.alpha = (255 * a).toInt(); tp.textSize = sp(Ui.SMALL); tp.typeface = Ui.medium
        drawText(c, tag, r.left + dp(14f), r.centerY(), tp)
        tp.typeface = Ui.regular
        tp.color = theme.ink; tp.alpha = (255 * a).toInt(); tp.textSize = sp(Ui.BODY)
        drawText(c, shown, r.left + dp(26f) + tagW, r.centerY(), tp)
        hits.add("clip", r)
        ip.color = Colors.fade(theme.inkSoft, a)
        Icons.draw(c, "close", width - closeW / 2, lineCy, dp(18f), ip)
        hits.add("dismiss", width - closeW, 0f, width.toFloat(), height.toFloat())
    }

    private var pressedClip = false
    private val segPos = Tween(0f)
    private val fmtPos = Tween(0f)

    /**
     * A two-way switch whose highlight slides between the options: the tint of a selection, never
     * the solid accent, which is for the thing a tap does (回车, = 结果). [strong]: the main mode,
     * in larger type.
     */
    private fun segmented(c: Canvas, box: RectF, names: Array<String>, pos: Tween, strong: Boolean, id: String, a: Float) {
        bg.color = Colors.fade(theme.soft, a)
        c.drawRoundRect(box, box.height() / 2, box.height() / 2, bg)
        val w = box.width() / names.size
        val p = pos.value
        val hl = tmp.apply { set(box.left + p * w + dp(3f), box.top + dp(3f), box.left + (p + 1) * w - dp(3f), box.bottom - dp(3f)) }
        bg.color = Colors.fade(theme.accentSoft, a)
        c.drawRoundRect(hl, hl.height() / 2, hl.height() / 2, bg)
        tp.textAlign = Paint.Align.CENTER
        names.forEachIndexed { i, name ->
            val near = (1f - abs(p - i)).coerceIn(0f, 1f)
            tp.color = Colors.fade(Colors.blend(theme.inkSoft, theme.accent, near), a)
            tp.textSize = sp(if (strong) Ui.BODY else Ui.SMALL)
            tp.typeface = if (near > 0.5f) Ui.medium else Ui.regular
            val l = box.left + i * w
            drawText(c, name, l + w / 2, box.centerY(), tp)
            hits.add("$id:$i", l, box.top, l + w, box.bottom)
        }
        tp.typeface = Ui.regular
    }

    /** Small explanations in the number bar go away for good after one tap. */
    private fun hintSeen(key: String) = prefs.state.getBoolean("seen_$key", false)

    private val segBox = RectF()
    private val fmtBox = RectF()

    private fun drawMath(c: Canvas, a: Float): Boolean {
        // 标准 / 学术 switch, always in the same place
        val h = dp(Ui.CHIP_H + 2f)
        val top = (height - h) / 2
        segBox.set(dp(8f), top, dp(8f) + dp(108f), top + h)
        segmented(c, segBox, MODES, segPos, strong = true, id = "seg", a = a)
        val chip = resultChip
        var right = width - dp(8f)
        if (!simpleNum) {
            fmtBox.set(right - dp(100f), top, right, top + h)
            segmented(c, fmtBox, FORMATS, fmtPos, strong = false, id = "fmt", a = a)
            right = fmtBox.left - dp(6f)
        }
        val midL = segBox.right + dp(8f)
        if (chip != null) {
            tp.textSize = sp(Ui.TITLE); tp.typeface = Ui.medium
            val label = "= $chip"
            val w = tp.measureText(label) + dp(28f)
            val r = tmp.apply { set(midL, top, midL + w, top + h) }
            bg.color = Colors.fade(theme.accent, a)
            c.drawRoundRect(r, r.height() / 2, r.height() / 2, bg)
            tp.color = theme.onAccent; tp.alpha = (255 * a).toInt(); tp.textAlign = Paint.Align.CENTER
            drawText(c, label, r.centerX(), r.centerY(), tp)
            tp.typeface = Ui.regular
            hits.add("result", r)
            tp.color = theme.hint; tp.alpha = (255 * a).toInt(); tp.textSize = sp(Ui.SMALL); tp.textAlign = Paint.Align.LEFT
            if (r.right + dp(74f) < right) drawText(c, "点一下上屏", r.right + dp(10f), height / 2f, tp)
            return segPos.running || fmtPos.running
        }
        moneyChip?.let { (_, words) ->
            // 大写 · 壹佰贰拾叁元整, quiet until tapped
            tp.textSize = sp(Ui.BODY); tp.typeface = Ui.regular
            val tag = "大写"
            tp.typeface = Ui.medium
            val tagW = tp.measureText(tag)
            tp.typeface = Ui.regular
            val avail = right - midL - dp(8f)
            val full = tagW + tp.measureText(words) + dp(38f)
            val w = full.coerceAtMost(avail)
            val r = tmp.apply { set(midL, top, midL + w, top + h) }
            bg.color = Colors.fade(theme.accentSoft, a)
            c.drawRoundRect(r, r.height() / 2, r.height() / 2, bg)
            tp.textAlign = Paint.Align.LEFT; tp.color = theme.accent; tp.alpha = (255 * a).toInt(); tp.typeface = Ui.medium
            drawText(c, tag, r.left + dp(14f), r.centerY(), tp)
            tp.typeface = Ui.regular; tp.color = theme.ink; tp.alpha = (255 * a).toInt()
            ellipsizer.set(tp)
            val shown = android.text.TextUtils.ellipsize(words, ellipsizer, w - tagW - dp(38f), android.text.TextUtils.TruncateAt.END).toString()
            drawText(c, shown, r.left + dp(24f) + tagW, r.centerY(), tp)
            hits.add("money", r)
            return segPos.running || fmtPos.running
        }
        // the calculator line (标准) or how the academic keys work (学术), until tapped once
        val key = if (simpleNum) "hint_num" else "hint_sci"
        if (!hintSeen(key)) {
            tp.textAlign = Paint.Align.LEFT
            tp.color = theme.hint; tp.alpha = (255 * a).toInt(); tp.textSize = sp(Ui.SMALL)
            val hint = if (simpleNum) "输入算式后点 = 出结果" else "长按看全部 · ⇥ 跳到下一个空位"
            val tw = tp.measureText(hint)
            if (tw < right - midL - dp(8f)) {
                drawText(c, hint, midL + dp(4f), height / 2f, tp)
                hits.add("hint:$key", midL, 0f, midL + tw + dp(12f), height.toFloat())
            }
        }
        return segPos.running || fmtPos.running
    }

    private fun drawEdit(c: Canvas, a: Float) {
        val size = sp(Ui.PINYIN_EDIT)
        tp.textSize = size; tp.textAlign = Paint.Align.LEFT; tp.typeface = Ui.regular
        editPos.clear()
        editGlyphX.clear()
        var x = dp(16f)
        val cy = height / 2f + dp(1f)
        val gap = dp(9f)
        editPos += x
        tp.color = theme.ink; tp.alpha = (255 * a).toInt()
        for ((i, ch) in editInput.withIndex()) {
            if (i in editGaps && i > 0) { x += gap; editPos[editPos.size - 1] = x - gap / 2 }
            val pad = if (ch == '\'') dp(3f) else 0f
            editGlyphX += x + pad
            x += tp.measureText(ch.toString()) + 2 * pad
            editPos += x
        }
        // Preview disappears before it could squeeze a long composition or obscure the caret.
        editTextEnd = x
        val cx = editPos.getOrElse(editCaret) { x }
        val right = (editLimit - dp(6f)).coerceAtLeast(dp(16f))
        if (cx - editScroll > right) editScroll = cx - right
        if (cx - editScroll < dp(16f)) editScroll = cx - dp(16f)
        editScroll = editScroll.coerceIn(0f, (x - right).coerceAtLeast(0f))
        c.save(); c.clipRect(0f, 0f, editLimit.coerceAtLeast(0f), height.toFloat()); c.translate(-editScroll, 0f)
        for ((i, ch) in editInput.withIndex()) {
            tp.color = Colors.fade(if (ch == '\'') theme.accent else theme.ink, a)
            drawText(c, ch.toString(), editGlyphX[i], cy, tp)
        }
        bg.color = Colors.fade(theme.accent, a)
        c.drawRoundRect(cx - dp(0.9f), cy - size * 0.58f, cx + dp(0.9f), cy + size * 0.58f, dp(1f), dp(1f), bg)
        // An automatic gap belongs to the preceding syllable. After a typed apostrophe the
        // next letter goes into the following one. Keep the line clear of both separators.
        val letter = if (editCaret > 0 && editInput[editCaret - 1] != '\'') editCaret - 1 else editCaret
        if (letter in editInput.indices && editInput[letter] != '\'') {
            var start = letter
            var end = letter
            while (start > 0 && start !in editGaps && editInput[start - 1] != '\'') start--
            while (end < editInput.lastIndex && end + 1 !in editGaps && editInput[end + 1] != '\'') end++
            val y = cy + size * 0.66f
            c.drawRoundRect(editGlyphX[start], y, editGlyphX[end] + tp.measureText(editInput[end].toString()),
                y + dp(1.5f), dp(0.75f), dp(0.75f), bg)
        }
        c.restore()
        if (editPreview.isNotEmpty()) {
            val left = x + dp(16f)
            tp.textSize = sp(Ui.SMALL)
            val wordX = left + tp.measureText("首选") + dp(6f)
            if (right - wordX >= sp(Ui.TITLE) * 2) {
                tp.color = Colors.fade(theme.hint, a)
                drawText(c, "首选", left, cy, tp)
                tp.typeface = Ui.medium; tp.textSize = sp(Ui.TITLE); tp.color = Colors.fade(theme.ink, a)
                ellipsizer.set(tp)
                val word = android.text.TextUtils.ellipsize(editPreview, ellipsizer, right - wordX, android.text.TextUtils.TruncateAt.END)
                drawText(c, word, wordX, cy, tp)
                tp.typeface = Ui.regular
            }
        }
        val bw = chipWidth("完成")
        val bh = dp(Ui.BUTTON_H)
        val r = tmp.apply { set(width - bw - dp(8f), cy - bh / 2, width - dp(8f), cy + bh / 2) }
        drawChip(c, r, "完成", ChipStyle.PRIMARY, pressed = pressedDone, alpha = a)
        hits.add("done", r, slop = dp(4f))
    }

    private var pressedDone = false
    private var editScroll = 0f
    private var editSelecting = false

    private fun editCaretAt(x: Float): Int {
        var best = 0; var bd = Float.MAX_VALUE
        editPos.forEachIndexed { i, px -> val d = abs(px - editScroll - x); if (d < bd) { bd = d; best = i } }
        return best
    }

    // ---- touch ----
    private var downX = 0f
    private var downY = 0f
    private var vDrag = false
    private var lastX = 0f
    private var rowGesture = false
    private var dragging = false
    private var pressedCand = -1
    private var menuOpen = false
    private var vt: VelocityTracker? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    /** Where the pinyin-edit area ends (the 完成 button is to its right). */
    private val editLimit get() = width - chipWidth("完成") - dp(16f)

    private var patted = false
    private val patRunnable = Runnable {
        if (pressedTool != Tool.AI || mode != Mode.TOOLBAR) return@Runnable
        patted = true
        // the icon swims a little too
        if (Motion.on(prefs)) { tappedTool = Tool.AI; tapT.set(0f); tapT.animateTo(1f, dur(TAP_MS), Motion.LINEAR) }
        listener?.onKayPat()
        postInvalidateOnAnimation()
    }

    // A redraw can reorder the ordinary rows. While the finger is stationary, keep
    // the unique word and its annotation, never the number of the slot it occupied.
    private var movedTap = -1
    private var revising = false
    private var reviseAt = -1
    private var reviseEnd = -1

    private fun characterAt(x: Float): Int {
        val word = candidates.getOrNull(pressedCand) ?: return -1
        val cell = cells[pressedCand]
        if (cell.wordWidth <= 0f || word.length !in 2..64 || !word.all { it in '一'..'鿿' }) return -1
        return (((x + scrollX0 - cell.wordLeft) / cell.wordWidth) * word.length).toInt().coerceIn(word.indices)
    }

    private val longRunnable = Runnable {
        val i = pressedCand
        if (i < 0 || dragging || i >= candCount) return@Runnable
        // the associations' index is told the way their taps are: -1 for the first
        val base = listener?.candidateOptions(listenerIndex(i)).orEmpty()
        if (base.isEmpty()) return@Runnable
        val at = characterAt(downX)
        val word = candidates[i]
        val opts = if (mode == Mode.CANDIDATES && !expanded && at >= 0 && listener?.canRevise(word) == true)
            base.take(1) + Output("改「" + word[at] + "」", "§revise:$at:$word") + base.drop(1)
        else base
        locateIn(overlay)
        val r = RectF(cells[i].bounds).apply {
            offset(-scrollX0, 0f)
            intersect(0f, 0f, rowRight, height.toFloat())
            offset(layerOffset[0], layerOffset[1])
        }
        overlay?.showOptions(RectF(r.left, r.bottom + r.height(), r.right, r.bottom + r.height() * 2), r.height(), opts,
            downX + layerOffset[0], fingerY = downY + layerOffset[1], selectFirst = false)
        menuOpen = true
        listener?.onFeedback(Feel.POPUP)
    }

    private val rowRight get() = (width - dp(END_DP)).coerceAtLeast(0f)
    private val scrollMax get() = max(0f, contentW - rowRight)

    /** Rubber band: past either end the row follows the finger with growing resistance. */
    private fun rubber(over: Float): Float {
        val limit = dp(90f)
        return limit * (1f - 1f / (abs(over) / limit * 0.55f + 1f)) * if (over < 0) -1 else 1
    }

    private var rawScroll = 0f
    private var pressedTarget: String? = null
    private var pressedPreedit = false

    internal fun cancelCandidateTouch() {
        movedTap = -1
        revising = false
        pressedCand = -1
        pressedTarget = null
        pressedPreedit = false
        rowGesture = false
        dragging = false
        handler.removeCallbacks(longRunnable)
        if (menuOpen) overlay?.hideOptions()
        menuOpen = false
        overlay?.dismissMenu(this)
    }

    private fun candidateAt(x: Float, y: Float): Int {
        if (x < 0f || x >= rowRight) return -1
        val i = firstAfter(x + scrollX0)
        return if (i < candCount && cells[i].bounds.contains(x + scrollX0, y)) i else -1
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (vt == null) vt = VelocityTracker.obtain()
        vt?.addMovement(e)
        val list = mode == Mode.CANDIDATES || mode == Mode.PREDICTIONS
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                rowGesture = list && e.x >= 0f && e.x < rowRight && e.y >= dp(if (mode == Mode.CANDIDATES) 18f else 16f)
                // A tap on moving words stops them. Committing needs a deliberate second tap.
                val braking = rowGesture && !scroller.isFinished
                scroller.forceFinished(true)
                if (list) scrollX0 = scrollX0.coerceIn(0f, scrollMax)
                pressedTarget = null
                pressedPreedit = false
                downY = e.y; vDrag = false
                editSelecting = mode == Mode.EDIT && e.x < minOf(editLimit, editTextEnd + dp(12f))
                if (editSelecting) {
                    editCaret = editCaretAt(e.x); listener?.onEditCaret(editCaret); invalidate()
                    vt?.recycle(); vt = null
                    return true
                }
                downX = e.x; lastX = e.x; dragging = false; menuOpen = false
                rawScroll = scrollX0
                revising = false
                movedTap = -1
                pressedCand = if (rowGesture && !braking) candidateAt(e.x, e.y) else -1
                if (pressedCand >= 0) handler.postDelayed(longRunnable, LongPress.delay(450))
                val hit = hits.at(e.x, e.y)
                pressedTarget = hit
                pressedPreedit = mode == Mode.CANDIDATES && !revisableDraft && preeditRect.contains(e.x, e.y)
                pressedTool = hit?.takeIf { mode == Mode.TOOLBAR && it.startsWith("tool:") }?.let { Tool.of(it.removePrefix("tool:")) }
                patted = false
                if (pressedTool == Tool.AI) handler.postDelayed(patRunnable, 420)
                pressedGreet = hit?.takeIf { mode == Mode.GREETING && it.startsWith("greet:") }?.removePrefix("greet:")?.takeIf { it != "seen" }
                pressedClip = hit == "clip"
                pressedDone = hit == "done"
                pressedQuery = hit == "query"
                if (pressedCand >= 0 || hit != null || pressedPreedit) listener?.onFeedback(Feel.PRESS)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(e.x - downX) > slop || abs(e.y - downY) > slop) movedTap = -1
                if (abs(e.x - downX) > slop || abs(e.y - downY) > slop) handler.removeCallbacks(patRunnable)
                if (mode == Mode.EDIT && editSelecting) {
                    val p = editCaretAt(e.x.coerceIn(0f, editLimit.coerceAtLeast(0f)))
                    if (p != editCaret) { editCaret = p; listener?.onEditCaret(p); invalidate() }
                    return true
                }
                // Lift vertically from a character, then slide across the part to replace.
                if (mode == Mode.CANDIDATES && !expanded && rowGesture && pressedCand >= 0 && !menuOpen && !dragging &&
                    (revising || (downY - e.y > slop && downY - e.y > abs(e.x - downX)))) {
                    reviseAt = characterAt(downX)
                    if (reviseAt >= 0 && (revising || listener?.canRevise(candidates[pressedCand]) == true)) {
                        handler.removeCallbacks(longRunnable)
                        if (!revising) listener?.onFeedback(Feel.POPUP)
                        revising = true
                        reviseEnd = characterAt(e.x).coerceIn(reviseAt - 5, reviseAt + 5)
                        invalidate()
                        return true
                    }
                }
                // the toolbar, or the candidates over the opened grid, drag a resizable panel taller
                val grabs = mode == Mode.TOOLBAR || (mode == Mode.CANDIDATES && expanded && !dragging && !menuOpen)
                if (onVerticalDrag != null && grabs && !vDrag && abs(e.y - downY) > slop && abs(e.y - downY) > abs(e.x - downX)) {
                    vDrag = true; pressedTool = null; cancelCandidateTouch(); invalidate()
                    onVerticalDrag?.invoke(0, e.rawY - (e.y - downY), 0f)
                }
                if (vDrag) { onVerticalDrag?.invoke(1, e.rawY, 0f); return true }
                if (menuOpen) {
                    locateIn(overlay)
                    overlay?.moveSelection(e.x + layerOffset[0], e.y + layerOffset[1])
                    return true
                }
                if (list && !dragging && (abs(e.x - downX) > slop || abs(e.y - downY) > slop)) {
                    // A slide on the fixed pinyin line or expand button must not scroll the
                    // words. A vertical escape cancels a tap and its pending long press.
                    dragging = rowGesture && scrollMax > 0f && abs(e.x - downX) > abs(e.y - downY)
                    rowGesture = false
                    pressedTarget = null; pressedPreedit = false; pressedCand = -1
                    handler.removeCallbacks(longRunnable)
                    invalidate()
                }
                if (dragging) {
                    rawScroll -= e.x - lastX
                    scrollX0 = when {
                        rawScroll < 0 -> rubber(rawScroll)
                        rawScroll > scrollMax -> scrollMax + rubber(rawScroll - scrollMax)
                        else -> rawScroll
                    }
                    invalidate()
                }
                lastX = e.x
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longRunnable)
                handler.removeCallbacks(patRunnable)
                pressedGreet = null
                // held 小K: the pat was the whole gesture
                if (movedTap >= 0) {
                    val i = movedTap
                    movedTap = -1
                    if (mode == Mode.CANDIDATES && abs(e.x - downX) <= slop && abs(e.y - downY) <= slop)
                        listener?.onCandidate(listenerIndex(i))
                    vt?.recycle(); vt = null; invalidate()
                    return true
                }
                if (revising && pressedCand in candidates.indices) {
                    val word = candidates[pressedCand]
                    val use = downY - e.y >= max(slop.toFloat(), dp(16f))
                    cancelCandidateTouch()
                    vt?.recycle(); vt = null; invalidate()
                    if (use) listener?.onRevise(word, minOf(reviseAt, reviseEnd), maxOf(reviseAt, reviseEnd))
                    return true
                }
                if (patted) { patted = false; pressedTool = null; invalidate(); vt?.recycle(); vt = null; return true }
                if (editSelecting) { editSelecting = false; vt?.recycle(); vt = null; return true }
                if (vDrag) {
                    vt?.computeCurrentVelocity(1000)
                    onVerticalDrag?.invoke(2, e.rawY, vt?.yVelocity ?: 0f)
                    vDrag = false; vt?.recycle(); vt = null; invalidate()
                    return true
                }
                when {
                    menuOpen -> {
                        val cell = pressedCand
                        menuOpen = false
                        // A sticky menu may outlive another online result. Resolve at selection time.
                        overlay?.finishMenu(this) { listener?.onCandidateOption(listenerIndex(cell), it) }
                    }
                    dragging -> {
                        vt?.computeCurrentVelocity(1000)
                        if (scrollX0 < 0 || scrollX0 > scrollMax) {
                            // spring back from the stretched edge
                            scroller.springBack(scrollX0.toInt(), 0, 0, scrollMax.toInt(), 0, 0)
                        } else {
                            scroller.fling(scrollX0.toInt(), 0, -(vt?.xVelocity ?: 0f).toInt(), 0, 0, scrollMax.toInt(), 0, 0, dp(36f).toInt(), 0)
                        }
                        postInvalidateOnAnimation()
                    }
                    pressedPreedit && preeditRect.contains(e.x, e.y) && mode == Mode.CANDIDATES && abs(e.x - downX) < slop -> {
                        tp.textSize = preeditSize; tp.typeface = Ui.regular
                        val x = e.x - preeditLeft
                        listener?.onPreeditTap(preeditIndexAt(x))
                    }
                    pressedCand >= 0 -> {
                        val i = pressedCand
                        if (list && candidateAt(e.x, e.y) == i) {
                            listener?.onCandidate(listenerIndex(i))
                        }
                    }
                    else -> pressedTarget?.takeIf { it == hits.at(e.x, e.y) }?.let { tap(it) }
                }
                dragging = false; rowGesture = false
                pressedCand = -1; pressedTarget = null; pressedPreedit = false
                pressedTool = null; pressedClip = false; pressedDone = false; pressedQuery = false
                vt?.recycle(); vt = null
                invalidate()
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                revising = false
                editSelecting = false
                if (vDrag) { onVerticalDrag?.invoke(2, e.rawY, 0f); vDrag = false }
                handler.removeCallbacks(longRunnable)
                handler.removeCallbacks(patRunnable); patted = false
                if (dragging) { scroller.springBack(scrollX0.toInt(), 0, 0, scrollMax.toInt(), 0, 0); postInvalidateOnAnimation() }
                cancelCandidateTouch()
                pressedCand = -1; pressedTool = null; pressedClip = false; pressedDone = false; pressedQuery = false
                vt?.recycle(); vt = null; invalidate()
            }
        }
        return true
    }

    private fun preeditAdvance(offset: Int): Float =
        tp.getRunAdvance(preedit, 0, preedit.length, 0, preedit.length, false, offset.coerceIn(0, preedit.length))

    private fun preeditIndexAt(x: Float): Int {
        var left = 0
        var right = preedit.length
        while (left < right) {
            val middle = (left + right) / 2
            val boundary = (preeditAdvance(middle) + preeditAdvance(middle + 1)) / 2f
            if (x < boundary) right = middle else left = middle + 1
        }
        return left
    }

    private fun tap(id: String) {
        val l = listener ?: return
        when {
            id.startsWith("tool:") -> {
                val tool = Tool.of(id.removePrefix("tool:")) ?: return
                if (Motion.on(prefs)) { tappedTool = tool; tapT.set(0f); tapT.animateTo(1f, dur(TAP_MS), Motion.LINEAR); postInvalidateOnAnimation() }
                l.onTool(tool)
            }
            id == "expand" -> l.onExpand()
            id == "greet:chat" -> l.onGreeting("chat")
            id.startsWith("greet:") -> l.onGreeting("seen")
            id == "dismiss" -> l.onDismissSuggestions()
            id == "query" -> l.onQueryAction()
            id == "clip" -> l.onClipChip(clipText)
            id == "seg:0" -> l.onNumMode("simple")
            id == "seg:1" -> l.onNumMode("sci")
            id == "fmt:0" -> l.onMathFormat("uni")
            id == "fmt:1" -> l.onMathFormat("tex")
            id == "result" -> resultChip?.let { l.onResultChip(it) }
            id == "money" -> moneyChip?.let { (n, w) -> l.onMoneyChip(n, w) }
            id == "toolUndo" -> undoAction?.let { dismissUndo(); it() }
            id == "hideUndo" -> dismissUndo()
            id == "done" -> l.onEditDone()
            id == "message" -> l.onMessageTap()
            id.startsWith("hint:") -> {
                prefs.state.edit().putBoolean("seen_" + id.removePrefix("hint:"), true).apply()
                fade.set(0.6f); fade.animateTo(1f, dur(Motion.SWAP))
            }
        }
    }
}
