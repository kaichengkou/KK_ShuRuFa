package com.kk.shurufa.keyboard

import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan

/** What a rewrite changed, marked in it: the characters that are not of the text it was made from. */
internal object TextDiff {
    private const val LONGEST = 800

    /** [text] with what is new against [base] tinted; as it is with no [base], or when either is too long to compare. */
    fun marked(text: String, base: String?, theme: KbTheme): CharSequence {
        if (base == null || base.length > LONGEST || text.length > LONGEST) return text
        val out = SpannableString(text)
        val kept = common(base, text)
        var i = 0
        while (i < text.length) {
            if (kept[i]) { i++; continue }
            var j = i
            while (j < text.length && !kept[j]) j++
            out.setSpan(BackgroundColorSpan(theme.accentSoft), i, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            out.setSpan(ForegroundColorSpan(theme.accent), i, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            i = j
        }
        return out
    }

    /** For each character of [b]: is it part of the longest common subsequence with [a]? */
    private fun common(a: String, b: String): BooleanArray {
        val n = a.length; val m = b.length
        val d = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0)
            d[i][j] = if (a[i] == b[j]) d[i + 1][j + 1] + 1 else maxOf(d[i + 1][j], d[i][j + 1])
        val keep = BooleanArray(m)
        var i = 0; var j = 0
        while (i < n && j < m) when {
            a[i] == b[j] -> { keep[j] = true; i++; j++ }
            d[i + 1][j] >= d[i][j + 1] -> i++
            else -> j++
        }
        return keep
    }
}
