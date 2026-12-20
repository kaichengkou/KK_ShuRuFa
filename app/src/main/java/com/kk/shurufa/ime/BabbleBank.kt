package com.kk.shurufa.ime

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The syllables 小K's 咿呀 is made of. The first time it talks, the phone's own Chinese voice is
 * asked, in the background, to say one character for each syllable (八 for ba, 妈 for ma…); each
 * is cut to a short unit, its pitch measured, and the bank kept in the app's files, so the voice
 * is a person's, as Coo's is, without any recording shipped with the app. Until then, and on a
 * phone without a Chinese voice, the units are made here ([Babble.madeUnit]).
 */
object BabbleBank {
    const val RATE = 22050
    private const val VERSION = 1

    @Volatile private var phone: Babble.Bank? = null
    @Volatile private var looked = false
    @Volatile private var building = false
    @Volatile private var keys: Set<String>? = null
    private val made = ConcurrentHashMap<String, Babble.Bank.Sound>()

    /** True once the phone's voice is in the bank. */
    val phoneVoice get() = phone != null

    private fun dir(ctx: Context) = File(ctx.filesDir, "kay_babble")

    /** Every syllable there is a unit for. */
    fun keys(tones: PinyinTones, ctx: Context): Set<String> = keys ?: synchronized(this) {
        keys ?: tones.sayers(common(ctx)).keys.also { keys = it }
    }

    private fun common(ctx: Context) = runCatching { ctx.assets.open("data/common_chars.txt").bufferedReader().readText() }.getOrDefault("")

    /**
     * A bank with the units for [need]: the phone's voice once it is made, else made-up ones; the
     * phone's is started in the background the first time ([build]: false in tests).
     */
    fun bankFor(ctx: Context, tones: PinyinTones, need: Collection<String>, build: Boolean = true): Babble.Bank {
        phone?.let { return it }
        if (!looked) { looked = true; phone = load(ctx) }
        phone?.let { return it }
        if (build && !building) { building = true; Thread({ runCatching { make(ctx.applicationContext, tones) } }, "kk-babble-bank").apply { priority = Thread.MIN_PRIORITY }.start() }
        val all = keys(tones, ctx)
        for (k in need) if (k in all) made.getOrPut(k) { Babble.Bank.Sound(Babble.madeUnit(k, RATE), Babble.MADE_HZ) }
        return Babble.Bank(RATE, need.mapNotNull { k -> made[k]?.let { k to it } }.toMap())
    }

    /** The bank made from the phone's voice, kept from before; null when there is none. */
    private fun load(ctx: Context): Babble.Bank? = runCatching {
        val d = dir(ctx)
        val meta = JSONObject(File(d, "bank.json").readText())
        if (meta.optInt("version") != VERSION) return null
        val bytes = File(d, "bank.pcm").readBytes()
        val pcm = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val units = meta.getJSONObject("units")
        val out = HashMap<String, Babble.Bank.Sound>()
        for (k in units.keys()) {
            val a = units.getJSONArray(k)
            val off = a.getInt(0); val len = a.getInt(1)
            out[k] = Babble.Bank.Sound(FloatArray(len) { pcm.get(off + it) / 32768f }, a.getDouble(2).toFloat())
        }
        if (out.size < 300) null else Babble.Bank(meta.getInt("rate"), out)
    }.getOrNull()

    /** Asks the phone's voice for every syllable and keeps the bank; nothing when it has no Chinese. */
    private fun make(ctx: Context, tones: PinyinTones) {
        val ready = CountDownLatch(1)
        var ok = false
        val tts = TextToSpeech(ctx) { status -> ok = status == TextToSpeech.SUCCESS; ready.countDown() }
        try {
            if (!ready.await(15, TimeUnit.SECONDS) || !ok) return
            val lang = tts.setLanguage(Locale.SIMPLIFIED_CHINESE)
            if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) return
            tts.setSpeechRate(1.1f); tts.setPitch(1f)
            val waits = ConcurrentHashMap<String, CountDownLatch>()
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String) {}
                override fun onDone(id: String) { waits[id]?.countDown() }
                @Deprecated("old engines") override fun onError(id: String) { waits[id]?.countDown() }
                override fun onError(id: String, code: Int) { waits[id]?.countDown() }
            })
            val tmp = File(ctx.cacheDir, "kay_babble_unit.wav")
            val units = LinkedHashMap<String, Babble.Bank.Sound>()
            for ((key, ch) in tones.sayers(common(ctx))) {
                val id = "u$key"
                val latch = CountDownLatch(1).also { waits[id] = it }
                tmp.delete()
                if (tts.synthesizeToFile(ch.toString(), Bundle(), tmp, id) != TextToSpeech.SUCCESS) continue
                if (!latch.await(8, TimeUnit.SECONDS)) continue
                val (pcm, rate) = readWav(tmp) ?: continue
                val unit = Babble.trimUnit(pcm, rate) ?: continue
                val hz = Babble.pitchOf(unit, rate) ?: continue
                units[key] = Babble.Bank.Sound(Babble.resample(unit, rate, RATE), hz)
            }
            tmp.delete()
            if (units.size < 300) return
            save(ctx, units)
            phone = Babble.Bank(RATE, units)
        } catch (_: Exception) {
        } finally {
            runCatching { tts.shutdown() }
        }
    }

    private fun save(ctx: Context, units: Map<String, Babble.Bank.Sound>) {
        val d = dir(ctx).apply { mkdirs() }
        val meta = JSONObject().put("version", VERSION).put("rate", RATE)
        val json = JSONObject()
        val total = units.values.sumOf { it.pcm.size }
        val buf = ByteBuffer.allocate(total * 2).order(ByteOrder.LITTLE_ENDIAN)
        var off = 0
        for ((k, s) in units) {
            json.put(k, org.json.JSONArray().put(off).put(s.pcm.size).put(s.hz.toDouble()))
            for (x in s.pcm) buf.putShort((x.coerceIn(-1f, 1f) * 32767).toInt().toShort())
            off += s.pcm.size
        }
        File(d, "bank.pcm").writeBytes(buf.array())
        File(d, "bank.json").writeText(meta.put("units", json).toString())
    }

    /** A 16-bit PCM WAV file's samples (the first channel) and rate. */
    internal fun readWav(f: File): Pair<FloatArray, Int>? = runCatching {
        RandomAccessFile(f, "r").use { r ->
            val head = ByteArray(12); r.readFully(head)
            if (String(head, 0, 4) != "RIFF" || String(head, 8, 4) != "WAVE") return null
            var rate = 0; var channels = 1; var bits = 16
            while (r.filePointer + 8 <= r.length()) {
                val id = ByteArray(4); r.readFully(id)
                val size = Integer.reverseBytes(r.readInt()).toLong() and 0xffffffffL
                val name = String(id)
                if (name == "fmt ") {
                    val b = ByteArray(size.toInt()); r.readFully(b)
                    val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
                    bb.short; channels = bb.short.toInt(); rate = bb.int; bb.int; bb.short; bits = bb.short.toInt()
                } else if (name == "data") {
                    if (bits != 16 || rate == 0) return null
                    // some engines write the data size as 0 or too big while streaming: read what is there
                    val avail = r.length() - r.filePointer
                    val n = (if (size in 1..avail) size else avail).toInt() / 2 / channels
                    val b = ByteArray(n * 2 * channels); r.readFully(b)
                    val sb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    return FloatArray(n) { sb.get(it * channels) / 32768f } to rate
                } else r.seek(r.filePointer + size + (size and 1))
            }
            null
        }
    }.getOrNull()

}
