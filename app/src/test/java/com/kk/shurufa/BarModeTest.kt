package com.kk.shurufa

import com.kk.shurufa.ime.BarMode
import com.kk.shurufa.ime.Panel
import com.kk.shurufa.ime.Sink
import com.kk.shurufa.rime.RimeEngine
import org.junit.Assert.assertEquals
import org.junit.Test

/** The bar's order of precedence, without a keyboard: one plain decision over the state. */
class BarModeTest {
    private val idle = BarMode.Inputs(
        panel = Panel.LETTERS, sink = null, composing = false, pinyinEdit = false, isZh = true,
        rime = RimeEngine.State.READY, greeting = false, predictions = false, clipPending = false, incognito = false,
    )

    private fun mode(change: BarMode.Inputs.() -> BarMode.Inputs) = BarMode.of(idle.change())

    @Test fun nothingToShowLeavesTheTools() {
        assertEquals(BarMode.TOOLBAR, BarMode.of(idle))
    }

    @Test fun panelsWithABarOfTheirOwnComeFirst() {
        assertEquals(BarMode.MATH, mode { copy(panel = Panel.MATH, composing = true, sink = Sink.EMOJI) })
        assertEquals(BarMode.NUM, mode { copy(panel = Panel.NUM, predictions = true) })
    }

    @Test fun anOpenQueryOutranksTheEngineButNotPinyin() {
        assertEquals(BarMode.TRANSLATE, mode { copy(sink = Sink.TRANSLATE, rime = RimeEngine.State.DEPLOYING) })
        assertEquals(BarMode.EMOJI_SEARCH, mode { copy(sink = Sink.EMOJI, rime = RimeEngine.State.FAILED) })
        assertEquals(BarMode.COMPOSITION, mode { copy(sink = Sink.TRANSLATE, composing = true) })
    }

    @Test fun theGreetingGivesWayToAnythingTheUserIsDoing() {
        assertEquals(BarMode.GREETING, mode { copy(greeting = true, clipPending = true) })
        assertEquals(BarMode.SUGGESTIONS, mode { copy(greeting = true, predictions = true) })
        assertEquals(BarMode.EMOJI_SEARCH, mode { copy(greeting = true, sink = Sink.EMOJI) })
        assertEquals(BarMode.COMPOSITION, mode { copy(greeting = true, composing = true) })
    }

    @Test fun chineseNotReadyIsSaidOnlyOnTheLetters() {
        assertEquals(BarMode.DEPLOYING, mode { copy(rime = RimeEngine.State.DEPLOYING) })
        assertEquals(BarMode.PREPARING, mode { copy(rime = RimeEngine.State.PREPARING) })
        assertEquals(BarMode.ENGINE_FAILED, mode { copy(rime = RimeEngine.State.FAILED) })
        assertEquals(BarMode.TOOLBAR, mode { copy(rime = RimeEngine.State.FAILED, isZh = false) })
        assertEquals(BarMode.TOOLBAR, mode { copy(rime = RimeEngine.State.DEPLOYING, panel = Panel.SYMBOLS) })
    }

    @Test fun pinyinEditingIsAKindOfComposing() {
        assertEquals(BarMode.PINYIN_EDIT, mode { copy(composing = true, pinyinEdit = true) })
        assertEquals(BarMode.TOOLBAR, mode { copy(pinyinEdit = true) })
    }

    @Test fun theCopiedChipWaitsForSuggestionsAndHidesInIncognito() {
        assertEquals(BarMode.CLIP, mode { copy(clipPending = true) })
        assertEquals(BarMode.SUGGESTIONS, mode { copy(clipPending = true, predictions = true) })
        assertEquals(BarMode.TOOLBAR, mode { copy(clipPending = true, incognito = true) })
        assertEquals(BarMode.TOOLBAR, mode { copy(clipPending = true, panel = Panel.EMOJI) })
    }
}
