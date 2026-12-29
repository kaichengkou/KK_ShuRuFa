package com.kk.shurufa.ime

import android.content.Context
import com.kk.shurufa.Prefs
import com.kk.shurufa.keyboard.KbTheme
import com.kk.shurufa.keyboard.KeyboardView
import com.kk.shurufa.keyboard.PopupOverlay

/** What fills the area under the candidate bar. */
enum class Panel { LETTERS, NUM, SYMBOLS, MATH, PHONE, CURSOR, CLIPBOARD, CANDIDATES, QUICK, EMOJI, VOICE, AI }

/**
 * 输入到查询: the keys type into a query of the keyboard's own instead of the app, and the bar
 * shows what the query finds. One mechanism for both.
 */
enum class Sink {
    /** 表情查找: emoji whose names match. */
    EMOJI,
    /** 翻译: the translation strip above the bar. */
    TRANSLATE,
}

/**
 * What a feature of the keyboard (emoji, clipboard, translation, AI, voice) may ask of the input
 * method. Features own their state and views; the input method owns the window, the panels and
 * the bar.
 */
interface Host {
    val context: Context
    val prefs: Prefs
    val kbTheme: KbTheme
    val haptics: Haptics
    val editor: Editor
    val privateInput: Boolean get() = prefs.incognito || editor.secret
    val voiceLocalOnly: Boolean get() = privateInput
    /** 听写 remembers words and corrections here; null while nothing is to be learned (临时模式, a password). */
    val voiceMemory: com.kk.shurufa.voice.VoiceMemory? get() = null
    /** The readings of a character, with tone marks. */
    fun readings(c: Char): List<String> = emptyList()
    /** The other characters [c] could be by its sound: common ones first, those in another tone set back. Empty until read. */
    fun soundsLike(c: Char): List<Char> = emptyList()
    val overlay: PopupOverlay
    val panel: Panel
    /** The query typed while a [Sink] is open. */
    val query: StringBuilder
    /** Where in [query] typing goes (-1: at its end). */
    var queryCaret: Int
    val sink: Sink?
    fun typeInQuery(text: String): Boolean
    fun resetQueryUndo()
    /** The keyboard's current language is Chinese (Rime). */
    val isZh: Boolean
    val language: String

    fun show(panel: Panel)
    fun syncBar()
    /** Commits whatever pinyin is being composed, as the first candidate. */
    fun finishComposing()
    /** Starts typing into a query ([initial] is its first text); [panel] goes to the letters. */
    fun openSink(sink: Sink, initial: String = "")
    /** 小K's strip above the keyboard, as "rewrite", "translate" or "chat"; [tall]: pulled up, to read. */
    fun openStrip(mode: String, tall: Boolean = false)
    /** Closes the query; with [to] set, that panel opens. */
    fun closeSink(to: Panel? = null)
    fun openSettings(page: String? = null)
    /** A key area wired to the input method, for a panel's bottom row. */
    fun newKeyboard(): KeyboardView
    /** A short notice over the bar, instead of a toast over the app. */
    fun notice(text: String)
    /** 撤销 for what a tool just did to the text; [undone] runs after it was taken back. */
    fun offerToolUndo(label: String, undone: (() -> Unit)? = null)
    /** Back to the keys that were there before the clipboard or the edit pad was opened. */
    fun showKeys()
}
