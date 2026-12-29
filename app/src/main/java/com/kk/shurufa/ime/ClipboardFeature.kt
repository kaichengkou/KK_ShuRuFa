package com.kk.shurufa.ime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.kk.shurufa.keyboard.ClipStrip
import com.kk.shurufa.keyboard.Feel
import com.kk.shurufa.keyboard.GridPanel
import com.kk.shurufa.keyboard.Output
import com.kk.shurufa.keyboard.SheetHandle
import com.kk.shurufa.keyboard.TabStrip
import com.kk.shurufa.keyboard.Ui
import com.kk.shurufa.keyboard.clipPrefix
import java.io.File

/**
 * 剪贴板: what was copied is remembered (sensitive copies are not), briefly offered as a paste chip
 * on the bar, and listed in the panel — 最近 as a sideways strip, 收藏 below. Once there is
 * something to sort, a row of filters (验证码 · 链接 · 号码 …) narrows both to one kind and shows
 * only the part that matters: the code out of the message, the link out of the text. A tap
 * pastes; everything else is in the long-press menu. The grab bar (or the toolbar above it) drags
 * the panel taller.
 */
class ClipboardFeature(private val host: Host) {
    private val ctx get() = host.context
    private val prefs get() = host.prefs
    val clips = ClipHistory(File(ctx.filesDir, "clipboard.txt"), ctx.noBackupFilesDir) { prefs.clipKeep }

    private data class Preview(val text: String, val kind: String, val image: Boolean, val expiresAt: Long, val copy: Int,
                               val styled: ClipFormatting.Style? = null)
    data class Chip(val text: String, val kind: String, val copy: Int)
    private var pending: Preview? = null
    // Keep only the current clip's styling in memory. An older history entry is plain text.
    private var currentStyle: ClipFormatting.Style? = null
    private var copy = 0
    @Volatile private var privacyEpoch = 0
    private var appearances = 0
    private var visible = false
    private val handler = Handler(Looper.getMainLooper())
    private var waitingForReturn = false
    private var visibleUntil = 0L
    private val endVisit = Runnable {
        if (visible) {
            hidePreview()
            waitingForReturn = true
            host.syncBar()
        }
    }
    private val expire = Runnable { dismissChip(); host.syncBar() }

    private val manager get() = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val listener = ClipboardManager.OnPrimaryClipChangedListener { onCopied() }

    fun register() = manager.addPrimaryClipChangedListener(listener)
    fun unregister() {
        manager.removePrimaryClipChangedListener(listener)
        privacyChanged()
    }

    /** A private interval, even if it ends before an image import completes,
     * invalidates that import. Private copies are never read from the manager. */
    fun privacyChanged() {
        privacyEpoch++
        currentStyle = null
        dismissChip()
        expireRemoval()
        thumbs.evictAll()
        failed.clear()
        if (built) strip.releaseImages()
    }

    fun trimHistory() {
        if (clips.enforceLimit()) {
            pruneImages()
            if (built && host.panel == Panel.CLIPBOARD) refresh(keep = true)
        }
    }

