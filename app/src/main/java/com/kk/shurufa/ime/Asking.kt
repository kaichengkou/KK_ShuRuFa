package com.kk.shurufa.ime

import android.os.Handler
import com.kk.shurufa.said

/**
 * One question at a time and what came of it: sent after a pause in typing, known at once when it
 * was asked before, dropped when the text has changed meanwhile. 翻译 and 改写 both work this way.
 */
internal class Asking<K : Any>(
    private val handler: Handler,
    /** Questions whose answers are kept. */
    private val keep: Int,
    /** What is said when nothing, or an error, came back. */
    private val nothing: String,
    private val failed: String,
    /** Sends a question; the text, if any, is an earlier answer that another one is wanted for. */
    private val send: (K, String?, Reply) -> Unit,
    private val cancel: () -> Unit,
    /** Something new to show. */
    private val changed: () -> Unit,
) {
    /** Takes what comes back; what comes for a question since dropped is ignored. */
    class Reply(val part: (String) -> Unit, val done: (Result<String>) -> Unit)

    /** What there is to show for a question. */
    class Shown(
        val text: String = "",
        /** The whole answer is there. */
        val ready: Boolean = false,
        /** It is on its way, or will be asked for when typing pauses. */
        val busy: Boolean = false,
        /** [text] still is the answer to the question before: it stays until the first words of the new one. */
        val stale: Boolean = false,
        val trouble: String = "",
        /** There is an answer before this one (换一版). */
        val earlier: Boolean = false,
        /** Another number for each answer that is read from its beginning. */
        val count: Int = 0,
    )

    private class Answers { val all = ArrayList<String>(); var at = 0 }
    private val answers = object : LinkedHashMap<K, Answers>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, Answers>?) = size > keep
    }

    var asked: K? = null
        private set
    private var count = 0
    private var run = 0
    private var sent = false
    private var partial = ""
    private var before = ""
    private var trouble = ""
    private val go = Runnable { ask(null) }

    fun shown(k: K?): Shown {
        if (k == null) return Shown(count = count)
        val known = answers[k]
        // not the one being asked: known from before, or it will be asked as soon as its page is there
        if (k != asked) return if (known != null) Shown(known.all[known.at], ready = true, earlier = known.at > 0, count = count) else Shown(busy = true, count = count)
        if (known != null && !sent) return Shown(known.all[known.at], ready = true, trouble = trouble, earlier = known.at > 0, count = count)
        val busy = trouble.isEmpty()
        return Shown(partial.ifEmpty { if (busy) before else "" }, busy = busy, stale = partial.isEmpty() && busy && before.isNotEmpty(), trouble = trouble, count = count)
    }

    /** [k] is wanted from now on (null: nothing is); if it is not known yet it is asked in [after] ms. */
    fun want(k: K?, after: Long) {
        if (k == asked) return
        shown(asked).text.let { if (it.isNotEmpty()) before = it }
        stop()
        asked = k; trouble = ""; count++
        if (k == null) { before = ""; return }
        if (answers[k] == null) handler.postDelayed(go, after)
    }

    /** Without waiting for the pause; what went wrong the last time is tried again. */
    fun now() {
        val k = asked ?: return
        if (!sent && answers[k] == null) ask(null)
    }

    /** Another answer to the same question: the one after this if there is one, or a new one. */
    fun another() {
        val a = asked?.let { answers[it] } ?: return
        if (sent) return
        count++
        if (a.at < a.all.lastIndex) a.at++ else { before = a.all[a.at]; ask(before) }
        changed()
    }

    fun earlier() {
        val a = asked?.let { answers[it] } ?: return
        if (sent || a.at == 0) return
        a.at--; count++; trouble = ""
        changed()
    }

    private fun ask(not: String?) {
        val k = asked ?: return
        if (sent) return
        handler.removeCallbacks(go)
        sent = true; trouble = ""; partial = ""
        val id = ++run
        send(k, not, Reply(
            part = { if (id == run) { partial = it; changed() } },
            done = { r ->
                if (id == run) {
                    sent = false; partial = ""
                    r.onSuccess { if (it.isBlank()) trouble = nothing else answers.getOrPut(k) { Answers() }.run { all += it; at = all.lastIndex } }
                        .onFailure { trouble = it.said(failed) }
                    changed()
                }
            },
        ))
        changed()
    }

    private fun stop() {
        handler.removeCallbacks(go)
        if (sent) { run++; sent = false; cancel() }
        partial = ""
    }

    /** Nothing is asked any more; what was answered is remembered. */
    fun drop() {
        stop()
        asked = null; before = ""; trouble = ""
    }
}
