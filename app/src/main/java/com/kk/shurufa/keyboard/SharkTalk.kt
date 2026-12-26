package com.kk.shurufa.keyboard

/**
 * What 小K says on its page, written to hang together:
 *
 * - a second deliberate tap can finish the thought just started. A rapid flurry gets a gesture;
 * - left alone, it talks in little threads, each line following the one before ("你不说话我可要说了"
 *   … "好，那我说了啊" … "今天风从屏幕右边吹过来"), with a pause between threads;
 * - out of threads, it tells cold jokes: the set-up, a pause, the answer, and how it takes its own
 *   joke ("……不好笑吗？").
 *
 * Lists are dealt like cards: nothing comes again until the whole list has been said. A line
 * with "|" is said in two goes, the second right after (a line and its follow-up).
 */
object SharkTalk {
    /** Only these local scenes can be carried into an explicit chat. Nothing typed is a scene. */
    enum class Scene(val first: String, val second: String, val waking: Boolean = false) {
        WATCH("嗯？到我值班了？", "好，换你歇会儿。", true),
        FISH("哎！梦里的鱼跑了。", "小声点。它又游回来了。", true),
        FIN("醒了醒了。鳍还没醒。", "好啦，这只也醒了。", true),
        MOON("嘘，刚才差一点就钓到月亮了。", "钓上来半个。你看，弯的。", true),
        PILLOW("啊，是你呀。", "借你指尖再枕一小下。", true),
        TAP("碰个鳍！", "这下是我碰的你。"),
        RAIN("咦，下雨了？", "又一滴。原来是你呀。"),
        CLOUD("快看那朵云，像不像虾？", "翻了个身。现在像我了。"),
        TAIL("我把尾巴藏好了。", "哎，露出来一点。"),
        SPACE("这儿给你挪了个空。", "刚好。咱俩挤一挤。"),
        ECHO("嘘，你听。", "刚才那下，还有一点回声。"),
        LIGHT("我留了一小盏灯。", "挪过来一点，照着你。"),
        TIDE("海水刚好没过脚背。", "嗯……我哪来的脚。"),
    }
    val WOKE = Scene.entries.filter { it.waking }
    val QUIET = listOf(Scene.SPACE, Scene.ECHO, Scene.LIGHT, Scene.TIDE)
    val TOUCHED = listOf(Scene.TAP, Scene.RAIN, Scene.CLOUD, Scene.TAIL, Scene.SPACE, Scene.ECHO)
    val POKED = listOf(
        listOf("我在呢。", "嗯？", "这边也摸一下？", "刚才那下有点痒。", "我听着呢，慢慢想。"),
        listOf("哒、哒、哒。|像雨落在海面上。", "我也学会了。|拿尾巴敲的。", "等一下，我换只鳍。", "哎呀，刘海乱了。|我有刘海吗？"),
        listOf("好，换我来。|轻轻碰你一下。", "歇会儿吧。|这儿正好有块阴凉。", "我游了好远。|从逗号，游到句号。", "一起漂一会儿？"),
    )

    val VOICE_ON = listOf("喂？听得见嘛？", "小声点试试。嗯，刚好。", "咳。刚才那声不算。", "听，是我呀。")

    /** Poked while it was in the middle of something. */
    val INTERRUPTED = listOf("嗯？你先说。", "我刚说到哪儿啦？", "好，换你讲。", "在听呢。")

    /** Little threads it talks in when nobody does anything; each line follows on from the last. */
    val THREADS = listOf(
        listOf("刚才有朵云飘过去", "跟着回车键", "换了一行。"),
        listOf("刚学了个绕口令。", "小鲨鱼晒小虾。", "……算了，虾先跑了。"),
        listOf("话说，你知道空格键是整个键盘最宽的地方吗", "我就住在那底下", "冬暖夏凉，就是有点吵"),
        listOf("我跟你讲个秘密", "其实我不会游泳", "我是飘着的", "别告诉别的鲨鱼"),
        listOf("你说，屏幕外面是什么样的", "是不是也有一个键盘", "里面也住着一只鲨鱼"),
        listOf("我昨晚做了个梦", "梦见自己变成了一个句号", "一直在句子的最后面等人", "醒来发现自己还是鲨鱼，松了口气"),
        listOf("鲨鱼其实没有理由去四川", "但我还是想去", "听说那边的火锅很辣", "鲨鱼能吃辣吗？我不知道，我没吃过"),
        listOf("刚捡了个左括号。", "拿它当小船正好。", "右边漏水。"),
        listOf("刚才有只“嗯”游过去", "后面跟着一串“嗯嗯嗯”", "排队排得可整齐了"),
        listOf("嗯……我在想一个问题", "为什么回车键要叫回车", "车去哪了", "算了，想不通"),
        listOf("我最近在学俄语", "рыба 是鱼的意思", "акула 是鲨鱼", "这个词念起来好凶，我喜欢"),
        listOf("你知道吗，海底的朋友说我胖了", "我不信", "我只是比较圆", "圆是一种很高级的形状"),
        listOf("要是我有腿就好了", "要是真长出腿", "我就去候选栏上面看看", "听说那里风景很好"),
        listOf("哎，我刚刚是不是看到一个逗号游过去了", "好像是", "它游得好快", "大概是赶着去下一句话"),
        listOf("我在偷偷练习帅气地出场", "第一步，从下面浮上来", "第二步，甩一下鳍", "第三步……还没想好"),
        listOf("我刚把空格键底下打扫了一遍", "扫出来三个句号一个逗号", "还有半个“的”", "不知道谁掉的"),
        listOf("我在练习眨一只眼。", "刚才成功了没？", "我没看见。"),
        listOf("我给自己起了个外号", "叫空格侠", "平时住在空格键下面", "关键时刻……也住在空格键下面"),
        listOf("昨晚数星星。", "数到第七颗，它动了。", "是架飞机。"),
        listOf("要不我给你唱首歌", "啦——", "破音了", "当我没唱"),
        listOf("我昨天想上候选栏玩", "爬到一半", "被一个“哈哈哈”挤下来了", "那个词太常用了，惹不起"),
        listOf("你看我这个颜色", "是不是很像傍晚的海", "我自己挑的", "其实是生下来就这样"),
        listOf("有一粒沙钻进空格里了。", "等我找找。", "……多出一粒。"),
        listOf("我刚刚想到一个绝妙的主意", "……", "忘了", "等我想起来再告诉你"),
        listOf("告诉你个秘密", "长按我可以抽今天的签", "今天的这一张，我替你留着", "抽到大凶……不可能的"),
        listOf("刚练了个转身。", "转完发现，海还在转。"),
    )

