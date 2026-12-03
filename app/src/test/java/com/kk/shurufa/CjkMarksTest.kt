package com.kk.shurufa

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.kk.shurufa.keyboard.CjkMarks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 破折号 is one stroke and 省略号 sits at the middle of the character, as Chinese type sets them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CjkMarksTest {
    private val w = 240
    private val h = 100
    private val cy = 50f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 48f; textAlign = Paint.Align.CENTER }

    private fun ink(s: String): Array<BooleanArray> {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); c.drawColor(Color.WHITE)
        assertTrue(CjkMarks.draw(c, s, w / 2f, cy, paint))
        return Array(h) { y -> BooleanArray(w) { x -> Color.red(b.getPixel(x, y)) < 128 } }
    }

    @Test fun theDashIsOneUnbrokenStroke() {
        val row = ink("——")[cy.toInt()]
        val first = row.indexOfFirst { it }; val last = row.indexOfLast { it }
        assertTrue("no gap between the two halves", (first..last).all { row[it] })
        assertTrue("as long as the two dashes it stands for", last - first > paint.measureText("—") * 1.8f)
    }

    @Test fun theDotsAreSixAtTheMiddle() {
        val px = ink("……")
        val rows = px.indices.filter { y -> px[y].any { it } }
        assertEquals("centered on the character's middle", cy, (rows.first() + rows.last()) / 2f, 3f)
        val row = px[cy.toInt()]
        val dots = (1 until w).count { row[it] && !row[it - 1] }
        assertEquals(6, dots)
    }

    @Test fun anythingElseIsLeftToTheFont() {
        val c = Canvas(Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888))
        for (s in listOf("—", "…", "———", "a——", "")) assertFalse(s, CjkMarks.draw(c, s, 5f, 5f, paint))
    }
}
