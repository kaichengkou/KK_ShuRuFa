package com.kk.shurufa.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kk.shurufa.Brightness
import com.kk.shurufa.Prefs
import com.kk.shurufa.SpaceSwipe
import com.kk.shurufa.Tool
import com.kk.shurufa.ime.HapticEvent
import com.kk.shurufa.ime.Haptics
import com.kk.shurufa.keyboard.KbTheme
import com.kk.shurufa.online.FontPack
import kotlin.math.roundToInt

// 设置 · 外观, 动效, 振动与声音, 手势 and 工具栏.

@Composable
internal fun LookPage(prefs: Prefs) {
    val ctx = LocalContext.current
    Group("主题") {
        Choice(prefs, Prefs.STYLE, "风格", listOf("modern" to "简约", "paper" to "纸墨"), def = "modern")
        Choice(prefs, Prefs.THEME, "明暗", listOf(Brightness.SYSTEM.id to "跟随系统", Brightness.LIGHT.id to "浅色", Brightness.DARK.id to "深色"))
        var accent by remember(prefs.style) { mutableStateOf(prefs.accent) }
        Text("主体色", modifier = Modifier.found("主体色").padding(top = 6.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            KbTheme.ACCENTS.forEach { (id, v) ->
                val name = v.first
                // the swatches show each color as the keyboard would, in the theme it is in now
                val dark = KbTheme.isDark(ctx, prefs)
                val c = if (id == "system" && android.os.Build.VERSION.SDK_INT < 31) Color.Gray else Color(KbTheme.accentFor(ctx, id, dark))
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.tapRow().clickable { accent = id; prefs.put(Prefs.ACCENT, id) }) {
                    Box(Modifier.size(36.dp).clip(CircleShape).background(c)
                        .then(if (accent == id) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier),
                        contentAlignment = Alignment.Center) {
                        if (accent == id) Icon(Icons.Filled.Check, null, tint = if (dark) Color.Black else Color.White, modifier = Modifier.size(18.dp))
                    }
                    Text(name, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        Reveal(accent == "custom", "色相") { IntSlider(prefs, Prefs.ACCENT_HUE, "色相", 200, 0..359, "°") }
        IntSlider(prefs, Prefs.THEME_WARMTH, "色温", 0, -50..50, "", "往左偏冷，往右偏暖。纸墨嫌黄就往左拉")
        IntSlider(prefs, Prefs.THEME_SHADE, "底色深浅", 0, -50..50, "", "往右更深，按键更分明")
    }
    Group("按键") {
        IntSlider(prefs, Prefs.KEY_HEIGHT, "按键高度", 48, 36..64, "dp")
        FloatSlider(prefs, Prefs.KEY_GAP, "键间距（左右）", 5f, 2f..10f, "dp")
        FloatSlider(prefs, Prefs.ROW_GAP, "行间距（上下）", 8f, 2f..16f, "dp")
        FloatSlider(prefs, Prefs.KEY_RADIUS, "按键圆角", 8f, 0f..18f, "dp")
        IntSlider(prefs, Prefs.BOTTOM_PADDING, "键盘底部留白", 4, 0..24, "dp")
        Toggle(prefs, Prefs.KEY_BORDERS, "实心键的投影", null, true)
        Toggle(prefs, Prefs.NUMBER_ROW, "常驻数字行", null, false)
    }
    Group("文字") {
        FloatSlider(prefs, Prefs.LABEL_SCALE, "按键字号", 1f, 0.8f..1.3f, "×")
        FloatSlider(prefs, Prefs.HINT_SCALE, "角标字号", 1f, 0.7f..1.4f, "×")
        FloatSlider(prefs, Prefs.CAND_SCALE, "候选字号", 1f, 0.8f..1.4f, "×")
        androidx.compose.runtime.key(prefs.defaultHints) {
            Choice(prefs, Prefs.HINT_MODE, "角标", listOf("all" to "全部", "digits" to "只有数字", "none" to "不显示"), def = prefs.defaultHints)
        }
        Reveal(watch(prefs, Prefs.HINT_MODE) { prefs.hintMode } == "all", "显示四个方向的角标") {
            Toggle(prefs, Prefs.SHOW_ALL_HINTS, "显示四个方向的角标", "下滑、左滑、右滑的字符也画出来", false)
        }
        FontChoice(prefs)
        Choice(prefs, Prefs.CURSOR_LABELS, "文字编辑面板的按钮", listOf("icon" to "图标", "both" to "图标加文字", "text" to "文字"), def = Prefs.DEFAULT_CURSOR_LABELS)
    }
}

/** 字体: one font for keys, candidates and panels; 自选 takes a .ttf or .otf from the phone, and a few can be downloaded. */
@Composable
private fun FontChoice(prefs: Prefs) {
    val ctx = LocalContext.current
    val def = if (prefs.style == "paper") "serif" else "sans"
    LocalPageKeys.current?.add(Prefs.CAND_FONT)
    var v by remember(def) { mutableStateOf(prefs.font) }
    var hasFile by remember { mutableStateOf(com.kk.shurufa.keyboard.Ui.fontFile(ctx).isFile) }
    var error by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val dest = com.kk.shurufa.keyboard.Ui.fontFile(ctx)
        val tmp = java.io.File(dest.path + ".new")
        val ok = runCatching {
            ctx.contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
            android.graphics.Typeface.createFromFile(tmp)   // throws on a file that is not a font
            tmp.renameTo(dest)
        }.getOrDefault(false)
        tmp.delete()
        if (ok) { hasFile = true; error = null; v = "custom"; prefs.put(Prefs.CAND_FONT, "custom"); prefs.put(Prefs.FONT_STAMP, System.currentTimeMillis()) }
        else error = "这个文件不是能用的字体（要 .ttf 或 .otf）"
    }
    Column(Modifier.found("字体").padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("字体")
            ResetMark(v != def) { v = def; prefs.sp.edit().remove(Prefs.CAND_FONT).apply() }
        }
        val options = listOf("sans" to "黑体", "serif" to "宋体", "custom" to "自选")
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, (id, name) ->
                SegmentedButton(selected = v == id, shape = SegmentedButtonDefaults.itemShape(i, options.size), onClick = {
                    if (id == "custom" && !hasFile) pick.launch(arrayOf("font/*", "application/x-font-ttf", "application/x-font-otf", "application/octet-stream"))
                    else { v = id; prefs.put(Prefs.CAND_FONT, id) }
                }) { Text(name, maxLines = 1) }
            }
        }
        if (v == "custom" || hasFile) RowButton(if (hasFile) "换一个字体文件" else "选择字体文件（.ttf / .otf）") {
            pick.launch(arrayOf("font/*", "application/x-font-ttf", "application/x-font-otf", "application/octet-stream"))
        }
        error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        Column { for (f in FontPack.ALL) FontRow(f, chosen = v == f.id, choose = { v = f.id; prefs.put(Prefs.CAND_FONT, f.id) }) {
            f.delete(ctx)
            if (v == f.id) { v = def; prefs.sp.edit().remove(Prefs.CAND_FONT).apply() }
        } }
    }
}

