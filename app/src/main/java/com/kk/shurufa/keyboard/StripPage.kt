package com.kk.shurufa.keyboard

/**
 * One of the three ways of 小K's strip as it is now: the choices it offers, what is being typed,
 * what came of it, and the one thing to do next. [KayStrip] draws every way from the same parts in
 * the same places; what differs between 改写, 翻译 and 聊天 is only what is in them.
 */
class StripPage internal constructor(
    /** "rewrite", "translate" or "chat". */
    val id: String,
    /** The text at the bottom, next to the keys, and where its caret is (-1: at the end). */
    val source: String = "",
    val caret: Int = -1,
    val placeholder: String = "",
    /** The row of choices; the first [fixed] stay where they are while the others slide. */
    val choices: List<Choice> = emptyList(),
    val fixed: Int = 0,
    /** What came back; [exchange] is another number for each new question, so it is read from its beginning. */
    internal val messages: List<ChatTimeline.Message> = emptyList(),
    internal val exchange: Int = 0,
    /** What is there still belongs to the text before the last change: it stays, faded, until the new one begins. */
    val stale: Boolean = false,
    /** Said where the answer will be while there is none, or under it: what is on its way, what went wrong. */
    val note: String = "",
    /** The note says that something is on its way: dots grow after it. */
    val waiting: Boolean = false,
    /** 小K stands beside the note: it is the one who says it. */
    val shark: Boolean = false,
    /** The button at the end of the text line: the one thing to do next. */
    val main: Act? = null,
    /** Quiet buttons under the answer, from the right. */
    val more: List<Act> = emptyList(),
    /** Who answers, and who else could. */
    val engineName: String = "",
    val engine: String = "",
    val engines: List<PickList.Item> = emptyList(),
) {
    /**
     * A chip of the row. [on]: the one in use. [mine]: added by the user, with a ✕ that takes it
     * away. With a [menu] it opens a list instead, and what is picked there is the choice.
     */
    class Choice(val id: String, val label: String, val on: Boolean = false, val quiet: Boolean = false,
                 val icon: String? = null, val mine: Boolean = false,
                 val menu: List<PickList.Item> = emptyList(), val current: String = "", val said: String = label)

    /** A button: its [label], what it does in full ([said]), whether it can be pressed yet, and whether it is the step to take. */
    class Act(val id: String, val label: String, val said: String = label, val ready: Boolean = true,
              val strong: Boolean = true, val icon: String? = null)

    /** The answer as text (a tool's one message; the conversation's last reply), when it is one to what stands there now. */
    val answer: String get() = if (stale) "" else messages.lastOrNull { !it.mine }?.text.orEmpty()
    val empty get() = source.isEmpty() && messages.isEmpty()
}
