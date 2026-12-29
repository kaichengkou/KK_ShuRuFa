package com.kk.shurufa.keyboard

/**
 * Small things 小K asks, answered with a tap. It never asks what somebody is doing or feeling
 * twice, and an answer comes up again another day ([Option.later]), once. Not answered is fine too:
 * it shrugs ([alone]) and goes on.
 */
internal class SharkAsk(val id: String, val question: String, val options: List<Option>, val alone: String = "{smug}那我自己想想。") {
    /**
     * [later]: what comes of it on another day (empty: nothing does). [act]: something to do at
     * once ("joke", "nap", "hum"). [tell]: how the chat is told of it (null: it is not).
     */
    class Option(val label: String, val reply: String, val later: String = "", val act: String? = null, val tell: String? = null)

    companion object {
        val ALL = listOf(
            SharkAsk("curtain", "{up}想换个窗帘。|你帮我挑？", listOf(
                Option("蓝的", "{happy}蓝的。|{smug}那我睡着就像没关窗。", "{happy}你挑的蓝窗帘挂上了。|{hide}有条鱼撞上去，道歉了半天。", tell = "给我挑了蓝窗帘"),
                Option("黄的", "{happy}黄的。|{star}那屋里天天有太阳。", "{happy}你挑的黄窗帘挂上了。|{wow}早上差点以为睡过头了。", tell = "给我挑了黄窗帘"))),
            SharkAsk("stone", "{up}捡了颗小石子，还没名字。", listOf(
                Option("叫圆圆", "{happy}圆圆。|{up}它好像笑了一下。", "{down}圆圆今天有点潮。|{smug}海里嘛。", tell = "给我的小石子起名叫圆圆"),
                Option("叫阿硬", "{smug}阿硬。|嗯，有气势。", "阿硬还是不说话。|{smug}是条汉子。", tell = "给我的小石子起名叫阿硬"))),
            SharkAsk("snack", "{happy}两根小鱼干，|分你一根？", listOf(
                Option("要", "{heart}给。|挑的大的。", "{up}上回那根鱼干，你吃了没？|{down}别放潮了。", tell = "要了我一根小鱼干"),
                Option("你吃吧", "{happy}那我替你吃。|{smug}……替你说声好吃。", "今天又有两根鱼干。|{shy}还是都归我？", tell = "把小鱼干让给我吃"))),
            SharkAsk("way", "{left}左边有贝壳，{right}右边有水草。|{up}往哪儿游？", listOf(
                Option("左边", "{star}左边！|{down}……贝壳是空的。也好，能当碗。", "{happy}上次往左捡的那个碗，|今天盛了汤。", tell = "让我往左边游"),
                Option("右边", "{star}右边！|{wow}……水草缠住我了。等会儿。", "{smug}上次那团水草，|我编成帽子了。", tell = "让我往右边游"))),
            SharkAsk("fist", "{smug}石头剪刀布？", listOf(
                Option("石头", "布。|{star}我赢了！", "{smug}再猜一次拳？我练了新招。|{hide}……还是布。"),
                Option("剪刀", "布。|{down}输了。我的鳍就长这样。", "{smug}再猜一次拳？我练了新招。|{hide}……还是布。"),
                Option("布", "布。平了。|{shy}说实话，我只会出布。", "{smug}再猜一次拳？我练了新招。|{hide}……还是布。"))),
            SharkAsk("which", "{up}你觉得我像哪种鱼？", listOf(
                Option("鲨鱼", "{star}对吧！|{down}小虾非说我像包子。", "{smug}我把“鲨鱼”两个字，|写门上了。", tell = "说我像鲨鱼"),
                Option("包子", "{wow}……|{down}什么馅的？", "想了一晚上。|{smug}要是包子，也得是鲜肉的。", tell = "说我像包子"))),
            SharkAsk("lie", "{yawn}明天我想睡个懒觉。|行不行？", listOf(
                Option("行", "{happy}说定了。|{shut}浪来了也不起。", "{happy}懒觉睡成了。|{smug}你批准的。", tell = "准我睡懒觉"),
                Option("早点起", "{down}早点起。|{shut}那我现在就睡。", "{yawn}听你的，起早了。|{down}海里还没人。", tell = "让我早点起"))),
            SharkAsk("taste", "{up}泡泡有味道吗？", listOf(
                Option("有", "{happy}有吧。|我觉得是柠檬的。", tell = "说泡泡有味道"),
                Option("没有", "{wow}没有啊。|{hide}那我刚才吃的是什么。", tell = "说泡泡没有味道"))),
            SharkAsk("speed", "{up}你打字快还是慢？", listOf(
                Option("快", "{wow}怪不得。|{down}我在底下跟着跑。", tell = "说自己打字快"),
                Option("慢", "{happy}慢好。|{shut}我能在字缝里睡个觉。", tell = "说自己打字慢"))),
            SharkAsk("big", "{up}海和天，哪个大？", listOf(
                Option("海", "{star}我就说嘛。", tell = "说海比天大"),
                Option("天", "可天也在海里呀。|{smug}你低头看。", tell = "说天比海大"))),
            SharkAsk("rain", "{up}你那边下雨没？", listOf(
                Option("下了", "{happy}难怪。|听着像有人在炒豆子。"),
                Option("没下", "{wow}那敲得这么响，|{smug}是你在打字。"))),
            SharkAsk("joke", "{smug}想不想听个笑话？", listOf(
                Option("讲吧", "", act = "joke"),
                Option("下次", "{happy}好，我先存着。|{smug}越放越冷。")), alone = "{down}那我讲给尾巴听。"),
            SharkAsk("tune", "{happy}我新学了个调子。|哼一段？", listOf(
                Option("哼吧", "", act = "hum"),
                Option("先不了", "{smug}那我哼在心里。|{up}……你听见没？")), alone = "{sing}哼——|{shy}……忍不住。"),
            SharkAsk("watch", "{yawn}你困不困？", listOf(
                Option("有点", "{shut}那我小声点。"),
                Option("不困", "那你帮我盯会儿。|{shut}我先眯一下。", act = "nap"))),
            SharkAsk("today", "{up}今天过得怎么样？", listOf(
                Option("还行", "{happy}还行就是挺行。"),
                Option("一般", "一般。|{happy}那咱俩发会儿呆。"),
                Option("别提了", "好，不提。|{happy}你往这儿靠靠。", "{up}上回那事，过去没？|{happy}没过去也行。")), alone = "不说也行。"),
        )
        private val byId = ALL.associateBy { it.id }
        fun of(id: String): SharkAsk? = byId[id]
    }
}
