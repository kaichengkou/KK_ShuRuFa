package com.kk.shurufa.settings

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.outlined.Animation
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Functions
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Swipe
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Vibration
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Close
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kk.shurufa.BuildConfig
import com.kk.shurufa.R
import com.kk.shurufa.Prefs
import com.kk.shurufa.keyboard.KbTheme
import com.kk.shurufa.keyboard.Key
import com.kk.shurufa.rime.RimeEngine

class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.kk.shurufa.voice.VoiceModels.cleanLegacyCache(noBackupFilesDir)
        enableEdgeToEdge()
        val prefs = Prefs(this)
        RimeEngine.start(this)
        setContent {
            var accentTick by remember { mutableIntStateOf(0) }
            DisposableEffect(Unit) {
                val l = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
                    when (k) {
                        null, Prefs.STYLE, Prefs.ACCENT, Prefs.THEME, Prefs.ACCENT_HUE,
                        Prefs.THEME_WARMTH, Prefs.THEME_SHADE, Prefs.SHOW_ALL_HINTS -> accentTick++
                    }
                }
                prefs.sp.registerOnSharedPreferenceChangeListener(l)
                onDispose { prefs.sp.unregisterOnSharedPreferenceChangeListener(l) }
            }
            val dark = prefs.theme.isDark(systemDark = isSystemInDarkTheme())
            val kb = remember(accentTick, dark) { KbTheme.resolve(this, prefs) }
            val scheme = remember(kb) { settingsColors(kb) }
            MaterialTheme(colorScheme = scheme) {
                Surface(color = MaterialTheme.colorScheme.background) { SettingsApp(prefs, intent.getStringExtra("page") ?: "home", intent.getStringExtra("find"), intent.getStringExtra("search").orEmpty()) }
            }
        }
    }
}

/**
 * The settings in the keyboard's own colors: every Material role is derived from the same theme,
 * so no component falls back to a default hue of its own.
 */
private fun settingsColors(kb: KbTheme): androidx.compose.material3.ColorScheme {
    val accent = Color(kb.accent)
    val card = Color(kb.surface)
    val bg = Color(com.kk.shurufa.keyboard.Colors.blend(kb.background, kb.surface, if (kb.dark) 0.15f else 0.44f))
    val high = Color(kb.surfacePressed)
    val ink = Color(kb.ink)
    val inkSoft = Color(kb.inkSoft)
    // a container is the accent laid thinly over the card
    val tint = Color(com.kk.shurufa.keyboard.Colors.blend(card.toArgb(), kb.accent, if (kb.dark) 0.22f else 0.14f))
    val base = if (kb.dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = accent, onPrimary = Color(kb.onAccent),
        primaryContainer = tint, onPrimaryContainer = accent,
        secondary = accent, onSecondary = Color(kb.onAccent),
        secondaryContainer = tint, onSecondaryContainer = if (kb.dark) ink else accent,
        tertiary = accent, onTertiary = Color(kb.onAccent), tertiaryContainer = tint, onTertiaryContainer = accent,
        background = bg, onBackground = ink, surface = bg, onSurface = ink,
        surfaceVariant = high, onSurfaceVariant = inkSoft,
        surfaceContainerLowest = card, surfaceContainerLow = card, surfaceContainer = card,
        surfaceContainerHigh = high, surfaceContainerHighest = high,
        outline = Color(kb.hint), outlineVariant = Color(com.kk.shurufa.keyboard.Colors.blend(card.toArgb(), kb.ink, 0.12f)),
        inverseSurface = ink, inverseOnSurface = bg,
    )
}



/** The home page in sections, each page with its icon. */
private val SECTIONS = listOf(
    "外观与手感" to listOf("look", "motion", "haptics", "gestures"),
    "输入" to listOf("languages", "chinese", "dict", "packs", "keys"),
    "工具" to listOf("toolbar", "symbols", "clipboard", "voice", "stats"),
    "小鲨鱼与 AI" to listOf("online", "ai"),
    "高级" to listOf("backup", "files", "about"),
)

private val PAGE_ICONS: Map<String, ImageVector> = mapOf(
    "look" to Icons.Outlined.Palette, "motion" to Icons.Outlined.Animation, "haptics" to Icons.Outlined.Vibration,
    "gestures" to Icons.Outlined.Swipe, "languages" to Icons.Outlined.Language, "chinese" to Icons.Outlined.Translate,
    "dict" to Icons.AutoMirrored.Outlined.MenuBook, "packs" to Icons.AutoMirrored.Outlined.LibraryBooks,
    "keys" to Icons.Outlined.Keyboard, "toolbar" to Icons.Outlined.Apps, "symbols" to Icons.Outlined.Functions,
    "clipboard" to Icons.Outlined.ContentPaste, "voice" to Icons.Outlined.Mic, "ai" to Icons.Outlined.Key, "online" to Icons.Outlined.AutoAwesome,
    "files" to Icons.Outlined.Code, "stats" to Icons.Outlined.Insights, "backup" to Icons.Outlined.Backup, "about" to Icons.Outlined.Info,
)

