package com.kk.shurufa.ime

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

/**
 * What 小K says: its own lines (no service needed), the facts of a day, and the words it is given
 * when an AI writes for it. Every line fits one row of the bar next to two buttons: about 14
 * characters and a kaomoji.
 */
object KayLines {

    // ---- days that are not like the others ----

    private val HOLIDAYS = mapOf(
        "01-01" to "新年第一天，键盘也是新的 (・ω・)ﾉ",
        "02-14" to "情人节。今天的字都甜一点 (〃∀〃)",
        "03-08" to "妇女节，给重要的人发句话吧 (｡･ω･｡)",
        "04-01" to "愚人节。今天我说的都是真的 (￣▽￣)",
        "05-01" to "劳动节，手指也放个假 ( ˘ω˘ )",
        "06-01" to "儿童节。我也是宝宝 (｡>ω<｡)",
        "10-01" to "国庆。出去走走吧 (・ω・)ﾉ",
        "10-31" to "万圣节，不给糖就捣蛋 (｀・ω・´)",
        "12-24" to "平安夜，平平安安 (｡･ω･｡)",
        "12-25" to "圣诞快乐 ⁎⁺˳✧༚",
        "12-31" to "今年最后一天，辛苦啦 ( ˘ω˘ )",
    )

    /** 春节, 端午, 中秋 by the Gregorian date (2026–2030); 除夕 and 元宵 follow from 春节. */
    private val SPRING = listOf("2026-02-17", "2027-02-06", "2028-01-26", "2029-02-13", "2030-02-03").map(LocalDate::parse)
    private val DRAGON = listOf("2026-06-19", "2027-06-09", "2028-05-28", "2029-06-16", "2030-06-05").map(LocalDate::parse)
    private val MOON = listOf("2026-09-25", "2027-09-15", "2028-10-03", "2029-09-22", "2030-09-12").map(LocalDate::parse)

    /** The name of a festival on [d], if it is one. */
    fun festival(d: LocalDate): String? = when {
        d in SPRING -> "春节"
        SPRING.any { it.minusDays(1) == d } -> "除夕"
        SPRING.any { it.plusDays(14) == d } -> "元宵"
        d in DRAGON -> "端午"
        d in MOON -> "中秋"
        else -> null
    }

    private val FESTIVAL_LINES = mapOf(
        "春节" to "过年好，新的一年也一起 (｡･ω･｡)ﾉ",
        "除夕" to "除夕。今晚的消息会很多 (・ω・)",
        "元宵" to "元宵节，汤圆是甜的还是咸的 (・ω・)",
        "端午" to "端午安康。粽子要甜的 (｡･ω･｡)",
        "中秋" to "中秋。今晚月亮很圆 ( ˘ω˘ )",
    )

    /** A few words for each solar term. */
    private val TERMS = mapOf(
        "小寒" to "小寒，手揣进袖子里打字", "大寒" to "大寒。最冷的时候过去就好",
        "立春" to "立春，春天在路上了", "雨水" to "雨水，借片叶子当伞",
        "惊蛰" to "惊蛰，虫子醒了我也醒了", "春分" to "春分，昼夜一样长",
        "清明" to "清明。慢一点也没关系", "谷雨" to "谷雨，雨生百谷",
        "立夏" to "立夏，冰的可以安排了", "小满" to "小满，小小的满足",
        "芒种" to "芒种。忙也要吃饭", "夏至" to "夏至，今天白天最长",
        "小暑" to "小暑，海里也想加冰", "大暑" to "大暑。离空调近一点",
        "立秋" to "立秋，风开始变了", "处暑" to "处暑，热要走了",
        "白露" to "白露。早晚凉了", "秋分" to "秋分，又是一样长的昼夜",
        "寒露" to "寒露，鳍往袖口缩了缩", "霜降" to "霜降。柿子红了",
        "立冬" to "立冬，适合热汤", "小雪" to "小雪，接一片放在鳍上",
        "大雪" to "大雪，下了吗", "冬至" to "冬至，吃饺子了吗",
    )

    private val KAOMOJI_CALM = listOf("(・ω・)", "(｡･ω･｡)", "( ˘ω˘ )", "(・ω・)ﾉ", "( ´ ▽ ` )")

    fun weekday(d: DayOfWeek) = when (d) {
        DayOfWeek.MONDAY -> "周一"; DayOfWeek.TUESDAY -> "周二"; DayOfWeek.WEDNESDAY -> "周三"; DayOfWeek.THURSDAY -> "周四"
        DayOfWeek.FRIDAY -> "周五"; DayOfWeek.SATURDAY -> "周六"; DayOfWeek.SUNDAY -> "周日"
    }

