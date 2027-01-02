package com.kk.shurufa

import com.kk.shurufa.rime.RimeBridge
import com.kk.shurufa.rime.RimeEngine
import com.kk.shurufa.rime.RimeData
import com.kk.shurufa.rime.Grammar
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * A stand-in for librime in unit tests, where the native library cannot load: a tiny pinyin table
 * that behaves like Rime's session for what the typing path asks of it. Letters build the input,
 * a candidate picked consumes the pinyin it covers (你 for "ni" of "nihao" leaves "hao"), space
 * takes the first candidate, Return the letters as typed, backspace a letter. Tests use it through
 * [ShadowRimeBridge] with `@Config(shadows = [ShadowRimeBridge::class], instrumentedPackages = ["com.kk.shurufa.rime"])`.
 */
object FakeRime {
    class Entry(val pinyin: String, val text: String, val comment: String = "")

    /** Exact readings first, in order; a prefix of the input offers its own words after them. */
    val table = listOf(
        Entry("nihao", "你好"), Entry("nihao", "拟好"),
        Entry("ni", "你"), Entry("ni", "泥"), Entry("ni", "尼"),
        Entry("hao", "好"), Entry("hao", "号"),
        Entry("shijie", "世界"), Entry("shijie", "事件"),
        Entry("nihaoshijie", "你好世界"),
        Entry("jintiantianqibucuo", "今天田气不错"),
        Entry("jintiantianqibucuo", "今天"),
        Entry("jintiantianqibucuo", "今天天气不错"),
        Entry("lixiang", "理想"), Entry("lixiang", "离乡"), Entry("lixiang", "李想"),
        // KK's corrector: p is a key away from o, and the candidate says so in its comment
        Entry("nihap", "你好", "〔kk:hap>hao〕"),
        Entry("zhongwen", "中文"),
        Entry("wejian", "为按"), Entry("wejian", "伟岸"), Entry("wejian", "未按"), Entry("wejian", "文件"),
        Entry("wenjian", "文件"), Entry("wenjianjia", "文件夹"),
        Entry("da'zi", "打字"),
        Entry("xian", "先"), Entry("xi'an", "西安"),
        Entry("qi'zi", "旗子"),
        // a word no dictionary has: Rime pieces one together (轻叹见), and offers its characters
        Entry("qingtanjian", "轻叹见"), Entry("qing", "请"), Entry("qing", "轻"),
        Entry("tanjian", "探监"), Entry("tan", "谈"), Entry("tan", "坦"),
        Entry("jian", "见"), Entry("jian", "间"), Entry("jian", "歼"),
    )

    var input = ""
        set(value) { field = value; caret = value.length }
    var caret = 0
    var chosen = ""
    private var committed = ""
    private var gen = 0
    val options = mutableMapOf<String, Boolean>()
    val learned = mutableListOf<Pair<String, String>>()
    /** What the keyboard last gave as the text before the caret (上文感知). */
    var context: String? = null

    var forgets = 0
    fun reset() {
        forgets = 0
        input = ""; chosen = ""; committed = ""; gen++
        options.clear(); learned.clear(); context = null
    }

    /** Run the real grammar install before simulating READY. Release assets are compressed,
     * so reading the trie through an APK file descriptor is not possible. */
    fun deployGrammar(ctx: android.content.Context) {
        val name = Grammar.BUILTIN + ".gram"
        val manifest = ctx.assets.open("rime/" + RimeData.MANIFEST).bufferedReader().use { RimeData.parse(it.readText()) }
        val shared = RimeEngine.sharedDir(ctx)
        RimeData.sync(shared, mapOf(name to manifest.getValue(name))) { ctx.assets.open("rime/$it") }
        check(RimeData.hash(java.io.File(shared, name)) == manifest.getValue(name))
    }

    /** Rime is up: what KkImeService waits for before it sends Chinese keys there. */
    fun ready() {
        reset()
        RimeEngine::class.java.getDeclaredField("state").apply { isAccessible = true }.set(null, RimeEngine.State.READY)
    }

    /** Grammar-only tests share a Robolectric sandbox with editors without JNI shadows. */
    fun <T> whileReady(block: () -> T): T {
        val state = RimeEngine::class.java.getDeclaredField("state").apply { isAccessible = true }
        val previous = RimeEngine.state
        state.set(null, RimeEngine.State.READY)
        return try { block() } finally { state.set(null, previous) }
    }

    fun menu(): List<Entry> {
        if (input.isEmpty()) return emptyList()
        val out = table.filter { it.pinyin == input }.toMutableList()
        for (n in input.length - 1 downTo 1) out += table.filter { it.pinyin == input.substring(0, n) }
        return out.ifEmpty { listOf(Entry(input, input)) }
    }

