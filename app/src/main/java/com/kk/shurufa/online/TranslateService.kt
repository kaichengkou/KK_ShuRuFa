package com.kk.shurufa.online

import android.os.Handler
import android.os.Looper
import com.kk.shurufa.Prefs

/**
 * 翻译 with the engine the user picked: ML Kit on the phone ("mlkit"), or one of the language
 * model services (by provider id). Callbacks arrive on the main thread.
 */
class TranslateService(private val prefs: Prefs) {
    private val main = Handler(Looper.getMainLooper())
    private var mlkitMade = false
    private val mlkit by lazy { mlkitMade = true; Translator() }
    @Volatile private var generation = 0
    /** The on-device models (about 30 MB a language pair) are let go a minute after the last use. */
    private val release = Runnable { if (mlkitMade) mlkit.close() }

    companion object {
        private const val RELEASE_AFTER_MS = 60_000L

        /** Languages offered in the pickers; "auto" only as a source. */
        val LANGS = listOf(
            "zh" to "中文", "en" to "English", "ru" to "Русский", "ja" to "日本語", "ko" to "한국어",
            "fr" to "Français", "de" to "Deutsch", "es" to "Español",
        )
        private val ENGLISH_NAMES = mapOf("zh" to "Simplified Chinese", "en" to "English", "ru" to "Russian", "ja" to "Japanese",
            "ko" to "Korean", "fr" to "French", "de" to "German", "es" to "Spanish")
        fun name(id: String) = if (id == "auto") "自动" else LANGS.firstOrNull { it.first == id }?.second ?: id

        /** The language of [text], by its script (Latin text counts as English). */
        fun guess(text: String): String = when {
            text.any { it in '぀'..'ヿ' } -> "ja"
            text.any { it in '가'..'힯' } -> "ko"
            text.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN } -> "zh"
            text.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.CYRILLIC } -> "ru"
            else -> "en"
        }
    }

    /** "mlkit", or an AI target ("id|model"). By default AI is preferred when one is set up. */
    val engine: String get() {
        val e = prefs.translateEngine
        if (e == "mlkit") return "mlkit"
        return Llm.resolve(prefs, if (e == "auto") null else e) ?: "mlkit"
    }
    fun engineName(e: String = engine) = if (e == "mlkit") "离线" else Llm.provider(Llm.targetId(e)).title

    /** Starts a translation; an older one still running is ignored when it finishes. [not]: an earlier translation, when another one is wanted. */
    fun translate(text: String, from: String, to: String, onPartial: (String) -> Unit = {}, not: String? = null, done: (Result<String>) -> Unit) {
        val gen = ++generation
        val src = if (from == "auto") guess(text) else from
        if (src == to || text.isBlank()) { done(Result.success(text)); return }
        val e = engine
        if (e == "mlkit") {
            main.removeCallbacks(release)
            mlkit.translate(text, src, to, prefs.translateWifiOnly) { r ->
                main.removeCallbacks(release); main.postDelayed(release, RELEASE_AFTER_MS)
                if (gen == generation) done(r)
            }
            return
        }
        Thread {
            val r = runCatching {
                Llm.completeTarget(prefs, e, AiWriter.translateSystem(ENGLISH_NAMES[src] ?: src, ENGLISH_NAMES[to] ?: to, not),
                    text, onText = { t -> if (gen == generation) main.post { if (gen == generation) onPartial(t) } }, cancelled = { gen != generation })
            }
            main.post { if (gen == generation) done(r) }
        }.apply { isDaemon = true }.start()
    }

    fun cancel() { generation++ }

    /** The system is short of memory: free the on-device models now. */
    fun trimMemory() { main.removeCallbacks(release); release.run() }
}
