package com.kk.shurufa.voice

import android.content.Context
import com.kk.shurufa.Prefs
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * The offline edition ships a pinned multilingual Whisper model. Downloaded
 * models take precedence and remain separate from the disposable bundle cache.
 */
object VoiceModels {
    private const val PACK = "small-q5.kkvoice"
    private const val LENGTH = 190085487L
    internal const val SHA256 = "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb"

    private fun hasAsset(ctx: Context, name: String, size: Long): Boolean = try {
        ctx.assets.openFd(name).use { it.length == size }
    } catch (_: java.io.IOException) { false }

    fun bundled(ctx: Context) = hasAsset(ctx, PACK, LENGTH)

    fun shouldUseWhisper(ctx: Context, prefs: Prefs, lang: String): Boolean =
        lang == "ru" || (lang == "en" && prefs.voiceEnModel == "whisper") ||
            ((lang == "auto" || !SenseVoiceModel.available(ctx)) && (installed(ctx, byId(prefs.voiceModel)) || bundled(ctx)))

    fun useBundled(ctx: Context, prefs: Prefs, lang: String): Boolean =
        shouldUseWhisper(ctx, prefs, lang) && !installed(ctx, byId(prefs.voiceModel)) && bundled(ctx)

    /** Called only by the decoder thread. A stopped first launch can never
     * leave a partial model under the name the native loader expects. */
    @Synchronized fun prepareBundled(ctx: Context): File {
        val target = File(ctx.noBackupFilesDir, "whisper-" + SHA256.take(16) + ".bin")
        if (target.isFile && target.length() == LENGTH) return target
        val tmp = File(target.path + ".part")
        try {
            ctx.assets.open(PACK).use { input ->
                verifyAndWrite(input, tmp, target, LENGTH, SHA256)
            }
        } finally { tmp.delete() }
        return target
    }

