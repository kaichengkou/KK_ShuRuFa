package com.kk.shurufa.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons

import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog

import androidx.compose.material3.Checkbox

import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.outlined.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kk.shurufa.Prefs
import com.kk.shurufa.ime.Background
import com.kk.shurufa.ime.SentencePack
import com.kk.shurufa.keyboard.Key
import com.kk.shurufa.keyboard.KeyOverride
import com.kk.shurufa.keyboard.LayoutRepo
import com.kk.shurufa.keyboard.Dir
import com.kk.shurufa.rime.RimeEngine
import com.kk.shurufa.said

// 设置 · 语言, 中文, 符号与数学, 剪贴板 and 键位编辑.

private val LANG_NAMES = mapOf("zh" to "中文（雾凇拼音）", "ru" to "Русский", "en" to "English")

@Composable
internal fun LanguagesPage(prefs: Prefs) {
    Group("启用的语言") {
        var order by remember {
            val enabled = prefs.languages
            mutableStateOf(enabled + LANG_NAMES.keys.filter { it !in enabled })
        }
        var enabled by remember { mutableStateOf(prefs.languages.toSet()) }
        fun save() = prefs.put(Prefs.LANGUAGES, order.filter { it in enabled }.joinToString(","))
        order.forEachIndexed { i, id ->
            val name = LANG_NAMES[id] ?: id
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).tapRow().toggleable(id in enabled, role = androidx.compose.ui.semantics.Role.Checkbox) {
                    val next = if (it) enabled + id else enabled - id
                    if (next.isNotEmpty()) { enabled = next; save() }
                }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = id in enabled, onCheckedChange = null)
                    Text(name, Modifier.padding(start = 12.dp))
                }
                IconButton(enabled = i > 0, onClick = { order = order.toMutableList().apply { add(i - 1, removeAt(i)) }; save() }) { Icon(Icons.Filled.KeyboardArrowUp, "${name}往上移") }
                IconButton(enabled = i < order.size - 1, onClick = { order = order.toMutableList().apply { add(i + 1, removeAt(i)) }; save() }) { Icon(Icons.Filled.KeyboardArrowDown, "${name}往下移") }
            }
        }
        Note("滑动空格按这个顺序切换。没勾选的语言，长按地球键也能临时用一下。")
        Toggle(prefs, Prefs.PER_APP_LANG, "按应用记住语言", "比如 Telegram 记住俄语，微信记住中文", true)
    }
    Group("俄语和英语") {
        Toggle(prefs, Prefs.WORD_AUTOCORRECT, "自动纠错", "按空格或标点时，结合前面的词改掉明显的手误，比如 teh → the。认得的词和名字不改，改错了按一下删除键就退回", true)
        Toggle(prefs, Prefs.WORD_PREDICT, "补全和下一个词", null, true)
        Reveal(watch(prefs, Prefs.WORD_PREDICT) { prefs.wordPredict }, "英俄键位打反时提示") {
            Toggle(prefs, Prefs.LAYOUT_RESCUE, "英俄键位打反时提示", "两种语言都启用时，误打 ghbdtn 可以点「привет 换」", true)
        }
        Toggle(prefs, Prefs.AUTO_CAP, "句首自动大写", null, true)
        Toggle(prefs, Prefs.DOUBLE_SPACE, "双击空格输入句号", null, true)
        Toggle(prefs, Prefs.STRESS_MODE, "重音模式", "俄语元音上滑输入带重音的字母（а́ е́ и́ …），不开时长按也有", false)
        Toggle(prefs, Prefs.WORD_LEARN, "从我打的字里学习", "记住常用的词、搭配和写法，久不用的慢慢淡忘。只存在本机", true)
        val ctx = androidx.compose.ui.platform.LocalContext.current
        var cleared by remember { mutableStateOf(false) }
        RowButton(if (cleared) "已清除" else "清除学到的词", enabled = !cleared) { com.kk.shurufa.ime.WordPredictor.clearAll(ctx); cleared = true }
    }
}

