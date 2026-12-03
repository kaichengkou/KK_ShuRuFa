package com.kk.shurufa.keyboard

/**
 * Bottom rows of the number/symbol family. They mirror the letters' bottom row: the key that
 * opened the panel (!#1, bottom left) is where ABC is, the key beside it switches 数字 ⇄ 符号,
 * and space and enter keep their places. Row widths add up to the letters' 10.5 units.
 */
object FamilyRows {
    private fun punct(zh: Boolean): Pair<Key, Key> = if (zh)
        Key(main = Output.of("，"), style = KeyStyle.SOFT, flicks = mapOf(Dir.UP to Output.of("、"))) to
            Key(main = Output.of("。"), style = KeyStyle.SOFT, flicks = mapOf(Dir.UP to Output.of("？")))
    else Key(main = Output.of(","), style = KeyStyle.SOFT, flicks = mapOf(Dir.UP to Output.of("!"))) to
        Key(main = Output.of("."), style = KeyStyle.SOFT, flicks = mapOf(Dir.UP to Output.of("?")))

    /** 数字 ⇄ 符号, beside ABC. */
    private fun symbolsKey() = Key(fn = Fn.MORE_SYMBOLS, label = "符号", width = 1.5f)
    /** Back to the letters: the way out is the one tinted, so it is the one found at a glance. */
    private fun abcKey() = Key(fn = Fn.ABC, label = "ABC", width = 1.5f, style = KeyStyle.TINT)

    fun number(zh: Boolean): List<Key> {
        val (comma, period) = punct(zh)
        return listOf(
            abcKey(), symbolsKey(),
            comma, Key(fn = Fn.SPACE, width = 4f), period, Key(fn = Fn.ENTER, width = 1.5f),
        )
    }

    /**
     * Six keys like the other rows. Moving the cursor needs no arrow keys: sliding on space moves
     * it (the academic panel sets that), so ⇥ and ⌫ get full-size keys.
     */
    fun academic(): List<Key> = listOf(
        abcKey(), symbolsKey(),
        Key(fn = Fn.SPACE, label = "‹  空格  ›", width = 3f),
        Key(fn = Fn.NEXT_SLOT, width = 1.5f), Key(fn = Fn.BACKSPACE, width = 1.5f), Key(fn = Fn.ENTER, width = 1.5f),
    )

    fun symbols(): List<Key> = listOf(
        abcKey(), Key(fn = Fn.NUM, label = "123", width = 1.5f),
        Key(fn = Fn.LOCK), Key(fn = Fn.SPACE, width = 4f), Key(fn = Fn.BACKSPACE), Key(fn = Fn.ENTER, width = 1.5f),
    )
}
