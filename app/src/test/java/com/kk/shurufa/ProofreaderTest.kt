package com.kk.shurufa

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.PinyinTones
import com.kk.shurufa.voice.Heard
import com.kk.shurufa.voice.Proofreader
import com.kk.shurufa.voice.Sounds
import com.kk.shurufa.voice.VoiceMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** 校对: what the recognizer nearly wrote, the person's words and corrections, and what is kept of them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProofreaderTest {
    @get:Rule val folder = TemporaryFolder()
    private val tones = PinyinTones(ApplicationProvider.getApplicationContext<Context>())
    private val memory by lazy { VoiceMemory(File(folder.root, VoiceMemory.FILE)) }
    private var private = false
    private val reader by lazy { Proofreader({ if (private) null else memory }, { null }, Sounds(tones::readings)) }

    /** "他跑[得−1]很快": the characters in brackets came that close to the one before them. */
    private fun heard(s: String): Heard {
        val text = StringBuilder(); val others = HashMap<Int, List<Heard.Other>>()
        var i = 0
        while (i < s.length) {
            if (s[i] != '[') { text.append(s[i++]); continue }
            val end = s.indexOf(']', i)
            others[text.length - 1] = s.substring(i + 1, end).split(' ').map { Heard.Other(it[0], it.substring(1).replace('−', '-').toFloat()) }
            i = end + 1
        }
        return Heard(text.toString(), others)
    }
    private fun read(s: String, scored: Boolean = true) = reader.read(heard(s), scored)

    @Test fun aSmallLeadOfTheCommonParticleIsNotBelieved() {
        assertEquals("他跑得很快。", read("他跑的[得−1 地−4]很快。").text)
        assertEquals("他高兴地跳了起来。", read("他高兴的[得−5 地−1.2]跳了起来。").text)
        // where 的 is right the others are far behind
        assertEquals("我买的很便宜。", read("我买的[得−2.7 地−6]很便宜。").text)
        // 得 and 地 are only written when they are meant, and 的 at the end of a phrase is always 的
        assertEquals("说得好。", read("说得[的−0.1]好。").text)
        assertEquals("是我的。", read("是我的[得−1]。").text)
        assertTrue("the pair is no reason to mark anything", read("他跑的[得−1]很快。").doubts.isEmpty())
    }

    @Test fun aCloseSecondIsMarked() {
        assertEquals(setOf(0), read("清[轻−1.2]坦[谈−4]克").doubts)
        assertTrue(read("她[他−0.1]来了").doubts.isEmpty())
        assertTrue(read("清[轻−2.5]坦克").doubts.isEmpty())
    }

    @Test fun ownWordsAreRecognizedByTheirSound() {
        val before = "这辆清[轻−1]坦间[件−2]真漂亮。"
        assertEquals("这辆清坦间真漂亮。", read(before).text)
        memory.typed("轻坦歼", chosen = true, made = true)
        val after = read(before)
        assertEquals("这辆轻坦歼真漂亮。", after.text)
        assertEquals("这辆清坦间真漂亮。", after.raw)
        assertTrue(after.doubts.isEmpty())
        // the recognizer sure of itself, or another tone: not that word
        assertEquals("清坦间", read("清[轻−6]坦间[件−6]").text)
        memory.typed("被子", chosen = true, made = true)
        assertEquals("买个杯子", read("买个杯[被−1]子").text)
        // unscored, from the phone's own recognizer: only a longer word put together by the person
        assertEquals("这辆轻坦歼真漂亮。", read("这辆清坦间真漂亮。", scored = false).text)
        private = true
        assertEquals("这辆清坦间真漂亮。", read(before).text)
    }

    @Test fun aWordThatWasOnlyChosenNeedsMoreDoubt() {
        memory.typed("权力", chosen = false)
        assertTrue("the first choice is no news", memory.words().isEmpty())
        memory.typed("权力", chosen = true)
        assertEquals("这是我的权利", read("这是我的权利[力−1.2]").text)
        assertEquals("这是我的权力", read("这是我的权利[力−0.3]").text)
        // one of the person's words that was heard as it is stays, whatever else sounds like it
        memory.typed("权利", chosen = true)
        assertEquals("这是我的权利", read("这是我的权利[力−0.3]").text)
    }

    @Test fun aLongerWordIsNotCutUpByAShorter() {
        memory.typed("文凯", chosen = true, made = true)
        memory.typed("霞鹜文楷", chosen = true, made = true)
        assertEquals("换成霞鹜文楷试试", read("换成狭[霞−0.5]务[物−1]文凯[楷−1]试试").text)
    }

    @Test fun whatWasPutRightIsPutRightTheNextTime() {
        val raw = "和张伟说一声"
        memory.corrected(raw, 2, '炜')
        assertEquals("和张炜说一声", read("和张伟说一声").text)
        // beside one of the neighbours only, the recognizer has to have thought of it too
        assertEquals("请张伟来", read("请张伟来").text)
        assertEquals("请张炜来", read("请张伟[炜−3]来").text)
        assertEquals("请张伟来", read("请张伟[炜−5.5]来").text)
        // the second time beside the same neighbour it takes less
        memory.corrected("叫张伟过来", 2, '炜')
        assertEquals("请张炜来", read("请张伟[炜−5.5]来").text)
        // with next to nothing around it, once is not enough either
        memory.corrected("在吗", 0, '再')
        assertEquals("在吗", read("在吗").text)
        assertEquals("再吗", read("在[再−2]吗").text)
        // right as it was heard after all
        memory.corrected(raw, 2, '伟')
        assertEquals("和张伟说一声", read("和张伟[炜−1]说一声").text)
    }

    @Test fun correctionsOfNeighboursDoNotDependOnTheirOrder() {
        val raw = "换成狭务文凯"
        memory.corrected(raw, 5, '楷'); memory.corrected(raw, 3, '鹜'); memory.corrected(raw, 2, '霞')
        assertEquals("换成霞鹜文楷", read(raw).text)
    }

    @Test fun memorySurvivesAndIsCleared() {
        val file = File(folder.root, VoiceMemory.FILE)
        memory.refresh()
        memory.typed("轻坦歼", chosen = true, made = true)
        memory.typed("权力", chosen = true)
        memory.typed("a", chosen = true); memory.typed("一二三四五六七", chosen = true, made = true)
        memory.typed("今天天气不错", chosen = true)
        memory.corrected("和张伟说一声", 2, '炜')
        memory.save()
        val end = System.currentTimeMillis() + 5_000
        while (!file.isFile && System.currentTimeMillis() < end) Thread.sleep(10)
        val again = VoiceMemory(file, { listOf("王小明", "ab", "谢谢您") }).also { it.refresh() }
        assertEquals(setOf("权力" to false, "轻坦歼" to true, "王小明" to true, "谢谢您" to true), again.words().map { it.text to it.made }.toSet())
        assertEquals('炜', again.meant("和张伟说一声", 2)!!.char)
        assertTrue(again.forget("轻坦歼")); assertFalse(again.forget("轻坦歼"))
        again.clear()
        assertFalse(file.exists())
        assertNull(again.meant("和张伟说一声", 2))
        // what is in 自定义词库 is not ours to clear
        assertEquals(listOf("王小明", "谢谢您"), again.words().map { it.text })
    }

    @Test fun theOldestGoWhenThereAreTooMany() {
        var day = 1
        val m = VoiceMemory(File(folder.root, "many.tsv"), today = { day })
        m.typed("轻坦歼", chosen = true, made = true)
        day = 2
        for (i in 0 until 1600) m.typed("${'一' + i / 40}${'丁' + i % 40}", chosen = true)
        val words = m.words().map { it.text }
        assertEquals(1500, words.size)
        assertTrue("a name outlives what was only chosen once", "轻坦歼" in words)
    }

    @Test fun anotherScriptKeepsTheOthersWithTheirCharacters() {
        val map = mapOf('间' to '間', '见' to '見', '件' to '件', '发' to '發')
        fun turn(s: String) = s.map { map[it] ?: it }.joinToString("")
        val h = heard("清[轻−1]坦间[见−1 件−2]发").turned(keepRaw = true, ::turn)
        assertEquals("清坦間發", h.text)
        assertEquals("清坦间发", h.raw)
        assertEquals(listOf('見', '件'), h.others[2]!!.map { it.char })
        // both scripts may be among the others: once is enough, and what is written is none of them
        val s = Heard("间", mapOf(0 to listOf(Heard.Other('間', -1f), Heard.Other('见', -2f), Heard.Other('見', -3f))))
            .turned(keepRaw = false) { t -> t.map { c -> map.entries.firstOrNull { it.value == c }?.key ?: c }.joinToString("") }
        assertEquals(listOf('见'), s.others[0]!!.map { it.char })
        assertTrue(heard("清[轻−1]").turned(keepRaw = true) { it + it }.others.isEmpty())
    }

    @Test fun thePhonesOwnRecognizerListsWhatElseItCouldBe() {
        val h = Heard.among(listOf("", "明天去张伟家", "明天去张炜家", "明天去章伟家", "明天去张伟家里"))
        assertEquals("明天去张伟家", h.text)
        assertEquals(listOf('章'), h.others[3]!!.map { it.char })
        assertEquals(listOf('炜'), h.others[4]!!.map { it.char })
        assertTrue("without a score nothing is marked", h.doubts.isEmpty())
        assertEquals("", Heard.among(emptyList()).text)
    }

    @Test fun charactersAreFoundAgainAfterTheFormatting() {
        assertEquals(listOf(1, 2, -1, 4, 5), Heard.align("嗯明天，去玩", "明天。去玩").toList())
        assertEquals(listOf(0, 3, 4), Heard.align("我，我觉得", "我觉得").toList())
        assertEquals(listOf(-1, -1, 0, -1, 7), Heard.align("用iPhone拍", "a 用 拍").toList())
    }
}
