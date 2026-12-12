package com.kk.shurufa.ime

import android.content.Context
import java.io.FileInputStream
import java.nio.channels.FileChannel

/** One stable choice per composition generation. The bar and expanded grid may ask for
 * different page sizes, but share the same promotion and original Rime indices. */
internal class LocalMenu(private val context: Context, private val tones: PinyinTones) {
    @Volatile private var index: RescueIndex? = null
    internal val ready get() = index != null
    @Volatile private var loading = false
    private var generation: Int? = null
    private var input = ""
    private var contextWords: List<String> = emptyList()
    private var preferred = -1
    private var extra: RescueIndex.Match? = null
    private var indices: IntArray? = null
    private var arranged: Pair<List<String>, List<String>>? = null
    private var fetched = 0
    private val edges = CharArray(11)
    private var taps = ""

    fun preload() {
        if (loading || index != null) return
        loading = true
        Background.run {
            try {
                val mapped = context.assets.openFd("rescue.kki").use { asset ->
                    // Use the raw file channel. Some Android releases offset the channel
                    // from createInputStream() themselves, others expose the whole APK.
                    FileInputStream(asset.fileDescriptor).use { stream ->
                        stream.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
                    }
                }
                // Read-only, reclaimable file pages. Pre-fault off the key thread.
                index = RescueIndex(mapped.load())
            } finally { loading = false }
        }
    }

    fun start(words: List<String>) {
        clear()
        contextWords = words
    }

    fun clear() {
        generation = null; input = ""; extra = null; preferred = -1; indices = null
        arranged = null; fetched = 0
        contextWords = emptyList(); taps = ""; edges.fill('\u0000')
    }

    fun record(before: String, letter: Char, alternate: Char?) {
        if (before.length >= edges.size) return
        if (!taps.startsWith(before)) edges.fill('\u0000')
        taps = before + letter
        edges[before.length] = alternate ?: '\u0000'
    }

    fun original(i: Int) = indices?.getOrNull(i) ?: i

    fun corrected(i: Int, raw: String): RescueIndex.Match? =
        extra?.takeIf { original(i) == EXTRA && raw == input }

    fun arrange(gen: Int, raw: String, preedit: String, page: Pair<List<String>, List<String>>,
                recover: Boolean, allowPersonal: Boolean): Pair<List<String>, List<String>> {
        val (words, comments) = page
        if (gen != generation || raw != input) {
            input = raw
            generation = gen
            indices = null
            arranged = null
            fetched = 0
            preferred = -1
            extra = null
            if (raw.length in 2..11 && raw.all { it in 'a'..'z' } && preedit.none(::isCjk) &&
                words.isNotEmpty() && !words.first().equals(raw, ignoreCase = true)) {
                // Personal context can promote an existing choice without changing space.
                if (allowPersonal) {
                    search@ for (word in contextWords) {
                        for (i in 0 until minOf(16, words.size)) {
                            if (words[i] != word) continue
                            if (i > 1) preferred = i
                            break@search
                        }
                    }
                }
                if (recover && preferred < 0) {
                    val m = index?.recover(raw, if (taps == raw) edges else null)
                    if (m != null && (0 until minOf(3, words.size)).none { words[it] == m.word } && !Muted.has(context, m.word) &&
                        !tones.canExplain(words.getOrNull(2), raw, m.word.length)) extra = m
                }
            }
        }
        // The grid fetches 300, then syncBar requests 20. Never shrink the grid's
        // mapping when serving the bar, or a later tap may commit its neighbour.
        val added = extra
        val cached = arranged
        if (cached != null && words.size <= fetched) {
            if (words.size == fetched) return cached
            val count = minOf(cached.first.size, words.size + if (added != null && added.word !in words) 1 else 0)
            return cached.first.subList(0, count) to cached.second.subList(0, count)
        }
        if (added == null && preferred !in 2..words.lastIndex) return page
        val shown = ArrayList<String>(words.size + 1)
        val marks = ArrayList<String>(words.size + 1)
        val mapping = IntArray(words.size + 1)
        fun append(i: Int) {
            mapping[shown.size] = i
            shown += words[i]
            marks += comments.getOrElse(i) { "" }
        }
        for (i in words.indices) {
            if (i == preferred || words[i] == added?.word) continue
            if (i == 1 && preferred > 1) append(preferred)
            append(i)
            if (added != null && i == minOf(1, words.lastIndex)) {
                mapping[shown.size] = EXTRA
                shown += added.word
                marks += "〔kk:" + raw + ">" + added.spelling + "〕"
            }
        }
        indices = if (shown.size == mapping.size) mapping else mapping.copyOf(shown.size)
        fetched = words.size
        return (shown to marks).also { arranged = it }
    }

    private companion object { const val EXTRA = -1 }
}
