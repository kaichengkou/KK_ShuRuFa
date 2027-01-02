package com.kk.shurufa

import com.kk.shurufa.rime.TouchPath
import com.kk.shurufa.ime.KeyLatency
import org.junit.Assert.*
import org.junit.Test

class EnginePathTest {
    @Test fun costAlignmentAcrossDeleteAndRestart() {
        val path = TouchPath()
        val first = path.next("", 's', 'd', 'a', 1 or (47 shl 8))
        assertEquals("sdAao", first)
        path.accept("", 's', first)
        val next = path.next("s", 'h', null, null, 0)
        path.accept("s", 'h', next)
        assertEquals(first + "u" + "iD-A", path.next("s", 'u', 'i', null, 4))
        assertEquals(first, path.back("sh"))
        assertEquals("", path.back("wrong"))
        path.clear()
        assertEquals("s-A-Ah-A-A", path.next("s", 'h', null, null, 0))
        assertEquals("", path.next("s'", 'u', null, null, 0))
    }

    @Test fun completionRequiresTheFrameThatDrewTheMenu() {
        val timer = KeyLatency()
        timer.start(5000, true); timer.ready(); timer.drawnAt(6000, 9000)
        timer.frame(4500, 4000, 8000)
        assertTrue(timer.frameSummary().contains("first n=0"))
        timer.frame(6000, 6000, 17000)
        assertTrue(timer.frameSummary().contains("first n=1 p50=18"))
        timer.start(24000, false); timer.ready(); timer.drawnAt(26000, 30000)
        timer.detach()
        timer.frame(26000, 26000, 17000)
        assertTrue(timer.frameSummary().contains("later n=0 unmatched=1"))
    }

    @Test fun frameCounterSeparatesFirstAndMergedReleases() {
        val timer = KeyLatency()
        timer.start(1000, true); timer.ready()
        timer.start(2000, false); timer.ready(); timer.draw(6000)
        timer.start(7000, false); timer.ready(); timer.cancel(); timer.draw(8000)
        assertTrue(timer.summary().contains("first n=1 p50=5"))
        assertTrue(timer.summary().contains("later n=0 merged=1"))
    }
}
