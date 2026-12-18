package com.kk.shurufa.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo

/** A field nothing typed in is learned from or sent anywhere, and that is written in Latin letters. */
internal enum class Guarded {
    PASSWORD,
    /** A mail or web address, or an account name. */
    ADDRESS,
}

/** What a text field is, read from what the app says about it: its kind, and the marks its number pad offers. */
internal object Fields {
    /** 运算符列 of the standard number pad: five on screen, the rest by scrolling. */
    val NUM_OPS = listOf("+", "−", "×", "÷", "=", "%", "(", ")", "/", ",", "±")
    /** 电话 fields: what goes in a phone number (and the * and # of a dial pad). */
    val PHONE_OPS = listOf("+", "-", " ", "*", "#", "(", ")", ",", ";")
    val DATE_OPS = listOf("-", "/", ":", " ", ".")

    private val PASSWORDS = setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
    private val PASSWORD_WORDS = listOf("密码", "password", "passcode", "пароль", "口令")
    private val ONE_TIME_CODE = Regex(
        """验证码|驗證碼|校验码|动态码|短信码|(?<!\p{L})(?:otp|one[ -]time (?:code|pin)|verification code|security code|код (?:из смс|подтверждения)|одноразовый код)(?!\p{L})""",
        RegexOption.IGNORE_CASE,
    )
    private val ACCOUNT_WORDS = listOf("邮箱", "电子邮件", "email", "e-mail", "账号", "帐号", "用户名", "username", "user name", "login", "登录名",
        "почта", "логин", "网址", "url", "域名")
    /** Apps whose text fields are account names and the like (Google's sign-in). */
    private val ACCOUNT_APPS = setOf("com.google.android.gms", "com.google.android.gsf.login")
    private val ADDRESSES = setOf(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)

    /**
     * The app asks for ASCII letters only (`IME_FLAG_FORCE_ASCII`: a card number's name, a code,
     * some banks' and games' fields), as AOSP's keyboard and HeliBoard honour it.
     */
    fun asciiOnly(info: EditorInfo): Boolean = (info.imeOptions and EditorInfo.IME_FLAG_FORCE_ASCII) != 0

    /** Enter sends what was written (a chat's 发送), and the app has not asked enter to stay a new line. */
    fun sends(info: EditorInfo?): Boolean = info != null &&
        (info.imeOptions and EditorInfo.IME_MASK_ACTION) == EditorInfo.IME_ACTION_SEND &&
        (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0

    /**
     * [Guarded.PASSWORD], [Guarded.ADDRESS] or null (an ordinary field), by what the field
     * says it is, and, for fields that do not say (login pages often don't), by its hint
     * ("邮箱或手机号", "Email or phone", "Пароль") and by the app (Google's own account screens).
     */
    fun kind(info: EditorInfo): Guarded? {
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        // a PIN is a password too (HeliBoard's InputTypeUtils.isPasswordInputType counts it)
        if (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return Guarded.PASSWORD
        if ((cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_TEXT) &&
            (info.hintText?.let(ONE_TIME_CODE::containsMatchIn) == true ||
                info.label?.let(ONE_TIME_CODE::containsMatchIn) == true)) return Guarded.PASSWORD
        if (cls != InputType.TYPE_CLASS_TEXT) return null
        if (variation in PASSWORDS) return Guarded.PASSWORD
        if (variation in ADDRESSES) return Guarded.ADDRESS
        if (variation != InputType.TYPE_TEXT_VARIATION_NORMAL && variation != InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT) return null
        val words = listOfNotNull(info.hintText, info.label).joinToString(" ").lowercase()
        if (PASSWORD_WORDS.any { it in words }) return Guarded.PASSWORD
        if (ACCOUNT_WORDS.any { it in words }) return Guarded.ADDRESS
        if (info.packageName in ACCOUNT_APPS) return Guarded.ADDRESS
        return null
    }

    /**
     * The marks of the number pad's column for the field: a phone number's, a date's, a number's;
     * null in a text field (the arithmetic ones).
     */
    fun numberOps(info: EditorInfo): List<String>? {
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        return when (info.inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_PHONE -> PHONE_OPS
            InputType.TYPE_CLASS_DATETIME -> DATE_OPS
            InputType.TYPE_CLASS_NUMBER -> buildList {
                if (info.inputType and InputType.TYPE_NUMBER_FLAG_SIGNED != 0) add("-")
                if (info.inputType and InputType.TYPE_NUMBER_FLAG_DECIMAL != 0) { add("."); add(",") }
                if (variation != InputType.TYPE_NUMBER_VARIATION_PASSWORD) addAll(listOf("-", "/", ":", " ").filter { it !in this })
            }.ifEmpty { listOf(" ") }
            else -> null
        }
    }
}
