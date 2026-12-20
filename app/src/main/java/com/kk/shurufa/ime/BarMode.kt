package com.kk.shurufa.ime

import com.kk.shurufa.rime.RimeEngine

/**
 * What the bar above the keys shows: one of these at a time, chosen by [of] in a fixed order. A
 * panel with a bar of its own comes first, then a query the user opened, then what the Chinese
 * engine is doing, then the composition, then what follows a word, and the tools last.
 */
internal enum class BarMode {
    /** The academic keyboard's formula bar. */
    MATH,
    /** The number pad's formula bar. */
    NUM,
    /** 翻译: the strip above shows the query; the bar keeps its tools. */
    TRANSLATE,
    /** 小K's line of the day, while nothing else asks for the bar. */
    GREETING,
    /** 查找表情: the query and what it finds. */
    EMOJI_SEARCH,
    /** Chinese is not ready yet: the dictionaries are being copied, or deployed. */
    PREPARING,
    DEPLOYING,
    /** The Chinese engine did not start: a tap tries again. */
    ENGINE_FAILED,
    /** 拼音编辑: the typed letters large, with a caret to place. */
    PINYIN_EDIT,
    /** The pinyin and its candidates. */
    COMPOSITION,
    /** 联想: what may come next after a word. */
    SUGGESTIONS,
    /** The chip offering what was just copied. */
    CLIP,
    TOOLBAR;

    /** What the choice depends on, read once. */
    data class Inputs(
        val panel: Panel,
        val sink: Sink?,
        val composing: Boolean,
        val pinyinEdit: Boolean,
        val isZh: Boolean,
        val rime: RimeEngine.State,
        val greeting: Boolean,
        val predictions: Boolean,
        val clipPending: Boolean,
        val incognito: Boolean,
    )

    companion object {
        fun of(s: Inputs): BarMode {
            val letters = s.panel == Panel.LETTERS
            // a query the user opened shows while no pinyin is being typed: it needs no Chinese engine
            val free = letters && !s.composing
            val zhWaits = s.isZh && letters
            return when {
                s.sink == null && (s.panel == Panel.CLIPBOARD || s.panel == Panel.CURSOR) -> TOOLBAR
                s.panel == Panel.MATH -> MATH
                s.sink == Sink.TRANSLATE && s.panel == Panel.NUM -> TRANSLATE
                s.panel == Panel.NUM -> NUM
                s.sink == Sink.TRANSLATE && free -> TRANSLATE
                s.greeting && s.sink == null && free && !s.predictions -> GREETING
                s.sink == Sink.EMOJI && free -> EMOJI_SEARCH
                zhWaits && s.rime == RimeEngine.State.DEPLOYING -> DEPLOYING
                zhWaits && s.rime == RimeEngine.State.PREPARING -> PREPARING
                zhWaits && s.rime == RimeEngine.State.FAILED -> ENGINE_FAILED
                s.composing && s.pinyinEdit -> PINYIN_EDIT
                s.composing -> COMPOSITION
                s.predictions && letters -> SUGGESTIONS
                s.clipPending && letters && !s.incognito -> CLIP
                else -> TOOLBAR
            }
        }
    }
}
