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
    fun detach() { cancel(); dropped += frames.size; frames.clear() }
    val awaitingDraw get() = pending != 0L
    fun draw(now: Long) {
        if (pending == 0L) return
        if (now >= pending) (if (head) first else later).add((now - pending) / 1000)
        pending = 0
    }
    private data class Frame(val vsync: Long, val at: Long, val first: Boolean)
    private val frames = ArrayDeque<Frame>()
    private val firstReady = Window()
    private val laterReady = Window()
    private var dropped = 0

    /** Vsync identifies the drawing frame. Ignore metrics from unrelated animations. */
    fun drawnAt(vsync: Long, now: Long) {
        if (pending == 0L) return
        if (vsync > 0) {
            if (frames.size == 12) { dropped++; frames.removeFirst() }
            frames.addLast(Frame(vsync, pending, head))
        }
        draw(now)
    }

    fun frame(vsync: Long, intended: Long, duration: Long) {
        if (frames.isEmpty() || vsync <= 0) return
        while (frames.isNotEmpty() && frames.first().vsync < vsync) { frames.removeFirst(); dropped++ }
        if (frames.firstOrNull()?.vsync != vsync) return
        val f = frames.removeFirst()
        if (intended <= 0 || duration <= 0 || intended + duration < f.at) { dropped++; return }
        (if (f.first) firstReady else laterReady).add((intended + duration - f.at) / 1000)
    }

    fun frameSummary() = "KK release-frame us first " + firstReady.summary() + " later " +
        laterReady.summary() + " unmatched=" + dropped

    fun summary() = "KK release-draw us first " + first.summary() + " later " + later.summary() + " merged=" + merged
}
