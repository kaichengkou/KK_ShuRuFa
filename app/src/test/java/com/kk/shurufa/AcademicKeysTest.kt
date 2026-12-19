package com.kk.shurufa

import android.content.Context
import android.inputmethodservice.InputMethodService
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.text.SpannableStringBuilder
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.KkImeService
import com.kk.shurufa.ime.LetterKeys
import com.kk.shurufa.ime.NumbersFeature
import com.kk.shurufa.ime.Panel
import com.kk.shurufa.keyboard.Dir
import com.kk.shurufa.keyboard.Fn
import com.kk.shurufa.keyboard.Key
import com.kk.shurufa.keyboard.LayoutRepo
import com.kk.shurufa.keyboard.Output
import com.kk.shurufa.keyboard.Shift
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AcademicKeysTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = Prefs(context)

    @Test fun stressedRussianVowelsKeepTheOriginalHintAndBothCases() {
        val layout = LayoutRepo(context).keyboard("ru")
        val keys = LetterKeys(prefs)
        prefs.put(Prefs.STRESS_MODE, true)
        val rows = keys.rows("ru", layout)
        val a = rows.flatten().first { it.main?.text == "а" }
        val flick = a.flicks.getValue(Dir.UP)
        assertEquals("а\u0301", flick.text)
        assertTrue(keys.isStressFlick(a, flick))
        for (shift in Shift.entries) {
            val options = keys.longOptionRows(a, Panel.LETTERS, shift, "ru") { rows }.flatten()
            val texts = options.map { it.text }
            assertEquals(if (shift.on) "А\u0301" else "а\u0301", texts.first())
            assertTrue(texts.containsAll(listOf("₽", "А\u0301", "а\u0301")))
            assertEquals(texts.distinct(), texts)
            assertFalse(options.any { keys.isStressFlick(a, it) })
        }
        prefs.put(Prefs.STRESS_MODE, false)
        val regular = keys.rows("ru", layout).flatten().first { it.main?.text == "а" }
        assertEquals("₽", regular.flicks.getValue(Dir.UP).text)
    }

    private fun withField(run: (KkImeService, Editable) -> Unit) {
        prefs.put(Prefs.ANIMATIONS, false)
        prefs.put(Prefs.LANGUAGES, "en,ru,zh")
        val ime = Robolectric.buildService(KkImeService::class.java).create().get()
        try {
            val view = ime.onCreateInputView()
            val text = SpannableStringBuilder().also { Selection.setSelection(it, 0) }
            val field = object : BaseInputConnection(view, true) {
                override fun getEditable(): Editable = text
            }
            InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
                .apply { isAccessible = true }.set(ime, field)
            ime.onStartInputView(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, false)
            run(ime, text)
        } finally {
            ime.onDestroy()
        }
    }

    @Test fun oneShotShiftAppliesToTheStressedVowelOnly() {
        prefs.put(Prefs.AUTO_CAP, false)
        prefs.put(Prefs.STRESS_MODE, true)
        withField { ime, text ->
            ime.onOption(Key(fn = Fn.LANGUAGE), Output("", "§lang:ru"))
            assertEquals("ru", ime.language)
            val rows = LetterKeys(prefs).rows("ru", LayoutRepo(context).keyboard("ru"))
            val keys = rows.flatten().associateBy { it.main?.text }
            val a = keys.getValue("а")
            ime.onFunction(Key(fn = Fn.SHIFT))
            assertEquals(Shift.ONCE, ime.shiftState())
            val flick = a.flicks.getValue(Dir.UP)
            assertEquals("А\u0301", ime.flickLabel(a, flick))
            ime.onOutput(a, flick)
            assertEquals("А\u0301", text.toString())
            assertEquals(Shift.OFF, ime.shiftState())
            assertEquals("а\u0301", ime.flickLabel(a, flick))
            for (letter in "том") {
                val key = keys.getValue(letter.toString())
                ime.onOutput(key, key.main!!)
            }
            assertEquals("А\u0301том", text.toString())
        }
    }

    @Test fun unitsAndDigitFlicksReachTheFieldInTheChosenFormat() {
        withField { ime, text ->
            ime.onTool(Tool.MATH)
            val feature = KkImeService::class.java.getDeclaredField("numbers").apply { isAccessible = true }
                .get(ime) as NumbersFeature
            val math = requireNotNull(feature.math)
            feature.mathPanel.tabs.onTab!!.invoke("units")
            val units = math.tabs.first { it.id == "units" }.rows
            fun key(k: Key, dir: Dir? = null) =
                ime.onOutput(k, if (dir == null) k.main!! else k.flicks.getValue(dir))
            key(math.pad[0][2])
            key(math.pad[3][1])
            key(math.pad[0][1])
            key(math.pad[2][0])
            key(units[3][3], Dir.UP)
            assertEquals("9.81\u202Fm/s²", text.toString())
            ime.onMathFormat("tex")
            key(math.pad[3][3])
            key(math.pad[2][0])
            key(math.pad[3][0])
            key(math.pad[3][3], Dir.DOWN)
            key(math.pad[2][0], Dir.UP)
            key(math.pad[2][1], Dir.UP)
            key(units[2][3])
            assertEquals("9.81\u202Fm/s²+10^{-12}\\,\\mathrm{eV}", text.toString())
        }
    }
}
