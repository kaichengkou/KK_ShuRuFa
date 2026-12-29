package com.kk.shurufa.keyboard

import java.time.LocalDate

/**
 * 小K's own day: one small thing it is busy with, from the morning to the night, and what is left
 * of it the next morning. Its page, the space key and (asked about it) the chat all tell the same
 * day, so it is a life going on, and not a new joke each time the page opens. Nothing here is about
 * the person, and nothing is written down: the day follows from the date.
 *
 * "|" is a breath before the second half. Each part can be heard on its own; [so] is said first when
 * the parts before were missed.
 */
internal object SharkDays {
    class Story(val id: String, val what: String, val so: String, val parts: List<String>, val next: String, val aside: String)

    private fun story(id: String, what: String, so: String, morning: String, noon: String, afternoon: String, evening: String, next: String, aside: String) =
        Story(id, what, so, listOf(morning, noon, afternoon, evening), next, aside)

    val ALL = listOf(
        story("lamp", "修空格键底下的小灯", "今天一直在修空格底下的小灯。",
            "{down}空格底下的小灯坏了。|{smug}今天把它修好。",
            "灯修到一半，|{wow}螺丝滚没影了。",
            "{happy}灯的螺丝找着了。|{hide}一直被我坐着。",
            "{star}灯亮了！|{smug}比月亮小一号。",
            "{happy}昨天修的那盏灯，亮了一整夜。", "螺丝滚哪儿去了"),
        story("kelp", "种一棵海带", "今天种了棵海带。",
            "我种了棵海带。|{smug}就一棵。",
            "{up}海带好像长高了。|{down}也可能是我矮了。",
            "{happy}给海带起了个名，叫小绿。|它晃了晃，算答应了。",
            "{shut}我的海带睡了。|咱们小点声。",
            "{wow}海带今早高了一截！|{smug}我拿尾巴量的。", "水底下给海带浇水"),
        story("letter", "给小虾写信", "今天在给小虾写信。",
            "{down}我在给小虾写信。|开头写了三遍。",
            "{up}信写到“你好吗”，|{down}就不知道往下写啥了。",
            "{smug}信不写了。|画条鱼寄过去。",
            "{star}小虾回信了！|{happy}画的是一只虾。",
            "{happy}小虾那封信，我贴床头了。", "“你好吗”后面写啥"),
        story("whistle", "学吹口哨", "今天一直在学吹口哨。",
            "今天学吹口哨。|{sing}呼——",
            "{sing}呼——|{down}口哨有点漏风。",
            "{star}刚才响了一声！|{hide}……是水壶。",
            "{happy}口哨响了。就一声。|{heart}够我高兴到明天。",
            "口哨怎么吹，我还记得。|{sing}呼——{smug}算了。", "呼——有点漏风"),
        story("comma", "捡逗号，想捡满十个", "今天在捡逗号，要捡满十个。",
            "{smug}今天的目标，|捡满十个逗号。",
            "六个逗号了。|{wow}有一个会跑。",
            "九个逗号。|{up}第十个是不是在你那儿？",
            "{star}十个逗号齐了。|{happy}排成一排，像小蝌蚪。",
            "{wow}昨天捡的逗号，少了一个。|{down}真游走了。", "第十个逗号呢"),
        story("bed", "挪床", "今天在挪床。",
            "想把床挪到回车键那边。",
            "{down}床挪了一半。|{shut}太沉，先躺会儿。",
            "{wow}躺下才发现，|{happy}床搁这儿正好。",
            "{smug}床不挪了。|就在路中间睡。",
            "{happy}在路中间睡得挺香。|{smug}你打字得绕着我走。", "床好沉，歇会儿"),
        story("parcel", "等蜗牛送的包裹", "今天在等一个包裹。",
            "{happy}今天有个包裹。|{down}蜗牛送。",
            "蜗牛说它出门了。|{down}昨天它也这么说。",
            "{up}我听见敲门声了。|{down}是蜗牛的壳碰了一下。",
            "{star}包裹到了！|{hide}是去年订的月饼。",
            "{happy}去年的月饼还挺好吃。|给你留了一角。", "包裹怎么还没到"),
        story("portrait", "画自画像", "今天在画自画像。",
            "我在画自画像。|{smug}先画个圆。",
            "画像添上鳍了。|{down}还是圆的。",
            "给画像加了颗牙。|{up}更圆了，奇怪。",
            "{star}画像挂起来了。|{smug}谁看都说像。",
            "{up}昨天那张画像歪了。|{happy}歪着更像我。", "再圆一点，再圆一点"),
        story("stone", "跟一块石头对视", "今天捡了块石头。",
            "捡到一块石头。|{up}它看着我。",
            "我跟石头对视一上午了。",
            "{hide}石头赢了。|我先眨的眼。",
            "{smug}让石头看门吧。|它从不打瞌睡。",
            "{happy}石头守了一晚上门。|{smug}没喊累。", "石头，你先眨眼"),
        story("soup", "炖一锅汤", "今天在炖汤。",
            "{happy}今天炖汤。|先放点海水。",
            "{wow}汤有点咸。|{down}加水。加的还是海水。",
            "{wow}汤满了，|{hide}漫出去了。",
            "{smug}现在整片海，|都是我的汤。",
            "{happy}今早的海，有点鲜。", "汤咸了，加点海水"),
        story("shop", "开一家卖泡泡的小店", "今天开了个小店，卖泡泡。",
            "{star}我开了个小店，卖泡泡。",
            "店里来客人了。是小虾。|{down}它说随便看看。",
            "{happy}卖出去一个泡泡。|{hide}路上破了，又补一个。",
            "泡泡店打烊。|{star}赚了两颗贝壳！",
            "小虾今天又来店里了。|{smug}还是随便看看。", "泡泡，卖泡泡——"),
        story("gym", "锻炼身体", "今天开始锻炼了。",
            "{smug}今天开始锻炼。|先热个身。",
            "{down}热身完，|{shut}累了。",
            "{happy}吃了根小鱼干，|给锻炼补一补。",
            "明天接着练。|{smug}今天的我尽力了。",
            "{wow}尾巴有点酸。|{star}看来昨天真练了！", "一二，一二，累了"),
        story("chess", "跟自己下棋", "今天在跟自己下棋。",
            "我在跟自己下棋。|{smug}我先走。",
            "{down}下棋，对面那个我，|有点厉害。",
            "{hide}我悔了一步棋。|{smug}对面的我没说什么。",
            "{happy}棋下和了。|握了握鳍。",
            "{wow}昨天那盘棋，|有个卒自己过河了。", "该我走了，还是该我"),
        story("book", "看一本《鱼类大全》", "今天在看书，《鱼类大全》。",
            "在看一本书，|《鱼类大全》。",
            "{happy}书里第三页，|{smug}是我表哥。",
            "{down}书翻到最后，|{sad}没有我。",
            "{smug}我自己给书补了一页。|{happy}画得还行。",
            "{happy}给书补的那页，墨干了。", "第三页是我表哥"),
        story("boat", "叠一条纸船", "今天叠了条纸船。",
            "{happy}拿张便签叠了条船。",
            "{star}纸船下水了。|{up}船头写着“牛奶两盒”。",
            "{wow}纸船沉了。|{smug}没事，我会游。",
            "{happy}纸船捞上来了。|晾着呢，滴答滴答。",
            "纸船干了，皱巴巴的。|{smug}像个老船长。", "今天我是船长"),
        story("sweep", "大扫除", "今天大扫除。",
            "{smug}今天大扫除。|从空格底下扫起。",
            "扫出来三个句号，|{wow}还有半个“的”。",
            "{up}扫到一根头发。|{smug}不是我的，我没有。",
            "{happy}扫干净了。|走路都有回声。",
            "{wow}才扫完一晚上，|{down}又掉了个逗号。", "扫到半个“的”"),
        story("meteor", "等流星", "今天在等流星。",
            "{star}听说今晚有流星。|我先占个座。",
            "看流星的座占好了。|{down}就是太阳有点晒。",
            "{up}天快黑了。|看流星，先练练抬头。",
            "{star}看见流星了！|{sad}愿望才许到一半。",
            "{happy}昨晚流星，那半个愿望，|{smug}下半句我想好了。", "愿望先打个草稿"),
        story("stare", "跟海星比发呆", "今天跟海星比发呆。",
            "今天跟海星比发呆。",
            "海星没动。|{smug}我也没动。",
            "{wow}比发呆呢，鼻子痒……|{hide}忍住。",
            "{down}发呆比输了。|{smug}海星本来就不会动。",
            "{up}海星说再比一场。|{down}……它说了吗？", "别跟我说话，在比赛"),
        story("radio", "修一个捡来的收音机", "今天捡了个收音机。",
            "捡到个收音机。|{up}里头沙沙响。",
            "{down}收音机调了半天，|还是沙沙。",
            "{wow}哦。|{smug}收音机里头是沙子。",
            "{happy}收音机倒出来一捧沙。|安静了。",
            "{star}收音机今早唱了一句！|{down}就一句。", "沙沙，沙沙沙"),
        story("gift", "给小虾准备生日礼物", "今天小虾过生日。",
            "{happy}今天小虾过生日。|{down}送什么好呢？",
            "{smug}小虾的礼物有了。|一颗最圆的句号。",
            "{down}礼物包好了。|{hide}蝴蝶结打成了死结。",
            "{happy}小虾舍不得拆礼物，|{heart}抱着睡了。",
            "小虾还没拆礼物。|{smug}里面是句号，别说。", "嘘，在包礼物"),
        story("map", "画空格键底下的地图", "今天在画空格底下的地图。",
            "我在画空格底下的地图。",
            "地图上，这儿是床。|{up}这儿……不知道是哪儿。",
            "{smug}顺着地图走，|{wow}撞墙了。",
            "{hide}……地图拿反了。",
            "{smug}按地图走，五步到家。|{down}本来也是五步。", "这儿是床，这儿是窗"),
        story("scarf", "织围巾", "今天在织围巾。",
            "{smug}想织条围巾。|先起个头。",
            "{wow}织着织着，线不见了。|{down}缠我身上了。",
            "{smug}现在，|我就是围巾。",
            "{happy}围巾织了一小截，|给尾巴围上。",
            "{happy}尾巴说，围巾很暖和。", "线呢，线呢"),
        story("photo", "拍证件照", "今天拍证件照。",
            "{happy}今天拍证件照。|先洗把脸。",
            "拍照的说，别笑。|{calm}我没笑，我长这样。",
            "{down}照片拍糊了。|{smug}是海在动。",
            "挑了张最糊的照片。|{star}看着像在飞。",
            "{happy}那张糊的照片，我夹书里了。", "茄——子"),
        story("guest", "等小虾来家里做客", "今天小虾来做客。",
            "{happy}小虾今天来做客。|我把床底下也擦了。",
            "{down}小虾说它在路上。|{up}路上是哪儿？",
            "{star}小虾来了！|{smug}带了饼干，有点咸。",
            "{wave}小虾回家了。|{down}屋里一下子好大。",
            "{happy}小虾落了只手套。|{smug}说明还会来。", "床底下也擦擦"),
    )

