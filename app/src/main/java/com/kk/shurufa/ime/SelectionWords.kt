package com.kk.shurufa.ime

/** Alternatives for text already committed by any app. Readings are prepared
 * off the UI thread, bounded even for a run of polyphonic characters. */
internal object SelectionWords {
    private val peers = listOf(
        "实验 试验 测试 验证", "使用 采用 选用", "改进 改善 优化 完善", "修改 调整 更改 修订",
        "分析 研究 探讨", "因为 由于", "所以 因此 因而", "但是 不过 然而", "现在 目前 当下",
        "可以 能够 能", "知道 了解 清楚", "需要 必须",
        "好 很好 不错 可以", "好的 好呀 没问题 收到", "谢谢 感谢 多谢", "马上 立刻 立即",
        "非常 很 特别 十分", "完成 做完 搞定", "认为 觉得 以为", "问题 难题 疑问", "结果 结论",
        "办法 方法 方式 方案", "可能 也许 或许", "漂亮 好看 美观", "注意 留意 当心", "设置 设定 配置",
        "的 得 地", "他 她 它", "在 再", "做 作", "是 事 试 式", "都 的", "那里 哪里", "这个 那个",
    ).map { it.split(' ') }

    internal fun choices(text: String, tones: PinyinTones, query: (String) -> List<String>): List<String> {
        var variants = listOf("")
        for (c in text) {
            val readings = tones.readings(c).map { tones.split(it).first }.distinct().take(3)
            variants = variants.flatMap { prefix -> readings.map { prefix + it } }.distinct().take(6)
        }
        val sounds = variants.flatMap { query(it).filter { word ->
            word.length == text.length && word.all(::isCjk)
        }.take(12) }.distinct()
        val words = peers.filter { text in it }.flatten().filter { it != text }.distinct()
        return (sounds.filter { it in words } + words.take(1) + sounds.filter { it != text }.take(3) + words + sounds)
            .distinct().filter { it != text }.take(24)
    }
}
