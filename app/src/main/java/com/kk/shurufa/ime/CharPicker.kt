package com.kk.shurufa.ime

/**
 * 逐字选 in the opened candidates: a slot for every syllable, holding a character of it — to begin
 * with the one in Rime's own reading. A slot tapped offers every character its syllable has; the
 * one picked goes into the slot and the next slot opens. The last one completes the word. That is
 * how a word no dictionary has (轻坦歼) is put together, and how one wrong character of a long
 * phrase is changed without choosing the rest again.
 */
internal class CharPicker(private val chars: SyllableChars, private val tones: PinyinTones) {
    class Slot(val syllable: String, internal val guess: String?) { internal var picked: String? = null }

    var slots: List<Slot> = emptyList(); private set
    /** The slot being chosen for; -1 while the words are shown. */
    var at = -1; private set
    /** The tone kept for the open slot (0 for any): it narrows only its characters, never the words. */
    var tone = 0
    val open get() = at >= 0
    private var forPinyin = ""
    private val order = ArrayList<Int>()
    /** 简 → 繁 for the characters offered, while 繁体 is typed. */
    var convert: (List<String>) -> List<String> = { it }

    /** Another pinyin (or a part of it chosen) starts over; [words] are the candidates shown for it. */
    fun follow(pinyin: String, syllables: List<String>, words: List<String>) {
        if (pinyin == forPinyin && slots.size == syllables.size) return
        close()
        forPinyin = pinyin
        val whole = words.firstNotNullOfOrNull { w -> split(w).takeIf { it.size == syllables.size && it.all(::isHan) } }
        slots = syllables.mapIndexed { i, s -> Slot(s, whole?.get(i)) }
    }

    /** Back to the words, the slots as they were at first. */
    fun close() { at = -1; tone = 0; order.clear(); slots.forEach { it.picked = null } }

    /** Shows the characters for slot [i]; for the open one, the words again. */
    fun open(i: Int) {
        at = if (i == at || i !in slots.indices) -1 else i
        tone = 0
    }

    fun picked(i: Int) = slots[i].picked != null
    fun text(i: Int): String = slots[i].let { it.picked ?: it.guess ?: convert(chars.of(it.syllable).take(1)).firstOrNull() ?: "·" }

    /** What the open slot can be. */
    fun choices(): List<String> {
        val syllable = slots.getOrNull(at)?.syllable ?: return emptyList()
        val all = chars.of(syllable)
        return convert(if (tone == 0) all else all.filter { c -> c.length == 1 && tone in tones.tonesOf(c[0], syllable) })
    }

    /** Puts [c] into the open slot; true when it was the last one, which completes the word. */
    fun pick(c: String): Boolean {
        if (!open) return false
        slots[at].picked = c
        order.remove(at); order += at
        if (at == slots.lastIndex) return true
        at++
        tone = 0
        return false
    }

    /** The latest pick taken back, its slot open again; false when there is none. */
    fun back(): Boolean {
        val i = order.removeLastOrNull() ?: return false
        slots[i].picked = null
        at = i
        tone = 0
        return true
    }

    /** The word as the slots have it. */
    fun word(): String = slots.indices.joinToString("") { text(it) }

    private companion object {
        fun split(s: String): List<String> {
            val out = ArrayList<String>(s.length)
            var i = 0
            while (i < s.length) { val n = Character.charCount(s.codePointAt(i)); out += s.substring(i, minOf(s.length, i + n)); i += n }
            return out
        }
        fun isHan(s: String) = Character.UnicodeScript.of(s.codePointAt(0)) == Character.UnicodeScript.HAN
    }
}
