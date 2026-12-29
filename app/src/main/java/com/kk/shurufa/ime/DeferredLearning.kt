package com.kk.shurufa.ime

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.kk.shurufa.rime.RimeBridge
import java.util.Collections
import java.util.WeakHashMap

/**
 * 学习延后: Rime does not learn at the moment of a commit (the keyboard's session has
 * _kk_no_learning on); a commit is taught a few seconds later, if it stayed. Deleting into a word
 * just committed (删除, 撤销, 上滑清空) drops it, so a slip and its correction teach nothing.
 * What the app clears itself (a chat app after 发送) is not a deletion and is still learned.
 *
 * Teaching is [RimeBridge.learn]: the same pinyin typed again in a session of its own with
 * learning on, choosing until the same text comes out, which is exactly what Rime would have
 * learned at the time.
 */
class DeferredLearning(private val delayMs: Long = DELAY_MS) {
    /** A blank [before] can mean sentence start. Keep [allowPersonal] separate:
     * a privacy change must also block sequence learning inside the commit. */
    class Item(val input: String, val text: String, val at: Long, val before: String = "",
        val selected: Boolean = false, val rejected: String? = null, val allowPersonal: Boolean = true,
        /** Put together character by character (逐字选), so no dictionary has it. */
        val made: Boolean = false)
    private var deleted: Item? = null
    private var deletedAt = 0L

    /** A commit that stayed, as it is taught (on the main thread). */
    var onTaught: ((Item) -> Unit)? = null
    /** The same, for a word put together from characters committed one by one (自动造词). */
    var onMade: ((Item) -> Unit)? = null

    private val items = ArrayDeque<Item>()
    // RimeEngine may drop a job if the engine never becomes ready. Only the
    // job should keep the text alive, not this cancellation registry.
    private val queued = Collections.newSetFromMap(WeakHashMap<Item, Boolean>())
    private val nativeTeach = Any()
    private val main = Handler(Looper.getMainLooper())
    private val due = Runnable { flush(all = false) }

    /** [text] was committed from [input] (the pinyin syllables behind it, joined). */
    fun committed(input: String, text: String, before: String = "", selected: Boolean = false, allowPersonal: Boolean = true, made: Boolean = false) {
        if (text.isEmpty() || (input.isEmpty() && (!allowPersonal || before.isEmpty()))) return
        val now = SystemClock.uptimeMillis()
        val replaced = deleted?.takeIf {
            allowPersonal && it.allowPersonal && before.isNotEmpty() && before == it.before &&
                now - deletedAt <= DELAY_MS && text != it.text &&
                (selected || (input.isNotEmpty() && input == it.input))
        }
        deleted = null
        items.addLast(Item(input, text, now, if (allowPersonal) before else "", selected, replaced?.text, allowPersonal, made))
        while (items.size > 30) teach(listOf(items.removeFirst()))
        // The oldest commit owns the timer. Restarting it on every key lets a
        // continuous paragraph defer even the very first word indefinitely.
        if (items.size == 1) main.postDelayed(due, delayMs)
    }

    /**
     * A backspace is about to delete the character before the caret: when that is the end of the
     * latest commit (what is [before] the caret ends with it), the commit is dropped.
     */
    fun deleting(before: (Int) -> String) {
        // what is deleted now may be of a word being put together that was taught already
        val last = items.lastOrNull() ?: return run.clear()
        if (before(last.text.length) == last.text) {
            deleted = items.removeLast()
            deletedAt = SystemClock.uptimeMillis()
            if (items.isEmpty()) main.removeCallbacks(due)
        }
    }

    /** 撤销 took the latest input back. */
    fun undone() {
        deleted = null
        if (items.removeLastOrNull() == null) run.clear()
        if (items.isEmpty()) main.removeCallbacks(due)
    }

    /** The whole field was cleared by the person (上滑清空): nothing pending was meant. */
    fun clearedAll() { deleted = null; items.clear(); run.clear(); main.removeCallbacks(due) }

    /** Closing or clearing association memory must also invalidate delayed context pairs. */
    fun discardContext() {
        deleted = null
        val plain = items.filter { it.input.isNotEmpty() }.map { Item(it.input, it.text, it.at, allowPersonal = false) }
        items.clear()
        run.clear()
        items.addAll(plain)
        if (items.isEmpty()) main.removeCallbacks(due)
    }

