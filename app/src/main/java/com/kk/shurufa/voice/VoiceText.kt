package com.kk.shurufa.voice

/**
 * 断句和标点: turns one recognized utterance into what goes into the field, given the text
 * already before the cursor. Punctuation inside an utterance comes from the model, which sees
 * the whole utterance; nothing here is decided by how long the speaker paused.
 *
 * Styles: "full" keeps the model's punctuation; "chat" drops the full stop at the end (the way
 * people type messages) and joins the next utterance with a comma; "none" removes punctuation
 * and separates with spaces. [fillers] drops hesitation sounds (嗯、呃) and words said twice while
 * thinking (我，我觉得).
 */
object VoiceText {
    class Edit(val deleteBefore: Int, val insert: String)

    private val zhPunct = "，。！？、；：,.!?;:"
    private fun isCjk(c: Char) = Character.UnicodeScript.of(c.code) == Character.UnicodeScript.HAN
    private val filler = Regex("(^|(?<=[，。！？、；：,.!?\\s]))(嗯+|呃+|额+|唔+|emm+|uh+|um+)(?=$|[，、,。.\\s])[，、,。.\\s]*", RegexOption.IGNORE_CASE)
    /** What people say twice while they think. A closed list: 谢谢, 看看 and 对对对 are meant. */
    private val stammer = Regex("(?:^|(?<=[，。！？、；：,.!?\\s]))(我们|你们|他们|我|你|他|她|它|这个|那个|然后|因为|所以|但是|可是|如果)(?:[，、,\\s]*\\1)+(?=[，、,\\s]*[\\u4e00-\\u9fff])")
    private val spaces = Regex("[ \\t\\u00A0\\u3000]+")
    private val multiSpace = Regex("\\s+")

    /** Removes hesitation sounds standing on their own (not 嗯 in “嗯，好的” said as an answer when it is the only word). */
    fun dropFillers(t: String): String {
        val out = filler.replace(t, "").trim()
        return out.ifEmpty { t }
    }

    /** 我，我觉得 → 我觉得. */
    fun dropStammer(t: String): String = stammer.replace(t, "$1")

    private val fullPunct = "，。！？、；：…“”‘’（）《》"

    /**
     * Spaces the recognizers put inside Chinese (SenseVoice marks some word starts with ▁, the AI
     * services space words and digits apart): none between two Chinese characters, none around
     * Chinese punctuation; spaces between Latin or Cyrillic words stay. 盘古之白 comes after.
     */
    fun tidy(s: String): String {
        val t = s.replace(spaces, " ")
        val sb = StringBuilder()
        for ((i, c) in t.withIndex()) {
            if (c == ' ') {
                val p = t.getOrNull(i - 1); val n = t.getOrNull(i + 1)
                if (p == null || n == null) continue
                val pz = isCjk(p) || p in fullPunct
                val nz = isCjk(n) || n in fullPunct
                // between Chinese, or Chinese and a digit or letter: no space (盘古之白 puts its own back)
                if (pz || nz) continue
            }
            sb.append(c)
        }
        return sb.toString()
    }

    private val toFull = mapOf(',' to '，', '.' to '。', '?' to '？', '!' to '！', ':' to '：', ';' to '；', '(' to '（', ')' to '）')

    /**
     * Chinese takes full-width punctuation: the AI services write , . ? ! as in English. Next to
     * a Chinese character they become ，。？！; numbers keep theirs (3.5, 9:30, 1,000), and so does
     * punctuation between Latin words. Straight quotes around Chinese become “ ”.
     */
    fun fullWidth(s: String): String {
        val sb = StringBuilder(s.length)
        var quoteOpen = false
        var prior: Char? = null
        for ((i, c) in s.withIndex()) {
            // what was written so far, already converted: 。 after a closing ” too
            if (c.isWhitespace()) { sb.append(c); continue }
            val prev = prior
            var j = i + 1
            while (j < s.length && s[j].isWhitespace()) j++
            val next = s.getOrNull(j)
            val nearZh = (prev != null && (isCjk(prev) || prev in fullPunct)) || (next != null && isCjk(next))
            val inNumber = prev?.isDigit() == true && next?.isDigit() == true && c in ".:,"
            when {
                c == '"' && nearZh -> { sb.append(if (quoteOpen) '”' else '“'); quoteOpen = !quoteOpen }
                c in toFull && nearZh && !inNumber -> sb.append(toFull[c])
                else -> sb.append(c)
            }
            prior = sb.last()
        }
        return sb.toString()
    }

    fun format(raw: String, before: String, continuing: Boolean, style: String, pangu: Boolean, fillers: Boolean = true): Edit {
        var t = raw.trim()
        if (t.any { isCjk(it) }) t = tidy(fullWidth(t))
        if (fillers) t = dropStammer(dropFillers(t))
        if (t.isEmpty()) return Edit(0, "")
        if (style == "none") {
            val clean = StringBuilder(t.length)
            for ((i, c) in t.withIndex()) {
                val left = t.getOrNull(i - 1)
                val right = t.getOrNull(i + 1)
                val number = c in ".,:" && left?.isDigit() == true && right?.isDigit() == true
                val dotted = c == '.' && left?.isLetterOrDigit() == true && right?.isLetterOrDigit() == true &&
                    !isCjk(left) && !isCjk(right)
                clean.append(if (c in zhPunct && !number && !dotted) ' ' else c)
            }
            t = clean.toString().replace(multiSpace, " ").trim()
        }
        if (style == "chat") t = t.trimEnd('。', '.')
        if (t.isBlank()) return Edit(0, "")
        if (!t.any { isCjk(it) }) {
            val result = latin(t, before)
            return if (pangu) Edit(result.deleteBefore, spaced(result.insert, before.lastOrNull())) else result
        }
        val prevChar = before.lastOrNull()
        when (style) {
            "none" -> {
                if (continuing && prevChar != null && !prevChar.isWhitespace()) t = " $t"
            }
            "chat" -> {
                if (continuing && prevChar != null && prevChar !in zhPunct && !prevChar.isWhitespace()) t = "，$t"
            }
        }
        if (pangu) t = spaced(t, prevChar)
        return Edit(0, t)
    }
    /** English, Russian: a space between sentences, a capital after a sentence end. */
    private fun latin(t0: String, before: String): Edit {
        var t = t0
        val prev = before.trimEnd()
        val sentenceStart = before.endsWith('\n') || prev.isEmpty() || prev.last() in ".!?。！？"
        if (sentenceStart && t.getOrNull(1)?.isUpperCase() != true) t = t.replaceFirstChar { it.uppercaseChar() }
        if (before.isNotEmpty() && !before.last().isWhitespace() && !isCjk(before.last())) t = " $t"
        return Edit(0, t)
    }

    /** A space between Chinese and Latin letters or digits (盘古之白). */
    fun spaced(s: String, previous: Char? = null): String {
        val sb = StringBuilder()
        for ((i, c) in s.withIndex()) {
            val p = if (i > 0) s[i - 1] else previous
            if (p != null) {
                val pl = p.isLetterOrDigit() && !isCjk(p) && p.code < 0x3000
                val cl = c.isLetterOrDigit() && !isCjk(c) && c.code < 0x3000
                if ((isCjk(p) && cl) || (pl && isCjk(c))) sb.append(' ')
            }
            sb.append(c)
        }
        return sb.toString()
    }
}