    /** The story of [day]: every one comes once before any comes again, in an order of this 小K's own ([seed]). */
    fun on(day: LocalDate, seed: Long): Story {
        val n = ALL.size
        val d = day.toEpochDay()
        val round = Math.floorDiv(d, n.toLong())
        fun order(r: Long) = ALL.indices.shuffled(kotlin.random.Random(seed * 31 + r))
        var o = order(round)
        // the last of one round is never also the first of the next
        if (o.first() == order(round - 1).last()) o = o.drop(1) + o.first()
        return ALL[o[Math.floorMod(d, n.toLong()).toInt()]]
    }

    /** The day this 小K was born orders its days: two of them are not busy with the same thing. */
    fun seed(prefs: com.kk.shurufa.Prefs): Long = prefs.state.getString(com.kk.shurufa.Prefs.KAY_BORN, "").orEmpty().hashCode().toLong()

    /** Which part of the day [hour] is: morning, noon, afternoon, evening. The small hours still belong to the evening before. */
    fun part(hour: Int) = when (hour) { in 5..10 -> 0; in 11..14 -> 1; in 15..18 -> 2; else -> 3 }

    /** The day whose story is being told at [hour] of [today]. */
    fun dayOf(today: LocalDate, hour: Int): LocalDate = if (hour < 5) today.minusDays(1) else today

    /** What 小K has been up to by [hour], in plain words, for the chat to know. */
    fun sofar(today: LocalDate, hour: Int, seed: Long): String {
        val s = on(dayOf(today, hour), seed)
        return s.what + "。" + s.parts.take(part(hour) + 1).joinToString("") { Script.of(it.replace("|", "")).text }
    }
}
