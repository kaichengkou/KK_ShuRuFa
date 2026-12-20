package com.kk.shurufa.ime

import android.content.ClipData
import android.text.Html
import android.text.SpannableString
import android.text.Spanned
import android.text.SpannedString
import android.text.style.*

/** Only transferable styling belongs on the clipboard. Discard composing, selection,
 * spellcheck and application-private spans. Freeze the result before the next edit. */
internal object ClipFormatting {
    /** Some apps supply plain text and separate HTML. Keep only the current clip's
     * bounded representation in memory and parse markup only on a user-initiated paste. */
    class Style(private val source: CharSequence, private val html: String?) {
        fun matches(text: String) = text.contentEquals(source)

        fun value(): CharSequence {
            if (source is Spanned || html == null) return source
            val parsed = runCatching { Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT) }.getOrNull()
                ?: return source
            // Block tags add trailing newlines. Never substitute different text for
            // what the user saw, including whitespace, embedded objects or hidden links.
            if (parsed.length < source.length || !parsed.startsWith(source) ||
                (source.length until parsed.length).any { parsed[it] != '\n' }) return source
            return clean(parsed.subSequence(0, source.length))
        }
    }

    fun style(item: ClipData.Item): Style? {
        val source = item.text ?: return null
        val native = if (source is Spanned) clean(source) else source.toString()
        if (native is Spanned) return Style(native, null)
        val html = item.htmlText?.takeIf { it.length in 1..32_768 } ?: return null
        return Style(native, html)
    }

    fun clean(value: CharSequence): CharSequence {
        if (value !is Spanned) return value.toString()
        val out = SpannableString(value.toString())
        var styled = false
        for (span in value.getSpans(0, value.length, CharacterStyle::class.java)) {
            if (value.getSpanFlags(span) and Spanned.SPAN_COMPOSING != 0) continue
            val start = value.getSpanStart(span)
            val end = value.getSpanEnd(span)
            if (start !in 0 until end || end > value.length) continue
            val copy = when (span) {
                is StyleSpan -> StyleSpan(span.style)
                is UnderlineSpan -> UnderlineSpan()
                is StrikethroughSpan -> StrikethroughSpan()
                is ForegroundColorSpan -> ForegroundColorSpan(span.foregroundColor)
                is BackgroundColorSpan -> BackgroundColorSpan(span.backgroundColor)
                is SuperscriptSpan -> SuperscriptSpan()
                is SubscriptSpan -> SubscriptSpan()
                is RelativeSizeSpan -> RelativeSizeSpan(span.sizeChange)
                is AbsoluteSizeSpan -> AbsoluteSizeSpan(span.size, span.dip)
                is TypefaceSpan -> TypefaceSpan(span.family ?: continue)
                is URLSpan -> URLSpan(span.url)
                else -> continue
            }
            out.setSpan(copy, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            styled = true
        }
        return if (styled) SpannedString(out) else out.toString()
    }

    fun clip(value: CharSequence, plain: Boolean): ClipData {
        val safe = if (plain) value.toString() else clean(value)
        return if (safe is Spanned) ClipData.newHtmlText("KK输入法", safe,
            Html.toHtml(safe, Html.TO_HTML_PARAGRAPH_LINES_CONSECUTIVE))
        else ClipData.newPlainText("KK输入法", safe)
    }
}
