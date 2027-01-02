package com.kk.shurufa

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.ime.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Literal desktop librime menus with syllable boundaries and typo flags. */
@RunWith(RobolectricTestRunner::class)
class SentenceReplayTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val tones by lazy { PinyinTones(context).apply { preload() } }
    private val grammar by lazy {
        FakeRime.deployGrammar(context)
        FakeRime.whileReady { requireNotNull(SentenceGrammar.open(context)) }
    }
    private val model by lazy { SentenceModel(context.assets.open("data/sentence.kkm"), grammar) }

    @Test fun fullPinyinKeepsAlternativeBoundariesAndRecoversTwoSlips() {
        fun trace(s: String) = TouchSentence.Trace(s, CharArray(s.length), CharArray(s.length), IntArray(s.length))
        val cuts = tones.touch.suggest(trace("woquxian"), deep = true).map { it.sounds }
        assertTrue(cuts.toString(), listOf("wo","qu","xi","an") in cuts && listOf("wo","qu","xian") in cuts)
        assertEquals(listOf("wo","qu","xi","an"), tones.align("我去西安","woquxian"))
        assertNull(tones.align("我去西安","woquxianx"))
        val pairs = PhrasePairs(context.assets.open("pairs.kki").use { it.readBytes() })
        fun repaired(raw: String) = tones.touch.repair(trace(raw),
            { a,b -> pairs.words(a,b).isNotEmpty() }, { false }).map { it.spelling }
        for (raw in listOf("jintaintianqibucou", "jintintianqibcuo")) {
            val result = repaired(raw)
            assertTrue(raw + " " + result, "jintiantianqibucuo" in result)
        }
        assertTrue(repaired("jintiantianqibucuo").isEmpty())
        assertTrue(tones.touch.repair(trace("jintaintianqibucou"), { _,_ -> true }, { true }).isEmpty())
    }

    @Test fun fullPinyinSuggestsNamesTermsAndBoundaryChangesWithoutTakingFirst() {
        val lex = FullPinyinLexicon.load(context, tones, { s -> if (s == "xian") listOf("先") else emptyList() })
        fun check(first: String, raw: String, target: String) {
            val sounds = tones.align(first, raw).orEmpty()
            val found = lex.suggest(first,raw,sounds,model) { false }
            assertEquals(first, target, found?.match?.word)
            assertFalse(found!!.promote)
            assertEquals(raw, found.match.spelling)
        }
        check("先","xian","西安")
        check("我去先","woquxian","我去西安")
        check("西安","xian","先")
        for (text in listOf("长安街就在前面","去长安看朋友","今天的会议改到下午了","请问林医生明天上午出诊吗","现在用手机支付而不是现金","这里非常安静")) {
            val syllables = text.map { if (it == '长') "chang" else tones.reading(it)!!.first }
            val pick = lex.suggest(text,syllables.joinToString(""),syllables,model) { false }
            assertNull(text + " -> " + pick, pick)
        }
        check("反感","fangan","方案")
        check("张小名今天来了","zhangxiaomingjintianlaile","张小明今天来了")
        check("张小明今天来了","zhangxiaomingjintianlaile","张晓明今天来了")
        check("请立即按话给我回电话","qinglijianhuageiwohuidianhua","请李建华给我回电话")
        check("我和周子寒去吃饭","wohezhouzihanquchifan","我和周子涵去吃饭")
        val typed = "wo men yan jiu jing ge shi pei".split(" ")
        assertEquals("我们研究晶格失配", lex.suggest("我们研究经核实陪", typed.joinToString(""), typed, model) { false }?.match?.word)
        check("计算能带结够","jisuannengdaijiegou","计算能带结构")
        lex.term("张小明","zhangxiaoming",12f)
        check("张小名今天来了","zhangxiaomingjintianlaile","张小明今天来了")
        assertTrue(lex.damages("张小明今天来了","张晓明今天来了"))
        assertTrue(lex.damages("计算能带结构","计算能带解构"))
        assertFalse(lex.damages("计算能带结构","比较能带结构"))
        assertNull(lex.suggest("先","xian", listOf("xian"),model) { true })
    }

    @Test fun pairsKeepAlternativesBeyondTheMostFrequentWord() {
        val pairs = PhrasePairs(context.assets.open("pairs.kki").use { it.readBytes() })
        assertTrue(pairs.words("mian", "guan").containsAll(listOf("面馆", "免冠")))
        assertTrue(pairs.words("yao", "dian").contains("药店"))
        assertTrue(pairs.words("x", "xxxxx").isEmpty())
    }

    @Test fun compareOptionalContextDecoderWithOriginalMenus() {
        val source = System.getenv("KK_SENTENCE_DIR")
        org.junit.Assume.assumeTrue("Optional UER weights", source != null)
        val dir = SentencePack.dir(context)
        dir.mkdirs()
        for (suffix in listOf("onnx", "vocab")) {
            val part = java.io.File(source, "t9_sentence." + suffix).copyTo(java.io.File(dir, "part"), true)
            SentencePack.verify(dir, part, suffix)
        }
        SentencePack.expand(dir)
        assertTrue(SentencePack.present(dir))
        val pairs = PhrasePairs(context.assets.open("pairs.kki").use { it.readBytes() })
        val table = context.assets.open("rime/cn_dicts/8105.dict.yaml").bufferedReader().useLines { SyllableChars.read(it) }
        val chars = { s: String -> table[SyllableChars.spelled(s)].orEmpty() }
        var eligible = 0; var offered = 0; var hits = 0; var losses = 0
        var gains = 0; var regressions = 0; var unlisted = 0
        val index = RescueIndex(java.nio.ByteBuffer.wrap(context.assets.open("rescue.kki").use { it.readBytes() }))
        val fallback = PauseDecoder(model, chars, index::phrase)
        val vocab = FullPinyinLexicon.load(context, tones, chars)
        val counts = IntArray(8)
        var wordsFound = 0; var wordsRight = 0; var wordsWrong = 0
        val examples = mutableListOf<String>()
        ContextDecoder(dir, pairs).use { engine ->
            assertNull(engine.suggest("我想和咖啡", listOf("wo","xiang","he","ka","fei"), chars, tones::fullReading) { true })
            for ((text, expected) in listOf("你把合同在仔细看一边" to "你把合同再仔细看一遍",
                    "我想和咖啡在吃点面包" to "我想喝咖啡再吃点面包")) {
                val sounds = text.map { tones.reading(it)!!.first }
                val result = engine.suggest(text,sounds,chars,tones::fullReading) { false }
                assertEquals(expected, result?.match?.word)
                assertFalse(result!!.promote)
            }
            for (r in rows("sentence") + rows("sentence_blind") + rows("sentence_fresh")) {
                val sounds = Preedit.syllables(r.preedit)
                val first = r.words.first()
                if (sounds.joinToString("") != r.raw || !tones.fullReading(first, sounds) || first.length !in 5..24) continue
                eligible++
                val enhanced = engine.suggest(first, sounds, chars, { text, parts ->
                    tones.fullReading(text, parts) && !vocab.damages(first, text)
                }) { false }
                val plain = fallback.decode("", r.words, listOf(TouchSentence.Reading(sounds, 0, sounds.size)),
                    tones::fullReading, null, { false })
                val vocabPick = vocab.suggest(first, r.raw, sounds, model) { false }
                if (vocabPick != null) {
                    wordsFound++
                    if (vocabPick.match.word == r.target) wordsRight++
                    if (first == r.target) wordsWrong++
                }
                for (n in 0..1) {
                    val menu = LocalMenu(context, tones)
                    for (i in r.raw.indices) menu.record(r.raw.take(i), r.raw[i], null)
                    fun page() = menu.arrange(7, r.raw, r.preedit, r.words to r.comments, true, false,
                        model = model, allowFirst = true).first
                    val choice = if (n == 0) plain else listOfNotNull(vocabPick?.takeIf { it.margin >= 5f },
                        enhanced, plain, vocabPick).firstOrNull { it === vocabPick || !vocab.damages(first, it.match.word) }
                    page()
                    if (choice != null && menu.trace(r.raw, 7, r.preedit, deep = true) != null &&
                        menu.refine(r.raw, 7, choice, r.words, true)) counts[4*n]++
                    val shown = page()
                    if (r.target in shown.take(2)) counts[4*n+1]++
                    if (first != r.target && shown[0] == r.target) counts[4*n+2]++
                    if (first == r.target && shown[0] != first) counts[4*n+3]++
                    if (n == 1 && r.target !in r.words && r.target in shown.take(2)) examples += r.target
                }
                val result = enhanced ?: continue
                val choice = result.match.word
                assertTrue(tones.fullReading(choice, sounds))
                offered++
                if (choice == r.target) {
                    hits++
                    if (choice !in r.words) unlisted++
                    if (result.promote) gains++
                } else if (first == r.target) {
                    losses++
                    if (result.promote) regressions++
                }
            }
        }
        SentencePack.remove(dir)
        assertFalse(SentencePack.present(dir))
        println("uer eligible=$eligible offered=$offered hits=$hits losses=$losses unlisted=$unlisted gains=$gains regressions=$regressions")
        println("vocab proposed=$wordsFound right=$wordsRight wrong=$wordsWrong")
        println("uer menus=" + counts.toList() + " examples=" + examples)
        assertTrue("这附近有药店吗" in examples)
        assertTrue(counts[5] > counts[1] && counts[6] > counts[2] && counts[7] <= counts[3])
        assertTrue(hits >= 15 && gains > regressions && regressions <= 1)
    }

    @Test fun pausedWordSearchCanBuildAnUnlistedSentenceAndCancel() {
        val sounds = listOf("jin", "tian", "tian", "qi", "bu", "cuo")
        val letters = mapOf("jin" to "今金", "tian" to "田天填", "qi" to "气起", "bu" to "不", "cuo" to "错")
        val decoder = PauseDecoder(model, { letters.getValue(it).map(Char::toString) }, { null })
        assertTrue(decoder.generate("", sounds) { true }.isEmpty())
        val generated = decoder.generate("", sounds) { false }
        assertTrue("今天天气不错" in generated)
        assertTrue(generated.size <= 16)
        val menu = LocalMenu(context, tones)
        val text = sounds.joinToString("")
        val wrong = listOf("今天田气不错", "今天", "今")
        fun page() = menu.arrange(7, text, sounds.joinToString(" "), wrong to emptyList(), true, false).first
        page()
        val result = requireNotNull(decoder.decode("", wrong, listOf(TouchSentence.Reading(sounds, 0, 6)),
            tones::fullReading, null, { false }))
        assertEquals("今天天气不错", result.match.word)
        assertFalse(menu.refine(text, 8, result, wrong, true))
        assertTrue(menu.refine(text, 7, result, wrong, false))
        assertEquals(wrong[0], page()[0])
        assertEquals("今天天气不错", page()[1])
        assertEquals(result.match, menu.corrected(1, text))
        assertEquals(1, menu.original(2))
    }

    @Test fun pauseReplayChecksUnlistedWordsAndCollateralChanges() {
        val table = context.assets.open("rime/cn_dicts/8105.dict.yaml").bufferedReader().useLines { SyllableChars.read(it) }
        val index = RescueIndex(java.nio.ByteBuffer.wrap(context.assets.open("rescue.kki").use { it.readBytes() }))
        val decoder = PauseDecoder(model, { table[SyllableChars.spelled(it)].orEmpty() }, index::phrase)
        var offered = 0; var gains = 0; var losses = 0; var newHits = 0; var correct = 0
        val samples = rows("sentence") + rows("sentence_blind") + rows("sentence_fresh")
        for (r in samples) {
            val sounds = Preedit.syllables(r.preedit)
            if (r.words.isEmpty() || sounds.joinToString("") != r.raw || !tones.fullReading(r.words[0], sounds)) continue
            val result = decoder.decode("", r.words, listOf(TouchSentence.Reading(sounds, 0, sounds.size)),
                tones::fullReading, null, { false }) ?: continue
            offered++
            if (result.match.word == r.target) {
                correct++
                if (r.target !in r.words) newHits++
                if (result.promote) gains++
            } else if (result.promote && r.target == r.words[0]) losses++
        }
        println("pause rows=" + samples.size + " offered=" + offered + " correct=" + correct +
            " unlisted=" + newHits + " optGains=" + gains + " optLosses=" + losses)
        assertTrue(losses <= gains)
    }

    @Test fun grammarAndQuantizedWeightsUseTheSameIndexAsTraining() {
        assertEquals(159885, grammar.value("我想", 0, 2))
        assertEquals(119974, grammar.value("我想喝咖啡", 2, 5))
        assertEquals(0, grammar.value("未知123", 0, 5))
        assertTrue(model.gain("", "今天田气不错", "今天天气不错") > 4.5f)
        assertEquals(0f, model.gain("", "我们花更多", "我们家更多"))
        assertEquals(0f, model.gain("", "下午的例会取消了", "下午的理会取消了"))
        assertEquals(0f, model.gain("", "请帮我问问沈同学有没有空", "请帮我问问神同学有没有空"))
        assertEquals(0f, model.gain("", "我们去吃饭", "我门去吃范"))
        val neuralOnly = SentenceModel(context.assets.open("data/sentence.kkm"))
        assertTrue(neuralOnly.gain("", "今天田气不错", "今天天气不错") in 2.5f..3.5f)
        assertEquals(0f, model.gain("", "我们花更多", "我们花更多"))
        assertTrue(runCatching { SentenceModel("XXXX".byteInputStream()) }.isFailure)
    }

    @Test fun editedPartialAndCorrectedReadingsAreProtected() {
        val raw = "jintiantianqibucuo"
        val pre = "jin tian tian qi bu cuo"
        val words = listOf("今天田气不错", "今天", "今天天气不错")
        val ranker = SentenceRanker(tones)
        fun rank(input: String = raw, preedit: String = pre, comments: List<String> = emptyList(),
                 candidates: List<String> = words) =
            ranker.rank(input, preedit, "", candidates, comments, model, null, true)
        assertEquals(2, rank()?.index)
        assertNull(rank(preedit = "今天 tian qi bu cuo"))
        assertNull(rank(input = raw.dropLast(1)))
        assertNull(rank(input = "jttqbc", preedit = "j t t q b c"))
        assertNull(rank(input = "ji'ntiantianqibucuo"))
        assertNull(rank(comments = listOf("", "", "〔kk:jit>jin〕")))
        assertNull(rank(candidates = words.take(2)))
        assertNull(rank(candidates = listOf("我们花更多", "我们家更多"),
            input = "womenhuagengduo", preedit = "wo men hua geng duo"))
        val menu = LocalMenu(context, tones)
        fun arrange(w: List<String>) = menu.arrange(7, raw, pre, w to emptyList(),
            false, false, model, null, true)
        val bar = arrange(words)
        assertEquals(listOf("今天天气不错", "今天田气不错", "今天"), bar.first)
        assertEquals("整句", bar.second.first())
        val grid = words + List(297) { "更多$it" }
        assertEquals(bar.first, arrange(grid).first.take(3))
        assertEquals(bar, arrange(words))
        assertEquals(299, menu.original(299))
        assertEquals(2, menu.promoted(7, raw))
        assertNull(menu.promoted(8, raw))
        assertNull(menu.promoted(7, raw + "a"))
        menu.clear()
        assertNull(menu.promoted(7, raw))
    }

    private class Row(cells: List<String>) {
        val raw = cells[0]
        val target = cells[1]
        val preedit = cells[2]
        val words = cells.drop(3).map { it.substringBefore('|') }
        val comments = cells.drop(3).map { it.substringAfter('|', "") }
    }

    private fun rows(name: String) = requireNotNull(javaClass.getResourceAsStream("/typing/$name.tsv"))
        .bufferedReader().useLines { lines -> lines.map { Row(it.split('\t')) }.toList() }

    @Test fun touchLatticePreservesRawAndIsBoundedByActualTaps() {
        val target = "jintiantianqibucuo"
        val menu = LocalMenu(context, tones)
        val raw = "kintiantianqibucip"
        val bad = target.replaceFirst("j", "k").dropLast(1) + "p"
        fun trace(text: String, strength: Int) = TouchSentence.Trace(text, target.toCharArray(),
            CharArray(text.length), IntArray(text.length) { strength })
        assertTrue(tones.touch.suggest(trace(target, 6)).isEmpty())
        assertTrue(tones.touch.suggest(trace(bad, 2)).isEmpty())
        assertTrue(tones.touch.suggest(trace(raw, 6)).none { it.spelling == target })
        val simple = TouchSentence(setOf("jin","tian","qi","bu","cuo"))
        val reading = simple.suggest(trace(bad, 6)).single()
        assertEquals(2, reading.edits)
        assertEquals(target, reading.spelling)
        val words = listOf("今天", "今", "今天有空")
        fun page() = menu.arrange(3, bad, bad, words to emptyList(), true, false)
        bad.forEachIndexed { i, c -> menu.record(bad.take(i), c, target[i], weight = 6) }
        page()
        assertNotNull(menu.trace(bad, 3, bad))
        val match = RescueIndex.Match("今天天气不错", reading.sounds)
        assertFalse(menu.offer(bad, 2, match, words))
        assertTrue(menu.offer(bad, 3, match, words))
        val updated = page().first
        assertEquals(words.first(), updated.first())
        assertEquals(match.word, updated[2])
        assertEquals(match, menu.corrected(2, bad))
        menu.clear()
        assertFalse(menu.offer(bad, 3, match, words))
    }

    @Test fun replayLearningAcrossAYearAndHoldOutUnseenMenus() {
        var day = 20000
        val personal = PersonalLanguageModel(context) { day }
        val menu = LocalMenu(context, tones)
        var gen = 0
        val train = rows("sentence")
        val check = rows("sentence_blind") + rows("sentence_fresh")
        fun evaluate(items: List<Row>, enabled: Boolean) = items.map { r ->
            menu.arrange(++gen, r.raw, r.preedit, r.words to r.comments, false,
                enabled, model, personal.takeIf { enabled }, true).first.first()
        }
        val items = train + check
        val start = evaluate(items, false)
        val count = items.indices.count { start[it] == items[it].target }
        for (age in listOf(0, 1, 30, 180, 366)) {
            if (age == 0) repeat(10) { for (r in train) personal.learn("", r.target, true) }
            day = 20000 + age
            val result = evaluate(items, true)
            val hits = items.indices.count { result[it] == items[it].target }
            val lost = items.indices.count { start[it] == items[it].target && result[it] != start[it] }
            val held = check.indices.count { result[it + train.size] == check[it].target }
            val letters = items.sumOf { it.target.length }
            val outside = items.count { it.target !in it.words }
            println("YEAR age=$age n="+items.size+" trained="+train.size+" start=$count hits=$hits lost=$lost holdout=$held chars=$letters absent=$outside")
            if (age == 366) assertEquals(start, result)
            assertEquals(0, lost)
        }
    }

    @Test fun compareStrictRanksAndCoverage() {
        val menu = LocalMenu(context, tones)
        var gen = 0
        for (name in listOf("sentence", "sentence_blind", "sentence_fresh")) {
            val rows = rows(name)
            for (mode in 0..2) {
                var hits = 0; var two = 0; var three = 0; var coverage = 0
                var better = 0; var worse = 0
                for (r in rows) {
                    val words = menu.arrange(++gen, r.raw, r.preedit, r.words to r.comments, false,
                        false, model.takeIf { mode > 0 }, null, mode == 2).first
                    assertEquals(r.words.sorted(), words.sorted())
                    val target = r.target
                    if (mode != 2) assertEquals(r.words.first(), words.first())
                    if (words.first() == target) hits++
                    if (target in words.take(2)) two++
                    if (target in words.take(3)) three++
                    if (target in words) coverage++
                    if (words.first() != r.words.first()) {
                        if (words.first() == target) better++
                        if (r.words.first() == target) worse++
                        println("changed $name " + r.words.first() + " -> " + words.first() + " reference=$target")
                    }
                }
                println("replay $name n=" + rows.size + " mode=$mode top1=$hits top2=$two top3=$three " +
                    "coverage=$coverage gains=$better regressions=$worse")
                assertEquals(0, worse)
                if (name == "sentence") {
                    assertEquals(147, coverage)
                    assertEquals(if (mode == 2) 139 else 136, hits)
                    assertEquals(if (mode > 0) 147 else 146, two)
                }
            }
        }
    }

    /** Count a detour only if the existing recorded menu cannot supply the target.
     * Same phonetics and a single contiguous replacement. No hypothetical Rime results. */
    @Test fun replayLocalRevisionOnCapturedMenus() {
        var n = 0; var direct = 0; var missing = 0; var saved = 0
        val chars = com.kk.shurufa.ime.SyllableChars(context)
        chars.load()
        val ready = java.util.concurrent.CountDownLatch(1)
        com.kk.shurufa.ime.Background.run { ready.countDown() }
        assertTrue(ready.await(20, java.util.concurrent.TimeUnit.SECONDS))
        for (name in listOf("sentence", "sentence_blind", "sentence_fresh")) for (r in rows(name)) {
            n++
            if (r.words.first() == r.target) direct++
            if (r.target in r.words) continue
            missing++
            val first = r.words.first()
            if (r.target.length != first.length) continue
            val i = first.indices.singleOrNull { r.target[it] != first[it] } ?: continue
            val edit = com.kk.shurufa.ime.SentenceEdit.start(1, r.raw, r.preedit, first, i..i, tones) ?: continue
            edit.fill(r.words, chars.of(edit.sounds.single()), tones)
            val index = edit.choices.indexOf(r.target[i].toString())
            if (index >= 0) {
                assertEquals(r.target, edit.replace(index, 1))
                assertEquals(null, edit.replace(index, 2))
                saved++
            }
        }
        println("Local edits replay n=$n first=$direct absent=$missing reachable=$saved")
        assertTrue(n > 0 && missing > 0)
    }

    @Test fun reportWarmMenuLatency() {
        val ranker = SentenceRanker(tones)
        val samples = rows("sentence") + rows("sentence_blind") + rows("sentence_fresh")
        val lm = model
        val measured = LongArray(samples.size * 10)
        repeat(13) { loop ->
            samples.forEachIndexed { index, r ->
                val start = System.nanoTime()
                ranker.rank(r.raw, r.preedit, "", r.words, r.comments, lm, null, true)
                if (loop >= 3) measured[(loop - 3) * samples.size + index] = System.nanoTime() - start
            }
        }
        measured.sort()
        println("warm rerank n=" + measured.size + " p50ns=" + measured[measured.size / 2] +
            " p95ns=" + measured[measured.size * 95 / 100] + " p99ns=" + measured[measured.size * 99 / 100])
    }
}
