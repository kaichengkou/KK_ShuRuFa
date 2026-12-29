package com.kk.shurufa.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kk.shurufa.AiAssist
import com.kk.shurufa.AiPlace
import com.kk.shurufa.Prefs
import com.kk.shurufa.Thinking
import com.kk.shurufa.keyboard.Key
import com.kk.shurufa.keyboard.Manner
import com.kk.shurufa.online.Llm
import com.kk.shurufa.said

// 设置 · AI 服务 and 小鲨鱼 (小K, 提示词, the model each AI feature uses).

@Composable
private fun ProviderCard(prefs: Prefs, p: com.kk.shurufa.online.Llm.Provider, onChanged: () -> Unit) {
    val L = com.kk.shurufa.online.Llm
    val main = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    var open by remember { mutableStateOf(false) }
    var key by remember { mutableStateOf(L.key(prefs, p.id)) }
    var base by remember { mutableStateOf(prefs.string(Llm.Keys.base(p.id))) }
    var shown by remember { mutableStateOf(false) }
    var test by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    val enabled = remember(tick) { L.enabledModels(prefs, p.id) }
    val current = remember(tick) { L.model(prefs, p.id) }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        val ready = remember(tick, key) { L.configured(prefs, p.id) }
        LinkRow(p.title, sub = if (ready) "${enabled.size} 个模型 · 默认 $current" else p.site,
            icon = if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown) { open = !open }
        Reveal(open) {
        OutlinedTextField(key, { key = it.trim(); prefs.put(Llm.Keys.key(p.id), key); onChanged() }, Modifier.fillMaxWidth().padding(vertical = 4.dp),
            label = { Text("API Key") }, singleLine = true, placeholder = { Text(p.keyHint) },
            visualTransformation = if (shown) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
            trailingIcon = { TextButton(onClick = { shown = !shown }) { Text(if (shown) "隐藏" else "显示") } })
        if (p.id == "custom") Choice(prefs, Llm.Keys.CUSTOM_PROTOCOL, "接口格式", Llm.Protocol.entries.map { it.id to it.title })
        if (p.id != "claude") OutlinedTextField(base, { base = it.trim(); prefs.put(Llm.Keys.base(p.id), base); onChanged() }, Modifier.fillMaxWidth().padding(vertical = 4.dp),
            label = { Text("接口地址") }, singleLine = true, placeholder = { Text(p.defaultBase.ifEmpty { "https://…/v1" }) })
        // models: the default one (tap for the list of enabled ones), and 管理模型 to enable more
        var pickDefault by remember { mutableStateOf(false) }
        var manage by remember { mutableStateOf(false) }
        var fetching by remember { mutableStateOf("") }
        PickRow("默认模型", current.ifEmpty { "未选择" }) { pickDefault = true }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = key.isNotBlank() && fetching != "…", onClick = {
                fetching = "…"
                Thread {
                    val r = runCatching { L.listModels(prefs, p.id) }
                    main.post {
                        r.onSuccess { L.setCachedModels(prefs, p.id, it); fetching = ""; tick++; manage = true }
                         .onFailure { fetching = it.said("获取失败") }
                    }
                }.start()
            }) { Text(if (fetching == "…") "正在获取…" else "看看有哪些模型") }
            TextButton(onClick = { manage = true }) { Text("选要用的模型") }
        }
        if (fetching.isNotEmpty() && fetching != "…") Text(fetching, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        if (pickDefault) PickerDialog("${p.title} 默认模型", enabled.map { it to it }, current, onPick = { m ->
            prefs.put(Llm.Keys.model(p.id), m); tick++; onChanged() }, onClose = { pickDefault = false })
        if (manage) {
            val all = (L.cachedModels(prefs, p.id) + L.MODEL_SUGGESTIONS[p.id].orEmpty() + enabled).distinct()
            var checked by remember { mutableStateOf(enabled.toSet()) }
            PickerDialog("要用 ${p.title} 的哪些模型", all.map { it to it }, null, checked, onPick = {}, onToggle = { m, on ->
                checked = if (on) checked + m else checked - m
                L.setEnabledModels(prefs, p.id, all.filter { it in checked })
                if (on && checked.size == 1) prefs.put(Llm.Keys.model(p.id), m)
                if (!on && m == L.model(prefs, p.id)) checked.firstOrNull()?.let { prefs.put(Llm.Keys.model(p.id), it) }
                tick++; onChanged()
            }, onClose = { manage = false })
        }
        var manual by remember { mutableStateOf("") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(manual, { manual = it.trim() }, Modifier.weight(1f).padding(vertical = 4.dp), singleLine = true,
                placeholder = { Text("手动添加模型名") })
            TextButton(enabled = manual.isNotBlank(), onClick = {
                L.setEnabledModels(prefs, p.id, enabled + manual)
                if (enabled.isEmpty() || L.model(prefs, p.id).isBlank()) prefs.put(Llm.Keys.model(p.id), manual)
                manual = ""; tick++; onChanged()
            }) { Text("添加") }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
            Text(test, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(enabled = key.isNotBlank(), onClick = {
                test = "正在测试…"
                Thread {
                    val r = runCatching {
                        val a = com.kk.shurufa.online.AiWriter.ACTIONS.first { it.id == "fix" }
                        L.complete(prefs, p.id, com.kk.shurufa.online.AiWriter.SYSTEM, com.kk.shurufa.online.AiWriter.prompt(a, "今天天气真好，我门去公园吧"))
                    }
                    main.post { test = r.fold({ "可以用：$it" }, { it.said("失败") }) }
                }.start()
            }) { Text("发一句试试") }
        }
        }
    }
}

