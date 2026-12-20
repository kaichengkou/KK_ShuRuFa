package com.kk.shurufa

import com.kk.shurufa.ime.ClipHistory
import com.kk.shurufa.ime.ClipKind.CODE
import com.kk.shurufa.ime.ClipKind.FORMULA
import com.kk.shurufa.ime.ClipKind.LINK
import com.kk.shurufa.ime.ClipKind.MAIL
import com.kk.shurufa.ime.ClipKind.NUMBER
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the clipboard's filters recognize, and the part of a clip each one pastes. */
class ClipKindTest {
    private fun kind(s: String) = ClipHistory.classify(s)?.let { it.kind to it.value }

    @Test fun codes() {
        assertEquals(CODE to "482913", kind("【某某银行】您的验证码是482913，5分钟内有效，请勿泄露。"))
        assertEquals(CODE to "7731", kind("7731"))
        assertEquals(CODE to "553201", kind("Your verification code is 553201"))
        assertEquals(CODE to "854219", kind("Ваш код подтверждения: 854219."))
        assertEquals(CODE to "892741", kind("登录 2026 年版，验证码 892741。"))
        assertNull(kind("decode 2026"))
        assertNull(kind("PIN: 1234.56"))
        // a year in a sentence is not a code
        assertNull(kind("我们 2024 年见过一次"))
    }

    @Test fun links() {
        assertEquals(LINK to "https://github.com/kaichengkou/KK_ShuRuFa", kind("https://github.com/kaichengkou/KK_ShuRuFa"))
        assertEquals(LINK to "https://b23.tv/AbCd12", kind("【好看的视频】 https://b23.tv/AbCd12 复制打开"))
        assertEquals(LINK to "www.example.com/a", kind("看这里：www.example.com/a。"))
    }

    @Test fun groupedCodesArePastedWithoutFormatting() {
        assertEquals(CODE to "123456", kind("驗證碼 123-456"))
        assertEquals(CODE to "123456", kind("Ваш код: 123\u202f456"))
        assertEquals(CODE to "12345678", kind("OTP 1234 5678"))
        assertEquals(CODE to "123456", kind("123 456"))
        assertNull(kind("PIN: 1234.5678"))
        assertNull(kind("source code " + "x".repeat(90) + " 2024"))
    }

    @Test fun numbersAndMail() {
        assertEquals(NUMBER to "13812345678", kind("联系人张三 138-1234-5678"))
        assertEquals(NUMBER to "+86 10 6552 9988", kind("+86 10 6552 9988"))
        assertEquals(MAIL to "someone@example.com", kind("发到 someone@example.com 就行"))
    }

    @Test fun formulas() {
        assertEquals(FORMULA, kind("\\frac{a+b}{2} \\geq \\sqrt{ab}")?.first)
        assertEquals(FORMULA, kind("x^2 + 2x + 1 = 0")?.first)
        assertEquals(FORMULA, kind("∫ sin x dx = −cos x + C")?.first)
        assertNull(kind("今天下午三点开会"))
    }
}

/** 二十四节气 against published dates. */
class SolarTermsTest {
    @org.junit.Test fun knownDates() {
        fun d(y: Int, m: Int, day: Int) = java.time.LocalDate.of(y, m, day)
        assertEquals("立春", com.kk.shurufa.ime.SolarTerms.on(d(2025, 2, 3)))
        assertEquals("清明", com.kk.shurufa.ime.SolarTerms.on(d(2026, 4, 5)))
        assertEquals("小雪", com.kk.shurufa.ime.SolarTerms.on(d(2026, 11, 22)))
        assertEquals("冬至", com.kk.shurufa.ime.SolarTerms.on(d(2024, 12, 21)))
        assertEquals("小寒", com.kk.shurufa.ime.SolarTerms.on(d(2024, 1, 6)))
        assertNull(com.kk.shurufa.ime.SolarTerms.on(d(2026, 11, 21)))
    }
}
