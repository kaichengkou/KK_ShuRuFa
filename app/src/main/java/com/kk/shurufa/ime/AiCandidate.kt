package com.kk.shurufa.ime

import com.kk.shurufa.Prefs
import com.kk.shurufa.online.AiBudget
import com.kk.shurufa.online.Llm

/**
 * AI 候选 (off unless turned on): when a longer stretch of pinyin rests for a moment, the AI
 * service set for 改写 is asked what it means, with the few characters before the caret as
 * context, and its answer joins the bar after the local first candidate. This sends what is being typed:
 * it is never asked in passwords, addresses or fields that ask not to be learned from.
 */
class AiCandidate(private val prefs: Prefs, private val onReady: () -> Unit) {
    private val ask = QuickAsk(prefs)
    /** The input the answer is for, and the answer. */
    private var forInput = ""
    private var answer = ""
    private var forRequest = ""

    /** The answer for [input], if one came back for exactly that pinyin. */
    fun answerFor(input: String): String? = answer.takeIf { it.isNotEmpty() && forInput == input }

    fun clear() { ask.cancel(); forRequest = ""; forInput = ""; answer = "" }

    /**
     * Called whenever the pinyin changes. [syllables] is how many it has, [first] what Rime puts
     * first (a hint for the service), [before] the text before the caret.
     */
    fun update(input: String, syllables: Int, first: String, before: () -> String, allowed: Boolean) {
        if (!prefs.aiCandidate || !allowed || syllables < prefs.aiCandSyllables || input.length < 6) { clear(); return }
        val target = Llm.resolve(prefs, prefs.quickTarget.ifEmpty { prefs.aiProvider }) ?: return clear()
        val limit = prefs.aiCandContext.coerceIn(0, 80)
        val context = if (limit == 0) "" else before().takeLast(limit).substringAfterLast('\n')
        if (QuickAsk.privateContext(context) || QuickAsk.privateContext(first)) { clear(); return }
        val key = listOf(input, context, first, target, prefs.zhTraditional.toString()).joinToString("\u0000")
        if (key == forRequest || ask.pending(key)) return
        clear()
        if (!AiBudget.mayAsk() || !prefs.quickAiNetworkOk()) return
        val system = system(prefs.zhTraditional)
        ask.ask(key, prefs.aiCandPauseMs.toLong(), { cancelled ->
            Llm.completeQuick(prefs, target, system, "Context: $context\nRime's first guess: $first\nPinyin: $input", cancelled)
        }) { res ->
            val r = res?.trim()?.lineSequence()?.firstOrNull()?.trim().orEmpty()
            if (res != null) forRequest = key // do not pay twice for a duplicate or unusable response
            if (looksRight(r, first) && kotlin.math.abs(r.count { isCjk(it) } - syllables) <= 1) { forInput = input; answer = r; onReady() }
        }
    }

    /** Chinese, not pinyin given back, and something Rime did not already put first. */
    private fun looksRight(r: String, first: String): Boolean {
        if (r.isEmpty() || r == first || r.length > 60) return false
        val han = r.count { isCjk(it) }
        val latin = r.count { it in 'a'..'z' || it in 'A'..'Z' }
        return han >= 2 && latin <= han / 4
    }

    companion object {
        private fun system(traditional: Boolean) =
            "You turn pinyin typed on a phone keyboard into Chinese. The pinyin has no tones; syllables may be " +
                "shortened to initials and may contain a small typo. Using the text already written before it as " +
                "context, and the input method's own first guess as a hint, give the single most likely ${if (traditional) "Traditional" else "Simplified"} " +
                "Chinese for the whole pinyin: natural, as a native speaker would write it, punctuation only where " +
                "clearly meant. Reply with that text only."
    }
}
