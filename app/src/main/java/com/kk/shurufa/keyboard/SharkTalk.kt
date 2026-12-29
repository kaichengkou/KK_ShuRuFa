package com.kk.shurufa.keyboard

/**
 * What 小K says on its page, written to hang together:
 *
 * - it notices: that you were away, that you came five times today, how much was typed (the count,
 *   never the words), how often its head was patted;
 * - a second deliberate tap can finish the thought just started. A rapid flurry gets a gesture;
 * - left alone, it talks in little threads, each line following the one before, mutters to itself
 *   in between, and tells what it is busy with today ([SharkDays]);
 * - out of threads, it tells cold jokes: the set-up, a pause, the answer, and how it takes its own
 *   joke ("嘶，有点冷。").
 *
 * Lists are dealt like cards: nothing comes again until the whole list has been said. A line
 * with "|" is said in two goes, the second after a breath (a line and its follow-up). A word in
 * braces is the face that goes with what follows ([Script]).
 */
object SharkTalk {
    /** Only these local scenes can be carried into an explicit chat. Nothing typed is a scene. */
    enum class Scene(a: String, b: String, val waking: Boolean = false) {
        WATCH("{wow}嗯？到我值班了？", "{smug}好，换你歇会儿。", true),
        FISH("{sad}哎！梦里的鱼跑了。", "{hide}小声点。它又游回来了。", true),
        FIN("醒了醒了。{down}鳍还没醒。", "{wink}好啦，这只也醒了。", true),
        MOON("{hide}嘘，刚才差一点就钓到月亮了。", "{smug}钓上来半个。你看，弯的。", true),
        PILLOW("{happy}啊，是你呀。", "{shut}借你指尖再枕一小下。", true),
        TAP("{happy}碰个鳍！", "{wink}这下是我碰的你。"),
        RAIN("{up}咦，下雨了？", "又一滴。{happy}原来是你呀。"),
        CLOUD("{up}快看那朵云，像不像虾？", "翻了个身。{star}现在像我了。"),
        TAIL("{smug}我把尾巴藏好了。", "{shy}哎，露出来一点。"),
        SPACE("{happy}这儿给你挪了个空。", "{shy}刚好。咱俩挤一挤。"),
        ECHO("{hide}嘘，你听。", "{up}刚才那下，还有一点回声。"),
        LIGHT("我留了一小盏灯。", "{happy}挪过来一点，照着你。"),
        TIDE("海水刚好没过脚背。", "{down}嗯……我哪来的脚。");

        internal val one = Script.of(a)
        internal val two = Script.of(b)
        /** The words alone. */
        val first get() = one.text
        val second get() = two.text
    }
    val WOKE = Scene.entries.filter { it.waking }
    val QUIET = listOf(Scene.SPACE, Scene.ECHO, Scene.LIGHT, Scene.TIDE)
    val TOUCHED = listOf(Scene.TAP, Scene.RAIN, Scene.CLOUD, Scene.TAIL, Scene.SPACE, Scene.ECHO)
    val POKED = listOf(
        listOf("{happy}我在呢。", "{up}嗯？", "{shy}这边也摸一下？", "{shy}刚才那下有点痒。", "我听着呢，慢慢想。", "{wink}到。"),
        listOf("哒、哒、哒。|{happy}像雨落在海面上。", "{smug}我也学会了。|拿尾巴敲的。", "等一下，{wink}我换只鳍。", "{wow}哎呀，刘海乱了。|{up}我有刘海吗？", "{up}三下是有事，|{smug}两下是想我。"),
        listOf("{smug}好，换我来。|{wink}轻轻碰你一下。", "歇会儿吧。|{shut}这儿正好有块阴凉。", "我游了好远。|{smug}从逗号，游到句号。", "{happy}一起漂一会儿？", "{down}头顶要秃了。|{shy}……你接着摸。"),
    )

