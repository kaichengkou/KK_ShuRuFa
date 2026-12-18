package com.kk.shurufa.ime

/** A wrong-layout word is an explicit choice, never a space-key correction.
 * Only map letter keys shared by QWERTY and ЙЦУКЕН. In particular a comma
 * or full stop at the end of a word is never guessed to be б or ю. */
internal object LayoutRescue {
    private const val EN = "qwertyuiopasdfghjklzxcvbnm"
    private const val RU = "йцукенгшщзфывапролдячсмить"

    fun map(typed: String): String? {
        if (typed.length !in 4..20 || typed.drop(1).any { it.isUpperCase() }) return null
        val english = typed.first().lowercaseChar() in EN
        val from = if (english) EN else RU
        val to = if (english) RU else EN
        return buildString(typed.length) {
            for (ch in typed) {
                val i = from.indexOf(ch.lowercaseChar())
                if (i < 0) return null
                append(if (ch.isUpperCase()) to[i].uppercaseChar() else to[i])
            }
        }
    }
}
