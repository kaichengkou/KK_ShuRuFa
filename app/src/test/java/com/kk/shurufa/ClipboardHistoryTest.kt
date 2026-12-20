package com.kk.shurufa

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.Background
import com.kk.shurufa.ime.ClipHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClipboardHistoryTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val file = File.createTempFile("history", ".txt", ctx.filesDir)
    private var limit = 4
    private val history = ClipHistory(file, ctx.noBackupFilesDir) { limit }
    private fun recent() = history.entries().filterNot { it.pinned }.map { it.text }
    private fun saved() = history.favorites().map { it.text }
    private fun pin(text: String) { history.add(text); history.togglePin(text) }

    @Test fun reorderAndTrimDoNotDisplaceFavorites() {
        pin("一"); pin("二"); pin("三")
        history.moveToFront("一")
        history.add("二")
        assertEquals(listOf("一", "三", "二"), saved())
        listOf("A", "B", "C", "D").forEach { history.add(it) }
        limit = 2
        assertTrue(history.enforceLimit())
        assertEquals(listOf("D", "C"), recent())
        history.togglePin("三")
        assertEquals(listOf("三", "D"), recent())
        assertEquals(listOf("一", "二"), saved())

        val drained = CountDownLatch(1)
        Background.run { drained.countDown() }
        assertTrue(drained.await(5, TimeUnit.SECONDS))
        assertFalse(File(ctx.noBackupFilesDir, file.name + ".tmp").exists())
        assertEquals(history.entries(), ClipHistory(file) { limit }.entries())
    }

    @Test fun undoRestoresFilteredEntriesInPlaceAndKeepsNewCopiesFirst() {
        pin("置顶")
        listOf("A", "B", "C", "D").forEach { history.add(it) }
        val removal = history.removeEntries(history.entries().filter { it.text in setOf("C", "A") })!!
        assertEquals(listOf("D", "B"), recent())
        history.add("E")
        history.restore(removal)
        assertEquals(listOf("E", "D", "C", "B"), recent())
        assertEquals(listOf("置顶"), saved())
        val stale = history.entries().first { it.text == "C" }
        history.add("C")
        assertNull(history.removeEntries(listOf(stale)))
        assertEquals(listOf("C", "E", "D", "B"), recent())
    }

    @Test fun undoAfterAnotherCopyNeverDuplicatesTheFavorite() {
        pin("一"); pin("二")
        val removal = history.removeEntries(history.favorites().takeLast(1))!!
        history.add("一")
        history.add("普通")
        history.restore(removal)
        assertEquals(listOf("二", "一"), saved())
        assertEquals(listOf("普通"), recent())
    }
}