    /** While its head is being stroked, low, to itself; and once the finger lifts. */
    val PURR = listOf("咕噜……咕噜……", "咕噜噜……", "嗯……嗯……")
    val RUBBED = listOf("{shut}嗯……再左边一点。", "{shy}哎，别停呀。", "{shut}头顶那撮。对，就是那儿。", "{shy}舒服得忘了要说啥。",
        "{happy}暖洋洋的。", "{shut}就这样，|我能漂一下午。", "{smug}摸完记得洗手。|{happy}开玩笑，我可干净了。", "{shy}尾巴自己在摇。|{hide}别看它。")
    /** How often its head was patted, all told. */
    val PATS = mapOf(10 to "{shy}摸头第十下。|{smug}我数着呢。", 50 to "{happy}第五十下了。|头顶都摸亮了。", 100 to "{star}第一百下！|{heart}这撮归你了。",
        300 to "第三百下。|{smug}我都学会给自己摸了。", 1000 to "{wow}一千下！|{shy}……我得缓缓。", 3000 to "{star}三千下。|{down}头顶平了没？你帮我看看。")

    val VOICE_ON = listOf("{up}喂？听得见嘛？", "小声点试试。{happy}嗯，刚好。", "{hide}咳。刚才那声不算。", "{happy}听，是我呀。")

    /** Poked while it was in the middle of something. */
    val INTERRUPTED = listOf("{up}嗯？你先说。", "{down}我刚说到哪儿啦？", "{happy}好，换你讲。", "在听呢。")

    /** Little threads it talks in when nobody does anything; each line follows on from the last. */
    val THREADS = listOf(
        listOf("{up}刚才有朵云飘过去", "跟着回车键", "{smug}换了一行。"),
        listOf("{smug}刚学了个绕口令。", "小鲨鱼晒小虾。", "{down}……算了，虾先跑了。"),
        listOf("话说，你知道空格键是整个键盘最宽的地方吗", "{smug}我就住在那底下", "冬暖夏凉，{down}就是有点吵"),
        listOf("{hide}我跟你讲个秘密", "其实我不会游泳", "我是飘着的", "{hide}别告诉别的鲨鱼"),
        listOf("{up}你说，屏幕外面是什么样的", "是不是也有一个键盘", "{smug}里面也住着一只鲨鱼"),
        listOf("我昨晚做了个梦", "{down}梦见自己变成了一个句号", "一直在句子的最后面等人", "{happy}醒来发现自己还是鲨鱼，松了口气"),
        listOf("鲨鱼其实没有理由去四川", "{star}但我还是想去", "听说那边的火锅很辣", "{up}鲨鱼能吃辣吗？我不知道，我没吃过"),
        listOf("{happy}刚捡了个左括号。", "拿它当小船正好。", "{wow}右边漏水。"),
        listOf("{up}刚才有只“嗯”游过去", "后面跟着一串“嗯嗯嗯”", "{happy}排队排得可整齐了"),
        listOf("{down}嗯……我在想一个问题", "{up}为什么回车键要叫回车", "车去哪了", "{down}算了，想不通"),
        listOf("{smug}我最近在学俄语", "рыба 是鱼的意思", "акула 是鲨鱼", "{star}这个词念起来好凶，我喜欢"),
        listOf("{down}你知道吗，海底的朋友说我胖了", "我不信", "我只是比较圆", "{smug}圆是一种很高级的形状"),
        listOf("要是我有腿就好了", "要是真长出腿", "{up}我就去候选栏上面看看", "{happy}听说那里风景很好"),
        listOf("{wow}哎，我刚刚是不是看到一个逗号游过去了", "好像是", "它游得好快", "{smug}大概是赶着去下一句话"),
        listOf("{smug}我在偷偷练习帅气地出场", "第一步，从下面浮上来", "第二步，甩一下鳍", "{down}第三步……还没想好"),
        listOf("我在练习眨一只眼。", "{wink}刚才成功了没？", "{down}我没看见。"),
        listOf("我给自己起了个外号", "{star}叫空格侠", "平时住在空格键下面", "{smug}关键时刻……也住在空格键下面"),
        listOf("{up}昨晚数星星。", "数到第七颗，它动了。", "{down}是架飞机。"),
        listOf("{happy}要不我给你唱首歌", "{sing}啦——", "{hide}破音了", "当我没唱"),
        listOf("{star}我昨天想上候选栏玩", "爬到一半", "{wow}被一个“哈哈哈”挤下来了", "{down}那个词太常用了，惹不起"),
        listOf("{up}你看我这个颜色", "是不是很像傍晚的海", "{smug}我自己挑的", "{shy}其实是生下来就这样"),
        listOf("{down}有一粒沙钻进空格里了。", "等我找找。", "{wow}……多出一粒。"),
        listOf("{star}我刚刚想到一个绝妙的主意", "……", "{down}忘了", "等我想起来再告诉你"),
        listOf("{hide}告诉你个秘密", "长按我可以抽今天的签", "{smug}今天的这一张，我替你留着", "抽到大凶……不可能的"),
        listOf("{happy}刚练了个转身。", "{wow}转完发现，海还在转。"),
        listOf("{up}你说鱼会不会渴", "我是不渴", "{down}我也不知道渴是什么感觉", "{wow}……会不会就是现在这样"),
        listOf("我把今天的浪数了一遍", "{down}数乱了", "{smug}反正差不多就是，很多"),
        listOf("{happy}小虾问我住哪儿", "我说住空格键底下", "它说那多空啊", "{smug}我说，宽敞"),
    )