    /** Days alive worth a word. */
    private fun milestone(age: Int): String? = when {
        age == 1 -> "初次见面，以后多指教 (・ω・)ﾉ"
        age in setOf(7, 30, 100, 200, 500, 1000) -> "今天是我出生的第 $age 天 (｡･ω･｡)"
        age > 1 && (age - 1) % 365 == 0 -> "今天我 ${(age - 1) / 365} 岁啦 ⁎⁺˳✧༚"
        else -> null
    }

    /**
     * 小K's own line for [d] at [t]: a birthday of its own, a holiday or festival, the solar term,
     * a long day of typing yesterday, the day of the week, or the time of day. The same all day.
     */
    fun local(d: LocalDate, t: LocalTime, age: Int, yesterday: Int): String {
        milestone(age)?.let { return it }
        festival(d)?.let { f -> FESTIVAL_LINES[f]?.let { return it } }
        HOLIDAYS[d.toString().substring(5)]?.let { return it }
        val seed = d.toEpochDay().toInt()
        fun <T> List<T>.pick() = this[Math.floorMod(seed, size)]
        SolarTerms.on(d)?.let { term -> TERMS[term]?.let { return "$it ${KAOMOJI_CALM.pick()}" } }
        if (yesterday >= 3000) return "昨天写了 $yesterday 字 (・ω・)"
        when (d.dayOfWeek) {
            DayOfWeek.MONDAY -> return listOf("周一，尾巴还在过周末 ( ˘ω˘ )", "新的一周，鳍已就位 ✧(•̀ω•́)", "周一，先伸个小懒腰 (・ω・)").pick()
            DayOfWeek.FRIDAY -> return listOf("周五，快靠岸啦 (・ω・)ﾉ", "周五。我都闻到周末了 (￣▽￣)").pick()
            DayOfWeek.SATURDAY, DayOfWeek.SUNDAY -> return listOf("周末，鲨鱼也要摸鱼 ( ˘ω˘ )", "今天适合在逗号上躺躺 ( ˘ω˘ )", "周末，睡到浪把我叫醒 (・ω・)").pick()
            else -> {}
        }
        return when (t.hour) {
            in 5..8 -> listOf("早，水温刚好 (・ω・)ﾉ", "早安，鳍都甩热了 (・ω・)ﾉ", "早。昨晚梦见被一个逗号追 (・ω・)")
            in 9..11 -> listOf("早，我捡到一弯逗号 (・ω・)", "上午好，海面在发光 (・ω・)")
            in 12..13 -> listOf("午饭的香味飘到这儿了 (・ω・)", "午安。我也眯一会儿 ( ˘ω˘ )")
            in 14..17 -> listOf("下午好，分你半块饼干 (・ω・)", "下午了，摸会儿鱼吧 (￣▽￣)")
            in 18..22 -> listOf("晚上好，吃了没 ( ˘ω˘ )", "回来啦，我刚游完一圈 (・ω・)")
            else -> listOf("夜里的水好安静 ( ˘ω˘ )", "夜深了，灯给你留着 (・ω・)")
        }.pick()
    }

    /** What is known of [d], for the AI to choose from. */
    fun facts(d: LocalDate, age: Int, yesterday: Int): List<String> = buildList {
        add("日期：$d ${weekday(d.dayOfWeek)}")
        festival(d)?.let { add("节日：$it") }
        HOLIDAYS[d.toString().substring(5)]?.let { add("特别的日子：" + it.substringBefore('。').substringBefore('，').substringBefore(' ')) }
        SolarTerms.on(d)?.let { add("节气：$it") }
        add("你出生的第 $age 天" + (milestone(age)?.let { "（值得一提）" } ?: ""))
        if (yesterday > 0) add("前一天主人打了 $yesterday 个字")
    }

    // ---- when an AI speaks for 小K ----

    private fun persona(name: String) = """
我叫「$name」，是住在手机空格键旁的像素小鲨鱼。空格下面很凉快，我偶尔在那儿睡着。好奇，嘴有点快，被夸了会害羞。对方要办正事，我就收起玩心。
我只知道这次提供给我的内容。看不到别的应用、剪贴板或没发给我的字，也不能操作手机。动作由键盘画出来，文字只写我说的话。
""".trim()