/** A font that can be downloaded, its name written in it. A tap fetches it and then uses it. */
@Composable
private fun FontRow(font: FontPack, chosen: Boolean, choose: () -> Unit, delete: () -> Unit) {
    val ctx = LocalContext.current
    val now by androidx.compose.runtime.rememberUpdatedState(choose)
    val progress = font.progress
    var have by remember(progress == null) { mutableStateOf(font.installed(ctx)) }
    val app = ctx.applicationContext
    fun tap() { if (have) choose() else if (progress == null) font.fetch(app) { now() } }
    Column(Modifier.fillMaxWidth().tapRow().clickable(enabled = progress == null) { tap() }.padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Image(painterResource(font.sample), font.name, Modifier.height(26.dp),
                    colorFilter = ColorFilter.tint(if (chosen && have) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface))
                Text(when {
                    progress != null -> "正在下载 ${(progress * 100).toInt()}%"
                    font.problem != null -> font.problem!!
                    chosen && !have -> "还没下载，先用黑体"
                    else -> font.note
                }, style = MaterialTheme.typography.bodySmall, color = if (font.problem != null && progress == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            when {
                progress != null -> TextButton(onClick = { font.stop() }) { Text("停止") }
                have -> {
                    if (chosen) Icon(Icons.Filled.Check, "正在用", tint = MaterialTheme.colorScheme.primary)
                    TextButton(onClick = { delete(); have = false }) { Text("删除") }
                }
                else -> TextButton(onClick = { tap() }) { Text("下载 ${font.megabytes} MB") }
            }
        }
        if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
    }
}

@Composable
internal fun MotionPage(prefs: Prefs) {
    Group {
        Toggle(prefs, Prefs.ANIMATIONS, "动画", null, true)
        Reveal(watch(prefs, Prefs.ANIMATIONS) { prefs.animations }, "动画时长") { FloatSlider(prefs, Prefs.ANIM_SPEED, "动画时长", 1f, 0.5f..2f, "×", "越小越快") }
        Toggle(prefs, Prefs.KEY_PREVIEW, "按键气泡", "按下时在手指上方放大显示", true)
    }
}

@Composable
internal fun HapticsPage(prefs: Prefs) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val haptics = remember { Haptics(ctx, prefs) { view } }
    DisposableEffect(haptics) { onDispose { haptics.release() } }
    val found = LocalFound.current
    Group { Toggle(prefs, Prefs.VIBRATE, "振动", null, true) }
    Reveal(watch(prefs, Prefs.VIBRATE) { prefs.vibrate }, *HapticEvent.entries.map { it.title }.toTypedArray()) {
        // one line for each, with what it is set to; the choices open under the one tapped
        var open by remember { mutableStateOf(HapticEvent.entries.firstOrNull { it.title == found }) }
        Group("什么时候振、怎么振") {
            for (e in HapticEvent.entries) HapticRow(prefs, haptics, e, open == e) { open = if (open == e) null else e }
        }
    }
    Group {
        Toggle(prefs, Prefs.SOUND, "按键音", null, false)
        Reveal(watch(prefs, Prefs.SOUND) { prefs.sound }, "音量") { FloatSlider(prefs, Prefs.SOUND_VOLUME, "音量", 0.3f, 0.05f..1f, "") }
    }
}

