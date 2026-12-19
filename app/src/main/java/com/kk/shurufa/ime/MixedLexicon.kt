package com.kk.shurufa.ime

import android.content.Context

/**
 * An exact, public lookup for the Chinese keyboard. Ordinary dictionary
 * hits that also look like pinyin are removed at build time (scripts/gen_mixed.py).
 * The small list of proper names and technical terms preserves spelling even
 * when there is a possible segmentation, e.g. OpenAI = o + pen + ai.
 * No user vocabulary, language-model initialization or per-key file access.
 */
internal class MixedLexicon(context: Context) {
    private val app = context.applicationContext
    @Volatile private var words: TsvIndex? = null
    private var loading = false
    private var epoch = 0
    val ready get() = words != null

    @Synchronized fun load() {
        if (loading || ready) return
        val token = epoch
        loading = true
        Background.run {
            try {
                if (synchronized(this) { token != epoch }) return@run
                val table = TsvIndex(app.assets.open("data/mixed_words.txt").use { it.readBytes() })
                synchronized(this) { if (token == epoch) words = table }
            } finally { synchronized(this) { if (token == epoch) loading = false } }
        }
    }

    /** A slow open must not resurrect the table after a low-memory callback. */
    @Synchronized fun trim() {
        epoch++
        loading = false
        words = null
    }

    fun lookup(raw: String, english: Boolean, russian: Boolean): Pair<String, String>? {
        if ((!english && !russian) || raw.length !in 3..20 || raw.any { it !in 'a'..'z' }) return null
        val hit = words?.get(raw) ?: return null
        val tab = hit.indexOf('\t')
        if (english && tab != 0 && hit.isNotEmpty()) {
            val word = if (hit[0] == '=') raw else hit.substringBefore('\t')
            return word to "英"
        }
        if (russian && tab >= 0 && tab < hit.lastIndex) return hit.substring(tab + 1) to "俄"
        return null
    }
}
