package com.kk.shurufa

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The toolbar's one vocabulary: what is stored, what is shown, and what 小K's door is called. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ToolTest {
    private val prefs = Prefs(ApplicationProvider.getApplicationContext())

    @Test fun nothingStoredGivesTheDefaults() {
        assertEquals(Tool.defaults, prefs.toolbar)
    }

    @Test fun aStoredToolbarKeepsWhatItStillKnows() {
        // a tool from an older version, a repeat, and 快捷面板 (never placed by hand) are left out
        prefs.put(Prefs.TOOLBAR_ITEMS, "math,gone,emoji,math,quick,undo")
        assertEquals(listOf(Tool.MATH, Tool.EMOJI, Tool.UNDO), prefs.toolbar)
    }

    @Test fun theSharksDoorGoesByItsName() {
        assertEquals("小K", Tool.AI.title(prefs))
        prefs.put(Prefs.KAY_NAME, "阿鲨")
        assertEquals("阿鲨", Tool.AI.title(prefs))
        assertEquals("剪贴板", Tool.CLIPBOARD.title(prefs))
    }
}