    private fun onCopied() {
        val currentCopy = ++copy
        currentStyle = null
        // A cleared or sensitive clipboard must not leave the previous paste
        // action on screen. In private mode do not even read the clipboard.
        if (pending != null) { dismissChip(); host.syncBar() }
        if (host.privateInput) return
        val clip = try {
            if (manager.primaryClipDescription?.extras?.getBoolean(SENSITIVE) == true) return
            manager.primaryClip ?: return
        } catch (_: SecurityException) { return }
        val copiedAt = SystemClock.elapsedRealtime()
        // a password manager marks what it copies as sensitive on any Android version, not only 13+
        // where the mark got its constant (fcitx5 reads it the same way)
        if (clip.description.extras?.getBoolean(SENSITIVE) == true) return
        if (clip.itemCount == 0) return
        val item = clip.getItemAt(0) ?: return
        val uri = item.uri
        if (uri != null && clip.description.hasMimeType("image/*")) {
            // our own picture put back on the clipboard for the app's paste: already in the list
            if (uri.authority == images.authority) return
            val mime = (0 until clip.description.mimeTypeCount).map { clip.description.getMimeType(it) }.firstOrNull { it.startsWith("image/") } ?: "image/png"
            val epoch = privacyEpoch
            Background.load({ if (epoch != privacyEpoch || prefs.incognito) null else images.save(uri, mime, pending = true) }) { entry ->
                if (entry != null) {
                    val store = epoch == privacyEpoch && !host.privateInput
                    if (store) added(entry, copiedAt, currentCopy)
                    images.finished(entry)
                    if (!store || clips.entries().none { it.text == entry }) pruneImages()
                }
            }
            return
        }
        val text = (item.text ?: uri?.toString())?.toString() ?: return
        // A text-only copy can never designate a file in our image cache.
        if (text.isBlank() || ClipImages.isImage(text)) return
        added(text, copiedAt, currentCopy, item)
    }

    private fun added(text: String, copiedAt: Long, currentCopy: Int, item: ClipData.Item? = null) {
        // 临时模式: what is copied is not kept
        if (host.privateInput) return
        val match = ClipHistory.classify(text)
        if (currentCopy == copy && item != null && match?.kind != ClipKind.CODE && text.length <= 16_384)
            currentStyle = ClipFormatting.style(item)
        if (match?.kind != ClipKind.CODE || !prefs.clipPrivateCodes) {
            if (clips.add(text)) pruneImages()
            if (built && host.panel == Panel.CLIPBOARD) refresh()
        }
        val left = copiedAt + COPY_TTL_MS - SystemClock.elapsedRealtime()
        if (prefs.clipSuggest && copy == currentCopy && left > 0) {
            val paste = if (match?.kind == ClipKind.CODE) match.value else text
            pending = Preview(paste, match?.kind?.title.orEmpty(), match?.kind == ClipKind.IMAGE, copiedAt + COPY_TTL_MS, currentCopy,
                if (paste == text) currentStyle else null)
            appearances = 0
            visible = false
            handler.removeCallbacks(expire)
            handler.postDelayed(expire, left)
        }
        host.syncBar()
    }

    /** Copied pictures, kept as files beside the history, with small thumbnails for the panel. */
    private val images = ClipImages(ctx)

    private fun pruneImages() {
        val keep = clips.entries().mapTo(hashSetOf()) { it.text }
        removal?.removed?.mapTo(keep) { it.text }
        for (key in thumbs.snapshot().keys) if (key !in keep) thumbs.remove(key)
        failed.retainAll(keep)
        images.prune(keep.toList())
    }

    /** A repaint does not spend an appearance; leaving and coming back to the chip does. */
    fun hasPreview(): Boolean = !host.privateInput && prefs.clipSuggest && pending?.let {
        val now = SystemClock.elapsedRealtime()
        !waitingForReturn && now < it.expiresAt && (if (visible) now < visibleUntil else appearances < MAX_APPEARANCES)
    } == true

    fun hidePreview() {
        handler.removeCallbacks(endVisit)
        visible = false
        waitingForReturn = false
    }

    fun dismissChip() {
        pending = null
        hidePreview()
        handler.removeCallbacks(expire)
    }

    /**
     * What the paste chip shows (its text and kind) and pastes: for a message with a code in it,
     * only the code — the chip of an SMS that just came in offers 482913, not the whole message.
     */
    fun chip(): Chip? {
        if (!hasPreview()) return null
        val preview = pending ?: return null
        if (!visible) {
            appearances++
            visible = true
            visibleUntil = minOf(preview.expiresAt, SystemClock.elapsedRealtime() + PREVIEW_MS)
            handler.postDelayed(endVisit, PREVIEW_MS)
        }
        return Chip(if (preview.image) "" else preview.text.clipPrefix(96), preview.kind, preview.copy)
    }