@Composable
internal fun ChinesePage(prefs: Prefs, openDict: () -> Unit) {
    val ctx = LocalContext.current
    Group("候选") {
        Toggle(prefs, Prefs.ZH_TRAD, "输出繁体", null, false)
        Toggle(prefs, Prefs.ZH_EMOJI, "候选里带 emoji", null, true)
        Toggle(prefs, Prefs.TONE_FILTER, "逐字选和声调筛选", "展开候选后每个音节一格，点哪格换哪个字，也能只看某个声调。词库里没有的词这样拼一次就记住", true)
        Toggle(prefs, Prefs.RARE_ANNOTATE, "生僻字注音", null, true)
        Toggle(prefs, Prefs.ZH_MIXED, "中文键盘混输英俄语", "打 latex 可以点选 LaTeX，打 ghbdtn 可以点选 привет，空格照常选中文", true)
        Toggle(prefs, Prefs.PANGU, "盘古之白 · 自动加空格", "汉字和英文、数字之间自动隔开，如「用 iPhone 拍了 3 张」", false)
    }
    Group("猜得更准") {
        Toggle(prefs, Prefs.ZH_CORRECTION, "按键纠错", "按错邻键、颠倒、漏按时补上你想打的词，空格仍选原来的首项。切换后要整理一次词库", true)
        Reveal(watch(prefs, Prefs.ZH_CORRECTION) { prefs.zhCorrection }, "纠错批注") {
            Toggle(prefs, Prefs.TYPO_MARK, "纠错批注", "候选后面用小字标出改了哪里，比如 p→o", true)
        }
        Toggle(prefs, Prefs.ZH_PREDICT, "联想", "上屏后推荐下一个词", true)
        Toggle(prefs, Prefs.ZH_SENTENCE, "离线整句重排", "打全拼时结合前后文，把更合适的同音句提到第二位。只在本机计算", true)
        Reveal(watch(prefs, Prefs.ZH_SENTENCE) { it.getBoolean(Prefs.ZH_SENTENCE, true) }, "允许整句成为首选", "整句增强") {
            ContextModelRow(prefs)
            Toggle(prefs, Prefs.ZH_SENTENCE_FIRST, "允许整句成为首选", "把握较大时排第一，空格直接上屏，原首选留在旁边", false)
        }
        Toggle(prefs, Prefs.ZH_PREDICT_LEARN, "联想记住我的习惯", "记住你选过的词和搭配，用在联想、整句和听写里。只存在本机", true)
        run {
            var cleared by remember { mutableStateOf(false) }
            RowButton(if (cleared) "已清除" else "清除联想、整句和听写记忆", enabled = !cleared) { com.kk.shurufa.ime.ZhMemory.clearAll(ctx); cleared = true }
        }
    }
    Group("拼音") {
        Toggle(prefs, Prefs.PINYIN_MODE, "拼音模式", "上屏带声调的拼音，比如 nǐ hǎo", false)
        Toggle(prefs, Prefs.ZH_PREEDIT_INLINE, "拼音写进输入框", "打字时拼音直接出现在输入框里", false)
    }
    Group("词库") {
        LinkRow("自定义词库") { openDict() }
        var started by remember { mutableStateOf(false) }
        LinkRow("重新整理词库", if (started) "正在整理…" else "", sub = "候选不对劲或打不出词时用，约一分钟，期间中文暂不可用", icon = null, enabled = !started) { started = true; RimeEngine.redeploy(ctx) }
    }
}

@Composable
internal fun SymbolsPage(prefs: Prefs) {
    Group("符号") {
        Toggle(prefs, Prefs.DOUBLE_PERIOD, "双击句号输入省略号", null, true)
        Toggle(prefs, Prefs.AUTO_PAIR, "括号和引号自动配对", "选中文字时会包住它", true)
        Toggle(prefs, Prefs.SMART_PUNCT, "数字后的标点保持半角", "3.14 不会变成 3。14", true)
        Toggle(prefs, Prefs.SYMBOL_RETURN, "输入符号后回到字母键盘", "想连着打，点面板里的锁", true)
        IntSlider(prefs, Prefs.SYMBOL_MEMORY, "记住符号面板的时间", 7, 0..30, "秒", "这么久之内再点 !#1，直接回到符号面板")
    }
    Group("数字和数学") {
        Choice(prefs, Prefs.NUM_MODE, "数字键盘", listOf("simple" to "标准", "sci" to "学术"))
        Toggle(prefs, Prefs.NUMBER_FIELD_MATH, "数字输入框弹出数字键盘", null, true)
        Toggle(prefs, Prefs.MATH_CALC, "按 = 后给出计算结果", null, true)
        Choice(prefs, Prefs.MATH_FORMAT, "数学符号输出为", listOf("uni" to "文本", "tex" to "LaTeX"))
    }
    EmojiGroup(prefs)
}