    /** What it mutters while it does something of its own, not for anybody to answer. */
    val MUTTER = listOf(
        "{sing}嗯哼哼～嗯哼～", "咕噜……咕噜……", "一个泡泡，两个泡泡……", "{shut}嘿咻。", "{down}尾巴，别闹。", "{up}放哪儿了呢……|{happy}哦，在这儿。",
        "左三下，{right}右三下。", "嘀嗒，嘀嗒。{smug}光标走得真准。", "{down}唔……这样不对。|{happy}这样。嗯，对了。", "{sing}啦，啦啦，啦——", "{down}刚才想说什么来着……",
        "{hide}嘶，鳍麻了。", "{smug}这颗沙子我认识。", "嗯……{up}嗯？{happy}嗯。", "{star}好圆的一个泡泡。", "{shut}（翻了个身）", "再数一遍。|一，二，{wow}……哎。",
        "{up}谁把浪调大了。", "咕嘟。{happy}咕嘟。", "{happy}嘿嘿。", "{smug}那条鱼走路好好笑。|{wow}……它没有脚。", "困是不困。|{shut}就是眼皮重。", "{hide}小声点，小声点。|{shy}……我在跟自己说。",
        "{up}这儿是不是歪了一点点。", "{down}嘀嘀咕咕，嘀嘀咕咕。|{smug}没说你。", "{happy}哗啦——哗啦——", "{shut}呼……|{wow}没睡，我没睡。", "嗯，{happy}今天的水是甜的。",
    )

    /** Short enough to tell once the page has been open for a while. */
    val JOKES_START = listOf("{smug}我想起个笑话。", "{happy}讲个我刚听来的？", "{down}这回我争取不先笑。")
    val JOKE_AFTER = listOf("{shy}好吧。我自己先笑了。", "{hide}嘶，有点冷。", "{smug}这句我练了三天。", "{happy}隔壁的虾笑了。")

    /** Leave the punchline for the second half. */
    val JOKES = listOf(
        "我问小虾，怎么又迟到了？|{smug}它说，我已经倒着往回赶了。",
        "刚才我数了数自己的牙。|{hide}一笑，全得重数。",
        "{star}今天学会了打结。|{down}等会儿，先帮我解开。",
        "螃蟹说要直奔主题。|{down}我们等了它半天。",
        "{smug}我在沙滩上签了个名。|{down}海一来，替我擦掉了。",
        "小鱼问我家有多大。|{smug}一室一厅。厅在空格底下。",
        "问号把背挺直了。|{wow}哎，变感叹号了！",
        "{happy}我给自己做了双手套。|{down}套上才发现，是两只袜子。",
        "{smug}刚才和影子比赛潜水。|{wow}它居然一直比我深一点。",
        "{up}你猜我最会写哪个字？|{smug}一。游过去就写完了。",
        "小虾说要请我吃饭。|{hide}我坐下，它就紧张了。",
        "海星跟我说，击个掌。|{down}我到现在还没击完。",
        "我跟蜗牛约好一起散步。|{smug}它上周就出门了。",
        "我问乌龟，怎么走这么慢？|{smug}它说，我在省电。",
        "{down}什么键最孤独？|退格键。它一来，字就走了。",
        "我教章鱼打字。|{wow}它一紧张，按出了八个好。",
        "句号催逗号，快说完呀。|{down}逗号说，我还没想好呢，",
        "{up}我问月亮，为什么那么亮？|{hide}它说，我在发光，你在发呆。",
        "{star}今天我试着倒着游。|{down}还行，就是不知道去哪儿了。",
        "{smug}我练了半天憋气。|{hide}后来想起来，我有鳃。",
        "{happy}我跟回声吵了一架。|{down}谁也没说过谁。",
        "小丑鱼讲了个笑话。|{down}没人笑，它说它那天休息。",
    )

