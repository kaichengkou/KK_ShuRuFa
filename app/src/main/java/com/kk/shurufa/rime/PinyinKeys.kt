package com.kk.shurufa.rime

/**
 * While a finger is down keep presenting the old menu. Only a plain extension of
 * unselected full pinyin can run ahead. It has no editor, network or learning effects.
 * The engine executor also owns deployment. A cancelled queued task is a no-op;
 * settling waits only for an already active native call, never a queue of work.
 */
internal object PinyinKeys {
    private class Stroke(val code: Int, val raw: String, val pre: String, val cursor: Int,
                         val before: RimeBridge.Menu, val path: String, val context: String?) {
        val following = ArrayDeque<() -> Unit>()
        var advanced = false
        var revision = -1
        @Volatile var started = false
        @Volatile var done = false
        @Volatile var released: Runnable? = null
    }
    private val lock = Any()
    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    @Volatile private var pending: Stroke? = null

    val releasing get() = pending?.released != null
    fun firstContext(code: Int): String? = pending?.takeIf { it.code == code && it.raw.isEmpty() }?.context

    private fun dispatch(code: Int, mask: Int, path: String) =
        if (mask == 0 && path.isNotEmpty()) RimeBridge.processTouchKey(code, path)
        else RimeBridge.processKey(code, mask)

    fun prepare(letter: Char, size: Int, path: String, context: String?) {
        drainRelease()
        cancel()
        if (!RimeEngine.ready || letter !in 'a'..'z') return
        val raw = RimeBridge.input()
        if (raw.length > 95 || raw.any { it !in 'a'..'z' }) return
        val pre = RimeBridge.preedit()
        if (pre.replace(" ", "").replace("'", "") != raw || RimeBridge.caretPos() != raw.length) return
        val old = if (raw.isEmpty()) RimeBridge.Menu(RimeBridge.generation(), emptyList(), emptyList(), true)
            else RimeBridge.visibleMenu() ?: return
        val job = Stroke(letter.code, raw, pre, RimeBridge.cursor(), old, path, context)
        pending = job
        RimeEngine.key {
            job.started = true
            try {
                synchronized(lock) {
                    if (pending !== job || job.before.generation != RimeBridge.generation()) return@synchronized
                    if (job.context != null) RimeBridge.setContext(job.context)
                    val ok = dispatch(job.code, 0, path)
                    job.revision = RimeBridge.generation()
                    job.advanced = ok && RimeBridge.input() == raw + letter && RimeBridge.commitText().isEmpty()
                    if (job.advanced) RimeBridge.menu(size)
                }
            } finally {
                job.done = true
                job.released?.let { main.post(it) }
            }
        }
    }

    /** A fast release must not wait on an in-flight native call. A subsequent
     * key may drain the handoff first. Both callbacks check identity, so a
     * stale worker cannot release a replacement stroke or type twice. */
    fun releaseLater(code: Int, mask: Int, path: String, after: () -> Unit): Boolean {
        val job = pending ?: return false
        if (job.done || job.path != path || mask != 0 || code != job.code || job.released != null) return false
        val delivery = object : Runnable {
            override fun run() {
                if (pending !== job || job.released !== this) return
                main.removeCallbacks(this)
                job.released = null
                if (!RimeEngine.ready) { cancel(); return }
                if (!settle(job.code)) {
                    // A schema change or another editor invalidates the released stroke.
                    if (RimeBridge.input() != job.raw || RimeBridge.preedit() != job.pre) return
                    if (job.context != null) RimeBridge.setContext(job.context)
                    dispatch(job.code, 0, job.path)
                }
                after()
                while (job.following.isNotEmpty()) {
                    val next = job.following.removeFirst()
                    if (!enqueue(next)) next()
                }
            }
        }
        job.released = delivery
        // Covers completion between the first read and publication, and a
        // queued job skipped during redeployment. Never wait for the queue.
        if (job.done) main.post(delivery) else main.postDelayed(object : Runnable {
            override fun run() {
                if (pending !== job || job.released !== delivery) return
                // Don't contend with a running native call on a timeout. The
                // worker publishes its completion, or deployment invalidates it.
                if (!RimeEngine.ready || job.done || !job.started) delivery.run()
            }
        }, 48L)
        return true
    }

    /** Letters behind a running release are ordered, and die with the field. */
    fun enqueue(letter: () -> Unit): Boolean {
        val job = pending ?: return false
        if (job.released == null || job.following.size >= 12) return false
        job.following.addLast(letter)
        return true
    }

    fun drainRelease(): Boolean {
        if (!releasing) return false
        // Explicit ordering barrier for punctuation, taps and schema changes.
        // Each delivery consumes at least one of the bounded pending strokes.
        while (releasing) pending?.released?.run()
        return true
    }

    fun lift() { if (pending?.released == null) cancel() }

    private fun settle(want: Int?): Boolean {
        if (pending == null) return false
        synchronized(lock) {
            val job = pending ?: return false
            job.released?.let { main.removeCallbacks(it) }
            job.released = null
            pending = null
            if (!RimeEngine.ready || job.revision < 0 || job.revision != RimeBridge.generation()) return false
            if (job.advanced && want == job.code) return true
            if (RimeBridge.input() != job.raw || RimeBridge.preedit() != job.pre) {
                if (job.raw.isEmpty()) RimeBridge.clearComposition()
                else if (!RimeBridge.setInput(job.raw)) {
                    RimeBridge.clearComposition()
                    for (ch in job.raw) RimeBridge.processKey(ch.code, 0)
                }
                // Restoring raw input creates a new generation even when the words look identical.
                RimeBridge.menu(job.before.texts.size.coerceAtLeast(1))
            }
            return false
        }
    }

    fun cancel() { settle(null) }
    fun input() = pending?.raw ?: RimeBridge.input()
    fun preedit() = pending?.pre ?: RimeBridge.preedit()
    fun cursor() = pending?.cursor ?: RimeBridge.cursor()
    fun generation() = pending?.before?.generation ?: RimeBridge.generation()
    fun menu(n: Int): RimeBridge.Menu {
        pending?.before?.let { if (it.complete || it.texts.size >= n) return it }
        cancel()
        return RimeBridge.menu(n)
    }
    fun processKey(key: Int, mask: Int, path: String = ""): Boolean {
        val context = firstContext(key)
        if (settle(if (mask == 0 && path == pending?.path) key else null)) return true
        if (context != null) RimeBridge.setContext(context)
        return dispatch(key, mask, path)
    }
    fun setInput(input: String): Boolean { cancel(); return RimeBridge.setInput(input) }
    fun clearComposition() { cancel(); RimeBridge.clearComposition() }
    fun setContext(text: String) { cancel(); RimeBridge.setContext(text) }
    fun commitComposition(): Boolean { cancel(); return RimeBridge.commitComposition() }
    fun commitText(): String { cancel(); return RimeBridge.commitText() }
    fun selectCandidateGlobal(index: Int): Boolean { cancel(); return RimeBridge.selectCandidateGlobal(index) }
    fun highlightCandidate(index: Int): Boolean { cancel(); return RimeBridge.highlightCandidate(index) }
    fun deleteCandidate(index: Int): Boolean { cancel(); return RimeBridge.deleteCandidate(index) }
    fun selectSchema(id: String): Boolean { cancel(); return RimeBridge.selectSchema(id) }
    fun setOption(name: String, value: Boolean) { cancel(); RimeBridge.setOption(name, value) }
}
