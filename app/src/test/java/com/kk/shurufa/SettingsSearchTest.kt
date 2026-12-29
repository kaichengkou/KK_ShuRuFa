package com.kk.shurufa.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 搜索设置 knows every control on the pages by its own name, so that what is found can be shown; and finds them by other words too. */
class SettingsSearchTest {
    private val source = File("src/main/java/com/kk/shurufa/settings").listFiles()!!.filter { it.extension == "kt" && it.name != "SettingsSearch.kt" }.associate { it.name to it.readText() }
    private val titles = SettingsSearch.ALL.map { it.title }.toSet()

    @Test fun everyControlCanBeFound() {
        val control = Regex("""\b(?:Toggle|IntSlider|FloatSlider|Choice)\(prefs, [\w.]+, "([^"]+)"|\b(?:SwitchRow|PickRow)\("([^"]+)"""")
        val seen = source.values.flatMap { control.findAll(it) }.map { m -> m.groupValues.drop(1).first { it.isNotEmpty() } }.toSet()
        assertTrue("only ${seen.size} controls seen", seen.size > 95)
        // inside one service's card on the AI page: the page itself is what is found
        assertEquals(emptySet<String>(), seen - titles - setOf("接口格式", "默认模型"))
    }

    @Test fun nothingIsListedThatIsNotThere() {
        val all = source.values.joinToString("\n") + File("src/main/java/com/kk/shurufa/ime/Haptics.kt").readText()
        assertEquals(emptyList<String>(), titles.filter { "\"$it\"" !in all })
        assertEquals("each once on its page", SettingsSearch.ALL.size, SettingsSearch.ALL.map { it.page to it.title }.toSet().size)
    }

    private fun find(q: String) = SettingsSearch.find(q) { mapOf("haptics" to "振动与声音", "look" to "外观", "chinese" to "中文")[it].orEmpty() }.map { it.title }

    @Test fun byNameAndByOtherWords() {
        assertEquals("振动", find("振动").first())
        assertEquals("振动", find("震动").first())
        assertEquals("明暗", find("深色").first())
        assertEquals("联想", find("联想").first())
        assertTrue("智能判断落点" in find("误触"))
        assertTrue("自动纠错" in find("英语 拼写"))
        assertTrue("数学符号输出为" in find("latex"))
        assertEquals(emptyList<String>(), find("   "))
        assertEquals(emptyList<String>(), find("火星语"))
    }
}
