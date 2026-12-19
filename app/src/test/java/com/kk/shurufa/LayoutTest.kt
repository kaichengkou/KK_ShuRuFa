package com.kk.shurufa

import com.kk.shurufa.ime.Calc
import com.kk.shurufa.ime.MathInput
import com.kk.shurufa.keyboard.Dir
import com.kk.shurufa.keyboard.Fn
import com.kk.shurufa.keyboard.LayoutRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LayoutTest {
    private val repo = LayoutRepo(null, source = { File("src/main/assets/layouts/$it").readText() })

    @Test fun chineseLayoutMatchesSamsung() {
        val zh = repo.keyboard("zh")
        assertEquals("rime", zh.engine)
        assertEquals(4, zh.rows.size)
        assertEquals(10, zh.rows[0].size)
        val q = zh.rows[0][0]
        assertEquals("q", q.main!!.text)
        assertEquals("1", q.flicks[Dir.UP]!!.text)
        val z = zh.rows[2].first { it.main?.text == "z" }
        assertEquals("（", z.flicks[Dir.UP]!!.text)
        assertEquals("'", zh.rows[2][0].main!!.text)
        assertEquals(Fn.BACKSPACE, zh.rows[2].last().fn)
        val comma = zh.rows[3].first { it.main?.text == "，" }
        assertTrue(comma.long.any { it.text == "、" })
    }

    @Test fun russianLayout() {
        val ru = repo.keyboard("ru")
        assertEquals(11, ru.rows[0].size)
        assertEquals("]", ru.rows[0][10].flicks[Dir.UP]!!.text)
        assertEquals("₽", ru.rows[1].first { it.main?.text == "а" }.flicks[Dir.UP]!!.text)
        assertEquals("\"", ru.rows[2].first { it.main?.text == "с" }.flicks[Dir.UP]!!.text)
        assertEquals(",", ru.rows[2].first { it.main?.text == "т" }.flicks[Dir.UP]!!.text)
        assertTrue(ru.rows[0].first { it.main?.text == "е" }.long.any { it.text == "ё" })
        assertEquals(Fn.SHIFT, ru.rows[2][0].fn)
    }

    @Test fun otherLayoutsParse() {
        listOf("en", "phone", "ru", "num").forEach { assertTrue(repo.keyboard(it).rows.isNotEmpty()) }
        val phone = repo.keyboard("phone")
        assertEquals("1", phone.rows[0][0].main!!.text)
        assertEquals("0", phone.rows[3][2].main!!.text)
    }

    @Test fun mathLayout() {
        val m = repo.math()
        assertEquals(listOf("basic", "func", "calc", "rel", "lin", "greek", "phys", "units"), m.tabs.map { it.id })
        m.tabs.forEach { t -> assertEquals(4, t.rows.size); t.rows.forEach { r -> assertEquals(t.id, 4, r.size) } }
        assertEquals(4, m.pad.size); m.pad.forEach { assertEquals(4, it.size) }
        assertEquals(listOf("7", "8", "9", "÷"), m.pad[0].map { it.main!!.label })
        val frac = m.tabs[0].rows[1][0]
        assertEquals("(‸)/()", frac.main!!.text)
        assertEquals("\\frac{‸}{}", frac.main!!.tex)
        val integral = m.tabs[2].rows[1][0]
        assertEquals("\\int_{‸}^{} \\,dx", integral.flicks[Dir.UP]!!.tex)
        assertEquals("\\begin{pmatrix} ‸ & \\\\ & \\end{pmatrix}", m.tabs[4].rows[0][0].main!!.tex)
        // every label fits the academic key font: no tab has an empty key
        m.tabs.flatMap { it.rows.flatten() }.forEach { assertTrue(it.main!!.label.isNotBlank()) }
        assertEquals(6, com.kk.shurufa.keyboard.FamilyRows.academic().size)
    }

    @Test fun symbols() {
        val cats = repo.symbols()
        assertEquals("zh", cats[0].id)
        assertTrue(cats.none { it.id == "common" || it.id == "kao" })
        assertTrue(cats.first { it.id == "ru" }.items.any { it.text == "\u00A0" })
        assertTrue(cats.first { it.id == "en" }.items.any { it.text == "\\" })
    }

    @Test fun scientificUnitsAndPhysicsTemplates() {
        val tabs = repo.math().tabs.associateBy { it.id }
        val units = tabs.getValue("units").rows.flatten().flatMap { listOf(it.main!!) + it.flicks.values }
        val byLabel = units.associateBy { it.label }
        assertEquals(units.size, byLabel.size)
        assertTrue(byLabel.keys.containsAll(listOf("m", "kg", "s", "K", "A", "mol", "cd")))
        assertEquals("\\mathrm{eV}", byLabel.getValue("eV").tex)
        assertEquals("\\mu\\mathrm{m}", byLabel.getValue("μm").tex)
        assertEquals("m/s²", byLabel.getValue("m/s²").text)
        assertEquals("\\mathrm{m/s^{2}}", byLabel.getValue("m/s²").tex)
        val physics = tabs.getValue("phys").rows
        assertEquals("\\hbar\\omega ", physics[0][0].flicks.getValue(Dir.DOWN).tex)
        assertEquals("\\nabla\\cdot ", physics[2][3].flicks.getValue(Dir.DOWN).tex)
        assertEquals("\\%", tabs.getValue("basic").rows[1][3].main!!.tex)
    }

    @Test fun unitSpacingAndMultiDigitScripts() {
        for (value in listOf("0", "9.81", "2,5", "10⁻⁶", "(1 ± 0.1)")) {
            assertEquals("\u202F", MathInput.unitPrefix(value, tex = false))
        }
        assertEquals("\\,", MathInput.unitPrefix("2\\times 10^{-12}", tex = true))
        for (s in listOf("", "m/", "t=", "3 ", "3\u202F", "3\\,", "\\mathrm{m}", "x_{2}")) {
            assertEquals(s, "", MathInput.unitPrefix(s, tex = true))
        }
        assertTrue(MathInput.isScriptDigit("^{0}"))
        assertTrue(MathInput.isScriptDigit("_{1}"))
        assertTrue(!MathInput.isScriptDigit("^{‸}"))
        assertEquals("^{-}", MathInput.previousScript("10^{-}", "^{3}"))
        assertEquals("^{-1}", MathInput.previousScript("10^{-1}", "^{2}"))
        assertEquals("_{1}", MathInput.previousScript("x_{1}", "_{0}"))
        for (s in listOf("x_{2}", "a^{n}", "a^{2} ", "a^{2}\n", "\\^{2}", "x^{1+2}")) {
            assertNull(s, MathInput.previousScript(s, "^{3}"))
        }
    }

    @Test fun calculator() {
        assertEquals("42", Calc.format(Calc.eval("12×3.5")!!))
        assertEquals("7", Calc.format(Calc.eval("1+2×3")!!))
        assertEquals("1024", Calc.format(Calc.eval("2¹⁰")!!))
        assertEquals("0.001", Calc.format(Calc.eval("10⁻³")!!))
        assertEquals("3.5", Calc.format(Calc.eval("7÷2")!!))
        assertEquals("3", Calc.format(Calc.eval("√9")!!))
        assertEquals("120", Calc.format(Calc.eval("5!")!!))
        assertEquals("2.5", Calc.format(Calc.eval("2,5×1")!!))
        assertEquals("6.283185307", Calc.format(Calc.eval("2×π")!!))
        assertNull(Calc.eval("42"))
        assertNull(Calc.eval("x+1"))
    }
}