private val PAGES = linkedMapOf(
    "look" to "外观", "motion" to "动效", "haptics" to "振动与声音", "gestures" to "手势", "keys" to "键位编辑",
    "languages" to "语言", "chinese" to "中文", "dict" to "自定义词库", "packs" to "扩展词库", "symbols" to "符号与数学",
    "clipboard" to "剪贴板", "toolbar" to "工具栏", "voice" to "语音输入", "ai" to "AI 服务", "online" to "小鲨鱼",
    "backup" to "备份与恢复", "files" to "布局文件", "stats" to "打字数据", "about" to "关于与更新",
)

/** How a page stands now, in a few words: what the home page shows beside its name. Empty: nothing worth saying. */
private fun standing(ctx: Context, prefs: Prefs, page: String): String = when (page) {
    "look" -> (if (prefs.style == "paper") "纸墨" else "简约") + " · " + (KbTheme.ACCENTS[prefs.accent]?.first ?: "自定义")
    "motion" -> if (prefs.animations) "" else "已关闭"
    "haptics" -> listOfNotNull("振动".takeIf { prefs.vibrate }, "按键音".takeIf { prefs.sound }).joinToString("、").ifEmpty { "都关着" }
    "gestures" -> when (prefs.spaceSwipe) { com.kk.shurufa.SpaceSwipe.LANGUAGE -> "滑空格切换语言"; com.kk.shurufa.SpaceSwipe.CURSOR -> "滑空格移动光标"; else -> "" }
    "keys" -> prefs.sp.all.keys.filter { it.startsWith("key_ovr_") }.sumOf { KeyOverrides.load(prefs, it.removePrefix("key_ovr_")).size }.let { if (it > 0) "改过 $it 个键" else "" }
    "languages" -> prefs.languages.joinToString("、") { mapOf("zh" to "中文", "ru" to "俄语", "en" to "英语")[it] ?: it }
    "chinese" -> listOfNotNull("繁体".takeIf { prefs.zhTraditional }, "输出拼音".takeIf { prefs.pinyinMode }).joinToString("、")
    "dict" -> phraseCount(ctx).let { if (it > 0) "$it 个词" else "" }
    "packs" -> com.kk.shurufa.rime.ImportedDicts.list(ctx).size.let { if (it > 0) "已装 $it 个" else "" }
    "clipboard" -> "留 ${prefs.sp.getInt(Prefs.CLIP_KEEP, 40)} 条"
    "toolbar" -> "${prefs.toolbar.size + 1} 个按钮"
    "voice" -> when (val e = prefs.voiceEngine) {
        com.kk.shurufa.voice.VoiceEngine.AUTO -> ""; com.kk.shurufa.voice.VoiceEngine.DEVICE -> "手机离线识别"
        com.kk.shurufa.voice.VoiceEngine.SYSTEM -> "系统识别"; com.kk.shurufa.voice.VoiceEngine.LOCAL -> "中文离线包"
        else -> if (e.contains('|')) com.kk.shurufa.online.Llm.targetName(prefs, e) else ""
    }
    "online" -> prefs.kayName
    "ai" -> com.kk.shurufa.online.Llm.targets(prefs).size.let { if (it > 0) "$it 个模型" else "还没填 Key" }
    else -> ""
}

