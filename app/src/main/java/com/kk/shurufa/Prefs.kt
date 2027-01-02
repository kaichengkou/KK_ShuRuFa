package com.kk.shurufa

import android.content.Context
import android.content.SharedPreferences

/** A setting with a few named values: [id] is what the settings file holds. */
interface Named {
    val id: String
}

/** 明暗: as the system is, or always light, or always dark. */
enum class Brightness(override val id: String) : Named {
    SYSTEM("system"), LIGHT("light"), DARK("dark");

    fun isDark(systemDark: Boolean) = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }

    /** The quick panel's tile steps through them in this order. */
    fun next() = entries[(ordinal + 1) % entries.size]
}

/** The two permissions remain independent, including when both are enabled. */
enum class AiAssist(override val id: String) : Named { OFF("off"), CLOUD("cloud"), CANDIDATE("candidate"), BOTH("both");
    val candidate get() = this == CANDIDATE || this == BOTH
    val cloud get() = this == CLOUD || this == BOTH
    companion object {
        fun of(candidate: Boolean, cloud: Boolean) = when {
            candidate && cloud -> BOTH
            candidate -> CANDIDATE
            cloud -> CLOUD
            else -> OFF
        }
    }
}

/** Where AI suggestions show: a small card at the keyboard's top right, or among the candidates. */
enum class AiPlace(override val id: String) : Named { FLOAT("float"), BAR("bar") }

/** 思考深度: how long the AI models may think before they answer. */
enum class Thinking(override val id: String, val title: String) : Named {
    OFF("off", "不思考"), LOW("low", "浅"), MEDIUM("medium", "中"), HIGH("high", "深"),
}

/**
 * What the toolbar can hold, in the order the toolbar editor offers them. [QUICK] (快捷面板) is
 * always last on the bar and is not placed by hand. Each has one name wherever it is shown (the
 * bar, the 快捷面板, the editor, a screen reader): [title]; [glyph] is drawn instead of an icon.
 */
enum class Tool(override val id: String, private val label: String, val glyph: String? = null) : Named {
    AI("ai", "小K"), EMOJI("emoji", "表情"), MIC("mic", "语音"), TRANSLATE("translate", "翻译"),
    CURSOR("cursor", "文字编辑"), CLIPBOARD("clipboard", "剪贴板"), SYMBOLS("symbols", "符号", "§"),
    MATH("math", "学术键盘", "π"), UNDO("undo", "撤销"), SETTINGS("settings", "设置"),
    QUICK("quick", "快捷面板");

    /** Its name: 小K's door goes by the name the user gave 小K. */
    fun title(prefs: Prefs) = if (this == AI) prefs.kayName else label

    companion object {
        /** The tools the user places on the bar. */
        val placeable = entries - QUICK
        val defaults = listOf(AI, EMOJI, MIC, TRANSLATE, CURSOR, CLIPBOARD)
        private val byId = entries.associateBy { it.id }

        fun of(id: String): Tool? = byId[id]
    }
}

/** What sliding along the space key does. */
enum class SpaceSwipe(override val id: String) : Named { LANGUAGE("language"), CURSOR("cursor"), NONE("none") }

/**
 * Every user setting in one place. The settings screen and the input method both read from
 * here. What the keyboard merely remembers while it is used (recent emoji and symbols, the
 * language of each app, hints already seen) lives apart in [state], so remembering something
 * never looks like a change of settings.
 */
class Prefs(context: Context) {
    private val app = context.applicationContext
    val sp: SharedPreferences = context.applicationContext.getSharedPreferences("kk_prefs", Context.MODE_PRIVATE)
    /** The keyboard's own memory: never shown as settings, never rebuilds anything. */
    val state: SharedPreferences = context.applicationContext.getSharedPreferences("kk_state", Context.MODE_PRIVATE)

    // once a process: every Prefs is made over the same two files
    init { if (!started) synchronized(Prefs::class.java) { if (!started) { migrateState(); Backup.applyPreset(context.applicationContext, sp, state); started = true } } }

