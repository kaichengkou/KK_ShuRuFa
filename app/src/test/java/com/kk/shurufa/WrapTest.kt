package com.kk.shurufa

import com.kk.shurufa.keyboard.Wrap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Lines broken as one would by hand. A character counts 1, a Latin letter a half. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WrapTest {
    private fun wrap(s: String, max: Float): List<String> {
        val lines = Wrap.lines(s, max) { a, b -> s.substring(a, b).sumOf { (if (it.code < 0x2E80) 5 else 10).toInt() } / 10f }
        // nothing is lost or said twice
        assertEquals(s.replace("\n", ""), lines.joinToString("") { (a, b) -> s.substring(a, b) })
        return lines.map { (a, b) -> s.substring(a, b) }
    }

    @Test fun shortWordsStayTogether() {
        assertEquals(listOf("嗯？"), wrap("嗯？", 12f))
        assertEquals(listOf("第三回啦。", "我这儿是不是比外面凉快？"), wrap("第三回啦。\n我这儿是不是比外面凉快？", 14f))
    }

    @Test fun afterAMarkRatherThanInAWord() {
        assertEquals(listOf("左边有贝壳，", "右边有水草。", "往哪儿游？"), wrap("左边有贝壳，右边有水草。\n往哪儿游？", 10f))
        val l = wrap("我昨天想上候选栏玩，爬到一半，被一个“哈哈哈”挤下来了", 15f)
        assertEquals(2, l.size)
        assertTrue("$l", l[0].endsWith("，") && l[1].startsWith("被") || l[1].startsWith("爬"))
    }

    @Test fun marksNeverBeginALineAndLatinWordsStayWhole() {
        for (max in 5..14) for (s in listOf("你知道吗，海底的朋友说我胖了！我不信……", "用 Gemini 写的，不是 keyboard 自己想的。", "“你好吗”后面写啥，我想了一上午")) {
            for (l in wrap(s, max.toFloat())) {
                assertTrue("$max $l", l.isEmpty() || l[0] !in "，。！？…”")
                assertTrue("$max $l", !l.endsWith("“"))
            }
            if (max >= 5) assertTrue("$max", wrap(s, max.toFloat()).none { it.trim().let { w -> w.endsWith("Gemi") || w.endsWith("keyb") } })
        }
    }

    @Test fun aLongLineIsEven() {
        val l = wrap("要是真长出腿我就去候选栏上面看看那里风景好不好", 14f)
        assertEquals(2, l.size)
        assertTrue("$l", kotlin.math.abs(l[0].length - l[1].length) <= 5)
    }
}