    private fun changed() { gen++ }

    fun setInputText(text: String) { input = text; chosen = ""; changed() }

    fun select(i: Int): Boolean {
        val e = menu().getOrNull(i) ?: return false
        chosen += e.text
        input = input.drop(e.pinyin.length)
        if (input.isEmpty()) { committed += chosen; chosen = "" }
        changed()
        return true
    }

    /** librime's commit_composition: each segment's highlighted candidate (the first), as Composition::GetCommitText does. */
    fun commitAll(): Boolean {
        if (input.isEmpty()) return false
        while (input.isNotEmpty()) select(0)
        return true
    }

    fun processKey(code: Int): Boolean {
        when {
            code in 'a'.code..'z'.code || (code == '\''.code && input.isNotEmpty()) -> {
                val at = caret
                input = input.substring(0, at) + code.toChar() + input.substring(at)
                caret = at + 1
                changed(); return true
            }
            code == RimeBridge.XK_BackSpace -> {
                if (caret == 0) return false
                val at = caret
                input = input.removeRange(at - 1, at)
                caret = at - 1
                if (input.isEmpty()) chosen = ""
                changed(); return true
            }
            code == RimeBridge.XK_space -> return if (input.isEmpty()) false else select(0)
            code == RimeBridge.XK_Return -> {
                if (input.isEmpty()) return false
                committed += chosen + input; chosen = ""; input = ""; changed(); return true
            }
        }
        return false
    }

    /** As librime writes it: what is chosen, and right after it, with nothing between, the pinyin left. */
    fun preedit() = chosen + (SPELLED[input] ?: input)
    private val SPELLED = mapOf("jintiantianqibucuo" to "jin tian tian qi bu cuo", "lixiang" to "li xiang",
        "qingtanjian" to "qing tan jian", "tanjian" to "tan jian")

    fun takeCommit(): String = committed.also { committed = "" }

    val generation get() = gen
}

@Implements(RimeBridge::class)
class ShadowRimeBridge {
    @Implementation fun startup(sharedDir: String, userDir: String, fullCheck: Boolean) {}
    @Implementation fun joinMaintenance() {}
    @Implementation fun shutdown() {}
    @Implementation fun processTouchKey(code: Int, trace: String): Boolean = FakeRime.processKey(code)
    @Implementation fun processKey(keycode: Int, mask: Int): Boolean = FakeRime.processKey(keycode)
    @Implementation fun selectCandidateGlobal(index: Int): Boolean = FakeRime.select(index)
    @Implementation fun commitComposition(): Boolean = FakeRime.commitAll()
    @Implementation fun clearComposition() { FakeRime.input = ""; FakeRime.chosen = "" }
    @Implementation fun setOption(name: String, value: Boolean) { FakeRime.options[name] = value }
    @Implementation fun selectSchema(id: String): Boolean = true
    @Implementation fun candidates(limit: Int): Array<String> = FakeRime.menu().take(limit).map { it.text }.toTypedArray()
    @Implementation fun candidatesWithComments(limit: Int): Array<String> {
        val m = FakeRime.menu().take(limit)
        return (m.map { it.text } + m.map { it.comment }).toTypedArray()
    }
    @Implementation fun generation(): Int = FakeRime.generation
    @Implementation fun deleteCandidate(index: Int): Boolean { FakeRime.forgets++; return false }
    @Implementation fun highlightCandidate(index: Int): Boolean = false
    @Implementation fun syncUserData(): Boolean = true
    @Implementation fun learn(input: String, text: String): Boolean { FakeRime.learned += input to text; return true }
    @Implementation fun setInput(input: String): Boolean { FakeRime.setInputText(input); return true }
    @Implementation fun caretPos(): Int = FakeRime.caret
    @Implementation fun setCaretPos(pos: Int) { FakeRime.caret = pos.coerceIn(0, FakeRime.input.length) }
    @Implementation fun refine(input: String, trace: String, before: String): Array<String> =
        FakeRime.table.filter { it.pinyin == input }.take(32).map { it.text }.toTypedArray()
    @Implementation fun interruptQueries() {}
    @Implementation fun query(input: String, limit: Int): Array<String> =
        FakeRime.table.filter { it.pinyin == input }.take(limit).map { it.text }.toTypedArray()
    @Implementation fun setContext(text: String) { FakeRime.context = text }
    @Implementation fun t2s(text: String, config: String): String = text
    @Implementation fun commitText(): String = FakeRime.takeCommit()
    @Implementation fun preedit(): String = FakeRime.preedit()
    @Implementation fun input(): String = FakeRime.input
    @Implementation fun cursor(): Int = FakeRime.preedit()
        .dropLast(FakeRime.input.length - FakeRime.caret).toByteArray(Charsets.UTF_8).size
}