@Composable
internal fun AiServicesPage(prefs: Prefs) {
    val L = com.kk.shurufa.online.Llm
    // the ones in use first, as they were when the page opened: a card must not jump away while its Key is typed
    val used = remember { L.configuredIds(prefs).toSet() }
    val (mine, rest) = L.PROVIDERS.partition { it.id in used }
    if (mine.isNotEmpty()) Group("在用") { for (p in mine) ProviderCard(prefs, p) {} }
    Group(if (mine.isEmpty()) "填一家的 Key 就能用" else "也可以再加") {
        for (p in rest) ProviderCard(prefs, p) {}
    }
    PageNote("Key 只存在这台手机上。国内连不上 Gemini 时，可以用智谱 GLM-4-Flash 或硅基流动的免费小模型。")
    val today = com.kk.shurufa.online.AiBudget.today(prefs)
    if (today > 0) PageNote("今天请求了 $today 次。键盘每分钟最多问 ${com.kk.shurufa.online.AiBudget.PER_MINUTE} 次，服务说太频繁时会自己停一会儿。")
}

/** 小K: its name, the line of the day, the space key, talking and what it remembers. */
@Composable
private fun KayGroups(prefs: Prefs, ready: Boolean) {
    val ctx = LocalContext.current
    val kay = remember { com.kk.shurufa.ime.Kay(ctx, prefs) }
    Group("小鲨鱼") {
        LocalPageKeys.current?.add(Prefs.KAY_NAME)
        var name by remember { mutableStateOf(prefs.kayName) }
        Row(Modifier.found("名字"), verticalAlignment = Alignment.CenterVertically) {
            Text("名字", Modifier.weight(1f))
            OutlinedTextField(name, { v -> name = v.take(8); prefs.put(Prefs.KAY_NAME, name.trim()) }, singleLine = true,
                modifier = Modifier.width(150.dp), shape = RoundedCornerShape(14.dp), placeholder = { Text("小K") })
        }
        Note("今天是它出生的第 ${kay.age()} 天。点工具栏上的它打开主页，长按摸摸头。")
        Choice(prefs, Prefs.KAY_ICON, "工具栏上的图标", listOf("kay" to "小K", "shark" to "线描鲨鱼", "shark_fin" to "鱼鳍", "ai" to "小星星"))
        Toggle(prefs, Prefs.KAY_SPACE, "空格键上也有它", "在语言名字旁边东张西望、唱歌、敲电脑，不影响打字", true)
        Toggle(prefs, Prefs.KAY_QUIET, "只在点它时说话", "主页上不主动开口、讲笑话，也不联网准备闲聊", false)
        Toggle(prefs, Prefs.KAY_GREET, "每天打个招呼", "每天第一次打开键盘时说一句，按任何键就消失", true)
        Reveal(ready && watch(prefs, Prefs.KAY_GREET) { it.getBoolean(Prefs.KAY_GREET, true) }, "这句话让 AI 来写") {
            Toggle(prefs, Prefs.KAY_AI_GREET, "这句话让 AI 来写", "参考日期、节气、字数和最近五条问候，每天也准备一组闲聊。不发送你打的字", true)
        }
        // twice, for it cannot be brought back
        var step by remember { mutableIntStateOf(0) }
        LinkRow("清空它记得的事", listOf("", "再点一次清空", "都忘了")[step], "摸过几次头、你替它选过什么。只存在手机里，没有你打的字", icon = null, enabled = step < 2) {
            if (step == 1) com.kk.shurufa.keyboard.KayMemory(prefs).forget()
            step++
        }
    }
    Group("小K的声音") {
        LocalPageKeys.current?.addAll(listOf(Prefs.KAY_SOUND, Prefs.KAY_TIMBRE, Prefs.KAY_TUNE, Prefs.KAY_PACE))
        var feedback by remember { mutableStateOf("") }
        val playback = remember { com.kk.shurufa.ime.KayPlayback(ctx, prefs).apply { notice = { feedback = it } } }
        DisposableEffect(playback) { onDispose { playback.destroy() } }
        var mode by remember { mutableStateOf(prefs.kaySound) }
        val sample = "你好呀！我是${prefs.kayName.ifBlank { "小K" }}，住在你的键盘里。今天想写点什么？"
        fun play(words: String, manner: Manner = Manner.PLAIN) { feedback = ""; playback.speak(words, manner) }
        fun listen() = play(sample)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            val modes = listOf("babble" to "咿呀", "read" to "朗读")
            modes.forEachIndexed { i, (id, label) ->
                SegmentedButton(selected = mode == id, onClick = {
                    playback.stop(); feedback = ""
                    mode = id; prefs.put(Prefs.KAY_SOUND, id)
                }, shape = SegmentedButtonDefaults.itemShape(i, modes.size)) { Text(label) }
            }
        }
        if (mode == "babble") {
            Note("在主页点亮喇叭，它就跟着字咿呀说话。换音色、松开滑块都会说一句给你听。")
            Choice(prefs, Prefs.KAY_TIMBRE, "音色", listOf("milk" to "奶声", "bell" to "清脆", "soft" to "软糯"), onDone = ::listen)
            IntSlider(prefs, Prefs.KAY_TUNE, "音高", 0, -6..6, " 个半音", onDone = ::listen)
            IntSlider(prefs, Prefs.KAY_PACE, "语速", 100, 60..150, "%", onDone = ::listen)
        } else Note("用手机的朗读引擎念出来，用不了时换成咿呀声。")
        if (feedback.isNotEmpty()) Note(feedback)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("试听")
            TextButton(onClick = ::listen) { Text("打招呼") }
            if (mode == "babble") {
                TextButton(onClick = { play("嘀嘀咕咕……嘀嘀咕咕……没说你。", Manner.LOW) }) { Text("嘀咕") }
                TextButton(onClick = { play("嗯哼哼～啦啦啦，嗯哼～", Manner.HUM) }) { Text("哼歌") }
            }
            TextButton(onClick = { play("嗯？到我值班了？醒了醒了……鳍还没醒。", Manner.DROWSY) }) { Text("犯困") }
        }
    }
    Reveal(watch(prefs, Prefs.KAY_SPACE) { prefs.kayOnSpace }, "多久动一下", "长动作的比例", "动作速度", "多久说一句话", "一句话停留", "小字大小") {
        Group("空格键上的它") {
            IntSlider(prefs, Prefs.KAY_ACT_EVERY, "多久动一下", 8, 3..60, " 秒", "停笔一会儿后才开始")
            IntSlider(prefs, Prefs.KAY_LONG_SHARE, "长动作的比例", 35, 0..100, "%", "唱歌、敲电脑、晒太阳、啃小鱼干、做操。摸头可以叫停")
            IntSlider(prefs, Prefs.KAY_SPEED, "动作速度", 70, 30..150, "%")
            IntSlider(prefs, Prefs.KAY_SAY_EVERY, "多久说一句话", 40, 10..300, " 秒")
            IntSlider(prefs, Prefs.KAY_SAY_SEC, "一句话停留", 12, 3..60, " 秒", "重新打字就收起")
            IntSlider(prefs, Prefs.KAY_SAY_SIZE, "小字大小", 100, 70..150, "%")
        }
    }
    val log = remember { kay.log() }
    if (log.isNotEmpty()) Group("最近的一言") {
        val fmt = java.time.format.DateTimeFormatter.ofPattern("M月d日")
        for ((day, line) in log.take(14)) Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
            Text(day.format(fmt) + " " + com.kk.shurufa.ime.KayLines.weekday(day.dayOfWeek), Modifier.width(92.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(line, style = MaterialTheme.typography.bodyMedium)
        }
    }
    Reveal(ready, "每天最多聊", "显示 IP 属地") { Group("聊天") {
        IntSlider(prefs, Prefs.KAY_CHAT_CAP, "每天最多聊", 30, 5..100, " 句", "你说的话、它今天在忙的小事和你替它选过的，会发给 AI 服务。聊过的不保存，键盘关掉就忘了")
        Toggle(prefs, Prefs.KAY_SHOW_IP, "显示 IP 属地", "打开主页时向 Cloudflare 查一次网络出口地区，不附带输入内容", false)
    } }
}

