package com.kk.shurufa.ime

import android.content.Context
import android.graphics.Paint
import android.net.ConnectivityManager
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.kk.shurufa.Prefs
import com.kk.shurufa.keyboard.Feel
import com.kk.shurufa.keyboard.Fn
import com.kk.shurufa.keyboard.GridPanel
import com.kk.shurufa.keyboard.Key
import com.kk.shurufa.keyboard.Output
import com.kk.shurufa.keyboard.Ui

/**
 * 表情: the emoji panel (查找 · 最近 · the Unicode groups · 颜文字), skin tones on long-press, the
 * recent lists, and 表情查找 (the keyboard types a word, the bar shows matching emoji). The data
 * is read and checked against the phone's font in the background; only emoji the phone can draw
 * are shown.
 */
class EmojiFeature(private val host: Host) {
    private val ctx get() = host.context
    private val prefs get() = host.prefs
    val data = EmojiData(ctx)

    /** Groups as the phone can draw them. */
    private var groups: List<Pair<String, List<String>>> = emptyList()
    private var drawable: Set<String> = emptySet()
    private var kaomoji: List<String> = emptyList()
    private val recent = mutableListOf<String>()
    private val recentKao = mutableListOf<String>()

    init {
        val st = prefs.state
        recent += st.getString(Prefs.RECENT_EMOJI, "")!!.split(' ').filter { it.isNotEmpty() }
        recentKao += st.getString(Prefs.RECENT_KAOMOJI, "")!!.split('\u0001').filter { it.isNotEmpty() }
    }

    private class Loaded(val groups: List<Pair<String, List<String>>>, val kaomoji: List<String>)

    /** Reads the data and finds what the font can draw, off the main thread. */
    fun load() {
        Background.load({
            runCatching { data.load() }
            val glyphs = Paint()
            val g = data.groups.map { (n, l) -> n to l.filter { glyphs.hasGlyph(it) } }.filter { it.second.isNotEmpty() }
            val k = runCatching { ctx.assets.open("data/kaomoji.txt").bufferedReader().readLines().filter { it.isNotBlank() } }.getOrDefault(emptyList())
            Loaded(g, k)
        }) { l ->
            groups = l.groups
            drawable = l.groups.flatMapTo(HashSet()) { it.second }
            kaomoji = l.kaomoji
            if (built && host.panel == Panel.EMOJI) refresh()
        }
    }

    /** 自动更新: at most once a week, on an unmetered network, when the keyboard starts. */
    fun maybeUpdate() {
        val now = System.currentTimeMillis()
        if (!prefs.emojiAutoUpdate || now - prefs.state.getLong(Prefs.EMOJI_CHECKED, 0L) < 7L * 24 * 3600 * 1000) return
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (cm.activeNetwork == null || cm.isActiveNetworkMetered) return
        prefs.state.edit().putLong(Prefs.EMOJI_CHECKED, now).apply()
        val current = data.version
        Background.download({ runCatching { EmojiData.update(ctx, current) }.getOrNull() }) { v -> if (v != null) load() }
    }

    // ---- the panel ----
    private var built = false
    private lateinit var rail: GridPanel
    private lateinit var shortcuts: GridPanel
    private lateinit var cells: GridPanel
    /** Tab of the emoji panel: 0 最近, 1..n the groups, n+1 颜文字. */
    private var tab = if (recent.isEmpty()) 1 else 0
    private var shown: List<String> = emptyList()