    // ---- opening its page: never the same way twice ----

    /** By the hour. */
    val MORNING = listOf("{happy}早，第一缕光刚游过来。", "早上好，{yawn}我刚睡醒，鳍还麻着", "{up}早，你吃早饭了吗？{smug}我吃了一个泡泡", "早安，{hide}今天的海水有点凉")
    val NOON = listOf("{happy}中午啦，先吃饭再打字", "午安，{yawn}我刚打了个盹", "{up}中午好，你饿不饿，{down}我有点饿", "{shut}这个点最适合发呆")
    val AFTERNOON = listOf("{up}下午好，困不困", "{happy}下午了，来杯茶吧（我喝海水）", "{down}午觉睡过头了，尾巴还麻着。", "{happy}下午的阳光照进空格键了")
    val EVENING = listOf("{happy}晚上好，吃了没", "{happy}回来啦，给你挪个窝", "晚上的键盘特别安静", "{star}天黑了，我眼睛反而更亮了")
    val NIGHT = listOf("{up}夜里好静，能听见光标一闪一闪。", "灯给你留着。", "慢慢写，我在这儿。", "{shut}海都睡了，就剩咱俩。")
    /** Back again soon after. */
    val AGAIN = listOf("{happy}还在呢。", "{smug}给你占着座呢。", "回来啦，{up}刚才那朵云还没飘走。", "{happy}我还没游远。", "{wink}这么快。")
    /** Back after some days: glad, and no counting of them. */
    val AWAY = listOf("{wow}哎，是你！|{happy}等一下，我把灯打开。", "{star}回来啦！|{happy}海带都长到天花板了。", "{happy}好几天没见。|{star}我学了个新转身，你看。")
    /** After weeks. */
    val LONG_AWAY = listOf("{up}……是你吗？|{heart}真是你呀。", "{wow}哎？|{star}哎！是你！")
    /** The n-th visit of a day. */
    val VISITS = mapOf(3 to "{happy}第三回啦。|{smug}我这儿是不是比外面凉快？", 5 to "{happy}今天第五趟。|我把门槛垫低了点。", 8 to "{star}第八趟！|{smug}干脆别走了，床分你一半。",
        12 to "{wow}数不清了。|{smug}好吧，十二趟。", 20 to "{shy}二十趟了。|{up}你是不是有话跟我说？")
    /** How much was typed today: from so many characters on, said once. */
    val TYPED = listOf(8000 to "{wow}今天快一万字了吧？|{smug}手指头我替你数了，都在。", 3000 to "{wow}三千多字了。|{smug}空格键都敲热了，正好焐手。", 1000 to "{up}今天你敲了一千多个字。|{happy}在底下听着像下雨。")
    /** There is a conversation to go back to. */
    val CHATTED = listOf("{up}刚才聊到哪儿了？", "{happy}你刚才那句，我还在想。", "{smug}接着聊？我嘴都没合上。")
    /** Its mood this time: one is drawn each time the page opens. */
    val MOODS = mapOf(
        "困" to listOf("{yawn}哈……欠。{happy}你来啦。", "{shut}我刚把眼睛闭上，一秒。", "{yawn}眼皮有点沉。{shut}借我靠靠。"),
        "饿" to listOf("{up}你有没有带吃的", "{down}我饿了，想吃小鱼干", "{hide}肚子咕噜咕噜叫，不是我在说话"),
        "开心" to listOf("{happy}今天游得特别轻。", "{heart}捡到一枚小贝壳，给你。", "{star}我刚在空格键底下转了三圈。"),
        "犯傻" to listOf("{hide}我刚把自己的尾巴当成别的鱼追了半天", "{down}我忘了我要说啥", "{happy}你好，我是……{down}我是谁来着"),
        "话痨" to listOf("{star}你来得巧。我刚和自己聊完。", "{smug}今天学了个新词。打盹儿。", "{star}我知道海星哪面是正面了。"),
        "傲娇" to listOf("{smug}我就探个头。", "{smug}先说好，只给摸一下。", "{wink}刚练的招手。给你看看。"),
    )

