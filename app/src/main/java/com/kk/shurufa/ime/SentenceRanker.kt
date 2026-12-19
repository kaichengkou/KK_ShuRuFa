package com.kk.shurufa.ime

/** Reorder real Rime candidates only. A complete, unedited spelling is mandatory.
 * The ordinary mode reserves position zero. The optional first-place mode also
 * requires a larger margin and retains the original first choice right beside it. */
internal class SentenceRanker(private val tones: PinyinTones) {
    data class Pick(val index: Int, val label: String, val first: Boolean)

    fun rank(raw: String, preedit: String, before: String, words: List<String>, comments: List<String>,
             model: SentenceModel?, personal: PersonalLanguageModel?, allowFirst: Boolean): Pick? {
        if (words.size < 2 || raw.length !in 3..120 || (model == null && personal == null)) return null
        val first = words[0]
        if (first.length !in 2..24 || (first.length == 2 && personal == null) ||
            raw.any { it !in 'a'..'z' && it != '\'' } || preedit.any { it !in 'a'..'z' && it !in " '" }) return null
        val end = minOf(words.size, 12)
        if ((1 until end).none { words[it].length == first.length }) return null
        val syllables = preedit.split(' ', '\'').filter { it.isNotEmpty() }
        if (syllables.size != first.length || syllables.joinToString("") != raw.replace("'", "")) return null
        if ('\'' in raw && syllables.joinToString("'") != raw) return null
        fun valid(i: Int) = comments.getOrNull(i)?.startsWith("〔kk:") != true &&
            words[i].all(::isCjk) && tones.fullReading(words[i], syllables)
        if (!valid(0)) return null
        var best = 0f
        var pick: Pick? = null
        val base = personal?.score(before, first) ?: 0f
        for (i in 1 until end) {
            val alt = words[i]
            if (alt.length != first.length || alt == first || !valid(i)) continue
            // Cancel shared fragments, cap the bonus and let repeated personal
            // choices override a conflicting general prior. Single events score zero.
            val history = (((personal?.score(before, alt) ?: 0f) - base) * first.length).coerceIn(-3f, 3f)
            val neural = if (first.length >= 3) model?.gain(before, first, alt) ?: 0f else 0f
            val known = history >= .55f
            val penalty = .12f * (i - 1)
            val gain = when {
                known -> 2f + history * 2f + neural.coerceIn(-.6f, .6f) - penalty
                history <= -.55f -> continue
                else -> neural + history - penalty
            }
            if (gain < 2.5f || gain <= best) continue
            best = gain
            pick = Pick(i, if (known) "习惯" else "整句", allowFirst && gain >= 4.5f)
        }
        return pick
    }
}
