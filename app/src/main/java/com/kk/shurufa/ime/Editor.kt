package com.kk.shurufa.ime

import android.icu.text.BreakIterator
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import com.kk.shurufa.Prefs
import com.kk.shurufa.keyboard.EnterAction
import kotlin.math.abs

/**
 * Everything the keyboard writes into the app's field goes through here: text (with bracket
 * pairing and a caret marker ‸), deletion, clearing, the keyboard's own undo, caret movement that
 * stops at the edges of the text, and the record of typed characters 删除后联想 reads.
 */
class Editor(private val ime: InputMethodService, private val prefs: Prefs) {
    private val history = EditHistory()
    private val ic: InputConnection? get() = ime.currentInputConnection

    /**
     * Sends an image as content (what chat apps take for a pasted picture). False when the field
     * says it takes no image of this type, or the app turned it down.
     */
    fun commitImage(uri: android.net.Uri, mime: String): Boolean { dirty();
        val info = ime.currentInputEditorInfo ?: return false
        val ic = ic ?: return false
        val accepted = EditorInfoCompat.getContentMimeTypes(info)
        if (accepted.none { android.content.ClipDescription.compareMimeTypes(mime, it) }) return false
        val content = InputContentInfoCompat(uri, android.content.ClipDescription("图片", arrayOf(mime)), null)
        return InputConnectionCompat.commitContent(ic, info, content, InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
    }

    /** 打字数据: where what is written is counted; off in fields that ask not to be learned from. */
    var stats: TypingStats? = null
    var recording = true

    private fun record(text: String, source: TypingStats.Source, words: Boolean = true) {
        if (recording) stats?.record(text, source, words)
    }

    /** A Russian or English word just finished, for the word cloud of 打字数据. */
    fun countWord(word: String) { if (recording) stats?.word(word) }

    /** Selection as last reported by the editor. */
    var selStart = 0
        private set
    var selEnd = 0
        private set
    val hasSelection get() = selStart != selEnd
    /** 选择模式 of the edit panel: caret moves extend the selection. */
    var selectMode = false

    /**
     * The app says where its selection is now, and where it was ([oldStart], [oldEnd]; -1 when
     * not said). The keyboard's own edits and the space-key trackpad's steps come faster than the
     * app reports them: the report of an earlier one must not take the caret back from where the
     * later ones already put it. A report that goes from where the keyboard's edits started to where
     * one of them put the caret confirms what it knows of the field (several edits can come in one
     * report); any other means the field moved on its own (a tap, the app's own change), and what
     * was known of it is read again. Returns whether the report was of the keyboard's own edits.
     */
    fun onSelection(start: Int, end: Int, oldStart: Int = -1, oldEnd: Int = -1): Boolean {
        // An unchanged cursor doesn't confirm a round trip through another position.
        // Apps may have replaced the whole field while leaving the caret in the same place.
        if (ahead.isNotEmpty() && start == end && start != oldStart && oldStart == oldEnd && oldStart == aheadFrom) {
            val i = ahead.indexOf(end)
            if (i >= 0) {
                // A fresh read made during an outstanding replacement describes the text at
                // read time, not the result of a later batch. Matching offsets can't certify it.
                if (known == Known.READ || (!reporting && i > 0)) beforeCache = null
                repeat(i + 1) { aheadFrom = ahead.removeFirst() }
                reporting = true; aheadSince = SystemClock.uptimeMillis()
                if (ahead.isNotEmpty()) return true
                selStart = start; selEnd = end; caretStale = false
                if (known == Known.EXPECTED) known = Known.READ
                return true
            }
        }
        if (start != selStart || end != selEnd) generated.clear()
        ahead.clear()
        selStart = start; selEnd = end; beforeCache = null; caretStale = false
        return false
    }
    /** Where the keyboard's own edits and steps put the caret, in order, not yet reported back by the app. */
    private val ahead = ArrayDeque<Int>()
    /** Where the caret was before the first of [ahead]: what the app's report of it says it came from. */
    private var aheadFrom = -1
    /** When the app last confirmed one of [ahead] (or the first of them was made). */
    private var aheadSince = 0L
    /** This field's app reports where its caret goes (some never do): what the keyboard works out can be trusted. */
    private var reporting = false
    /** The field changed (or a key went to it) since the app last said where the caret is. */
    private var caretStale = false

    /**
     * No edit of the keyboard's own is waiting for the app's report: a report that comes now is of
     * something else (a tap, the app's own change). False while one is, or when the keyboard changed
     * the field without working out where the caret went.
     */
    val settled get() = ahead.isEmpty() && !caretStale

    /** Pinyin is shown in the field as composing text (内嵌拼音). */
    val composingInField get() = composingShown

    /** Where the caret is, as far as the keyboard knows (a caret, no selection); -1 when it does not. */
    private fun caretNow() = if (!caretStale && selStart == selEnd) selEnd else -1

    /** The keyboard's own edit or step moved the caret [from] → [to]: known now, the app's report of it awaited. */
    private fun expect(from: Int, to: Int) {
        if (ahead.size >= MAX_AHEAD) {
            // the app is not saying where its caret goes: nothing of the field is taken as known
            ahead.clear(); beforeCache = null; caretStale = true
            return
        }
        if (ahead.isEmpty()) { aheadFrom = from; aheadSince = SystemClock.uptimeMillis() }
        ahead.addLast(to)
        selStart = to; selEnd = to; caretStale = false
    }

    /** Drops the selection to a caret at its end. */
    fun collapseSelection() {
        val end = extractedRange()?.second ?: selEnd
        if (end >= 0) setRange(end, end)
    }

    /** The first offset is the anchor even when it is on the right. Only text replacement
     * wants sorted offsets. Never sort offsets used for moving or restoring a selection. */
    private fun extractedRange(): Pair<Int, Int>? {
        val et = ic?.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = 64 }, 0) ?: return null
        if (et.selectionStart < 0 || et.selectionEnd < 0 || et.startOffset < 0) return null
        return (et.startOffset + et.selectionStart) to (et.startOffset + et.selectionEnd)
    }

    private fun setRange(anchor: Int, end: Int): Boolean {
        if (anchor < 0 || end < 0 || ic?.setSelection(anchor, end) != true) return false
        onSelection(anchor, end)
        return true
    }

    /** A new field: nothing to undo, nothing selected on purpose, nothing known of how its app reports. */
    fun reset() {
        dirty(); ahead.clear(); reporting = false
        generated.clear()
        history.clear(); selectMode = false; charLog.clear(); deletedRun.clear()
    }

    /**
     * The text before the caret. Each read is a call into the app that waits for the app's main
     * thread, which right after a key is busy showing it: reading on every key is what makes typing
     * lag in a heavy app. So what was read is kept, and the keyboard's own edits are added to it
     * (see [known]); the field is read again only when it may have changed in a way not seen.
     */
    fun textBefore(n: Int): String {
        if (n <= 0) return ""
        val c = beforeCache
        if (c != null && (n <= beforeAsked || c.length < beforeAsked)) return if (c.length <= n) c else c.substring(c.length - n)
        val t = read(n) ?: return ""
        return if (t.length <= n) t else t.substring(t.length - n)
    }

    /** Reads the text before the caret and keeps it; null when the editor does not say. */
    private fun read(n: Int): String? {
        // one read serves every later one (the longest are 云联想's 80 characters)
        val ask = maxOf(n, 128)
        val t = ic?.getTextBeforeCursor(ask, 0)?.toString() ?: return null
        beforeCache = t; beforeAsked = ask; known = Known.READ
        return t
    }

    /**
     * The last [beforeAsked] characters before the caret (all of them when there are fewer), as
     * known; null when the field must be read.
     */
    private var beforeCache: String? = null
    private var beforeAsked = 0

    /** How [beforeCache] came to be known, which decides whether it outlasts the key. */
    private enum class Known {
        /** Read from the field, or worked out and then confirmed by the app: any change since is reported. */
        READ,
        /** Worked out from the keyboard's own edits, their reports awaited ([ahead]). */
        EXPECTED,
        /** Worked out where the caret was not known, so no report can confirm it: good for this key only. */
        THIS_KEY,
    }
    private var known = Known.READ

    /**
     * A key begins. What was known of the field serves it, unless it may be out of date: worked
     * out without a report to confirm it, or in an app that has not confirmed the keyboard's edits
     * (it never reports, or has fallen behind: a field that turned a character down says nothing).
     */
    fun nextKey() {
        val keep = when (known) {
            Known.READ -> true
            Known.EXPECTED -> reporting && ahead.isNotEmpty() && SystemClock.uptimeMillis() - aheadSince <= UNCONFIRMED_MS
            Known.THIS_KEY -> false
        }
        if (!keep) beforeCache = null
    }

    /** What the keyboard knew of the field before an edit, and where the caret was: see [learned]. */
    private fun knownBefore(): String? = beforeCache?.takeIf { !composingShown }

    /**
     * After an edit at [at] (-1: not known) that left [text] before the caret ([asked] as in
     * [beforeAsked]) and the caret at [caret]: kept as known, to be confirmed by the app.
     */
    private fun learned(text: String?, asked: Int, at: Int, caret: Int) {
        if (text != null) { beforeCache = text; beforeAsked = asked }
        if (at >= 0) { expect(at, caret); known = Known.EXPECTED } else known = Known.THIS_KEY
    }

    /** What is known to be before the caret, without asking the app for it ("" when nothing is): for hints that must not wait. */
    fun known(n: Int): String = beforeCache?.takeLast(n).orEmpty()

    /** Read now, not kept: for reads in the middle of a change (what was read would be stale right after). */
    private fun raw(n: Int) = ic?.getTextBeforeCursor(n, 0)?.toString().orEmpty()
    /** The field is about to change (or did) in a way the keyboard does not work out: it is read again. */
    fun dirty() { beforeCache = null; caretStale = true }
    fun textAfter(n: Int) = ic?.getTextAfterCursor(n, 0)?.toString().orEmpty()
    fun selectedText(): String? = ic?.getSelectedText(0)?.toString()

    /** Absolute selection (start, end) in the field, or null when the editor does not say. */
    fun selection(): Pair<Int, Int>? {
        // only the offsets are wanted: an editor that honours the hint sends a few characters, not
        // the whole document (a long one is a lot to send for each bracket typed)
        val (a, b) = extractedRange() ?: return null
        return minOf(a, b) to maxOf(a, b)
    }

    /** All of the field's text, when the editor shares it. */
    fun allText(): String? = ic?.getExtractedText(ExtractedTextRequest(), 0)
        ?.takeIf { it.startOffset == 0 && it.partialStartOffset < 0 }?.text?.toString()

    fun matchesBefore(text: String): Boolean = raw(text.length) == text

    // ---- writing ----

    private fun selectedWithStyles(): CharSequence? {
        val conn = ic ?: return null
        val styled = runCatching { conn.getSelectedText(InputConnection.GET_TEXT_WITH_STYLES) }.getOrNull()
        return (styled?.takeIf { it.isNotEmpty() } ?: conn.getSelectedText(0))?.let(ClipFormatting::clean)
    }

    /** Clipboard text is literal, including ‸ and brackets. A paste is one undo step even
     * when it is a single character, and undo must restore a selection that it replaced. */
    fun pasteLiteral(text: CharSequence): Boolean {
        val connection = ic ?: return false
        if (text.isEmpty()) return false
        val old = if (secret) null else selectedWithStyles()
        val unknownSelection = !caretStale && hasSelection && old.isNullOrEmpty()
        dirty()
        if (!connection.commitText(text, 1)) return false
        composingShown = false
        // Pasted text has no pronunciation history. Avoid copying long clips character by character.
        charLog.clear()
        deletedRun.clear()
        if (secret || unknownSelection) history.clear()
        else history.push(
            if (old.isNullOrEmpty()) EditHistory.Op.Insert(text.toString()) else EditHistory.Op.Replace(old, text.toString()),
            isolated = true,
        )
        if (!secret) record(text.toString(), TypingStats.Source.PASTE, words = false)
        return true
    }

    /** Opening offsets belong to this input session only. Never infer ownership from
     * two matching characters in a document the user opened. */
    private val generated = linkedMapOf<Int, String>()
    private fun rememberPair(at: Int, opening: String) {
        if (at < 0) return
        generated[at] = opening
        if (generated.size > 24) generated.remove(generated.keys.first())
    }

    private fun mayPair(text: String): Boolean {
        if (secret || text.length !in 1..2) return false
        if (text !in CLOSERS && text.take(1) !in PAIRS) return false
        if (!prefs.autoPair) return false
        val info = ime.currentInputEditorInfo ?: return true
        return Fields.kind(info) == null && !Fields.asciiOnly(info)
    }

    /** Existing prose to the right probably already contains the intended contents.
     * An explicit two-character key always requests both halves. */
    private fun pairAtBoundary(open: String, right: String?): Boolean {
        if (right == null) return false
        val next = right.firstOrNull() ?: return true
        if (next.isWhitespace() || next in "，。、；：！？…,.!?;:") return true
        if (right !in CLOSERS) return false
        val left = raw(1)
        return PAIRS[left] == right && (right != PAIRS[open] || left == open)
    }

    /**
     * Types [text]: commits it (pairing brackets when [pairable]) and records it for undo.
     * [syllables] are the pinyin that produced its Chinese characters (for 删除后联想).
     */
    fun type(text: String, pairable: Boolean = true, syllables: List<String>? = null, source: TypingStats.Source = TypingStats.Source.TYPED) {
        if (pairable && (hasSelection || caretStale) && mayPair(text)) {
            val opening = text.take(1)
            val closing = PAIRS[opening]
            if (closing != null && (text == opening || text == opening + closing)) {
                val old = selectedWithStyles()
                if (!old.isNullOrEmpty()) {
                    val conn = ic ?: return
                    val range = selection()
                    if (range != null && range.second - range.first != old.length) return
                    if (range == null && !hasSelection) return
                    val start = range?.first ?: minOf(selStart, selEnd)
                    val wrapped = android.text.SpannableStringBuilder(opening).append(old).append(closing)
                    dirty()
                    conn.beginBatchEdit()
                    try {
                        if (!conn.commitText(wrapped, 1)) return
                        val pos = start + opening.length + old.length
                        val inside = conn.setSelection(pos, pos)
                        val end = if (inside) pos else pos + closing.length
                        onSelection(end, end)
                        history.push(EditHistory.Op.Insert(if (inside) opening + old else wrapped.toString(),
                            if (inside) closing else "", old), isolated = true)
                    } finally { conn.endBatchEdit() }
                    record(opening + closing, source)
                    return
                }
                if (hasSelection && !caretStale) return
            }
        }
        // (what was read of the field is let go in commit, which knows what it becomes)
        tryType(text, pairable, syllables, source)
    }

    /** A candidate has no editor-side effects until the field accepts it. */
    fun tryType(text: String, pairable: Boolean = false, syllables: List<String>? = null,
                source: TypingStats.Source = TypingStats.Source.TYPED): Boolean {
        val tail = commit(text, pairable, syllables, source) ?: return false
        history.push(EditHistory.Op.Insert(tail.first, tail.second))
        return true
    }

    /**
     * Commits [text] without recording it; `‸` marks where the caret should land. Returns what
     * went in before and after the caret, or null when nothing did.
     */
    fun commit(text: String, pairable: Boolean = true, syllables: List<String>? = null, source: TypingStats.Source = TypingStats.Source.TYPED): Pair<String, String>? {
        // what was known before, if anything: with the text added it is what the field holds
        // before the caret after it (unless pinyin was shown in the field, which goes)
        val had = knownBefore()
        val hadAsked = beforeAsked
        val at = if (composingShown) -1 else caretNow()
        dirty()
        val ic = ic ?: return null
        var t = text
        var paired = false
        if (pairable && !hasSelection && mayPair(text)) {
            val right = ic.getTextAfterCursor(1, 0)?.toString()
            if (t in CLOSERS && right == t) { moveBy(1); return null }
            val opening = t.take(1)
            val closing = PAIRS[opening]
            if (closing != null && (t == opening + closing || (t == opening && pairAtBoundary(opening, right)))) {
                t = opening + "‸" + closing
                paired = true
            }
        }
        val idx = t.indexOf('‸')
        val clean = t.replace("‸", "")
        fun accepted() {
            logChars(text.replace("‸", ""), syllables)
            record(clean, source)
        }
        if (idx < 0 || idx >= clean.length) {
            if (!ic.commitText(clean, 1)) return null
            accepted()
            composingShown = false
            learned(had?.let { (it + clean).takeLast(hadAsked) }, hadAsked, at, at + clean.length)
            return clean to ""
        }
        // read the position before the edit: inside a batch edit the editor may report stale values
        val start = selection()?.first ?: at.takeIf { paired && it >= 0 }
        ic.beginBatchEdit()
        try {
            if (!ic.commitText(clean, 1)) return null
            accepted()
            composingShown = false
            if (start != null && ic.setSelection(start + idx, start + idx)) {
                expect(start, start + idx)
                if (paired) rememberPair(start, clean.take(idx))
            } else repeat(clean.length - idx) { ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_LEFT) }
        } finally { ic.endBatchEdit() }
        return clean.substring(0, idx) to clean.substring(idx)
    }

    /** Replace a confirmed selection only. No fallback to inserting at a caret. */
    internal fun replaceSelection(expected: String, replacement: String, start: Int, end: Int): Boolean {
        val conn = ic ?: return false
        if (secret || expected.isEmpty() || replacement.isEmpty() || composingShown) return false
        conn.beginBatchEdit()
        try {
            if (selection() != (start to end)) return false
            val old = selectedWithStyles() ?: return false
            if (ic !== conn || old.toString() != expected || !conn.commitText(replacement, 1)) return false
            dirty()
            charLog.clear()
            deletedRun.clear()
            history.push(EditHistory.Op.Replace(old, replacement), isolated = true)
            record(replacement, TypingStats.Source.TYPED)
            return true
        } finally { conn.endBatchEdit() }
    }

    /** Replaces the same text that the tool read, keeping replacement as one undo step. */
    fun replaceMatched(text: String, expected: String, wholeField: Boolean): Boolean {
        val ic = ic ?: return false
        val old = if (wholeField) allText() else ic.getSelectedText(0)?.toString()
        if (old != expected) return false
        dirty()
        ic.beginBatchEdit()
        try {
            if (wholeField && !ic.setSelection(0, expected.length)) return false
            if (!ic.commitText(text, 1)) return false
        } finally { ic.endBatchEdit() }
        history.push(EditHistory.Op.Replace(expected, text))
        record(text, TypingStats.Source.AI)
        return true
    }

    /** Puts [text] after the selection (or at the caret), leaving the selection's text alone. */
    fun insertAfterSelection(text: String): Boolean {
        val ic = ic ?: return false
        val selected = ic.getSelectedText(0)
        val end = if (!selected.isNullOrEmpty()) {
            selection()?.second ?: (if (!caretStale && hasSelection) maxOf(selStart, selEnd) else return false)
        } else null
        dirty()
        ic.beginBatchEdit()
        try {
            if (end != null && !ic.setSelection(end, end)) return false
            if (!ic.commitText(text, 1)) return false
        } finally { ic.endBatchEdit() }
        history.push(EditHistory.Op.Insert(text), isolated = true)
        record(text, TypingStats.Source.AI)
        return true
    }

    /** Shows [text] as composing text (replaced by the next compose or commit). */
    fun compose(text: String) { dirty(); composingShown = text.isNotEmpty(); composed = text; ic?.setComposingText(text, 1) }
    /** Pinyin is shown in the field (内嵌拼音), as composing text. */
    private var composingShown = false
    private var composed = ""

    /** The text before the caret without the pinyin shown in the field (内嵌拼音), if it is. */
    fun textBeforeComposing(n: Int): String {
        if (!composingShown) return textBefore(n)
        return textBefore(n + composed.length).removeSuffix(composed).takeLast(n)
    }

    fun finishComposingText() { dirty(); composingShown = false; ic?.finishComposingText() }

    /** The preview lives in the panel. Only a final sentence may replace selected text. */
    fun commitVoice(deleteBefore: Int, text: String): Boolean {
        if (secret || text.isBlank()) return false
        val connection = ic ?: return false
        val selected = selectedWithStyles() ?: ""
        val old = if (selected.isNotEmpty() || deleteBefore <= 0) selected else raw(deleteBefore)
        val replacePrefix = selected.isEmpty() && old.isNotEmpty()
        val end = if (replacePrefix) selection()?.second ?: return false else 0
        dirty()
        connection.beginBatchEdit()
        try {
            if (replacePrefix && !connection.setSelection(end - old.length, end)) return false
            if (!connection.commitText(text, 1)) {
                if (replacePrefix) connection.setSelection(end, end)
                return false
            }
        } finally { connection.endBatchEdit() }
        composingShown = false
        charLog.clear()
        deletedRun.clear()
        history.push(if (old.isEmpty()) EditHistory.Op.Insert(text) else EditHistory.Op.Replace(old, text), isolated = true)
        record(text, TypingStats.Source.VOICE)
        return true
    }

    /** Deletes [text] when it is right before the caret. */
    fun deleteIfBefore(text: String) { dirty();
        val ic = ic ?: return
        if (text.isNotEmpty() && raw(text.length) == text) ic.deleteSurroundingText(text.length, 0)
    }

    /** Deletes [before] characters, then types [text]: one step for undo. */
    fun replaceBefore(before: Int, text: String, source: TypingStats.Source = TypingStats.Source.TYPED, expected: String? = null): Boolean {
        val ic = ic ?: return false
        val old = raw(before)
        if (expected != null && (old != expected || !ic.getSelectedText(0).isNullOrEmpty())) return false
        val at = if (composingShown) -1 else caretNow()
        dirty()
        ic.beginBatchEdit()
        // where a plain delete does not reach the page (Samsung Notes), the characters are selected and replaced
        val et = if (app in stubborn) ic.getExtractedText(ExtractedTextRequest(), 0) else null
        try {
            val ready = if (et != null) {
                val end = et.startOffset + maxOf(et.selectionStart, et.selectionEnd)
                ic.setSelection(end - old.length, end)
            } else ic.deleteSurroundingText(before, 0)
            if (!ready) return false
            if (!ic.commitText(text, 1)) {
                if (et != null) ic.setSelection(et.startOffset + et.selectionEnd, et.startOffset + et.selectionEnd)
                else if (old.isNotEmpty()) ic.commitText(old, 1)
                return false
            }
            // Even in a batch some editors report both the deletion and the insertion.
            // Treat both as ours so the second tap's undo and the third tap still work.
            if (et == null && at >= before && old.length == before) {
                val start = at - before
                if (before > 0) expect(at, start)
                if (text.isNotEmpty()) expect(start, start + text.length)
            }
        } finally { ic.endBatchEdit() }
        history.push(EditHistory.Op.Replace(old, text))
        // what it adds (the rest of a word picked from the suggestions) is counted; a word
        // corrected in place was counted as it was typed
        if (source != TypingStats.Source.TYPED) record(text, source)
        else if (text.length > old.length) record(text.substring(old.length), source, words = false)
        return true
    }

    /**
     * Deletes what is before the caret (or the selection). Returns false when there was plainly
     * nothing left to delete, so a held backspace can stop buzzing.
     *
     * Editors that will not say what is before the caret, or refuse the delete, get a real ⌫ key,
     * which every editor handles. A few apps take a delete into the text they show the keyboard
     * but never onto the page ([stubborn]): there the character is selected and replaced instead.
     */
    fun deleteBackward(): Boolean {
        // what is known before the caret serves (a held key deletes many times a second, and each
        // read would wait for the app); a selection goes whole, by what the app says it is
        val at = if (composingShown || hasSelection) -1 else caretNow()
        val had = knownBefore()?.takeIf { NEAR <= beforeAsked || it.length < beforeAsked }
        dirty()
        val ic = ic ?: return false
        val info = ime.currentInputEditorInfo
        if (info?.inputType == InputType.TYPE_NULL) { ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL); return true }
        // A selected span is a separate, reversible edit, even during a held delete.
        // deleteSurroundingText would remove unselected text on either side instead.
        if (hasSelection) {
            val selected = if (secret) null else selectedWithStyles()
            if (selected.isNullOrEmpty() || !ic.commitText("", 1)) {
                ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
                return true
            }
            history.push(EditHistory.Op.Delete(selected.toString(), selected.takeIf { it is android.text.Spanned }), isolated = true)
            charLog.clear(); deletedRun.clear()
            if (selected.length == abs(selStart - selEnd)) {
                val start = minOf(selStart, selEnd)
                onSelection(start, start)
            }
            return true
        }
        if (app in stubborn) return deleteBySelecting(ic)
        var window = had ?: read(NEAR)
            ?: run { ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL); return true }
        // at the start, as far as the field says: the key still goes, for what it cannot show
        if (window.isEmpty()) { ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL); return false }
        var from = deletedFrom(window)
        if (from == 0 && window.length >= beforeAsked && beforeAsked < LINE_WINDOW) {
            // The cached window may start halfway through a long sequence of combining marks.
            window = read(LINE_WINDOW) ?: window
            from = deletedFrom(window)
        }
        val asked = beforeAsked
        if (window.isEmpty() || from == 0 && window.length >= asked) {
            dirty()
            ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            return true
        }
        val last = window.substring(from)
        val close = PAIRS[last]
        val pos = if (close != null && generated.isNotEmpty() && prefs.autoPair && !secret)
            selection()?.takeIf { it.first == it.second }?.first ?: at else -1
        val pair = pos > 0 && generated[pos - last.length] == last && textAfter(1) == close && raw(last.length) == last
        val ok = if (pair) ic.deleteSurroundingText(last.length, 1)
            else ic.deleteSurroundingTextInCodePoints(last.codePointCount(0, last.length), 0) || ic.deleteSurroundingText(last.length, 0)
        if (!ok) {
            dirty()
            ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            return true
        }
        if (pair) {
            generated.remove(pos - last.length)
            history.push(EditHistory.Op.Delete(last, tail = close), isolated = true)
        } else history.push(EditHistory.Op.Delete(last))
        // what is before the caret now: what was, without what went (one fewer known, so a run of
        // deletes reads the field again when what was read runs out)
        learned(window.substring(0, from), asked - last.length, at, at - last.length)
        onCharDeleted(last)
        return true
    }

    /** Where one backspace deletes from: the character before [end], and the whole of …… or ——, which are one mark each though two characters long. */
    private fun deletedFrom(text: String, end: Int = text.length): Int =
        if (end >= 2 && (text[end - 1] == '…' || text[end - 1] == '—') && text[end - 2] == text[end - 1]) end - 2 else previousGrapheme(text, end)

    /** Match the caret's ICU boundaries, including CRLF, accents, skin tones and joined emoji.
     * The common plain-text path avoids constructing a break iterator on every repeat. */
    private fun previousGrapheme(text: String, end: Int = text.length): Int {
        if (end <= 0) return 0
        fun plain(c: Char) = c in ' '..'~' || c in '\u4e00'..'\u9fff' || c in '\u0410'..'\u044f'
        if (plain(text[end - 1]) && (end == 1 || plain(text[end - 2]))) return end - 1
        return BreakIterator.getCharacterInstance().run {
            setText(text)
            preceding(end).coerceAtLeast(0)
        }
    }

    /**
     * Apps whose editor deletes only by replacing a selection (see [deleteBackward]). Samsung Notes
     * is known: it takes a delete into the text it shows the keyboard but never onto the page,
     * while a selection replaced by nothing (上滑清空, a selection deleted) works.
     */
    private val stubborn = hashSetOf("com.samsung.android.app.notes", "com.samsung.android.app.memo")

    /** Deletes the selection, or the character before the caret, by selecting it and putting nothing in its place. */
    private fun deleteBySelecting(ic: InputConnection): Boolean {
        val et = ic.getExtractedText(ExtractedTextRequest(), 0)
        val text = et?.text
        if (et == null || text == null) {
            // no full text: the caret as the editor last reported it, and the character before it
            val before = ic.getTextBeforeCursor(NEAR, 0)?.toString()
            if (before.isNullOrEmpty() || selEnd <= 0) { ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL); return !before.isNullOrEmpty() || before == null }
            val gone = before.substring(deletedFrom(before))
            return removeRange(ic, selEnd - gone.length, selEnd, gone)
        }
        val s = minOf(et.selectionStart, et.selectionEnd).coerceIn(0, text.length)
        val e = maxOf(et.selectionStart, et.selectionEnd).coerceIn(0, text.length)
        val from = if (s != e) s else if (e > 0) deletedFrom(text.toString(), e) else return false
        return removeRange(ic, et.startOffset + from, et.startOffset + e, text.subSequence(from, e).toString())
    }

    private fun removeRange(ic: InputConnection, start: Int, end: Int, gone: String): Boolean {
        ic.beginBatchEdit()
        try {
            if (start < 0 || !ic.setSelection(start, end) || !ic.commitText("", 1)) return false
        } finally { ic.endBatchEdit() }
        history.push(EditHistory.Op.Delete(gone))
        onCharDeleted(gone)
        onSelection(start, start)
        return true
    }

    /** 上滑清空: the whole field, undoable. Returns false when there was nothing to clear. */
    fun clearAll(): Boolean {
        val ic = ic ?: return false
        val et = ic.getExtractedText(ExtractedTextRequest().apply { flags = InputConnection.GET_TEXT_WITH_STYLES }, 0)
        val full = et?.text
        val original = if (et != null && full != null) {
            // A partial window is not the whole field. Selecting 0..window.length would
            // erase unrelated text and leave a different fragment in the undo stack.
            if (et.startOffset != 0 || et.partialStartOffset >= 0) return false
            EditHistory.Op.Clear(ClipFormatting.clean(full), et.selectionStart, et.selectionEnd)
        } else {
            // Before/after omit the entire selection. Capture it too, in reading order,
            // keeping both directional offsets for undo.
            val limit = 10_000
            val before = ic.getTextBeforeCursor(limit, InputConnection.GET_TEXT_WITH_STYLES) ?: return false
            val after = ic.getTextAfterCursor(limit, InputConnection.GET_TEXT_WITH_STYLES) ?: return false
            if (before.length >= limit || after.length >= limit) return false
            val selected = selectedWithStyles() ?: ""
            if (!caretStale && selStart >= 0 && selEnd >= 0 &&
                (minOf(selStart, selEnd) != before.length || selected.length != abs(selEnd - selStart))) return false
            val left = before.length
            val right = left + selected.length
            val text = ClipFormatting.clean(android.text.SpannableStringBuilder(before).append(selected).append(after))
            if (selStart > selEnd) EditHistory.Op.Clear(text, right, left) else EditHistory.Op.Clear(text, left, right)
        }
        if (original.text.isEmpty()) return false
        dirty()
        ic.beginBatchEdit()
        try {
            if (full == null && original.anchor == original.cursor) {
                if (!ic.deleteSurroundingText(original.cursor, original.text.length - original.cursor)) return false
            } else if (!ic.setSelection(0, original.text.length)) {
                return false
            } else if (!ic.commitText("", 1)) {
                ic.setSelection(original.anchor, original.cursor)
                return false
            }
        } finally { ic.endBatchEdit() }
        onSelection(0, 0)
        charLog.clear(); deletedRun.clear()
        if (secret) history.clear() else history.push(original, isolated = true)
        return true
    }

    /** A short-lived undo button belongs to exactly one tool write. Never send Ctrl-Z to the
     * surrounding app if it moved on, changed fields, or does not expose a reliable position. */
    fun toolUndo(): (() -> Boolean)? {
        val connection = ic ?: return null
        val op = history.peek()
        if (op is EditHistory.Op.Delete) {
            if (op.tail.isNotEmpty()) return null
            val at = selection()?.takeIf { it.first >= 0 && it.first == it.second } ?: return null
            val left = raw(24)
            val right = textAfter(24)
            return restore@{
                if (secret || ic !== connection || op !== history.peek() || selection() != at ||
                    !selectedText().isNullOrEmpty() || raw(24) != left || textAfter(24) != right) return@restore false
                dirty()
                if (!connection.commitText(op.original ?: op.text, 1)) return@restore false
                history.pop()
                true
            }
        }
        val written = when (op) {
            is EditHistory.Op.Insert -> if (op.tail.isEmpty() && op.original == null) op.text else return null
            is EditHistory.Op.Replace -> op.text
            else -> return null
        }
        val position = selection() ?: return null
        val end = position.second
        if (written.isEmpty() || position.first != end || end < written.length) return null
        return undo@{
            if (secret || ic !== connection || op !== history.peek() || selection() != position ||
                !matchesBefore(written) || !selectedText().isNullOrEmpty()) return@undo false
            dirty()
            connection.beginBatchEdit()
            try {
                if (!connection.setSelection(end - written.length, end)) return@undo false
                if (!connection.commitText((op as? EditHistory.Op.Replace)?.old ?: "", 1)) {
                    connection.setSelection(end, end)
                    return@undo false
                }
                history.pop()
                true
            } finally { connection.endBatchEdit() }
        }
    }

    /** 下滑撤销: undoes the keyboard's own last edit, or asks the app (Ctrl+Z) when there is none. */
    fun undo() { dirty();
        val ic = ic ?: return
        when (val op = history.pop()) {
            is EditHistory.Op.Insert -> {
                val ok = ic.getTextBeforeCursor(op.text.length, 0)?.toString() == op.text &&
                    (op.tail.isEmpty() || ic.getTextAfterCursor(op.tail.length, 0)?.toString() == op.tail)
                if (!ok) ctrlZ() else {
                    val start = selection()?.first?.minus(op.text.length)
                    ic.beginBatchEdit()
                    try {
                        if (ic.deleteSurroundingText(op.text.length, op.tail.length)) {
                            if (start != null) generated.remove(start)
                            op.original?.let { ic.commitText(it, 1) }
                        }
                    } finally { ic.endBatchEdit() }
                }
            }
            is EditHistory.Op.Delete -> if (op.tail.isEmpty()) ic.commitText(op.original ?: op.text, 1)
                else {
                    val start = selection()?.first
                    ic.beginBatchEdit()
                    try {
                        if (ic.commitText(op.text + op.tail, 1)) {
                            if (start != null && ic.setSelection(start + op.text.length, start + op.text.length))
                                rememberPair(start, op.text)
                            else ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_LEFT)
                        }
                    } finally { ic.endBatchEdit() }
                }
            is EditHistory.Op.Replace -> {
                if (ic.getTextBeforeCursor(op.text.length, 0)?.toString() == op.text) {
                    ic.beginBatchEdit(); ic.deleteSurroundingText(op.text.length, 0); ic.commitText(op.old, 1); ic.endBatchEdit()
                } else ctrlZ()
            }
            is EditHistory.Op.Clear -> {
                ic.beginBatchEdit()
                try {
                    if (ic.commitText(op.text, 1)) setRange(op.anchor, op.cursor)
                } finally { ic.endBatchEdit() }
            }
            null -> ctrlZ()
        }
    }

    private fun ctrlZ() = sendKey(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON)

    fun performEnter() {
        if (enterAction() != EnterAction.NEWLINE) { performFieldAction(); return }
        dirty()
        if (ic == null) return
        if (ime.currentInputEditorInfo?.inputType == InputType.TYPE_NULL) ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        else type("\n", pairable = false)
    }

    /** What a tap on 回车 does in this field: the field's own action, or a new line where the app asks 回车 to stay one. */
    fun enterAction(): EnterAction =
        if (((ime.currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) EnterAction.NEWLINE else fieldAction()

    /**
     * What the field can do with what was written, whether or not 回车 does it. A chat box where 回车
     * starts a new line can still send: holding 回车 offers it.
     */
    fun fieldAction(): EnterAction = when ((ime.currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION) {
        EditorInfo.IME_ACTION_SEND -> EnterAction.SEND
        EditorInfo.IME_ACTION_SEARCH -> EnterAction.SEARCH
        EditorInfo.IME_ACTION_GO -> EnterAction.GO
        EditorInfo.IME_ACTION_NEXT -> EnterAction.NEXT
        EditorInfo.IME_ACTION_PREVIOUS -> EnterAction.PREVIOUS
        EditorInfo.IME_ACTION_DONE -> EnterAction.DONE
        else -> EnterAction.NEWLINE
    }

    /** The app's own word for its action (登录, 下单), when it gives one. */
    fun actionLabel(): String? = ime.currentInputEditorInfo?.takeIf { fieldAction() != EnterAction.NEWLINE }?.actionLabel?.toString()?.trim()?.takeIf { it.isNotEmpty() }

    fun performFieldAction() {
        dirty()
        val info = ime.currentInputEditorInfo ?: return
        // an action with the app's own label goes by the app's own number
        val own = !info.actionLabel.isNullOrBlank() && info.actionId != 0
        ic?.performEditorAction(if (own) info.actionId else info.imeOptions and EditorInfo.IME_MASK_ACTION)
    }

    fun contextMenu(id: Int): Boolean { dirty(); return ic?.performContextMenuAction(id) == true }

    /** The field is a password: nothing is copied out of it. */
    var secret = false
    /** The app the field belongs to. */
    var app = ""

    /** Reads where the selection is from the field itself (one that was there before the keyboard came). */
    fun refreshSelection() { extractedRange()?.let { (s, e) -> onSelection(s, e) } }

    /**
     * 复制 / 剪切: the selected text onto the clipboard. The keyboard copies it itself: some apps
     * (web pages, chat apps) only copy from their own menu and ignore the request. Nothing is
     * copied out of a password field. Returns what was copied, or null when nothing was selected.
     */
    fun copySelection(cut: Boolean, sensitive: Boolean = false): String? {
        val ic = ic ?: return null
        if (secret) return null
        val original = selectedWithStyles() ?: ""
        val text = original.toString()
        if (text.isEmpty()) {
            // no selection we can read: let the app try with its own
            ic.performContextMenuAction(if (cut) android.R.id.cut else android.R.id.copy)
            return null
        }
        val manager = ime.getSystemService(android.content.ClipboardManager::class.java) ?: return null
        val clip = ClipFormatting.clip(original, prefs.clipPlain)
        if (sensitive) clip.description.extras = android.os.PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        try {
            manager.setPrimaryClip(clip)
            if (cut && manager.primaryClip?.getItemAt(0)?.text?.toString() != text) return null
        } catch (_: RuntimeException) { return null }
        if (cut) {
            if (ic.getSelectedText(0)?.toString() != text) return null
            dirty()
            if (!ic.commitText("", 1)) return null
            history.push(EditHistory.Op.Delete(text, original.takeIf { it is android.text.Spanned }), isolated = true)
            charLog.clear()
            deletedRun.clear()
        }
        return text
    }

    // ---- the caret ----

    fun sendKey(code: Int, meta: Int = 0) { dirty();
        val ic = ic ?: return
        val t = SystemClock.uptimeMillis()
        ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, meta))
        ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0, meta))
    }

    /** Shift for caret keys while selecting. */
    fun shiftMeta() = if (selectMode) KeyEvent.META_SHIFT_ON else 0

    /** Home/End follow explicit line breaks. Some apps ignore synthesized key events.
     * Inspect a bounded window first, falling back to native keys for truncated documents. */
    fun lineEdge(end: Boolean) {
        val conn = ic ?: return
        fun native() = sendKey(if (end) KeyEvent.KEYCODE_MOVE_END else KeyEvent.KEYCODE_MOVE_HOME, shiftMeta())
        if (secret) return native()
        val range = extractedRange() ?: if (selStart >= 0 && selEnd >= 0) selStart to selEnd else return native()
        val (anchor, moving) = range
        // Android's before/after APIs measure from the OUTER edges of a selection.
        // Include its contents on the side into which the moving end is travelling.
        val crosses = if (end) moving < anchor else moving > anchor
        val selected = if (crosses) {
            val text = conn.getSelectedText(0) ?: return native()
            if (text.length != abs(moving - anchor)) return native()
            text.toString()
        } else ""
        val inner = if (end) selected.indexOfAny(BREAKS) else selected.lastIndexOfAny(BREAKS)
        val target = if (inner >= 0) {
            // The nearest break is inside the selection. No need to fetch text beyond
            // the stationary end, which an editor may not make available.
            if (end) moving + inner else anchor + inner + 1
        } else if (end) {
            val after = conn.getTextAfterCursor(LINE_WINDOW, 0) ?: return native()
            val stop = after.indexOfAny(BREAKS)
            if (stop < 0 && after.length >= LINE_WINDOW) return native()
            moving + selected.length + (if (stop < 0) after.length else stop)
        } else {
            val before = conn.getTextBeforeCursor(LINE_WINDOW, 0) ?: return native()
            val stop = before.lastIndexOfAny(BREAKS)
            if (stop < 0 && before.length + selected.length != moving) return native()
            moving - selected.length - before.length + stop + 1
        }
        if (!setRange(if (selectMode) anchor else target, target)) native()
    }

    /** Hold Home/End. Never use a partial extracted window as the document end. */
    fun documentEdge(end: Boolean) {
        val conn = ic ?: return
        fun native() = sendKey(if (end) KeyEvent.KEYCODE_MOVE_END else KeyEvent.KEYCODE_MOVE_HOME,
            KeyEvent.META_CTRL_ON or shiftMeta())
        if (secret) return native()
        val et = conn.getExtractedText(ExtractedTextRequest(), 0)
        val target = if (!end) 0 else {
            if (et == null || et.startOffset != 0 || et.partialStartOffset >= 0) return native()
            et.text?.length ?: return native()
        }
        val anchor = if (!selectMode) target else if (et != null && et.selectionStart >= 0 && et.startOffset >= 0)
            et.startOffset + et.selectionStart else selStart
        dirty()
        if (anchor < 0 || !setRange(anchor, target)) native()
    }

    fun selectAll() {
        if (!secret) {
            val et = ic?.getExtractedText(ExtractedTextRequest(), 0)
            if (et != null && et.startOffset == 0 && et.partialStartOffset < 0 && et.text != null &&
                setRange(0, et.text.length)) return
        }
        contextMenu(android.R.id.selectAll)
    }

    fun moveBy(n: Int) { dirty();
        val ic = ic ?: return
        val sel = selection()
        if (sel != null) {
            val p = (sel.second + n).coerceAtLeast(0)
            ic.setSelection(p, p)
        } else {
            val code = if (n < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
            repeat(abs(n)) { ime.sendDownUpKeyEvents(code) }
        }
    }

    /**
     * Moves the caret one character (or line) inside the field. At the start or end of the text it
     * stops there: arrow keys sent past the edge would move the focus to other parts of the app.
     * In selection mode the moving end of the selection is extended. Returns false at an edge.
     */
    fun caretStep(code: Int): Boolean {
        val caretKnown = !caretStale
        // what is known before the caret serves the step (a drag on the space key steps many times
        // a second, and each read would wait for the app), and is carried along to the next one
        val had = knownBefore()?.takeIf { NEAR <= beforeAsked || it.length < beforeAsked }
        val hadAsked = beforeAsked
        dirty()
        val ic = ic ?: return false
        // Horizontal movement also works in editors that never expose the full field.
        if (caretKnown && selStart >= 0 && selEnd >= 0) {
            val moved = if (!selectMode && !hasSelection) nearCaretStep(ic, code, had, hadAsked)
                else selectionStep(ic, code)
            if (moved != null) {
                if (!moved) caretStale = false
                return moved
            }
        }
        val et = ic.getExtractedText(ExtractedTextRequest(), 0)
        val text = et?.text?.toString()
        if (et == null || text == null) { sendKey(code, shiftMeta()); return true }
        val anchor = et.selectionStart.coerceIn(0, text.length)
        val caret = et.selectionEnd.coerceIn(0, text.length)
        val bi = BreakIterator.getCharacterInstance().apply { setText(text) }
        fun prev(i: Int) = if (i <= 0) 0 else bi.preceding(i).let { if (it == BreakIterator.DONE) 0 else it }
        fun next(i: Int) = if (i >= text.length) text.length else bi.following(i).let { if (it == BreakIterator.DONE) text.length else it }
        val target: Int = when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> if (!selectMode && anchor != caret) minOf(anchor, caret) else prev(caret)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (!selectMode && anchor != caret) maxOf(anchor, caret) else next(caret)
            KeyEvent.KEYCODE_DPAD_UP -> {
                // a line break above: let the editor move by line; otherwise go to the start
                if (caret > 0 && text.lastIndexOfAny(BREAKS, caret - 1) >= 0) { sendKey(code, shiftMeta()); return true }
                0
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (text.indexOfAny(BREAKS, caret) >= 0) { sendKey(code, shiftMeta()); return true }
                text.length
            }
            else -> caret
        }
        if (target == caret && (selectMode || anchor == caret)) return false
        val base = et.startOffset
        return setRange(base + if (selectMode) anchor else target, base + target)
    }

    /** Moving back towards the anchor consumes a grapheme from the selection, not
     * from the opposite side of the anchor (where Android's before/after APIs read). */
    private fun selectionStep(ic: InputConnection, code: Int): Boolean? {
        val right = when (code) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> true
            KeyEvent.KEYCODE_DPAD_LEFT -> false
            else -> return null
        }
        if (!selectMode) {
            val target = if (right) maxOf(selStart, selEnd) else minOf(selStart, selEnd)
            return if (setRange(target, target)) true else null
        }
        val shrinking = if (right) selEnd < selStart else selEnd > selStart
        val near = if (shrinking) {
            val selection = ic.getSelectedText(0) ?: return null
            if (selection.length != abs(selEnd - selStart)) return null
            if (right) selection.take(NEAR) else selection.takeLast(NEAR)
        } else if (right) ic.getTextAfterCursor(NEAR, 0) ?: return null
        else ic.getTextBeforeCursor(NEAR, 0) ?: return null
        if (near.isEmpty()) return false
        val text = near.toString()
        val step = if (right) BreakIterator.getCharacterInstance().run { setText(text); following(0) }
            else previousGrapheme(text) - text.length
        if (abs(step) >= NEAR) return null
        return if (setRange(selStart, selEnd + step)) true else null
    }

    /**
     * [caretStep] for a caret without a selection, from a few characters around it (each read is a
     * call into the app, and the whole text of a long document is a lot to send for one step).
     * [had] is what was known before the caret ([hadAsked] as in [beforeAsked]): a step left needs
     * no read then, and either way what is before the caret once there is known for the next.
     * Null when the editor does not answer: then the whole text is read after all.
     */
    private fun nearCaretStep(ic: InputConnection, code: Int, had: String?, hadAsked: Int): Boolean? {
        val caret = selEnd
        var then: String? = null
        var thenAsked = hadAsked
        val target = when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                val before = had ?: ic.getTextBeforeCursor(NEAR, 0)?.toString() ?: return null
                if (before.isEmpty()) return false
                val p = previousGrapheme(before)
                if (p == 0 && before.length >= NEAR) return null
                if (had != null) { then = before.substring(0, p); thenAsked = hadAsked - (before.length - p) }
                caret - (before.length - p)
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val after = ic.getTextAfterCursor(NEAR, 0)?.toString() ?: return null
                if (after.isEmpty()) return false
                val bi = BreakIterator.getCharacterInstance().apply { setText(after) }
                val k = bi.following(0).let { if (it == BreakIterator.DONE) after.length else it }
                if (k >= NEAR) return null
                if (had != null) then = (had + after.substring(0, k)).takeLast(hadAsked)
                caret + k
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                // a line break above: the editor moves by line; none at all: to the start
                val before = ic.getTextBeforeCursor(LINE_WINDOW, 0)?.toString() ?: return null
                if (before.isEmpty()) return false
                if (before.indexOfAny(BREAKS) >= 0 || before.length >= LINE_WINDOW) { sendKey(code, 0); return true }
                caret - before.length
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                val after = ic.getTextAfterCursor(LINE_WINDOW, 0)?.toString() ?: return null
                if (after.isEmpty()) return false
                if (after.indexOfAny(BREAKS) >= 0 || after.length >= LINE_WINDOW) { sendKey(code, 0); return true }
                caret + after.length
            }
            else -> return false
        }
        if (target < 0 || target == caret) return null
        if (!ic.setSelection(target, target)) return null
        // the next step comes before the app reports this one
        if (then != null) learned(then, thenAsked, caret, target) else expect(caret, target)
        return true
    }

    /** 学术键盘 ⇥: to the next empty slot — (), {}, [] — or past the next separator. */
    fun nextSlot() { dirty();
        val after = ic?.getTextAfterCursor(400, 0)?.toString() ?: return
        val m = SLOT.find(after)
        val off = if (m != null) m.range.first + (if (m.value.endsWith(" ")) m.value.length else 1)
        else after.indexOfFirst { it in ")]}|‖⟩" }.let { if (it >= 0) it + 1 else after.length }
        moveBy(off)
    }

    // ---- 删除后联想: each committed character with the syllable that produced it, aligned with
    // the end of the text; deleting characters collects their syllables to offer the word again ----
    private val charLog = ArrayDeque<Pair<String, String>>()
    /** Syllables of the characters just deleted, in text order. */
    val deletedRun = ArrayDeque<String>()

    private fun logChars(text: String, syllables: List<String>?) {
        var si = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val ch = String(Character.toChars(cp))
            val syl = if (syllables != null && Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN) syllables.getOrNull(si++).orEmpty() else ""
            charLog.addLast(ch to syl)
            i += Character.charCount(cp)
        }
        while (charLog.size > 300) charLog.removeFirst()
        deletedRun.clear()
    }

    /** A single deleted grapheme can account for several code points in the log. */
    private fun onCharDeleted(ch: String) {
        var end = ch.length
        while (end > 0) {
            val last = charLog.removeLastOrNull()
            if (last == null || !ch.startsWith(last.first, end - last.first.length)) {
                charLog.clear(); deletedRun.clear(); return
            }
            end -= last.first.length
            if (last.second.isNotEmpty()) deletedRun.addFirst(last.second) else deletedRun.clear()
        }
    }

    companion object {
        val PAIRS = mapOf(
            "(" to ")", "（" to "）", "[" to "]", "【" to "】", "{" to "}", "«" to "»", "“" to "”", "‘" to "’",
            "《" to "》", "〈" to "〉", "「" to "」", "『" to "』", "〔" to "〕", "„" to "“", "⟨" to "⟩",
        )
        private val CLOSERS = PAIRS.values.toSet()
        /** Enough for common joined emoji. A grapheme filling the window triggers a full read. */
        private const val NEAR = 32
        /** How far a step up or down looks for a line break before it lets the editor decide. */
        private const val LINE_WINDOW = 2000
        private val BREAKS = charArrayOf('\r', '\n', '\u2028', '\u2029')
        /** Edits and steps awaiting the app's report, at most; past that the app is taken not to report. */
        private const val MAX_AHEAD = 64
        /**
         * How long the keyboard's own edits may go unconfirmed and still be trusted across keys. An
         * app answers in a frame or two; one that takes longer has fallen behind, or turned a
         * character down (a full field says nothing), and the field is read again.
         */
        private const val UNCONFIRMED_MS = 600L
        private val SLOT = Regex("\\{\\}|\\(\\)|\\[\\]|, |; |& |\\\\\\\\ ")
    }
}