/** What each kind of buzz is, said when it is the one chosen. */
private val HAPTIC_NOTES = mapOf(
    "off" to "这时候不振。", "system" to "手机自己的键盘触感，跟随系统设置。",
    "prim_click" to "手机为自己的马达调好的一下，干脆。", "prim_tick" to "手机为自己的马达调好的一下，更轻。",
    "tick" to "系统内置的轻触。", "click" to "系统内置的点击。", "heavy" to "系统内置的重击。", "double" to "系统内置的两下。",
    "custom" to "自己定强度和时长。",
)

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun HapticRow(prefs: Prefs, haptics: Haptics, e: HapticEvent, open: Boolean, onOpen: () -> Unit) {
    var type by remember { mutableStateOf(haptics.type(e)) }
    var amp by remember { mutableIntStateOf(haptics.amp(e)) }
    var ms by remember { mutableIntStateOf(haptics.ms(e)) }
    fun play() { haptics.invalidate(); haptics.play(e) }
    val scaled = type == "prim_click" || type == "prim_tick"
    LinkRow(e.title, HapticEvent.TYPES.first { it.first == type }.second + if (scaled) " ${amp * 100 / 255}%" else "",
        icon = if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, onClick = onOpen)
    Reveal(open) {
        androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HapticEvent.TYPES.forEach { (id, name) ->
                FilterChip(selected = type == id, onClick = { type = id; prefs.put("hap_${e.id}_type", id); play() }, label = { Text(name) })
            }
        }
        Note(HAPTIC_NOTES.getValue(type))
        if (scaled) ThumbSlider(value = amp.toFloat(), onValueChange = { amp = it.roundToInt() }, onValueChangeFinished = { prefs.put("hap_${e.id}_amp", amp); play() }, valueRange = 13f..255f)
        if (type == "custom") {
            Row { Text("强度", Modifier.weight(1f)); Text("$amp", color = MaterialTheme.colorScheme.primary) }
            ThumbSlider(value = amp.toFloat(), onValueChange = { amp = it.roundToInt() }, onValueChangeFinished = { prefs.put("hap_${e.id}_amp", amp); play() }, valueRange = 1f..255f)
            Row { Text("时长", Modifier.weight(1f)); Text("${ms}ms", color = MaterialTheme.colorScheme.primary) }
            ThumbSlider(value = ms.toFloat(), onValueChange = { ms = it.roundToInt() }, onValueChangeFinished = { prefs.put("hap_${e.id}_ms", ms); play() }, valueRange = 3f..60f)
        }
    }
}

