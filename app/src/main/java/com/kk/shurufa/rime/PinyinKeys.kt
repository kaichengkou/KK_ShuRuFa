package com.kk.shurufa.rime

/**
 * While a finger is down keep presenting the old menu. Only a plain extension of
 * unselected full pinyin can run ahead. It has no editor, network or learning effects.
 * The engine executor also owns deployment. A cancelled queued task is a no-op;
 * settling waits only for an already active native call, never a queue of work.
 */
internal object PinyinKeys {
    private class Stroke(val code: Int, val raw: String, val pre: String, val cursor: Int,
                         val before: RimeBridge.Menu) {
        var advanced = false
        var revision = -1
        @Volatile var done = false
        @Volatile var released: Runnable? = null
    }
    private val lock = Any()
    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    @Volatile private var pending: Stroke? = null

    fun prepare(letter: Char, size: Int) {
        drainRelease()
        cancel()
        if (!RimeEngine.ready || letter !in 'a'..'z') return
        val raw = RimeBridge.input()
        if (raw.length !in 1..80 || raw.any { it !in 'a'..'z' }) return
        val pre = RimeBridge.preedit()
        if (pre.replace(" ", "").replace("'", "") != raw || RimeBridge.caretPos() != raw.length) return
        val old = RimeBridge.visibleMenu() ?: return
        val job = Stroke(letter.code, raw, pre, RimeBridge.cursor(), old)
        pending = job
        RimeEngine.whenReady {
            try {
                synchronized(lock) {
                    if (pending !== job || job.before.generation != RimeBridge.generation()) return@synchronized
                    val ok = RimeBridge.processKey(job.code, 0)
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
    fun releaseLater(code: Int, mask: Int, after: () -> Unit): Boolean {
        val job = pending ?: return false
        if (job.done || mask != 0 || code != job.code || job.released != null) return false
        val delivery = object : Runnable {
            override fun run() {
                if (pending !== job || job.released !== this) return
                main.removeCallbacks(this)
                job.released = null
                if (!RimeEngine.ready) { cancel(); return }
                if (!settle(job.code)) {
                    // A schema change or another editor invalidates the released stroke.
                    if (RimeBridge.input() != job.raw || RimeBridge.preedit() != job.pre) return
                    RimeBridge.processKey(job.code, 0)
                }
                after()
            }
        }
        job.released = delivery
        // Covers completion between the first read and publication, and a
        // queued job skipped during redeployment. Never wait for the queue.
        if (job.done) main.post(delivery) else main.postDelayed(delivery, 48L)
        return true
    }

    fun drainRelease(): Boolean {
        val action = pending?.released ?: return false
        action.run()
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
                if (!RimeBridge.setInput(job.raw)) {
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
    fun processKey(key: Int, mask: Int) =
        settle(if (mask == 0) key else null) || RimeBridge.processKey(key, mask)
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
