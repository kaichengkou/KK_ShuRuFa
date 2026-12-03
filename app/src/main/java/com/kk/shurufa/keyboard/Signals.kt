package com.kk.shurufa.keyboard

/** The shift key's three states: off, for the next letter, and 大写锁定 (a quick second tap). */
enum class Shift {
    OFF, ONCE, LOCKED;

    val on get() = this != OFF

    /** After a tap on shift; [quick] is a second tap soon after the first. */
    fun tapped(quick: Boolean) = when (this) {
        OFF -> ONCE
        ONCE -> if (quick) LOCKED else OFF
        LOCKED -> OFF
    }
}

/** What a swipe on backspace does once let go: up clears the field, down undoes. */
enum class BackspaceSwipe(val label: String) { CLEAR("清空"), UNDO("撤销") }

/**
 * What a touch felt like, for the haptics to answer: the views say what happened under the
 * finger, the service decides how that feels in the hand.
 */
enum class Feel {
    /** A finger came down on something that answers it. */
    PRESS,
    /** A held key opened its options. */
    POPUP,
    /** A swipe crossed the line where it takes effect (language, clear, undo, a panel's height). */
    GESTURE,
    /** A gesture was dragged back before letting go. */
    CANCEL,
    /** One step of a slide through a list. */
    TICK,
    /** One step of a held key repeating. */
    REPEAT,
    /** The caret pad was touched. */
    TOUCH,
}