@Composable
internal fun GesturesPage(prefs: Prefs) {
    Group("滑动和长按") {
        FloatSlider(prefs, Prefs.FLICK_DP, "滑动判定距离", 22f, 12f..40f, "dp", "手指移动超过这么远才算滑动")
        IntSlider(prefs, Prefs.LONG_PRESS_MS, "长按时间", 300, 150..700, "ms")
        Toggle(prefs, Prefs.LP_HINTS, "长按包含滑动字符", "角标上的符号排在最前面", true)
        Toggle(prefs, Prefs.LP_CASE, "长按包含大写和小写", null, true)
        Toggle(prefs, Prefs.LP_DIGITS, "第一排长按包含数字", null, true)
        Toggle(prefs, Prefs.TOP_ROW_SCRIPTS, "第一排左右滑输入上下角标数字", "左滑 ¹²³，右滑 ₁₂₃", false)
    }
    Group("防误触") {
        Toggle(prefs, Prefs.TOUCH_ADAPT, "智能判断落点", "点在两个键之间时，看前面打了什么、你平时点在哪里，选更可能的那个键。点在键中间不受影响，学到的只存在本机", true)
        Reveal(watch(prefs, Prefs.TOUCH_ADAPT) { it.getBoolean(Prefs.TOUCH_ADAPT, true) }) {
            var reset by remember { mutableStateOf(false) }
            RowButton(if (reset) "已清除，下次打开键盘时生效" else "清除学到的落点", enabled = !reset) {
                prefs.state.edit().remove(com.kk.shurufa.keyboard.TouchModel.KEY).apply(); reset = true
            }
        }
        Toggle(prefs, Prefs.DRAG_CANCEL, "拖远了就不上屏", null, true)
        IntSlider(prefs, Prefs.HOLD_CANCEL_MS, "按住太久不上屏", 1000, 0..3000, "ms", "只管没有长按菜单的键、候选和剪贴板。0 为关闭")
    }
    Group("空格键") {
        Choice(prefs, Prefs.SPACE_SWIPE, "空格左右滑", listOf(SpaceSwipe.LANGUAGE.id to "切换语言", SpaceSwipe.CURSOR.id to "移动光标", SpaceSwipe.NONE.id to "无"))
        Choice(prefs, Prefs.SPACE_LONG_PRESS, "空格长按", listOf("cursor" to "拖动光标", "none" to "无"))
        val caret = watch(prefs, Prefs.SPACE_SWIPE) { prefs.spaceSwipe == SpaceSwipe.CURSOR } or watch(prefs, Prefs.SPACE_LONG_PRESS) { prefs.spaceHoldMovesCaret }
        Reveal(caret, "光标移动一格的距离") { FloatSlider(prefs, Prefs.CURSOR_STEP_DP, "光标移动一格的距离", 11f, 5f..24f, "dp", "越小越灵敏") }
    }
    Group("删除键") {
        Toggle(prefs, Prefs.BACKSPACE_SWIPE, "上滑清空、下滑撤销", "正在打拼音时上滑只清掉拼音", true)
        Toggle(prefs, Prefs.BACKSPACE_RESELECT, "删除后按原拼音推荐", "删掉刚上屏的字，再给一次它的候选", true)
        IntSlider(prefs, Prefs.BACKSPACE_REPEAT, "长按连删的间隔", 55, 25..150, "ms", "越小越快")
    }
}

// ---- toolbar -------------------------------------------------------------------------------

@Composable
internal fun ToolbarPage(prefs: Prefs) {
    var order by remember { mutableStateOf(prefs.toolbar) }
    fun save(l: List<Tool>) { order = l; prefs.put(Prefs.TOOLBAR_ITEMS, l.joinToString(",") { it.id }) }
    Group("从左到右") {
        order.forEachIndexed { i, tool ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(tool.title(prefs), Modifier.weight(1f))
                IconButton(enabled = i > 0, onClick = { save(order.toMutableList().apply { add(i - 1, removeAt(i)) }) }) { Icon(Icons.Filled.KeyboardArrowUp, "${tool.title(prefs)}往左移") }
                IconButton(enabled = i < order.size - 1, onClick = { save(order.toMutableList().apply { add(i + 1, removeAt(i)) }) }) { Icon(Icons.Filled.KeyboardArrowDown, "${tool.title(prefs)}往右移") }
                IconButton(enabled = order.size > 1, onClick = { save(order - tool) }) { Icon(Icons.Outlined.Close, "移除${tool.title(prefs)}") }
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
            Text(Tool.QUICK.title(prefs), Modifier.weight(1f)); Text("固定在最右", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    val rest = Tool.placeable.filter { it !in order }
    if (rest.isNotEmpty()) Group(if (order.size < 6) "点一下添加" else "最多放 6 个，先移除一个再添加") {
        rest.forEach { tool -> LinkRow(tool.title(prefs), icon = Icons.Filled.Add, enabled = order.size < 6) { save(order + tool) } }
    }
}
