package com.kk.shurufa

import com.kk.shurufa.keyboard.Shift
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The shift key's cycle: a tap for one capital, a quick second tap to lock, any tap to let go. */
class ShiftTest {
    @Test fun aTapCapitalizesTheNextLetter() {
        assertEquals(Shift.ONCE, Shift.OFF.tapped(quick = false))
        assertEquals(Shift.ONCE, Shift.OFF.tapped(quick = true))
    }

    @Test fun aQuickSecondTapLocks() {
        assertEquals(Shift.LOCKED, Shift.ONCE.tapped(quick = true))
        assertEquals(Shift.OFF, Shift.ONCE.tapped(quick = false))
    }

    @Test fun anyTapReleasesTheLock() {
        assertEquals(Shift.OFF, Shift.LOCKED.tapped(quick = true))
        assertEquals(Shift.OFF, Shift.LOCKED.tapped(quick = false))
    }

    @Test fun onlyOffIsLowercase() {
        assertFalse(Shift.OFF.on)
        assertTrue(Shift.ONCE.on)
        assertTrue(Shift.LOCKED.on)
    }
}
