package com.kk.shurufa

import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.Background
import com.kk.shurufa.ime.Predictor
import com.kk.shurufa.ime.ZhMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 联想记忆: what was written after what comes first, by the longest context; one-off noise does not. */
@RunWith(RobolectricTestRunner::class)
class ZhMemoryTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun drain() {
        val done = CountDownLatch(1)
        Background.run { done.countDown() }
        assertTrue(done.await(10, TimeUnit.SECONDS))
    }

    @Test fun forgetImmediatelyPersistsWithoutWaitingForTheKeyboardToHide() {
        val m = ZhMemory(ctx)
        m.clear()
        repeat(3) {
            m.learn("下班", "吃饭")
            m.learn("下班", "回家")
        }
        m.pin("下班", "吃饭", true)
        drain()
        assertTrue(m.forget("吃饭"))
        assertTrue(!m.forget("吃饭"))
        drain()
        val after = ZhMemory(ctx)
        after.load()
        drain()
        assertEquals(listOf("回家"), after.suggest("下班"))
        assertTrue(!after.isPinned("下班", "吃饭"))
        after.clear()
    }

    @Test fun weakHistoryLeavesRoomForPublicWordsAndConfirmedHabitsLead() {
        val m = ZhMemory(ctx)
        val p = Predictor(ctx, m)
        for (word in listOf("跑步", "爬山", "踢球", "去机场", "看电影")) m.learn("今天下午", word)
        assertEquals("看电影", p.suggest("今天下午").first())
        m.endSession()
        assertEquals("有空吗", p.suggest("今天下午").first())
        repeat(5) { m.learn("今天下午", "踢球") }
        m.endSession()
        assertEquals("踢球", p.suggest("今天下午").first())
        assertEquals("有空吗", p.suggest("明天下午").first())
        m.pin("今天下午", "爬山", true)
        assertEquals("爬山", p.suggest("今天下午").first())
        assertEquals("有空吗", p.suggest("今天下午", false).first())
    }

    @Test fun changingAChoiceSuppressesPublicAndPersonalFallbackInThisContextOnly() {
        val m = ZhMemory(ctx)
        m.clear()
        val p = Predictor(ctx, m)
        repeat(12) { m.learn("今天下午", "有空吗") }
        m.learn("今天下午", "开会", selected = true, rejected = "有空吗")
        assertEquals("开会", p.suggest("今天下午").first())
        assertTrue("有空吗" !in p.suggest("今天下午"))
        assertTrue("有空吗" in p.suggest("明天下午"))
        assertTrue("有空吗" in p.suggest("今天下午", personal = false))
        m.endSession()
        assertTrue("有空吗" in p.suggest("今天下午"))
        m.pin("今天下午", "有空吗", true)
        m.learn("今天下午", "开会", selected = true, rejected = "有空吗")
        assertEquals("有空吗", p.suggest("今天下午").first())
        m.clear()
        drain()
    }

    @Test fun editsBeforeInitialLoadKeepUnrelatedMemoryAndOverrideTheOldPin() {
        val file = File(ctx.filesDir, "zh_next.tsv")
        file.writeText("明天\t爬山\t3\t100\t6\n明天\t比赛\t2\t100\t4\n明天\t锻炼\t2\t100\t4\n")
        val m = ZhMemory(ctx) { 100 }
        m.forget("比赛")
        m.pin("明天", "去机场", true)
        drain()
        val loaded = ZhMemory(ctx) { 100 }
        loaded.load()
        drain()
        assertEquals(listOf("去机场", "爬山", "锻炼"), loaded.suggest("明天"))
        assertTrue(!loaded.isPinned("明天", "爬山"))
        File(ctx.filesDir, "zh_next.tsv.tmp").writeText("旧快照")
        loaded.clear()
        assertTrue(!file.exists() && !File(ctx.filesDir, "zh_next.tsv.tmp").exists())
    }

    @Test fun remembersWhatFollows() {
        ZhMemory.clearAll(ctx)
        val m = ZhMemory(ctx)
        m.learn("我们明天", "去爬山")
        assertEquals("去爬山", m.suggest("下周我们明天").first())
        // one character of context alone needs to have been seen twice
        assertTrue(m.suggest("后天").isEmpty())
        m.learn("后天", "开会"); assertTrue(m.suggest("天").isEmpty())
        m.learn("前天", "开会")
        assertEquals(listOf("开会"), m.suggest("明天").filter { it == "开会" })
        // the longer context wins over the shorter one
        m.learn("你明天", "上班"); m.learn("你明天", "上班")
        assertEquals("去爬山", m.suggest("我们明天").first())
        assertEquals("上班", m.suggest("你明天").first())
        // not after punctuation, nothing too long, nothing that is not Chinese
        assertTrue(m.suggest("明天。").isEmpty())
        m.learn("今天", "我们一起去学校图书馆"); assertTrue("我们一起去学校图书馆" !in m.suggest("今天"))
    }

    @Test fun keptAcrossRestarts() {
        ZhMemory.clearAll(ctx)
        val m = ZhMemory(ctx)
        m.learn("项目", "进展顺利")
        m.save()
        drain()
        val m2 = ZhMemory(ctx); m2.load()
        drain()
        assertEquals("进展顺利", m2.suggest("这个项目").firstOrNull())
        ZhMemory.clearAll(ctx)
        assertTrue(m2.suggest("这个项目").isEmpty())
    }

    @Test fun shortContextDoesNotLeakAndOnlyHabitsLast() {
        var day = 100
        val m = ZhMemory(ctx) { day }
        m.learn("今天下午", "去机场")
        assertTrue(m.suggest("明天下午").isEmpty())
        m.learn("今天下午", "开会", selected = true)
        day++
        m.learn("今天下午", "开会")
        day += 30
        m.endSession()
        assertEquals(listOf("开会"), m.suggest("今天下午"))
    }

    @Test fun correctionAndPinHaveDifferentPriority() {
        val m = ZhMemory(ctx)
        m.clear()
        repeat(2) { m.learn("下班", "回家") }
        m.learn("下班", "吃饭", selected = true, rejected = "回家")
        assertEquals("吃饭", m.suggest("下班").first())
        assertTrue("回家" !in m.suggest("下班"))
        assertTrue(m.pin("下班", "回家", true))
        repeat(5) { m.learn("下班", "吃饭") }
        assertEquals("回家", m.suggest("下班").first())
        assertTrue(m.pin("下班", "回家", false))
        assertEquals("吃饭", m.suggest("下班").first())
        m.clear()
    }
}
