package com.kk.shurufa.ime

/**
 * Rime's preedit, taken apart: what has been chosen so far, then the pinyin still to be chosen for,
 * its syllables parted by spaces. Nothing parts the two ("轻tan jian"): the pinyin begins after the
 * last character that is not of it.
 */
internal object Preedit {
    /** Where the pinyin still to be chosen for begins. */
    fun typedFrom(preedit: String): Int = preedit.indexOfLast { !isTyped(it) } + 1

    /** The syllables still to be chosen for. */
    fun syllables(preedit: String): List<String> =
        preedit.substring(typedFrom(preedit)).split(' ', '\'').filter { it.isNotEmpty() }

    /** How many Chinese characters stand before [end]. */
    fun characters(preedit: String, end: Int = typedFrom(preedit)): Int {
        var n = 0
        var i = 0
        while (i < end) {
            val c = preedit.codePointAt(i)
            if (Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN) n++
            i += Character.charCount(c)
        }
        return n
    }

    private fun isTyped(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == 'ü' || c == ' ' || c == '\'' || c == '`'
}