    private fun b(key: String, def: Boolean) = sp.getBoolean(key, def)
    private fun i(key: String, def: Int) = sp.getInt(key, def)
    private fun f(key: String, def: Float) = sp.getFloat(key, def)
    private fun s(key: String, def: String) = sp.getString(key, def) ?: def
    /** A text setting by its name, for settings whose names are made (each AI service's own). */
    fun string(key: String, def: String = "") = s(key, def)
    /** A [Named] setting; a value this version does not know reads as [def]. */
    private inline fun <reified E> named(key: String, def: E): E where E : Enum<E>, E : Named =
        sp.getString(key, null)?.let { v -> enumValues<E>().firstOrNull { it.id == v } } ?: def

    // Appearance
    val theme get() = named(THEME, Brightness.SYSTEM)
    /** 风格: modern (cool grey, sans) or paper (纸墨: rice paper and ink, 宋体 candidates). */
    val style get() = s(STYLE, "modern")
    val keyHeightDp get() = i(KEY_HEIGHT, 48)
    /** Between keys of a row. */
    val keyGapDp get() = f(KEY_GAP, 5f)
    /** Between rows: wider than between keys, so each row reads as one band. */
    val rowGapDp get() = f(ROW_GAP, 8f)
    val keyRadiusDp get() = f(KEY_RADIUS, 8f)
    val labelScale get() = f(LABEL_SCALE, 1f)
    val hintScale get() = f(HINT_SCALE, 1f)
    val showHints get() = hintMode != "none"
    /** 角标: all (every key's slide characters), digits (the top row's numbers only), none. */
    val defaultHints get() = when {
        sp.contains(SHOW_HINTS) -> if (b(SHOW_HINTS, true)) "all" else "none"
        style == "paper" && !showAllHints -> "digits"
        else -> "all"
    }
    val hintMode get() = s(HINT_MODE, defaultHints)
    /** 字体, for everything on the keyboard: sans 黑体, serif 宋体, custom a font file the user chose, or the id of a downloaded one. */
    val font get() = s(CAND_FONT, if (style == "paper") "serif" else "sans")
    val showAllHints get() = b(SHOW_ALL_HINTS, false)
    val keyBorders get() = b(KEY_BORDERS, true)
    val numberRow get() = b(NUMBER_ROW, false)
    val candidateScale get() = f(CAND_SCALE, 1f)
    val bottomPaddingDp get() = i(BOTTOM_PADDING, 4)
    /** 色温: −50 (cooler, toward neutral grey) … 0 … +50 (warmer), for the keyboard's own colors. */
    val themeWarmth get() = sp.getInt(THEME_WARMTH, 0)
    /** 底色深浅: −50 (lighter) … +50 (deeper), the keyboard's background against its keys. */
    val themeShade get() = sp.getInt(THEME_SHADE, 0)
    /** The hue (0–359) of the 自定义 accent. */
    val accentHue get() = sp.getInt(ACCENT_HUE, 200)
    val accent get() = s(ACCENT, if (style == "paper") "cinnabar" else "teal")                  // teal | indigo | coral | green | violet | graphite | system
    val cursorLabels get() = s(CURSOR_LABELS, DEFAULT_CURSOR_LABELS)    // icon | both | text

    // Motion
    val animations get() = b(ANIMATIONS, true)
    val animSpeed get() = f(ANIM_SPEED, 1f)               // duration multiplier, lower is faster
    val keyPreview get() = b(KEY_PREVIEW, true)

    // Feedback
    val vibrate get() = b(VIBRATE, true)
    val sound get() = b(SOUND, false)
    val soundVolume get() = f(SOUND_VOLUME, 0.3f)

    // Gestures
    val flickDp get() = f(FLICK_DP, 22f)
    val longPressMs get() = i(LONG_PRESS_MS, 300)
    val spaceSwipe get() = named(SPACE_SWIPE, SpaceSwipe.LANGUAGE)
    /** A long press on space drags the caret (stored as cursor | none). */
    val spaceHoldMovesCaret get() = s(SPACE_LONG_PRESS, "cursor") == "cursor"
    val cursorStepDp get() = f(CURSOR_STEP_DP, 11f)
    val backspaceSwipe get() = b(BACKSPACE_SWIPE, true)   // up = clear, down = undo
    val backspaceRepeatMs get() = i(BACKSPACE_REPEAT, 55)
    val lpCase get() = b(LP_CASE, true)
    val lpHints get() = b(LP_HINTS, true)
    val lpDigits get() = b(LP_DIGITS, true)
    val topRowScripts get() = b(TOP_ROW_SCRIPTS, false)
    /** 误触: a key dragged far away does nothing. */
    val dragCancel get() = b(DRAG_CANCEL, true)
    /** 误触: a tap held longer than this does nothing (0 = off). */
    val holdCancelMs get() = i(HOLD_CANCEL_MS, 1000)