    fun pasteChip() {
        val preview = pending ?: return
        if (visible && hasPreview()) {
            if (!prefs.clipPlain && preview.styled != null) pasteValue(preview.styled.value()) else paste(preview.text)
        }
    }

    // ---- the panel ----
    private var built = false
    lateinit var panel: LinearLayout
        private set
    lateinit var handle: SheetHandle
        private set
    private lateinit var filters: TabStrip
    private lateinit var strip: ClipStrip
    private lateinit var favs: GridPanel
    private var recent: List<ClipHistory.Entry> = emptyList()
    private var favItems: List<ClipHistory.Entry> = emptyList()
    /** The kind shown; null shows them all. */
    private var filter: ClipKind? = null

    fun onClosed() {
        filter = null
        if (!built) return
        handle.stopDrag()
        strip.close()
        favs.cancelGesture()
    }
    // Only the most recent deletion can be undone. No trash file is created.
    private var removal: ClipHistory.Removal? = null
    private val expireUndo = Runnable { expireRemoval() }

    private fun expireRemoval() {
        if (removal == null) return
        handler.removeCallbacks(expireUndo)
        removal = null
        if (built) strip.setUndoCount(0)
        pruneImages()
    }

    internal fun removeEntries(entries: List<ClipHistory.Entry>) {
        val removed = clips.removeEntries(entries) ?: return
        if (removed.removed.any { currentStyle?.matches(it.text) == true }) currentStyle = null
        handler.removeCallbacks(expireUndo)
        removal = removed
        // A chip for deleted content must not reappear after leaving the panel.
        dismissChip()
        strip.setUndoCount(removed.removed.size)
        handler.postDelayed(expireUndo, UNDO_MS)
        pruneImages()
        host.haptics.play(HapticEvent.GESTURE)
        refresh(keep = true)
    }

    internal fun undoRemoval() {
        val last = removal ?: return
        clips.restore(last)
        expireRemoval()
        host.haptics.play(HapticEvent.GESTURE)
        refresh()
    }

    /** What a tap pastes: under a filter, only the part of the clip that matters. */
    private fun pasteEntry(e: ClipHistory.Entry) {
        val style = currentStyle
        if (filter == null && !host.privateInput && !prefs.clipPlain && style != null && style.matches(e.text))
            return pasteValue(style.value())
        paste(if (filter == null) e.text else ClipHistory.classify(e.text)?.value ?: e.text)
    }

