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
    }
    private val lock = Any()
    @Volatile private var pending: Stroke? = null

    fun prepare(letter: Char, size: Int) {
        cancel()
        if (!RimeEngine.ready || letter !in 'a'..'z') return
        val raw = RimeBridge.input()
        if (raw.length !in 2..80 || raw.any { it !in 'a'..'z' }) return
        val pre = RimeBridge.preedit()
        if (pre.replace(" ", "").replace("'", "") != raw || RimeBridge.caretPos() != raw.length) return
        val old = RimeBridge.visibleMenu() ?: return
        val job = Stroke(letter.code, raw, pre, RimeBridge.cursor(), old)
        pending = job
        RimeEngine.whenReady {
            synchronized(lock) {
                if (pending !== job || job.before.generation != RimeBridge.generation()) return@synchronized
                val ok = RimeBridge.processKey(job.code, 0)
                job.revision = RimeBridge.generation()
                job.advanced = ok && RimeBridge.input() == raw + letter && RimeBridge.commitText().isEmpty()
                if (job.advanced) RimeBridge.menu(size)
            }
        }
    }

    private fun settle(want: Int?): Boolean {
        if (pending == null) return false
        synchronized(lock) {
            val job = pending ?: return false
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
