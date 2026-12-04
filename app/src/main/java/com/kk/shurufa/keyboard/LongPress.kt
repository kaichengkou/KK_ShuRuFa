package com.kk.shurufa.keyboard

import android.view.ViewConfiguration
import kotlin.math.max

/**
 * How long a finger is held before a press counts as long (a key's options, a held backspace
 * deleting, a candidate's or a clip's menu): the keyboard's own time, but never shorter than the
 * phone's 触摸和按住延迟 when someone made that longer in 无障碍 (中 1 s, 长 1.5 s) because their
 * hands need the time. FlorisBoard offers the system's delay as a choice; here it is a floor, so
 * the default stays as quick as it was.
 */
internal object LongPress {
    /** Above the system's own default (400 ms since Android 12, 500 before): a choice someone made. */
    private const val SYSTEM_DEFAULT = 500

    fun delay(own: Int, system: Int): Long = (if (system > SYSTEM_DEFAULT) max(own, system) else own).toLong()

    fun delay(own: Int): Long = delay(own, ViewConfiguration.getLongPressTimeout())
}
