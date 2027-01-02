package com.kk.shurufa

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.text.SpannableStringBuilder
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.KkImeService
import com.kk.shurufa.ime.AiFeature
import com.kk.shurufa.ime.ClipboardFeature
import com.kk.shurufa.ime.Panel
import com.kk.shurufa.ime.Sink
import com.kk.shurufa.ime.TranslateFeature
import com.kk.shurufa.ime.ZhComposer
import com.kk.shurufa.keyboard.Fn
import com.kk.shurufa.keyboard.Key
import com.kk.shurufa.keyboard.Output
import com.kk.shurufa.online.TranslateService
import com.kk.shurufa.online.AiWriter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.io.File
import java.time.Duration

/**
 * The main typing path, end to end through the service: keys in, corrections, candidates taken,
 * in 中文 (through a stand-in for Rime, [FakeRime]), Russian and English. What lands in the field
 * is what is checked, key by key, the way the keyboard view calls the service.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ShadowRimeBridge::class], instrumentedPackages = ["com.kk.shurufa.rime"])
class TypingPathTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var ime: KkImeService
    private lateinit var field: Field

    private class Field(view: View) : BaseInputConnection(view, true) {
        val text: Editable = SpannableStringBuilder().also { Selection.setSelection(it, 0) }
        override fun getEditable(): Editable = text
        var reject = false
        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean =
            !reject && super.commitText(text, newCursorPosition)
        var exposeSelection = false
        var windowStart = 0
        override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? {
            if (!exposeSelection) return null
            return ExtractedText().apply {
                startOffset = windowStart
                text = if (windowStart == 0) this@Field.text else this@Field.text.subSequence(windowStart, this@Field.text.length)
                partialStartOffset = -1
                selectionStart = Selection.getSelectionStart(this@Field.text) - windowStart
                selectionEnd = Selection.getSelectionEnd(this@Field.text) - windowStart
            }
        }
    }

    @Before fun start() {
        for (l in listOf("en", "ru")) File(ctx.filesDir, "learned_$l.tsv").delete()
        Prefs(ctx).apply { put(Prefs.ANIMATIONS, false); put(Prefs.LANGUAGES, "zh,ru,en") }
        FakeRime.ready()
        ime = Robolectric.buildService(KkImeService::class.java).create().get()
        val view = ime.onCreateInputView()
        field = Field(view)
        android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
            .apply { isAccessible = true }.set(ime, field)
        val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; packageName = "test.app" }
        // what the system sets before it starts the view: the field's type decides 句首大写
        android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mInputEditorInfo")
            .apply { isAccessible = true }.set(ime, info)
        ime.onStartInputView(info, false)
        idle()
        lang("zh")
    }

    @After fun stop() {
        ime.onDestroy()
        Prefs(ctx).sp.edit().remove(Prefs.LANGUAGES).apply()
        for (l in listOf("en", "ru")) File(ctx.filesDir, "learned_$l.tsv").delete()
        FakeRime.reset()
    }

    private fun idle() { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30)) }

    private fun lang(id: String) { ime.onOption(Key(fn = Fn.LANGUAGE), Output("", "§lang:$id")); idle() }

    private fun type(s: String) {
        for (ch in s) {
            when (ch) {
                ' ' -> ime.onFunction(Key(fn = Fn.SPACE))
                '\n' -> ime.onFunction(Key(fn = Fn.ENTER))
                else -> { val k = Key(main = Output.of(ch.toString())); ime.onOutput(k, k.main!!) }
            }
            idle()
        }
    }

    private fun back(times: Int = 1) = repeat(times) { ime.onFunction(Key(fn = Fn.BACKSPACE)); idle() }

    private val text get() = field.text.toString()

    private fun translation() = KkImeService::class.java.getDeclaredField("translate")
        .apply { isAccessible = true }.get(ime) as TranslateFeature

    /** Puts [s] in the field with the caret after it, as if the person had typed it before. */
    private fun fieldHas(s: String) {
        field.text.clear(); field.text.append(s); Selection.setSelection(field.text, s.length)
        ime.onUpdateSelection(0, 0, s.length, s.length, -1, -1); idle()
    }

    @Suppress("UNCHECKED_CAST")
    private fun predictions() = KkImeService::class.java.getDeclaredField("predictions").apply { isAccessible = true }.get(ime) as List<String>

    /** The word tables load in the background on first use: waits until [word]'s language suggests. */
    private fun waitForWords(probe: String) {
        val until = System.currentTimeMillis() + 10_000
        type(probe)
        while (predictions().isEmpty() && System.currentTimeMillis() < until) { back(probe.length); type(probe) }
        assertTrue("the word table loaded", predictions().isNotEmpty())
        back(probe.length)
    }

    @Test fun wrongLayoutIsAnExplicitReversibleChoice() {
        lang("en")
        waitForWords("he")
        type("ghbdtn")
        drainData()
        assertEquals(listOf("Привет"), predictions())
        ime.onCandidate(-1)
        assertEquals("Привет ", text)
        back()
        assertEquals("Ghbdtn", text)
        type(" ")
        assertEquals("Ghbdtn ", text)
        fieldHas("")
        lang("ru")
        type("руддщ")
        assertEquals(listOf("Hello"), predictions())
        ime.onCandidate(-1)
        assertEquals("Hello ", text)
        fieldHas("@руддщ")
        type("а"); back()
        assertTrue(predictions().isEmpty())
    }

    @Test fun layoutHintRespectsSettingsAndDoesNotReplaceNewText() {
        lang("en")
        waitForWords("he")
        type("ghbdtn")
        drainData()
        assertEquals(listOf("Привет"), predictions())
        // The app changes the same range before reporting the edit to the IME.
        field.text.replace(0, 6, "GitHub")
        ime.onCandidate(-1)
        assertEquals("GitHub", text)
        Prefs(ctx).put(Prefs.LAYOUT_RESCUE, false)
        fieldHas("")
        type("ghbdtn")
        assertTrue(predictions().isEmpty())
    }

    @Test fun newFieldCannotUndoAnOldCorrectionOrCompleteADoubleTap() {
        lang("en")
        waitForWords("he")
        type("teh ")
        assertEquals("The ", text)
        val info = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT
            packageName = "another.app"
            initialSelStart = 4
            initialSelEnd = 4
        }
        ime.onStartInputView(info, false)
        back()
        assertEquals("The", text)
        type(" ")
        ime.onStartInputView(info, false)
        type(" ")
        assertEquals("The  ", text)
    }

    // ---- 中文 ---------------------------------------------------------------------------------

    private fun drainData() {
        val done = java.util.concurrent.CountDownLatch(1)
        com.kk.shurufa.ime.Background.run { done.countDown() }
        assertTrue(done.await(15, java.util.concurrent.TimeUnit.SECONDS))
        idle()
    }

    @Test fun forgetUndoNeverTouchesDictionary() {
        type("nihao")
        val option = ime.candidateOptions(0).single { it.text == "§forget" }
        ime.onCandidateOption(0, option)
        ime.onMessageTap()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
        assertEquals(0, FakeRime.forgets)
        ime.onCandidateOption(0, option)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
        assertEquals(1, FakeRime.forgets)
        assertEquals("nihao", FakeRime.input)
    }

    @Test fun rejectThenRetryOnceAndNeverAcrossFields() {
        field.reject = true
        type("nihao ")
        assertEquals("", text)
        assertTrue(FakeRime.learned.isEmpty())
        field.reject = false
        type("a")
        assertEquals("", FakeRime.input)
        ime.onMessageTap()
        ime.onMessageTap()
        assertEquals("你好", text)
        field.reject = true
        type("shijie ")
        field.reject = false
        ime.onStartInputView(EditorInfo().apply { inputType = android.text.InputType.TYPE_CLASS_TEXT }, false)
        ime.onMessageTap()
        assertEquals("你好", text)
    }

    private fun drainEngine() {
        val done = java.util.concurrent.CountDownLatch(1)
        com.kk.shurufa.rime.RimeEngine.whenReady { done.countDown() }
        assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS))
        idle()
    }

    private fun selectForReplacement(start: Int, end: Int) {
        val old = Selection.getSelectionEnd(field.text)
        Selection.setSelection(field.text, start, end)
        ime.onUpdateSelection(old, old, start, end, -1, -1)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(155))
        drainEngine()
    }

    private fun selectionChoices(): List<String> {
        val offer = KkImeService::class.java.getDeclaredField("selectedOffer").apply { isAccessible = true }
            .get(ime) ?: return emptyList()
        @Suppress("UNCHECKED_CAST")
        return offer.javaClass.getDeclaredField("choices").apply { isAccessible = true }.get(offer) as List<String>
    }

    @Test fun replaceSelectedTextAndUndoOnlyThatEdit() {
        field.exposeSelection = true
        fieldHas("明天做实验，下午开会")
        selectForReplacement(5, 3)
        val options = selectionChoices()
        assertTrue("实验" !in options && "试验" in options)
        ime.onCandidate(-1-options.indexOf("试验")); idle()
        assertEquals("明天做试验，下午开会", text)
        assertTrue(selectionChoices().isEmpty())
        val bar = KkImeService::class.java.getDeclaredField("bar").apply { isAccessible = true }.get(ime)
        bar.javaClass.getDeclaredMethod("tap", String::class.java).apply { isAccessible = true }.invoke(bar, "toolUndo")
        assertEquals("明天做实验，下午开会", text)
    }

    @Test fun sameWordAtAnotherPositionOrRejectedEditKeepsOriginalText() {
        field.exposeSelection = true
        fieldHas("你好，你好")
        selectForReplacement(0, 2)
        assertTrue("拟好" in selectionChoices())
        Selection.setSelection(field.text, 3, 5)
        ime.onCandidate(-1)
        assertEquals("你好，你好", text)
        selectForReplacement(3, 5)
        assertTrue(selectionChoices().isNotEmpty())
        field.reject = true
        ime.onCandidate(-1)
        assertEquals("你好，你好", text)
    }

    @Test fun dismissingReplacementKeepsTheOriginalAndRecheckingProtectsAnUpdatedSelection() {
        field.exposeSelection = true
        fieldHas("做实验")
        selectForReplacement(1, 3)
        assertTrue(selectionChoices().isNotEmpty())
        ime.onDismissSuggestions()
        assertTrue(selectionChoices().isEmpty())
        assertEquals("做实验", text)
        fieldHas("做实验")
        selectForReplacement(1,3)
        field.text.replace(1, 3, "笔记")
        Selection.setSelection(field.text, 1, 3)
        ime.onCandidate(-1)
        assertEquals("做笔记", text)
    }

    @Test fun selectionRequiresReadableOffsetsAnOrdinaryFieldAndChinese() {
        fieldHas("你好")
        selectForReplacement(0, 2)
        assertTrue(selectionChoices().isEmpty())
        field.exposeSelection = true
        fieldHas("abc")
        selectForReplacement(0, 2)
        assertTrue(selectionChoices().isEmpty())
        fieldHas("你好")
        Prefs(ctx).state.edit().putBoolean(Prefs.INCOGNITO, true).apply()
        try {
            selectForReplacement(0, 2)
            assertTrue(selectionChoices().isEmpty())
        } finally { Prefs(ctx).state.edit().putBoolean(Prefs.INCOGNITO, false).apply() }
    }

    @Test fun reviseOneCharacterOrRangeWithoutRetyping() {
        drainData()
        type("jintiantianqibucuo")
        ime.onRevise("今天田气不错", 2, 2)
        drainEngine()
        ime.onDismissSuggestions()
        assertEquals("jintiantianqibucuo", FakeRime.input)
        ime.onRevise("今天田气不错", 2, 3)
        drainEngine()
        ime.onCandidate(-1)
        assertEquals("", text)
        assertTrue(ime.canRevise("今天天气不错"))
        ime.onRevise("今天天气不错", 0, 1)
        type("nihao")
        drainEngine()
        ime.onCandidate(-1)
        assertEquals("", text)
        type(" ")
        assertEquals("你好天气不错", text)
    }

    @Test fun earlyLiftDoesNotQueueDuplicateKeysWhenAnotherKeyArrives() {
        drainData()
        type("n")
        val key = Key(main = Output.of("i"))
        val gate = java.util.concurrent.CountDownLatch(1)
        com.kk.shurufa.rime.RimeEngine.whenReady { gate.await(5, java.util.concurrent.TimeUnit.SECONDS) }
        try {
            ime.onPress(key)
            ime.onOutput(key, key.main!!)
            ime.onRelease()
            assertEquals("n", FakeRime.input)
            assertEquals("n", com.kk.shurufa.rime.PinyinKeys.input())
        } finally { gate.countDown() }
        drainEngine()
        assertEquals("ni", FakeRime.input)
        val again = java.util.concurrent.CountDownLatch(1)
        com.kk.shurufa.rime.RimeEngine.whenReady { again.await(5, java.util.concurrent.TimeUnit.SECONDS) }
        val h = Key(main = Output.of("h"))
        try {
            ime.onPress(h); ime.onOutput(h, h.main!!); ime.onRelease()
            ime.onPress(key)
            ime.onRelease()
        } finally { again.countDown() }
        drainEngine()
        assertEquals("nih", FakeRime.input)
        type("ao ")
        assertEquals("你好", text)
    }

    @Test fun firstLetterIsSpeculativeAndRapidReleasesStayInOrder() {
        drainData()
        val n = Key(main = Output.of("n"))
        ime.onPress(n)
        drainEngine()
        assertEquals("n", FakeRime.input)
        assertEquals("", com.kk.shurufa.rime.PinyinKeys.input())
        ime.onRelease()
        assertEquals("", FakeRime.input)
        val gate = java.util.concurrent.CountDownLatch(1)
        val running = java.util.concurrent.CountDownLatch(1)
        com.kk.shurufa.rime.RimeEngine.whenReady { running.countDown(); gate.await(5, java.util.concurrent.TimeUnit.SECONDS) }
        assertTrue(running.await(2, java.util.concurrent.TimeUnit.SECONDS))
        try {
            for (letter in "nihao") {
                val k = Key(main = Output.of(letter.toString()))
                ime.onPress(k); ime.onOutput(k, k.main!!); ime.onRelease()
            }
            assertEquals("", FakeRime.input)
        } finally { gate.countDown() }
        repeat(6) { if (com.kk.shurufa.rime.PinyinKeys.releasing) drainEngine() }
        assertEquals("nihao", FakeRime.input)
        type(" ")
        assertEquals("你好", text)
    }

    @Test fun tapWhileReleaseIsPendingSelectsTheSameWordAndRetainsTail() {
        drainData()
        type("ni")
        val entered = java.util.concurrent.CountDownLatch(1)
        val gate = java.util.concurrent.CountDownLatch(1)
        com.kk.shurufa.rime.RimeEngine.whenReady { entered.countDown(); gate.await(5, java.util.concurrent.TimeUnit.SECONDS) }
        assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
        try {
            val h = Key(main = Output.of("h"))
            ime.onPress(h); ime.onOutput(h, h.main!!); ime.onRelease()
            ime.onCandidate(0)
            assertEquals("h", FakeRime.input)
            assertEquals("你h", FakeRime.preedit())
        } finally { gate.countDown() }
        drainEngine()
        type("ao ")
        assertEquals("你好", text)
    }

    @Test fun rejectedSpaceCanReturnToTheOriginalCode() {
        field.reject = true
        type("nihao ")
        field.reject = false
        back()
        assertEquals("nihao", FakeRime.input)
        type(" ")
        assertEquals("你好", text)
    }

    @Test fun undoOnlyLastSpanAndRetryDraftExactlyOnce() {
        drainData()
        type("jintiantianqibucuo")
        ime.onRevise("今天田气不错", 2, 3)
        drainEngine()
        ime.onCandidate(-1)
        ime.onRevise("今天天气不错", 0, 1)
        type("nihao")
        drainEngine()
        ime.onCandidate(-1)
        back()
        assertTrue(ime.canRevise("今天天气不错"))
        field.reject = true
        type(" ")
        assertEquals("", text)
        assertEquals("jintiantianqibucuo", FakeRime.input)
        field.reject = false
        ime.onMessageTap()
        ime.onMessageTap()
        assertEquals("今天天气不错", text)
        assertEquals("", FakeRime.input)
    }

    @Test fun queuedLetterCannotCrossTheFieldBoundary() {
        drainData()
        type("ni")
        val key = Key(main = Output.of("h"))
        val gate = java.util.concurrent.CountDownLatch(1)
        com.kk.shurufa.rime.RimeEngine.whenReady { gate.await(5, java.util.concurrent.TimeUnit.SECONDS) }
        try {
            ime.onPress(key)
            ime.onOutput(key, key.main!!)
            ime.onRelease()
            ime.onFinishInputView(true)
        } finally { gate.countDown() }
        drainEngine()
        assertFalse(FakeRime.input.endsWith("h"))
        assertFalse(text.contains("h"))
    }

    @Test fun preparedStrokeIsInvisibleUntilReleaseAndReversible() {
        drainData()
        type("ni")
        val key = Key(main = Output.of("h"))
        ime.onPress(key)
        drainEngine()
        assertEquals("nih", FakeRime.input)
        assertEquals("ni", com.kk.shurufa.rime.PinyinKeys.input())
        ime.onRelease()
        assertEquals("ni", FakeRime.input)
        ime.onPress(key)
        drainEngine()
        val gen = FakeRime.generation
        ime.onOutput(key, key.main!!)
        ime.onRelease()
        assertEquals(gen, FakeRime.generation)
        assertEquals("nih", FakeRime.input)
        type("ao ")
        assertEquals("你好", text)
    }

    @Test fun repairOnlyLeavesTheWholeCompositionOpen() {
        drainData()
        type("wejian")
        val repair = ime.candidateOptions(2).single { it.label == "只改拼音" }
        ime.onCandidateOption(2, repair)
        assertEquals("wenjian", FakeRime.input)
        assertEquals("", text)
        assertTrue(FakeRime.learned.isEmpty())
        type("jia")
        ime.onCandidateOption(2, repair)
        assertEquals("wenjianjia", FakeRime.input)
        type(" ")
        assertEquals("文件夹", text)
    }

    @Test fun correctedWordAndShiftedNativeChoiceBothCommitWhatWasShown() {
        drainData()
        type("wejian")
        assertTrue(ime.candidateOptions(2).any { it.label.contains("文件") })
        ime.onCandidate(2)
        assertEquals("文件", text)
        type("wejian")
        ime.onCandidate(3)
        assertEquals("文件未按", text)
        type("wejian ")
        assertEquals("文件未按为按", text)
    }

    @Test fun memoryOffPrivateAndClearDoNotOfferOldOrPendingAssociations() {
        drainData()
        val prefs = Prefs(ctx)
        val mem = KkImeService::class.java.getDeclaredField("zhMemory")
            .apply { isAccessible = true }.get(ime) as com.kk.shurufa.ime.ZhMemory
        mem.clear()
        mem.learn("你好", "实验甲乙")
        fun sample() {
            fieldHas("")
            type("nihao ")
            assertEquals("你好", text)
        }
        try {
            sample()
            assertEquals("实验甲乙", predictions().first())
            val pin = ime.candidateOptions(-1).single { it.text == "§pin" }
            ime.onCandidateOption(-1, pin)
            assertTrue(mem.isPinned("你好", "实验甲乙"))
            prefs.put(Prefs.ZH_PREDICT_LEARN, false)
            idle()
            assertTrue("实验甲乙" !in predictions())
            sample()
            assertTrue("实验甲乙" !in predictions())
            assertTrue(ime.candidateOptions(-1).none { it.text == "§pin" })
            prefs.put(Prefs.ZH_PREDICT_LEARN, true)
            prefs.state.edit().putBoolean(Prefs.INCOGNITO, true).apply()
            idle()
            sample()
            assertEquals(true, FakeRime.options["_kk_private"])
            assertTrue("实验甲乙" !in predictions())
            prefs.state.edit().putBoolean(Prefs.INCOGNITO, false).apply()
            idle()
            assertEquals(false, FakeRime.options["_kk_private"])
            sample()
            assertEquals("实验甲乙", predictions().first())
            fieldHas("我说")
            type("nihao ")
            mem.clear()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(8100))
            assertTrue(mem.suggest("我说").isEmpty())
        } finally {
            prefs.put(Prefs.ZH_PREDICT_LEARN, true)
            prefs.state.edit().putBoolean(Prefs.INCOGNITO, false).apply()
            mem.clear()
        }
    }

    @Test fun mixedScriptWordAndAddressAreNotChangedOrCompleted() {
        lang("en")
        waitForWords("t")
        for (prefix in listOf("acct7", "dev_", "abc@", "http://", "я", "host.")) {
            fieldHas(prefix)
            type("teh")
            assertTrue(predictions().isEmpty())
            type(" ")
            assertEquals(prefix + "teh ", text)
        }
        // A new Russian word can be completed using Russian without switching the layout.
        fieldHas("你好 ")
        waitForWords("п")
        fieldHas("ok ")
        type("спас")
        val pos = predictions().indexOf("спасибо")
        assertTrue(pos >= 0)
        ime.onCandidate(-1 - pos)
        assertEquals("ok спасибо ", text)
        assertEquals("en", ime.language)
    }

    @Test fun zhLettersComposeAndSpaceCommitsTheFirst() {
        assertEquals("zh", ime.language)
        type("nihao")
        assertEquals("pinyin stays in the composition, not in the field", "", text)
        assertEquals("nihao", FakeRime.input)
        type(" ")
        assertEquals("你好", text)
        assertEquals("", FakeRime.input)
        type("shijie ")
        assertEquals("space after a commit is not typed into the field", "你好世界", text)
    }

    @Test fun zhCandidatePickedByIndex() {
        type("nihao")
        ime.onCandidate(1); idle()
        assertEquals("拟好", text)
        assertEquals("", FakeRime.input)
    }

    @Test fun sentenceDefaultsToSecondAndFirstModeAgreesOnSpacePunctuationAndTap() {
        val prefs = Prefs(ctx)
        prefs.put(Prefs.ZH_SENTENCE, false)
        idle()
        FakeRime.deployGrammar(ctx)
        prefs.put(Prefs.ZH_SENTENCE, true)
        idle()
        drainData()
        val raw = "jintiantianqibucuo"
        type(raw)
        assertTrue(ime.candidateOptions(1).any { it.label.contains("今天天气不错") })
        type(" ")
        assertEquals("今天田气不错", text)
        fieldHas("")
        prefs.put(Prefs.ZH_SENTENCE_FIRST, true)
        idle()
        type(raw + " ")
        assertEquals("今天天气不错", text)
        fieldHas("")
        type(raw + "。")
        assertEquals("今天天气不错。", text)
        fieldHas("")
        type(raw)
        ime.onCandidate(1)
        assertEquals("今天田气不错", text)
        fieldHas("")
        type(raw)
        prefs.put(Prefs.ZH_SENTENCE, false)
        idle()
        type(" ")
        assertEquals("今天田气不错", text)
    }

    @Test fun longPressCanJumpToTheDisputedSyllableWithoutCommittingAnything() {
        drainData()
        val raw = "jintiantianqibucuo"
        type(raw)
        val jump = ime.candidateOptions(1).single { it.label == "改第3字「天」" }
        ime.onCandidateOption(1, jump)
        assertEquals("", text)
        assertEquals(raw, FakeRime.input)
        back()
        assertEquals("jintiantiaqibucuo", FakeRime.input)
        ime.onEditDone()
        ime.onCandidateOption(1, jump)
        back()
        assertEquals("jintiantiaqibucu", FakeRime.input)
    }

    @Test fun acceptedChoicesMoveANameAndForgettingRestoresTheNativeOrder() {
        drainData()
        val prefs = Prefs(ctx)
        prefs.put(Prefs.ZH_SENTENCE_FIRST, true)
        com.kk.shurufa.ime.ZhMemory.clearAll(ctx)
        idle()
        fun compose() { fieldHas("名字叫"); type("lixiang") }
        fun position() = (0..2).first { i -> ime.candidateOptions(i).any { it.label.contains("李想") } }
        repeat(3) {
            compose()
            ime.onCandidate(position())
            assertEquals("名字叫李想", text)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        }
        compose()
        assertEquals(0, position())
        prefs.put(Prefs.ZH_PREDICT_LEARN, false)
        idle()
        assertEquals(2, position())
        prefs.put(Prefs.ZH_PREDICT_LEARN, true)
        idle()
        back(7)
        compose()
        assertEquals(0, position())
        ime.onCandidateOption(0, ime.candidateOptions(0).single { it.text == "§forget" })
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
        assertEquals(2, position())
        type(" ")
        assertEquals("名字叫理想", text)
        com.kk.shurufa.ime.ZhMemory.clearAll(ctx)
    }

    @Test fun incognitoNoLearningAndPinyinOutputDoNotTeachThePersonalModel() {
        drainData()
        val prefs = Prefs(ctx)
        val personal = KkImeService::class.java.getDeclaredField("personalLm")
            .apply { isAccessible = true }.get(ime) as com.kk.shurufa.ime.PersonalLanguageModel
        val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
        fun teach() {
            repeat(2) {
                fieldHas("名字叫")
                type("lixiang")
                // The existing next-word predictor can already move the name
                // from third to second after the very first explicit choice.
                val slot = (0..2).first { i -> ime.candidateOptions(i).any { it.label.contains("李想") } }
                ime.onCandidate(slot)
                assertEquals(if (prefs.pinyinMode) "名字叫lǐ xiǎng" else "名字叫李想", text)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
            }
        }
        try {
            personal.clear()
            info.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            ime.onStartInputView(info, false)
            teach()
            assertEquals(0f, personal.score("名字叫", "李想"))
            info.imeOptions = 0
            ime.onStartInputView(info, false)
            prefs.state.edit().putBoolean(Prefs.INCOGNITO, true).apply()
            idle()
            teach()
            assertEquals(0f, personal.score("名字叫", "李想"))
            prefs.state.edit().putBoolean(Prefs.INCOGNITO, false).apply()
            prefs.put(Prefs.PINYIN_MODE, true)
            idle()
            teach()
            assertEquals(0f, personal.score("名字叫", "李想"))
            prefs.put(Prefs.PINYIN_MODE, false)
            idle()
            teach()
            assertTrue(personal.score("名字叫", "李想") > 0f)
            com.kk.shurufa.ime.ZhMemory.clearAll(ctx)
            assertEquals(0f, personal.score("名字叫", "李想"))
        } finally {
            prefs.state.edit().putBoolean(Prefs.INCOGNITO, false).apply()
            prefs.put(Prefs.PINYIN_MODE, false)
            com.kk.shurufa.ime.ZhMemory.clearAll(ctx)
        }
    }

    @Test fun explicitMixedWordReplacesInlinePreeditOnceAndProtectsTheNativeFirst() {
        val prefs = Prefs(ctx)
        prefs.put(Prefs.ZH_PREEDIT_INLINE, true)
        drainData()
        fieldHas("使用")
        type("latex")
        assertTrue(ime.candidateOptions(1).any { it.label.contains("LaTeX") })
        ime.onCandidate(1)
        assertEquals("使用LaTeX", text)
        assertEquals("", FakeRime.input)
        fieldHas("")
        type("ghbdtn")
        ime.onCandidate(1)
        assertEquals("привет", text)
        fieldHas("")
        type("ghbdtn ")
        assertEquals("ghbdtn", text)
        fieldHas("")
        type("openai")
        val action = ime.candidateOptions(1).single { it.label.contains("OpenAI") }
        back()
        ime.onCandidateOption(1, action)
        assertEquals("opena", FakeRime.input)
        prefs.put(Prefs.ZH_MIXED, false)
        idle()
        type("i")
        assertTrue(ime.candidateOptions(1).none { it.label.contains("OpenAI") })
    }

    @Test fun tappingPinyinEditsTheRawLettersAndEnterReturnsToCandidates() {
        type("nihap")
        ime.onPreeditTap(4)
        assertEquals(5, FakeRime.caret)
        back()
        assertEquals("nihp", FakeRime.input)
        type("a")
        ime.onEditCaret(5)
        back()
        type("o")
        assertEquals("nihao", FakeRime.input)
        type("\n")
        assertEquals("", text)
        assertEquals("nihao", FakeRime.input)
        ime.onCandidate(0)
        assertEquals("你好", text)
    }

    @Test fun livePinyinPreviewAndSeparatorToggleStayInSync() {
        type("xian")
        ime.onPreeditTap(2)
        val bar = KkImeService::class.java.getDeclaredField("bar").apply { isAccessible = true }.get(ime)
        fun preview() = bar.javaClass.getDeclaredField("editPreview").apply { isAccessible = true }.get(bar)
        assertEquals("先", preview())
        ime.onEditCaret(0)
        assertEquals("完成", ime.spaceLabel())
        type(" ")
        assertEquals("xian", FakeRime.input)
        assertEquals("", text)
        ime.onPreeditTap(2)
        type(" ")
        assertEquals("取消分隔", ime.spaceLabel())
        assertEquals("西安", preview())
        ime.onEditCaret(2)
        type(" ")
        assertEquals("分隔", ime.spaceLabel())
        assertEquals("先", preview())
        type("  ")
        assertEquals("xian", FakeRime.input)
        type(" ")
        ime.onEditDone()
        assertEquals("", text)
        ime.onCandidate(0)
        assertEquals("西安", text)
    }

    @Test fun explicitPinyinSeparatorSurvivesEditsOnBothSides() {
        type("dazi")
        ime.onPreeditTap(2)
        assertEquals("分隔", ime.spaceLabel())
        type(" ")
        assertEquals("da'zi", FakeRime.input)
        assertEquals(5, FakeRime.caret)
        ime.onEditCaret(2)
        back(2)
        type("qi")
        assertEquals("qi'zi", FakeRime.input)
        type("\n")
        assertEquals("", text)
        assertEquals(5, FakeRime.caret)
        ime.onCandidate(0)
        assertEquals("旗子", text)
    }

    @Test fun aConvertedPrefixAndSyllableSeparatorsMapToRawPositions() {
        val composer = ZhComposer(ctx, Prefs(ctx))
        assertEquals(5, composer.inputPosition("你好 shi jie", "nihaoshijie", 2))
        assertEquals(7, composer.inputPosition("你好 shi jie", "nihaoshijie", 5))
        assertEquals(3, composer.inputPosition("xi an", "xi'an", 3))
        assertEquals(setOf(5, 8), composer.gaps("nihaoshijie", "你好 shi jie"))
    }

    @Test fun zhPartialPickLeavesTheRestComposing() {
        type("nihao")
        // 你 covers "ni": the menu is 你好, 拟好, then the words of the prefix
        val ni = FakeRime.menu().indexOfFirst { it.text == "你" }
        ime.onCandidate(ni); idle()
        assertEquals("nothing is committed until the whole input is chosen", "", text)
        assertEquals("hao", FakeRime.input)
        ime.onCandidate(1); idle()
        assertEquals("你号", text)
    }

    @Test fun zhBackspaceEditsPinyinFirstThenTheField() {
        type("nihao ")
        assertEquals("你好", text)
        type("ni")
        back(2)
        assertEquals("backspace took the pinyin, not the text", "你好", text)
        assertEquals("", FakeRime.input)
        back()
        assertEquals("你", text)
    }

    @Test fun zhNewCompositionHandsRimeTheChineseBeforeTheCaret() {
        // 上文感知: the grammar model weighs the first word by what it follows
        fieldHas("今天天气")
        type("ni")
        assertEquals("今天天气", FakeRime.context)
        type(" ")
        type("h")
        assertEquals("今天天气你", FakeRime.context)
        // the later letters of the same composition do not hand it again
        FakeRime.context = null
        type("ao")
        assertEquals(null, FakeRime.context)
        type(" ")
        assertEquals("今天天气你好", text)
        // what comes after punctuation or Latin starts afresh
        fieldHas("好的。")
        type("ni")
        assertEquals("", FakeRime.context)
        type(" ")
        fieldHas("ok 你好")
        type("shijie")
        assertEquals("你好", FakeRime.context)
    }

    @Test fun zhEnterCommitsTheLettersAsTyped() {
        type("nihao\n")
        assertEquals("nihao", text)
        assertEquals("", FakeRime.input)
    }

    @Test fun zhAtSignTurnsPinyinIntoAnAddress() {
        type("kk@")
        assertEquals("kk@", text)
        assertEquals("", FakeRime.input)
    }

    @Test fun zhPunctuationFinishesTheCompositionFirst() {
        type("nihao")
        val k = Key(main = Output.of("，")); ime.onOutput(k, k.main!!); idle()
        assertEquals("你好，", text)
        // after a digit the mark goes in half-width
        fieldHas("3")
        ime.onOutput(k, k.main); idle()
        assertEquals("3,", text)
    }

    @Test fun zhCorrectedSpellingCommitsTheWordAndIsMarked() {
        type("nihap")
        val menu = FakeRime.menu()
        assertEquals("你好", menu.first().text)
        // the note under the candidate says which key slipped
        val notes = ZhComposer(ctx, Prefs(ctx)).annotations(menu.map { it.text }, menu.map { it.comment })
        assertEquals("p→o", notes.first())
        type(" ")
        assertEquals("你好", text)
    }

    @Test fun zhCompositionIsCommittedWhenTheLanguageChanges() {
        type("nihao")
        lang("ru")
        assertEquals("ru", ime.language)
        assertEquals("the highlighted candidate goes in, the pinyin is not lost", "你好", text)
        assertEquals("", FakeRime.input)
    }

    @Test fun zhLettersWithoutRimeStillReachTheField() {
        RimeEngine_notReady()
        type("ab")
        assertEquals("ab", text)
        FakeRime.ready()
    }

    private fun RimeEngine_notReady() =
        com.kk.shurufa.rime.RimeEngine::class.java.getDeclaredField("state").apply { isAccessible = true }
            .set(null, com.kk.shurufa.rime.RimeEngine.State.PREPARING)

    // ---- Русский ------------------------------------------------------------------------------

    @Test fun ruCapitalisedAtStartAndTypedAsIs() {
        lang("ru")
        assertEquals(Panel.LETTERS, ime.panel)
        type("привет как")
        assertEquals("the sentence start is capitalised, the rest is not", "Привет как", text)
    }

    @Test fun ruSlipCorrectedOnSpaceAndBackspacePutsItBack() {
        lang("ru")
        waitForWords("п")
        type("ну ")
        type("рпивет ")
        assertEquals("Ну привет ", text)
        back()
        assertEquals("Ну рпивет", text)
        type(" ")
        assertEquals("a word put back is not corrected again", "Ну рпивет ", text)
    }

    @Test fun ruCompletionPickedAndPunctuationBeforeItsSpace() {
        lang("ru")
        waitForWords("п")
        type("ну ")
        type("спас")
        val i = predictions().indexOf("спасибо")
        assertTrue("спасибо is offered for спас: ${predictions()}", i >= 0)
        ime.onCandidate(-1 - i); idle()
        assertEquals("Ну спасибо ", text)
        type(",")
        assertEquals("the comma goes before the space the pick added", "Ну спасибо, ", text)
    }

    // ---- English ------------------------------------------------------------------------------

    @Test fun enCompletionPickedThenSentenceEndCapitalises() {
        lang("en")
        waitForWords("t")
        type("so ")
        type("hel")
        val i = predictions().indexOf("hello")
        assertTrue("hello is offered for hel: ${predictions()}", i >= 0)
        ime.onCandidate(-1 - i); idle()
        assertEquals("So hello ", text)
        type(".")
        assertEquals("So hello. ", text)
        type("yes")
        assertEquals("So hello. Yes", text)
    }

    @Test fun enSlipCorrectedAndOriginalChipPutsItBack() {
        lang("en")
        waitForWords("t")
        type("so ")
        type("teh ")
        assertEquals("So the ", text)
        assertEquals("the word as typed is offered first", "teh", predictions().first())
        ime.onCandidate(-1); idle()
        assertEquals("So teh ", text)
    }

    @Test fun movingTheCaretDismissesThePreviousCompletion() {
        lang("en")
        waitForWords("t")
        fieldHas("We have ")
        type("th")
        assertTrue("the" in predictions())
        val end = text.length
        Selection.setSelection(field.text, 2)
        ime.onUpdateSelection(end, end, 2, 2, -1, -1)
        assertTrue(predictions().isEmpty())
        ime.onCandidate(-1)
        assertEquals("We have th", text)
    }

    @Test fun cancellingAQuickInsertRestoresTheOriginalLanguage() {
        lang("ru")
        fieldHas("Сегодня ")
        ime.onTool(Tool.QUICK)
        val quick = KkImeService::class.java.getDeclaredField("quickPanel")
            .apply { isAccessible = true }.get(ime) as com.kk.shurufa.keyboard.QuickPanel
        quick.onTile?.invoke("date")
        assertEquals("rq", FakeRime.input)
        back(2)
        assertEquals("ru", ime.language)
        assertEquals("Сегодня ", text)
    }

    @Test fun eachClipboardVisitGetsFiveSecondsButNeverBeyondFiveMinutes() {
        val clip = KkImeService::class.java.getDeclaredField("clipboard")
            .apply { isAccessible = true }.get(ime) as ClipboardFeature
        val manager = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        fun waitMs(n: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(n))
        fun revisit() { ime.onTool(Tool.QUICK); ime.onTool(Tool.QUICK) }
        revisit()
        manager.setPrimaryClip(ClipData.newPlainText("text", "早安"))
        idle()
        assertEquals("早安", clip.chip()?.text)
        waitMs(5100)
        repeat(3) { ime.syncBar() }
        assertNull(clip.chip())
        waitMs(6000)
        revisit()
        waitMs(4500)
        assertEquals("早安", clip.chip()?.text)
        waitMs(600)
        assertNull(clip.chip())
        revisit()
        assertNull(clip.chip())
        manager.setPrimaryClip(ClipData.newPlainText("text", "别忘了"))
        idle()
        clip.hidePreview()
        waitMs(298000)
        ime.syncBar()
        assertEquals("别忘了", clip.chip()?.text)
        waitMs(2100)
        assertNull(clip.chip())
        revisit()
        assertNull(clip.chip())
    }

    @Test fun disabledLanguageIsAvailableOnlyInThisField() {
        val prefs = Prefs(ctx)
        prefs.put(Prefs.LANGUAGES, "ru")
        lang("ru")
        val globe = Key(fn = Fn.LANGUAGE)
        val menu = ime.longOptions(globe)
        assertEquals(setOf("§lang:ru", "§lang:zh", "§lang:en"), menu.map { it.text }.filter { it.startsWith("§lang:") }.toSet())
        ime.onOption(globe, menu.single { it.text == "§lang:en" })
        assertEquals("en", ime.language)
        assertEquals(listOf("ru"), prefs.languages)
        ime.onFunction(globe)
        assertEquals("ru", ime.language)
        lang("zh")
        val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; packageName = "test.app" }
        ime.onStartInputView(info, true)
        assertEquals("zh", ime.language)
        ime.onStartInputView(info, false)
        assertEquals("ru", ime.language)
    }

    @Test fun generatedPairsCanNestAndUndoRestoresTheInteriorCaret() {
        field.exposeSelection = true
        type("（《")
        assertEquals("（《》）", text)
        back()
        assertEquals("（）", text)
        ime.editor.undo()
        assertEquals("（《》）", text)
        assertEquals(2, Selection.getSelectionStart(field.text))
        back(2)
        assertEquals("", text)
        type("【好】")
        assertEquals("【好】", text)
        assertEquals(3, Selection.getSelectionStart(field.text))
    }

    @Test fun pairBeforeProseWrapSelectionAndLeaveManualCloserAlone() {
        field.exposeSelection = true
        fun set(s: String, a: Int, b: Int = a) {
            fieldHas(s)
            Selection.setSelection(field.text, a, b)
            ime.onUpdateSelection(s.length, s.length, a, b, -1, -1)
        }
        set("读这本书。", 1)
        type("《")
        assertEquals("读《这本书。", text)
        set("读这本书。", 1, 4)
        type("《")
        assertEquals("读《这本书》。", text)
        ime.editor.undo()
        assertEquals("读这本书。", text)
        set("读。", 1)
        type("“")
        assertEquals("读“”。", text)
        set("文（）", 2)
        back()
        assertEquals("文）", text)
        set("左）", 1)
        type("（")
        assertEquals("左（）", text)
        back()
        assertEquals("左）", text)
    }

    @Test fun doubleChinesePeriodAfterAppSelectionUpdates() {
        field.exposeSelection = true
        fieldHas("好")
        type("。")
        ime.onUpdateSelection(1, 1, 2, 2, -1, -1)
        type("。")
        assertEquals("好……", text)
        back()
        assertEquals("好", text)
    }

    @Test fun clipboardPreviewHasTwoAppearancesAndExpiresWithoutAnotherKey() {
        val clipboard = KkImeService::class.java.getDeclaredField("clipboard")
            .apply { isAccessible = true }.get(ime) as ClipboardFeature
        val manager = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        Prefs(ctx).put(Prefs.CLIP_SUGGEST, true)
        // Clear the startup greeting so the preview actually occupies the bar on the first copy.
        ime.onTool(Tool.QUICK); ime.onTool(Tool.QUICK)
        val long = "这是一段很长的剪贴板文本🙂".repeat(10_000)
        manager.setPrimaryClip(ClipData.newPlainText("text", long))
        idle()
        val first = clipboard.chip()!!
        assertTrue(first.text.length <= 97 && first.text.endsWith("…"))
        ime.syncBar(); ime.syncBar()
        assertEquals(first, clipboard.chip())
        ime.onTool(Tool.QUICK); ime.onTool(Tool.QUICK)
        assertEquals(first, clipboard.chip())
        ime.onTool(Tool.QUICK); ime.onTool(Tool.QUICK)
        assertNull(clipboard.chip())

        manager.setPrimaryClip(ClipData.newPlainText("text", "验证码 482913"))
        idle()
        assertEquals("482913", clipboard.chip()?.text)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertNull(clipboard.chip())
    }

    @Test
    @Config(shadows = [ShadowTranslateService::class], instrumentedPackages = ["com.kk.shurufa.online"])
    fun translationDiscardsOldLanguageResultsAndDoesNotCarryOverEnter() {
        ShadowTranslateService.calls.clear()
        lang("en")
        ime.openSink(Sink.TRANSLATE, "Hello")
        val strip = translation().strip
        type("\n\n")
        val first = ShadowTranslateService.calls.single()
        assertEquals("Hello", first.text)
        strip.onChoice?.invoke("to:fr")
        first.done(Result.success("旧译文"))
        assertEquals("", strip.page.answer)
        assertEquals("", text)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
        val second = ShadowTranslateService.calls.last()
        assertEquals("fr", second.target)
        second.done(Result.success("Bonjour"))
        assertEquals("Bonjour", strip.page.answer)
        assertEquals("", text)
        assertEquals(Sink.TRANSLATE, ime.sink)
        strip.onAct?.invoke("put")
        assertEquals("Bonjour", text)
        assertNull(ime.sink)
    }

    @Test
    @Config(shadows = [ShadowTranslateService::class], instrumentedPackages = ["com.kk.shurufa.online"])
    fun translationKeepsTheResultWhenTheOriginalSelectionMoves() {
        ShadowTranslateService.calls.clear()
        fieldHas("Hello there")
        Selection.setSelection(field.text, 0, 5)
        ime.onUpdateSelection(11, 11, 0, 5, -1, -1)
        ime.openSink(Sink.TRANSLATE)
        val strip = translation().strip
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
        ShadowTranslateService.calls.single().done(Result.success("Bonjour"))
        assertEquals("替换原文", strip.page.main?.label)
        Selection.setSelection(field.text, 6, 11)
        ime.onUpdateSelection(0, 5, 6, 11, -1, -1)
        strip.onAct?.invoke("put")
        assertEquals("Hello there", text)
        assertEquals("Bonjour", strip.page.answer)
        assertEquals("插入译文", strip.page.main?.label)
    }

    @Test
    @Config(shadows = [ShadowToolAi::class], instrumentedPackages = ["com.kk.shurufa.ime"])
    fun changingRewriteTextRejectsTheOldCompletionAndEnterDoesNotDuplicateTheRequest() {
        ShadowToolAi.calls.clear()
        Prefs(ctx).apply { put(Prefs.AUTO_CAP, false); put(Prefs.AI_KEY, "local-test-fixture") }
        lang("en")
        ime.openStrip("rewrite")
        type("brief\n\n")
        val strip = translation().strip
        val first = ShadowToolAi.calls.single()
        type("er")
        first.done(Result.success("旧改写"))
        assertEquals("", strip.page.answer)
        assertEquals("the ↵ before was for the text before", "", text)
        type("\n")
        val second = ShadowToolAi.calls.last()
        assertEquals("briefer", second.source)
        assertEquals("", text)
        second.done(Result.success("新的改写结果"))
        assertEquals("新的改写结果", text)
        assertNull(ime.sink)
    }

    @Test fun chatKeepsUnsentTextAndRestoresTheRewriteDraftWhenSwitchingModes() {
        Prefs(ctx).put(Prefs.AUTO_CAP, false)
        lang("en")
        ime.openStrip("rewrite")
        type("draft")
        val strip = translation().strip
        strip.onChoice?.invoke("say")
        type("briefer")
        strip.onMode?.invoke("chat")
        assertEquals("", ime.query.toString())
        type("hello\n")
        assertEquals("hello", ime.query.toString())
        strip.onMode?.invoke("rewrite")
        assertEquals("draft", ime.query.toString())
        strip.onMode?.invoke("chat")
        assertEquals("hello", ime.query.toString())
        assertEquals("", text)
    }

    @Test fun draftsStayWithTheStripAndGoWithTheField() {
        Prefs(ctx).put(Prefs.AUTO_CAP, false)
        lang("en")
        ime.openStrip("rewrite")
        type("rewrite draft")
        val tool = translation()
        tool.switchTo("chat")
        type("unsent")
        ime.queryCaret = 2
        tool.switchTo("rewrite")
        assertEquals("rewrite draft", ime.query.toString())
        tool.switchTo("chat")
        assertEquals("unsent", ime.query.toString())
        assertEquals(2, ime.queryCaret)
        ime.onFinishInputView(true)
        assertEquals("", ime.query.toString())
        assertEquals(null, ime.sink)
        ime.openStrip("chat")
        assertEquals("", ime.query.toString())
    }

    private fun edit(fn: Fn) {
        val panel = KkImeService::class.java.getDeclaredField("editPanel")
            .apply { isAccessible = true }.get(ime) as com.kk.shurufa.keyboard.EditPanel
        panel.onAction!!.invoke(fn)
    }

    /** 开头 or 结尾 held: the edge of this line, where a tap goes to the edge of the text. */
    private fun holdEdge(end: Boolean) {
        val panel = KkImeService::class.java.getDeclaredField("editPanel")
            .apply { isAccessible = true }.get(ime) as com.kk.shurufa.keyboard.EditPanel
        panel.onLineEdge!!.invoke(end)
    }

    private fun caret() = Selection.getSelectionStart(field.text) to Selection.getSelectionEnd(field.text)

    @Test fun backspaceAndUndoAgreeOnVisibleCharacters() {
        val editor = ime.editor
        for (app in listOf("test.app", "com.samsung.android.app.notes")) {
            editor.app = app
            for (exposed in listOf(false, true)) {
                field.exposeSelection = exposed
                for (unit in listOf("👨‍👩‍👧‍👦", "👩🏽‍💻", "🇨🇳", "е\u0301", "❤️", "\r\n")) {
                    fieldHas("甲" + unit + "乙")
                    val end = 1 + unit.length
                    Selection.setSelection(field.text, end)
                    editor.onSelection(end, end)
                    assertTrue(editor.deleteBackward())
                    assertEquals("$app ($exposed) $unit", "甲乙", text)
                    assertEquals(1 to 1, caret())
                    editor.undo()
                    assertEquals("甲" + unit + "乙", text)
                    assertEquals(end to end, caret())
                }
            }
        }
    }

    @Test fun deletingJoinedEmojiKeepsEarlierChineseSyllablesAligned() {
        fieldHas("")
        val editor = ime.editor
        editor.type("海", syllables = listOf("hai"))
        editor.type("👩🏽‍💻")
        editor.deleteBackward()
        assertEquals("海", text)
        editor.deleteBackward()
        assertEquals("", text)
        assertEquals(listOf("hai"), editor.deletedRun.toList())
    }

    @Test fun offsetOnlyEditorsReverseSelectionsByGraphemeAndKeepTheAnchor() {
        field.exposeSelection = false
        val left = "甲👩🏽‍💻"
        val right = "е\u0301"
        fieldHas(left + right + "\r\n末")
        val anchor = left.length
        Selection.setSelection(field.text, anchor)
        ime.editor.onSelection(anchor, anchor)
        ime.editor.selectMode = true
        edit(Fn.LEFT)
        assertEquals(anchor to 1, caret())
        edit(Fn.RIGHT)
        assertEquals(anchor to anchor, caret())
        edit(Fn.RIGHT)
        assertEquals(anchor to anchor + right.length, caret())
        edit(Fn.RIGHT)
        assertEquals(anchor to anchor + right.length + 2, caret())
        holdEdge(end = false)
        assertEquals(anchor to anchor + right.length + 2, caret())
        edit(Fn.LEFT)
        assertEquals(anchor to anchor + right.length, caret())
        holdEdge(end = false)
        assertEquals(anchor to 0, caret())
        holdEdge(end = true)
        assertEquals(anchor to anchor + right.length, caret())
    }

    /** 开头 and 结尾 go to the ends of the text, as they say; held, to the ends of the line. */
    @Test fun startAndEndMeanTheWholeTextAndHeldTheLine() {
        for (exposed in listOf(true, false)) {
            field.exposeSelection = exposed
            fieldHas("第一行\n第二行甲乙\n第三行")
            Selection.setSelection(field.text, 7)
            ime.editor.onSelection(7, 7)
            ime.onTool(Tool.CURSOR)
            holdEdge(end = false)
            assertEquals("line start, exposed=$exposed", 4 to 4, caret())
            holdEdge(end = true)
            assertEquals("line end, exposed=$exposed", 9 to 9, caret())
            edit(Fn.HOME)
            assertEquals("text start, exposed=$exposed", 0 to 0, caret())
            // an editor that does not show its text is asked to go there itself (Ctrl+End), which this field does not do
            if (exposed) { edit(Fn.END); assertEquals("text end", 13 to 13, caret()) }
            ime.onTool(Tool.CURSOR)
        }
    }

    @Test fun clearingAndUndoRestoresFormattedTextAndDirectionalSelection() {
        for (exposed in listOf(false, true)) {
            field.exposeSelection = exposed
            fieldHas("甲🦈乙")
            field.text.setSpan(android.text.style.UnderlineSpan(), 1, 3, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            Selection.setSelection(field.text, 3, 1)
            ime.editor.onSelection(3, 1)
            assertTrue(ime.editor.clearAll())
            assertEquals("", text)
            ime.editor.undo()
            assertEquals("甲🦈乙", text)
            assertEquals(3 to 1, caret())
            assertEquals(1, field.text.getSpans(1, 3, android.text.style.UnderlineSpan::class.java).size)
        }
        field.windowStart = 1
        assertTrue(!ime.editor.clearAll())
        assertEquals("甲🦈乙", text)
        assertEquals(3 to 1, caret())
    }

    @Test fun directionalSelectionSurvivesHistoryAndAnImmediateReverse() {
        field.exposeSelection = true
        fieldHas("一行\r\n甲🦈乙丙\n结尾")
        Selection.setSelection(field.text, 7)
        ime.onTool(Tool.CURSOR)
        edit(Fn.SELECT)
        holdEdge(end = false)
        assertEquals(7 to 4, caret())
        assertEquals("甲🦈", ime.editor.selectedText())
        repeat(4) {
            ime.onTool(Tool.CLIPBOARD)
            assertEquals(Panel.CLIPBOARD, ime.panel)
            ime.onTool(Tool.CLIPBOARD)
            assertEquals(Panel.CURSOR, ime.panel)
            assertEquals(7 to 4, caret())
            assertTrue(ime.editor.selectMode)
            assertEquals(7 to 4, ime.editor.selStart to ime.editor.selEnd)
        }
        holdEdge(end = true)
        assertEquals(7 to 9, caret())
        assertEquals("乙丙", ime.editor.selectedText())
        holdEdge(end = false)
        edit(Fn.RIGHT)
        assertEquals(7 to 5, caret())
        edit(Fn.COPY)
        assertEquals("🦈", ctx.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text.toString())
        assertEquals(5 to 5, caret())
        assertTrue(!ime.editor.selectMode)
    }

    @Test fun documentEdgesPreserveSelectionAnchorAcrossLines() {
        field.exposeSelection = true
        fieldHas("甲乙\n丙🦈丁\n末")
        Selection.setSelection(field.text, 4)
        ime.editor.onSelection(4, 4)
        ime.editor.selectMode = true
        ime.editor.documentEdge(false)
        assertEquals(4 to 0, caret())
        ime.editor.documentEdge(true)
        assertEquals(4 to field.text.length, caret())
        ime.editor.selectMode = false
        ime.editor.documentEdge(false)
        assertEquals(0 to 0, caret())
    }

    @Test fun explicitLineBreaksEmptyLinesAndOffsetOnlyEditors() {
        val cases = listOf(0 to (0 to 1), 1 to (0 to 1), 3 to (3 to 3), 4 to (4 to 7),
            6 to (4 to 7), 8 to (8 to 9), 10 to (10 to 10))
        for (exposed in listOf(true, false)) {
            field.exposeSelection = exposed
            fieldHas("A\r\n\nXYZ\u2028B\n")
            for ((p, edges) in cases) {
                Selection.setSelection(field.text, p)
                ime.editor.onSelection(p, p)
                ime.editor.lineEdge(false)
                assertEquals(edges.first to edges.first, caret())
                ime.editor.lineEdge(true)
                assertEquals(edges.second to edges.second, caret())
            }
        }
    }

    @Test fun formatModesAndUndoRestoreTheSourceStyle() {
        field.exposeSelection = true
        val manager = ctx.getSystemService(ClipboardManager::class.java)
        val prefs = Prefs(ctx)
        prefs.put(Prefs.CLIP_PLAIN, false)
        fieldHas("甲乙丙")
        field.text.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 1, 2, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        Selection.setSelection(field.text, 2, 1)
        ime.onTool(Tool.CURSOR)
        edit(Fn.CUT)
        assertEquals("甲丙", text)
        val rich = manager.primaryClip!!.getItemAt(0)
        val html = requireNotNull(rich.htmlText)
        val back = android.text.Html.fromHtml(html, android.text.Html.FROM_HTML_MODE_COMPACT)
        assertEquals("乙", back.toString().trim())
        assertEquals(android.graphics.Typeface.BOLD, back.getSpans(0, 1, android.text.style.StyleSpan::class.java).single().style)
        assertTrue(ime.editor.toolUndo()!!.invoke())
        assertEquals("甲乙丙", text)
        assertEquals(1, field.text.getSpans(1, 2, android.text.style.StyleSpan::class.java).size)
        Selection.setSelection(field.text, 3)
        edit(Fn.PASTE)
        assertEquals("甲乙丙乙", text)
        assertEquals(1, field.text.getSpans(3, 4, android.text.style.StyleSpan::class.java).size)
        prefs.put(Prefs.CLIP_PLAIN, true)
        edit(Fn.PASTE)
        assertEquals("甲乙丙乙乙", text)
        assertEquals(0, field.text.getSpans(4, 5, android.text.style.StyleSpan::class.java).size)
        Selection.setSelection(field.text, 1, 2)
        edit(Fn.COPY)
        assertNull(manager.primaryClip!!.getItemAt(0).htmlText)
        assertTrue(manager.primaryClip!!.getItemAt(0).text is String)
    }

    @Test fun htmlFromAnotherAppSurvivesQuickPasteWithoutChangingTheDisplayedBody() {
        val manager = ctx.getSystemService(ClipboardManager::class.java)
        Prefs(ctx).apply { put(Prefs.CLIP_PLAIN, false); put(Prefs.CLIP_SUGGEST, true) }
        fieldHas("")
        ime.onTool(Tool.QUICK); ime.onTool(Tool.QUICK)
        manager.setPrimaryClip(ClipData.newHtmlText("rich", "一行🦈", "<p><b>一行</b>🦈</p>"))
        idle()
        ime.onClipChip("一行🦈")
        assertEquals("一行🦈", text)
        assertEquals(android.graphics.Typeface.BOLD, field.text.getSpans(0, 2, android.text.style.StyleSpan::class.java).single().style)
        manager.setPrimaryClip(ClipData.newHtmlText("rich", "资料", "<p><a href='https://example.org'>资料</a></p>"))
        ime.onFunction(Key(fn = Fn.PASTE))
        assertEquals("一行🦈资料", text)
        assertEquals("https://example.org", field.text.getSpans(4, 6, android.text.style.URLSpan::class.java).single().url)
        manager.setPrimaryClip(ClipData.newHtmlText("rich", "预览", "<b>别的正文</b>"))
        ime.onFunction(Key(fn = Fn.PASTE))
        assertEquals("一行🦈资料预览", text)
        assertEquals(0, field.text.getSpans(6, 8, android.text.style.StyleSpan::class.java).size)
        Prefs(ctx).put(Prefs.CLIP_PLAIN, true)
        manager.setPrimaryClip(ClipData.newHtmlText("rich", "纯", "<b>纯</b>"))
        ime.onFunction(Key(fn = Fn.PASTE))
        assertEquals("一行🦈资料预览纯", text)
        assertEquals(0, field.text.getSpans(8, 9, android.text.style.StyleSpan::class.java).size)
    }

    @Test fun literalPasteAndDictationEachUndoOnlyTheirOwnSelection() {
        field.exposeSelection = true
        fieldHas("今天出发")
        val manager = ctx.getSystemService(ClipboardManager::class.java)
        manager.setPrimaryClip(ClipData.newPlainText("plain", "‸(🦈)\n"))
        Selection.setSelection(field.text, 0, 2)
        ime.onFunction(Key(fn = Fn.PASTE))
        assertEquals("‸(🦈)\n出发", text)
        assertTrue(ime.editor.toolUndo()!!.invoke())
        assertEquals("今天出发", text)
        Selection.setSelection(field.text, 0, 2)
        assertTrue(ime.editor.commitVoice(0, "周四"))
        assertEquals("周四出发", text)
        assertTrue(ime.editor.toolUndo()!!.invoke())
        assertEquals("今天出发", text)
        Selection.setSelection(field.text, 2)
        assertTrue(ime.editor.commitVoice(2, "明天"))
        assertTrue(ime.editor.toolUndo()!!.invoke())
        assertEquals("今天出发", text)
    }

    @Test fun cutUndoRejectsDifferentSurroundingsAndPrivateFieldsStayPrivate() {
        field.exposeSelection = true
        fieldHas("你今天出发")
        Selection.setSelection(field.text, 1, 3)
        ime.onFunction(Key(fn = Fn.CUT))
        assertEquals("你出发", text)
        val undo = ime.editor.toolUndo()!!
        field.text.replace(0, 1, "我")
        Selection.setSelection(field.text, 1)
        assertTrue(!undo())
        assertEquals("我出发", text)
        ime.onStartInputView(EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            packageName = "test.app"
        }, false)
        assertTrue(ime.voiceLocalOnly)
        Selection.setSelection(field.text, 0, 1)
        ime.onFunction(Key(fn = Fn.COPY))
        val clip = ctx.getSystemService(ClipboardManager::class.java).primaryClip!!
        assertTrue(clip.description.extras!!.getBoolean("android.content.extra.IS_SENSITIVE"))
        ime.editor.secret = true
        assertTrue(!ime.editor.commitVoice(0, "秘密"))
        assertNull(ime.editor.copySelection(true))
        assertEquals("我出发", text)
    }

    @Test fun toolUndoIsBoundToOneWriteAndOnePosition() {
        field.exposeSelection = true
        fieldHas("今天出发")
        Selection.setSelection(field.text, 0, 2)
        assertTrue(ime.editor.replaceMatched("明天", "今天", wholeField = false))
        val undo = ime.editor.toolUndo()!!
        assertEquals("明天出发", text)
        assertTrue(undo())
        assertEquals("今天出发", text)
        assertTrue(!undo())
        fieldHas("好")
        ime.editor.type("的")
        assertTrue(ime.editor.insertAfterSelection("呀"))
        assertTrue(ime.editor.toolUndo()!!.invoke())
        assertEquals("好的", text)
        assertTrue(ime.editor.insertAfterSelection("好的"))
        val moved = ime.editor.toolUndo()!!
        Selection.setSelection(field.text, 2)
        assertTrue(!moved())
        assertEquals("好的好的", text)
        Selection.setSelection(field.text, 4)
        field.text.replace(2, 4, "今天")
        assertTrue(!moved())
        assertEquals("好的今天", text)
    }

    @Test fun theToolsShareTheTextAndItsCaretAndChatKeepsItsOwn() {
        Prefs(ctx).put(Prefs.AUTO_CAP, false)
        lang("en")
        ime.openStrip("translate")
        type("draft")
        val tool = translation()
        tool.switchTo("rewrite")
        assertEquals("draft", ime.query.toString())
        type("ing")
        tool.strip.onCaret?.invoke(3)
        tool.switchTo("chat")
        type("question")
        tool.switchTo("translate")
        assertEquals("drafting", ime.query.toString())
        assertEquals(3, ime.queryCaret)
        tool.switchTo("chat")
        assertEquals("question", ime.query.toString())
        ime.closeSink()
        ime.openStrip("chat")
        assertEquals("", ime.query.toString())
    }

    /** 剪贴板: a clip pasted, the keys are back; taken back with 撤销, so is the panel, as it was left. */
    @Test fun aPasteReturnsToTheKeysAndItsUndoToTheClipboard() {
        field.exposeSelection = true
        fieldHas("前")
        fun part(name: String) = ClipboardFeature::class.java.getDeclaredField(name).apply { isAccessible = true }
        val clip = KkImeService::class.java.getDeclaredField("clipboard").apply { isAccessible = true }.get(ime) as ClipboardFeature
        val bar = KkImeService::class.java.getDeclaredField("bar").apply { isAccessible = true }.get(ime) as com.kk.shurufa.keyboard.CandidateBar
        fun undo() { bar.javaClass.getDeclaredMethod("tap", String::class.java).apply { isAccessible = true }.invoke(bar, "toolUndo"); idle() }
        clip.clips.entries().forEach { clip.clips.remove(it.text) }
        for (t in (1..14).map { "第 $it 条，稍微长一点的内容" } + listOf("https://kk.example/a", "https://kk.example/b", "好的，明天见")) clip.clips.add(t)
        ime.onTool(Tool.CLIPBOARD); idle()
        val strip = part("strip").get(clip) as com.kk.shurufa.keyboard.ClipStrip
        strip.measure(android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(600, android.view.View.MeasureSpec.EXACTLY))
        strip.layout(0, 0, 1080, 600)
        strip.position = 180f
        assertEquals("it scrolls", 180f, strip.position, 1f)
        strip.onTap!!.invoke(3); idle()
        assertEquals("back on the keys", Panel.LETTERS, ime.panel)
        assertTrue(text, text.startsWith("前第 "))
        undo()
        assertEquals("前", text)
        assertEquals("taken back: the clipboard again", Panel.CLIPBOARD, ime.panel)
        assertEquals("where it was scrolled to", 180f, strip.position, 1f)
        // under a filter: the filter is still on
        part("filter").set(clip, com.kk.shurufa.ime.ClipKind.LINK); clip.refresh(); idle()
        strip.onTap!!.invoke(0); idle()
        assertEquals(Panel.LETTERS, ime.panel)
        assertTrue(text, text.startsWith("前https://"))
        undo()
        assertEquals("前", text)
        assertEquals(Panel.CLIPBOARD, ime.panel)
        assertEquals(com.kk.shurufa.ime.ClipKind.LINK, part("filter").get(clip))
        // opened from the numbers, it goes back to the numbers
        ime.onTool(Tool.CLIPBOARD); idle()
        ime.show(Panel.NUM); ime.onTool(Tool.CLIPBOARD); idle()
        strip.onTap!!.invoke(0); idle()
        assertEquals(Panel.NUM, ime.panel)
    }

    @Test fun chatWritesOnlyItsBodyAndTheUndoButtonRestoresTheField() {
        field.exposeSelection = true
        fieldHas("笔记")
        ime.openStrip("chat")
        val tool = translation()
        val kay = AiFeature::class.java.getDeclaredField("kay").apply { isAccessible = true }
            .get(tool.ai) as com.kk.shurufa.ime.Kay
        kay.heard("什么是实数？", "*游过来吐了个小泡泡*\n\n**实数**包括有理数和无理数。")
        tool.sync()
        tool.strip.onAct?.invoke("insert")
        assertEquals("笔记实数包括有理数和无理数。", text)
        assertNull(ime.sink)
        val bar = KkImeService::class.java.getDeclaredField("bar").apply { isAccessible = true }.get(ime)
        bar.javaClass.getDeclaredMethod("tap", String::class.java).apply { isAccessible = true }.invoke(bar, "toolUndo")
        assertEquals("笔记", text)
        ime.openStrip("chat")
        tool.strip.onAct?.invoke("insert")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(4100))
        bar.javaClass.getDeclaredMethod("tap", String::class.java).apply { isAccessible = true }.invoke(bar, "toolUndo")
        assertEquals("笔记实数包括有理数和无理数。", text)
    }

    @Test fun toolDraftKeepsChineseCandidatesAndEditingOutOfTheAppField() {
        Prefs(ctx).put(Prefs.ZH_PREEDIT_INLINE, true)
        fieldHas("原文")
        ime.openStrip("rewrite")
        type("nihao")
        assertEquals("原文", text)
        ime.onExpand()
        assertEquals(Panel.CANDIDATES, ime.panel)
        assertEquals(Sink.TRANSLATE, ime.sink)
        ime.onCandidate(0)
        assertEquals("你好", ime.query.toString())
        assertEquals(Panel.LETTERS, ime.panel)
        ime.onFunction(Key(fn = Fn.NUM))
        type("12")
        ime.onBackspaceRepeat()
        assertEquals("你好1", ime.query.toString())
        ime.onBackspaceGesture(com.kk.shurufa.keyboard.BackspaceSwipe.CLEAR)
        assertEquals("", ime.query.toString())
        ime.onBackspaceGesture(com.kk.shurufa.keyboard.BackspaceSwipe.UNDO)
        assertEquals("你好1", ime.query.toString())
        assertEquals("原文", text)
    }

    // ---- across languages ---------------------------------------------------------------------

    @Test fun mixedSentenceAcrossTheThreeLanguages() {
        type("zhongwen ")
        lang("ru")
        type(" да ")
        lang("en")
        type("ok")
        lang("zh")
        type("nihao ")
        assertEquals("中文 да ok你好", text)
        assertEquals("", FakeRime.input)
    }
}

/** Supplies late completions even after cancellation to check the tool's UI guards. */
@Implements(TranslateService::class)
class ShadowTranslateService {
    data class Call(val text: String, val target: String, val done: (Result<String>) -> Unit)

    @Implementation fun translate(text: String, from: String, to: String,
        onPartial: (String) -> Unit, not: String?, done: (Result<String>) -> Unit) {
        calls += Call(text, to, done)
    }

    companion object { val calls = mutableListOf<Call>() }
}

@Implements(AiFeature::class)
class ShadowToolAi {
    data class Call(val source: String, val not: String?, val done: (Result<String>) -> Unit)
    @Implementation fun rewrite(action: AiWriter.Action, source: String, not: String?,
        onText: (String) -> Unit, done: (Result<String>) -> Unit) {
        calls += Call(source, not, done)
    }
    companion object { val calls = mutableListOf<Call>() }
}
