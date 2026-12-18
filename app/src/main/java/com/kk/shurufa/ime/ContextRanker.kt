package com.kk.shurufa.ime

/** The editor action is a hint, never a package name or a per-app history. */
enum class WritingScene { GENERAL, CHAT, SEARCH, DOCUMENT }

/**
 * Small interpolated backoff model over the existing local grammar and dictionary tables.
 * A row carries rank, not absolute frequency. Give longer contexts a head start, a smaller
 * bonus for agreement across rows, and defer near-duplicate prefixes until the fourth slot.
 * Pins and the latest explicit context stay ahead. Other personal evidence
 * competes with public rows, rather than taking up the first eight slots.
 */
internal object ContextRanker {
    private val conversational = buildMap {
        fun add(contexts: String, words: String) {
            val row = words.split(' ')
            for (key in contexts.split(' ')) put(key, row)
        }
        add("上午 下午 明早", "有空吗 开会 几点 一起 去")
        add("晚上 今晚 周末", "有空吗 一起 去 几点")
        add("今天 明天 后天", "晚上 下午 早上 有空吗")
        add("周一 周二 周三 周四 周五 周六 周日", "上午 下午 晚上 见")
        add("下周 下个星期", "一 见 再说")
        add("我在", "这里 路上 公司 家里")
        add("我想", "要 去 问一下 你")
        add("等我", "一下 回来 到了")
        add("到家 到了", "了 吗 给我发消息")
        add("开会 会议", "时间 结束 讨论 之后")
        add("有空", "吗 的时候 一起")
        add("请", "问 帮我 稍等 您")
        add("请问", "一下 怎么 有")
        add("收到", "了 谢谢 请回复")
        add("谢谢", "你 啦 辛苦了 大家")
        add("晚安", "好梦 明天见 啦")
        add("早安 早上好", "呀 大家 今天")
        add("辛苦", "了 你了 大家了")
        add("吃饭 上班 下班", "了 吗 的时候 时间")
    }
    private val formal = mapOf(
        "请" to listOf("确认", "查收", "尽快"),
        "会议" to listOf("纪要", "时间", "安排"),
        "收到" to listOf("后", "请回复", "了"),
        "项目" to listOf("进度", "负责人", "计划"),
        "谢谢" to listOf("大家", "您的支持", "配合")
    )
    private val web = setOf("楼主", "部落", "网易", "博客", "播放列表", "载入", "点击", "登录", "大盘", "最新版", "下载")

    fun rank(han: String, scene: WritingScene, table: TsvIndex?, out: LinkedHashSet<String>,
             personal: List<ZhMemory.Evidence> = emptyList(), excluded: String? = null) {
        val scores = LinkedHashMap<String, Int>(32)
        var hinted = scene == WritingScene.SEARCH
        for (len in minOf(4, han.length) downTo 1) {
            val key = han.takeLast(len)
            if (!hinted) {
                val row = when (scene) {
                    WritingScene.DOCUMENT -> formal[key]
                    else -> conversational[key]
                }
                if (row != null && (len > 1 || han.length == 1 || key == "请")) {
                    hinted = true
                    val boost = if (scene == WritingScene.GENERAL) 110 else 122
                    row.forEachIndexed { i, w -> if (!han.endsWith(w)) scores[w] = boost - 6 * i }
                }
            }
            val list = table?.get(key) ?: continue
            list.split(' ').forEachIndexed { i, w ->
                if (w.isEmpty()) return@forEachIndexed
                val penalty = if (scene != WritingScene.SEARCH && w in web) 40 else 0
                val score = 68 + 17 * (len - 1) - 5 * i + minOf(2, w.length - 1) - penalty
                scores[w] = scores[w]?.let { maxOf(it, score) + 2 } ?: score
            }
            if (scores.size >= 18) break
        }
        for (e in personal) {
            val known = scores[e.word]
            val exact = e.length == han.length
            // Same units as the ranked public rows. Evidence saturates after
            // five observations. A shared suffix alone cannot dominate.
            val strength = (e.count.coerceAtMost(5f) * 11).toInt()
            val learned = when {
                e.pinned -> 1000
                e.recent -> 200
                exact -> 76 + strength
                else -> 45 + minOf(3, e.length) * 5 + strength / 2
            }
            scores[e.word] = if (known == null) learned else maxOf(learned, known) + minOf(15, strength / 3)
        }
        if (excluded != null) scores.remove(excluded)
        val ordered = scores.entries.sortedByDescending { it.value }
        for ((word, _) in ordered) {
            if (out.size >= 3) break
            // The bare character and a useful longer phrase can both be right.
            // Avoid spending every visible slot on variants of the same beginning.
            if (out.count { it.firstOrNull() == word.firstOrNull() } < 2) out += word
        }
        for ((word, _) in ordered) out += word
    }
}
