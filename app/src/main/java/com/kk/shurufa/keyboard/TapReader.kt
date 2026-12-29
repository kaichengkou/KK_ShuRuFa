package com.kk.shurufa.keyboard

import kotlin.math.abs

/** What the letters typed so far say about the next one: the natural log of how likely it is, as far as is known. */
fun interface LetterOdds {
    fun of(letter: Char): Float
}

/**
 * 智能落点: which letter a tap near the line between two keys was meant for. Well inside a key a tap
 * is that key's, always. In the narrow band along its edges the neighbours are asked too, and the
 * tap goes to the one that explains it best: how far it landed from where taps on that key land,
 * and how likely that letter is after the ones just typed. After `zhon` the g reaches a little
 * into f and h; after nothing at all every key is as wide as it is drawn.
 *
 * Distances are in cells (a key and its share of the gaps), so one set of numbers serves every
 * key size. They come from replaying the pinyin of the bundled words with taps scattered as
 * two thumbs scatter them (see TapReaderTest): about two letters in five that used to land on
 * a neighbour are read right, and 简拼, where the next letter follows no pattern, is not hurt.
 */
internal object TapReader {
    /** How far past its own cell a likely key may reach. */
    const val REACH_X = 0.20f
    const val REACH_Y = 0.15f
    /** How taps scatter around where they aim. */
    private const val SPREAD_X = 0.24f
    private const val SPREAD_Y = 0.20f
    /** How much of the language model's say counts: less than all of it, people write new things. */
    private const val TRUST = 0.6f

    /** A tap this near the middle of its key is that key's, whatever is likely. */
    fun certain(dx: Float, dy: Float) = abs(dx) < 0.5f - REACH_X && abs(dy) < 0.5f - REACH_Y

    /** Whether a key may claim a tap that far from its middle. */
    fun reaches(dx: Float, dy: Float) = abs(dx) <= 0.5f + REACH_X && abs(dy) <= 0.5f + REACH_Y

    fun score(dx: Float, dy: Float, odds: Float): Float =
        -(dx * dx) / (2 * SPREAD_X * SPREAD_X) - (dy * dy) / (2 * SPREAD_Y * SPREAD_Y) + TRUST * odds
}