    /** Builds the panel for a new input view; [newHandle] makes a grab bar wired to the host. */
    fun build(newHandle: () -> SheetHandle): View {
        val dp = ctx.resources.displayMetrics.density
        panel = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val fb: (Feel) -> Unit = { k ->
            host.haptics.play(
                when (k) {
                    Feel.POPUP -> HapticEvent.POPUP
                    Feel.TICK -> HapticEvent.OPTION
                    else -> HapticEvent.LETTER
                },
            )
        }
        strip = ClipStrip(ctx, prefs).apply {
            theme = host.kbTheme; overlay = host.overlay
            emptyText = "复制过的文字会出现在这里"
            onFeedback = fb
            onTap = { i -> recent.getOrNull(i)?.let { pasteEntry(it) } }
            longOptions = { i -> recent.getOrNull(i)?.let { e ->
                listOf(Output("取消", "§cancel"), Output(if (e.pinned) "取消收藏" else "收藏", "§pin"), Output("删除", "§del"))
            }.orEmpty() }
            onLongOption = { i, o -> recent.getOrNull(i)?.let { option(it, o.text) } }
            onClear = { removeEntries(recent) }
            onUndo = { undoRemoval() }
            setUndoCount(removal?.removed?.size ?: 0)
            imageFor = { thumb(it) }
        }
        favs = GridPanel(ctx, prefs).apply {
            theme = host.kbTheme; overlay = host.overlay
            cellStyle = GridPanel.CellStyle.CARD; rowHeightDp = 66f; showProgress = true
            emptyText = "长按「最近」里的一条，把它收藏到这里"
            onFeedback = fb
            onItem = { i -> favItems.getOrNull(i)?.let { pasteEntry(it) } }
            longOptions = { i -> if (i in favItems.indices) listOf(Output("取消", "§cancel"), Output("取消收藏", "§pin"), Output("移到最前", "§top"), Output("删除", "§del")) else emptyList() }
            onLongOption = { i, o -> favItems.getOrNull(i)?.let { option(it, o.text) } }
        }
        filters = TabStrip(ctx, prefs).apply {
            theme = host.kbTheme; compact = true
            onFeedback = { host.haptics.play(HapticEvent.OPTION) }
            onTab = { k -> filter = ClipKind.entries.firstOrNull { it.name == k }; refresh() }
        }
        applyLook()
        handle = newHandle()
        // the strip and the gaps between favorites resize the panel too, not only the grab bar
        val drag: (Int, Float, Float) -> Unit = { phase, y, v -> when (phase) { 0 -> handle.begin(y); 1 -> handle.drag(y); else -> handle.end(v) } }
        strip.onVerticalDrag = drag
        favs.onGapDrag = drag
        filters.onVerticalDrag = drag
        panel.addView(handle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(filters, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(strip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (118 * dp).toInt()))
        panel.addView(favs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        built = true
        return panel
    }

    /** 收藏的列数, 滑动阻尼 and the text size that goes with the columns. */
    fun applyLook() {
        favs.friction = prefs.clipFriction
        favs.columns = prefs.clipColumns
        // narrower cards use slightly smaller text so a line still holds a few words
        favs.textSp = when (prefs.clipColumns) { 2 -> Ui.LABEL; 3 -> Ui.SMALL; else -> Ui.CAPTION }
    }

    fun refresh(keep: Boolean = false) {
        if (!built) return
        val all = clips.entries()
        val kinds = all.associate { it.text to ClipHistory.classify(it.text) }
        // a filter for each kind there is; none at all while there is nothing to sort
        val present = ClipKind.entries.filter { k -> kinds.values.any { it?.kind == k } }
        val only = filter?.takeIf { it in present }
        filter = only
        filters.visibility = if (present.isEmpty()) View.GONE else View.VISIBLE
        filters.setTabs(listOf("" to "全部") + present.map { it.name to it.title }, only?.name.orEmpty())
        fun shown(e: ClipHistory.Entry) = only == null || kinds[e.text]?.kind == only
        // under a filter a card shows what a tap pastes: the code, the link, the number
        fun text(e: ClipHistory.Entry) = if (only == null) e.text else kinds[e.text]?.value ?: e.text
        // 最近 is what came in and is not kept: the kept ones are under 收藏
        recent = all.filter { !it.pinned && shown(it) }
        favItems = all.filter { it.pinned && shown(it) }
        strip.clearLabel = if (only == null) "清空最近" else "清空此类"
        strip.emptyText = if (only == null) "复制过的文字会出现在这里" else "最近没有复制过${only.title}"
        strip.setCards(recent.map { e ->
            if (ClipImages.isImage(e.text)) ClipStrip.Card("", ClipKind.IMAGE.title, e.pinned, isImage = true, key = e.text)
            else ClipStrip.Card(short(text(e)), kinds[e.text]?.kind?.title.orEmpty(), e.pinned, key = e.text)
        }, keep)
        favs.header = if (favItems.isEmpty()) "收藏" else "收藏 ${favItems.size}"
        favs.tags = favItems.map { kinds[it.text]?.kind?.title.orEmpty() }
        favs.setItems(favItems.map { short(text(it)) }, resetScroll = !keep, keys = favItems.map { it.text })
    }

    private fun short(t: String): String {
        if (ClipImages.isImage(t)) return "图片"
        return t.clipPrefix(prefs.clipMaxChars).replace(SPACES, " ").trim()
    }

    /** Keep rich content, protected clips and private fields in the app's own paste path. */
    fun pasteSystem() {
        val text = if (host.privateInput) null else runCatching {
            if (manager.primaryClipDescription?.extras?.getBoolean(SENSITIVE) == true) return@runCatching null
            val clip = manager.primaryClip ?: return@runCatching null
            if (clip.itemCount != 1 || clip.description.extras?.getBoolean(SENSITIVE) == true) return@runCatching null
            val item = clip.getItemAt(0)
            if (item.uri != null || item.intent != null) return@runCatching null
            val value = item.text?.takeIf { it.isNotEmpty() } ?: return@runCatching null
            if (prefs.clipPlain) value.toString() else ClipFormatting.style(item)?.value() ?: value.toString()
        }.getOrNull()
        if (text != null) return pasteValue(text)
        host.finishComposing()
        dismissChip()
        host.editor.contextMenu(if (prefs.clipPlain) android.R.id.pasteAsPlainText else android.R.id.paste)
    }

    /** Where the panel was: what it showed and how far it was scrolled. */
    private class Place(val filter: ClipKind?, val recent: Float, val favs: Float)

    /**
     * Pasted from the panel, the keys come back: the next thing is to go on typing. Taken back with
     * 撤销, it was the wrong clip: the panel opens again just as it was, to pick another.
     */
    private fun pasteValue(value: CharSequence) {
        host.finishComposing()
        dismissChip()
        if (!host.editor.pasteLiteral(value)) return host.notice("未能粘贴")
        host.editor.selectMode = false
        val from = leavePanel()
        if (!host.editor.secret) host.offerToolUndo("已粘贴", from?.let { place -> { reopen(place) } })
    }

    private fun leavePanel(): Place? {
        if (host.panel != Panel.CLIPBOARD) return null
        val place = Place(filter, strip.position, favs.position)
        host.showKeys()
        return place
    }

    private fun reopen(at: Place) {
        filter = at.filter
        host.show(Panel.CLIPBOARD)
        strip.position = at.recent; favs.position = at.favs
    }

    fun paste(text: String) {
        val img = ClipImages.parse(text) ?: return pasteValue(text)
        host.finishComposing()
        dismissChip()
        val (file, mime) = img
        val uri = images.uri(file) ?: return host.notice("图片已经不在了")
        if (host.editor.commitImage(uri, mime)) { leavePanel(); return }
        // the field takes no pictures: put it on the clipboard for the app's own paste
        val copied = runCatching { manager.setPrimaryClip(ClipData.newUri(ctx.contentResolver, "图片", uri)) }.isSuccess
        host.notice(if (copied) "已复制图片，请长按输入框粘贴" else "这里无法插入图片")
    }

    /** Thumbnails decoded so far, by clip; a missing one is decoded in the background. */
    private val thumbs = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val decoding = HashSet<String>()
    private val failed = HashSet<String>()

    private fun thumb(text: String): Bitmap? {
        thumbs.get(text)?.let { return it }
        val (file, _) = ClipImages.parse(text) ?: return null
        if (text in failed || !decoding.add(text)) return null
        val epoch = privacyEpoch
        val size = (96 * ctx.resources.displayMetrics.density).toInt().coerceAtMost(320)
        Background.load({ if (epoch == privacyEpoch) images.thumbnail(file, size) else null }) { b ->
            decoding.remove(text)
            if (epoch != privacyEpoch || clips.entries().none { it.text == text }) return@load
            if (b == null) failed += text else thumbs.put(text, b)
            if (built && host.panel == Panel.CLIPBOARD) strip.invalidate()
        }
        return null
    }

    private fun option(e: ClipHistory.Entry, op: String) {
        when (op) {
            "§pin" -> { expireRemoval(); clips.togglePin(e.text); pruneImages() }
            "§del" -> return removeEntries(listOf(e))
            "§top" -> { expireRemoval(); clips.moveToFront(e.text) }
            else -> return
        }
        host.haptics.play(HapticEvent.GESTURE)
        refresh()
    }

    private companion object {
        val SPACES = Regex("\\s+")
        const val COPY_TTL_MS = 300_000L
        const val PREVIEW_MS = 5_000L
        const val UNDO_MS = 6_000L
        const val SENSITIVE = "android.content.extra.IS_SENSITIVE"
        const val MAX_APPEARANCES = 2
    }
}

/** What a clip is, in the order the clipboard's filter tabs show them; [title] is the tab's name and a card's tag. */
enum class ClipKind(val title: String) {
    IMAGE("图片"), CODE("验证码"), LINK("链接"), NUMBER("号码"), MAIL("邮箱"), FORMULA("公式"),
}

/**
 * Recent clipboard texts, newest first; pinned entries stay when the rest is cleared. Changes are
 * written to disk off the main thread, the newest state winning.
 */
class ClipHistory(private val file: File, private val tempDir: File = file.absoluteFile.parentFile!!, private val keep: () -> Int) {
    data class Entry(val text: String, val pinned: Boolean)
    internal data class Removal(val original: List<Entry>, val removed: List<Entry>)

    private val list = mutableListOf<Entry>()
    @Volatile private var revision = 0L

    init {
        if (file.isFile) runCatching { file.readText() }.getOrNull()?.split('\u0002')?.filter { it.length > 1 }?.forEach {
            list += Entry(it.substring(1), it[0] == '1')
        }
        enforceLimit()
    }

    private fun save() {
        val version = ++revision
        val snapshot = list.toList()
        // The temporary snapshot must also be outside Android's automatic backup.
        // Coalesce bursts: skip obsolete snapshots still waiting on the worker.
        Background.run {
            if (version != revision) return@run
            val tmp = File(tempDir, file.name + ".tmp")
            try {
                tmp.bufferedWriter().use { out ->
                    snapshot.forEachIndexed { index, entry ->
                        if (index > 0) out.append('\u0002')
                        out.append(if (entry.pinned) '1' else '0').append(entry.text)
                    }
                }
                if (version == revision) tmp.replaceSnapshot(file)
            } finally { tmp.delete() }
        }
    }

    /** True when eviction may have orphaned a picture. */
    fun add(text0: String): Boolean {
        if (text0.isBlank()) return false
        // a whole article copied is kept to its first part: the history is written out on every copy
        val text = text0.take(if (text0.length > MAX_CHARS && text0[MAX_CHARS - 1].isHighSurrogate()) MAX_CHARS - 1 else MAX_CHARS)
            .replace('\u0002', ' ')
        // Re-copying a favorite must not disturb its manually chosen position.
        if (list.firstOrNull()?.text == text || list.any { it.pinned && it.text == text }) return enforceLimit()
        list.removeAll { it.text == text }
        list.add(0, Entry(text, false))
        val trimmed = trim()
        save()
        return trimmed
    }

    private fun trim(): Boolean {
        val limit = keep().coerceAtLeast(0)
        var recent = 0
        return list.removeAll { !it.pinned && ++recent > limit }
    }

    fun enforceLimit(): Boolean = trim().also { if (it) save() }

    fun togglePin(text: String) {
        val i = list.indexOfFirst { it.text == text }
        if (i < 0) return
        val old = list.removeAt(i)
        // Newly saved entries and unpinned ones both go to the head of their section.
        list.add(0, old.copy(pinned = !old.pinned))
        trim()
        save()
    }

    /** Restrict destructive actions to the entries visible at confirmation.
     * The same text copied again is a different entry, identified by identity. */
    internal fun removeEntries(entries: List<Entry>): Removal? {
        val targets = entries.associateBy { it.text }
        val removed = list.filter { targets[it.text] === it }
        if (removed.isEmpty()) return null
        val original = list.toList()
        list.removeAll { targets[it.text] === it }
        save()
        return Removal(original, removed)
    }

    internal fun restore(removal: Removal) {
        val original = removal.original.associateBy { it.text }
        val deleted = removal.removed.mapTo(hashSetOf()) { it.text }
        val current = list.associateBy { it.text }
        // New copies stay at the front. Restoring a deleted favorite can
        // re-pin its new copy, but never introduces a second identical card.
        val fresh = list.filter { it !== original[it.text] && !(it.text in deleted && original[it.text]?.pinned == true) }
        val newKeys = fresh.mapTo(hashSetOf()) { it.text }
        list.clear()
        list.addAll(fresh)
        for (old in removal.original) {
            if (old.text !in newKeys && (old.text in deleted || old === current[old.text])) list.add(old)
        }
        trim()
        save()
    }

    fun remove(text: String) { if (list.removeAll { it.text == text }) save() }
    fun moveToFront(text: String) {
        val i = list.indexOfFirst { it.text == text }
        if (i > 0) { list.add(0, list.removeAt(i)); save() }
    }
    fun clearUnpinned() { if (list.removeAll { !it.pinned }) save() }
    /** Everything, newest first; favorites stay where they were copied. */
    fun entries(): List<Entry> = list.toList()
    fun favorites(): List<Entry> = list.filter { it.pinned }

    /** What a clip is, and the part of it that matters: the code in an SMS, the link in a share. */
    data class Match(val kind: ClipKind, val value: String)

    companion object {
        /** The longest text kept of one copy. */
        const val MAX_CHARS = 20_000

        private val LINK = Regex("(https?://|www\\.)[^\\s，。、；！？）)】」”\"'<>]+")
        private val MAIL = Regex("(?<![\\w.+-])[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+")
        private val DIGITS = Regex("""(?<!\d)(?<!\d\.)(?:\d{3}[ \u00a0\u202f-]\d{3}|\d{4}[ \u00a0\u202f-]\d{4}|\d{4,8})(?!\d|\.\d)""")
        private val CODE_WORDS = Regex(
            """验证码|校验码|动态码|确认码|驗證碼|激活码|短信码|动态口令|(?<!\p{L})(?:code|otp|pin|код|пароль)(?!\p{L})""", RegexOption.IGNORE_CASE)
        private val MOBILE = Regex("(?<!\\d)(\\+?86[-\\s]?)?1[3-9]\\d[-\\s]?\\d{4}[-\\s]?\\d{4}(?!\\d)")
        private val PHONE = Regex("^\\+?[\\d\\s()-]{7,18}$")
        private val LATEX = Regex("\\\\(frac|sqrt|sum|int|prod|lim|alpha|beta|gamma|theta|pi|cdot|times|leq|geq|neq|infty|left|right|mathbb|vec)\\b|[\\^_]\\{")
        private val MATH_SIGNS = Regex("[∫∑∏√π∞≤≥≠≈±×÷∂∇∈]")
        private val EQUATION = Regex("^[\\w\\s.+\\-*/^()=<>]{3,80}$")

        /** What [t] looks like, with the part of it worth pasting on its own; null for plain text. */
        fun classify(t: String): Match? {
            if (ClipImages.isImage(t)) return Match(ClipKind.IMAGE, t)
            // a long text is judged by its start: the panel classifies every clip each time it shows
            val s = t.take(2000).trim()
            if (s.isEmpty()) return null
            // a code: the whole clip, or a 4–8 digit run in a message that says it is one
            if (s.length <= 9 && DIGITS.matches(s)) return Match(ClipKind.CODE, s.filter(Char::isDigit))
            CODE_WORDS.find(s)?.let { marker ->
                val code = DIGITS.findAll(s).minByOrNull {
                    when {
                        it.range.first > marker.range.last -> it.range.first - marker.range.last
                        else -> marker.range.first - it.range.last + 2
                    }
                }
                if (code != null && kotlin.math.abs(code.range.first - marker.range.first) <= 56)
                    return Match(ClipKind.CODE, code.value.filter(Char::isDigit))
            }
            LINK.find(s)?.let { return Match(ClipKind.LINK, it.value.trimEnd('.', ',')) }
            if ('@' in s) MAIL.find(s)?.let { return Match(ClipKind.MAIL, it.value) }
            MOBILE.find(s)?.let { return Match(ClipKind.NUMBER, it.value.filter { c -> c.isDigit() || c == '+' }) }
            if (PHONE.matches(s) && s.count { it.isDigit() } >= 7) return Match(ClipKind.NUMBER, s)
            if (s.length <= 400 && (LATEX.containsMatchIn(s) || MATH_SIGNS.containsMatchIn(s) ||
                    (EQUATION.matches(s) && '=' in s && s.any { it in "+-*/^" } && s.any { it.isDigit() }))) return Match(ClipKind.FORMULA, s)
            return null
        }
    }
}

/**
 * Pictures copied to the clipboard, as files in the app's storage. A picture stands in the
 * history as a marker line naming its file and type; files no entry names any more are deleted.
 * The keyboard hands them to apps through its own FileProvider.
 */
class ClipImages(private val ctx: Context) {
    private val dir = File(ctx.filesDir, "clips")
    val authority = ctx.packageName + ".clips"
    // Imports and pruning run on Background's serial queue. Keep a file alive
    // until the main thread has had a chance to attach it to the history.
    private val importing = mutableMapOf<String, Int>()
    fun finished(entry: String) {
        val name = parse(entry)?.first ?: return
        Background.run {
            val n = importing[name] ?: return@run
            if (n == 1) importing.remove(name) else importing[name] = n - 1
        }
    }

    /** Copies the picture at [uri] in; the history line for it, or null if it could not be read. */
    fun save(uri: android.net.Uri, mime: String, pending: Boolean = false): String? = runCatching {
        dir.mkdirs()
        val ext = mime.substringAfter('/').substringBefore('+').takeIf { EXT.matches(it) } ?: "png"
        val tmp = File.createTempFile("clip-", ".part", dir)
        try {
            val hash = java.security.MessageDigest.getInstance("SHA-1")
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { out ->
                    val buffer = ByteArray(32 * 1024)
                    var total = 0
                    while (true) {
                        val n = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES - total + 1))
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES || n == 0) return null
                        hash.update(buffer, 0, n)
                        out.write(buffer, 0, n)
                    }
                    if (total == 0) return null
                }
            } ?: return null
            val name = hash.digest().joinToString("") { "%02x".format(it) }.take(20) + "." + ext
            val f = File(dir, name)
            if (!f.exists()) tmp.replaceSnapshot(f)
            if (pending) importing[name] = (importing[name] ?: 0) + 1
            MARK + name + "|" + mime
        } finally { tmp.delete() }
    }.getOrNull()

    fun uri(name: String): android.net.Uri? {
        val f = File(dir, name)
        if (!f.isFile) return null
        return runCatching { androidx.core.content.FileProvider.getUriForFile(ctx, authority, f) }.getOrNull()
    }

    /** A thumbnail about [size] pixels on its short side. */
    fun thumbnail(name: String, size: Int): Bitmap? = runCatching {
        val f = File(dir, name)
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var sample = 1
        if (o.outWidth <= 0 || o.outHeight <= 0 || size <= 0) return null
        while (minOf(o.outWidth, o.outHeight) / (sample * 2) >= size ||
            maxOf(o.outWidth, o.outHeight) / sample > MAX_SIDE) sample *= 2
        BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    /** Deletes the files of pictures no longer in [entries]. */
    fun prune(entries: List<String>) {
        val keep = entries.mapNotNull { parse(it)?.first }.toSet()
        Background.run { dir.listFiles()?.forEach { if (it.name !in keep && it.name !in importing) it.delete() } }
    }

    companion object {
        private const val MARK = "\u0001img:"
        private const val MAX_BYTES = 20 * 1024 * 1024
        private const val MAX_SIDE = 384
        private val EXT = Regex("[a-zA-Z0-9_-]{1,16}")

        fun isImage(t: String) = t.startsWith(MARK)

        /** The file name and type a history line names, if it is a picture. */
        fun parse(t: String): Pair<String, String>? {
            if (!t.startsWith(MARK)) return null
            val rest = t.removePrefix(MARK)
            return rest.substringBefore('|') to rest.substringAfter('|', "image/png")
        }
    }
}