/** 提示词: what 小鲨鱼 is told, in the person's own words if they want (blank: the built-in ones). */
@Composable
private fun PromptGroups(prefs: Prefs) {
    val name = prefs.kayName
    Group("提示词") {
        Note("小鲨鱼的人设和规矩，留空就用自带的。{名字} 和 {天数} 会换成它的名字和出生天数。")
        for ((key, title, def) in listOf(
            Triple(Prefs.KAY_PROMPT_CHAT, "聊天", com.kk.shurufa.ime.KayLines.chatSystem(name, 1)),
            Triple(Prefs.KAY_PROMPT_GREET, "每日一言", com.kk.shurufa.ime.KayLines.greetSystem(name)),
            Triple(Prefs.KAY_PROMPT_CHATTER, "主页碎碎念", com.kk.shurufa.ime.KayLines.chatterSystem(name)))) {
            LocalPageKeys.current?.add(key)
            var text by remember { mutableStateOf(prefs.sp.getString(key, "") ?: "") }
            // the box is there while there is something of one's own in it, or was a moment ago
            var open by remember { mutableStateOf(text.isNotBlank()) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f))
                if (!open) TextButton(onClick = { open = true; text = def; prefs.put(key, def) }) { Text("在自带的上改") }
                else TextButton(onClick = { open = false; text = ""; prefs.put(key, "") }) { Text("恢复自带") }
            }
            Reveal(open) {
                OutlinedTextField(text, { v -> text = v; prefs.put(key, v) }, modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 12,
                    shape = RoundedCornerShape(14.dp), textStyle = MaterialTheme.typography.bodySmall,
                    placeholder = { Text("留空就用自带的", style = MaterialTheme.typography.bodySmall) })
            }
        }
    }
}