@Composable
private fun EmojiGroup(prefs: Prefs) {
    val ctx = LocalContext.current
    val data = remember { com.kk.shurufa.ime.EmojiData(ctx).also { runCatching { it.load() } } }
    var version by remember { mutableStateOf(data.version) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Group("表情") {
        Toggle(prefs, Prefs.EMOJI_AUTO_UPDATE, "自动检查新表情", "每周最多一次，从 unicode.org 下载。手机画不出的会自动隐藏", true)
        LinkRow("现在检查", status.ifEmpty { "Emoji $version" }, icon = null, enabled = !busy) {
            busy = true; status = "正在检查…"
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            Thread {
                val r = runCatching { com.kk.shurufa.ime.EmojiData.update(ctx, version) }
                main.post {
                    busy = false
                    r.onSuccess { v ->
                        if (v == null) status = "已是最新"
                        else { version = v; status = "已更新到 Emoji $v" }
                        prefs.state.edit().putLong(Prefs.EMOJI_CHECKED, System.currentTimeMillis())
                            .putLong(Prefs.EMOJI_RELOAD, System.currentTimeMillis()).apply()
                    }.onFailure { status = "检查失败：${it.said("网络错误")}" }
                }
            }.start()
        }
    }
}

@Composable
internal fun ClipboardPage(prefs: Prefs) {
    Group {
        Toggle(prefs, Prefs.CLIP_SUGGEST, "复制后在候选栏提示粘贴", "5 分钟内最多出现两次，点过就不再提示", true)
        Toggle(prefs, Prefs.CLIP_PRIVATE_CODES, "验证码不进历史", "单独复制的 4 到 8 位数字也算。密码管理器标记过的内容从不记录", true)
        Toggle(prefs, Prefs.CLIP_PLAIN, "复制和粘贴只用纯文本", "不带字体、颜色和链接。文字编辑面板里也能切换", false)
        IntSlider(prefs, Prefs.CLIP_KEEP, "保留的条数", 40, 10..200, "条", "收藏的不算在内")
    }
    Group("面板") {
        IntSlider(prefs, Prefs.CLIP_COLUMNS, "收藏的列数", 2, 2..4, "列")
        IntSlider(prefs, Prefs.CLIP_MAX_CHARS, "每条最多显示", 80, 20..300, "字", "只影响预览，粘贴的是全文。超过 2 万字的不存")
        FloatSlider(prefs, Prefs.CLIP_FRICTION, "滑动阻尼", 0.8f, 0.4f..2.5f, "×", "越大越沉，甩一下滑过的越少")
    }
}

// ---- key editor ------------------------------------------------------------------------

@Composable
internal fun KeyEditorPage(prefs: Prefs) {
    val ctx = LocalContext.current
    var layoutId by remember { mutableStateOf("zh") }
    var tick by remember { mutableIntStateOf(0) }
    val rows = remember(layoutId, tick) {
        runCatching { LayoutRepo(ctx, overrides = { KeyOverrides.load(prefs, it) }).keyboard(layoutId).rows }.getOrDefault(emptyList())
    }
    var editing by remember { mutableStateOf<Key?>(null) }
    Group {
        Note("点一个键，改它上、下、左、右滑出的字符和长按选项，立即生效。")
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            val opts = listOf("zh" to "中文", "ru" to "俄语", "en" to "英文", "num" to "数字页")
            opts.forEachIndexed { i, (id, name) ->
                SegmentedButton(selected = layoutId == id, onClick = { layoutId = id }, shape = SegmentedButtonDefaults.itemShape(i, opts.size)) { Text(name) }
            }
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            rows.forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    row.forEach { k ->
                        val w = k.width
                        if (k.spacer) Spacer(Modifier.weight(w))
                        else {
                            val editable = k.main != null
                            Box(
                                Modifier.weight(w).height(46.dp).clip(RoundedCornerShape(8.dp))
                                    .background(if (editable) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .then(if (editable) Modifier.clickable { editing = k } else Modifier),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(k.main?.label ?: k.label ?: "", fontSize = if (k.main != null) 17.sp else 11.sp, maxLines = 1,
                                    color = if (editable) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                                k.flicks[Dir.UP]?.let {
                                    Text(it.label, fontSize = 9.sp, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Clip,
                                        modifier = Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 4.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
        if (remember(layoutId, tick) { KeyOverrides.load(prefs, layoutId).isNotEmpty() })
            TextButton(onClick = { KeyOverrides.clear(prefs, layoutId); tick++ }) { Text("恢复这个键盘的所有默认键位") }
    }
    editing?.let { k ->
        KeyEditDialog(k, onDismiss = { editing = null }, onSave = { o ->
            KeyOverrides.save(prefs, layoutId, k.main!!.text, o); editing = null; tick++
        })
    }
}

@Composable
private fun KeyEditDialog(k: Key, onDismiss: () -> Unit, onSave: (KeyOverride?) -> Unit) {
    var up by remember { mutableStateOf(k.flicks[Dir.UP]?.text.orEmpty()) }
    var down by remember { mutableStateOf(k.flicks[Dir.DOWN]?.text.orEmpty()) }
    var left by remember { mutableStateOf(k.flicks[Dir.LEFT]?.text.orEmpty()) }
    var right by remember { mutableStateOf(k.flicks[Dir.RIGHT]?.text.orEmpty()) }
    var long by remember { mutableStateOf(k.long.joinToString(" ") { it.text }) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑「${k.main?.label}」") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(up, { up = it }, Modifier.weight(1f), label = { Text("上滑") }, singleLine = true)
                    OutlinedTextField(down, { down = it }, Modifier.weight(1f), label = { Text("下滑") }, singleLine = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(left, { left = it }, Modifier.weight(1f), label = { Text("左滑") }, singleLine = true)
                    OutlinedTextField(right, { right = it }, Modifier.weight(1f), label = { Text("右滑") }, singleLine = true)
                }
                OutlinedTextField(long, { long = it }, Modifier.fillMaxWidth(), label = { Text("长按额外选项（空格分隔）") })
                Text("留空表示不放字符。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(KeyOverride(up, down, left, right, long.trim().split(Regex("\\s+")).filter { it.isNotEmpty() })) }) { Text("保存") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onSave(null) }) { Text("恢复默认") }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
}

// Keep progress across page changes. Only the settings button can start a network job.
private object ContextDownload {
    var progress by mutableStateOf<Int?>(null)
    var error by mutableStateOf(false)
    @Volatile var stop = false
}

@Composable
private fun ContextModelRow(prefs: Prefs) {
    val app = LocalContext.current.applicationContext
    val enabled = watch(prefs, Prefs.ZH_ENHANCED) { it.getBoolean(Prefs.ZH_ENHANCED, false) }
    val job = ContextDownload
    val progress = job.progress
    val action = when {
        progress == -1 -> "正在移除"
        progress != null -> "取消下载 $progress%"
        enabled -> "停用并移除"
        job.error -> "重试下载"
        else -> "下载并启用"
    }
    val note = when {
        job.error -> "操作未完成，请检查网络和可用空间后重试"
        enabled -> "打完长句稍停，结合上下文补出同音字词。只在本机运行"
        else -> "用整句话判断同音字词。模型来自 CyIME，约 35 MB，输入内容留在本机"
    }
    LinkRow("整句增强", action, sub = note, icon = null, enabled = progress != -1) {
        if (job.progress != null) {
            if (job.progress != -1) job.stop = true
            return@LinkRow
        }
        job.progress = if (enabled) -1 else 0
        job.error = false
        job.stop = false
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        Background.download({
            runCatching {
                val dir = SentencePack.dir(app)
                if (enabled) SentencePack.remove(dir)
                else {
                    SentencePack.download(dir, { value ->
                        main.post { job.progress = (value * 100).toInt().coerceIn(0, 99) }
                    }, { job.stop })
                    if (job.stop) SentencePack.remove(dir)
                }
            }.isSuccess
        }) { success ->
            job.progress = null
            job.error = !success && !job.stop
            if (success && !job.stop) prefs.put(Prefs.ZH_ENHANCED, !enabled)
        }
    }
}
