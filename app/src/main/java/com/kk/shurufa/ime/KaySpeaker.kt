package com.kk.shurufa.ime

/**
 * 小K's voice on its page: [KayVoice] reads the words out (朗读), [KayBabble] says them as 咿呀,
 * a syllable for each character. Either way the bubble shows the words as they are said ([now]).
 */
interface KaySpeaker {
    /** Something changed: it started, ended, or failed ([failure]). On the main thread. */
    var onChange: (() -> Unit)?
    /** Why it could not talk the last time, for the page to say and then clear. */
    var failure: String?
    /** What is being said, null when quiet. */
    val text: String?
    /** Says [say] from the start (anything it was saying stops). */
    fun speak(say: String)
    /** Quiet, now. */
    fun stop()
    fun destroy()
    /** Where the voice is (main thread), or null when quiet. */
    fun now(): KayVoice.Now?
}