    // Languages
    val languages: List<String> get() = s(LANGUAGES, "zh,ru,en").split(",").filter { it.isNotBlank() }
    val autoCap get() = b(AUTO_CAP, true)
    val doubleSpacePeriod get() = b(DOUBLE_SPACE, true)
    /** 双击句号: 。。 becomes ……, .. becomes … */
    val doublePeriodEllipsis get() = b(DOUBLE_PERIOD, true)
    val perAppLanguage get() = b(PER_APP_LANG, true)
    val stressMode get() = b(STRESS_MODE, false)

    // Chinese
    val zhTraditional get() = b(ZH_TRAD, false)
    val zhEmoji get() = b(ZH_EMOJI, true)
    val zhPreeditInline get() = b(ZH_PREEDIT_INLINE, false)
    val zhPredict get() = b(ZH_PREDICT, true)
    /** 联想记忆: the associations learn what this person writes after what. */
    val zhPredictLearn get() = b(ZH_PREDICT_LEARN, true)
    val zhSentence get() = b(ZH_SENTENCE, true)
    val zhEnhanced get() = b(ZH_ENHANCED, false)
    val zhSentenceFirst get() = b(ZH_SENTENCE_FIRST, false)
    val zhMixed get() = b(ZH_MIXED, true)
    /** 临时模式: nothing typed is learned or recorded, and the keyboard wears other colors. Kept in the state, not the settings. */
    val incognito get() = state.getBoolean(INCOGNITO, false)
    /** 俄语联想: completions and next words for languages written in words. */
    val wordPredict get() = b(WORD_PREDICT, true)
    val layoutRescue get() = b(LAYOUT_RESCUE, true)
    /** …and whether it learns from what is typed. */
    val wordLearn get() = b(WORD_LEARN, true)
    /** 自动纠错 for Russian and English: an obvious slip is corrected when the word is finished. */
    val wordAutocorrect get() = b(WORD_AUTOCORRECT, true)
    val zhCorrection get() = b(ZH_CORRECTION, true)
    /** 逐字选 and 声调筛选: the rows over the opened candidates. */
    val toneFilter get() = b(TONE_FILTER, true)
    /** 盘古之白: a space between Chinese and Latin letters or digits. */
    val pangu get() = b(PANGU, false)
    val aiAssist: AiAssist get() = if (sp.contains(AI_ASSIST)) named(AI_ASSIST, AiAssist.OFF)
        else AiAssist.of(b(AI_CANDIDATE, false), b(CLOUD_PREDICT, false))
    val aiCandidate get() = aiAssist.candidate
    val aiPlace get() = named(AI_PLACE, AiPlace.FLOAT)
    /** 小K: its name, the line of the day (written by the AI or not), talks a day. */
    val kayName get() = s(KAY_NAME, "小K").ifBlank { "小K" }
    val kayQuiet get() = b(KAY_QUIET, false)
    val kayGreet get() = b(KAY_GREET, true)
    val kayAiGreet get() = b(KAY_AI_GREET, true)
    val kayChatCap get() = sp.getInt(KAY_CHAT_CAP, 30)
    /** Whether 小K sits on the space key too. */
    val kayOnSpace get() = b(KAY_SPACE, true)
    /** IP 属地 in the 小K panel's header. */
    val kayShowIp get() = b(KAY_SHOW_IP, false)
    /** 改写: the way last used. */
    val kayRewrite get() = s(KAY_REWRITE, "polish")
    /** 思考深度: "off" (the default: as little as each model allows), "low", "medium", "high". */
    val aiThinking get() = named(AI_THINKING, Thinking.OFF)
    /** 小鲨鱼's own words for the AI, when the person wrote them (blank: the built-in ones). */
    val kayPromptChat get() = s(KAY_PROMPT_CHAT, "")
    val kayPromptGreet get() = s(KAY_PROMPT_GREET, "")
    val kayPromptChatter get() = s(KAY_PROMPT_CHATTER, "")
    /** The rewrites as edited in the settings, or null for the built-in ones. */
    val kayBaseActions: String? get() = if (sp.contains(KAY_BASE_ACTIONS)) sp.getString(KAY_BASE_ACTIONS, "") else null
    /** 改写: the person's own ways of rewriting, one instruction a line. */
    val kayCustomActions get() = s(KAY_CUSTOM_ACTIONS, "").lines().map { it.trim() }.filter { it.isNotEmpty() }
    /** 小K's button on the toolbar: "kay" (小K itself, in pixels), "shark", "shark_fin" or "ai" (the spark of before). */
    val kayIcon get() = s(KAY_ICON, "kay").takeIf { it in setOf("kay", "shark", "shark_fin", "ai") } ?: "kay"
    /** The shark's pace: how often it acts, the share of long acts, its speed, how often it speaks and for how long, the size of its words. */
    fun kayTune() = com.kk.shurufa.keyboard.SharkLife.Tune(
        sp.getInt(KAY_ACT_EVERY, 8), sp.getInt(KAY_LONG_SHARE, 35), sp.getInt(KAY_SPEED, 70),
        sp.getInt(KAY_SAY_EVERY, 40), sp.getInt(KAY_SAY_SEC, 12))
    val kaySaySize get() = sp.getInt(KAY_SAY_SIZE, 100) / 100f
    /** How 小K talks on its page when the speaker is on: "babble" (咿呀, a syllable a character) or "read" (朗读). */
    val kaySound get() = s(KAY_SOUND, "babble").takeIf { it in setOf("babble", "read") } ?: "babble"
    /** 咿呀's voice as it is set up, in some manner: whose it is, semitones off its own pitch, percent of its own pace. */
    fun kayVoice(manner: com.kk.shurufa.keyboard.Manner = com.kk.shurufa.keyboard.Manner.PLAIN): com.kk.shurufa.ime.Babble.Voice {
        val of = s(KAY_TIMBRE, "milk")
        return com.kk.shurufa.ime.Babble.Voice(com.kk.shurufa.ime.Babble.Timbre.entries.firstOrNull { it.name.lowercase() == of } ?: com.kk.shurufa.ime.Babble.Timbre.MILK,
            sp.getInt(KAY_TUNE, 0), sp.getInt(KAY_PACE, 100), manner)
    }
    /** 云联想: characters before the caret sent, the pause before asking (ms), how many continuations. */
    val cloudContext get() = sp.getInt(CLOUD_CONTEXT, 80)
    val cloudPauseMs get() = sp.getInt(CLOUD_PAUSE, 300)
    /** 云联想 and AI 候选 only on networks that are not metered (Wi-Fi), where a request costs little. */
    val aiUnmeteredOnly get() = b(AI_UNMETERED, false)
    /** Whether the quick AI features (云联想, AI 候选) may ask now. */
    fun quickAiNetworkOk(): Boolean = !aiUnmeteredOnly || !metered()

