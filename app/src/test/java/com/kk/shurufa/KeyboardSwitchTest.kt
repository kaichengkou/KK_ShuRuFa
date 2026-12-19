package com.kk.shurufa

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.kk.shurufa.keyboard.BackspaceSwipe
import com.kk.shurufa.keyboard.Dir
import com.kk.shurufa.keyboard.Fn
import com.kk.shurufa.keyboard.Key
import com.kk.shurufa.keyboard.KeyboardListener
import com.kk.shurufa.keyboard.KeyboardView
import com.kk.shurufa.keyboard.LayoutRepo
import com.kk.shurufa.keyboard.Output
import com.kk.shurufa.keyboard.PopupOverlay
import com.kk.shurufa.keyboard.Shift
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyboardSwitchTest {
    private val host = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val prefs = Prefs(host).apply { put(Prefs.ANIMATIONS, false) }
    private var name = "English"
    private var shift = Shift.OFF
    private val typed = mutableListOf<String>()
    private val kb = KeyboardView(host, prefs).apply {
        listener = object : KeyboardListener {
            override fun spaceLabel() = name
            override fun shiftState() = shift
            override fun flickLabel(key: Key, output: Output) = if (shift.on) output.label.uppercase() else output.label
            override fun onOutput(key: Key, output: Output) { typed += output.text }
            override fun onFunction(key: Key) = Unit
            override fun onPress(key: Key) = Unit
            override fun longOptions(key: Key) = emptyList<Output>()
            override fun onOption(key: Key, option: Output) = Unit
            override fun onCursorMove(dx: Int, dy: Int) = Unit
            override fun onCursorMode(active: Boolean) = Unit
            override fun onSwitchLanguage(direction: Int) = null
            override fun onBackspaceRepeat() = Unit
            override fun onBackspaceGesture(action: BackspaceSwipe) = Unit
        }
    }

    private fun attach() {
        host.setContentView(kb, ViewGroup.LayoutParams(-1, -2))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun touch(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x, y, 0)
        try { kb.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    @Test fun anImmediateTapAndTalkBackUseTheIncomingAlphabet() {
        val repo = LayoutRepo(host)
        kb.setRows(repo.keyboard("en").rows)
        attach()
        val old = Bitmap.createBitmap(kb.width, kb.height, Bitmap.Config.ARGB_8888)
        kb.draw(Canvas(old))
        val corner = kb.keyRect { it.main?.text == "q" }!!
        prefs.put(Prefs.ANIMATIONS, true)
        name = "Русский"
        kb.setRows(repo.keyboard("ru").rows, slide = 1)
        // No layout or draw between setRows and the next touch.
        val snapshot = KeyboardView::class.java.getDeclaredField("ghost").apply { isAccessible = true }
        assertTrue("outgoing keys must keep the original language name", old.sameAs(snapshot.get(kb) as Bitmap))
        assertEquals("й", kb.accessibilityNodeProvider!!.createAccessibilityNodeInfo(0)!!.contentDescription.toString())
        touch(MotionEvent.ACTION_DOWN, corner.centerX(), corner.centerY())
        touch(MotionEvent.ACTION_UP, corner.centerX(), corner.centerY())
        assertEquals(listOf("й"), typed)
        assertNull(snapshot.get(kb))
    }

    @Test fun shiftedFlickUsesTheSameCaseOnTheKeyAndInTheBubble() {
        prefs.put(Prefs.KEY_PREVIEW, true)
        prefs.put(Prefs.HINT_MODE, "all")
        shift = Shift.ONCE
        val vowel = Key(Output.of("а"), mapOf(Dir.UP to Output.of("а\u0301")))
        kb.setRows(listOf(listOf(Key(fn = Fn.SPACE)), listOf(vowel)))
        val overlay = PopupOverlay(host, prefs)
        kb.overlay = overlay
        host.setContentView(FrameLayout(host).apply {
            addView(kb, FrameLayout.LayoutParams(-1, -2))
            addView(overlay, FrameLayout.LayoutParams(-1, -1))
        })
        shadowOf(Looper.getMainLooper()).idle()
        fun labels(view: View): List<String> {
            val printed = mutableListOf<String>()
            view.draw(object : Canvas(Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)) {
                override fun drawText(text: CharSequence, start: Int, end: Int, x: Float, y: Float, paint: Paint) {
                    printed += text.substring(start, end)
                }
            })
            return printed
        }
        assertTrue("А\u0301" in labels(kb))
        val key = kb.keyRect { it === vowel }!!
        touch(MotionEvent.ACTION_DOWN, key.centerX(), key.centerY())
        touch(MotionEvent.ACTION_MOVE, key.centerX(), key.centerY() - host.resources.displayMetrics.density * 32)
        assertTrue("А\u0301" in labels(kb))
        assertTrue("А\u0301" in labels(overlay))
        touch(MotionEvent.ACTION_CANCEL, key.centerX(), key.centerY())
        assertTrue(typed.isEmpty())
    }
}
