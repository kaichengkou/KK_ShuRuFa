package com.kk.shurufa.ime

/** Release to first candidate draw, in microseconds. Only timings, never text or coordinates. */
internal class KeyLatency {
    private class Window {
        val samples = LongArray(512)
        var count = 0
        fun add(us: Long) { samples[count++ % samples.size] = us }
        fun summary(): String {
            val a = samples.copyOf(minOf(count, samples.size)).sorted()
            if (a.isEmpty()) return "n=0"
            fun p(percent: Int) = a[(a.size * percent + 99) / 100 - 1]
            return "n=" + a.size + " p50=" + p(50) + " p90=" + p(90) + " p95=" + p(95)
        }
    }
    private val first = Window()
    private val later = Window()
    private var start = 0L
    private var pending = 0L
    private var initial = false
    private var head = false
    private var merged = 0
    fun start(at: Long, first: Boolean) { start = at; initial = first }
    fun ready() {
        if (start == 0L) return
        if (pending == 0L) { pending = start; head = initial } else merged++
        start = 0L
    }
    fun cancel() { pending = 0; start = 0 }
    fun draw(now: Long) {
        if (pending == 0L) return
        if (now >= pending) (if (head) first else later).add((now - pending) / 1000)
        pending = 0
    }
    fun summary() = "KK release-draw us first " + first.summary() + " later " + later.summary() + " merged=" + merged
}
