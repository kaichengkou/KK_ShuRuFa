package com.kk.shurufa

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.Background
import com.kk.shurufa.ime.DeferredLearning
import com.kk.shurufa.ime.PersonalLanguageModel
import com.kk.shurufa.ime.ZhMemory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class PersonalLanguageModelTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val file get() = File(ctx.noBackupFilesDir, "kk_personal_lm.bin")
    private var day = 100
    private fun model() = PersonalLanguageModel(ctx) { day }

    @Before @After fun reset() {
        drain()
        PersonalLanguageModel.clearAll(ctx)
    }

    private fun drain() {
        val done = CountDownLatch(1)
        Background.run { done.countDown() }
        assertTrue(done.await(10, TimeUnit.SECONDS))
    }

    @Test fun forgetRemovesSharedTransitionsWithoutErasingTheEntireHistory() {
        val m = model()
        m.clear()
        repeat(5) {
            m.learn("姓名是", "李想", true)
            m.learn("姓名是", "李明", true)
            m.learn("这是", "文件夹", true)
        }
        val shared = m.score("姓名是", "李明")
        val independent = m.score("这是", "文件夹")
        assertTrue(m.forget("李想", before = "姓名是"))
        assertEquals(0f, m.score("姓名是", "李想"))
        assertTrue(m.score("姓名是", "李明") in 0.1f..(shared - 0.01f))
        assertEquals(independent, m.score("这是", "文件夹"))
        assertFalse(m.forget("李想", before = "姓名是"))
        drain()
        val reopened = model()
        reopened.load()
        drain()
        assertEquals(0f, reopened.score("姓名是", "李想"))
        assertEquals(independent, reopened.score("这是", "文件夹"))
    }

    @Test fun forgettingDuringLoadRemovesDiskCountsBeforeMergingGenuineNewChoices() {
        val old = model()
        repeat(8) {
            old.learn("主题", "物理实验", true)
            old.learn("签名", "李想", true)
            old.learn("打开", "文件夹", true)
        }
        old.save()
        drain()
        val m = model()
        val gate = CountDownLatch(1)
        Background.run { gate.await(10, TimeUnit.SECONDS) }
        try {
            m.load()
            m.forget("物理实验", "主题")
            m.forget("李想", "签名")
            m.learn("签名", "李想", true)
            m.save()
        } finally { gate.countDown() }
        drain()
        val restored = model()
        restored.load()
        drain()
        assertEquals(0f, restored.score("主题", "物理实验"))
        assertEquals(0f, restored.score("签名", "李想"))
        assertTrue(restored.score("打开", "文件夹") > 0f)
        restored.learn("签名", "李想", true)
        assertTrue(restored.score("签名", "李想") > 0f)
    }

    @Test fun oneCommitAndMixedOrOversizedTokensDoNotGiveEvidence() {
        val m = model()
        m.learn("你好", "李想", true)
        m.learn("", "哈哈哈哈哈哈哈哈", true)
        assertEquals(0f, m.score("你好", "李想"))
        assertEquals(0f, m.score("", "哈哈哈哈"))
        repeat(5) {
            m.learn("你好", "王先生42", true)
            m.learn("你好", "微信@example", true)
            m.learn("你好", "王先生".repeat(17), true)
        }
        assertEquals(0f, m.score("你好", "王先生"))
        assertEquals(0f, m.score("你好", "微信"))
        assertEquals(0f, m.score("你好", ""))
        assertEquals(0f, m.score("你好", "王先生42"))
    }

    @Test fun confidenceIsSensitiveToContextAndExplicitSelection() {
        val m = model()
        repeat(2) { m.learn("今天去", "银行", true) }
        val exact = m.score("今天去", "银行")
        val shared = m.score("明天去", "银行")
        val suffix = m.score("再去", "银行")
        assertTrue(exact > shared && shared > suffix && suffix > 0f)
        assertTrue(exact > m.score("今天去", "银航"))
        assertTrue(exact > m.score("今天去", "银行开户"))
        assertEquals(m.score("", "银行"), m.score("今天去。", "银行"))
        assertEquals(0f, m.score("今天去", "银"))
        m.learn("今天去", "银行", true)
        assertTrue(m.score("今天去", "银") > 0f)
        assertEquals(0f, m.score("去", "银"))
        val other = model()
        repeat(2) { other.learn("今天去", "银行", false) }
        assertEquals(0f, other.score("今天去", "银行"))
        other.learn("今天去", "银行", false)
        assertTrue(other.score("今天去", "银行") in 0.1f..exact)
    }

    @Test fun surroundingWordsDisambiguateRepeatedHomophonesWithoutAWordList() {
        val m = model()
        repeat(6) {
            m.learn("讨论", "物理实验", true)
            m.learn("不再", "无理取闹", true)
            m.learn("名字叫", "李想", true)
            m.learn("我的", "理想", true)
        }
        assertTrue(m.score("讨论", "物理实验") > m.score("讨论", "无理实验"))
        assertTrue(m.score("不再", "无理取闹") > m.score("不再", "物理取闹"))
        assertTrue(m.score("名字叫", "李想") > m.score("名字叫", "理想"))
        assertTrue(m.score("我的", "理想") > m.score("我的", "李想"))
        repeat(80) { m.learn("讨论", "物理实验", true) }
        val high = m.score("讨论", "物理实验")
        assertTrue(high in 2f..3f)
        day += 45
        assertTrue(m.score("讨论", "物理实验") in 0.1f..(high - 0.01f))
        day += 321
        assertEquals(0f, m.score("讨论", "物理实验"))
    }

    @Test fun aLongerCandidateCanLearnAcrossCommitBoundaries() {
        val m = model()
        repeat(3) {
            m.learn("", "准备", false)
            m.learn("准备", "开会", true)
            m.learn("准备开会", "讨论", true)
        }
        val sentence = m.score("", "准备开会讨论")
        assertTrue(sentence > m.score("", "准备开会淘论"))
        assertTrue(sentence > m.score("", "准备开慧讨论"))
        assertTrue(m.score("准备", "开会讨论") > sentence)
    }

    /**
     * Synthetic adaptation check, not an accuracy estimate. Two profiles make
     * opposite choices among same-length frozen Rime alternatives. Each update
     * teaches one word in its context. Score it inside a longer continuation
     * and check both users tend to prefer the variant they previously chose.
     */
    @Test fun explicitRejectionOnlyWeakensTheMatchingContinuation() {
        val subject = model()
        repeat(8) {
            subject.learn("出发", "前", true)
            subject.learn("出发", "后", true)
            subject.learn("午饭", "前", true)
        }
        val starting = subject.score("出发", "前")
        val unrelated = subject.score("午饭", "前")
        repeat(3) { subject.learn("出发", "时", true, "前") }
        assertTrue(subject.score("出发", "前") < starting)
        assertTrue(subject.score("出发", "后") > subject.score("出发", "前"))
        assertEquals(unrelated, subject.score("午饭", "前"), .001f)
    }

    @Test fun deliberateCorrectionsCanReverseASaturatedHabitWithoutLosingUnrelatedOnes() {
        val pairs = listOf("实" to "试", "田" to "天", "再" to "在", "理" to "李", "的" to "地",
            "里" to "理", "市" to "式", "是" to "事", "像" to "向", "题" to "提")
        for (n in listOf(10, 30, 100)) {
            val costs = pairs.map { (old, new) ->
                val m = model()
                repeat(n) { m.learn("今天去", old, true) }
                repeat(6) { m.learn("他们在", old, true) }
                val control = m.score("他们在", old)
                var tries = 0
                while (tries < 25 && m.score("今天去", new) <= m.score("今天去", old)) {
                    m.learn("今天去", new, true)
                    tries++
                    if (tries <= 2) assertTrue(m.score("今天去", old) > m.score("今天去", new))
                }
                assertEquals(control, m.score("他们在", old))
                tries
            }
            println("Relearn history=$n pairs=" + costs.size + " max=" + costs.max())
            assertTrue(costs.max() <= 12)
        }
    }

    @Test fun oppositeSelectionsReversePreferencesInsideLongerSentences() {
        fun rows(name: String) = requireNotNull(javaClass.getResourceAsStream("/typing/$name.tsv"))
            .bufferedReader().useLines { lines -> lines.map { it.split('\t') }.toList() }
        val alternatives = rows("pinyin").filter { it[0] == "原拼" }.associate { p ->
            val word = p[3]
            word to p[4].split('|').firstOrNull { choice ->
                choice != word && choice.length == word.length && choice.all { it in '\u4e00'..'\u9fff' }
            }
        }
        val cases = rows("next").filter { (_, word, rest) ->
            rest.startsWith(word) && rest.length > word.length && alternatives[word] != null
        }
        val a = model()
        val b = model()
        repeat(3) {
            for ((before, word) in cases) {
                a.learn(before, word, selected = true)
                b.learn(before, alternatives[word]!!, selected = true)
            }
        }
        val reversed = cases.count { (before, word, rest) ->
            val other = alternatives[word]!! + rest.drop(word.length)
            a.score(before, rest) > a.score(before, other) && b.score(before, rest) < b.score(before, other)
        }
        println("personal rerank, opposite preferences: $reversed/${cases.size}")
        assertTrue(cases.size >= 100)
        assertTrue(reversed >= cases.size * 0.9)
    }

    @Test fun pendingDeletionPrivacyAndClearAreRespectedBeforeTeaching() {
        val m = model()
        val queue = DeferredLearning().apply {
            onTaught = { if (it.allowPersonal) m.learn(it.before, it.text, it.selected) }
        }
        repeat(3) {
            queue.committed("yinhang", "银行", before = "今天去", selected = true)
            queue.deleting { "银行" }
            queue.committed("chongqing", "重庆", selected = true)
            queue.discardContext()
            queue.committed("feiji", "飞机", selected = true, allowPersonal = false)
            queue.committed("", "实验室", before = "我的", selected = true)
            queue.flush(true)
        }
        assertEquals(0f, m.score("今天去", "银行"))
        assertEquals(0f, m.score("", "重庆"))
        assertEquals(0f, m.score("", "飞机"))
        assertTrue(m.score("我的", "实验室") > 0f)
        m.save()
        drain()
        assertTrue(file.exists())
        ZhMemory.clearAll(ctx)
        assertFalse(file.exists())
        assertEquals(0f, m.score("我的", "实验室"))
    }

    @Test fun aColdStartMergesEarlySelectionsAndClearInvalidatesQueuedSnapshots() {
        val m = model()
        m.learn("研究", "实验结果", true)
        m.save()
        drain()
        val reopened = model()
        val gate = CountDownLatch(1)
        Background.run { gate.await(10, TimeUnit.SECONDS) }
        try {
            reopened.load()
            reopened.learn("研究", "实验结果", true)
            reopened.save()
        } finally { gate.countDown() }
        drain()
        val score = reopened.score("研究", "实验结果")
        assertTrue(score > 0f)
        val again = model()
        again.load()
        drain()
        assertEquals(score, again.score("研究", "实验结果"))
        val delayed = model()
        val second = CountDownLatch(1)
        Background.run { second.await(10, TimeUnit.SECONDS) }
        try {
            delayed.load()
            again.learn("研究", "实验结果", true)
            again.save()
            PersonalLanguageModel.clearAll(ctx)
        } finally { second.countDown() }
        drain()
        assertEquals(0f, delayed.score("研究", "实验结果"))
        assertFalse(file.exists())
        assertFalse(File(file.path + ".tmp").exists())
    }

    @Test fun boundedSnapshotAndInvalidFilesFallBackToNeutral() {
        val m = model()
        repeat(5000) { i -> m.learn("当天", (0x4e00 + i).toChar().toString() + "结果", true) }
        repeat(4) { m.learn("主题", "太阳能", true) }
        m.save()
        drain()
        assertTrue(file.length() in 1L..PersonalLanguageModel.MAX_BYTES.toLong())
        val original = file.readBytes()
        val fresh = model()
        fresh.load()
        drain()
        assertTrue(fresh.score("主题", "太阳能") > 0f)
        for (invalid in listOf(original.copyOf(original.size - 1), ByteArray(9), ByteArray(PersonalLanguageModel.MAX_BYTES + 1))) {
            file.writeBytes(invalid)
            val restored = model()
            restored.load()
            drain()
            assertEquals(0f, restored.score("主题", "太阳能"))
        }
    }
}
