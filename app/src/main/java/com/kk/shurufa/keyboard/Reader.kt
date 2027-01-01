package com.kk.shurufa.keyboard

import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityEvent
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.customview.widget.ExploreByTouchHelper
import kotlin.math.roundToInt

/** One thing on a drawn view as a screen reader finds it: its name, where it is, what a double tap does. */
internal class Readable(val name: String, val rect: RectF,
                        val alternatives: List<Pair<String, () -> Unit>> = emptyList(),
                        val act: () -> Unit)

/**
 * 读屏: a view that draws its own buttons (the keys, the candidates) is one blank view to TalkBack.
 * This gives each of [items] a node of its own, so exploring by touch reads what is under the
 * finger and a double tap does what a tap would. Where items overlap, the last one listed wins,
 * as it does for a finger.
 */
internal class Reader(host: View, private val items: () -> List<Readable>) : ExploreByTouchHelper(host) {

    override fun getVirtualViewAt(x: Float, y: Float): Int =
        items().indexOfLast { it.rect.contains(x, y) }.takeIf { it >= 0 } ?: INVALID_ID

    override fun getVisibleVirtualViews(ids: MutableList<Int>) {
        items().indices.forEach { ids += it }
    }

    override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
        val item = items().getOrNull(id)
        if (item == null) {
            // asked about something already gone (the view changed under the reader): an empty node
            node.contentDescription = ""
            node.setBoundsInParent(Rect())
            return
        }
        val r = item.rect
        node.contentDescription = item.name
        node.className = "android.widget.Button"
        node.setBoundsInParent(Rect(r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt()))
        node.addAction(AccessibilityActionCompat.ACTION_CLICK)
        item.alternatives.forEachIndexed { index, choice ->
            node.addAction(AccessibilityActionCompat(firstAction + index, choice.first))
        }
    }

    private val firstAction = 0x7f0f1000

    override fun onPerformActionForVirtualView(id: Int, action: Int, arguments: Bundle?): Boolean {
        val item = items().getOrNull(id) ?: return false
        if (action == AccessibilityNodeInfoCompat.ACTION_CLICK) item.act()
        else (item.alternatives.getOrNull(action - firstAction)?.second ?: return false).invoke()
        // what was done often renames things (shift, the space's language) or replaces them (candidates)
        invalidateRoot()
        sendEventForVirtualView(id, AccessibilityEvent.TYPE_VIEW_CLICKED)
        return true
    }
}
