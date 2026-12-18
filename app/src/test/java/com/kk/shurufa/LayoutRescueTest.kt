package com.kk.shurufa

import com.kk.shurufa.ime.LayoutRescue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LayoutRescueTest {
    @Test fun bothDirectionsAndCase() {
        for ((en, ru) in listOf("ghbdtn" to "привет", "Hello" to "Руддщ", "world" to "цщкдв",
            "qwertyuiopasdfghjkl" to "йцукенгшщзфывапролд", "zxcvbnm" to "ячсмить")) {
            assertEquals(ru, LayoutRescue.map(en))
            assertEquals(en, LayoutRescue.map(ru))
        }
    }

    @Test fun leavesIdentifiersAndPunctuationAlone() {
        for (word in listOf("", "abc", "ab_cd", "знак!", "HELLO", "InSe", "teст", "ёлочка", "ghbdtn1", "can't"))
            assertNull(word, LayoutRescue.map(word))
    }
}