    /** Whether the network now is metered (mobile data), looked up at most every few seconds. */
    fun metered(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (meteredAt == 0L || now - meteredAt > NET_CHECK_MS) {
            meteredAt = now
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            meteredNow = cm != null && runCatching { cm.isActiveNetworkMetered }.getOrDefault(false)
        }
        return meteredNow
    }

    /** Whether the phone is in 省电模式, looked up at most every few seconds. */
    fun powerSave(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (saverAt == 0L || now - saverAt > NET_CHECK_MS) {
            saverAt = now
            saverNow = (app.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isPowerSaveMode == true
        }
        return saverNow
    }

    /**
     * 云联想's pause before asking: in 省电模式 longer (at least 1.5 s), so that typing with short
     * pauses does not keep the radio awake with a request after every word; on mobile data a
     * little longer (requests there are not sent ahead, see CloudPredict).
     */
    val cloudPauseNowMs: Long get() {
        val base = cloudPauseMs.toLong()
        return when {
            powerSave() -> maxOf(base * 5 / 2, 1500L)
            metered() -> maxOf(base * 3 / 2, 450L)
            else -> base
        }
    }
    val cloudCount get() = sp.getInt(CLOUD_COUNT, 3)
    /** AI 候选: syllables before it asks, the pause (ms), characters of context sent. */
    val aiCandSyllables get() = sp.getInt(AI_CAND_SYLLABLES, 3)
    val aiCandPauseMs get() = sp.getInt(AI_CAND_PAUSE, 450)
    val aiCandContext get() = sp.getInt(AI_CAND_CONTEXT, 20)
    /** 云联想: the AI service suggests how the text goes on (sends the last 80 characters). */
    val cloudPredict get() = aiAssist.cloud
    /** The service and model for 云联想 and AI 候选 ("id|model"); empty: the one for 改写. */
    val quickTarget get() = s(QUICK_TARGET, "")
    val pinyinMode get() = b(PINYIN_MODE, false)
    val backspaceReselect get() = b(BACKSPACE_RESELECT, true)
    val typoMark get() = b(TYPO_MARK, true)
    val rareAnnotate get() = b(RARE_ANNOTATE, true)
    val packPoetry get() = b(PACK_POETRY, true)
    /** 语法模型: used when downloaded, unless turned off. */
    val grammar get() = b(GRAMMAR, true)
    /** 落点自适应: learn where taps land on each letter key. */
    val touchAdapt get() = b(TOUCH_ADAPT, true)
    val dictFeeds get() = s(DICT_FEEDS, "")
    /** 打字数据: count what is written, on this phone only. */
    val typingStats get() = b(TYPING_STATS, true)

    // Clipboard
    val clipKeep get() = i(CLIP_KEEP, 40)
    val clipPlain get() = b(CLIP_PLAIN, false)
    val clipSuggest get() = b(CLIP_SUGGEST, true)
    val clipPrivateCodes get() = b(CLIP_PRIVATE_CODES, true)
    val clipMaxChars get() = i(CLIP_MAX_CHARS, 80)
    val clipFriction get() = f(CLIP_FRICTION, 0.8f)
    val clipColumns get() = i(CLIP_COLUMNS, 2)

    // Symbols and numbers
    val autoPair get() = b(AUTO_PAIR, true)
    val symbolAutoReturn get() = b(SYMBOL_RETURN, true)
    val smartPunct get() = b(SMART_PUNCT, true)
    val symbolMemorySec get() = i(SYMBOL_MEMORY, 7)
    val numMode get() = s(NUM_MODE, "simple")            // simple | sci
    val mathFormat get() = s(MATH_FORMAT, "uni")          // uni | tex
    val mathCalc get() = b(MATH_CALC, true)
    val numberFieldMath get() = b(NUMBER_FIELD_MATH, true)
    val emojiAutoUpdate get() = b(EMOJI_AUTO_UPDATE, true)

    // Voice
    val voiceEngine get() = s(VOICE_ENGINE, com.kk.shurufa.voice.VoiceEngine.AUTO)
    val voiceSource get() = s(VOICE_SOURCE, "hf")
    val voicePunct get() = s(VOICE_PUNCT, "full")
    val voicePangu get() = b(VOICE_PANGU, false)
    val voiceFillers get() = b(VOICE_FILLERS, true)
    val voicePauseMs get() = i(VOICE_PAUSE_MS, 700)
    val voiceCommitPauseMs get() = i(VOICE_COMMIT_PAUSE, 2000)
    val voiceAutoStopSec get() = i(VOICE_AUTO_STOP, 3)
    val voiceReturn get() = b(VOICE_RETURN, false)

    // Online
    /** The Claude key from before several services could be set up; read as Claude's key. */
    val aiKey get() = s(AI_KEY, "")
    val aiProvider get() = s(AI_PROVIDER, "claude")
    val translateTarget get() = s(TRANSLATE_TARGET, "en")
    val translateWifiOnly get() = b(TRANSLATE_WIFI, false)
    /** "auto", "mlkit" or an AI target ("id|model", see online.Llm). */
    val translateEngine get() = s(TRANSLATE_ENGINE, "auto")
    /** AI 翻译: the pause in typing before the text is sent (ms); the end of a sentence sends it at once. */
    val translatePauseMs get() = sp.getInt(TRANSLATE_PAUSE, 1200)
    /** 工具栏: the buttons in order (快捷面板 is always added last); ids no longer known are left out. */
    val toolbar: List<Tool> get() = sp.getString(TOOLBAR_ITEMS, null)
        ?.split(',')?.mapNotNull { Tool.of(it) }?.filter { it in Tool.placeable }?.distinct()?.take(6)
        ?: Tool.defaults

    fun put(key: String, v: Any) {
        val e = sp.edit()
        when (v) {
            is Boolean -> e.putBoolean(key, v)
            is Int -> e.putInt(key, v)
            is Float -> e.putFloat(key, v)
            is String -> e.putString(key, v)
            is Named -> e.putString(key, v.id)
            else -> throw IllegalArgumentException("$key: a setting cannot hold ${v::class.simpleName}")
        }
        e.apply()
    }

    fun appLanguage(pkg: String): String? = state.getString("app_lang_$pkg", null)
    fun setAppLanguage(pkg: String, lang: String) = state.edit().putString("app_lang_$pkg", lang).apply()

    /** Older versions kept the keyboard's memory among the settings: move it over once. */
    private fun migrateState() {
        if (state.getBoolean(MIGRATED, false)) return
        val e = state.edit()
        val s = sp.edit()
        for ((k, v) in sp.all) {
            if (k in STATE_KEYS || STATE_PREFIXES.any { k.startsWith(it) }) {
                when (v) {
                    is String -> e.putString(k, v)
                    is Long -> e.putLong(k, v)
                    is Int -> e.putInt(k, v)
                    is Boolean -> e.putBoolean(k, v)
                    is Float -> e.putFloat(k, v)
                }
                s.remove(k)
            }
        }
        // settings that no longer do anything
        for (k in RETIRED) s.remove(k)
        e.putBoolean(MIGRATED, true).apply()
        s.apply()
    }

    companion object {
        /** How long a look at the network or the power state is good for. */
        private const val NET_CHECK_MS = 5000L
        @Volatile private var meteredAt = 0L
        @Volatile private var meteredNow = false
        @Volatile private var saverAt = 0L
        @Volatile private var saverNow = false

        @Volatile private var started = false

        /** Settings that change how the keyboard is built (size, colors, layouts); the rest apply live. */
        fun rebuildsKeyboard(key: String) = key in LOOK || key.startsWith("key_ovr_")

        private val LOOK by lazy {
            setOf(THEME, STYLE, ACCENT, KAY_SPACE, KAY_SAY_SIZE, KAY_ICON, THEME_WARMTH, THEME_SHADE, ACCENT_HUE, FONT_STAMP, KEY_HEIGHT, KEY_GAP, ROW_GAP, KEY_RADIUS, LABEL_SCALE, HINT_SCALE, SHOW_HINTS, SHOW_ALL_HINTS, HINT_MODE, CAND_FONT,
                KEY_BORDERS, NUMBER_ROW, CAND_SCALE, BOTTOM_PADDING, CURSOR_LABELS, LANGUAGES, TOP_ROW_SCRIPTS, LAYOUT_RELOAD)
        }

        private const val MIGRATED = "migrated_v1"
        private val STATE_KEYS = setOf("emoji_recent", "kao_recent", "sym_recent", "emoji_tone")
        private val STATE_PREFIXES = listOf("seen_", "app_lang_")
        private val RETIRED = listOf("accent_enter", "toolbar", "zh_en_mix", "incognito", "learn_private", "voice_join_comma",
            "voice_max_sec", "ai_model", "vibrate_strength", "vibrate_ms")

        const val THEME = "theme"
        const val KEY_HEIGHT = "key_height"
        const val KEY_GAP = "key_gap"
        const val ROW_GAP = "row_gap"
        const val STYLE = "style"
        const val HINT_MODE = "hint_mode"
        const val CAND_FONT = "cand_font"
        const val KEY_RADIUS = "key_radius"
        const val LABEL_SCALE = "label_scale"
        const val HINT_SCALE = "hint_scale"
        const val SHOW_HINTS = "show_hints"
        const val SHOW_ALL_HINTS = "show_all_hints"
        const val KEY_BORDERS = "key_borders"
        const val NUMBER_ROW = "number_row"
        const val CAND_SCALE = "cand_scale"
        const val BOTTOM_PADDING = "bottom_padding"
        const val ACCENT = "accent"
        const val THEME_WARMTH = "theme_warmth"
        const val THEME_SHADE = "theme_shade"
        const val ACCENT_HUE = "accent_hue"
        /** Changes when a new font file is chosen, so the keyboard is built again with it. */
        const val FONT_STAMP = "font_stamp"
        /** Changes when a word is taken off the 不再出现 list in the settings. */
        const val MUTED_STAMP = "muted_stamp"
        const val CURSOR_LABELS = "cursor_labels"
        const val DEFAULT_CURSOR_LABELS = "both"
        /** Written by 布局文件 → 重新加载: the layouts are read again. */
        const val LAYOUT_RELOAD = "layout_reload"
        const val ANIMATIONS = "animations"
        const val ANIM_SPEED = "anim_speed"
        const val KEY_PREVIEW = "key_preview"
        const val VIBRATE = "vibrate"
        const val SOUND = "sound"
        const val SOUND_VOLUME = "sound_volume"
        const val FLICK_DP = "flick_dp"
        const val LONG_PRESS_MS = "long_press_ms"
        const val SPACE_SWIPE = "space_swipe"
        const val SPACE_LONG_PRESS = "space_long_press"
        const val CURSOR_STEP_DP = "cursor_step_dp"
        const val BACKSPACE_SWIPE = "backspace_swipe"
        const val BACKSPACE_REPEAT = "backspace_repeat"
        const val LP_CASE = "lp_case"
        const val LP_HINTS = "lp_hints"
        const val LP_DIGITS = "lp_digits"
        const val TOP_ROW_SCRIPTS = "top_row_scripts"
        const val DRAG_CANCEL = "drag_cancel"
        const val HOLD_CANCEL_MS = "hold_cancel_ms"
        const val LANGUAGES = "languages"
        const val AUTO_CAP = "auto_cap"
        const val DOUBLE_SPACE = "double_space"
        const val DOUBLE_PERIOD = "double_period"
        const val PER_APP_LANG = "per_app_lang"
        const val STRESS_MODE = "stress_mode"
        const val ZH_TRAD = "zh_trad"
        const val ZH_EMOJI = "zh_emoji"
        const val ZH_PREEDIT_INLINE = "zh_preedit_inline"
        const val ZH_PREDICT = "zh_predict"
        const val ZH_PREDICT_LEARN = "zh_predict_learn"
        const val ZH_SENTENCE = "zh_sentence"
        const val ZH_ENHANCED = "zh_enhanced"
        const val ZH_SENTENCE_FIRST = "zh_sentence_first"
        const val ZH_MIXED = "zh_mixed"
        const val INCOGNITO = "incognito"
        const val WORD_PREDICT = "word_predict"
        const val LAYOUT_RESCUE = "layout_rescue"
        const val WORD_LEARN = "word_learn"
        const val WORD_AUTOCORRECT = "word_autocorrect"
        const val ZH_CORRECTION = "zh_correction"
        const val TONE_FILTER = "tone_filter"
        const val PANGU = "pangu"
        const val AI_CANDIDATE = "ai_candidate"
        const val AI_PLACE = "ai_place"
        const val AI_ASSIST = "ai_assist"
        const val KAY_NAME = "kay_name"
        const val KAY_GREET = "kay_greet"
        const val KAY_QUIET = "kay_quiet"
        const val KAY_AI_GREET = "kay_ai_greet"
        const val KAY_CHAT_CAP = "kay_chat_cap"
        const val KAY_SPACE = "kay_space"
        const val KAY_ICON = "kay_icon"
        const val KAY_SOUND = "kay_sound"
        const val KAY_TIMBRE = "kay_timbre"
        const val KAY_TUNE = "kay_tune"
        const val KAY_PACE = "kay_pace"
        const val AI_THINKING = "ai_thinking"
        const val KAY_PROMPT_CHAT = "kay_prompt_chat"
        const val KAY_PROMPT_GREET = "kay_prompt_greet"
        const val KAY_PROMPT_CHATTER = "kay_prompt_chatter"
        const val KAY_CUSTOM_ACTIONS = "kay_custom_actions"
        const val KAY_BASE_ACTIONS = "kay_base_actions"
        const val KAY_REWRITE = "kay_rewrite"
        const val KAY_INSTRUCTIONS = "kay_instructions"
        const val KAY_CHATTER = "kay_chatter"
        const val KAY_CHATTER_FOR = "kay_chatter_for"
        const val KAY_CHATTER_ASKED = "kay_chatter_asked"
        const val KAY_LINE_LOG = "kay_line_log"
        const val KAY_SHOW_IP = "kay_show_ip"
        const val KAY_ACT_EVERY = "kay_act_every"
        const val KAY_LONG_SHARE = "kay_long_share"
        const val KAY_SPEED = "kay_speed"
        const val KAY_SAY_EVERY = "kay_say_every"
        const val KAY_SAY_SEC = "kay_say_sec"
        const val KAY_SAY_SIZE = "kay_say_size"
        // 小K's state (kept with the state, not the settings)
        const val KAY_BORN = "kay_born"
        const val KAY_GREETED = "kay_greeted"
        const val KAY_LINE_FOR = "kay_line_for"
        const val KAY_LINE = "kay_line"
        const val KAY_ASKED = "kay_asked"
        const val KAY_TALKS = "kay_talks"
        const val CLOUD_CONTEXT = "cloud_context"
        const val CLOUD_PAUSE = "cloud_pause"
        const val CLOUD_COUNT = "cloud_count"
        const val AI_UNMETERED = "ai_unmetered"
        const val AI_CAND_SYLLABLES = "ai_cand_syllables"
        const val AI_CAND_PAUSE = "ai_cand_pause"
        const val AI_CAND_CONTEXT = "ai_cand_context"
        const val CLOUD_PREDICT = "cloud_predict"
        const val QUICK_TARGET = "quick_target"
        const val PINYIN_MODE = "pinyin_mode"
        const val BACKSPACE_RESELECT = "backspace_reselect"
        const val TYPO_MARK = "typo_mark"
        const val RARE_ANNOTATE = "rare_annotate"
        const val PACK_POETRY = "pack_poetry"
        const val GRAMMAR = "zh_grammar"
        const val TOUCH_ADAPT = "touch_adapt"
        /** 词库拓展包 catalogs subscribed to, one link a line. */
        const val DICT_FEEDS = "dict_feeds"
        const val TYPING_STATS = "typing_stats"
        const val CLIP_KEEP = "clip_keep"
        const val CLIP_PLAIN = "clip_plain"
        const val CLIP_SUGGEST = "clip_suggest"
        const val CLIP_PRIVATE_CODES = "clip_private_codes"
        const val CLIP_MAX_CHARS = "clip_max_chars"
        const val CLIP_FRICTION = "clip_friction"
        const val CLIP_COLUMNS = "clip_columns"
        const val AUTO_PAIR = "auto_pair"
        const val SYMBOL_RETURN = "symbol_return"
        const val SMART_PUNCT = "smart_punct"
        const val SYMBOL_MEMORY = "symbol_memory"
        const val NUM_MODE = "num_mode"
        const val MATH_FORMAT = "math_format"
        const val MATH_CALC = "math_calc"
        const val NUMBER_FIELD_MATH = "number_field_math"
        const val EMOJI_AUTO_UPDATE = "emoji_auto_update"
        const val VOICE_ENGINE = "voice_engine"
        const val VOICE_SOURCE = "voice_source"
        const val VOICE_PUNCT = "voice_punct"
        const val VOICE_PANGU = "voice_pangu"
        const val VOICE_FILLERS = "voice_fillers"
        const val VOICE_PAUSE_MS = "voice_pause_ms"
        const val VOICE_COMMIT_PAUSE = "voice_commit_pause"
        const val VOICE_AUTO_STOP = "voice_auto_stop"
        const val VOICE_RETURN = "voice_return"
        const val AI_KEY = "ai_key"
        const val AI_PROVIDER = "ai_provider"
        const val TRANSLATE_TARGET = "translate_target"
        const val TRANSLATE_WIFI = "translate_wifi"
        const val TRANSLATE_ENGINE = "translate_engine"
        const val TRANSLATE_PAUSE = "translate_pause"
        const val TOOLBAR_ITEMS = "toolbar_items"

        // ---- keys of [state] ----
        const val RECENT_EMOJI = "emoji_recent"
        const val RECENT_KAOMOJI = "kao_recent"
        const val RECENT_SYMBOLS = "sym_recent"
        const val EMOJI_TONES = "emoji_tone"
        /** Last emoji update check (ms). */
        const val EMOJI_CHECKED = "seen_emoji_checked"
        /** Written after the settings downloaded newer emoji: the keyboard reads them again. */
        const val EMOJI_RELOAD = "seen_emoji_reload"
    }
}