    internal fun verifyAndWrite(input: java.io.InputStream, tmp: File, target: File, length: Long, hash: String) {
        val digest = MessageDigest.getInstance("SHA-256")
        tmp.outputStream().use { output ->
            val block = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(block)
                if (n < 0) break
                digest.update(block, 0, n)
                output.write(block, 0, n)
            }
        }
        check(tmp.length() == length && digest.digest().joinToString("") { "%02x".format(it) } == hash) {
            "内置语音模型校验失败"
        }
        check(tmp.renameTo(target)) { "无法准备内置语音模型，请检查可用空间" }
    }

    class Model(val id: String, val title: String, val sizeMb: Int, val file: String, val note: String)

    /** 中文模型: SenseVoice-Small (int8), from the sherpa-onnx export; two files. */
    object SenseVoiceModel {
        private const val MODEL = "sense-int8.kkvoice"
        private const val TOKENS = "sense-tokens.kkvoice"
        fun bundled(ctx: Context) = hasAsset(ctx, MODEL, 239233841L) && hasAsset(ctx, TOKENS, 315894L)
        fun available(ctx: Context) = installed(ctx) || bundled(ctx)

        fun open(ctx: Context, threads: Int): SenseVoice {
            if (installed(ctx)) {
                val d = dir(ctx)
                return SenseVoice(File(d, "model.int8.onnx"), File(d, "tokens.txt"), threads)
            }
            val model = ctx.assets.openFd(MODEL).use { fd ->
                java.io.FileInputStream(fd.fileDescriptor).use { stream ->
                    stream.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)
                }
            }
            return SenseVoice(model, ctx.assets.open(TOKENS), threads)
        }
        const val TITLE = "SenseVoice（中文）"
        const val SIZE_MB = 240
        private const val REPO = "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/"
        val files = listOf("model.int8.onnx" to 230_000_000L, "tokens.txt" to 300_000L)
        fun dir(ctx: Context) = File(ctx.filesDir, "sensevoice").apply { mkdirs() }
        fun installed(ctx: Context) = files.all { (f, min) -> File(dir(ctx), f).let { it.isFile && it.length() >= min } }
        fun urls(source: String): List<Pair<String, String>> {
            val host = if (source == "mirror") "https://hf-mirror.com/" else "https://huggingface.co/"
            return files.map { (f, _) -> f to host + REPO + f }
        }
        fun delete(ctx: Context) { dir(ctx).deleteRecursively() }
    }

    /** Downloads [url] into [dest] with resume and progress (0..1 of this file). */
    fun fetch(url0: String, dest: File, progress: (Float) -> Unit, cancelled: () -> Boolean) {
        val part = File(dest.path + ".part")
        var url = URL(url0)
        var conn: HttpURLConnection
        var redirects = 0
        while (true) {
            conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 20000; conn.readTimeout = 30000
            conn.setRequestProperty("User-Agent", "KK-IME")
            if (part.length() > 0) conn.setRequestProperty("Range", "bytes=${part.length()}-")
            val code = conn.responseCode
            if (code in 300..399 && redirects++ < 8) { url = URL(url, conn.getHeaderField("Location")); conn.disconnect(); continue }
            if (code == 416) { conn.disconnect(); part.renameTo(dest); progress(1f); return }
            if (code !in 200..299) { conn.disconnect(); error("HTTP $code") }
            break
        }
        val resumed = conn.responseCode == 206
        val start = if (resumed) part.length() else 0L
        val total = start + conn.contentLengthLong.coerceAtLeast(0L)
        try {
            conn.inputStream.use { input ->
                java.io.FileOutputStream(part, resumed).use { out ->
                    val buf = ByteArray(256 * 1024)
                    var done = start; var last = 0L
                    while (true) {
                        if (cancelled()) return
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n); done += n
                        if (total > 0 && done - last > 1_000_000) { last = done; progress(done.toFloat() / total) }
                    }
                }
            }
        } finally { conn.disconnect() }
        if (total > 0 && part.length() < total) error("下载不完整")
        part.renameTo(dest)
        progress(1f)
    }

    /** Downloads the Chinese model (both files); progress is over the whole download. */
    fun downloadSenseVoice(ctx: Context, source: String, progress: (Float) -> Unit, cancelled: () -> Boolean) {
        val urls = SenseVoiceModel.urls(source)
        val weights = SenseVoiceModel.files.map { it.second.toFloat() }
        val sum = weights.sum()
        var before = 0f
        urls.forEachIndexed { i, (name, url) ->
            val dest = File(SenseVoiceModel.dir(ctx), name)
            if (!(dest.isFile && dest.length() >= SenseVoiceModel.files[i].second)) {
                fetch(url, dest, { p -> progress((before + p * weights[i]) / sum) }, cancelled)
                if (cancelled()) return
            }
            before += weights[i]
        }
        progress(1f)
    }

    val all = listOf(
        Model("base", "Base", 57, "ggml-base-q5_1.bin", "最快，适合短句；准确度一般"),
        Model("small", "Small（推荐）", 181, "ggml-small-q5_1.bin", "速度和准确度均衡，中文、英文、俄语都好用"),
        Model("turbo", "Large v3 Turbo", 547, "ggml-large-v3-turbo-q5_0.bin", "最准，识别要慢几秒；需要较新的手机"),
    )

    val sources = listOf(
        "hf" to "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/",
        "mirror" to "https://hf-mirror.com/ggerganov/whisper.cpp/resolve/main/",
    )

    fun dir(ctx: Context) = File(ctx.filesDir, "whisper").apply { mkdirs() }
    fun file(ctx: Context, m: Model) = File(dir(ctx), m.file)
    fun byId(id: String) = all.firstOrNull { it.id == id } ?: all[1]
    fun installed(ctx: Context, m: Model) = file(ctx, m).let { it.isFile && it.length() > m.sizeMb * 900_000L }

    /**
     * Downloads [m], reporting progress 0..1. Resumes a partial download. Blocking; run it
     * off the main thread. [cancelled] is polled between chunks.
     */
    fun download(ctx: Context, m: Model, source: String, progress: (Float) -> Unit, cancelled: () -> Boolean) {
        val base = sources.firstOrNull { it.first == source }?.second ?: sources[0].second
        fetch(base + m.file, file(ctx, m), progress, cancelled)
    }
}
