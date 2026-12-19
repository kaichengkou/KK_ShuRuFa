package com.kk.shurufa.ime

/** Short, local edits for the academic layout. No expression parser or field-wide reads. */
internal object MathInput {
    const val LOOKBACK = 32
    private val numericPower = Regex("""\^\{[+-]?[0-9]+\}\z""")
    private val numericScript = Regex("""(?<!\\)[\^_]\{(?:[+-][0-9]*|[0-9]+)\}\z""")

    /** A number and its unit should not break across lines. Spaces, existing TeX
     * spacing commands and operators like division are left alone. */
    fun unitPrefix(before: String, tex: Boolean): String {
        val last = before.lastOrNull() ?: return ""
        val quantity = last.isDigit() || last in ")]⁰¹²³⁴⁵⁶⁷⁸⁹" ||
            (tex && last == '}' && numericPower.containsMatchIn(before))
        return when {
            !quantity -> ""
            tex -> "\\,"
            else -> "\u202F"
        }
    }

    /** A digit flick emits e.g. ^{7}. Consecutive flicks belong to one TeX group. */
    fun isScriptDigit(tex: String): Boolean =
        tex.length == 4 && tex[0] in "^_" && tex[1] == '{' && tex[2] in '0'..'9' && tex[3] == '}'

    fun previousScript(before: String, digit: String): String? =
        numericScript.find(before)?.value?.takeIf { it.first() == digit.first() }
}