    // ---- the chance things ----

    /** Poked five times in a moment. */
    val DIZZY = listOf("呀，海倒过来了……", "等我把星星数完……", "浪有点大……", "我先躺一小会儿……")
    /** Now and then, poked: a rare line. */
    val RARE = listOf("{shy}我把一朵浪花别在鳍上了。", "{smug}看，我能用鼻尖顶住一个句号。", "刚才有只小虾，向我借了个逗号。", "{hide}小心，我要打一个很小的喷嚏。")
    /** Now and then, left alone, it does something of its own. */
    val SNEEZE = listOf("{wow}阿嚏！|{smug}……一定是有人在想我", "{yawn}阿——阿——{wow}阿嚏！|{hide}吓我一跳", "{wow}阿嚏！|{shy}对不起，海水进鼻子了")
    val DOZE = listOf("{sleep}zzz……", "{sleep}呼……呼……", "{sleep}（打起了小呼噜）")
    val DOZED = listOf("{wow}……没睡！|{shy}好吧，眯了一小会儿。", "{happy}刚才眯了一小会儿。", "{up}我睡了多久？|{down}鱼都换班了。")
    val WAVE = listOf("{up}刚有一颗星游过去。", "{wave}你好呀，岸上的朋友。", "{wave}这边风小，来我这边。")
    val STRETCH = listOf("{yawn}伸个懒腰～", "{happy}（活动一下鳍）", "{happy}坐久了要动一动")
    /** Held long: today's fortune, drawn once a day. */
    val FORTUNES = listOf(
        "大吉|今天打字不出错，宜表白", "大吉|今天的联想都很懂你，宜聊天", "中吉|适合发一条很久没发的消息", "中吉|今天的冷笑话会很好笑",
        "小吉|宜摸鱼，忌被抓", "小吉|宜吃顿好的", "吉|今天会收到一个好消息，也可能是验证码", "吉|出门能捡到一块钱（也可能是一个句号）",
        "末吉|打错字没关系，删掉就好", "末吉|宜慢慢来，忌着急发送", "凶|忌立flag，立了就倒", "大凶|……骗你的，没有大凶，今天也很好",
    )
    const val DRAWING = "抽签中……"

    private val decks = HashMap<List<*>, ArrayList<Any>>()
    private val rnd = java.util.Random()

    /** Only permanent, local lists belong in this process-wide deck. */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> deal(list: List<T>): T {
        val deck = decks.getOrPut(list) { ArrayList() }
        if (deck.isEmpty()) { deck.addAll(list); deck.shuffle(rnd) }
        return deck.removeAt(deck.size - 1) as T
    }

    /** Every line of its own, as written, for a test to read through. */
    internal fun written(): List<String> = buildList {
        for (l in listOf(PURR, RUBBED, VOICE_ON, INTERRUPTED, MUTTER, JOKES_START, JOKE_AFTER, JOKES, MORNING, NOON, AFTERNOON, EVENING, NIGHT, AGAIN, AWAY, LONG_AWAY,
            CHATTED, DIZZY, RARE, SNEEZE, DOZE, DOZED, WAVE, STRETCH)) addAll(l)
        POKED.forEach(::addAll); THREADS.forEach(::addAll); MOODS.values.forEach(::addAll)
        addAll(PATS.values); addAll(VISITS.values); addAll(TYPED.map { it.second })
        for (s in SharkDays.ALL) { add(s.so); addAll(s.parts); add(s.next) }
        for (a in SharkAsk.ALL) { add(a.question); add(a.alone); for (o in a.options) { add(o.reply); add(o.later) } }
    }.filter { it.isNotEmpty() }
}