    /** Short enough to tell once the page has been open for a while. */
    val JOKES_START = listOf("我想起个笑话。", "讲个我刚听来的？", "这回我争取不先笑。")
    val JOKE_AFTER = listOf("好吧。我自己先笑了。", "嘶，有点冷。", "这句我练了三天。", "隔壁的虾笑了。")

    /** Leave the punchline for the second half. */
    val JOKES = listOf(
        "我问小虾，怎么又迟到了？|它说，我已经倒着往回赶了。",
        "刚才我数了数自己的牙。|一笑，全得重数。",
        "今天学会了打结。|等会儿，先帮我解开。",
        "螃蟹说要直奔主题。|我们等了它半天。",
        "我在沙滩上签了个名。|海一来，替我擦掉了。",
        "小鱼问我家有多大。|一室一厅。厅在空格底下。",
        "问号把背挺直了。|哎，变感叹号了！",
        "我给自己做了双手套。|套上才发现，是两只袜子。",
        "刚才和影子比赛潜水。|它居然一直比我深一点。",
        "你猜我最会写哪个字？|一。游过去就写完了。",
        "小虾说要请我吃饭。|我坐下，它就紧张了。",
        "海星跟我说，击个掌。|我到现在还没击完。",
        "我跟蜗牛约好一起散步。|它上周就出门了。",
        "我问乌龟，怎么走这么慢？|它说，我在省电。",
        "什么键最孤独？|退格键。它一来，字就走了。",
        "我教章鱼打字。|它一紧张，按出了八个好。",
        "句号催逗号，快说完呀。|逗号说，我还没想好呢，",
        "我问月亮，为什么那么亮？|它说，我在发光，你在发呆。",
        "今天我试着倒着游。|还行，就是不知道去哪儿了。",
        "我练了半天憋气。|后来想起来，我有鳃。",
    )

    // ---- opening its page: never the same way twice ----

    /** By the hour. */
    val MORNING = listOf("早，第一缕光刚游过来。", "早上好，我刚睡醒，鳍还麻着", "早，你吃早饭了吗？我吃了一个泡泡", "早安，今天的海水有点凉")
    val NOON = listOf("中午啦，先吃饭再打字", "午安，我刚打了个盹", "中午好，你饿不饿，我有点饿", "这个点最适合发呆")
    val AFTERNOON = listOf("下午好，困不困", "下午了，来杯茶吧（我喝海水）", "午觉睡过头了，尾巴还麻着。", "下午的阳光照进空格键了")
    val EVENING = listOf("晚上好，吃了没", "回来啦，给你挪个窝", "晚上的键盘特别安静", "天黑了，我眼睛反而更亮了")
    val NIGHT = listOf("夜里好静，能听见光标一闪一闪。", "灯给你留着。", "慢慢写，我在这儿。", "今天辛苦啦。")
    /** Back again soon after. */
    val AGAIN = listOf("还在呢。", "给你占着座呢。", "回来啦，刚才那朵云还没飘走。", "我还没游远。")
    /** Its mood this time: one is drawn each time the page opens. */
    val MOODS = mapOf(
        "困" to listOf("哈……欠。你来啦。", "我刚把眼睛闭上，一秒。", "眼皮有点沉。借我靠靠。"),
        "饿" to listOf("你有没有带吃的", "我饿了，想吃小鱼干", "肚子咕噜咕噜叫，不是我在说话"),
        "开心" to listOf("今天游得特别轻。", "捡到一枚小贝壳，给你。", "我刚在空格键底下转了三圈。"),
        "犯傻" to listOf("我刚把自己的尾巴当成别的鱼追了半天", "我忘了我要说啥", "你好，我是……我是谁来着"),
        "话痨" to listOf("你来得巧。我刚和自己聊完。", "今天学了个新词。打盹儿。", "我知道海星哪面是正面了。"),
        "傲娇" to listOf("我就探个头。", "先说好，只给摸一下。", "刚练的招手。给你看看。"),
    )

    // ---- the chance things ----

    /** Poked five times in a moment. */
    val DIZZY = listOf("呀，海倒过来了……", "等我把星星数完……", "浪有点大……", "我先躺一小会儿……")
    /** Now and then, poked: a rare line. */
    val RARE = listOf("我把一朵浪花别在鳍上了。", "看，我能用鼻尖顶住一个句号。", "刚才有只小虾，向我借了个逗号。", "小心，我要打一个很小的喷嚏。")
    /** Now and then, left alone, it does something of its own. */
    val SNEEZE = listOf("阿嚏！|……一定是有人在想我", "阿——阿——阿嚏！|吓我一跳", "阿嚏！|对不起，海水进鼻子了")
    val DOZE = listOf("zzz……", "呼……呼……", "（打起了小呼噜）")
    val WAVE = listOf("刚有一颗星游过去。", "你好呀，岸上的朋友。", "这边风小，来我这边。")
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
}
