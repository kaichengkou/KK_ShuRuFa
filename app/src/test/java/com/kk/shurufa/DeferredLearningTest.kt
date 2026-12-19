package com.kk.shurufa

import android.os.Looper
import com.kk.shurufa.ime.DeferredLearning
import com.kk.shurufa.rime.RimeEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 学习延后: a word deleted right after it was committed is not learned. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeferredLearningTest {
    @Test
    @Config(shadows = [ShadowRimeBridge::class], instrumentedPackages = ["com.kk.shurufa.rime"])
    fun forgetWinsOverQueuedRimeJobEvenAfterDeadline() {
        FakeRime.ready()
        val gate = CountDownLatch(1)
        val done = CountDownLatch(1)
        try {
            RimeEngine.whenReady { gate.await(10, TimeUnit.SECONDS) }
            val l = DeferredLearning()
            l.committed("wenjian", "文件")
            l.committed("shiyan", "实验")
            l.flush(all = true)
            assertEquals(0, l.pending)
            assertTrue(l.forget("文件"))
            gate.countDown()
            RimeEngine.whenReady { done.countDown() }
            assertTrue(done.await(10, TimeUnit.SECONDS))
            assertEquals(listOf("shiyan" to "实验"), FakeRime.learned)
        } finally {
            gate.countDown()
            FakeRime.reset()
        }
    }

    @Test fun forgettingPendingWordAlsoCancelsAnOverlappingCommitButKeepsOthers() {
        val learned = mutableListOf<String>()
        val l = DeferredLearning().apply { onTaught = { learned += it.text } }
        l.committed("wenjian", "文件", "打开")
        l.committed("", "文件夹", "我的")
        l.committed("jian", "件", "查看文")
        l.committed("wenxue", "文学", "学习")
        l.committed("ming", "明", "说明")
        assertEquals(true, l.forget("文件"))
        assertEquals(true, l.forget("明"))
        assertEquals(false, l.forget("学"))
        assertEquals(1, l.pending)
        l.flush(true)
        assertEquals(listOf("文学"), learned)
    }

    @Test fun forgottenCorrectionCannotBeAppliedToTheNextChoice() {
        val learned = mutableListOf<DeferredLearning.Item>()
        val l = DeferredLearning().apply { onTaught = { learned += it } }
        l.committed("lixiang", "李想", "名字叫")
        l.deleting { "李想" }
        assertEquals(true, l.forget("李想"))
        l.committed("lixiang", "理想", "名字叫", selected = true)
        l.flush(true)
        assertEquals(null, learned.single().rejected)
    }

    @Test fun sentenceStartAndPersonalLearningDisabledRemainDistinctThroughFlush() {
        val learned = mutableListOf<DeferredLearning.Item>()
        val l = DeferredLearning().apply { onTaught = { learned += it } }
        l.committed("yinhang", "银行", before = "我到")
        l.committed("", "取钱", before = "银行", selected = true)
        l.discardContext()
        l.committed("hangzhou", "杭州", before = "来到", allowPersonal = false)
        l.committed("", "西湖", before = "杭州", selected = true, allowPersonal = false)
        l.committed("chongqing", "重庆")
        l.flush(true)
        assertEquals(listOf("银行", "杭州", "重庆"), learned.map { it.text })
        assertEquals(listOf("", "", ""), learned.map { it.before })
        assertEquals(listOf(false, false, true), learned.map { it.allowPersonal })
    }

    @Test fun continuousInputDoesNotPostponeTheFirstWord() {
        val learned = mutableListOf<String>()
        val l = DeferredLearning().apply { onTaught = { learned += it.text } }
        val loop = shadowOf(Looper.getMainLooper())
        l.committed("", "图书馆", before = "我们去")
        loop.idleFor(Duration.ofSeconds(5))
        l.committed("", "自习", before = "去图书馆")
        loop.idleFor(Duration.ofSeconds(3))
        assertEquals(listOf("图书馆"), learned)
        assertEquals(1, l.pending)
        l.deleting { "自习" }
        loop.idleFor(Duration.ofSeconds(8))
        assertEquals(listOf("图书馆"), learned)
        assertEquals(0, l.pending)
    }

    @Test fun deletedSlipsAreDropped() {
        val l = DeferredLearning()
        var field = ""
        fun commit(py: String, t: String) { l.committed(py, t); field += t }
        fun backspace() { l.deleting { n -> field.takeLast(n) }; field = field.dropLast(1) }
        commit("jintian", "今天"); commit("qushi", "去世")      // meant 去市 … deleted at once
        backspace()
        assertEquals("the slip is dropped, the word before stays", 1, l.pending)
        backspace()
        assertEquals(1, l.pending)
        // punctuation typed after a word, then deleted: the word itself is still kept
        field += "，"; backspace()
        assertEquals(1, l.pending)
        // after the delay it is taught (and leaves the queue)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(DeferredLearning.DELAY_MS + 100))
        assertEquals(0, l.pending)
        // 撤销 and 上滑清空
        commit("nihao", "你好"); l.undone(); assertEquals(0, l.pending)
        commit("nihao", "你好"); commit("shijie", "世界"); l.clearedAll(); assertEquals(0, l.pending)
    }

    @Test fun onlyAQuickReselectionInTheSameContextCountsAsFeedback() {
        val learned = mutableListOf<DeferredLearning.Item>()
        val l = DeferredLearning().apply { onTaught = { learned += it } }
        fun erase() {
            l.committed("shi", "是", "我说")
            l.deleting { "是" }
        }
        erase()
        l.committed("shi", "事", "我说", selected = true)
        erase()
        l.committed("shi", "试", "他想", selected = true)
        erase()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(8100))
        l.committed("shi", "时", "我说")
        l.flush(true)
        assertEquals(listOf("是", null, null), learned.map { it.rejected })
    }
}