    /** 临时模式, or a field that is not to be learned from: what is pending is forgotten. */
    fun dropAll() = clearedAll()

    /** A long-press deletion wins over an older pending commit and any
     * queued Rime teach job. Match a phrase across a commit boundary too,
     * without throwing away every word containing one common character. */
    fun forget(word: String): Boolean {
        if (word.isEmpty()) return false
        fun matches(item: Item): Boolean {
            if (word.length == 1) return item.text == word
            return word in (item.before.takeLast(word.length - 1) + item.text)
        }
        var removed = items.removeAll(::matches)
        if (run.any(::matches)) run.clear()
        if (deleted?.let(::matches) == true) { deleted = null; removed = true }
        if (items.isEmpty()) main.removeCallbacks(due)
        // Only the explicit forget action can wait for an in-flight learn().
        // Ordinary typing and queueing never hold this lock.
        synchronized(nativeTeach) {
            synchronized(queued) { if (queued.removeAll(::matches)) removed = true }
        }
        return removed
    }

    /** Teaches what is old enough, or everything (the keyboard is going away). */
    fun flush(all: Boolean) {
        if (all) deleted = null
        val now = SystemClock.uptimeMillis()
        val ready = ArrayList<Item>()
        while (items.isNotEmpty() && (all || now - items.first().at >= delayMs)) ready += items.removeFirst()
        if (ready.isNotEmpty() || (all && run.isNotEmpty())) teach(ready, last = all)
        main.removeCallbacks(due)
        if (items.isNotEmpty()) main.postDelayed(due, (delayMs - (now - items.first().at)).coerceAtLeast(500))
    }

    /** On Rime's own thread, after any deploy in progress; nothing while the engine is not running. */
    private fun teach(list: List<Item>, last: Boolean = false) {
        list.forEach { onTaught?.invoke(it) }
        val rime = list.filter { it.input.isNotEmpty() } + joined(list, last).onEach { onMade?.invoke(it) }
        // one job each: the engine's lock is let go between them, so keys typed meanwhile (in the
        // next field, right after leaving this one) do not wait for the whole list
        for (i in rime) {
            synchronized(queued) { queued.add(i) }
            com.kk.shurufa.rime.RimeEngine.whenReady {
                synchronized(nativeTeach) {
                    if (synchronized(queued) { queued.remove(i) }) runCatching { RimeBridge.learn(i.input, i.text) }
                }
            }
        }
    }

    // ---- 自动造词 ----

    /** Characters committed one after another, as long as they may still be one word. */
    private val run = ArrayList<Item>()

    /**
     * A name or a term no dictionary has is often typed a character at a time (轻, 坦, 歼). When
     * the characters all stayed, stand side by side and at least one had to be looked for, they are
     * taught as the word they make, which then comes out whole. 我们 的 他 and the like say a
     * sentence is being typed, not a word.
     */
    private fun joined(list: List<Item>, last: Boolean): List<Item> {
        val words = ArrayList<Item>()
        fun close() {
            if (run.size in 2..4 && run.any { it.selected } && run.none { it.text[0] in PARTICLES })
                words += Item(run.joinToString("") { it.input }, run.joinToString("") { it.text }, run.last().at, run.first().before, selected = true)
            run.clear()
        }
        for (i in list) {
            val single = i.input.isNotEmpty() && i.allowPersonal && i.text.length == 1 && isCjk(i.text[0])
            val follows = run.isNotEmpty() && i.at - run.last().at <= RUN_GAP_MS && i.before.endsWith(run.joinToString("") { it.text })
            if (!single || !follows) close()
            if (single) run += i
        }
        if (last) close()
        return words
    }

    val pending get() = items.size

    companion object {
        /** How long a commit has to stay before it is learned. */
        const val DELAY_MS = 8_000L
        /** Characters further apart than this were not looked for as one word. */
        const val RUN_GAP_MS = 15_000L
        /** Characters that say a sentence is being typed. */
        private const val PARTICLES = "的了着过吗呢吧啊呀嘛哦嗯是在不没我你您他她它们这那哪就也都还又很太把被给让对从跟和与或但而说要会能个"
    }
}