/** 用 AI 做什么: each feature and the model it uses. The services themselves are on [AiServicesPage]. */
@Composable
internal fun OnlinePage(prefs: Prefs, openServices: () -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    val targets = remember(tick) { com.kk.shurufa.online.Llm.targets(prefs) }
    var pickAi by remember { mutableStateOf(false) }
    var pickTr by remember { mutableStateOf(false) }
    Group {
        LinkRow("AI 服务", if (targets.isEmpty()) "还没填 Key" else "${targets.size} 个模型",
            sub = if (targets.isEmpty()) "聊天、改写、AI 候选和云联想要用。翻译不填也能离线用" else null, onClick = openServices)
    }
    val ready = targets.isNotEmpty()
    KayGroups(prefs, ready)
    // what needs a model waits until there is one
    Reveal(ready, "改写用的模型", "模型想多久再回答") { Group("改写和聊天") {
        val cur = com.kk.shurufa.online.Llm.resolve(prefs, prefs.aiProvider)
        PickRow("改写用的模型", cur?.let { com.kk.shurufa.online.Llm.targetLabel(prefs, it) } ?: "未选择") { pickAi = true }
        if (pickAi) PickerDialog("改写用哪个模型", targets, cur, onPick = { prefs.put(Prefs.AI_PROVIDER, it); tick++ }, onClose = { pickAi = false })
        Choice(prefs, Prefs.AI_THINKING, "模型想多久再回答", Thinking.entries.map { it.id to it.title })
        Note("不思考最快、最省额度；调深一些，难题和长文更周到，但要多等几秒。")
    } }
    Reveal(ready) { Group("改写的选项") {
        LocalPageKeys.current?.add(Prefs.KAY_BASE_ACTIONS)
        var base by remember { mutableStateOf(prefs.kayBaseActions ?: com.kk.shurufa.online.AiWriter.baseText) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("名称：要怎么改", Modifier.weight(1f), fontWeight = FontWeight.Medium)
            if (prefs.kayBaseActions != null) TextButton(onClick = {
                prefs.sp.edit().remove(Prefs.KAY_BASE_ACTIONS).apply(); base = com.kk.shurufa.online.AiWriter.baseText
            }) { Text("恢复自带") }
        }
        OutlinedTextField(base, { v -> base = v; prefs.put(Prefs.KAY_BASE_ACTIONS, v) }, modifier = Modifier.fillMaxWidth(), minLines = 4, maxLines = 14,
            shape = RoundedCornerShape(14.dp), textStyle = MaterialTheme.typography.bodySmall)
        Note("一行一个：冒号前是按钮上的名字，冒号后告诉 AI 怎么改。")
    } }
    Reveal(ready) { Group("我自己的改法") {
        LocalPageKeys.current?.add(Prefs.KAY_CUSTOM_ACTIONS)
        var text by remember { mutableStateOf(prefs.sp.getString(Prefs.KAY_CUSTOM_ACTIONS, "") ?: "") }
        OutlinedTextField(text, { v -> text = v; prefs.put(Prefs.KAY_CUSTOM_ACTIONS, v) }, modifier = Modifier.fillMaxWidth(), minLines = 3,
            shape = RoundedCornerShape(14.dp), placeholder = { Text("一行一条，比如：\n改成朋友圈文案\n翻成东北话\n语气软一点，加个表情") })
        Note("排在上面那些后面。改写时点「✎ 我来说」打的那句也会记到这里。")
    } }
    Reveal(ready) { PromptGroups(prefs) }
    Reveal(ready, "AI 候选 · 拼音转整句", "几个音节起问", "拼音停顿", "整句带上前文", "云联想 · 接着写", "上屏停顿", "接写带上前文", "给几种接法",
        "只在 Wi-Fi 下问", "显示在", "帮打字用的模型") { Group("AI 帮打字") {
        LocalPageKeys.current?.add(Prefs.AI_ASSIST)
        var mode by remember { mutableStateOf(prefs.aiAssist) }
        fun set(next: AiAssist) { mode = next; prefs.put(Prefs.AI_ASSIST, next) }
        // what leaves the phone is said beside the switch that lets it
        SwitchRow("AI 候选 · 拼音转整句", "停顿后发送拼音、本地首选和前面几十个字。空格仍选本地第一项", mode.candidate, { set(AiAssist.of(it, mode.cloud)) })
        Reveal(mode.candidate, "几个音节起问", "拼音停顿", "整句带上前文") {
            IntSlider(prefs, Prefs.AI_CAND_SYLLABLES, "几个音节起问", 3, 2..8, " 个")
            IntSlider(prefs, Prefs.AI_CAND_PAUSE, "拼音停顿", 450, 200..1500, " 毫秒")
            IntSlider(prefs, Prefs.AI_CAND_CONTEXT, "整句带上前文", 20, 0..80, " 字")
        }
        SwitchRow("云联想 · 接着写", "上屏后发送光标前的一段文字，预测下一句", mode.cloud, { set(AiAssist.of(mode.candidate, it)) })
        Reveal(mode.cloud, "上屏停顿", "接写带上前文", "给几种接法") {
            IntSlider(prefs, Prefs.CLOUD_PAUSE, "上屏停顿", 300, 150..1500, " 毫秒")
            IntSlider(prefs, Prefs.CLOUD_CONTEXT, "接写带上前文", 80, 20..200, " 字")
            IntSlider(prefs, Prefs.CLOUD_COUNT, "给几种接法", 3, 1..5, " 种")
        }
        Reveal(mode != AiAssist.OFF, "只在 Wi-Fi 下问", "显示在", "帮打字用的模型") {
            Toggle(prefs, Prefs.AI_UNMETERED, "只在 Wi-Fi 下问", null, false)
            Choice(prefs, Prefs.AI_PLACE, "显示在", listOf(AiPlace.FLOAT.id to "键盘右上角", AiPlace.BAR.id to "候选栏里"), def = AiPlace.FLOAT.id)
            if (targets.isNotEmpty()) {
                var pickQuick by remember { mutableStateOf(false) }
                val q = prefs.quickTarget.takeIf { it.isNotEmpty() }?.let { com.kk.shurufa.online.Llm.resolve(prefs, it) }
                PickRow("帮打字用的模型", q?.let { com.kk.shurufa.online.Llm.targetLabel(prefs, it) } ?: "和改写相同") { pickQuick = true }
                if (pickQuick) PickerDialog("帮打字用哪个模型", listOf("" to "和改写相同") + targets, prefs.quickTarget,
                    onPick = { prefs.put(Prefs.QUICK_TARGET, it); tick++ }, onClose = { pickQuick = false })
            }
        }
        Note("临时模式、密码框和地址栏里都不发送。")
    } }
    Group("翻译") {
        val engines = listOf("auto" to "自动（有 AI 用 AI，否则离线）", "mlkit" to "离线（ML Kit）") + targets
        val curE = prefs.translateEngine
        PickRow("翻译引擎", engines.firstOrNull { it.first == curE }?.second ?: com.kk.shurufa.online.Llm.targetLabel(prefs, curE)) { pickTr = true }
        if (pickTr) PickerDialog("翻译引擎", engines, curE, onPick = { prefs.put(Prefs.TRANSLATE_ENGINE, it); tick++ }, onClose = { pickTr = false })
        Choice(prefs, Prefs.TRANSLATE_TARGET, "默认翻译成", com.kk.shurufa.online.TranslateService.LANGS.take(3))
        Reveal(ready, "AI 翻译：停顿多久再译") {
            IntSlider(prefs, Prefs.TRANSLATE_PAUSE, "AI 翻译：停顿多久再译", 1200, 300..3000, " 毫秒", "打完一句或按上屏时立刻译")
        }
        Toggle(prefs, Prefs.TRANSLATE_WIFI, "离线模型只在 Wi-Fi 下载", "每种语言约 30 MB，只下载一次", false)
    }
}
