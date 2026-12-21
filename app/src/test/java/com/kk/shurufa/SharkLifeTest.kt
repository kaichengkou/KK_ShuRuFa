package com.kk.shurufa

import com.kk.shurufa.keyboard.Shark
import com.kk.shurufa.keyboard.SharkLife
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Drive the space key by its event clock. No wall-clock waits, keyboard contents or Android views. */
class SharkLifeTest {
    private val life = SharkLife
    private val start = 1_000_000L

    @Before @After fun reset() {
        life.saver = false
        life.privateInput = true
        life.privateInput = false
        life.thinking = false
        life.tune = SharkLife.Tune()
    }

    private fun pose(offset: Long) = life.frame(start + offset, 13, still = true).first

    @Test fun aSinglePatWakesFromDeepSleepWithoutStartingAStreak() {
        life.key(start)
        assertEquals(Shark.Face.SLEEP, pose(301000).face)
        life.pat(start + 301000)
        assertEquals(Shark.Face.SURPRISED, pose(301060).face)
        assertEquals(Shark.Face.BLINK, pose(301190).face)
        assertEquals(Shark.Face.HAPPY, pose(301600).face)
        assertTrue(pose(302100).face != Shark.Face.SLEEP)
        assertEquals(Shark.Face.SLEEP, pose(391100).face)
    }

    @Test fun fiveFastPatsCauseOneUninterruptedRecovery() {
        repeat(5) { life.pat(start + it * 210) }
        assertEquals(Shark.Face.SURPRISED, pose(900).face)
        repeat(5) { life.pat(start + 1050 + it * 130) }
        assertEquals(Shark.Face.SLEEP, pose(1800).face)
        assertEquals(Shark.Face.WINK, pose(2500).face)
        life.pat(start + 3400)
        assertEquals(Shark.Extra.HEART, pose(3600).extra)
    }

    @Test fun rapidPatsGetDifferentSilentAnswersAndThenReset() {
        life.pat(start)
        assertEquals(Shark.Extra.HEART, pose(200).extra)
        life.pat(start + 800)
        assertEquals(Shark.Face.WINK, pose(1000).face)
        life.pat(start + 1600)
        assertTrue(pose(1800).let { it.waveLeft && it.wave && it.face == Shark.Face.STAR })
        assertNull(life.saying(start + 1800))
        life.pat(start + 5000)
        assertEquals(Shark.Extra.HEART, pose(5200).extra)
    }

    @Test fun typingClearsEvenAPendingCaptionButTheFilmFinishesSilently() {
        life.tune = SharkLife.Tune(speed = 100, sayEvery = 120)
        life.longAct(start, 0)
        life.key(start + 100)
        assertNull(life.saying(start + 300))
        assertEquals(Shark.Prop.NOTES, pose(300).prop)
        life.longAct(start + 5000, 1)
        assertEquals(Shark.Prop.LAPTOP, pose(5300).prop)
        assertNull(life.saying(start + 5300))
        life.longAct(start + 180_000, 1)
        assertNotNull(life.saying(start + 180_400))
        life.delete(start + 180_500)
        assertNull(life.saying(start + 180_600))
    }

    @Test fun privateTypingCannotAffectTheNextField() {
        repeat(17) { life.key(start + it) }
        repeat(5) { life.delete(start + it + 30) }
        life.longAct(start + 40, 0)
        assertNotNull(life.saying(start + 300))
        life.privateInput = true
        repeat(20) { life.key(start + 400 + it); life.delete(start + 500 + it) }
        life.pat(start + 600)
        life.sent(start + 700)
        life.woke(start + 800)
        assertEquals(0L, life.lastKey)
        assertEquals(Shark.Pose() to SharkLife.REST, life.frame(start + 900, 12, true))
        life.privateInput = false
        life.key(start + 950)
        life.delete(start + 970)
        assertEquals(Shark.Face.CALM, pose(1000).face)
        assertNull(life.saying(start + 1000))
    }

    @Test fun saverCancelsOngoingActsAndKeepsOnlyAStaticPat() {
        life.longAct(start, 1)
        life.saver = true
        life.longAct(start + 400, 0)
        life.key(start + 500)
        assertEquals(Shark.Pose(), pose(600))
        assertNull(life.saying(start + 600))
        life.pat(start + 700)
        assertEquals(Shark.Face.HAPPY, pose(800).face)
        assertEquals(SharkLife.REST, life.frame(start + 1700, 12, true).second)
    }

    @Test fun continuousTypingBlocksIdleActsAndDeepSleepStopsTheTimer() {
        life.tune = SharkLife.Tune(actEvery = 3, longShare = 100, sayEvery = 10)
        repeat(100) {
            val offset = it * 300L
            life.key(start + offset)
            assertEquals(Shark.Prop.NONE, pose(offset).prop)
            assertNull(life.saying(start + offset))
        }
        val (sleep, wait) = life.frame(life.lastKey + 300_000L, 3, still = true)
        assertEquals(Shark.Face.SLEEP, sleep.face)
        assertEquals(SharkLife.REST, wait)
    }
}