/** The keyboard's own undo stack: what it typed, deleted, replaced or cleared. */
class EditHistory {
    sealed class Op {
        /** [text] went in before the caret, [tail] after it (the closing half of a pair). */
        data class Insert(val text: String, val tail: String = "", val original: CharSequence? = null) : Op()
        data class Delete(val text: String, val original: CharSequence? = null, val tail: String = "") : Op()
        data class Replace(val old: CharSequence, val text: String) : Op()
        data class Clear(val text: CharSequence, val anchor: Int, val cursor: Int) : Op()
    }

    private val ops = ArrayDeque<Op>()
    private var lastAt = 0L

    fun peek(): Op? = ops.lastOrNull()

    fun push(op: Op, isolated: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        val prev = ops.lastOrNull()
        // consecutive single deletions or insertions within a short pause undo together
        if (!isolated && lastAt > 0L && now - lastAt < 1500 && prev != null) {
            if (op is Op.Delete && prev is Op.Delete) { ops.removeLast(); ops.addLast(Op.Delete(op.text + prev.text)); lastAt = now; return }
            if (op is Op.Insert && prev is Op.Insert && op.tail.isEmpty() && prev.tail.isEmpty() && op.text.length <= 2 && !op.text.contains('\n')) {
                ops.removeLast(); ops.addLast(Op.Insert(prev.text + op.text)); lastAt = now; return
            }
        }
        ops.addLast(op)
        while (ops.size > 50) ops.removeFirst()
        lastAt = if (isolated) 0L else now
    }

    fun pop(): Op? = ops.removeLastOrNull().also { lastAt = 0 }
    fun clear() = ops.clear()
}