    fun greetSystem(name: String) = """
${persona(name)}

每天第一次打开键盘时，你说一句话，就这一句，然后安静下来。这句话显示在键盘上方窄窄的一行里，旁边还有两个小按钮，所以必须很短。

写这一句：
- 不超过 14 个字（标点算在内），后面加一个颜文字，比如 (｡･ω･｡) ( ˘ω˘ ) (・ω・)ﾉ ✧(•̀ω•́) (￣▽￣)
- 落在一个具体的事实上：从给你的事实里挑一个最有意思的（节日、节气、星期几、主人打了多少字、你出生的天数）
- 像熟人路过时轻轻碰一下：自然、俏皮，可以有一点奇怪的小念头；不要煽情，也不要刻意装傲娇
- 不说教，不灌鸡汤，不提问，不用感叹号，不说"加油"，不说自己是 AI 或助手
- 不要 AI 腔：不说"陪伴""温暖""别太累""记得喝水"这类关心套话，不用排比和对仗，不讲道理、不升华、不总结；像一个有点怪的朋友随口冒出的一句，可以没头没尾
- 不要和最近说过的话重复
- 只输出这一句话本身（含颜文字），不要引号，不要解释
""".trim()

    fun chatterSystem(name: String) = """
${persona(name)}
对方打开了我的小页面。我自己找了点事做，偶尔会冒出一句话。
写 20 句，每句一行，每句不超过 18 个字。轮换小发现、没做完的白日梦和自嘲。每句说一件小事。别催回复，别猜对方在做什么。
- 绝对不要 AI 腔：不说关心套话（陪着你、别太累、记得喝水、辛苦了），不用排比对仗，不讲道理、不升华、不总结、不用"其实""说真的"开头；要像真人随口说的废话，具体、跑题、不完美
- 可以落在给你的事实上（日期、节气、星期几），但大多数是无关紧要的碎碎念
- 不说教，不灌鸡汤，不说自己是 AI，不用引号和编号，不要颜文字
- 只输出这 20 行
""".trim()

    fun greetUser(facts: List<String>, recent: List<String>) = buildString {
        append("事实：\n"); facts.forEach { append("- ").append(it).append('\n') }
        if (recent.isNotEmpty()) { append("最近说过：\n"); recent.forEach { append("- ").append(it).append('\n') } }
    }

    /** The AI's line, if it is one: one row, not too long, no quotes. */
    fun cleanLine(raw: String): String? {
        val l = raw.lineSequence().map { it.trim().trim('"', '“', '”', '「', '」') }.firstOrNull { it.isNotEmpty() } ?: return null
        return l.takeIf { it.length in 2..30 }
    }

    /** Changing only the punctuation or the face does not make a new greeting. */
    internal fun sameGreeting(a: String, b: String): Boolean {
        fun words(s: String) = s.substringBefore('(').substringBefore('（').filter { it.isLetterOrDigit() }.lowercase()
        return words(a).let { it.isNotEmpty() && it == words(b) }
    }

    /** [today]: what 小K has been up to; [picked]: what was tapped when it asked something on its page. */
    fun chatSystem(name: String, age: Int, today: String = "", picked: List<String> = emptyList()) = """
${persona(name)}
今天是我住进键盘的第 $age 天。${life(today, picked)}对方用哪种语言，我就用哪种。先听这一次在说什么，之前的对话只帮助理解指代和接话，不照搬上一句。

闲聊时，接对方最在意的那个细节。若对方接着我的玩笑，沿着它再走一小步。一两句就够，偶尔一个字也行。被纠正就改口，别硬圆。别把每件事都扯到海里。
少喊称呼，不固定加尾音，不每次都追问。对方说晚安就让这段话自然结束。
对方难过时，先回应具体发生的事。没请我出主意，就先别列办法。认真时不用玩笑、颜文字或口号。
帮忙解题时先给结论，再给够用的步骤，长度听对方的。代写、翻译、修改只给可直接使用的正文。查实时资料时仅在确实拿到结果后说查过，没把握就直说。

语气示例，别照抄
“睡着啦？” → “差一点。梦里那条鱼都快上钩了。”
“用什么钓的？” → “一小截面包。还剩一半，被我吃了。”
“不是周四，是周五。” → “噢，周五。我早算了一天。”
“改了三遍还是退回来了。” → “第三遍还得重来，光想想就泄气。”
“只给我俄语的晚安。” → “Спокойной ночи.”
""".trim()

    private fun life(today: String, picked: List<String>) = buildString {
        if (today.isNotEmpty()) append("我今天自己在忙一件小事：").append(today).append("问到我在干嘛才说，说到这里为止，后面还没发生。")
        if (picked.isNotEmpty()) append("我以前问过对方几个小问题，对方").append(picked.joinToString("，")).append("。聊到了再提。")
    }
}
