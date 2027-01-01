package com.kk.shurufa.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kk.shurufa.Prefs
import com.kk.shurufa.said
import com.kk.shurufa.voice.VoiceEngine
import com.kk.shurufa.voice.VoiceModels

// 设置 · 语音输入.

/** A downloadable model row: title, size, state, and 下载 / 停止 / 删除. */
@Composable
private fun ModelRow(title: String, note: String, installed: Boolean,
                     download: ((progress: (Float) -> Unit, cancelled: () -> Boolean) -> Unit), delete: () -> Unit) {
    var progress by remember { mutableStateOf(-1f) }
    var have by remember { mutableStateOf(installed) }
    var cancel by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    val main = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(when {
                progress >= 0f -> "正在下载 ${(progress * 100).toInt()}%"
                msg.isNotEmpty() -> msg
                have -> "已下载 · $note"
                else -> note
            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        when {
            progress >= 0f -> TextButton(onClick = { cancel = true }) { Text("停止") }
            have -> TextButton(onClick = { delete(); have = false; msg = "已删除" }) { Text("删除") }
            else -> TextButton(onClick = {
                progress = 0f; cancel = false; msg = ""
                Thread {
                    val r = runCatching { download({ p -> main.post { progress = p } }, { cancel }) }
                    main.post {
                        progress = -1f
                        r.onSuccess { if (!cancel) { have = true; msg = "" } else msg = "已停止，下次会接着下载" }
                         .onFailure { msg = "下载失败：${it.said("网络错误")}，可以换个下载来源再试" }
                    }
                }.start()
            }) { Text("下载") }
        }
    }
    if (progress >= 0f) LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
}

@Composable
internal fun VoicePage(prefs: Prefs) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val granted = remember(tick) { com.kk.shurufa.voice.PermissionActivity.granted(ctx) }
    Group("中文听写") {
        var pick by remember { mutableStateOf(false) }
        var cur by remember { mutableStateOf(prefs.voiceEngine) }
        val engines = buildList {
            add(VoiceEngine.AUTO to "自动选择")
            if (VoiceEngine.hasDevice(ctx)) add(VoiceEngine.DEVICE to "手机自带离线识别")
            add(VoiceEngine.SYSTEM to "系统识别（可能联网）")
            add(VoiceEngine.LOCAL to "中文离线包")
            addAll(com.kk.shurufa.online.Llm.speechTargets(prefs))
        }
        // the permission is news only while it is missing
        if (!granted) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
            Text("还不能用麦克风", Modifier.weight(1f))
            Button(onClick = { com.kk.shurufa.voice.PermissionActivity.request(ctx) }) { Text("允许使用麦克风") }
        }
        PickRow("识别方式", engines.firstOrNull { it.first == cur }?.second ?: "仅离线") { pick = true }
        if (pick) PickerDialog("识别方式", engines, cur, onPick = { cur = it; prefs.put(Prefs.VOICE_ENGINE, it) }, onClose = { pick = false })
        Note(when {
            cur == VoiceEngine.AUTO -> "先用离线识别；手机上没有时，点麦克风会先问你要不要用系统服务，它可能联网。"
            cur == VoiceEngine.SYSTEM -> "系统服务可能联网。"
            '|' in cur -> "录音会发给这家服务。"
            else -> "录音不离开这台手机。"
        } + "临时模式只用离线识别，密码框里不能用语音。")
        Toggle(prefs, Prefs.VOICE_RETURN, "说完自动回到键盘", null, false)
    }
    Group("断句和标点") {
        Choice(prefs, Prefs.VOICE_PUNCT, "标点", listOf("full" to "完整标点", "chat" to "聊天风格", "none" to "不加标点"))
        Note(when (watch(prefs, Prefs.VOICE_PUNCT) { it.getString(Prefs.VOICE_PUNCT, "full") }) {
            "chat" -> "每段末尾不加句号，下一段用逗号接上。"
            "none" -> "只用空格分开。"
            else -> "逗号和句号按意思加。"
        })
        Toggle(prefs, Prefs.VOICE_FILLERS, "去掉语气词", "嗯、呃不上屏，「我，我觉得」只留一个我", true)
        Toggle(prefs, Prefs.VOICE_PANGU, "盘古之白 · 语音加空格", "如「我用 iPhone 拍了 3 张」", false)
        IntSlider(prefs, Prefs.VOICE_COMMIT_PAUSE, "一段话说完的停顿", 2000, 1000..4000, "ms", "想得慢可以调长，中途停顿不会截断")
        IntSlider(prefs, Prefs.VOICE_AUTO_STOP, "自动结束", 3, 0..10, "秒", "这么久没说话就停止收音，0 为不自动结束")
    }
    Group("中文离线包") {
        Note("任选一个即可。两个都装时优先用 X-ASR。")
        Choice(prefs, Prefs.VOICE_SOURCE, "下载来源", listOf("hf" to "Hugging Face", "mirror" to "国内镜像"))
        ModelRow("X-ASR · 169 MB", "流式听写，长句也能边说边看",
            remember(tick) { VoiceModels.StreamModel.installed(ctx) },
            { p, c -> VoiceModels.StreamModel.download(ctx, prefs.voiceSource, p, c) },
            { VoiceModels.StreamModel.delete(ctx) })
        ModelRow("SenseVoice Small · 240 MB", "整句听写，支持标点和数字",
            remember(tick) { VoiceModels.SenseVoiceModel.installed(ctx) },
            { p, c -> VoiceModels.downloadSenseVoice(ctx, prefs.voiceSource, p, c) },
            { VoiceModels.SenseVoiceModel.delete(ctx) })
        ModelRow("两路校对 · 196 KB", "需装好上面两个包。停顿后对照校正，省电时暂停。来自 CyIME · GitHub",
            remember(tick) { VoiceModels.Fusion.installed(ctx) },
            { p, c -> VoiceModels.Fusion.download(ctx, p, c) },
            { VoiceModels.Fusion.file(ctx).delete() })
    }
}
