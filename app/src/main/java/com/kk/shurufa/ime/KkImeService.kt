package com.kk.shurufa.ime

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.kk.shurufa.AiPlace
import com.kk.shurufa.Prefs
import com.kk.shurufa.Tool
import com.kk.shurufa.keyboard.BackspaceSwipe
import com.kk.shurufa.keyboard.CandidateBar
import com.kk.shurufa.keyboard.EditPanel
import com.kk.shurufa.keyboard.EnterAction
import com.kk.shurufa.keyboard.Feel
import com.kk.shurufa.keyboard.Fn
import com.kk.shurufa.keyboard.KbTheme
import com.kk.shurufa.keyboard.Key
import com.kk.shurufa.keyboard.KeyboardLayout
import com.kk.shurufa.keyboard.KeyboardListener
import com.kk.shurufa.keyboard.KeyboardView
import com.kk.shurufa.keyboard.KayStrip
import com.kk.shurufa.keyboard.LayoutRepo
import com.kk.shurufa.keyboard.LetterOdds
import com.kk.shurufa.keyboard.MathPanel
import com.kk.shurufa.keyboard.Output
import com.kk.shurufa.keyboard.PopupOverlay
import com.kk.shurufa.keyboard.QuickPanel
import com.kk.shurufa.keyboard.SheetHandle
import com.kk.shurufa.keyboard.FloatPills
import com.kk.shurufa.keyboard.FrameRate
import com.kk.shurufa.keyboard.SharkDays
import com.kk.shurufa.keyboard.SharkLife
import com.kk.shurufa.keyboard.Shift
import com.kk.shurufa.keyboard.TouchModel
import com.kk.shurufa.online.AiBudget
import com.kk.shurufa.online.Llm
import com.kk.shurufa.online.TranslateService
import com.kk.shurufa.rime.PinyinKeys
import com.kk.shurufa.rime.RimeBridge
import com.kk.shurufa.rime.RimeEngine
import com.kk.shurufa.settings.KeyOverrides
import com.kk.shurufa.settings.SettingsActivity
import com.kk.shurufa.voice.VoiceMemory
import kotlin.math.abs

/**
 * The input method. It owns the window, decides which panel fills the area under the bar and
 * what the bar shows, routes keys (Chinese through Rime, the rest straight to the field), and
 * hosts the tools — emoji, clipboard, translation, AI, voice, symbols, numbers — each kept in a
 * class of its own. The opened candidates are [CandidatePanel], how panels change places is
 * [PanelMotion], what a field is [Fields], what the letter keys carry [LetterKeys].
 * Everything written into the field goes through [Editor].
 */
class KkImeService : InputMethodService(), Host, KeyboardListener, CandidateBar.Listener {

    override val context: Context get() = this
    override val prefs by lazy { Prefs(this) }
    override val editor by lazy { Editor(this, prefs).also { it.stats = TypingStats.get(this) } }
    override lateinit var haptics: Haptics
        private set
    override lateinit var kbTheme: KbTheme
        private set
    override lateinit var overlay: PopupOverlay
        private set
    override var panel = Panel.LETTERS
        private set
    override val query = StringBuilder()
    override var queryCaret = -1
    private data class QueryEdit(val text: String, val caret: Int)
    private val queryUndo = ArrayDeque<QueryEdit>()

    override fun resetQueryUndo() = queryUndo.clear()

    private fun rememberQuery() {
        if (queryUndo.size >= 16) queryUndo.removeFirst()
        queryUndo.addLast(QueryEdit(query.toString(), queryCaret))
    }

    override fun typeInQuery(text: String): Boolean {
        if (sink == null) return false
        queryType(text)
        syncBar()
        return true
    }

    /** Puts [s] into the query where its caret is. */
    private fun queryType(s: String) {
        if (s.isEmpty()) return
        rememberQuery()
        val c = if (queryCaret in 0 until query.length) queryCaret else -1
        if (c < 0) query.append(s) else { query.insert(c, s); queryCaret = c + s.length }
    }
    /** Backspace in the query: the character before its caret. */
    private fun queryBack(): Boolean {
        val c = if (queryCaret in 0..query.length) queryCaret else query.length
        if (c == 0) return false
        rememberQuery()
        val from = query.offsetByCodePoints(c, -1)
        query.delete(from, c)
        if (queryCaret >= 0) queryCaret = from
        return true
    }
    override var sink: Sink? = null
        private set

    private lateinit var repo: LayoutRepo
    private lateinit var predictor: Predictor
    private lateinit var zhMemory: ZhMemory
    private lateinit var voiceWords: VoiceMemory
    private lateinit var personalLm: PersonalLanguageModel
    private lateinit var weights: SentenceWeights
    private lateinit var mixedLexicon: MixedLexicon
    private var mixedEnglish = false
    private var mixedRussian = false
    private lateinit var zh: ZhComposer
    private lateinit var localMenu: LocalMenu
    private val translateService by lazy { TranslateService(prefs) }
    private lateinit var emoji: EmojiFeature
    private lateinit var clipboard: ClipboardFeature
    private lateinit var translate: TranslateFeature
    private lateinit var ai: AiFeature
    private lateinit var voice: VoiceFeature
    private lateinit var symbols: SymbolsFeature
    private lateinit var numbers: NumbersFeature
    private val handler = Handler(Looper.getMainLooper())

    // views of the current input view
    private lateinit var root: FrameLayout
    private lateinit var column: LinearLayout
    private lateinit var bar: CandidateBar
    private lateinit var content: FrameLayout
    private lateinit var keyboard: KeyboardView
    private lateinit var candidates: CandidatePanel
    private lateinit var symbolPanel: View
    private lateinit var editPanel: EditPanel
    private lateinit var quickPanel: QuickPanel
    private lateinit var quickScroll: android.widget.ScrollView
    private lateinit var clipPanel: View
    private lateinit var emojiPanel: View
    private lateinit var aiPanel: View
    private lateinit var voicePanel: View
    private val built get() = ::root.isInitialized

    private var navInset = 0
    /** Panels fading and rising in, and the area easing between their heights. */
    private lateinit var motion: PanelMotion
    /** 临时拉高: the clipboard and the candidate grid can take more of the screen. */
    private var tall = false

    private var lang = "zh"
    private var tempLang: String? = null
    private var insertionLanguage: String? = null
    private var shift = Shift.OFF
    private var autoShift = false
    private var lastShiftTap = 0L
    private var lastSpaceAt = 0L

    private val layouts = HashMap<String, KeyboardLayout>()
    private val letterKeys by lazy { LetterKeys(prefs) }

    /** 拼音编辑: the bar shows the typed letters large, with a caret that can be placed precisely. */
    // Rime translates only as far as its own caret. Keep the editing caret in the UI so the
    // whole composition is segmented after every edit, including the part to the right of it.
    private var pinyinCaret: Int? = null
    private val pinyinEdit get() = pinyinCaret != null
    private var previewWindowActive = false
    private var layoutOriginal: String? = null
    private var waitingForTable: WordPredictor? = null
    // A real commit, never merely opening an editor, may request a cloud-only continuation.
    private var cloudOnlyContext = ""
    private var predictions: List<String> = emptyList()
        set(value) { field = value; layoutOriginal = null; cloudOnlyContext = "" }
    /** 俄语联想's word tables. */
    private val wordTables = WordPredictors(this)
    /** Word suggestions make sense in this field (not passwords, addresses, numbers). */
    private var wordsHere = true
    /** What is typed here may be learned from. */
    private var scene = WritingScene.GENERAL
    private var learnHere = true
    private var noPersonalization = false
    override val privateInput get() = noPersonalization || prefs.incognito || editor.secret
    override val voiceLocalOnly get() = privateInput || !learnHere
    private val useMemory get() = learnHere && prefs.zhPredictLearn && !prefs.incognito
    private var predictionContext = ""
    private var explicitChoice = false
    /** The word going in was put together character by character. */
    private var madeByHand = false
    /** Neither a password nor an address (by its type or by its hint): sentences start with a capital. */
    private var plainField = true
    /** 云联想, and the continuations at the front of the suggestions now. */
    private val cloud by lazy { CloudPredict(prefs) { syncBar() } }
    private var cloudShown: List<String> = emptyList()
    /** 小K, and its line of the day while it shows. */
    private val kay by lazy { Kay(this, prefs) }
    private var greeting: String? = null
    private var greetingAt = 0L
    /** AI 浮窗, and what it shows now: 云联想's lines or the AI 候选. */
    private lateinit var floats: FloatPills
    private var floatCloud: List<String> = emptyList()
    private var floatCand: String? = null

    /** AI 候选, and whether the bar shows it first now. */
    private val aiCand by lazy { AiCandidate(prefs) { syncBar() } }
    private var aiShown = false

    /** 学习延后: what Rime is taught once it has stayed a few seconds. */
    private val learning = DeferredLearning()

    /** Taps may teach the touch model (not in 临时模式 or passwords). */
    private var tapLearn = true

    /** A suggestion was just picked and put a space after itself. */
    private var autoSpaced = false
    /** 自动纠错: the latest correction, which the next backspace (or the 原 chip) undoes. */
    /**
     * An automatic change just made: [word] + [sep] is before the caret where [original] + [sep]
     * was typed. [isWord]: a word corrected (自动纠错), the rest are 双击空格, 半角标点 and
     * 盘古之白. The next backspace puts back what was typed (nothing, for 省略号: it goes whole).
     */
    private class Correction(val word: String, val original: String, val sep: String, val isWord: Boolean = true)

    /** Notes an automatic change (typed [original], [made] is in the field instead). */
    private fun madeAuto(made: String, original: String) {
        if (made != original) corrected = Correction(made, original, "", isWord = false)
    }
    private var corrected: Correction? = null
    private var predictionLabel = ""
    private var searchResults: List<String> = emptyList()
    private var searchFor = ""

    private class Retry(val connection: android.view.inputmethod.InputConnection?, val owner: EditorInfo?,
                        val start: Int, val end: Int, val action: () -> Boolean,
                        val revision: Int?, val restore: (() -> Unit)?)
    private var retry: Retry? = null

    /** One explicit retry, bound to this field. Never send text on a timer. */
    private fun deliverCandidate(restore: (() -> Unit)? = null, action: () -> Boolean) {
        editingSentence = null
        retry = null
        if (action()) return
        predictions = emptyList()
        clearOnlineSuggestions()
        val ic = currentInputConnection
        if ((ic != null || currentInputEditorInfo != null) && learnHere && !privateInput && sink == null) {
            retry = Retry(ic, currentInputEditorInfo, editor.selStart, editor.selEnd, action,
                if (composing) PinyinKeys.generation() else null, restore)
        } else notice("输入框没有接收文字")
    }

    private fun retryHere(pending: Retry): Boolean {
        val active = currentInputConnection ?: return false
        return (pending.connection == null || pending.connection === active) && pending.owner === currentInputEditorInfo &&
            pending.start == editor.selStart && pending.end == editor.selEnd && learnHere && !privateInput &&
            sink == null && (if (pending.revision == null) !composing else composing && pending.revision == PinyinKeys.generation())
    }

    private fun dropRetry() {
        if (retry != null) { retry = null; if (built) syncBar() }
    }

    private class Forget(val generation: Int, val index: Int, val word: String)
    private var pendingForget: Forget? = null
    private val finishForget = Runnable { settleForget() }

    /** Delay the destructive step instead of exporting the user dictionary to a temporary file. */
    private fun settleForget(cancel: Boolean = false) {
        val f = pendingForget ?: return
        pendingForget = null
        handler.removeCallbacks(finishForget)
        if (cancel || !learnHere || privateInput || !composing || f.generation != PinyinKeys.generation() ||
            PinyinKeys.menu(f.index + 1).texts.getOrNull(f.index) != f.word) return
        val personal = forgetPersonal(f.word)
        val ok = PinyinKeys.deleteCandidate(f.index)
        localMenu.clear()
        if (ok) flushRime() else syncBar()
        if (!personal && !ok) notice("这个词没有学习记录")
    }

    private var pendingNotice: String? = null

    private val rimeListener: (RimeEngine.State) -> Unit = { onRimeState(it) }

    private fun dp(v: Float) = v * resources.displayMetrics.density

    // ---- lifecycle ----------------------------------------------------------------------

    override fun onCreate() {
        super.onCreate()
        com.kk.shurufa.voice.VoiceModels.cleanLegacyCache(noBackupFilesDir)
        FrameRate.window = window.window
        haptics = Haptics(this, prefs) { window.window?.decorView }
        motion = PanelMotion(prefs) { resources.displayMetrics.density }
        repo = LayoutRepo(this, overrides = { KeyOverrides.load(prefs, it) })
        zhMemory = ZhMemory(this).also { if (prefs.zhPredictLearn) it.load() }
        personalLm = PersonalLanguageModel(this).also { if (prefs.zhPredictLearn && prefs.zhSentence) it.load() }
        weights = SentenceWeights(applicationContext)
        mixedLexicon = MixedLexicon(this)
        predictor = Predictor(this, zhMemory)
        learning.onTaught = { i ->
            if (i.allowPersonal && useMemory && !Muted.has(this, i.text)) {
                if (i.before.isNotEmpty()) zhMemory.learn(i.before, i.text, i.selected, i.rejected)
                if (prefs.zhSentence) personalLm.learn(i.before, i.text, i.selected || i.rejected != null, i.rejected)
                voiceWords.typed(simplified(i.text), chosen = i.selected, made = i.made)
            }
        }
        voiceWords = VoiceMemory(java.io.File(filesDir, VoiceMemory.FILE), ownPhrases())
        learning.onMade = { i -> if (useMemory && !Muted.has(this, i.text)) voiceWords.typed(simplified(i.text), chosen = true, made = true) }
        zhMemory.onClear = { resetPersonalSuggestions() }
        zh = ZhComposer(this, prefs).also { it.preload() }
        syllableChars.load()
        localMenu = LocalMenu(this, zh.tones)
        if (prefs.zhCorrection) localMenu.preload()
        if (prefs.zhPredict) predictor.load()
        if (prefs.packPoetry) predictor.loadPoetry()
        symbols = SymbolsFeature(this)
        numbers = NumbersFeature(this) { bar }
        emoji = EmojiFeature(this).also { it.load(); it.maybeUpdate() }
        clipboard = ClipboardFeature(this).also { it.register() }
        translate = TranslateFeature(this, translateService)
        ai = AiFeature(this, kay)
        translate.ai = ai
        voice = VoiceFeature(this, translateService)
        prefs.sp.registerOnSharedPreferenceChangeListener(settingsListener)
        prefs.state.registerOnSharedPreferenceChangeListener(stateListener)
        RimeEngine.addListener(rimeListener)
        RimeEngine.start(this)
        lang = prefs.languages.firstOrNull() ?: "zh"
    }

