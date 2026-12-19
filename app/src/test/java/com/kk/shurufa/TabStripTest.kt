package com.kk.shurufa

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.keyboard.LayoutRepo
import com.kk.shurufa.keyboard.TabStrip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The clipboard's filter row: tabs as wide as their names, the rest of the row is empty. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class TabStripTest {
    @Test fun eightAcademicTabsFitANarrowScreenAndKeepTheirTouchTargets() {
        val base = ApplicationProvider.getApplicationContext<android.content.Context>()
        val ctx = base.createConfigurationContext(Configuration(base.resources.configuration).apply { fontScale = 1.6f })
        val tabs = LayoutRepo(ctx).math().tabs
        val picked = mutableListOf<String>()
        val strip = TabStrip(ctx, Prefs(ctx)).apply {
            setTabs(tabs.map { it.id to it.name }, "calc")
            onTab = { picked += it }
        }
        val dp = ctx.resources.displayMetrics.density
        val w = (320 * dp).toInt()
        val slot = (w - 8 * dp) / tabs.size
        strip.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        strip.layout(0, 0, w, strip.measuredHeight)
        val labels = mutableListOf<String>()
        strip.draw(object : Canvas(Bitmap.createBitmap(w, strip.height, Bitmap.Config.ARGB_8888)) {
            override fun drawText(text: CharSequence, start: Int, end: Int, x: Float, y: Float, paint: Paint) {
                val label = text.substring(start, end)
                labels += label
                assertTrue(label, paint.measureText(label) <= slot - 5 * dp)
            }
        })
        assertEquals(tabs.map { it.name }, labels)
        for (i in tabs.indices) {
            val x = 4 * dp + (i + 0.5f) * slot
            val t = SystemClock.uptimeMillis()
            strip.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, strip.height / 2f, 0))
            strip.dispatchTouchEvent(MotionEvent.obtain(t, t + 50, MotionEvent.ACTION_UP, x, strip.height / 2f, 0))
        }
        assertEquals(tabs.map { it.id }.filterNot { it == "calc" }, picked)
    }

    @Test fun emptyRestOfTheRowIsNotATab() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val picked = mutableListOf<String>()
        val strip = TabStrip(ctx, Prefs(ctx)).apply {
            compact = true
            setTabs(listOf("" to "全部", "code" to "验证码", "link" to "链接"), "")
            onTab = { picked += it }
        }
        val w = ctx.resources.displayMetrics.widthPixels
        strip.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        strip.layout(0, 0, w, strip.measuredHeight)
        fun tap(x: Float) {
            val t = SystemClock.uptimeMillis()
            strip.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, strip.height / 2f, 0))
            strip.dispatchTouchEvent(MotionEvent.obtain(t, t + 50, MotionEvent.ACTION_UP, x, strip.height / 2f, 0))
        }
        tap(w * 0.85f)                // the empty right side
        assertEquals(emptyList<String>(), picked)
        tap(w * 0.2f)                 // on 验证码
        assertEquals(listOf("code"), picked)
        // with a sheet to move, dragging up on the row (even its empty part) moves the sheet
        val phases = mutableListOf<Int>()
        strip.onVerticalDrag = { phase, _, _ -> phases += phase }
        val t = SystemClock.uptimeMillis(); val y = strip.height / 2f; val x = w * 0.85f
        strip.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        for (k in 1..6) strip.dispatchTouchEvent(MotionEvent.obtain(t, t + k * 16, MotionEvent.ACTION_MOVE, x, y - k * 20f, 0))
        strip.dispatchTouchEvent(MotionEvent.obtain(t, t + 120, MotionEvent.ACTION_UP, x, y - 120f, 0))
        assertEquals(0, phases.first()); assertEquals(2, phases.last()); assertEquals(true, phases.contains(1))
        // a drag that started on a tab picks nothing
        phases.clear(); picked.clear()
        strip.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, w * 0.2f, y, 0))
        for (k in 1..6) strip.dispatchTouchEvent(MotionEvent.obtain(t, t + k * 16, MotionEvent.ACTION_MOVE, w * 0.2f, y - k * 20f, 0))
        strip.dispatchTouchEvent(MotionEvent.obtain(t, t + 120, MotionEvent.ACTION_UP, w * 0.2f, y - 120f, 0))
        assertEquals(emptyList<String>(), picked); assertEquals(2, phases.last())
    }
}
