package com.kk.shurufa.ime

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.kk.shurufa.keyboard.Feel
import com.kk.shurufa.keyboard.Fn
import com.kk.shurufa.keyboard.GridPanel
import com.kk.shurufa.keyboard.Key
import com.kk.shurufa.keyboard.Output
import com.kk.shurufa.keyboard.SheetHandle
import com.kk.shurufa.keyboard.SyllableStrip
import com.kk.shurufa.keyboard.TabStrip
import com.kk.shurufa.keyboard.Ui

/**
 * 展开候选: the opened candidate grid, with 逐字选's and 声调筛选's rows above it and 收起 · 删除 ·
 * 重输 beside it. Picking a word, the long-press menu, the tones and a word put together character
 * by character ([onWord]) go back to the input method.
 */
internal class CandidatePanel(
    private val host: Host,
    private val toneFilter: ToneFilter,
    private val picker: CharPicker,
    /** The grab bar that resizes the grid. */
    val handle: SheetHandle,
    private val pick: (Int) -> Unit,
    private val options: (Int) -> List<Output>,
    private val onOption: (Int, Output) -> Unit,
    private val onTone: (Int) -> Unit,
    private val onWord: () -> Unit,
) {
    private val ctx get() = host.context
    private val prefs get() = host.prefs
    private val grid: GridPanel
    private val toneTabs: TabStrip
    private val slots: SyllableStrip
    private var words: List<String> = emptyList()
    private var notes: List<String> = emptyList()
    private var keys: List<String> = emptyList()
    private var code = ""
    val view: LinearLayout

    init {
        grid = GridPanel(ctx, prefs).apply {
            theme = host.kbTheme; cellStyle = GridPanel.CellStyle.FLAT; columns = 8; rowHeightDp = 50f; textSp = Ui.CANDIDATE
            highlightFirst = true; overlay = host.overlay
            onItem = { i -> if (picker.open) pickCharacter(i) else pick(i) }
            onFeedback = { k -> host.haptics.play(if (k == Feel.POPUP) HapticEvent.POPUP else HapticEvent.LETTER) }
            longOptions = { i -> if (picker.open) emptyList() else options(i) }
            onLongOption = { i, o -> onOption(i, o) }
        }
        val side = host.newKeyboard().apply {
            heightScale = 0.9f
            setRows(listOf(
                listOf(Key(fn = Fn.COLLAPSE, label = "收起")),
                listOf(Key(fn = Fn.BACKSPACE)),
                listOf(Key(fn = Fn.REINPUT, label = "重输")),
            ))
        }
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(grid, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        row.addView(side, LinearLayout.LayoutParams((68f * ctx.resources.displayMetrics.density).toInt(), ViewGroup.LayoutParams.MATCH_PARENT))
        // 声调筛选, in the opened candidates only: the bar stays as it was
        toneTabs = TabStrip(ctx, prefs).apply {
            theme = host.kbTheme; compact = true; quietFirst = true
            onFeedback = { host.haptics.play(HapticEvent.OPTION) }
            onTab = { t -> if (picker.open) { picker.tone = t.toInt(); sync() } else onTone(t.toInt()) }
            onVerticalDrag = { phase, y, v -> when (phase) { 0 -> handle.begin(y); 1 -> handle.drag(y); else -> handle.end(v) } }
        }
        view = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        view.addView(handle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // with several syllables, a row above has a cell for each
        slots = SyllableStrip(ctx, prefs).apply {
            theme = host.kbTheme
            onFeedback = { host.haptics.play(HapticEvent.OPTION) }
            onWords = { if (picker.open) { picker.close(); sync() } else if (toneFilter.filtering) { toneFilter.restart(); onTone(0) } }
            onCell = { i -> picker.open(i); sync() }
            onDone = { onWord() }
            onVerticalDrag = { phase, y, v -> when (phase) { 0 -> handle.begin(y); 1 -> handle.drag(y); else -> handle.end(v) } }
        }
        view.addView(slots, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        view.addView(toneTabs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        view.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    /** Shows [cands] with their [notes], the candidates for [pinyin] (Rime's preedit). */
    fun fill(pinyin: String, cands: List<String>, notes: List<String>, comments: List<String> = emptyList()) {
        words = cands; this.notes = notes
        code = if (toneFilter.filtering) "" else pinyin.replace(" ", "")
        keys = cands.mapIndexed { i, word -> word + "\u0000" + comments.getOrNull(i).orEmpty() + "\u0000" + notes.getOrNull(i).orEmpty() }
        // narrowed by tones, the words no longer say what Rime reads the pinyin as
        picker.follow(pinyin, toneFilter.syllables(pinyin), if (toneFilter.filtering) emptyList() else cands)
        sync()
    }

    /** The rows and the grid as things stand: the words, or the characters of the open slot. */
    fun sync() {
        val syl = if (prefs.toneFilter) toneFilter.syllables() else emptyList()
        val tones = toneFilter.picked(syl)
        slots.visibility = if (syl.size > 1) View.VISIBLE else View.GONE
        toneTabs.visibility = if (syl.isNotEmpty()) View.VISIBLE else View.GONE
        if (picker.open && syl.size != picker.slots.size) picker.close()
        if (syl.size > 1) slots.set(syl.mapIndexed { i, s ->
            SyllableStrip.Cell(picker.text(i), PinyinTones.mark(s, if (picker.open) 0 else tones[i]), picker.picked(i), toned = !picker.open && tones[i] != 0)
        }, picker.at)
        if (syl.isNotEmpty()) {
            if (picker.open) toneTabs.setTabs(ToneFilter.choices(syl[picker.at]), picker.tone.toString())
            else toneTabs.setTabs(ToneFilter.choices(syl[toneFilter.syllable]), tones[toneFilter.syllable].toString())
        }
        if (picker.open) {
            val all = picker.choices()
            grid.notes = emptyList()
            grid.lead = all.indexOf(picker.text(picker.at))
            grid.emptyText = if (picker.tone != 0) "没有这个声调的字" else ""
            grid.setItems(all)
        } else {
            grid.notes = notes
            grid.lead = 0
            grid.emptyText = ""
            grid.setItems(words, keys = keys, code = code)
        }
    }

    private fun pickCharacter(i: Int) {
        val c = picker.choices().getOrNull(i) ?: return
        if (picker.pick(c)) onWord() else sync()
    }
}

/** What holding a word on the bar or in the grid offers. */
internal object CandidateMenus {
    /** [word] as a menu names it: six characters at most. */
    fun menuName(word: String) =
        if (word.codePointCount(0, word.length) > 6) word.substring(0, word.offsetByCodePoints(0, 5)) + "…" else word

    /** An association held: put it in as it is, or never offer it again (and forget it was learned). */
    fun prediction(word: String): List<Output> {
        val shown = menuName(word)
        return listOf(Output("取消", "§cancel"), Output("上屏「$shown」", "§type"), Output("不再联想「$shown」", "§mute"))
    }

    /** One of Rime's candidates held: a character of it (以词定字), or the word lowered or taken off. */
    fun zh(word: String): List<Output> {
        val shown = menuName(word)
        val chars = word.codePoints().toArray().filter { Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN }
        // 以词定字: a character of a word, the rest of the pinyin stays
        val pick = if (word.codePointCount(0, word.length) >= 2 && chars.size >= 2) listOf(
            Output("取首字「${String(Character.toChars(chars.first()))}」", "§first"),
            Output("取末字「${String(Character.toChars(chars.last()))}」", "§last")) else emptyList()
        return listOf(Output("取消", "§cancel")) + pick + Output("不再优先「$shown」", "§forget") + Output("不再出现「$shown」", "§mute")
    }
}