    override fun onDestroy() {
        detachMetrics()
        cancelTouchSentence()
        releaseContextDecoder()
        decoderWorker.shutdown()
        localMenu.dropVocabulary()
        dropSelectionOffer()
        settleForget(cancel = true)
        draft = null
        touchPath.clear()
        latency.cancel()
        PinyinKeys.cancel()
        editingSentence = null
        retry = null
        previewWindowActive = false
        clearOnlineSuggestions()
        learning.dropAll()
        wordTables.saveAll()
        zhMemory.save()
        voiceWords.save()
        personalLm.save()
        zhMemory.onClear = null
        FrameRate.window = null
        if (sink != null) dropSink()
        ai.cancel()
        voice.destroy()
        ai.destroy()
        clipboard.unregister()
        prefs.sp.unregisterOnSharedPreferenceChangeListener(settingsListener)
        prefs.state.unregisterOnSharedPreferenceChangeListener(stateListener)
        RimeEngine.removeListener(rimeListener)
        handler.removeCallbacksAndMessages(null)
        haptics.release()
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // the recognizer's models are by far the biggest thing held; they load again when needed.
        // Only when memory is short: UI_HIDDEN (20) is above RUNNING_LOW (10) on the same scale, and
        // it comes every time the keyboard goes away, which is no reason to read 6 MB again later.
        @Suppress("DEPRECATION")
        val short = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (short) {
            voice.trimMemory()
            if (sink != Sink.TRANSLATE) translateService.trimMemory()
            // next come the word tables (the Russian ones are about 6 MB): those of languages not
            // in use now are let go, what they learned saved; they load again on first use
            wordTables.trim(keep = curLang)
            weights.trim()
            localMenu.dropVocabulary()
            releaseContextDecoder()
            mixedLexicon.trim()
        }
    }

    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> onSetting(key) }

    /** Settings that change how the keyboard is built rebuild it; every other one applies live. */
    private fun onSetting(key: String?) {
        if (key == null) return
        if (key.startsWith("hap_")) { haptics.invalidate(); return }
        // 小K's pace: read here when it changes, not on every frame it is drawn
        if (key.startsWith("kay_")) SharkLife.tune = prefs.kayTune()
        if (Prefs.rebuildsKeyboard(key)) {
            layouts.clear(); numbers.math = null
            if (built) setInputView(onCreateInputView())
            return
        }
        if (key == Prefs.MUTED_STAMP) { if (RimeEngine.ready) restartRimeEngine(); return }
        when (key) {
            Prefs.ZH_EMOJI, Prefs.ZH_TRAD -> applyRimeOptions()
            Prefs.ZH_PREDICT -> {
                if (prefs.zhPredict) predictor.load()
                predictions = emptyList()
                refreshLocalMenu()
            }
            Prefs.ZH_ENHANCED -> {
                cancelTouchSentence()
                releaseContextDecoder()
                refreshLocalMenu()
            }
            Prefs.ZH_PREDICT_LEARN, Prefs.ZH_SENTENCE -> {
                cancelTouchSentence()
                if (!prefs.zhSentence) {
                    releaseContextDecoder()
                    localMenu.dropVocabulary()
                } else if (isZh && wordsHere && !SharkLife.saver) localMenu.prepareVocabulary(syllableChars)
                if (prefs.zhPredictLearn) zhMemory.load()
                if (prefs.zhPredictLearn && prefs.zhSentence) personalLm.load() else personalLm.save()
                if (!prefs.zhSentence) weights.trim() else if (!SharkLife.saver) weights.load(prefs.grammar)
                resetPersonalSuggestions()
            }
            Prefs.ZH_SENTENCE_FIRST, Prefs.ZH_MIXED -> {
                if (!prefs.zhMixed) mixedLexicon.trim() else prepareChineseModels()
                refreshLocalMenu()
            }
            Prefs.WORD_LEARN, Prefs.WORD_PREDICT, Prefs.LAYOUT_RESCUE -> resetPersonalSuggestions()
            Prefs.AI_ASSIST, Prefs.QUICK_TARGET, Prefs.CLOUD_CONTEXT, Prefs.AI_CAND_CONTEXT,
            Prefs.AI_PROVIDER, Prefs.AI_UNMETERED, Prefs.AI_PLACE, Prefs.AI_CAND_SYLLABLES -> {
                clearOnlineSuggestions()
                if (built) { bar.cancelCandidateTouch(); syncBar() }
            }
            Prefs.ZH_CORRECTION, Prefs.GRAMMAR -> {
                if (key == Prefs.GRAMMAR) weights.trim()
                if (prefs.zhCorrection) localMenu.preload()
                localMenu.clear()
                RimeEngine.redeploy(this)
            }
            Prefs.TOUCH_ADAPT -> if (built) keyboard.touch = if (prefs.touchAdapt) touchModel else null
            Prefs.PACK_POETRY -> { if (prefs.packPoetry) predictor.loadPoetry() else predictor.dropPoetry(); RimeEngine.redeploy(this) }
            Prefs.MATH_FORMAT -> syncBar()
            Prefs.STRESS_MODE -> if (built && panel == Panel.LETTERS) keyboard.setRows(lettersRows())
            Prefs.TOOLBAR_ITEMS -> if (built) bar.invalidate()
            Prefs.CLIP_KEEP -> clipboard.trimHistory()
            Prefs.CLIP_PLAIN -> if (built) editPanel.plain = prefs.clipPlain
            Prefs.CLIP_FRICTION, Prefs.CLIP_MAX_CHARS, Prefs.CLIP_COLUMNS -> if (built) { clipboard.applyLook(); clipboard.refresh(keep = true) }
        }
        if (built && panel == Panel.QUICK) refreshQuick()
    }

    private val stateListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        // the settings downloaded newer emoji
        if (key == Prefs.EMOJI_RELOAD) emoji.load()
        if (key == Prefs.INCOGNITO) applyIncognito()
    }

    /**
     * What may be learned and recorded in this field: never from passwords, addresses or fields
     * that ask not to be learned from, and nothing at all in 临时模式.
     */
    private fun applyPrivacy(info: EditorInfo, kind: Guarded? = Fields.kind(info)) {
        settleForget(cancel = true)
        draft = null
        touchPath.clear()
        latency.cancel()
        PinyinKeys.cancel()
        editingSentence = null
        retry = null
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        plainField = kind == null
        scene = when {
            Fields.sends(info) -> WritingScene.CHAT
            info.imeOptions and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_SEARCH -> WritingScene.SEARCH
            info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0 -> WritingScene.DOCUMENT
            else -> WritingScene.GENERAL
        }
        val isPassword = kind == Guarded.PASSWORD
        val isAddress = kind == Guarded.ADDRESS
        noPersonalization = (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        val noLearning = noPersonalization || prefs.incognito
        editor.recording = prefs.typingStats && !isPassword && !isAddress && !noLearning
        editor.secret = isPassword
        editor.app = info.packageName.orEmpty()
        wordsHere = cls == InputType.TYPE_CLASS_TEXT && !isPassword && !isAddress &&
            (info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) == 0
        cancelTouchSentence()
        dropSelectionOffer()
        learnHere = wordsHere && !noLearning
        SharkLife.privateInput = !learnHere
        if (!learnHere) kay.sceneHeard(null, false)
        if (privateInput) clipboard.privacyChanged()
        tapLearn = learnHere
        if (!learnHere) {
            learning.dropAll()
            clearOnlineSuggestions()
        }
        if (built) keyboard.learnTaps = tapLearn
    }

    private fun clearOnlineSuggestions() {
        cloudOnlyContext = ""
        cloud.clear()
        aiCand.clear()
        cloudShown = emptyList()
        floatCloud = emptyList()
        floatCand = null
        aiShown = false
    }

    /** A backspace or double tap belongs to one editor and one caret position. */
    private fun resetAutoEdits() {
        waitingForTable = null
        corrected = null
        revertChip = false
        autoSpaced = false
        lastSpaceAt = 0L
        lastShiftTap = 0L
        punct.reset()
    }

    /**
     * The IME's own moves and pastes are acknowledged as expected selections. They still
     * end the previous typing run, even if the same text happens to precede the new caret.
     * Avoid field reads and repeated bar updates while the finger keeps moving.
     */
    private fun leaveTypingPosition() {
        val refresh = predictions.isNotEmpty() || cloudShown.isNotEmpty() || floatCloud.isNotEmpty() ||
            cloudOnlyContext.isNotEmpty() || corrected != null
        resetAutoEdits()
        editor.deletedRun.clear()
        predictionLabel = ""
        predictionContext = ""
        if (!refresh) return
        cloud.pause()
        predictions = emptyList()
        cloudShown = emptyList()
        if (built) {
            bar.cancelCandidateTouch()
            syncBar()
        }
    }

    private fun refreshLocalMenu() {
        localMenu.clear()
        if (!built) return
        bar.cancelCandidateTouch()
        if (panel == Panel.CANDIDATES && composing) showPanel(Panel.CANDIDATES) else syncBar()
    }

    private fun resetPersonalSuggestions() {
        learning.discardContext()
        zhMemory.endSession()
        predictions = emptyList()
        predictionContext = ""
        predictionLabel = ""
        cloudShown = emptyList()
        corrected = null
        revertChip = false
        refreshLocalMenu()
    }

    /** 临时模式 on or off: learning stops or resumes everywhere, and the colors change. */
    private fun applyIncognito() {
        clipboard.privacyChanged()
        if (panel == Panel.VOICE) show(Panel.LETTERS)
        currentInputEditorInfo?.let { applyPrivacy(it) } ?: run { learnHere = false }
        if (prefs.incognito) { learning.dropAll(); clipboard.dismissChip() }
        applyRimeOptions()
        if (composing) {
            val raw = PinyinKeys.input()
            PinyinKeys.clearComposition()
            PinyinKeys.setInput(raw)
        }
        resetPersonalSuggestions()
        if (built) setInputView(onCreateInputView())
        notice(if (prefs.incognito) "临时模式：输入的内容不学习、不记录" else "已退出临时模式")
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (built) setInputView(onCreateInputView())
    }

    override fun onEvaluateFullscreenMode() = false

    // ---- the input view -----------------------------------------------------------------

    override fun onCreateInputView(): View {
        // a rebuilt view starts without a query: the strip it typed into is replaced
        if (sink != null) dropSink()
        motion.forgetGhost()
        kbTheme = KbTheme.resolve(this, prefs)
        loadData()
        // The input window keeps one tall, mostly transparent size. Panels then change height inside
        // it, so no animation or drag ever resizes the window or makes the app below lay out again;
        // onComputeInsets tells the app (and touch dispatch) where the keyboard actually is.
        root = object : FrameLayout(this) {
            override fun onMeasure(w: Int, h: Int) {
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(windowH(), MeasureSpec.EXACTLY))
            }
        }
        column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(kbTheme.background) }
        overlay = PopupOverlay(this, prefs).also {
            it.theme = kbTheme; it.onTick = { haptics.play(HapticEvent.OPTION) }
            it.onStickyChanged = { root.requestLayout() }
        }
        bar = CandidateBar(this, prefs).also { it.theme = kbTheme; it.listener = this; it.overlay = overlay }
        // 按住工具栏拖动: with a resizable panel open (剪贴板, the opened candidates), the bar works as its grab bar too
        bar.onVerticalDrag = { phase, rawY, v ->
            val h = when (panel) { Panel.CLIPBOARD -> clipboard.handle; Panel.CANDIDATES -> candidates.handle; else -> null }
            if (h != null) when (phase) { 0 -> h.begin(rawY); 1 -> h.drag(rawY); else -> h.end(v) }
        }
        content = FrameLayout(this)
        motion.content = content
        keyboard = newKeyboard().also { it.touch = if (prefs.touchAdapt) touchModel else null }
        keyboard.learnTaps = tapLearn
        candidates = CandidatePanel(this, toneFilter, picker, newHandle(),
            pick = { i -> pickZh(i) }, options = { i -> zhOptions(i) }, onOption = { i, o -> zhOption(i, o) }, onTone = { t -> onToneFilter(t) },
            onWord = { commitPicked() })
        symbolPanel = symbols.build()
        buildEditPanel()
        numbers.build()
        voicePanel = voice.build()
        aiPanel = ai.build()
        clipPanel = clipboard.build { newHandle() }
        emojiPanel = emoji.build()
        quickPanel = QuickPanel(this, prefs).also { it.theme = kbTheme; it.onTile = { id -> onQuickTile(id) }; it.onPress = { haptics.play(HapticEvent.LETTER) } }
        quickScroll = android.widget.ScrollView(this).apply {
            isFillViewport = true
            addView(quickPanel, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        column.addView(translate.build(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        column.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        column.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        floats = FloatPills(this, prefs).also {
            it.theme = kbTheme; it.visibility = View.GONE
            it.onFeedback = { haptics.play(HapticEvent.OPTION) }
            it.onPick = { i -> floatCand?.let { commitAiCandidate() } ?: floatCloud.getOrNull(i)?.let { p -> pickCloud(p) } }
        }
        root.addView(floats, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        // the tabs stand on the keyboard's top edge, whatever its height
        column.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val lp = floats.layoutParams as FrameLayout.LayoutParams
            val m = bottom - top
            if (lp.bottomMargin != m) { lp.bottomMargin = m; floats.layoutParams = lp }
        }
        root.addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.setOnApplyWindowInsetsListener { _, ins ->
            val bottom = if (Build.VERSION.SDK_INT >= 30) ins.getInsets(WindowInsets.Type.navigationBars()).bottom
            else @Suppress("DEPRECATION") ins.systemWindowInsetBottom
            navInset = bottom
            column.setPadding(0, 0, 0, bottom)
            if (sink == Sink.TRANSLATE) updateStripHeight()
            ins
        }
        paintNavigationBar()
        show(panel)
        // a notice raised while building waits for the keyboard to be laid out
        root.post { pendingNotice?.let { pendingNotice = null; notice(it) } }
        return root
    }

    /** Tall enough for the tallest panel plus room above it for key previews and long-press menus. */
    private fun windowH(): Int {
        val tallest = maxOf(tallH(), mathH() + dp(8f).toInt()) + barH
        val regular = tallest + navInset + dp(96f).toInt()
        // 小K's strip can be pulled up to the same height in each of its ways
        val strip = if (sink == Sink.TRANSLATE) baseH + barH + navInset + dp(KayStrip.TALL_DP).toInt() else 0
        return minOf((resources.displayMetrics.heightPixels * 0.86f).toInt(), maxOf(regular, strip))
    }

    private fun updateStripHeight() {
        val available = windowH() - baseH - barH - navInset
        translate.strip.maxStripHeight = available.coerceAtLeast(dp(184f).toInt())
    }

    private val insetLoc = IntArray(2)

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        if (!built || root.height == 0 || !root.isShown) return
        root.getLocationInWindow(insetLoc)
        val bottom = insetLoc[1] + root.height
        val shown = column.height
        // while a panel is dragged taller it covers the app; once it rests, the app makes room once,
        // so what is pasted is not hidden behind it
        var reported = if (motion.reportH > 0) motion.reportH else shown
        val sheet = if (panel == Panel.CLIPBOARD) clipboard.handle else if (panel == Panel.CANDIDATES) candidates.handle else null
        if (sheet != null && sheet.moving) reported = minOf(reported, baseH + barH + navInset)
        // the same for 小K's strip: while it is pulled, or still on its way, the app keeps its place
        if (sink == Sink.TRANSLATE && translate.strip.moving) reported += translate.strip.restHeight - translate.strip.height
        val top = bottom - reported
        outInsets.contentTopInsets = top
        outInsets.visibleTopInsets = top
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
        // an open menu takes taps anywhere (a tap outside it closes it)
        if (overlay.sticky) outInsets.touchableRegion.set(0, insetLoc[1], root.width, bottom)
        else outInsets.touchableRegion.set(0, minOf(top, bottom - shown), root.width, bottom)
        // the AI 浮窗 over the app takes its own taps
        if (!overlay.sticky && floats.visibility == View.VISIBLE) for (r in floats.tabRects)
            outInsets.touchableRegion.op(r.left.toInt(), insetLoc[1] + floats.top + r.top.toInt(), r.right.toInt(), insetLoc[1] + floats.top + r.bottom.toInt(), android.graphics.Region.Op.UNION)
    }

    /** The system draws its IME buttons below the keys; give that strip the keyboard's color. */
    private fun paintNavigationBar() {
        val w = window?.window ?: return
        @Suppress("DEPRECATION")
        w.navigationBarColor = kbTheme.background
        if (Build.VERSION.SDK_INT >= 29) w.isNavigationBarContrastEnforced = false
        if (Build.VERSION.SDK_INT >= 30) {
            w.insetsController?.setSystemBarsAppearance(
                if (kbTheme.dark) 0 else WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            )
        } else {
            @Suppress("DEPRECATION")
            w.decorView.systemUiVisibility = if (kbTheme.dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }

    /** 落点自适应 for the letter keys, kept across input views. */
    private val touchModel by lazy { TouchModel(prefs.state) }

    override fun newKeyboard() = KeyboardView(this, prefs).also { it.theme = kbTheme; it.listener = this; it.overlay = overlay }

    private fun loadData() {
        try {
            numbers.math = repo.math()
            symbols.categories = repo.symbols()
        } catch (e: Exception) {
            pendingNotice = "布局文件有错误：${e.message}"
        }
    }

    private fun layout(id: String): KeyboardLayout = layouts.getOrPut(id) {
        try { repo.keyboard(id) } catch (e: Exception) {
            notice("布局 $id 读取失败：${e.message}")
            KeyboardLayout(id, id, "direct", emptyList())
        }
    }

    private val curLang get() = insertionLanguage ?: tempLang ?: lang
    override val language: String get() = curLang
    override val isZh: Boolean get() = layout(curLang).engine == "rime"
    private val composing get() = isZh && RimeEngine.ready && PinyinKeys.input().isNotEmpty()

    /** Passwords, web and mail addresses are written in Latin letters: English if it is there, else the first such language. */
    private fun latinLanguage(): String = prefs.languages.firstOrNull { it == "en" }
        ?: prefs.languages.firstOrNull { layout(it).engine != "rime" && it != "ru" } ?: "en"

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        dropSelectionOffer()
        cancelTouchSentence()
        retry = null
        editingSentence = null
        settleForget(cancel = true)
        draft = null
        touchPath.clear()
        latency.cancel()
        PinyinKeys.cancel()
        super.onStartInput(attribute, restarting)
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        dropSelectionOffer()
        settleForget(cancel = true)
        draft = null
        touchPath.clear()
        latency.cancel()
        PinyinKeys.cancel()
        super.onStartInputView(info, restarting)
        editingSentence = null
        retry = null
        // A restart resets the panel directly below, bypassing showPanel's exit hooks.
        if (panel == Panel.AI) ai.mute()
        if (panel == Panel.VOICE) voice.onClosed()
        if (panel == Panel.CLIPBOARD) clipboard.onClosed()
        if (built && panel == Panel.CURSOR) editPanel.cancelGesture()
        if (built) { bar.dismissUndo(); bar.cancelCandidateTouch() }
        resetAutoEdits()
        predictionLabel = ""
        clearOnlineSuggestions()
        if (!restarting) {
            localMenu.clear()
            zhMemory.endSession()
            kay.sceneHeard(null, false)
            predictionContext = ""
            cloudShown = emptyList()
            if (sink != null) dropSink()
        }
        previewWindowActive = true
        // a selection already in the field (made before the keyboard came) counts from the start
        editor.onSelection(info.initialSelStart.coerceAtLeast(0), info.initialSelEnd.coerceAtLeast(0))
        if (!restarting) tempLang = null
        insertionLanguage = null
        pinyinCaret = null
        predictions = emptyList()
        editor.reset()
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        if (prefs.perAppLanguage && !restarting) prefs.appLanguage(info.packageName ?: "")?.takeIf { it in prefs.languages }?.let { lang = it }
        val kind = Fields.kind(info)
        val isPassword = kind == Guarded.PASSWORD
        val isAddress = kind == Guarded.ADDRESS
        if ((isPassword || isAddress || Fields.asciiOnly(info)) && (isZh || curLang == "ru")) tempLang = latinLanguage()
        // 打字数据: never from passwords, addresses or fields that ask not to be learned from
        val wasPersonal = learnHere
        applyPrivacy(info, kind)
        applyRimeOptions()
        if (wasPersonal != learnHere) {
            zhMemory.endSession()
            predictionContext = ""
            cloudShown = emptyList()
            localMenu.clear()
            if (restarting && composing) {
                val raw = PinyinKeys.input()
                PinyinKeys.clearComposition()
                PinyinKeys.setInput(raw)
            }
        }
        // the field says what goes in it: numbers get the number pad, with the marks that field takes
        numbers.fieldOps = Fields.numberOps(info)
        panel = when {
            cls == InputType.TYPE_CLASS_PHONE -> Panel.NUM
            (cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_DATETIME) && prefs.numberFieldMath -> Panel.NUM
            else -> Panel.LETTERS
        }
        shift = Shift.OFF; autoShift = false
        // 小K's line of the day: the first time the keyboard opens on a plain, empty text field
        greeting = null
        if (!restarting && panel == Panel.LETTERS && learnHere && !clipboard.hasPreview() && kay.greetingDue() &&
            editor.textBefore(1).isEmpty() && editor.textAfter(1).isEmpty()) {
            greeting = kay.line(); kay.markGreeted(line = greeting); greetingAt = SystemClock.uptimeMillis()
            SharkLife.greet(greetingAt)
        }
        SharkLife.saver = prefs.powerSave()
        // what it is busy with today shows on the space key too
        SharkLife.aside = if (!learnHere) "" else java.time.LocalDateTime.now().let { SharkDays.on(SharkDays.dayOf(it.toLocalDate(), it.hour), SharkDays.seed(prefs)).aside }
        if (isZh && wordsHere) prepareChineseModels()
        if (SharkLife.saver) FrameRate.idle()
        if (learnHere && !restarting && !SharkLife.saver) {
            kay.prefetch()
            cloud.warm()
        }
        // back after a long while: it wakes with a start
        if (!restarting && greeting == null) SharkLife.woke(SystemClock.uptimeMillis())
        if (built) { paintNavigationBar(); show(panel) }
        // the app started the field over (web pages do, as they re-render): pinyin being typed stays
        if (restarting && composing && prefs.zhPreeditInline) editor.compose(PinyinKeys.input())
        updateAutoCap()
        if (editor.hasSelection) suggestSelection()
    }

    /** The line of the day goes on a key, a tap or a change of field. */
    private fun dropGreeting() {
        if (greeting == null) return
        greeting = null
        if (built) syncBar()
    }

    // ---- the space key: 小K's little window ----

    override fun stripActionActive() = pinyinEdit || sink == Sink.TRANSLATE
    override fun kayOnSpace() = prefs.kayOnSpace && !keyboardPhone && !editor.secret && !pinyinEdit &&
        !(sink == Sink.TRANSLATE && translate.mode == "chat")
    /** In 临时模式 the shark covers its eyes. Password fields hide it entirely. */
    override fun kayShy() = prefs.incognito || editor.secret

    // ---- what the keys say and hear ----

    /** While pinyin is typed (or a query of the keyboard's own) 回车 only puts the letters in: it sends nothing, and does not look as if it would. */
    override fun enterAction() = if (keysCompose || sink != null) EnterAction.NEWLINE else editor.enterAction()

    override fun keyWord(key: Key): String? = when {
        // the apostrophe parts syllables while there are syllables to part
        key.main?.text == "'" -> if (keysCompose && !pinyinEdit && panel == Panel.LETTERS) "分词" else null
        key.fn == Fn.ENTER -> if (enterAction() == EnterAction.NEWLINE) null else editor.actionLabel()?.takeIf { it.length <= 3 }
        else -> null
    }

    /**
     * 智能落点: the letters typed so far, read against the pinyin or the words of the language in
     * use. Nothing personal goes into it, and it is off where a key must be exactly the key
     * touched: passwords, addresses, fields without suggestions.
     */
    override fun nextLetters(): LetterOdds? {
        if (!wordsHere || panel != Panel.LETTERS || pinyinEdit || !prefs.touchAdapt) return null
        if (isZh) return localMenu.letters?.odds(if (RimeEngine.ready) PinyinKeys.input() else "")
        return wordTables.peek(curLang)?.letters?.odds(if (sink != null) query else editor.known(3))
    }

    /** Pinyin was being typed when the keys were painted last: those that say something else then (分词, 回车) are painted again when that changes. */
    private var keysCompose = false
    private fun syncKeys() {
        val now = composing
        if (now == keysCompose) return
        keysCompose = now
        keyboard.invalidate()
    }

    override fun onKayPat() {
        SharkLife.pat(SystemClock.uptimeMillis())
        haptics.play(HapticEvent.OPTION)
        // The language label is always usable, even when the shark is hidden.
        keyboard.sharkChanged()
        bar.invalidate()
    }

    override fun onGreeting(action: String) {
        val line = greeting
        dropGreeting()
        if (action == "chat") ai.openChat(line)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        dropSelectionOffer()
        cancelTouchSentence()
        settleForget(cancel = true)
        draft = null
        touchPath.clear()
        latency.cancel()
        PinyinKeys.cancel()
        super.onFinishInputView(finishingInput)
        editingSentence = null
        retry = null
        if (built) bar.dismissUndo()
        previewWindowActive = false
        resetAutoEdits()
        // leaving the field: what stayed is learned now
        localMenu.clear()
        learning.flush(all = true)
        zhMemory.endSession()
        if (sink != null) dropSink()
        stopBackgroundWork()
        editor.selectMode = false
        greeting = null
        if (RimeEngine.ready) PinyinKeys.clearComposition()
        insertionLanguage = null
        pinyinCaret = null
        zh.reset()
        predictions = emptyList()
        editor.finishComposingText()
        if (built) syncBar()
    }

    private var candidateVsync = 0L
    private var awaitingVsync = false
    private val frameStamp = android.view.Choreographer.FrameCallback {
        candidateVsync = if (latency.awaitingDraw) it else 0L
        awaitingVsync = false
    }
    private var metricsWindow: android.view.Window? = null
    private val metrics = android.view.Window.OnFrameMetricsAvailableListener { source, frame, _ ->
        if (metricsWindow === source) latency.frame(
            frame.getMetric(android.view.FrameMetrics.VSYNC_TIMESTAMP),
            frame.getMetric(android.view.FrameMetrics.INTENDED_VSYNC_TIMESTAMP),
            frame.getMetric(android.view.FrameMetrics.TOTAL_DURATION))
    }

    private fun detachMetrics() {
        metricsWindow?.let { runCatching { it.removeOnFrameMetricsAvailableListener(metrics) } }
        metricsWindow = null
        if (awaitingVsync) android.view.Choreographer.getInstance().removeFrameCallback(frameStamp)
        awaitingVsync = false
        candidateVsync = 0L
        latency.detach()
    }

    override fun onWindowShown() {
        super.onWindowShown()
        val w = window?.window
        if (w != null && metricsWindow !== w) {
            detachMetrics()
            if (runCatching { w.addOnFrameMetricsAvailableListener(metrics, handler) }.isSuccess) metricsWindow = w
        }
        previewWindowActive = true
        syncBar()
    }

    /** The keyboard went away without the field finishing (another app came up, the screen went off). */
    override fun onWindowHidden() {
        detachMetrics()
        dropSelectionOffer()
        cancelTouchSentence()
        settleForget(cancel = true)
        draft = null
        touchPath.clear()
        latency.cancel()
        PinyinKeys.cancel()
        super.onWindowHidden()
        editingSentence = null
        retry = null
        if (built) bar.dismissUndo()
        previewWindowActive = false
        clipboard.hidePreview()
        if (sink == Sink.TRANSLATE) dropSink()
        FrameRate.idle()
        stopBackgroundWork()
        wordTables.saveAll()
        zhMemory.save()
        voiceWords.save()
        personalLm.save()
        Background.run { TypingStats.get(this).save() }
    }

    /** Nothing keeps working once the keyboard is out of sight: the microphone stops, a streaming answer is dropped. */
    private fun stopBackgroundWork() {
        waitingForTable = null
        clearOnlineSuggestions()
        if (panel == Panel.VOICE) voice.onClosed()
        if (panel == Panel.CLIPBOARD) clipboard.onClosed()
        if (built && panel == Panel.CURSOR) editPanel.cancelGesture()
        ai.cancel()
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        val was = editor.selStart to editor.selEnd
        val settled = editor.settled
        val own = editor.onSelection(newSelStart, newSelEnd, oldSelStart, oldSelEnd)
        if (!own && was != (newSelStart to newSelEnd)) { draft = null; dropRetry(); stopRevising() }
        if (!own && composing && sink == null && leftThePinyin(was, settled, newSelStart, newSelEnd, candidatesStart, candidatesEnd)) dropPinyin()
        if (!own && !composing) {
            updateAutoCap()
            if (built && sink == null && (newSelStart != oldSelStart || newSelEnd != oldSelEnd)) leaveTypingPosition()
        }
        // a tap in the field (the caret moved by the app, not by typing) puts the line away
        if (greeting != null && SystemClock.uptimeMillis() - greetingAt > 800 && (newSelStart != oldSelStart || newSelEnd != oldSelEnd)) dropGreeting()
        if (built && panel == Panel.CURSOR) syncEditPanel()
        if (was != (newSelStart to newSelEnd) && (editor.hasSelection || selectedOffer != null || selectionJob != null ||
            was.first != was.second)) suggestSelection()
    }

    /**
     * The caret was put somewhere else while pinyin was being typed (a tap in the field, the app's
     * own change). The word belongs where it was begun: picked now, it would land at the new place,
     * away from the text it was typed after. fcitx5 lets the pinyin go here (handleCursorUpdate).
     * Not for the keyboard's own edits ([settled]: none is waiting for the app's report), not for a
     * selection being made, and not for a tap inside the pinyin shown in the field (内嵌拼音).
     */
    private fun leftThePinyin(was: Pair<Int, Int>, settled: Boolean, start: Int, end: Int, pinyinStart: Int, pinyinEnd: Int): Boolean {
        if (!settled || start != end || (start to end) == was) return false
        return !(editor.composingInField && pinyinStart >= 0 && start in pinyinStart..pinyinEnd)
    }

    /** The pinyin is let go: Rime starts over, and pinyin shown in the field (内嵌拼音) stays there as the letters typed. */
    private fun dropPinyin() {
        if (editor.composingInField) editor.finishComposingText()
        PinyinKeys.clearComposition()
        predictions = emptyList()
        flushRime()
    }

    private fun onRimeState(s: RimeEngine.State) {
        cancelTouchSentence()
        localMenu.dropVocabulary()
        if (s == RimeEngine.State.READY) {
            applyRimeOptions()
            if (isZh && prefs.zhSentence && !SharkLife.saver) {
                weights.load(prefs.grammar)
                if (wordsHere) localMenu.prepareVocabulary(syllableChars)
            }
        }
        syncBar()
    }

    /** Rime's engine built again (its Lua filters read their lists afresh), the pinyin kept. */
    private fun restartRimeEngine() {
        val input = PinyinKeys.input()
        PinyinKeys.selectSchema("rime_ice")
        applyRimeOptions()
        if (input.isNotEmpty()) PinyinKeys.setInput(input)
        flushRime()
    }

    private fun applyRimeOptions() {
        if (!RimeEngine.ready) return
        PinyinKeys.setOption("emoji", prefs.zhEmoji)
        PinyinKeys.setOption("traditionalization", prefs.zhTraditional)
        // Rime never learns at the moment of a commit (a guard added to its Memory): commits that
        // stay are taught a few seconds later (学习延后), and in 临时模式 not at all
        PinyinKeys.setOption("_kk_no_learning", true)
        PinyinKeys.setOption("_kk_private", !learnHere || prefs.incognito)
    }

    // ---- panels -------------------------------------------------------------------------

    /** The letter rows with the switches that change them applied; the same list while nothing changed. */
    private fun lettersRows(): List<List<Key>> = letterKeys.rows(curLang, layout(curLang))

    private fun kbHeight(rows: Int): Int {
        val keyH = dp(prefs.keyHeightDp.toFloat())
        return (dp(6f) + dp(prefs.bottomPaddingDp + 2f) + rows * keyH + (rows - 1) * dp(prefs.rowGapDp)).toInt()
    }

    private val barH get() = dp(CandidateBar.HEIGHT_DP).toInt()
    private val baseH get() = kbHeight(lettersRows().size.coerceAtLeast(4))
    /** 学术 is taller than the letters: a tab row, four rows of keys and the bottom row. */
    private fun mathH(): Int {
        val kh = dp(prefs.keyHeightDp.toFloat())
        val g = dp(prefs.rowGapDp)
        return (dp(40f) + dp(2f) + 4 * kh * MathPanel.ROW + 3 * g + g + kh + dp(prefs.bottomPaddingDp + 2f)).toInt()
    }
    private fun tallH() = maxOf(baseH + dp(40f).toInt(), (resources.displayMetrics.heightPixels * 0.56f).toInt() - barH)
    private fun inFamily(p: Panel) = p == Panel.NUM || p == Panel.MATH || p == Panel.SYMBOLS

    /** The panel a toolbar button opens; null for the tools that do something else. */
    private fun panelOf(t: Tool) = when (t) {
        Tool.AI -> Panel.AI
        Tool.EMOJI -> Panel.EMOJI
        Tool.MIC -> Panel.VOICE
        Tool.CURSOR -> Panel.CURSOR
        Tool.CLIPBOARD -> Panel.CLIPBOARD
        Tool.SYMBOLS -> Panel.SYMBOLS
        Tool.QUICK -> Panel.QUICK
        Tool.TRANSLATE, Tool.MATH, Tool.UNDO, Tool.SETTINGS -> null
    }

    /** The toolbar button lit while [p] is open (when it is on the toolbar, and the bar is shown). */
    private fun toolFor(p: Panel) = Tool.entries.firstOrNull { panelOf(it) == p }

    /** The toolbar button lit while the strip [s] is open: 翻译's own, or 小K's for 改写 and 聊天. */
    private fun toolOf(s: Sink) = when (s) {
        Sink.EMOJI -> Tool.EMOJI
        Sink.TRANSLATE -> if (translate.mode == "translate") Tool.TRANSLATE else Tool.AI
    }

    override fun show(panel: Panel) = showPanel(panel)

    private var editOrigin = Panel.LETTERS
    private var clipboardFromEdit = false
    private fun closeTool() {
        when {
            panel == Panel.CLIPBOARD && clipboardFromEdit -> showPanel(Panel.CURSOR)
            panel == Panel.CLIPBOARD || panel == Panel.CURSOR -> showPanel(editOrigin)
            else -> showPanel(Panel.LETTERS)
        }
    }

    private fun showPanel(p: Panel) {
        if (!built) { panel = p; return }
        if (overlay.sticky) overlay.dismissSticky()
        val from = panel
        if (p != Panel.LETTERS) settleForget(cancel = true)
        if (p != Panel.LETTERS) dropSelectionOffer()
        if (p != Panel.LETTERS) { draft = null; retry = null; editingSentence = null }
        if (p != from) {
            if (from != Panel.CURSOR && from != Panel.CLIPBOARD && (p == Panel.CURSOR || p == Panel.CLIPBOARD)) {
                editOrigin = when (from) {
                    Panel.MATH, Panel.PHONE, Panel.NUM -> from
                    else -> Panel.LETTERS
                }
            }
            if (p == Panel.CLIPBOARD) clipboardFromEdit = from == Panel.CURSOR
            if (from == Panel.CLIPBOARD) clipboard.onClosed()
            if (from == Panel.CURSOR) editPanel.cancelGesture()
            if (from == Panel.CANDIDATES) candidates.handle.stopDrag()
        }
        if (p !in QUERY_PANELS && sink != null) dropSink()
        if (from == Panel.VOICE && p != Panel.VOICE) voice.onClosed()
        if (from == Panel.AI && p != Panel.AI) ai.mute()
        if (p != Panel.LETTERS) greeting = null
        // History is a detour from the editing panel. Leave selection mode on return to keys.
        if ((from == Panel.CURSOR || from == Panel.CLIPBOARD) && p != Panel.CURSOR && p != Panel.CLIPBOARD)
            editor.selectMode = false
        panel = p
        if (p != Panel.LETTERS && p != Panel.CANDIDATES) pinyinCaret = null
        val oldTotal = (if (bar.visibility == View.VISIBLE) bar.height else 0) + content.height
        // the panel that leaves fades out where it is while the new one fades in over it
        val leaving = content.getChildAt(0)
        motion.clearGhost()
        if (from != p && leaving != null) motion.fadeOut(leaving)
        content.removeAllViews()
        motion.stopHeight()
        val base = baseH
        val tallH = tallH()
        val canTall = p == Panel.CLIPBOARD || p == Panel.CANDIDATES
        // 记住符号: back to the symbols only if they were the last panel of the family used
        if (from == Panel.SYMBOLS && p != Panel.SYMBOLS) symbols.lastUsedAt = if (inFamily(p)) 0L else SystemClock.uptimeMillis()
        for (h in listOf(clipboard.handle, candidates.handle)) { h.low = base; h.high = tallH; h.current = if (tall) tallH else base }
        // the symbol panel hides the toolbar and uses its height itself
        val noBar = p == Panel.SYMBOLS
        bar.visibility = if (noBar) View.GONE else View.VISIBLE
        val h = when {
            p == Panel.MATH -> -1
            noBar -> base + barH
            canTall && tall -> tallH
            p == Panel.LETTERS || p == Panel.PHONE -> -1
            else -> base
        }
        // children sit at the bottom: while the area grows or shrinks, the top edge moves
        val fixed = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, if (h < 0) ViewGroup.LayoutParams.WRAP_CONTENT else h, Gravity.BOTTOM)
        val entering = from != p
        when (p) {
            Panel.LETTERS -> { keyboardPhone = false; keyboard.setRows(lettersRows()); content.addView(keyboard, fixed) }
            Panel.PHONE -> { keyboardPhone = true; keyboard.setRows(layout("phone").rows); content.addView(keyboard, fixed) }
            Panel.MATH -> {
                if (numbers.math == null) { showPanel(Panel.LETTERS); return }
                numbers.refreshMath(slide = 0)
                content.addView(numbers.mathPanel, fixed)
            }
            Panel.NUM -> { numbers.showNumPad(layout("num").rows); content.addView(numbers.numPad, fixed); numbers.showMoneyChip() }
            Panel.CURSOR -> { editor.refreshSelection(); syncEditPanel(); content.addView(editPanel, fixed) }
            Panel.SYMBOLS -> { symbols.refresh(); content.addView(symbolPanel, fixed) }
            Panel.CLIPBOARD -> { clipboard.refresh(); content.addView(clipPanel, fixed) }
            Panel.QUICK -> {
                refreshQuick()
                content.addView(quickScroll, fixed)
                if (entering) {
                    quickScroll.scrollTo(0, 0)
                    quickPanel.animateIn()
                }
            }
            Panel.EMOJI -> { emoji.refresh(); content.addView(emojiPanel, fixed) }
            Panel.AI -> { content.addView(aiPanel, fixed); if (entering) ai.onOpened() }
            Panel.VOICE -> { content.addView(voicePanel, fixed); if (entering) { syllableChars.load(); voice.onOpened() } }
            Panel.CANDIDATES -> {
                syllableChars.load { if (built && panel == Panel.CANDIDATES) candidates.sync() }
                fillCandidates()
                content.addView(candidates.view, fixed)
            }
        }
        if (entering && p != Panel.LETTERS && p != Panel.PHONE && p != Panel.QUICK) motion.animateIn(content.getChildAt(0))
        bar.expanded = p == Panel.CANDIDATES
        bar.activeTool = sink?.let { toolOf(it) } ?: toolFor(p)
        syncBar()
        motion.animateHeight(oldTotal, if (noBar) 0 else barH, root.width, navInset)
    }

    // ---- the bar ------------------------------------------------------------------------

    /**
     * Shows on the bar (and in the AI 浮窗) what the state calls for. What it shows is decided in
     * [syncBarOnly]; the AI requests it may start ([askAiCandidate], [askCloud]) do nothing when what
     * they are for is already waiting or on its way, so syncing again for another reason is free.
     */
    override fun syncBar() {
        if (!built) return
        floatCloud = emptyList(); floatCand = null
        syncKeys()
        syncBarOnly()
        floats.show(floatCand?.let { listOf(it) } ?: floatCloud)
        // the opened candidates without a composition: back to the letters
        if (panel == Panel.CANDIDATES && !composing) showPanel(Panel.LETTERS)
        if (AiBudget.takePauseNotice()) {
            notice("AI 服务说请求太多（免费额度可能用完了），云联想先歇 30 分钟")
        }
    }

    private fun syncBarOnly() {
        selectedOffer?.let { offer ->
            if (canOfferSelection() && offer.connection === currentInputConnection) {
                bar.showPredictions(offer.choices, "替换「" + offer.text + "」")
                return
            }
            dropSelectionOffer()
        }
        pendingForget?.let { f ->
            if (composing && f.generation == PinyinKeys.generation()) {
                bar.showMessage("取消「" + CandidateMenus.menuName(f.word) + "」优先 · 点此撤销", tappable = true)
                return
            }
            settleForget(cancel = true)
        }
        editingSentence?.let { edit ->
            if (composing && edit.generation == PinyinKeys.generation() && sink == null && panel == Panel.LETTERS) {
                bar.showPredictions(edit.choices, edit.header)
                return
            }
            editingSentence = null
        }
        draft?.let { d ->
            if (composing && d.generation == PinyinKeys.generation() && sink == null &&
                panel == Panel.LETTERS && !privateInput && wordsHere) {
                bar.showCandidates(if (d.previous == null) "上滑继续改 · 空格上屏" else "退格撤销上一处 · 空格上屏", listOf(d.word), draft = true)
                return
            }
            draft = null
        }
        if (retry != null && sink == null && panel == Panel.LETTERS) {
            bar.showMessage(if (retry?.restore != null) "点此重试 · 退格继续编辑" else "点此重试 · 退格取消", tappable = true)
            return
        }
        if (sink == Sink.TRANSLATE) {
            updateStripHeight()
            keyboard.invalidate()
            translate.sync(composing)
            bar.activeTool = toolOf(Sink.TRANSLATE)
        }
        if (cloudOnlyContext.isNotEmpty() && (composing || sink != null || panel != Panel.LETTERS ||
                !previewWindowActive || !learnHere || editor.hasSelection ||
                editor.textBefore(prefs.cloudContext) != cloudOnlyContext)) {
            cloudOnlyContext = ""
            cloud.pause()
        }
        val hasCloud = cloudOnlyContext.isNotEmpty() && cloud.answerFor(cloudOnlyContext).isNotEmpty()
        val mode = BarMode.of(
            BarMode.Inputs(
                panel = panel, sink = sink, composing = composing, pinyinEdit = pinyinEdit, isZh = isZh,
                rime = RimeEngine.state, greeting = greeting != null, predictions = predictions.isNotEmpty() || hasCloud,
                clipPending = previewWindowActive && clipboard.hasPreview(), incognito = prefs.incognito,
            ),
        )
        if (mode != BarMode.COMPOSITION) aiCand.clear()
        if (mode != BarMode.SUGGESTIONS) cloudShown = emptyList()
        // A timeout returns to the toolbar. Only leaving that bar rearms the next visit.
        if (mode != BarMode.CLIP && (mode != BarMode.TOOLBAR || panel != Panel.LETTERS || !previewWindowActive))
            clipboard.hidePreview()
        when (mode) {
            BarMode.MATH -> bar.showMath(prefs.mathFormat, simple = false)
            BarMode.NUM -> bar.showMath(prefs.mathFormat, simple = true)
            BarMode.TRANSLATE -> bar.showToolbar()
            BarMode.GREETING -> greeting?.let { line ->
                val canAnswer = Llm.resolve(prefs, prefs.quickTarget.ifEmpty { prefs.aiProvider }) != null
                bar.showGreeting(line, canAnswer)
            }
            BarMode.EMOJI_SEARCH -> showEmojiSearch()
            BarMode.DEPLOYING -> bar.showMessage("正在部署雾凇拼音词库，首次约需一分钟…", busy = true)
            BarMode.PREPARING -> bar.showMessage("正在准备中文词库…", busy = true)
            BarMode.ENGINE_FAILED -> bar.showMessage("中文引擎没有启动 · 点按重试", tappable = true)
            BarMode.PINYIN_EDIT -> {
                val input = PinyinKeys.input()
                val pre = PinyinKeys.preedit()
                val preview = zhCandidates(1).first.firstOrNull().orEmpty()
                bar.showEdit(input, pinyinCaret ?: input.length, zh.gaps(input, pre), preview)
                if (prefs.zhPreeditInline && sink == null && !editor.composingInField) editor.compose(input)
            }
            BarMode.COMPOSITION -> showComposition()
            BarMode.SUGGESTIONS -> showSuggestions()
            BarMode.CLIP -> clipboard.chip()?.let { bar.showClip(it.text, it.kind, it.copy) }
            BarMode.TOOLBAR -> bar.showToolbar()
        }
    }

    /** 查找表情: what matches the query, searched again only when it changed. */
    private fun showEmojiSearch() {
        val q = query.toString().trim()
        if (q != searchFor || searchResults.isEmpty()) { searchResults = emoji.search(q); searchFor = q }
        if (q.isEmpty()) bar.showQuery("查找表情", "", "输入中文或英文关键词，比如 开心、cat", null)
        else bar.showPredictions(searchResults, if (searchResults.isEmpty()) "没有找到和「$q」相关的表情" else "查找「$q」· 点按发送")
    }

    /** The pinyin and Rime's candidates, with the AI 候选 second (or in the 浮窗) when it came. */
    private fun showComposition() {
        val pre = PinyinKeys.preedit()
        val input = PinyinKeys.input()
        zh.track(pre)
        // a page or two at first; more as the row is scrolled toward its end (onMoreCandidates)
        val barKey = input + "\u0000" + pre
        if (barKey != barFor) { barFor = barKey; barCands = CANDIDATES_ON_BAR }
        val (cands, comments) = zhCandidates(barCands)
        // A private prediction is not text the user has chosen to share.
        // Also cancel any outstanding prefetch from the previous generation.
        if (previewWindowActive && learnHere && sink == null && !toneFiltering && !editor.hasSelection &&
            comments.firstOrNull() != "习惯" && pre.none(::isCjk)) {
            if (prefs.aiCandidate && cands.isNotEmpty()) askAiCandidate(input, pre, cands.first()) else aiCand.clear()
            if (prefs.cloudPredict) {
                if (prefs.aiCandidate) cloud.pause() else aheadCloud(pre, cands.firstOrNull().orEmpty())
            }
        } else clearOnlineSuggestions()
        val aiAnswer = aiCand.answerFor(input)?.takeIf {
            cands.isNotEmpty() && it !in cands && !Muted.has(this, it) && zh.tones.plausibleSentence(it, input)
        }
        // in the 浮窗 it leaves the bar as Rime has it
        val floating = prefs.aiPlace == AiPlace.FLOAT
        if (floating) floatCand = aiAnswer
        val ai = aiAnswer.takeIf { !floating }
        aiShown = ai != null
        val notes = zh.annotations(cands, comments)
        val caret = zh.caretInPreedit(pre, PinyinKeys.cursor())
        // The extra AI slot must never obscure the choice space will accept.
        if (ai != null) bar.showCandidates(pre, cands.take(1) + ai + cands.drop(1), notes.take(1).ifEmpty { listOf("") } + "AI" + notes.drop(1), caret,
            comments.take(1).ifEmpty { listOf("") } + "" + comments.drop(1))
        else bar.showCandidates(pre, cands, notes, caret, comments)
        if (bar.onCandidateFrame == null) bar.onCandidateFrame = {
            if (latency.awaitingDraw) {
                latency.drawnAt(candidateVsync, System.nanoTime())
                candidateVsync = 0L
            }
        }
        if (cands.isNotEmpty()) {
            latency.ready()
            if (latency.awaitingDraw && metricsWindow != null && !awaitingVsync) {
                awaitingVsync = true
                candidateVsync = 0L
                android.view.Choreographer.getInstance().postFrameCallback(frameStamp)
            }
        } else latency.cancel()
        if (prefs.zhPreeditInline && sink == null) editor.compose(input)
    }

    /** AI 候选 for this pinyin, after a pause, where it may be asked. */
    private fun askAiCandidate(input: String, pre: String, first: String) =
        aiCand.update(input, pre.split(' ', '\'').count { it.isNotBlank() }, first, { editor.textBeforeComposing(prefs.aiCandContext) },
            allowed = learnHere && sink == null && !toneFiltering)

    /** Keep the toolbar available while a cloud-only continuation is pending. */
    private fun askAfterCommit() {
        if (predictions.isNotEmpty() || !previewWindowActive || !learnHere || !prefs.cloudPredict ||
            sink != null || !isZh || prefs.pinyinMode || editor.hasSelection || composing) return
        cloudOnlyContext = editor.textBefore(prefs.cloudContext)
        askCloud(cloudOnlyContext)
    }

    private fun showSuggestions() {
        // read from the field only when it is going to be asked (each read is a call into the app)
        val revert = revertChip && corrected != null
        val cloudHere = previewWindowActive && learnHere && sink == null && layoutOriginal == null &&
            prefs.cloudPredict && predictionLabel.isEmpty() && !revert && !editor.hasSelection
        val before = if (cloudHere) editor.textBefore(prefs.cloudContext) else ""
        if (cloudHere) askCloud(before) else cloud.pause()
        cloudShown = if (cloudHere) cloud.answerFor(before).filterNot {
            it in predictions || Muted.has(this, it) || (!isZh && Muted.has(this, it.lowercase()))
        } else emptyList()
        if (prefs.aiPlace == AiPlace.FLOAT && cloudShown.isNotEmpty()) { floatCloud = cloudShown; cloudShown = emptyList() }
        when {
            revert -> bar.showPredictions(predictions, predictionLabel, listOf("原"))
            layoutOriginal != null -> bar.showPredictions(predictions, marks = listOf("换"))
            predictions.isEmpty() && cloudShown.isEmpty() -> bar.showToolbar()
            cloudShown.isEmpty() -> bar.showPredictions(predictions, predictionLabel)
            else -> {
                val words = CloudPredict.merge(predictions, cloudShown)
                bar.showPredictions(words, predictionLabel, words.map { if (it in cloudShown) "云" else "" })
            }
        }
    }

    /**
     * 云联想 asked ahead for what space would make of the pinyin: when nothing of it is picked
     * yet and the first candidate is all of it (a character a syllable).
     */
    private fun aheadCloud(pre: String, first: String) {
        val syllables = pre.split(' ', '\'').count { it.isNotBlank() }
        val whole = first.isNotEmpty() && pre.none { isCjk(it) } && first.length == syllables
        cloud.prefetch(if (whole) first else "", { editor.textBeforeComposing(prefs.cloudContext) }, allowed = learnHere && sink == null)
    }

    /** 云联想 for the text before the caret, after a pause, where it may be asked. */
    private fun askCloud(before: String) = cloud.update(before, allowed = learnHere && sink == null)

    override fun showKeys() = showPanel(editOrigin)

    override fun offerToolUndo(label: String, undone: (() -> Unit)?) {
        // A paste, cut or replacement gets its own undo, never an old auto-correction.
        leaveTypingPosition()
        val undo = editor.toolUndo()
        if (undo == null || !built) { notice(label); return }
        bar.offerUndo(label) {
            if (undo()) {
                updateAutoCap()
                syncBar()
                undone?.invoke()
            } else notice("光标或内容已变，已保留当前文字")
        }
    }

    /** A short notice floating above the keyboard (instead of a toast over the app). */
    override fun notice(text: String) {
        if (built && column.height > 0) overlay.toast(text, column.top.toFloat()) else pendingNotice = text
    }

    // ---- the grab bar, the edit pad, the quick panel ------------------------------------

    /** 面板高度档位: dragging the grab bar resizes the open panel live; it settles on one of two heights. */
    private fun newHandle() = SheetHandle(this, prefs).apply {
        theme = kbTheme
        onFeedback = { k -> haptics.play(if (k == Feel.GESTURE) HapticEvent.GESTURE else HapticEvent.OPTION) }
        onHeight = { h ->
            val active = (panel == Panel.CLIPBOARD && clipboard.handle === this) ||
                (panel == Panel.CANDIDATES && candidates.handle === this)
            if (active) content.getChildAt(0)?.let { v -> v.layoutParams = v.layoutParams.apply { height = h }; v.requestLayout() }
        }
        onSettled = { t -> tall = t }
        onRest = { root.requestLayout() }
    }

    private fun buildEditPanel() {
        editPanel = EditPanel(this, prefs).apply {
            theme = kbTheme
            onFormat = { plain ->
                prefs.put(Prefs.CLIP_PLAIN, plain)
                notice(if (plain) "复制和粘贴只用纯文本" else "复制和粘贴尽量保留格式")
            }
            labels = prefs.cursorLabels
            onFeedback = { k ->
                haptics.play(
                    when (k) {
                        Feel.REPEAT -> HapticEvent.REPEAT
                        Feel.TOUCH -> HapticEvent.FUNCTION
                        else -> HapticEvent.CURSOR
                    },
                )
            }
            onAction = { fn -> onEditAction(fn) }
            onLineEdge = { end ->
                editor.lineEdge(end)
                leaveTypingPosition()
                syncEditPanel()
                notice(if (end) "本行末尾" else "本行开头")
            }
        }
    }

    /** Hardware, editing panel and keyboard shortcuts must agree. Never echo copied text. */
    private fun clipboardAction(fn: Fn) {
        if (fn == Fn.PASTE) {
            clipboard.pasteSystem()
            editor.selectMode = false
            editor.refreshSelection()
            // Protected and non-text clips go through the app and do not offer our undo.
            leaveTypingPosition()
            return
        }
        if (editor.secret) return notice("密码框不支持复制和剪切")
        val cut = fn == Fn.CUT
        val text = editor.copySelection(cut, sensitive = privateInput) ?: return
        editor.selectMode = false
        haptics.play(HapticEvent.OPTION)
        val n = text.codePointCount(0, text.length)
        if (cut) { editor.refreshSelection(); offerToolUndo("已剪切 $n 个字") }
        else {
            editor.collapseSelection()
            leaveTypingPosition()
            notice("已复制 $n 个字")
        }
    }

    private fun syncEditPanel() {
        editPanel.selecting = editor.selectMode
        editPanel.hasSelection = editor.hasSelection && !editor.secret
    }

    private fun onEditAction(fn: Fn) {
        when (fn) {
            Fn.UNDO -> undo()
            Fn.SELECT -> {
                editor.selectMode = !editor.selectMode
                // leaving selection mode drops the selection back to a caret at its end
                if (!editor.selectMode && editor.hasSelection) {
                    editor.collapseSelection()
                    leaveTypingPosition()
                }
            }
            Fn.SELECT_ALL -> { editor.selectAll(); editor.selectMode = true; leaveTypingPosition() }
            Fn.BACKSPACE -> { haptics.play(HapticEvent.REPEAT); editor.deleteBackward(); leaveTypingPosition() }
            Fn.COPY, Fn.CUT, Fn.PASTE -> clipboardAction(fn)
            // 开头 and 结尾 on the pad are the whole text's; on a layout of one's own home and end stay the line's
            Fn.HOME, Fn.END -> { editor.documentEdge(end = fn == Fn.END); leaveTypingPosition() }
            else -> if (fn.movesCaret) caretAction(fn)
        }
        syncEditPanel()
    }

    /** The caret keys of the edit panel and the academic keyboard (with shift while selecting). */
    private fun caretAction(fn: Fn) {
        when (fn) {
            Fn.LEFT -> editor.caretStep(KeyEvent.KEYCODE_DPAD_LEFT)
            Fn.RIGHT -> editor.caretStep(KeyEvent.KEYCODE_DPAD_RIGHT)
            Fn.UP -> editor.caretStep(KeyEvent.KEYCODE_DPAD_UP)
            Fn.DOWN -> editor.caretStep(KeyEvent.KEYCODE_DPAD_DOWN)
            Fn.WORD_LEFT -> editor.sendKey(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.META_CTRL_ON or editor.shiftMeta())
            Fn.WORD_RIGHT -> editor.sendKey(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.META_CTRL_ON or editor.shiftMeta())
            Fn.HOME, Fn.END -> editor.lineEdge(end = fn == Fn.END)
            else -> {}
        }
        leaveTypingPosition()
    }

    override fun onMoneyChip(number: String, words: String) = numbers.onMoneyChip(number, words)

    /** 日期 · 时间 · 农历: types 雾凇's trigger, whose candidates then fill the bar. */
    private fun rimeTool(code: String) {
        if (!RimeEngine.ready) { notice("中文引擎还没准备好"); return }
        finishComposing()
        if (!isZh) insertionLanguage = prefs.languages.firstOrNull { layout(it).engine == "rime" } ?: "zh"
        showPanel(Panel.LETTERS)
        PinyinKeys.setInput(code)
        flushRime()
    }

    private fun refreshQuick() {
        quickPanel.sections = QuickTiles.sections(prefs, isZh, curLang)
    }

    private fun onQuickTile(id: String) {
        when (id) {
            in QuickTiles.RIME_TOOLS -> rimeTool(QuickTiles.RIME_TOOLS[id]!!)
            "incognito" -> prefs.state.edit().putBoolean(Prefs.INCOGNITO, !prefs.incognito).apply()
            "calc" -> { prefs.put(Prefs.NUM_MODE, "simple"); showPanel(Panel.NUM) }
            "trad" -> prefs.put(Prefs.ZH_TRAD, !prefs.zhTraditional)
            "emoji" -> prefs.put(Prefs.ZH_EMOJI, !prefs.zhEmoji)
            "predict" -> if (isZh) prefs.put(Prefs.ZH_PREDICT, !prefs.zhPredict) else prefs.put(Prefs.WORD_PREDICT, !prefs.wordPredict)
            "correct" -> { prefs.put(Prefs.ZH_CORRECTION, !prefs.zhCorrection); notice("正在重新部署词库…") }
            "pinyin" -> prefs.put(Prefs.PINYIN_MODE, !prefs.pinyinMode)
            "stress" -> prefs.put(Prefs.STRESS_MODE, !prefs.stressMode)
            "theme" -> prefs.put(Prefs.THEME, prefs.theme.next())
            "vibrate" -> prefs.put(Prefs.VIBRATE, !prefs.vibrate)
            "sound" -> prefs.put(Prefs.SOUND, !prefs.sound)
            "picker" -> (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
            "settings" -> openSettings()
            "toolbar" -> openSettings("toolbar")
            else -> if (id.startsWith("tool:")) { Tool.of(id.removePrefix("tool:"))?.let { onTool(it) }; return }
        }
        if (panel == Panel.QUICK) refreshQuick()
    }

    // ---- Chinese ------------------------------------------------------------------------

    private fun acceptPromoted(): Boolean {
        if (localMenu.generatedFirst(PinyinKeys.generation(), PinyinKeys.input())) {
            pickZh(0)
            return true
        }
        val index = localMenu.promoted(PinyinKeys.generation(), PinyinKeys.input()) ?: return false
        val raw = PinyinKeys.input()
        if (!PinyinKeys.selectCandidateGlobal(index)) return false
        flushRime(previousCode = raw)
        return true
    }

    private fun prepareChineseModels() {
        if (prefs.zhSentence && !SharkLife.saver && RimeEngine.ready) localMenu.prepareVocabulary(syllableChars)
        if (prefs.zhSentence && !SharkLife.saver) weights.load(prefs.grammar)
        if (prefs.zhMixed) {
            val enabled = prefs.languages
            mixedEnglish = "en" in enabled
            mixedRussian = "ru" in enabled
            if (mixedEnglish || mixedRussian) mixedLexicon.load()
        }
    }

    override fun finishComposing() {
        PinyinKeys.drainRelease()
        if (retry != null || commitDraft()) return
        settleForget()
        if (composing) {
            if (acceptPromoted() && (!composing || retry != null)) return
            val raw = PinyinKeys.input()
            PinyinKeys.commitComposition()
            flushRime(previousCode = raw)
        }
    }

    @Volatile private var sentenceTicket = 0L
    private var sentenceTask: Runnable? = null

    private fun cancelTouchSentence() {
        sentenceTicket++
        sentenceTask?.let(handler::removeCallbacks)
        sentenceTask = null
    }

    private fun touchSentenceAllowed() = built && RimeEngine.ready && panel == Panel.LETTERS &&
        sink == null && lang == "zh" && learnHere && !privateInput && !SharkLife.saver &&
        !toneFiltering && editingSentence == null && draft == null && !pinyinEdit && !prefs.pinyinMode &&
        !prefs.zhTraditional && (prefs.zhCorrection || prefs.zhSentence) && bar.acceptsLateWord()

    // Independent of the native key queue. A new key cancels search at the next beam expansion.
    private val decoderWorker = Background.serial("kk-sentence")
    // Owned by decoderWorker. The UI never waits for a model load, inference or close.
    @Volatile private var contextUsed = false
    private var contextDecoder: ContextDecoder? = null
    private var contextUnavailable = false
    private fun releaseContextDecoder() {
        if (contextUsed && !decoderWorker.isShutdown) decoderWorker.execute {
            runCatching { contextDecoder?.close() }
            contextDecoder = null
            contextUnavailable = false
            contextUsed = false
        }
    }

    private fun enhancedSentence(word: String, sounds: List<String>, chars: SyllableChars,
                                 tones: PinyinTones, ticket: Long): PauseDecoder.Result? {
        if (contextUnavailable || ticket != sentenceTicket) return null
        contextUsed = true
        if (ticket != sentenceTicket) return null
        return try {
            val engine = contextDecoder ?: run {
                val dir = SentencePack.dir(applicationContext)
                check(SentencePack.present(dir))
                val pairs = localMenu.vocabulary?.pairs ?: PhrasePairs(assets.open("pairs.kki").use { it.readBytes() })
                if (ticket != sentenceTicket) return null
                ContextDecoder(dir, pairs).also { contextDecoder = it }
            }
            val vocab = localMenu.vocabulary
            engine.suggest(word, sounds, chars::of, { text, parts ->
                tones.fullReading(text, parts) && vocab?.damages(word, text) != true
            }) { ticket != sentenceTicket }
        } catch (_: Exception) {
            contextUnavailable = true
            null
        } catch (_: LinkageError) {
            contextUnavailable = true
            null
        }
    }

    private fun scheduleTouchSentence() {
        cancelTouchSentence()
        val raw = PinyinKeys.input()
        if (raw.length !in 4..80 || !touchSentenceAllowed()) return
        val ticket = sentenceTicket
        val gen = PinyinKeys.generation()
        fun current() = ticket == sentenceTicket && touchSentenceAllowed() &&
            PinyinKeys.generation() == gen && raw == PinyinKeys.input()
        val task = Runnable {
            sentenceTask = null
            if (!current()) return@Runnable
            val pre = PinyinKeys.preedit()
            val model = weights.model.takeIf { prefs.zhSentence && syllableChars.ready }
            val trace = localMenu.trace(raw, gen, pre, deep = model != null) ?: return@Runnable
            val displayed = PinyinKeys.menu(CANDIDATES_ON_BAR).texts.toList()
            if (displayed.size < 2) return@Runnable
            val tones = zh.tones
            val original = Preedit.syllables(pre)
            val aligned = original.joinToString("") == raw && tones.fullReading(displayed[0], original)
            val before = localMenu.preceding
            val personal = personalLm.takeIf { useMemory }
            val lexicon = localMenu.lexicon
            val correct = prefs.zhCorrection
            val chars = syllableChars
            val path = if (correct) touchPath.forCode(raw) else ""
            val enhance = model != null && prefs.zhEnhanced && aligned && original.size in 5..24
            fun decode(deep: List<String>) = decoderWorker.execute {
                if (ticket != sentenceTicket) return@execute
                val vocab = localMenu.vocabulary.takeIf { model != null }
                val first = displayed.first()
                fun cancelled() = ticket != sentenceTicket
                fun accept(choice: PauseDecoder.Result?, enhanced: Boolean = false, checked: Boolean = false): Boolean {
                    if (choice == null || (!checked && vocab?.damages(first, choice.match.word) == true)) return false
                    val defended = personal != null &&
                        personal.score(before, first) > personal.score(before, choice.match.word)
                    handler.post {
                        if (current() && prefs.zhSentence && (!enhanced || prefs.zhEnhanced) &&
                            localMenu.refine(raw, gen, choice, displayed, prefs.zhSentenceFirst && !defended)) syncBar()
                    }
                    return true
                }
                val lexical = if (model != null) vocab?.suggest(first, raw, original, model, ::cancelled) else null
                if (cancelled()) return@execute
                if (lexical != null && lexical.margin >= 5f && accept(lexical, checked = true)) return@execute
                if (enhance) {
                    val choice = enhancedSentence(first, original, chars, tones, ticket)
                    if (cancelled() || accept(choice, true)) return@execute
                }
                val readings = if (correct) tones.touch.suggest(trace, deep = model != null) else emptyList()
                if (model != null && raw.length >= 6) {
                    val options = buildList {
                        if (aligned) add(TouchSentence.Reading(original, 0, original.size))
                        addAll(readings.filter { it.edits > 0 || !aligned })
                    }
                    val result = PauseDecoder(model, chars::of, { lexicon?.phrase(it) }).decode(
                        before, displayed, options, tones::fullReading,
                        personal?.let { history -> { text -> history.score(before, text) } },
                        ::cancelled, deep)
                    if (cancelled() || accept(result)) return@execute
                }
                if (accept(lexical)) return@execute
                // Requery only complete repairs. No synchronous key work, and no
                // rewriting an already complete spelling just because a letter fits.
                if (!correct || aligned || readings.any { it.edits == 0 } || cancelled()) return@execute
                val repaired = if (model != null) tones.touch.repair(trace,
                    { a,b -> vocab?.pairs?.words(a,b)?.isNotEmpty() == true || lexicon?.phrase(listOf(a,b)) != null },
                    ::cancelled) else emptyList()
                val paths = (readings + repaired).distinctBy { it.spelling }.take(3)
                if (paths.isEmpty() || cancelled()) return@execute
                if (model == null && paths.getOrNull(1)?.cost == paths[0].cost) return@execute
                RimeEngine.whenReady {
                    var best: RescueIndex.Match? = null
                    var score = Float.NEGATIVE_INFINITY
                    for ((rank, pathChoice) in paths.withIndex()) {
                        if (cancelled()) return@whenReady
                        val possible = RimeBridge.query(pathChoice.spelling, 6)
                        val word = possible.firstOrNull { tones.fullReading(it, pathChoice.sounds) } ?: continue
                        if (word in displayed || vocab?.damages(first, word) == true) continue
                        var evidence = 0f
                        if (model != null) for (i in 1 until word.length)
                            evidence += model.continuation(word.substring(maxOf(0,i-4),i), word[i])
                        val value = evidence - rank * .65f - pathChoice.edits
                        if (value > score) {
                            best = RescueIndex.Match(word, pathChoice.sounds)
                            score = value
                        }
                    }
                    val match = best ?: return@whenReady
                    handler.post {
                        if (current() && prefs.zhCorrection && localMenu.offer(raw, gen, match, displayed)) syncBar()
                    }
                }
            }
            // The foreground beam is cheaper at eight. Only a quiet, sufficiently long
            // composition warrants a second native session and its wider 32-line beam.
            if (model != null && raw.length >= 12 && ((!enhance && aligned) || trace.strength.any { it >= 4 })) {
                RimeEngine.whenReady {
                    if (ticket != sentenceTicket) return@whenReady
                    val deep = RimeBridge.refine(raw, path, before).toList()
                    if (ticket == sentenceTicket) decode(deep)
                }
            } else decode(emptyList())
        }
        sentenceTask = task
        handler.postDelayed(task, if (prefs.zhSentence) 140L else 95L)
    }

    /** Sends a key to Rime and applies the result. Returns false when Rime did not take it. */
    private val latency = KeyLatency()
    override fun dump(fd: java.io.FileDescriptor, fout: java.io.PrintWriter, args: Array<out String>) {
        super.dump(fd, fout, args)
        fout.println(latency.summary())
        fout.println(latency.frameSummary())
    }

    private val touchPath = com.kk.shurufa.rime.TouchPath()
    private data class Landing(val near: Char?, val other: Char?, val weight: Int, val costs: Int)
    private fun landing() = Landing(keyboard.edgeAlternative, keyboard.otherEdge, keyboard.edgeWeight, keyboard.edgeCosts)
    private fun path(raw: String, letter: Char, tap: Landing) =
        if (learnHere && !privateInput && prefs.zhCorrection && prefs.touchAdapt && sink == null && !pinyinEdit)
            touchPath.next(raw, letter, tap.near, tap.other, tap.costs) else ""

    private fun rimeKey(code: Int, mask: Int = 0, tap: Landing = landing(),
                        at: Long = System.nanoTime()): Boolean {
        var trace = ""
        if (!RimeEngine.ready) return false
        // 上文感知: a new composition starts; the grammar model weighs its first word by what it follows
        if (mask == 0 && code in 'a'.code..'z'.code) {
            val raw = PinyinKeys.input()
            if (raw.isEmpty()) {
                if (wordsHere && sink == null) prepareChineseModels()
                touchPath.clear()
                val prepared = PinyinKeys.firstContext(code)
                val before = prepared ?: zhContext()
                if (prepared == null) PinyinKeys.setContext(before)
                // Reuse the suggestions just shown. Never use a stale list after a cursor move.
                localMenu.start(when {
                    !prefs.zhPredict || !useMemory || before.isEmpty() -> emptyList()
                    before == predictionContext && predictionLabel.isEmpty() && predictions.isNotEmpty() -> predictions.take(3)
                    else -> zhMemory.suggest(before, 3)
                }, before)
            }
            predictions = emptyList()
            localMenu.record(raw, code.toChar(), tap.near, tap.other, tap.weight, tap.costs)
            trace = path(raw, code.toChar(), tap)
            touchPath.accept(raw, code.toChar(), trace)
            if (learnHere && !privateInput && sink == null) latency.start(at, raw.isEmpty())
        }
        if (code == RimeBridge.XK_BackSpace && mask == 0) trace = touchPath.back(PinyinKeys.input())
        if (PinyinKeys.releaseLater(code, mask, trace) {
                flushRime()
                scheduleTouchSentence()
            }) return true
        val previous = if (code == RimeBridge.XK_space || code == RimeBridge.XK_Return) PinyinKeys.input() else ""
        val handled = PinyinKeys.processKey(code, mask, trace)
        flushRime(previousCode = previous)
        scheduleTouchSentence()
        return handled
    }

    /** Takes what Rime committed (if anything) into the field, or into the query while a sink is open. */
    private fun flushRime(recovered: RescueIndex.Match? = null, mixed: String? = null,
                          previousCode: String = "", savedDraft: SentenceEdit.Draft? = null) {
        val commit = mixed ?: recovered?.word ?: PinyinKeys.commitText()
        if (commit.isNotEmpty() && sink != null) {
            zh.reset()
            queryType(commit)
        } else if (commit.isNotEmpty()) {
            val syl = if (mixed != null) emptyList() else recovered?.syllables ?: zh.syllables()
            var out = if (prefs.pinyinMode && commit.any { isCjk(it) }) zh.tones.convert(commit, syl) else commit
            if (prefs.pinyinMode && out != commit) {
                // 拼音模式 separates consecutive words with a space
                val prev = editor.textBefore(1)
                if (prev.isNotEmpty() && prev[0].isLetterOrDigit() && !isCjk(prev[0])) out = " $out"
            }
            val live = (recovered != null || mixed != null) && composing
            val restore: (() -> Unit)? = when {
                live -> { { draft = savedDraft } }
                previousCode.isNotEmpty() -> { {
                    if (RimeEngine.ready && !composing && PinyinKeys.setInput(previousCode)) zh.track(PinyinKeys.preedit())
                } }
                else -> null
            }
            val selected = explicitChoice
            val made = madeByHand
            val remember = useMemory
            val before = if (remember) editor.textBeforeComposing(ZhMemory.MAX_CTX) else ""
            val spaced = pangu(out)
            deliverCandidate(restore) {
                if (!editor.tryType(spaced, syllables = if (out == commit) syl else null)) return@deliverCandidate false
                if (live) PinyinKeys.clearComposition()
                zh.reset()
                if (learnHere && out == commit && commit.any { isCjk(it) }) learning.committed(syl.joinToString(""), commit,
                    before = before, selected = selected, allowPersonal = remember && useMemory, made = made)
                punct.restoreFullWidth(out)
                corrected = null; madeAuto(spaced, out)
                predictions = if (out.any { isCjk(it) }) zhSuggestions(fallback = out) else emptyList()
                if (out.any(::isCjk)) askAfterCommit()
                predictionLabel = ""
                true
            }
        } else if (prefs.zhPreeditInline && sink == null && PinyinKeys.input().isEmpty()) {
            // the pinyin went back to nothing (backspace, 上滑清空): its letters go from the field with it
            if (editor.composingInField) editor.compose("")
            editor.finishComposingText()
        }
        if (PinyinKeys.input().isEmpty()) {
            touchPath.clear()
            latency.cancel()
            localMenu.clear()
            zh.reset()
            if (pinyinEdit) keyboard.invalidate()
            pinyinCaret = null
            aiCand.clear()
            aiShown = false
            if (insertionLanguage != null) {
                insertionLanguage = null
                predictions = emptyList()
                if (panel == Panel.LETTERS) {
                    keyboard.setRows(lettersRows())
                    updateAutoCap()
                }
            }
        }
        // the opened grid first: it fetches the most, and the bar then reads from what it fetched
        if (panel == Panel.CANDIDATES && composing) fillCandidates()
        syncBar()
        if (panel == Panel.CANDIDATES && !composing) showPanel(Panel.LETTERS)
    }

    private fun fillCandidates() {
        val (cands, comments) = zhCandidates(GRID_CANDIDATES, opened = true)
        candidates.fill(PinyinKeys.preedit(), cands, zh.annotations(cands, comments), comments)
    }

    /**
     * 删除后联想: the deleted characters' syllables (what was typed for them) are looked up again and
     * offered as suggestions; nothing is put back into the input, so typing on simply ignores them.
     * Without a record of the syllables, suggestions follow the text that is left.
     */
    private fun suggestAfterDelete() {
        predictions = emptyList(); predictionLabel = ""
        autoSpaced = false
        if (!isZh) { suggestWords(); return }
        if (panel != Panel.LETTERS) return
        val run = editor.deletedRun
        if (prefs.backspaceReselect && run.isNotEmpty() && RimeEngine.ready) {
            predictions = RimeBridge.query(run.joinToString(""), 24).filter { it.isNotEmpty() }.distinct()
            predictionLabel = "按原拼音 " + run.joinToString(" ")
        } else predictions = zhSuggestions()
    }

    /**
     * The Chinese just before the caret, for 上文感知: up to 8 characters, none when something else
     * (punctuation, a space, Latin) comes first, in a password or address field, or while typing
     * into a query of the keyboard's own. Only the engine's memory holds it; nothing is learned.
     */
    private fun zhContext(): String {
        if (!plainField || sink != null) return ""
        return editor.textBefore(8).takeLastWhile { isCjk(it) }
    }

    /** 中文联想 after what is before the caret ([fallback] where the field shows nothing), unless off or in 拼音模式. */
    private fun zhSuggestions(fallback: String = ""): List<String> {
        predictionContext = ""
        if (!prefs.zhPredict || prefs.pinyinMode || !wordsHere) return emptyList()
        val text = editor.textBefore(40).ifEmpty { fallback }
        val personal = useMemory
        if (personal) predictionContext = ZhMemory.key(text)
        return predictor.suggest(text, personal, scene)
    }

    // ---- the field ----------------------------------------------------------------------

    /** 上滑清空: drops the pinyin while composing, otherwise the whole field (undoable). */
    private fun clearAll() {
        if (composing) { PinyinKeys.clearComposition(); flushRime(); return }
        if (sink != null) {
            if (query.isNotEmpty()) { rememberQuery(); query.setLength(0); queryCaret = -1; syncBar() }
            return
        }
        if (!editor.clearAll()) return
        learning.clearedAll()
        predictions = emptyList()
        syncBar()
        updateAutoCap()
    }

    private fun undo() {
        if (built) bar.dismissUndo()
        if (sink != null) {
            queryUndo.removeLastOrNull()?.let { edit ->
                query.setLength(0); query.append(edit.text); queryCaret = edit.caret
                syncBar()
            }
            return
        }
        learning.undone()
        editor.undo()
        predictions = emptyList()
        syncBar()
    }

    /**
     * 句首大写 for Russian and English. Decided from the text before the cursor, because many
     * apps do not ask for sentence capitalization in their input type.
     */
    private fun updateAutoCap() {
        if (!built || shift == Shift.LOCKED) return
        val info = currentInputEditorInfo
        val cls = (info?.inputType ?: 0) and InputType.TYPE_MASK_CLASS
        val caps = panel == Panel.LETTERS && !isZh && prefs.autoCap && cls == InputType.TYPE_CLASS_TEXT && plainField && run {
            // through the editor's read of the field, which the rest of the key's work shares
            if (currentInputConnection == null) return@run false
            val before = editor.textBefore(3)
            val t = before.trimEnd(' ')
            t.isEmpty() || t.last() in ".!?…\n。！？" && (before.endsWith(" ") || t.last() == '\n')
        }
        val want = if (caps) Shift.ONCE else if (autoShift) Shift.OFF else shift
        if (want != shift || caps != autoShift) {
            shift = want; autoShift = caps
            keyboard.invalidate()
        }
    }

    // ---- keys ---------------------------------------------------------------------------

    /** Whether the letters' view shows the phone pad (its space is plain 空格). */
    private var keyboardPhone = false
    override fun shiftState() = shift
    override fun spaceLabel(): String {
        // the phone pad's space is just 空格; the letters keep their language's name even while they
        // fade out under another panel (that panel is already the current one by then)
        if (keyboardPhone) return "空格"
        pinyinCaret?.let {
            return when {
                separatorAt(PinyinKeys.input(), it) != null -> "取消分隔"
                it == 0 -> "完成"
                else -> "分隔"
            }
        }
        val name = layout(curLang).label
        return if (prefs.incognito) "$name · 临时" else name
    }

    override fun flickLabel(key: Key, output: Output): String =
        if (curLang == "ru" && shift.on && letterKeys.isStressFlick(key, output)) output.label.uppercase() else output.label

    override fun onOutput(key: Key, output: Output) {
        dropSelectionOffer(refresh = true)
        if (retry != null) { syncBar(); return }
        editingSentence?.let { edit ->
            if (output === key.main && output.text.singleOrNull()?.let { it in 'a'..'z' } == true) {
                if (edit.typed.length < 36) queryEdit(edit, edit.typed + output.text)
                return
            }
            editingSentence = null
        }
        if (draft != null) { commitDraft(); if (retry != null) return }
        if (PinyinKeys.releasing && output === key.main && isZh && sink == null && panel == Panel.LETTERS &&
            output.text.singleOrNull()?.let { it in 'a'..'z' } == true && !pinyinEdit) {
            val tap = landing()
            val at = System.nanoTime()
            val code = output.text.single().code
            if (PinyinKeys.enqueue {
                editor.nextKey()
                if (RimeEngine.ready && composing && !SharkLife.saver) {
                    val raw = PinyinKeys.input()
                    PinyinKeys.prepare(code.toChar(), CANDIDATES_ON_BAR, path(raw, code.toChar(), tap), null)
                }
                rimeKey(code, tap = tap, at = at)
            }) return
        }
        PinyinKeys.drainRelease()
        settleForget()
        editingSentence = null
        dropRetry()
        if (built) bar.dismissUndo()
        // what is known of the field serves this key too, unless it may be out of date
        editor.nextKey()
        corrected = null
        dropGreeting()
        if (panel == Panel.MATH) { numbers.mathOut(output); return }
        val t = output.text
        val isMain = output === key.main
        val shiftable = key.isLetter && (isMain || (curLang == "ru" && letterKeys.isStressFlick(key, output)))
        if (pinyinEdit && composing) {
            if (t == "'") { insertPinyinSeparator(); return }
            if (t.length == 1 && (t[0] in 'a'..'z' || t[0] in 'A'..'Z' || t == "`")) {
                val at = pinyinCaret!!.coerceIn(0, PinyinKeys.input().length)
                replacePinyin(at, at, t.lowercase())
                return
            }
            // Punctuation ends editing; the following key works on the complete composition.
            pinyinCaret = null
            keyboard.invalidate()
        }
        if (sink != null) {
            // a query: Chinese letters still go through Rime, whose words then join the query
            if (panel == Panel.LETTERS && isZh && isMain && t.length == 1 &&
                (t[0] in 'a'..'z' || (t == "'" && composing)) && rimeKey(t[0].code)) return
            finishComposing()
            typeInQuery(if (shiftable && shift.on) t.uppercase() else t)
            if (shiftable && shift == Shift.ONCE) { shift = Shift.OFF; autoShift = false; keyboard.invalidate() }
            return
        }
        if (panel == Panel.NUM) { numbers.typed(t); return }
        // Keep the preceding word's suggestions until rimeKey has taken its context.
        if (!isZh || panel != Panel.LETTERS) predictions = emptyList()
        editor.deletedRun.clear()
        if (isZh && panel == Panel.LETTERS) {
            if (isMain && t.length == 1 && (t[0] in 'a'..'z' || (t == "'" && composing))) {
                if (rimeKey(t[0].code)) return
                if (!RimeEngine.ready) { editor.type(t); return }
            }
            predictions = emptyList()
            if (composing && t == "@") {
                // the letters before @ were an address, not pinyin: they go in as typed
                val raw = PinyinKeys.input()
                PinyinKeys.clearComposition(); zh.reset(); flushRime()
                editor.type(raw + t)
                syncBar(); return
            }
            finishComposing()
            if (ellipsis(t)) { syncBar(); return }
            val half = punct.smartPunct(t)
            val made = pangu(half)
            editor.type(made)
            // a mark made half-width is not put back by backspace: deleted and typed again soon, it is the full one
            if (half == t) madeAuto(made, t)
            // 3, stays half-width before more digits; Chinese after it turns it back (3，好的)
            punct.typed(half, t)
            syncBar()
            return
        }
        val typed = if (shiftable && shift.on) t.uppercase() else t
        if (ellipsis(typed)) {
            autoSpaced = false
            updateAutoCap()
            if (panel == Panel.LETTERS) { suggestWords(); syncBar() }
            return
        }
        val wordChar = typed.isNotEmpty() && typed.all { WordPredictor.isWordChar(it) }
        val fix = if (!wordChar && typed.length == 1 && typed[0] in ",.!?;:)…\"") autocorrect() else null
        if (!wordChar) learnWordBefore()
        if (autoSpaced && typed.length == 1 && typed[0] in ",.!?;:)…" && editor.textBefore(1) == " ") {
            // a picked word put a space after itself: punctuation goes before that space
            editor.replaceBefore(1, if (typed[0] == ')') typed else "$typed ")
        } else pangu(typed).let { made -> editor.type(made); madeAuto(made, typed) }
        if (fix != null) corrected = Correction(fix.first, fix.second, typed)
        autoSpaced = false
        if (shiftable && shift == Shift.ONCE) { shift = Shift.OFF; autoShift = false; keyboard.invalidate() }
        updateAutoCap()
        if (panel == Panel.LETTERS) { suggestWords(); syncBar() }
    }

    /** 盘古之白, 双击句号, 数字后的半角标点. */
    internal val punct by lazy { Punctuation(editor, prefs) { wordsHere } }
    private fun pangu(t: String) = punct.pangu(t)

    /** 双击句号; true when the tap made an ellipsis. The next backspace takes the whole mark away, not back to two periods: 。。 is not what was wanted. */
    private fun ellipsis(t: String): Boolean {
        val made = punct.ellipsis(t) ?: return false
        corrected = Correction(made, "", "", isWord = false)
        return true
    }

    override fun onFunction(key: Key) {
        dropSelectionOffer(refresh = true)
        PinyinKeys.drainRelease()
        settleForget()
        if (retry != null) {
            if (key.fn == Fn.BACKSPACE) {
                val pending = retry
                retry = null
                if (pending != null && retryHere(pending)) pending.restore?.invoke()
            }
            syncBar()
            return
        }
        editingSentence?.let { edit ->
            if (key.fn == Fn.BACKSPACE && edit.typed.isNotEmpty()) {
                queryEdit(edit, edit.typed.dropLast(1)); return
            }
            if (key.fn == Fn.SPACE) { if (edit.choices.isNotEmpty()) onCandidate(-1); return }
            if (stopRevising() && key.fn == Fn.BACKSPACE) return
        }
        if (draft != null) {
            if (key.fn == Fn.BACKSPACE) { draft = draft?.previous; syncBar(); return }
            commitDraft()
            if (key.fn == Fn.SPACE || retry != null) return
        }
        punct.interruptPeriod()
        if (built) bar.dismissUndo()
        // what is known of the field serves this key too, unless it may be out of date
        editor.nextKey()
        dropGreeting()
        when (key.fn) {
            Fn.BACKSPACE -> {
                predictions = emptyList()
                when {
                    panel == Panel.CANDIDATES && picker.back() -> candidates.sync()
                    pinyinEdit && composing -> deletePinyinLetter()
                    composing -> rimeKey(RimeBridge.XK_BackSpace)
                    sink != null -> { queryBack(); syncBar() }
                    revertCorrection() -> {}
                    else -> {
                        punct.deleting()
                        learning.deleting { n -> editor.textBefore(n) }
                        editor.deleteBackward()
                        updateAutoCap()
                        suggestAfterDelete()
                        if (panel == Panel.NUM) numbers.showMoneyChip()
                        syncBar()
                    }
                }
            }
            Fn.SPACE -> {
                if (pinyinEdit && composing) { togglePinyinSeparator(); return }
                if (composing) { if (!acceptPromoted()) rimeKey(RimeBridge.XK_space); return }
                if (sink != null) { queryType(" "); syncBar(); return }
                predictions = emptyList()
                val fix = autocorrect()
                learnWordBefore()
                autoSpaced = false
                val now = SystemClock.uptimeMillis()
                // 双击空格: a full stop after a word
                if (wordsHere && prefs.doubleSpacePeriod && !isZh && panel == Panel.LETTERS &&
                    lastSpaceAt != 0L && now - lastSpaceAt < 600 &&
                    editor.textBefore(2).let { it.length == 2 && it[1] == ' ' && it[0].isLetterOrDigit() }) {
                    editor.replaceBefore(1, ". ")
                    corrected = Correction(". ", "  ", "", isWord = false)
                } else {
                    editor.type(" ")
                    corrected = fix?.let { Correction(it.first, it.second, " ") }
                }
                lastSpaceAt = now
                updateAutoCap()
                suggestWords()
                syncBar()
            }
            Fn.ENTER -> when {
                composing && pinyinEdit -> onEditDone()
                composing && sink == Sink.TRANSLATE -> finishComposing()
                composing -> rimeKey(RimeBridge.XK_Return)
                sink == Sink.TRANSLATE -> translate.enter()
                sink == Sink.EMOJI -> searchResults.firstOrNull()?.let { emoji.type(it) }
                else -> {
                    // 发送: 小K jumps for the message that went out
                    if (Fields.sends(currentInputEditorInfo)) {
                        SharkLife.sent(SystemClock.uptimeMillis())
                        keyboard.sharkChanged()
                        bar.invalidate()
                    }
                    predictions = emptyList()
                    editor.performEnter()
                    updateAutoCap()
                    syncBar()
                }
            }
            Fn.SHIFT -> {
                val now = SystemClock.uptimeMillis()
                shift = shift.tapped(quick = now - lastShiftTap < 350)
                autoShift = false
                lastShiftTap = now
                keyboard.invalidate()
            }
            Fn.LANGUAGE -> switchLanguage(1)
            Fn.VOICE -> onTool(Tool.MIC)
            Fn.SYMBOLS -> {
                finishComposing()
                // back to the symbols if they were used a moment ago, otherwise the number keyboard
                showPanel(if (symbols.recentlyUsed()) Panel.SYMBOLS else if (sink != null) Panel.NUM else numbers.panel())
            }
            Fn.SCI -> { prefs.put(Prefs.NUM_MODE, "sci"); showPanel(Panel.MATH) }
            Fn.SIMPLE -> { prefs.put(Prefs.NUM_MODE, "simple"); showPanel(Panel.NUM) }
            Fn.NUM -> showPanel(if (sink != null) Panel.NUM else numbers.panel())
            Fn.MORE_SYMBOLS -> showPanel(Panel.SYMBOLS)
            Fn.MATH -> { finishComposing(); showPanel(Panel.MATH) }
            Fn.ABC -> { editor.selectMode = false; showPanel(Panel.LETTERS) }
            Fn.COLLAPSE -> { closeChoices(); showPanel(Panel.LETTERS) }
            Fn.REINPUT -> { PinyinKeys.clearComposition(); flushRime(); showPanel(Panel.LETTERS) }
            Fn.UNDO -> undo()
            Fn.LOCK -> symbols.toggleLock()
            // on a layout of one's own 最近 may stand among the letters: the panel opens on it
            Fn.FIND -> emoji.startSearch()
            Fn.RECENT -> { if (panel != Panel.EMOJI) showPanel(Panel.EMOJI); emoji.showRecent() }
            Fn.SELECT_ALL -> { editor.selectAll(); leaveTypingPosition() }
            Fn.COPY, Fn.CUT, Fn.PASTE -> clipboardAction(key.fn)
            Fn.NEXT_SLOT -> editor.nextSlot()
            else -> key.fn?.let { if (it.movesCaret) caretAction(it) }
        }
    }

    override fun longOptions(key: Key): List<Output> = longOptionRows(key).flatten()

    /** 长按选项: a function key's own list, or what [LetterKeys.longOptionRows] offers for a key that types. */
    override fun longOptionRows(key: Key): List<List<Output>> {
        key.fn?.let {
            val options = fnOptions(it, key)
            if (it == Fn.LANGUAGE || it == Fn.VOICE)
                return listOf(options.dropLast(2), options.takeLast(2))
            return listOf(options)
        }
        return letterKeys.longOptionRows(key, panel, shift, curLang) { lettersRows() }
    }

    private fun fnOptions(fn: Fn, key: Key): List<Output> = when (fn) {
        Fn.LANGUAGE, Fn.VOICE -> (prefs.languages + listOf("zh", "en", "ru")).distinct().map {
            val label = layout(it).label
            Output(if (it in prefs.languages) label else "$label·临时", "§lang:$it")
        } +
            listOf(Output("切换输入法", "§picker"), Output("设置", "§settings"))
        Fn.SYMBOLS -> listOf(Output("数字", "§num"), Output("符号", "§sym"), Output("学术键盘", "§sci"), Output("文字编辑", "§cursor"), Output("剪贴板", "§clip"))
        Fn.MORE_SYMBOLS -> listOf(Output("全部符号", "§sym"), Output("数学", "§math"))
        Fn.SCI -> listOf(Output("全部符号", "§sym"))
        // what a tap does not do is what holding is for: a new line where 回车 sends, 发送 where it starts one
        Fn.ENTER -> if (sink == Sink.TRANSLATE) listOf(Output("换行", "§newline"), Output(translate.enterLabel(), "§action"))
            else editor.fieldAction().let { a -> if (a == EnterAction.NEWLINE) emptyList() else listOf(Output("换行", "§newline"), Output(editor.actionLabel() ?: a.said, "§action")) }
        Fn.SHIFT -> listOf(Output("大写锁定", "§caps"))
        else -> key.long.map { Output(it.label, "§" + it.text) }
    }

    override fun onOption(key: Key, option: Output) {
        editor.nextKey()
        val t = option.text
        if (!t.startsWith("§")) { onOutput(key, option); return }
        when {
            t.startsWith("§lang:") -> setLanguage(t.removePrefix("§lang:"))
            t == "§picker" -> (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
            t == "§settings" -> openSettings()
            t == "§num" -> onFunction(Key(fn = Fn.SIMPLE))
            t == "§sym" || t == "§全部符号" -> showPanel(Panel.SYMBOLS)
            t == "§sci" -> onFunction(Key(fn = Fn.SCI))
            t == "§math" || t == "§数学" -> showPanel(Panel.MATH)
            t == "§cursor" -> showPanel(Panel.CURSOR)
            t == "§clip" -> showPanel(Panel.CLIPBOARD)
            t == "§newline" -> { finishComposing(); if (!typeInQuery("\n")) editor.type("\n", pairable = false) }
            t == "§action" -> if (sink != null) onFunction(Key(fn = Fn.ENTER)) else {
                finishComposing()
                editor.performFieldAction()
                updateAutoCap()
                syncBar()
            }
            t == "§caps" -> { shift = Shift.LOCKED; keyboard.invalidate() }
        }
    }

    override fun onCursorMove(dx: Int, dy: Int) {
        dropRetry()
        if (pinyinEdit && composing) {
            onEditCaret((pinyinCaret!! + dx).coerceIn(0, PinyinKeys.input().length))
            return
        }
        if (sink != null) {
            var at = if (queryCaret >= 0) queryCaret else query.length
            val before = at
            repeat(abs(dx)) {
                if (dx < 0 && at > 0) at = query.offsetByCodePoints(at, -1)
                if (dx > 0 && at < query.length) at = query.offsetByCodePoints(at, 1)
            }
            if (at != before) { queryCaret = at; haptics.play(HapticEvent.CURSOR); syncBar() }
            return
        }
        editor.nextKey()
        var moved = false
        repeat(abs(dx)) { moved = editor.caretStep(if (dx < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT) || moved }
        repeat(abs(dy)) { moved = editor.caretStep(if (dy < 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN) || moved }
        if (moved) {
            leaveTypingPosition()
            haptics.play(HapticEvent.CURSOR)
        }
    }

    override fun onCursorMode(active: Boolean) {
        if (active) { if (!pinyinEdit) finishComposing(); haptics.play(HapticEvent.GESTURE) }
    }

    override fun onSwitchLanguage(direction: Int): String? {
        // 数字和符号之间左右滑空格切换, not the language
        if (panel == Panel.NUM) { showPanel(Panel.SYMBOLS); return null }
        if (panel == Panel.SYMBOLS) { showPanel(numbers.panel()); return null }
        switchLanguage(direction)
        return layout(curLang).label
    }

    private fun switchLanguage(direction: Int) {
        val langs = prefs.languages
        if (curLang !in langs && langs.isNotEmpty()) {
            setLanguage(lang.takeIf { it in langs } ?: langs.first(), direction)
            return
        }
        if (langs.size < 2) return
        val i = langs.indexOf(curLang).coerceAtLeast(0)
        setLanguage(langs[(i + direction + langs.size) % langs.size], direction)
    }

    /** [direction] is where the new language comes from (the swipe's or the globe key's); 0 for none. */
    private fun setLanguage(id: String, direction: Int = 0) {
        finishComposing()
        val temporary = id !in prefs.languages
        tempLang = id.takeIf { temporary }
        if (!temporary) lang = id
        resetAutoEdits()
        shift = Shift.OFF; autoShift = false
        predictions = emptyList()
        if (!temporary && learnHere && prefs.perAppLanguage)
            currentInputEditorInfo?.packageName?.let { prefs.setAppLanguage(it, id) }
        if (panel != Panel.LETTERS) showPanel(Panel.LETTERS) else {
            keyboard.setRows(lettersRows(), slide = if (direction < 0) -1 else 1)
            syncBar()
        }
        updateAutoCap()
    }

    override fun onBackspaceRepeat() {
        if (retry != null || draft != null || editingSentence != null) return
        editor.nextKey()
        // it buzzes for what it deletes: once the field is empty, a held key goes quiet
        val deleted = when {
            pinyinEdit && composing -> deletePinyinLetter()
            composing -> rimeKey(RimeBridge.XK_BackSpace)
            sink != null -> queryBack().also { if (it) syncBar() }
            else -> {
                if (predictions.isNotEmpty()) {
                    predictions = emptyList()
                    syncBar()
                }
                learning.deleting { editor.textBefore(it) }
                editor.deleteBackward()
            }
        }
        if (deleted) haptics.play(HapticEvent.REPEAT)
    }

    override fun onBackspaceGesture(action: BackspaceSwipe) = when (action) {
        BackspaceSwipe.CLEAR -> clearAll()
        BackspaceSwipe.UNDO -> undo()
    }

    override fun onRelease() = PinyinKeys.lift()

    override fun onPress(key: Key) {
        if (RimeEngine.ready && isZh && editingSentence == null) RimeBridge.interruptQueries()
        if (key.main?.text?.singleOrNull()?.let { it in 'a'..'z' } != true) PinyinKeys.drainRelease()
        cancelTouchSentence()
        settleForget()
        if (built) bar.dismissUndo()
        val letter = key.main?.text?.singleOrNull()
        if (letter != null && letter in 'a'..'z' && panel == Panel.LETTERS && sink == null && learnHere &&
            !privateInput && !SharkLife.saver && !pinyinEdit && !toneFiltering && editingSentence == null &&
            retry == null && isZh && RimeEngine.ready && !PinyinKeys.releasing && draft == null) {
            val raw = PinyinKeys.input()
            val context = if (raw.isEmpty()) {
                touchPath.clear()
                editor.nextKey()
                zhContext()
            } else null
            PinyinKeys.prepare(letter, CANDIDATES_ON_BAR, path(raw, letter, landing()), context)
        }
        // 小K feels the keys: quick typing, a run of deletes
        val now = SystemClock.uptimeMillis()
        if (key.fn == Fn.BACKSPACE) SharkLife.delete(now) else SharkLife.key(now)
        if (key.fn == Fn.BACKSPACE || key.fn == null) keyboard.sharkChanged()
        haptics.play(when (key.fn) {
            null -> HapticEvent.LETTER
            Fn.SPACE -> HapticEvent.SPACE
            Fn.BACKSPACE -> HapticEvent.BACKSPACE
            Fn.ENTER -> HapticEvent.ENTER
            else -> HapticEvent.FUNCTION
        })
        haptics.click(key.fn)
    }

    // ---- the back key: a layer closes before the keyboard does ----

    private var backTaken = false

    /** What the back key closes first, if anything is open over the letters; true when it closed something. */
    private fun backOneLayer(): Boolean {
        if (dropSelectionOffer(refresh = true)) return true
        if (stopRevising()) return true
        if (!built || !isInputViewShown) return false
        if (overlay.sticky) { overlay.dismissSticky(); return true }
        if (pinyinEdit && composing) { onEditDone(); return true }
        if (sink == Sink.TRANSLATE && translate.back()) return true
        if (panel == Panel.CANDIDATES && picker.open) { picker.close(); candidates.sync(); return true }
        if (sink != null && panel != Panel.LETTERS) {
            if (panel == Panel.CANDIDATES) closeChoices()
            showPanel(Panel.LETTERS); return true
        }
        if (sink != null) { closeSink(); return true }
        if (panel == Panel.VOICE && voice.dismissPicker()) return true

        if (panel in BACK_CLOSES) {
            if (panel == Panel.CANDIDATES) closeChoices()
            closeTool(); return true
        }
        return false
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.repeatCount == 0 && backOneLayer()) { backTaken = true; return true }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && backTaken) { backTaken = false; return true }
        return super.onKeyUp(keyCode, event)
    }

    // ---- the bar's listener -------------------------------------------------------------

    override fun onTool(tool: Tool) {
        if (retry != null) { syncBar(); return }
        if (built) bar.dismissUndo()
        val target = panelOf(tool)
        // a second tap on the same button closes its panel (or its query)
        if (target != null && panel == target && sink == null) { closeTool(); return }
        // …the same for the lit button of an open strip: ✦ closes 改写 and 聊天 as 译 closes 翻译
        if (sink != null && tool == bar.activeTool && tool != Tool.TRANSLATE) { closeSink(); return }
        when (tool) {
            Tool.MATH -> { finishComposing(); showPanel(if (panel == Panel.MATH) Panel.LETTERS else Panel.MATH) }
            Tool.UNDO -> undo()
            Tool.SETTINGS -> openSettings()
            Tool.TRANSLATE ->
                if (sink == Sink.TRANSLATE && translate.mode == "translate") closeSink()
                else if (sink == Sink.TRANSLATE) translate.switchTo("translate")
                else openStrip("translate")
            Tool.AI, Tool.EMOJI, Tool.MIC, Tool.CURSOR, Tool.CLIPBOARD, Tool.SYMBOLS, Tool.QUICK ->
                if (target != null) showPanel(target)
        }
    }

    override fun onCandidate(index: Int) {
        if (retry != null) return
        selectedOffer?.let { offer ->
            val choice = offer.choices.getOrNull(-1-index) ?: return
            dropSelectionOffer()
            if (canOfferSelection() && offer.connection === currentInputConnection &&
                editor.replaceSelection(offer.text, choice, offer.start, offer.end)) {
                editor.refreshSelection()
                syncBar()
                offerToolUndo("已替换「" + offer.text + "」")
            } else {
                syncBar()
                notice("选区已变或输入框未接收，已保留原文")
            }
            return
        }
        if (PinyinKeys.releasing) {
            val held = bar.target(index)
            PinyinKeys.drainRelease()
            val current = held?.let { bar.resolve(it) } ?: return
            onCandidate(current)
            return
        }
        editingSentence?.let { edit ->
            if (index >= 0 || !composing || privateInput || sink != null || panel != Panel.LETTERS) return
            val updated = edit.apply(-1 - index, PinyinKeys.generation()) ?: return
            editingSentence = null
            draft = updated.after(draft)
            syncBar()
            return
        }
        if (draft != null) { if (index == 0) commitDraft(); return }
        // what is known of the field serves this key too, unless it may be out of date
        editor.nextKey()
        if (index < 0 && sink == Sink.EMOJI && !composing) { searchResults.getOrNull(-1 - index)?.let { emoji.type(it) }; return }
        if (index < 0 && cloudShown.isNotEmpty()) {
            val word = shownPrediction(-1 - index) ?: return
            if (word in cloudShown) { pickCloud(word); return }
            cloudShown = emptyList()
            onCandidate(-1 - predictions.indexOf(word))
            return
        }
        if (index < 0 && !isZh) { pickWord(-1 - index); return }
        if (index < 0) {
            // an association: commit it and suggest what follows
            val word = predictions.getOrNull(-1 - index) ?: return
            val run = editor.deletedRun.toList()
            // 联想记忆: an association picked is what this person writes after this
            val before = if (useMemory) editor.textBefore(ZhMemory.MAX_CTX) else ""
            deliverCandidate {
                if (!editor.tryType(pangu(word), syllables = run.takeIf { it.size == word.count { c -> isCjk(c) } }))
                    return@deliverCandidate false
                if (useMemory) learning.committed("", word, before = before, selected = true)
                predictions = zhSuggestions(fallback = word)
                askAfterCommit()
                predictionLabel = ""
                true
            }
            syncBar()
            return
        }
        // the bar's second word may be the AI's reading of the whole pinyin
        val r = barToRime(index) ?: return commitAiCandidate()
        pickZh(r)
    }

    /** Picks Rime's candidate at [index] of what is shown (the grid's numbering, the bar's without AI). */
    private fun pickZh(index: Int) {
        if (!RimeEngine.ready) return
        localMenu.mixed(index, PinyinKeys.input())?.let {
            flushRime(mixed = it)
            return
        }
        zh.track(PinyinKeys.preedit())
        explicitChoice = index > 0 || localMenu.original(index) > 0
        try {
            val match = localMenu.corrected(index, PinyinKeys.input())
            if (match != null) {
                flushRime(match)
            } else {
                val origin = rimeIndex(index)
                if (origin >= 0) {
                    val raw = PinyinKeys.input()
                    if (PinyinKeys.selectCandidateGlobal(origin)) flushRime(previousCode = raw)
                }
            }
        } finally { explicitChoice = false }
    }

    // ---- 俄语联想 ----------------------------------------------------------------------------

    /** The word predictor for the language in use, when it has one and it makes sense here. */
    private fun words(token: String): WordPredictor? {
        if (isZh || !prefs.wordPredict || !wordsHere || curLang !in WordPredictor.LANGS) return null
        val language = if (token.isEmpty()) curLang else WordPredictor.languageOf(token) ?: return null
        if (language != curLang && language !in prefs.languages) return null
        return wordTables.get(language).also { it.personal = learnHere && prefs.wordLearn && !prefs.incognito }
    }

    /** One callback after a cold table load, even if several keys arrived
     * while it was loading. Never capture the editor's text on the worker. */
    private fun afterTableLoad(table: WordPredictor) {
        if (table === waitingForTable) return
        waitingForTable = table
        Background.load({ table.ready }) { ready ->
            if (waitingForTable !== table) return@load
            waitingForTable = null
            if (!ready || !previewWindowActive || !wordsHere || panel != Panel.LETTERS ||
                sink != null || isZh || editor.hasSelection || predictions.isNotEmpty()) return@load
            editor.nextKey()
            suggestWords()
            if (predictions.isNotEmpty()) syncBar()
        }
    }

    /** Completions of the word being typed, or after a space what may come next. */
    private fun suggestWords() {
        if (panel != Panel.LETTERS || sink != null || isZh) return
        predictions = emptyList()
        revertChip = false
        if (!prefs.wordPredict || !wordsHere) return
        val before = editor.textBefore(64)
        val (typed, ctx) = WordPredictor.split(before)
        if (!WordPredictor.standalone(before, typed)) return
        val p = words(typed.ifEmpty { ctx.lastOrNull().orEmpty() }) ?: return
        if (!p.ready && typed.isNotEmpty()) {
            afterTableLoad(p)
            return
        }
        predictions = when {
            typed.isNotEmpty() -> p.complete(typed, ctx)
            // after any space in text (a word, a comma, a sentence end, Chinese before it): what may come next
            before.endsWith(" ") && before.isNotBlank() -> p.following(ctx, capital = WordPredictor.sentenceStart(before))
            else -> emptyList()
        }
        predictionLabel = ""
        // right after a correction the word as it was typed comes first, marked 原: a tap puts it back
        revertChip = corrected?.takeIf { it.isWord && before.endsWith(it.word + it.sep) }?.let { c ->
            predictions = listOf(c.original) + predictions.filter { it != c.original }
            true
        } ?: false
        if (predictions.isEmpty() && typed.length >= 4 && p.ready && prefs.layoutRescue &&
            !editor.hasSelection && p.lang == curLang && curLang in prefs.languages) {
            val mapped = LayoutRescue.map(typed) ?: return
            val other = words(mapped) ?: return
            if (!other.ready) {
                afterTableLoad(other)
                return
            }
            val replacement = other.layoutWord(mapped) ?: return
            predictions = listOf(replacement)
            layoutOriginal = typed
        }
    }
    private var revertChip = false

    /**
     * 自动纠错: the word right before the caret (just finished, a space or punctuation comes next)
     * is corrected when it is an obvious slip. Returns (correction, what was typed), or null.
     */
    private fun autocorrect(): Pair<String, String>? {
        if (!prefs.wordAutocorrect || panel != Panel.LETTERS || sink != null || editor.secret) return null
        if (isZh || !wordsHere || !prefs.wordPredict) return null
        val before = editor.textBefore(64)
        val (typed, ctx) = WordPredictor.split(before)
        if (typed.isEmpty() || !WordPredictor.standalone(before, typed)) return null
        val p = words(typed) ?: return null
        val fix = p.correction(typed, WordPredictor.sentenceStart(before.dropLast(typed.length)), ctx) ?: return null
        if (!editor.replaceBefore(typed.length, fix, expected = typed)) return null
        return fix to typed
    }

    /** Backspace right after a correction puts the word back as typed (and it is kept from then on). */
    private fun revertCorrection(): Boolean {
        val c = corrected ?: return false
        corrected = null
        val tail = c.word + c.sep
        if (!editor.replaceBefore(tail.length, c.original, expected = tail)) return false
        if (c.isWord) words(c.original)?.keep(c.original, learn = learnHere && prefs.wordLearn)
        updateAutoCap(); suggestWords(); syncBar()
        return true
    }

    /** The word right before the caret is finished (a space or punctuation follows): learn it. */
    private fun learnWordBefore() {
        if (isZh || panel != Panel.LETTERS || !wordsHere) return
        val before = editor.textBefore(64)
        val (typed, ctx) = WordPredictor.split(before)
        if (typed.isEmpty() || !WordPredictor.standalone(before, typed) || WordPredictor.languageOf(typed) == null) return
        // 打字数据's word cloud: the letters were counted one by one, the word is counted here
        editor.countWord(typed)
        if (!learnHere || !prefs.wordLearn) return
        val p = words(typed) ?: return
        if (typed.length >= 2) p.learn(ctx, typed, sentenceStart = WordPredictor.sentenceStart(before.dropLast(typed.length)))
    }

    /** A suggestion was tapped: it replaces the letters typed so far, followed by a space. */
    private fun pickWord(i: Int) {
        if (i == 0 && revertChip && corrected != null) {
            // 原: back to the word as typed, the space or punctuation after it kept
            val c = corrected ?: return
            corrected = null; revertChip = false
            val tail = c.word + c.sep
            if (editor.replaceBefore(tail.length, c.original + c.sep, expected = tail))
                words(c.original)?.keep(c.original, learn = learnHere && prefs.wordLearn)
            suggestWords(); syncBar()
            return
        }
        val word = predictions.getOrNull(i) ?: return
        val p = words(word) ?: return
        val before = editor.textBefore(64)
        val (typed, ctx) = WordPredictor.split(before)
        val swap = layoutOriginal
        if (!WordPredictor.standalone(before, typed) || editor.hasSelection) return
        if (swap != null) {
            if (typed != swap || !prefs.layoutRescue || editor.textAfter(1).firstOrNull()?.let {
                    it.isLetterOrDigit() || it in "_@/"
                } == true) return
        } else if (typed.isNotEmpty() && !word.startsWith(typed, ignoreCase = true)) return
        if (!editor.replaceBefore(typed.length, "$word ", expected = typed)) return
        corrected = swap?.let { Correction(word, it, " ", isWord = false) }
        editor.countWord(word)
        autoSpaced = true
        if (learnHere && prefs.wordLearn) p.learn(ctx, word, sentenceStart = WordPredictor.sentenceStart(before.dropLast(typed.length)))
        updateAutoCap()
        predictions = p.following(ctx + word, capital = false)
        predictionLabel = ""
        syncBar()
    }

    // ---- 逐字选 ------------------------------------------------------------------------------

    private class SelectionOffer(val connection: android.view.inputmethod.InputConnection, val start: Int,
        val end: Int, val text: String, val choices: List<String>)
    private var selectedOffer: SelectionOffer? = null
    @Volatile private var selectionTicket = 0L
    private var selectionJob: Runnable? = null

    private fun dropSelectionOffer(refresh: Boolean = false): Boolean {
        selectionTicket++
        selectionJob?.let(handler::removeCallbacks)
        selectionJob = null
        if (selectedOffer == null) return false
        selectedOffer = null
        if (built) bar.cancelCandidateTouch()
        if (refresh) syncBar()
        return true
    }

    private fun canOfferSelection() = built && RimeEngine.ready && panel == Panel.LETTERS &&
        isZh && learnHere && !privateInput && !editor.secret && !prefs.pinyinMode &&
        !prefs.zhTraditional && sink == null && !composing && !editor.composingInField &&
        editor.hasSelection && editingSentence == null && retry == null

    private fun suggestSelection() {
        dropSelectionOffer(refresh = true)
        if (!editor.hasSelection || !canOfferSelection()) return
        val start = minOf(editor.selStart, editor.selEnd)
        val end = maxOf(editor.selStart, editor.selEnd)
        if (start < 0 || end-start !in 1..8) return
        val ticket = selectionTicket
        val conn = currentInputConnection ?: return
        fun valid() = selectionTicket == ticket && currentInputConnection === conn &&
            canOfferSelection() && editor.selection() == (start to end)
        val job = Runnable {
            selectionJob = null
            if (!valid()) return@Runnable
            val selected = editor.selectedText() ?: return@Runnable
            if (selected.length != end-start || !selected.all(::isCjk)) return@Runnable
            val before = editor.textBefore(8).takeLastWhile(::isCjk)
            val after = editor.textAfter(5).takeWhile(::isCjk)
            val model = if (prefs.zhSentence && !SharkLife.saver) weights.model else null
            val tones = zh.tones
            RimeEngine.whenReady {
                if (ticket != selectionTicket) return@whenReady
                val proposed = SelectionWords.choices(selected, tones) { code ->
                    if (ticket == selectionTicket) RimeBridge.query(code, 36).toList() else emptyList()
                }
                val sorted = if (model == null || proposed.size < 2) proposed else
                    proposed.withIndex().sortedByDescending { (i, word) ->
                        model.gain(before, selected + after, word + after).coerceIn(-3f, 3f) - .35f*i
                    }.map { it.value }
                handler.post {
                    if (!valid() || selected != editor.selectedText()) return@post
                    val predicted = if (useMemory && before.isNotEmpty() && prefs.zhPredict)
                        zhMemory.suggest(before, 6).filter { it.length in 1..8 && it.all(::isCjk) } else emptyList()
                    val words = (predicted.filter { it in sorted } + sorted.take(6) +
                        predicted.filter { it.length == selected.length && it.zip(selected).any { (x,y) -> x == y } } +
                        sorted).distinct().filterNot { it == selected || Muted.has(this, it) }
                    if (words.isEmpty()) return@post
                    clearOnlineSuggestions()
                    selectedOffer = SelectionOffer(conn, start, end, selected, words)
                    syncBar()
                }
            }
        }
        selectionJob = job
        handler.postDelayed(job, 120L)
    }

    private var editingSentence: SentenceEdit? = null
    private var draft: SentenceEdit.Draft? = null

    private fun commitDraft(): Boolean {
        val d = draft ?: return false
        draft = null
        editingSentence = null
        if (!composing || d.generation != PinyinKeys.generation() || privateInput || sink != null ||
            panel != Panel.LETTERS || !wordsHere) { syncBar(); return true }
        editor.nextKey()
        explicitChoice = true
        try {
            flushRime(RescueIndex.Match(d.word, d.sounds), savedDraft = d)
        } finally { explicitChoice = false }
        return true
    }

    @Volatile private var editRevision = 0L
    private fun queryEdit(edit: SentenceEdit, code: String) {
        val rev = ++editRevision
        edit.type(code)
        syncBar()
        val spelling = code.ifEmpty { edit.sounds.joinToString("") }
        val menu = if (code.isEmpty()) PinyinKeys.menu(CANDIDATES_ON_BAR).texts else emptyList()
        val tones = zh.tones
        RimeEngine.whenReady {
            if (editRevision != rev || RimeBridge.generation() != edit.generation) return@whenReady
            val local = RimeBridge.query(spelling, 64).toList().filterNot { Muted.has(this, it) }
            val options = if (code.isNotEmpty()) edit.resolve(code, local, tones) else emptyMap()
            handler.post {
                if (editRevision != rev || editingSentence !== edit || !RimeEngine.ready ||
                    PinyinKeys.generation() != edit.generation) return@post
                if (code.isNotEmpty()) edit.offer(options)
                else {
                    val chars = if (edit.range.first == edit.range.last) syllableChars.of(spelling) else emptyList()
                    edit.fill(menu, local + chars.filterNot { Muted.has(this, it) }, tones)
                }
                syncBar()
            }
        }
    }

    private fun revision(word: String, range: IntRange): SentenceEdit? {
        val d = draft
        val gen = PinyinKeys.generation()
        if (d != null) {
            if (d.generation != gen || d.word != word) return null
            return SentenceEdit.start(gen, d.sounds.joinToString(""), d.sounds.joinToString(" "), word, range, zh.tones)
        }
        if (word !in PinyinKeys.menu(CANDIDATES_ON_BAR).texts) return null
        return SentenceEdit.start(gen, PinyinKeys.input(), PinyinKeys.preedit(), word, range, zh.tones)
    }

    override fun canRevise(word: String): Boolean {
        if (panel != Panel.LETTERS || !composing || sink != null || pinyinEdit || toneFiltering ||
            prefs.zhTraditional || prefs.pinyinMode || !wordsHere || privateInput || word.length !in 2..64) return false
        return revision(word, 0..0) != null
    }

    override fun onRevise(word: String, from: Int, to: Int) {
        if (!canRevise(word)) return
        val edit = revision(word, from..to) ?: return
        clearOnlineSuggestions()
        editingSentence = edit
        queryEdit(edit, "")
    }

    private fun stopRevising(): Boolean {
        if (editingSentence == null && draft == null) return false
        if (editingSentence == null) draft = null
        editingSentence = null
        syncBar()
        return true
    }

    private val syllableChars by lazy { SyllableChars(applicationContext) }
    private val picker by lazy { CharPicker(syllableChars, zh.tones).also { it.convert = ::traditional } }

    /** What was narrowed or half put together in the opened candidates is let go with them. */
    private fun closeChoices() { toneFilter.reset(); picker.close() }

    /** The word as its slots have it takes the place of the pinyin, after what was chosen before it, and is learned like any other. */
    private fun commitPicked() {
        val pre = PinyinKeys.preedit()
        zh.track(pre)
        val word = pre.substring(0, Preedit.typedFrom(pre)) + picker.word()
        val syllables = zh.syllables()
        closeChoices()
        explicitChoice = true; madeByHand = true
        try {
            PinyinKeys.clearComposition()
            flushRime(RescueIndex.Match(word, syllables))
        } finally { explicitChoice = false; madeByHand = false }
    }

    /** The characters of 字表 as 繁体 has them, while it is what is typed. */
    private fun traditional(chars: List<String>): List<String> {
        if (!prefs.zhTraditional || chars.isEmpty()) return chars
        return Opencc.traditional(this, chars.joinToString("\n")).split("\n").takeIf { it.size == chars.size } ?: chars
    }

    // ---- 听写 ----

    override val voiceMemory get() = if (useMemory) voiceWords else null

    override fun readings(c: Char) = zh.tones.readings(c)

    override fun soundsLike(c: Char): List<Char> {
        syllableChars.load()
        // by how common they are, those in another tone set back
        val far = HashMap<String, Int>()
        zh.tones.readings(c).forEachIndexed { n, reading ->
            val (syllable, tone) = zh.tones.split(reading)
            syllableChars.of(syllable).take(80).forEachIndexed { i, s ->
                val back = 4 * n + if (tone in zh.tones.tonesOf(s[0], syllable)) i else 2 * i + 3
                far[s] = minOf(far[s] ?: Int.MAX_VALUE, back)
            }
        }
        return traditional(far.entries.sortedBy { it.value }.map { it.key }.take(24)).mapNotNull { it.singleOrNull() }.distinct() - c
    }

    /** What dictation learns is kept in 简体. */
    private fun simplified(t: String) = if (prefs.zhTraditional) Opencc.simplified(this, t) else t

    /** The phrases the person put into 自定义词库 (names, mostly; not those it comes with), whenever they changed. */
    private fun ownPhrases(): () -> List<String>? {
        var seen = -1L
        return {
            val file = RimeEngine.customPhraseFile(this)
            val at = if (file.isFile) file.lastModified() else 0L
            if (at == seen) null else runCatching {
                fun words(lines: Sequence<String>) = lines.filter { it.isNotEmpty() && it[0] != '#' }.mapTo(HashSet()) { it.substringBefore('\t') }
                val shipped = assets.open("rime/custom_phrase.txt").bufferedReader().useLines { words(it) }
                val now = if (at == 0L) emptyList() else file.bufferedReader().useLines { words(it) }.filter { it !in shipped }
                seen = at
                now
            }.getOrNull()
        }
    }

    // ---- 声调筛选 ----------------------------------------------------------------------------

    private val toneFilter by lazy { ToneFilter(zh.tones) }
    private val toneFiltering get() = toneFilter.filtering
    private fun rimeIndex(i: Int) = toneFilter.rimeIndex(localMenu.original(i))

    private fun onToneFilter(tone: Int) {
        if (!toneFilter.pick(tone)) return
        syncBar()
        if (panel == Panel.CANDIDATES) showPanel(Panel.CANDIDATES)
    }

    /** Up to [n] candidates with their comments, narrowed by the tones picked; [opened]: for the grid, not only the bar. */
    private fun zhCandidates(n: Int, opened: Boolean = false): Pair<List<String>, List<String>> {
        val page = toneFilter.candidates(n, TONE_POOL)
        if (toneFiltering || pinyinEdit || sink != null || !wordsHere || prefs.zhTraditional || prefs.pinyinMode) {
            localMenu.clear()
            return page
        }
        val sentence = prefs.zhSentence
        return localMenu.arrange(PinyinKeys.generation(), PinyinKeys.input(), PinyinKeys.preedit(), page,
            recover = prefs.zhCorrection, allowPersonal = useMemory,
            model = if (sentence && !SharkLife.saver) weights.model else null,
            personal = if (sentence && useMemory) personalLm else null, allowFirst = prefs.zhSentenceFirst,
            mixed = if (prefs.zhMixed) mixedLexicon else null, english = mixedEnglish, russian = mixedRussian, opened = opened)
    }

    /** A 云联想 continuation taken: typed after the text, then what may follow it. */
    private fun pickCloud(phrase: String) {
        cloudShown = emptyList()
        val before = editor.textBefore(1)
        val latin = phrase.firstOrNull()?.let { WordPredictor.isWordChar(it) } == true
        // words in Russian or English: a space before when the last word is not yet closed, and after
        val text = when {
            latin && before.isNotEmpty() && WordPredictor.isWordChar(before[0]) -> " $phrase "
            latin -> "$phrase "
            else -> pangu(phrase)
        }
        deliverCandidate {
            if (!editor.tryType(text, pairable = false, source = TypingStats.Source.AI)) return@deliverCandidate false
            autoSpaced = latin
            predictionLabel = ""
            predictions = if (isZh) zhSuggestions() else { suggestWords(); predictions }
            askAfterCommit()
            updateAutoCap()
            true
        }
        syncBar()
    }

    /** AI 候选 taken: it replaces the whole pinyin. */
    private fun commitAiCandidate() {
        val text = aiCand.answerFor(PinyinKeys.input()) ?: return
        PinyinKeys.clearComposition()
        zh.reset()
        aiCand.clear(); aiShown = false
        if (typeInQuery(text)) return
        deliverCandidate {
            if (!editor.tryType(pangu(text), pairable = false, source = TypingStats.Source.AI)) return@deliverCandidate false
            predictions = zhSuggestions()
            askAfterCommit()
            predictionLabel = ""
            true
        }
        syncBar()
    }

    /** The candidate of Rime's at the bar's [index] (the AI 候选 shifts the rest by one), or null for the AI 候选 itself. */
    private fun barToRime(index: Int): Int? = when {
        !aiShown || index < AI_SLOT -> index
        index == AI_SLOT -> null
        else -> index - 1
    }

    override fun candidateOptions(index: Int): List<Output> =
        if (selectedOffer != null || editingSentence != null || draft != null) emptyList() else if (index < 0) predictionOptions(-1 - index) else barToRime(index)?.let { zhOptions(it) }.orEmpty()

    override fun onCandidateOption(index: Int, option: Output) {
        if (selectedOffer != null) return
        // Long-press operations change saved data. They never follow an extended code.
        if (PinyinKeys.drainRelease()) return
        if (option.text.startsWith("§revise:")) {
            val at = option.text.substringAfter(':').substringBefore(':').toIntOrNull() ?: return
            onRevise(option.text.substringAfterLast(':'), at, at)
            return
        }
        if (index < 0) predictionOption(-1 - index, option) else barToRime(index)?.let { zhOption(it, option) }
    }

    /** The word at [i] of the suggestions as the bar shows them: the local lead followed by 云联想, then the rest without repeats. */
    private fun shownPrediction(i: Int): String? =
        if (cloudShown.isEmpty()) predictions.getOrNull(i)
        else CloudPredict.merge(predictions, cloudShown).getOrNull(i)

    /** An association held: see [CandidateMenus.prediction]. */
    private fun predictionOptions(i: Int): List<Output> {
        val word = shownPrediction(i) ?: return emptyList()
        val menu = CandidateMenus.prediction(word)
        if (!canPin(word)) return menu
        val label = if (zhMemory.isPinned(predictionContext, word)) "取消置顶" else "置顶联想"
        return menu + Output(label, "§pin")
    }

    private fun canPin(word: String): Boolean {
        return isZh && useMemory && predictionLabel.isEmpty() && predictionContext.isNotEmpty() &&
            word in predictions && word !in cloudShown && ZhMemory.valid(word)
    }

    private fun predictionOption(i: Int, option: Output) {
        val word = shownPrediction(i) ?: return
        when (option.text) {
            "§type" -> onCandidate(-1 - i)
            "§pin" -> {
                if (!canPin(word) || ZhMemory.key(editor.textBefore(ZhMemory.MAX_CTX)) != predictionContext) return
                val pin = !zhMemory.isPinned(predictionContext, word)
                if (zhMemory.pin(predictionContext, word, pin)) {
                    predictions = zhSuggestions()
                    syncBar()
                    notice(if (pin) "已置顶这条联想" else "已取消置顶")
                }
            }
            "§mute" -> {
                // Russian and English words are kept off in lowercase, whatever case they showed in
                if (isZh) { Muted.add(this, word); forgetPersonal(word) }
                else { Muted.add(this, word.lowercase()); words(word)?.forget(word) }
                predictions = predictions.filter { it != word }
                cloudShown = cloudShown.filter { it != word }
                syncBar()
                notice("「$word」不会再出现在联想里，可以在「自定义词库」里恢复")
            }
        }
    }

    private fun forgetPersonal(word: String): Boolean {
        val pending = learning.forget(word)
        val association = zhMemory.forget(word)
        val fragments = personalLm.forget(word, editor.textBeforeComposing(ZhMemory.MAX_CTX))
        val spoken = voiceWords.forget(simplified(word))
        return pending || association || fragments || spoken
    }

    private fun disputed(index: Int) = localMenu.difference(index, PinyinKeys.generation(),
        PinyinKeys.input(), PinyinKeys.preedit())

    private fun zhOptions(index: Int): List<Output> {
        localMenu.mixed(index, PinyinKeys.input())?.let {
            return listOf(Output("上屏「$it」", "§mixed:$it"), Output("不再出现", "§hideMixed:$it"))
        }
        localMenu.corrected(index, PinyinKeys.input())?.let {
            val basic = listOf(Output("取消", "§cancel"), Output("上屏「" + it.word + "」", "§type"))
            if (it.spelling == PinyinKeys.input()) return basic + Output("不再出现", "§mute")
            return basic + listOf(Output("只改拼音", "§repair:" + PinyinKeys.input() + ":" + it.spelling), Output("不再出现", "§mute"))
        }
        val original = rimeIndex(index)
        if (original < 0) return emptyList()
        val word = PinyinKeys.menu(original + 1).texts.getOrNull(original) ?: return emptyList()
        val standard = CandidateMenus.zh(word).filterNot { it.text == "§forget" && (!learnHere || privateInput) }
        val diff = disputed(index) ?: return standard
        val jump = Output("改第" + diff.position + "字「" + diff.letter + "」",
            "§syllable:" + diff.generation + ":" + diff.position)
        return standard.take(1) + jump + standard.drop(1)
    }

    private fun zhOption(index: Int, option: Output) {
        if (option.text.startsWith("§syllable:")) {
            val diff = disputed(index) ?: return
            if (option.text == "§syllable:" + diff.generation + ":" + diff.position)
                onPreeditTap(diff.preeditEnd)
            return
        }
        localMenu.mixed(index, PinyinKeys.input())?.let {
            when (option.text) {
                "§mixed:$it" -> pickZh(index)
                "§hideMixed:$it" -> {
                    Muted.add(this, it)
                    localMenu.clear()
                    if (panel == Panel.CANDIDATES) showPanel(Panel.LETTERS)
                    syncBar()
                    notice("已隐藏「$it」")
                }
            }
            return
        }
        localMenu.corrected(index, PinyinKeys.input())?.let {
            when (option.text) {
                "§type" -> pickZh(index)
                // Check both sides in case a stale long-press action arrives
                // after another edit. Leave the word uncommitted for more input.
                "§repair:" + PinyinKeys.input() + ":" + it.spelling -> {
                    if (!PinyinKeys.setInput(it.spelling)) return
                    pinyinCaret = null
                    localMenu.clear()
                    aiCand.clear()
                    if (panel == Panel.CANDIDATES) showPanel(Panel.LETTERS)
                    flushRime()
                }
                "§mute" -> {
                    Muted.add(this, it.word)
                    forgetPersonal(it.word)
                    localMenu.clear()
                    restartRimeEngine()
                    notice("已隐藏「" + it.word + "」")
                }
            }
            return
        }
        if (rimeIndex(index) < 0) return
        if (option.text == "§first" || option.text == "§last") {
            // 雾凇's 以词定字 acts on the highlighted candidate with [ and ]
            // (false when it already is highlighted, as the first one is)
            PinyinKeys.highlightCandidate(rimeIndex(index))
            zh.track(PinyinKeys.preedit())
            rimeKey(if (option.text == "§first") XK_BRACKETLEFT else XK_BRACKETRIGHT)
            return
        }
        if (option.text == "§mute") {
            val word = PinyinKeys.menu(rimeIndex(index) + 1).texts.getOrNull(rimeIndex(index)) ?: return
            Muted.add(this, word)
            forgetPersonal(word)
            restartRimeEngine()
            notice("「$word」不会再出现，可以在「自定义词库」里恢复")
            return
        }
        if (option.text != "§forget") return
        val original = rimeIndex(index)
        val word = PinyinKeys.menu(original + 1).texts.getOrNull(original) ?: return
        if (!learnHere || privateInput) return
        if (panel == Panel.CANDIDATES) { closeChoices(); showPanel(Panel.LETTERS) }
        pendingForget = Forget(PinyinKeys.generation(), original, word)
        handler.removeCallbacks(finishForget)
        handler.postDelayed(finishForget, 3500)
        syncBar()
    }

    override fun onFeedback(kind: Feel) {
        haptics.play(
            when (kind) {
                Feel.POPUP -> HapticEvent.POPUP
                Feel.PRESS -> HapticEvent.LETTER
                Feel.CANCEL, Feel.TICK -> HapticEvent.OPTION
                Feel.REPEAT -> HapticEvent.REPEAT
                Feel.TOUCH -> HapticEvent.FUNCTION
                Feel.GESTURE -> HapticEvent.GESTURE
            },
        )
    }

    override fun onNumMode(mode: String) = onFunction(Key(fn = if (mode == "sci") Fn.SCI else Fn.SIMPLE))

    /** 点拼音改拼音: maps a tap in the preedit to a position in the typed letters without splitting Rime's candidate menu. */
    override fun onPreeditTap(index: Int) {
        if (!composing) return
        pinyinCaret = zh.inputPosition(PinyinKeys.preedit(), PinyinKeys.input(), index)
        haptics.play(HapticEvent.CURSOR)
        keyboard.invalidate()
        if (panel == Panel.CANDIDATES) showPanel(Panel.LETTERS) else syncBar()
    }

    override fun onEditCaret(pos: Int) {
        if (!pinyinEdit || !composing) return
        val at = pos.coerceIn(0, PinyinKeys.input().length)
        if (at == pinyinCaret) return
        pinyinCaret = at
        bar.moveEditCaret(at)
        keyboard.invalidate()
        haptics.play(HapticEvent.CURSOR)
    }

    override fun onEditDone() {
        pinyinCaret = null
        keyboard.invalidate()
        haptics.play(HapticEvent.FUNCTION)
        syncBar()
    }

    private fun replacePinyin(start: Int, end: Int, text: String): Boolean {
        val input = PinyinKeys.input().replaceRange(start, end, text)
        if (input.isEmpty()) PinyinKeys.clearComposition()
        else if (!PinyinKeys.setInput(input)) return false
        pinyinCaret = start + text.length
        keyboard.invalidate()
        if (prefs.zhPreeditInline && sink == null && input.isNotEmpty()) editor.compose(input)
        flushRime()
        return true
    }

    private fun deletePinyinLetter(): Boolean {
        val at = pinyinCaret?.coerceIn(0, PinyinKeys.input().length) ?: return false
        if (at == 0) return false
        return replacePinyin(at - 1, at, "")
    }

    private fun separatorAt(input: String, at: Int): Int? = when {
        input.getOrNull(at - 1) == '\'' -> at - 1
        input.getOrNull(at) == '\'' -> at
        else -> null
    }

    /** Space toggles a manual boundary from either side. The apostrophe key only inserts. */
    private fun togglePinyinSeparator() {
        val at = pinyinCaret ?: return
        val boundary = separatorAt(PinyinKeys.input(), at)
        when {
            boundary != null -> replacePinyin(boundary, boundary + 1, "")
            at == 0 -> onEditDone()
            else -> insertPinyinSeparator()
        }
    }

    private fun insertPinyinSeparator() {
        val input = PinyinKeys.input()
        val at = pinyinCaret?.coerceIn(0, input.length) ?: return
        when {
            at == 0 || input[at - 1] == '\'' -> Unit
            input.getOrNull(at) == '\'' -> onEditCaret(at + 1)
            else -> replacePinyin(at, at, "'")
        }
    }

    /** Candidates fetched for the bar now, for the pinyin in [barFor]. */
    private var barCands = CANDIDATES_ON_BAR
    private var barFor = ""

    override fun onMoreCandidates() {
        if (editingSentence != null || draft != null) return
        if (!composing || barCands >= GRID_CANDIDATES) return
        barCands += CANDIDATES_MORE
        syncBar()
    }

    override fun onExpand() {
        if (draft != null || retry != null || editingSentence != null) return
        cancelTouchSentence()
        if (RimeEngine.ready) RimeBridge.interruptQueries()
        PinyinKeys.drainRelease()
        showPanel(if (panel == Panel.CANDIDATES) Panel.LETTERS else Panel.CANDIDATES)
    }

    override fun onClipChip(text: String) {
        clipboard.pasteChip()
        syncBar()
    }

    override fun onDismissSuggestions() {
        if (dropSelectionOffer(refresh = true)) return
        if (stopRevising()) return
        if (sink != null) { closeSink(); return }
        predictions = emptyList()
        clipboard.dismissChip()
        syncBar()
    }

    override fun onMessageTap() {
        if (pendingForget != null) {
            settleForget(cancel = true)
            syncBar()
            return
        }
        retry?.let { pending ->
            editingSentence = null
            if (currentInputConnection == null) return
            retry = null
            if (retryHere(pending)) {
                editor.nextKey()
                deliverCandidate(pending.restore, pending.action)
                if (retry == null && pending.revision != null && !composing) { flushRime(); return }
            }
            syncBar()
            return
        }
        if (RimeEngine.state != RimeEngine.State.FAILED) return
        haptics.play(HapticEvent.FUNCTION)
        RimeEngine.redeploy(this)
    }

    override fun onMathFormat(format: String) { prefs.put(Prefs.MATH_FORMAT, format) }
    override fun onResultChip(text: String) { editor.type(text, pairable = false); bar.showResult(null) }

    // ---- sinks: the keys type into a query of the keyboard's own ----------------------------

    override fun openSink(sink: Sink, initial: String) {
        if (built) bar.dismissUndo()
        finishComposing()
        val selection = if (sink == Sink.TRANSLATE) editor.selectedText()?.takeIf { it.isNotBlank() } else null
        if (this.sink != null) dropSink()
        resetQueryUndo()
        query.setLength(0); queryCaret = -1
        query.append(selection ?: initial)
        haptics.play(HapticEvent.FUNCTION)
        showPanel(Panel.LETTERS)
        this.sink = sink
        if (sink == Sink.TRANSLATE) translate.onOpened(selection)
        bar.activeTool = toolOf(sink)
        syncBar()
    }

    override fun openStrip(mode: String, tall: Boolean) {
        translate.next(mode, tall)
        openSink(Sink.TRANSLATE)
    }

    /** Closes the query; where it came from opens again (the emoji panel after 查找, the AI panel after 输入指令). */
    override fun closeSink(to: Panel?) {
        val s = sink ?: return
        dropSink()
        showPanel(to ?: when (s) { Sink.EMOJI -> Panel.EMOJI; Sink.TRANSLATE -> Panel.LETTERS })
    }

    /** Forgets the query without changing the panel. */
    private fun dropSink() {
        val s = sink ?: return
        sink = null
        if (composing) PinyinKeys.clearComposition()
        pinyinCaret = null
        zh.reset()
        resetQueryUndo()
        query.setLength(0); queryCaret = -1
        if (s == Sink.TRANSLATE) translate.onClosed()
    }

    override fun openSettings(page: String?) {
        startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply { if (page != null) putExtra("page", page) })
    }

    internal companion object {
        private val QUERY_PANELS = setOf(Panel.LETTERS, Panel.CANDIDATES, Panel.NUM, Panel.SYMBOLS)
        /** The tool panels the back key closes (back to the letters) before it closes the keyboard. */
        val BACK_CLOSES = setOf(Panel.CANDIDATES, Panel.CLIPBOARD, Panel.EMOJI, Panel.AI, Panel.VOICE, Panel.CURSOR, Panel.QUICK)
        /** Candidates fetched for the bar at first: more than fit; the row asks for more as it is scrolled. */
        const val CANDIDATES_ON_BAR = 20
        /** …and how many more each time it does. */
        const val CANDIDATES_MORE = 40
        /** The opened candidate grid. */
        const val GRID_CANDIDATES = 300
        /** Candidates read for 声调筛选, which keeps only some of them. */
        const val TONE_POOL = 400
        /** Where the AI 候选 sits on the bar. */
        const val AI_SLOT = 1
        /** 声调筛选 in the opened candidates. */
        const val XK_BRACKETLEFT = 0x5b
        const val XK_BRACKETRIGHT = 0x5d
    }
}
