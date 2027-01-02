package com.kk.shurufa.ime

/**
 * Second pass over the syllable lattice. Adapted from the strategy in CyIME
 * tasks-chinese.gradle.kts and t9_sentence_rescore.cc (bd4631c). Generate
 * complete paths from the KK lexicon independently of the visible Rime page.
 * The bundled Octagram and character models have different scales from CyIME.
 */
internal class PauseDecoder(
    private val model: SentenceModel,
    private val letters: (String) -> List<String>,
    private val phrase: (List<String>) -> String?,
) {
    data class Result(val match: RescueIndex.Match, val margin: Float, val promote: Boolean)
    private data class Ranked(val match: RescueIndex.Match, val score: Float, val edits: Int, val confirmed: Boolean)

    /** The model sees at most four preceding characters plus the new one. */
    private fun add(prefix: String, suffix: String): Float {
        var tail = prefix.takeLast(4)
        var score = 0f
        for (c in suffix) {
            score += model.continuation(tail, c)
            tail = (tail + c).takeLast(4)
        }
        return score
    }

    /** At most 16 paths per syllable boundary, shared by word and character arcs. */
    internal fun generate(before: String, sounds: List<String>, anchor: String = "", cancelled: () -> Boolean): List<String> {
        if (sounds.size !in 2..24) return emptyList()
        val beam = Array(sounds.size + 1) { HashMap<String, Float>() }
        beam[0][""] = 0f
        for (i in sounds.indices) {
            if (cancelled()) return emptyList()
            val paths = beam[i].entries.sortedWith(order).take(WIDTH)
            if (paths.isEmpty()) continue
            val arcs = letters(sounds[i]).take(6).mapIndexed { rank, word ->
                word to (-.45f * rank)
            }.toMutableList()
            val original = anchor.getOrNull(i)?.toString()
            if (original != null && arcs.none { it.first == original }) arcs += original to 0f
            for (end in i+2..minOf(i+4, sounds.size)) {
                val word = phrase(sounds.subList(i, end)) ?: continue
                if (word.length == end - i) arcs += word to (.8f * (word.length - 1))
            }
            for ((text, prior) in paths) {
                if (cancelled()) return emptyList()
                for ((word, weight) in arcs) {
                    if (word.isEmpty() || i + word.length > sounds.size) continue
                    val key = text + word
                    val changed = if (anchor.isEmpty()) 0 else word.indices.count { word[it] != anchor.getOrNull(i + it) }
                    val score = prior + weight + add(before.takeLast(4) + text, word) - changed * 3f
                    val bucket = beam[i + word.length]
                    if (score > (bucket[key] ?: Float.NEGATIVE_INFINITY)) bucket[key] = score
                }
            }
            beam[i].clear()
        }
        return beam.last().entries.sortedWith(order).take(WIDTH).map { it.key }
    }

    fun decode(before: String, menu: List<String>, readings: List<TouchSentence.Reading>,
               valid: (String, List<String>) -> Boolean, personal: ((String) -> Float)?,
               cancelled: () -> Boolean, deep: List<String> = emptyList()): Result? {
        val first = menu.firstOrNull() ?: return null
        val base = readings.firstOrNull { it.edits == 0 && valid(first, it.sounds) }
        val candidates = ArrayList<Ranked>()
        val chunks = HashMap<List<String>, String?>()
        fun lexicalSupport(word: String, sounds: List<String>, at: Int): Int {
            for (len in minOf(4, sounds.size) downTo 2) {
                for (i in maxOf(0, at - len + 1)..minOf(at, sounds.size - len)) {
                    val key = sounds.subList(i, i + len)
                    if (!chunks.containsKey(key)) chunks[key] = phrase(key)
                    if (word.substring(i, i + len) == chunks[key]) return len
                }
            }
            return 0
        }
        val lead = before.takeLast(4)
        val habit = personal?.invoke(first) ?: 0f
        val original = add(lead, first)
        for (reading in readings.take(4)) {
            if (cancelled()) return null
            val sounds = reading.sounds
            val generated = generate(lead, sounds, if (reading === base) first else "", cancelled)
            if (cancelled()) return null
            val options = (menu.take(32) + deep.take(32) + generated).distinct()
            for ((index, text) in options.withIndex()) {
                if (cancelled()) return null
                if (text == first || text.length != sounds.size || !valid(text, sounds)) continue
                if (base != null && text.length != first.length) continue
                val touches = (reading.cost - sounds.size).coerceAtLeast(0) * .1f
                val corrections = 3f * touches + 4f * reading.edits + 2f * maxOf(0, reading.edits - 1)
                val context = ((personal?.invoke(text) ?: 0f) - habit) * text.length
                val language = add(lead, text) - original
                val neural = model.sentenceGain(before, first, text)
                val deepRank = deep.indexOf(text)
                val rime = when {
                    index < minOf(32, menu.size) -> -.15f * index
                    deepRank >= 0 -> -.15f * minOf(deepRank, 16)
                    else -> -2f
                }
                val lexical = generated.indexOf(text).let { if (it < 0) 0f else 1f - .06f * it }
                // A short prefix is not a full sentence. It must not beat all complete paths
                // simply because the rest of the input has yet to form a word.
                val coverage = if (base == null && first.length < text.length) 6f else 0f
                val changes = if (base != null) first.indices.filter { first[it] != text[it] } else emptyList()
                if (changes.size > 3) continue
                val listed = text in menu
                var evidence = 0f
                if (base == null && reading.edits == 0 && text !in deep && context < 1.5f) continue
                if (reading === base) {
                    // The beam prefers common phrases. Require independent confirmation of
                    // each substitution so rare but correctly typed words keep their place.
                    var supported = true
                    for (at in changes) {
                        val change = first.replaceRange(at, at + 1, text[at].toString())
                        if (!listed && context < 1.5f) {
                            val existing = lexicalSupport(first, sounds, at)
                            val proposed = lexicalSupport(text, sounds, at)
                            // No dictionary evidence for changing the leading pair of a
                            // name, or breaking a known word into frequent characters.
                            if ((at < 2 && proposed == 0) || existing > proposed) { supported = false; break }
                        }
                        val delta = model.gain(before, first, change)
                        if (delta < 2.5f && context < 1.5f) { supported = false; break }
                        evidence += delta
                    }
                    if (!supported || neural < 0 && context < 1.5f) continue
                }
                val score = (if (reading === base) evidence + .2f * language.coerceIn(-2f, 2f)
                    else language + neural + coverage - corrections) +
                    context.coerceIn(-4f, 4f) + rime + lexical
                if (!listed && score < 4f && context < 1.5f) continue
                candidates += Ranked(RescueIndex.Match(text, sounds), score, reading.edits, listed || context >= 1.5f || deepRank >= 0 && text in generated)
            }
        }
        val ordered = candidates.sortedByDescending { it.score }.distinctBy { it.match.word }
        val winner = ordered.firstOrNull() ?: return null
        val correction = winner.edits != 0
        val required = when {
            correction && readings.any { it.edits == 0 } -> 20f
            correction -> 5.7f
            else -> 4.5f
        }
        val separation = winner.score - (ordered.getOrNull(1)?.score ?: 0f)
        if (winner.score < (if (correction) 2f else 2.5f) || separation < .5f) return null
        // Never silently complete an abbreviation, change a name of a different length,
        // or let the mere number of extra characters authorize a first-place replacement.
        val promote = winner.confirmed && base != null && winner.score >= required && separation >= 1.7f
        return Result(winner.match, winner.score, promote)
    }

    companion object {
        const val WIDTH = 16
        private val order = compareByDescending<Map.Entry<String, Float>> { it.value }.thenBy { it.key }
    }
}