@Composable
private fun SettingsApp(prefs: Prefs, start: String, find: String?, search: String) {
    var page by remember { mutableStateOf(start) }
    /** The setting the open page was searched for. */
    var found by remember { mutableStateOf(find) }
    var query by remember { mutableStateOf(search) }
    // the home list keeps where it was while a page is open, so 返回 lands back there
    val homeList = androidx.compose.foundation.lazy.rememberLazyListState()
    val back = { page = if (page == "dict_edit") "dict" else "home"; found = null }
    BackHandler(enabled = page == "home" && query.isNotEmpty()) { query = "" }
    LeaveGuard.leave = back
    BackHandler(enabled = page != "home") { LeaveGuard.ask?.invoke() ?: back() }
    AnimatedContent(
        targetState = page,
        transitionSpec = {
            val forward = targetState != "home"
            (slideInHorizontally { if (forward) it / 4 else -it / 4 } + fadeIn()) togetherWith (slideOutHorizontally { if (forward) -it / 4 else it / 4 } + fadeOut())
        },
        label = "page",
    ) { p ->
        when (p) {
            "home" -> Home(prefs, homeList, query, { query = it }) { id, title -> found = title; page = id }
            else -> SubPage(PAGES[p] ?: "", { LeaveGuard.ask?.invoke() ?: back() }, page = p, prefs = prefs,
                header = if (p == "look" || p == "toolbar") ({ KeyboardPreview(prefs, keys = p == "look") }) else null) {
                androidx.compose.runtime.CompositionLocalProvider(LocalFound provides found) { when (p) {
                    "look" -> LookPage(prefs)
                    "motion" -> MotionPage(prefs)
                    "haptics" -> HapticsPage(prefs)
                    "gestures" -> GesturesPage(prefs)
                    "keys" -> KeyEditorPage(prefs)
                    "languages" -> LanguagesPage(prefs)
                    "chinese" -> ChinesePage(prefs) { page = "dict" }
                    "dict" -> DictPage()
                    "packs" -> PacksPage(prefs)
                    "symbols" -> SymbolsPage(prefs)
                    "clipboard" -> ClipboardPage(prefs)
                    "voice" -> VoicePage(prefs)
                    "toolbar" -> ToolbarPage(prefs)
                    "ai" -> AiServicesPage(prefs)
                    "online" -> OnlinePage(prefs) { page = "ai" }
                    "files" -> FilesPage()
                    "backup" -> BackupPage()
                    "stats" -> StatsPage(prefs)
                    "about" -> AboutPage()
                } }
            }
        }
    }
}

// ---- home ------------------------------------------------------------------------------

