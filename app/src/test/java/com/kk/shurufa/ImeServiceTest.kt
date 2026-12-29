package com.kk.shurufa

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.text.InputType
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import com.kk.shurufa.Tool
import com.kk.shurufa.ime.ClipboardFeature
import com.kk.shurufa.ime.KkImeService
import com.kk.shurufa.ime.Panel
import com.kk.shurufa.ime.Sink
import com.kk.shurufa.keyboard.Fn
import com.kk.shurufa.keyboard.Key
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAudioTrack
import java.io.File
import java.time.Duration

/**
 * The whole input method in one piece: the service is created, its input view built, and every
 * panel and query opened through the same entry points the keys and the toolbar use. Each state
 * is rendered to build/screens/ime_*.png, in the light and the dark theme.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImeServiceTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun idle(ms: Long = 50) {
        // background loading posts back to the main thread
        repeat(4) { Thread.sleep(ms / 4 + 1); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms / 4 + 1)) }
    }

    private fun start(theme: String): Pair<KkImeService, View> {
        Prefs(ctx).apply { put(Prefs.ANIMATIONS, false); put(Prefs.THEME, theme) }
        val ime = Robolectric.buildService(KkImeService::class.java).create().get()
        val view = ime.onCreateInputView()
        ime.onStartInputView(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; packageName = "test.app" }, false)
        idle(200)
        return ime to view
    }

    private fun shot(view: View, name: String, whole: Boolean = false) {
        val w = ctx.resources.displayMetrics.widthPixels
        val screenH = ctx.resources.displayMetrics.heightPixels
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(screenH, View.MeasureSpec.AT_MOST))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        // the window is taller than the keyboard (room for popups); keep what is drawn
        val column = (view as ViewGroup).getChildAt(0)
        val b = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(b))
        val top = if (whole) (column.top - (ctx.resources.displayMetrics.density * 60).toInt()).coerceAtLeast(0) else column.top.coerceAtLeast(0)
        val out = Bitmap.createBitmap(b, 0, top, b.width, (column.bottom - top).coerceAtLeast(1))
        File("build/screens").mkdirs()
        File("build/screens/$name.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // the window-sized pixels are native memory the JVM does not see: free them now, not at some GC
        out.recycle(); b.recycle()
    }

    /** The field says what it takes: phone numbers, card codes and dates get the number pad with their own marks; passwords and addresses get Latin letters. */
    @Test fun fieldTypes() {
        val (ime, view) = start("light")
        fun open(type: Int): Panel {
            ime.onFinishInputView(true)
            ime.onStartInputView(EditorInfo().apply { inputType = type; packageName = "test.app" }, false); idle()
            return ime.panel
        }
        fun ops() = (KkImeService::class.java.getDeclaredField("numbers").apply { isAccessible = true }.get(ime) as com.kk.shurufa.ime.NumbersFeature).ops
        assertEquals(Panel.NUM, open(InputType.TYPE_CLASS_PHONE))
        assertEquals(listOf("+", "-", " ", "*", "#", "(", ")", ",", ";"), ops())
        shot(view, "field_phone")
        assertEquals(Panel.NUM, open(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))
        assertEquals(listOf(" "), ops())
        assertEquals(Panel.NUM, open(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL))
        assertTrue("." in ops())
        assertEquals(Panel.LETTERS, open(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI))
        assertEquals("en", ime.language)
        assertEquals(Panel.LETTERS, open(InputType.TYPE_CLASS_TEXT))
        // login pages that do not say what the field is: its hint, or the app, does
        fun openWith(hint: String?, pkg: String): String {
            ime.onFinishInputView(true)
            ime.onStartInputView(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT; hintText = hint; packageName = pkg }, false); idle()
            return ime.language
        }
        assertEquals("en", openWith("电子邮件地址或电话号码", "com.android.chrome"))
        assertEquals("en", openWith("Email or phone", "com.android.chrome"))
        assertEquals("en", openWith(null, "com.google.android.gms"))
        assertTrue(openWith("搜索", "com.android.chrome") != "en" || Prefs(ctx).languages.first() == "en")
        ime.onDestroy()
    }

    /** 表情, its side keys: 查找 opens the letters over a query, 最近 shows what was sent and wears the tint while it does; 删除 and 回车 stand where the letters have them. */
    @Test fun emojiSideKeys() {
        val (ime, view) = start("light")
        shot(view, "emoji_side_letters")
        ime.onTool(Tool.EMOJI); idle(); shot(view, "emoji_side")
        val feature = KkImeService::class.java.declaredFields.first { it.type == com.kk.shurufa.ime.EmojiFeature::class.java }.apply { isAccessible = true }.get(ime)
        val side = com.kk.shurufa.ime.EmojiFeature::class.java.getDeclaredField("side").apply { isAccessible = true }.get(feature) as com.kk.shurufa.keyboard.KeyboardView
        val letters = KkImeService::class.java.getDeclaredField("keyboard").apply { isAccessible = true }.get(ime) as com.kk.shurufa.keyboard.KeyboardView
        assertEquals(listOf(Fn.FIND, Fn.RECENT, Fn.BACKSPACE, Fn.ENTER), side.placed.map { it.first.fn })
        for (fn in listOf(Fn.BACKSPACE, Fn.ENTER)) {
            val a = side.keyRect { it.fn == fn }!!; val b = letters.keyRect { it.fn == fn }!!
            assertEquals("$fn is as high", b.top, a.top, 1.5f); assertEquals("$fn is as tall", b.bottom, a.bottom, 1.5f)
        }
        ime.onFunction(Key(fn = Fn.RECENT)); idle()
        assertEquals(Fn.RECENT, side.openFn); assertEquals(Panel.EMOJI, ime.panel)
        assertEquals("最近用过，已选中", side.accessibilityNodeProvider!!.createAccessibilityNodeInfo(1)!!.contentDescription.toString())
        ime.onFunction(Key(fn = Fn.FIND)); idle()
        assertEquals(Sink.EMOJI, ime.sink); assertEquals(Panel.LETTERS, ime.panel)
        ime.onDestroy()
    }

    /** The two styles at night (and 纸墨 by day), as tuned: for build/screens/theme_*.png. */
    @Test fun themes() {
        val prefs = Prefs(ctx)
        for ((name, style, theme, warmth) in listOf(
            listOf("plain_dark", "modern", "dark", 0), listOf("paper_dark", "paper", "dark", 0),
            listOf("paper_dark_cool", "paper", "dark", -30), listOf("paper_light_cool", "paper", "light", -30))) {
            prefs.put(Prefs.STYLE, style as String); prefs.sp.edit().putInt(Prefs.THEME_WARMTH, warmth as Int).commit()
            val (ime, view) = start(theme as String)
            shot(view, "theme_$name")
            ime.onDestroy()
        }
        prefs.sp.edit().remove(Prefs.STYLE).remove(Prefs.THEME_WARMTH).remove(Prefs.THEME).commit()
    }

    private fun tour(theme: String) {
        val (ime, view) = start(theme)
        val tag = "ime_${theme}"
        assertEquals(Panel.LETTERS, ime.panel)
        shot(view, "${tag}_letters")
        // a few copies, so the clipboard has something to sort
        val clip = KkImeService::class.java.getDeclaredField("clipboard").apply { isAccessible = true }.get(ime) as ClipboardFeature
        for (t in listOf("莫斯科市特维尔大街 7 号", "【银行】您的验证码是482913，5分钟内有效。", "https://github.com/kaichengkou/KK_ShuRuFa", "好的，明天见", "x^2 + 2x + 1 = 0"))
            clip.clips.add(t)
        // and a picture: a gradient written as a PNG, copied in the way the clipboard listener does
        val png = File(ctx.cacheDir, "copied.png")
        val pic = Bitmap.createBitmap(480, 320, Bitmap.Config.ARGB_8888)
        Canvas(pic).drawPaint(android.graphics.Paint().apply {
            shader = android.graphics.LinearGradient(0f, 0f, 480f, 320f, 0xFF2B7A8C.toInt(), 0xFFF2C14E.toInt(), android.graphics.Shader.TileMode.CLAMP)
        })
        png.outputStream().use { pic.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val line = com.kk.shurufa.ime.ClipImages(ctx).save(android.net.Uri.fromFile(png), "image/png")
        assertTrue("a copied picture is kept", line != null && com.kk.shurufa.ime.ClipImages.isImage(line))
        clip.clips.add(line!!)
        for ((tool, panel) in listOf(Tool.EMOJI to Panel.EMOJI, Tool.CLIPBOARD to Panel.CLIPBOARD, Tool.QUICK to Panel.QUICK,
            Tool.CURSOR to Panel.CURSOR, Tool.MIC to Panel.VOICE, Tool.AI to Panel.AI)) {
            ime.onTool(tool); idle()
            assertEquals(tool.id, panel, ime.panel)
            shot(view, "${tag}_${tool.id}")
            if (tool == Tool.CLIPBOARD) {
                // the 验证码 filter: only the code, out of its message
                ClipboardFeature::class.java.getDeclaredField("filter").apply { isAccessible = true }.set(clip, com.kk.shurufa.ime.ClipKind.CODE)
                clip.refresh(); idle()
                shot(view, "${tag}_clipboard_codes")
                ClipboardFeature::class.java.getDeclaredField("filter").apply { isAccessible = true }.set(clip, null)
            }
            // a second tap on the same button closes it again
            ime.onTool(tool); idle()
            assertEquals(Panel.LETTERS, ime.panel)
        }
        // !#1 opens the number pad; 符号 and 学术 from there
        ime.onFunction(Key(fn = Fn.SYMBOLS)); idle()
        assertEquals(Panel.NUM, ime.panel)
        shot(view, "${tag}_num")
        ime.onFunction(Key(fn = Fn.MORE_SYMBOLS)); idle()
        assertEquals(Panel.SYMBOLS, ime.panel)
        shot(view, "${tag}_symbols")
        ime.onFunction(Key(fn = Fn.SCI)); idle()
        assertEquals(Panel.MATH, ime.panel)
        shot(view, "${tag}_math")
        ime.onFunction(Key(fn = Fn.SIMPLE)); idle()
        ime.onFunction(Key(fn = Fn.ABC)); idle()
        assertEquals(Panel.LETTERS, ime.panel)
        // the queries: translation, emoji search, 改写
        ime.onTool(Tool.TRANSLATE); idle()
        assertEquals(Sink.TRANSLATE, ime.sink)
        shot(view, "${tag}_translate")
        ime.onTool(Tool.TRANSLATE); idle()
        assertNull(ime.sink)
        ime.onTool(Tool.EMOJI); idle()
        ime.openSink(Sink.EMOJI, "开心"); idle()
        assertEquals(Sink.EMOJI, ime.sink)
        assertEquals(Panel.LETTERS, ime.panel)
        shot(view, "${tag}_emoji_search")
        ime.onDismissSuggestions(); idle()
        assertNull(ime.sink)
        assertEquals("closing the search goes back to the emoji panel", Panel.EMOJI, ime.panel)
        // 改写 open from ✦: the lit button closes it again, as 译 closes 翻译
        ime.openStrip("rewrite"); idle()
        assertEquals(Sink.TRANSLATE, ime.sink)
        ime.onTool(Tool.AI); idle()
        assertNull(ime.sink)
        assertEquals(Panel.LETTERS, ime.panel)
        // a notice floats above the keyboard; the window's transparent top is kept in this shot
        ime.notice("已复制"); idle(100)
        shot(view, "${tag}_notice", whole = true)
        // a panel switch while a query is open closes the query
        ime.openSink(Sink.TRANSLATE); idle()
        ime.onTool(Tool.CLIPBOARD); idle()
        assertNull(ime.sink)
        assertEquals(Panel.CLIPBOARD, ime.panel)
        // finishing the field drops everything open
        ime.onFinishInputView(true); idle()
        ime.onDestroy()
        assertTrue(File("build/screens/${tag}_letters.png").isFile)
    }

    /** Robolectric handles PCM bytes but does not implement AudioTrack's short[] JNI entry. */
    @Implements(android.media.AudioTrack::class)
    class PcmTrack : ShadowAudioTrack() {
        companion object { @Volatile var rejectNext = false }

        @Implementation
        protected fun native_write_short(samples: ShortArray, offset: Int, count: Int, format: Int, blocking: Boolean): Int {
            if (rejectNext) {
                rejectNext = false
                return android.media.AudioTrack.ERROR_INVALID_OPERATION
            }
            val bytes = java.nio.ByteBuffer.allocate(count * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            bytes.asShortBuffer().put(samples, offset, count)
            val n = native_write_byte(bytes.array(), 0, bytes.capacity(), format, blocking)
            return if (n > 0) n / 2 else n
        }
    }

    @Config(shadows = [PcmTrack::class])
    @Test fun pressingTheSharkSpeakerMakesAudiblePcmEvenWithoutSystemTts() {
        // Disable building a phone TTS bank, leaving only the local synthesizer.
        shadowOf(ctx.getSystemService(android.os.PowerManager::class.java)).setIsPowerSaveMode(true)
        val audio = ctx.getSystemService(android.media.AudioManager::class.java)
        audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 4, 0)
        val (ime, view) = start("light")
        ime.onTool(Tool.AI)
        idle()
        shot(view, "kay_speaker_off")
        fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)!!
        val home = field(field(ime, "ai"), "home") as com.kk.shurufa.keyboard.KayHome
        val writes = java.util.concurrent.LinkedBlockingQueue<Pair<android.media.AudioTrack, ByteArray>>()
        val listener = ShadowAudioTrack.OnAudioDataWrittenListener { track, data, _ -> writes.add(track to data) }
        ShadowAudioTrack.addAudioDataListener(listener)
        fun tap(name: String) {
            val rect = (field(home, "hits") as com.kk.shurufa.keyboard.Hits).rect(name)!!
            val t = android.os.SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(t, t, action, rect.centerX(), rect.centerY(), 0)
                try { home.dispatchTouchEvent(event) } finally { event.recycle() }
            }
        }
        fun expectPlayback() {
            tap("voice")
            assertTrue(home.voiceOn)
            val deadline = System.nanoTime() + 5_000_000_000L
            while (writes.isEmpty() && home.voiceOn && System.nanoTime() < deadline) idle(10)
            val (track, data) = checkNotNull(writes.poll()) { "No audio written after tapping the speaker" }
            assertEquals(android.media.AudioAttributes.USAGE_MEDIA, track.audioAttributes.usage)
            assertEquals(android.media.AudioTrack.PLAYSTATE_PLAYING, track.playState)
            // The first streaming chunk may consist of a punctuation pause.
            fun audible(chunk: ByteArray): Boolean {
                val pcm = ShortArray(chunk.size / 2)
                java.nio.ByteBuffer.wrap(chunk).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
                return com.kk.shurufa.ime.KayBabble.audible(pcm)
            }
            assertTrue(audible(data) || generateSequence { writes.poll(250, java.util.concurrent.TimeUnit.MILLISECONDS) }
                .any { (other, bytes) -> other === track && audible(bytes) })
        }
        try {
            assertTrue(!home.voiceOn)
            expectPlayback()
            shot(view, "kay_speaker_on")
            tap("voice")
            assertTrue(!home.voiceOn)
            writes.clear()
            PcmTrack.rejectNext = true
            expectPlayback()
            assertTrue(!PcmTrack.rejectNext)
            ime.onTool(Tool.AI)
            ime.onTool(Tool.AI)
            assertTrue(!home.voiceOn)
            audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 0, 0)
            tap("voice")
            assertTrue(!home.voiceOn)
            assertEquals(0, audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC))
            assertTrue(!com.kk.shurufa.ime.KayBabble.audible(ShortArray(22050)))
        } finally {
            ShadowAudioTrack.removeAudioDataListener(listener)
            PcmTrack.rejectNext = false
            ime.onDestroy()
        }
    }

    @Test fun closingTheClipboardCancelsResizeAndFilterEvenBeforeDetach() {
        val (ime, view) = start("dark")
        val clip = KkImeService::class.java.getDeclaredField("clipboard")
            .apply { isAccessible = true }.get(ime) as ClipboardFeature
        val filter = ClipboardFeature::class.java.getDeclaredField("filter").apply { isAccessible = true }
        clip.clips.add("see https://example.com")
        clip.clips.add("ordinary text")
        ime.onTool(Tool.CURSOR)
        ime.onTool(Tool.CLIPBOARD)
        filter.set(clip, com.kk.shurufa.ime.ClipKind.LINK)
        clip.refresh()
        shot(view, "clipboard_filter")
        clip.handle.begin(500f)
        clip.handle.drag(430f)
        assertTrue(clip.handle.moving)
        ime.onTool(Tool.CLIPBOARD)
        assertEquals(Panel.CURSOR, ime.panel)
        assertTrue(!clip.handle.moving)
        ime.onTool(Tool.CLIPBOARD)
        assertNull(filter.get(clip))
        val latest = clip.clips.entries().first()
        clip.removeEntries(listOf(latest))
        shot(view, "clipboard_undo")
        clip.undoRemoval()
        assertEquals(latest, clip.clips.entries().first())
        ime.onTool(Tool.CLIPBOARD)
        ime.onTool(Tool.CURSOR)
        assertEquals(Panel.LETTERS, ime.panel)
        ime.onFunction(Key(fn = Fn.SYMBOLS))
        ime.onTool(Tool.CLIPBOARD)
        ime.onTool(Tool.CLIPBOARD)
        assertEquals(Panel.NUM, ime.panel)
        ime.onDestroy()
    }

    /** Switching faster than the fade must not leave the old panel behind. */
    @Test fun quickSwitchesWithAnimations() {
        val (ime, view) = start("light")
        Prefs(ctx).put(Prefs.ANIMATIONS, true)
        val content = ((view as ViewGroup).getChildAt(0) as ViewGroup).getChildAt(2) as ViewGroup
        for (tool in listOf(Tool.EMOJI, Tool.CLIPBOARD, Tool.EMOJI, Tool.QUICK, Tool.QUICK, Tool.CURSOR, Tool.MIC, Tool.MIC, Tool.AI, Tool.EMOJI)) {
            ime.onTool(tool)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40))
            assertEquals(1, content.childCount)
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
        val motion = KkImeService::class.java.getDeclaredField("motion").apply { isAccessible = true }.get(ime)
        val ghost = motion.javaClass.getDeclaredField("ghost").apply { isAccessible = true }.get(motion)
        assertNull("the faded panel is gone once its fade ends", ghost)
        assertEquals(Panel.EMOJI, ime.panel)
        assertEquals(1f, content.getChildAt(0).alpha)
        ime.onDestroy()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun compactQuickPanelScrollsToItsToolsAndFooter() {
        Prefs(ctx).apply { put(Prefs.KEY_HEIGHT, 36); put(Prefs.TOOLBAR_ITEMS, "") }
        val (ime, view) = start("light")
        ime.onTool(Tool.QUICK)
        idle()
        shot(view, "quick_compact_top")
        val scroll = KkImeService::class.java.getDeclaredField("quickScroll")
            .apply { isAccessible = true }.get(ime) as android.widget.ScrollView
        val quick = scroll.getChildAt(0)
        val hits = quick.javaClass.getDeclaredField("hits").apply { isAccessible = true }
            .get(quick) as com.kk.shurufa.keyboard.Hits
        val tool = hits.rect("tool:clipboard")!!
        val footer = hits.rect("settings")!!
        assertTrue("the short viewport scrolls", quick.height > scroll.height)
        assertTrue("the footer comes after the tools", footer.top >= tool.bottom)
        scroll.scrollTo(0, quick.height)
        shot(view, "quick_compact_bottom")
        assertTrue("settings is inside the scrolled viewport", footer.bottom - scroll.scrollY <= scroll.height)
        val time = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val event = android.view.MotionEvent.obtain(time, time, action, tool.centerX(), tool.centerY() - scroll.scrollY, 0)
            scroll.dispatchTouchEvent(event)
            event.recycle()
        }
        assertEquals(Panel.CLIPBOARD, ime.panel)
        ime.onDestroy()
    }

    @Test fun backClosesToolPickersBeforeTheirParentPanels() {
        val (ime, view) = start("light")
        android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mDecorViewVisible")
            .apply { isAccessible = true }.setBoolean(ime, true)
        fun back() {
            assertTrue(ime.onKeyDown(KeyEvent.KEYCODE_BACK, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
            assertTrue(ime.onKeyUp(KeyEvent.KEYCODE_BACK, KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
            idle()
        }
        fun field(owner: Any, name: String): Any = owner.javaClass.getDeclaredField(name)
            .apply { isAccessible = true }.get(owner)!!
        fun tap(panel: View, id: String, edge: Boolean = false) {
            val rect = (field(panel, "hits") as com.kk.shurufa.keyboard.Hits).rect(id)!!
            val time = android.os.SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val x = if (edge) rect.right - 1f else rect.centerX()
                val event = MotionEvent.obtain(time, time, action, x, rect.centerY(), 0)
                try { panel.dispatchTouchEvent(event) } finally { event.recycle() }
            }
        }

        ime.onTool(Tool.TRANSLATE)
        val strip = (field(ime, "translate") as com.kk.shurufa.ime.TranslateFeature).strip
        strip.open("engine")
        back()
        assertEquals(Sink.TRANSLATE, ime.sink)
        back()
        assertNull(ime.sink)

        ime.onTool(Tool.MIC)
        val voice = field(field(ime, "voice"), "view") as com.kk.shurufa.keyboard.VoicePanel
        var deletes = 0
        voice.onDelete = { deletes++ }
        shot(view, "voice_picker_before")
        tap(voice, "engine")
        shot(view, "voice_picker_open")
        tap(voice, "delete", edge = true)
        assertEquals(0, deletes)
        tap(voice, "engine")
        back()
        assertEquals(Panel.VOICE, ime.panel)
        back()
        assertEquals(Panel.LETTERS, ime.panel)

        // 小K's page is one layer; its conversation is the strip, pulled up, and comes down first
        ime.onTool(Tool.AI)
        assertEquals(Panel.AI, ime.panel)
        val home = field(field(ime, "ai"), "home") as com.kk.shurufa.keyboard.KayHome
        home.onChoose!!.invoke("all")
        assertEquals(Sink.TRANSLATE, ime.sink)
        shot(view, "kay_conversation")
        back()
        assertEquals(Sink.TRANSLATE, ime.sink)
        back()
        assertNull(ime.sink)
        assertEquals(Panel.LETTERS, ime.panel)
        ime.onTool(Tool.AI)
        back()
        assertEquals(Panel.LETTERS, ime.panel)
        ime.onDestroy()
    }

    /** 纸墨 in both lights: the keyboard, the emoji panel and the AI panel. */
    @Test
    @Config(qualifiers = "w360dp-h800dp-xhdpi", shadows = [ShadowRimeBridge::class], instrumentedPackages = ["com.kk.shurufa.rime"])
    fun paperTypingAndChat() {
        val prefs = Prefs(ctx)
        prefs.put(Prefs.STYLE, "paper")
        prefs.put(Prefs.LANGUAGES, "zh,en")
        prefs.put(Prefs.AI_KEY, "local-test-fixture")
        prefs.state.edit().putString(Prefs.KAY_GREETED, java.time.LocalDate.now().toString()).apply()
        for (theme in listOf("light", "dark")) {
            FakeRime.ready()
            val (ime, view) = start(theme)
            fun type(s: String) {
                for (ch in s) {
                    val output = com.kk.shurufa.keyboard.Output.of(ch.toString())
                    ime.onOutput(Key(main = output), output)
                }
                idle()
            }
            type("xian")
            ime.onPreeditTap(2)
            ime.onFunction(Key(fn = Fn.SPACE))
            idle()
            assertEquals("取消分隔", ime.spaceLabel())
            shot(view, "paper_${theme}_edit")
            ime.onEditDone()
            ime.onCandidate(0)
            val ai = KkImeService::class.java.getDeclaredField("translate").apply { isAccessible = true }
                .get(ime) as com.kk.shurufa.ime.TranslateFeature
            val kay = com.kk.shurufa.ime.AiFeature::class.java.getDeclaredField("kay").apply { isAccessible = true }
                .get(ai.ai) as com.kk.shurufa.ime.Kay
            kay.heard("什么是实数？", "*游过来吐了个小泡泡*\n\n数轴上的每一个点都对应一个实数。比如 −2、0、½ 和 √2，都是实数。")
            ime.openStrip("chat")
            ime.typeInQuery("再举个例子")
            ime.syncBar()
            idle()
            assertEquals(listOf("复制", "插入正文"), ai.strip.page.more.map { it.label })
            assertTrue(ai.strip.maxStripHeight > ctx.resources.displayMetrics.density * 300)
            shot(view, "paper_${theme}_chat")
            ai.strip.open("engine")
            idle()
            shot(view, "paper_${theme}_chat_menu")
            assertTrue(ai.back())
            assertEquals("再举个例子", ime.query.toString())
            ime.onDestroy()
        }
        FakeRime.reset()
    }

    @Test fun paper() {
        for (theme in listOf("light", "dark")) {
            Prefs(ctx).put(Prefs.STYLE, "paper")
            val (ime, view) = start(theme)
            shot(view, "paper_${theme}_letters")
            ime.onTool(Tool.EMOJI); idle(); shot(view, "paper_${theme}_emoji")
            ime.onTool(Tool.QUICK); idle(); shot(view, "paper_${theme}_quick")
            ime.onDestroy()
        }
        Prefs(ctx).put(Prefs.STYLE, "modern")
    }

    /** 换语言 with animations on: halfway, the old keys are leaving and the new ones arriving. */
    @Test fun languageFade() {
        Prefs(ctx).put(Prefs.LANGUAGES, "zh,ru,en")
        val (ime, view) = start("light")
        // in a window, as on the phone: the transition only runs for keys that are on screen
        val host = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        (view.parent as? ViewGroup)?.removeView(view)
        host.setContentView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        shadowOf(Looper.getMainLooper()).idle()
        Prefs(ctx).put(Prefs.ANIMATIONS, true)
        ime.onSwitchLanguage(1)
        val kb0 = KkImeService::class.java.getDeclaredField("keyboard").apply { isAccessible = true }.get(ime)
        assertEquals("ru", ime.language)
        assertEquals(0f, (kb0 as View).translationX, .01f)
        assertTrue(kb0.javaClass.getDeclaredField("ghost").apply { isAccessible = true }.get(kb0) != null)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(52))
        shot(view, "lang_slide_mid")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        shot(view, "lang_slide_end")
        val kb = KkImeService::class.java.getDeclaredField("keyboard").apply { isAccessible = true }.get(ime)
        assertNull("the snapshot is let go once the fade ends",
            kb.javaClass.getDeclaredField("ghost").apply { isAccessible = true }.get(kb))
        ime.onDestroy()
        Prefs(ctx).sp.edit().remove(Prefs.LANGUAGES).apply()
    }

    @Test fun lightTour() = tour("light")

    @Test fun darkTour() = tour("dark")
}