    fun build(): View {
        val panel = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        rail = GridPanel(ctx, prefs).apply {
            theme = host.kbTheme; columns = 1; rowHeightDp = 38f; textSp = Ui.BODY; cellStyle = GridPanel.CellStyle.RAIL
            onItem = { i -> tab = i + 1; refresh() }
            onFeedback = { host.haptics.play(HapticEvent.FUNCTION) }
        }
        cells = GridPanel(ctx, prefs).apply {
            theme = host.kbTheme; columns = 8; rowHeightDp = 42f; textSp = 23f; cellStyle = GridPanel.CellStyle.PLAIN
            cellGapDp = 0f
            cellPadDp = 3f
            emptyText = "发过的表情会出现在这里"
            onItem = { i -> shown.getOrNull(i)?.let { type(it) } }
            onFeedback = { k -> host.haptics.play(if (k == Feel.POPUP) HapticEvent.POPUP else HapticEvent.LETTER) }
            overlay = host.overlay
            // 长按选肤色: the emoji and its forms, six to a row (one row per man/woman form)
            holdCaption = { i -> shown.getOrNull(i)?.let { e ->
                data.displayName(e) ?: data.displayName(base(e)) ?: if (e in kaomoji || e in recentKao) "颜文字" else "表情"
            } }
            longOptionRows = { i -> shown.getOrNull(i)?.let { variantRows(it) }.orEmpty() }
            onLongOption = { _, o -> type(o.text); refreshKeepScroll() }
        }
        val dp = ctx.resources.displayMetrics.density
        val fill = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        panel.addView(rail, LinearLayout.LayoutParams((62 * dp).toInt(), fill))
        panel.addView(cells, LinearLayout.LayoutParams(0, fill, 1f))
        // Two separate touch regions. Even the last row can scroll completely clear of the keys.
        shortcuts = GridPanel(ctx, prefs).apply {
            theme = host.kbTheme; columns = 1; rowHeightDp = 38f; textSp = Ui.BODY
            cellStyle = GridPanel.CellStyle.RAIL; cellGapDp = 2f; cellPadDp = 2f
            setItems(listOf("查找", "最近"))
            onFeedback = { host.haptics.play(HapticEvent.FUNCTION) }
            onItem = { if (it == 0) startSearch() else { tab = 0; refresh() } }
        }
        val keys = host.newKeyboard().apply {
            padTopDp = 0f
            setRows(listOf(listOf(Key(fn = Fn.BACKSPACE)), listOf(Key(fn = Fn.ENTER))))
        }
        val dock = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(shortcuts, LinearLayout.LayoutParams(fill, 0, 1f))
            addView(keys, LinearLayout.LayoutParams(fill, wrap))
        }
        panel.addView(dock, LinearLayout.LayoutParams((60 * dp).toInt(), fill))
        panel.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val w = ((right - left) * .155f).toInt().coerceIn((51 * dp).toInt(), (82 * dp).toInt())
            if (dock.layoutParams.width != w) dock.layoutParams = dock.layoutParams.apply { width = w }
        }
        built = true
        return panel
    }

    fun refresh() {
        if (!built) return
        val kaoTab = groups.size + 1
        tab = tab.coerceIn(0, kaoTab)
        shortcuts.selectedIndex = if (tab == 0) 1 else -1
        rail.selectedIndex = tab - 1
        rail.setItems(groups.map { it.first } + "颜文字", resetScroll = false)
        val kao = tab == kaoTab && groups.isNotEmpty()
        cells.emptyText = if (groups.isEmpty() && tab != 0) "正在整理表情…" else "发过的表情会出现在这里"
        shown = when {
            tab == 0 -> recent.toList()
            kao -> (recentKao + kaomoji).distinct()
            else -> groups.getOrNull(tab - 1)?.second.orEmpty()
        }
        cells.columnWidthDp = if (kao) 98f else 39f
        cells.textSp = if (kao) 14f else 23f
        cells.rowHeightDp = if (kao) 44f else 42f
        // cells with skin tones or man/woman forms get a corner mark
        updateMarks(kao)
        cells.setItems(shown)
    }

    /** Re-reads the current tab without moving the grid (after a tone was chosen). */
    private fun refreshKeepScroll() {
        shown = when (tab) {
            0 -> recent.toList()
            in 1..groups.size -> groups[tab - 1].second
            else -> return
        }
        updateMarks(false)
        cells.setItems(shown, resetScroll = false)
    }

    /** Sends [e] and remembers it among the recent emoji (or kaomoji). */
    fun type(e: String) {
        host.finishComposing()
        host.editor.type(e, pairable = false)
        if (e in kaomoji || recentKao.contains(e)) {
            recentKao.remove(e); recentKao.add(0, e)
            while (recentKao.size > 12) recentKao.removeAt(recentKao.size - 1)
            if (!prefs.incognito) prefs.state.edit().putString(Prefs.RECENT_KAOMOJI, recentKao.joinToString("\u0001")).apply()
            return
        }
        recent.remove(e); recent.add(0, e)
        while (recent.size > 32) recent.removeAt(recent.size - 1)
        if (!prefs.incognito) prefs.state.edit().putString(Prefs.RECENT_EMOJI, recent.joinToString(" ")).apply()
    }

    /** The base emoji a shown one belongs to (a recent skin tone maps back to its base). */
    private fun base(e: String) = data.base(e)
    private fun updateMarks(kao: Boolean) {
        cells.marks = if (kao) emptySet() else shown.indices.filterTo(hashSetOf()) { base(shown[it]) in data.variants }
    }

    private fun variantRows(shown: String): List<List<Output>> {
        val b = base(shown)
        val glyphs = Paint()
        val forms = data.variants[b].orEmpty().filter { glyphs.hasGlyph(it) }
        if (forms.isEmpty()) return listOf(listOf(Output.of(shown)))
        return (listOf(b) + forms).chunked(6).map { row -> row.map { Output.of(it) } }
    }

    // ---- 表情查找 ----

    /** Emoji the phone can draw whose names match [query]. */
    fun search(query: String): List<String> = data.search(query, 160).filter { it in drawable }.take(120)

    /**
     * Opens the letters with the bar showing matching emoji. The query starts from what is
     * selected, or the last word before the cursor, so one tap already finds related emoji.
     */
    fun startSearch() {
        host.finishComposing()
        host.openSink(Sink.EMOJI, contextWord())
    }

    private fun contextWord(): String {
        host.editor.selectedText()?.trim()?.takeIf { it.isNotEmpty() }?.let { return it.take(12) }
        val before = host.editor.textBefore(24).trimEnd()
        if (before.isEmpty()) return ""
        return if (isCjk(before.last())) before.takeLastWhile { isCjk(it) }.takeLast(6)
        else before.takeLastWhile { it.isLetter() }.takeLast(20)
    }
}

internal fun isCjk(c: Char) = Character.UnicodeScript.of(c.code) == Character.UnicodeScript.HAN