/** [open]: a page, and the title of the setting it was searched for. */
@Composable
private fun Home(prefs: Prefs, list: androidx.compose.foundation.lazy.LazyListState, query: String, onQuery: (String) -> Unit, open: (String, String?) -> Unit) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    var step by remember { mutableIntStateOf(stepsLeft(ctx)) }
    LaunchedEffect(tick) { step = stepsLeft(ctx) }
    // the system's chooser is a window over this one: it closes without this page having left
    val focused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) { if (focused) step = stepsLeft(ctx) }
    LazyColumn(Modifier.fillMaxSize().systemBarsPadding().imePadding(), state = list, contentPadding = PaddingValues(16.dp, 20.dp, 16.dp, 32.dp)) {
        item {
            // the app's own key, as on the home screen, beside its name
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 18.dp)) {
                AppIcon(56.dp)
                Spacer(Modifier.width(16.dp))
                Column {
                    Text("KK输入法", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("版本 ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        // not set up yet, that comes first; afterwards the search has a place it never moves from,
        // and what it finds stands right under it
        if (step > 0) item(key = "setup") { Setup(step) }
        item(key = "search") { SearchField(query, onQuery) }
        if (query.isBlank()) {
            item { UpdateBanner { open("about", null) } }
            if (step == 0) item { TryField() }
            item { RimeStatus() }
        }
        if (query.isNotBlank()) item {
            val hits = remember(query) { SettingsSearch.find(query) { PAGES[it] ?: "" } }
            if (hits.isEmpty()) Text("没有找到「${query.trim()}」", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
            else Group { for (f in hits.take(24)) LinkRow(f.title, if (PAGES[f.page] == f.title) "" else PAGES[f.page] ?: "") { open(f.page, f.title) } }
        } else for ((title, ids) in SECTIONS) item {
            Group(title) {
                for (id in ids) {
                    val now = remember(tick, id) { runCatching { standing(ctx, prefs, id) }.getOrDefault("") }
                    Row(Modifier.fillMaxWidth().tapRow().clickable { open(id, null) }.padding(vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(PAGE_ICONS.getValue(id), null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(16.dp))
                        Text(PAGES.getValue(id), Modifier.weight(1f))
                        if (id == "stats") key(tick) { StatsGlance() }
                        else if (now.isNotEmpty()) Text(now, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp).widthIn(max = 180.dp))
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(start = 4.dp).size(20.dp))
                    }
                }
            }
        }
    }
}

/** 搜索设置: over a hundred of them on nineteen pages, found by the name or by what they are about. */
@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit) {
    val c = MaterialTheme.colorScheme
    TextField(query, onQuery, Modifier.fillMaxWidth().padding(bottom = 16.dp), singleLine = true, shape = CircleShape,
        placeholder = { Text("搜索设置") },
        leadingIcon = { Icon(Icons.Outlined.Search, null, tint = c.onSurfaceVariant) },
        trailingIcon = if (query.isEmpty()) null else ({
            androidx.compose.material3.IconButton(onClick = { onQuery("") }) { Icon(Icons.Outlined.Close, "清空", tint = c.onSurfaceVariant) }
        }),
        colors = TextFieldDefaults.colors(focusedContainerColor = c.surfaceContainer, unfocusedContainerColor = c.surfaceContainer,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
}

/** What is left to do before typing with it: 2 to switch it on in the system, 1 to choose it, 0 nothing. */
private fun stepsLeft(ctx: Context): Int {
    val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    if (imm.enabledInputMethodList.none { it.packageName == ctx.packageName }) return 2
    return if (Settings.Secure.getString(ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.startsWith(ctx.packageName) == true) 0 else 1
}

/** The way to start using the keyboard, one step at a time: what is not possible yet is not shown yet. */
@Composable
private fun Setup(step: Int) {
    val ctx = LocalContext.current
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp).clip(RoundedCornerShape(20.dp)).background(c.primaryContainer).padding(20.dp)) {
        Text(if (step == 1) "还差一步" else "还差两步", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(if (step == 1) "把它选为正在用的输入法，就能打字了。" else "先在系统的输入法列表里打开 KK 输入法。",
            style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 14.dp))
        if (step == 1) Button(onClick = { (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker() }) { Text("选择 KK 输入法") }
        else Button(onClick = { ctx.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }) { Text("打开输入法列表") }
    }
}

/** A place to try it, once it can be typed with. */
@Composable
private fun TryField() {
    var test by remember { mutableStateOf("") }
    val card = MaterialTheme.colorScheme.surfaceContainer
    TextField(
        value = test, onValueChange = { test = it }, modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp), shape = RoundedCornerShape(20.dp),
        placeholder = { Text("在这里试打") },
        trailingIcon = if (test.isEmpty()) null else ({ TextButton(onClick = { test = "" }) { Text("清空") } }),
        minLines = 2, maxLines = 4,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = card, unfocusedContainerColor = card,
            unfocusedIndicatorColor = Color.Transparent, focusedIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
private fun RimeStatus() {
    val ctx = LocalContext.current
    var state by remember { mutableStateOf(RimeEngine.state) }
    DisposableEffect(Unit) {
        val l: (RimeEngine.State) -> Unit = { state = it }
        RimeEngine.addListener(l)
        onDispose { RimeEngine.removeListener(l) }
    }
    if (state == RimeEngine.State.READY) return
    Group("中文词库") {
        Text(when (state) {
            RimeEngine.State.DEPLOYING -> "正在部署词库（首次约需一分钟）…"
            RimeEngine.State.PREPARING -> "正在复制词库文件…"
            RimeEngine.State.FAILED -> "中文引擎没有启动成功，点重试再部署一次；还不行的话，重启手机后再试"
            else -> "未启动"
        }, modifier = Modifier.padding(vertical = 6.dp))
        // what went wrong is for a bug report, not for reading: it is copied, not shown
        if (state == RimeEngine.State.FAILED) Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = { RimeEngine.redeploy(ctx) }) { Text("重试") }
            RimeEngine.error?.let { detail ->
                Spacer(Modifier.width(8.dp))
                androidx.compose.material3.TextButton(onClick = { copyDetail(ctx, "中文引擎：$detail") }) { Text("复制详情") }
            }
        }
    }
}

/** Puts what went wrong on the clipboard, with the version, for a bug report. */
private fun copyDetail(ctx: android.content.Context, detail: String) {
    val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
    cm.setPrimaryClip(android.content.ClipData.newPlainText("KK输入法", "KK输入法 ${BuildConfig.VERSION_NAME} · $detail"))
    android.widget.Toast.makeText(ctx, "已复制，可以发给开发者", android.widget.Toast.LENGTH_SHORT).show()
}

/** A newer version is out (checked at most once a day): a card on the home page. */
@Composable
private fun UpdateBanner(open: () -> Unit) {
    val ctx = LocalContext.current
    var r by remember { mutableStateOf(com.kk.shurufa.online.Updates.cached(ctx)) }
    LaunchedEffect(Unit) { com.kk.shurufa.online.Updates.checkDaily(ctx) { r = it ?: r } }
    val rel = r ?: return
    androidx.compose.material3.Card(Modifier.fillMaxWidth().padding(bottom = 12.dp).clickable { open() }, colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Info, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("有新版本 ${rel.version}", fontWeight = FontWeight.Medium)
                Text("点这里看看更新了什么", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
        }
    }
}
