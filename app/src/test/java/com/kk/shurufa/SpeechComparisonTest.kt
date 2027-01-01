package com.kk.shurufa

import com.kk.shurufa.voice.SenseVoice
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class SpeechComparisonTest {
    private fun wav(f: File): FloatArray {
        val b = f.readBytes()
        val bb = ByteBuffer.wrap(b, 44, b.size - 44).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray((b.size - 44) / 2) { bb.short / 32768f }
    }
    private val res get() = File(javaClass.classLoader!!.getResource("voice/zh.wav")!!.toURI()).parentFile

    /** Optional local corpus of numbered PCM16/16k mono wavs. Never print transcripts. */
    @Test fun compareLocalDictation() {
        val x = System.getenv("KK_XASR_DIR")?.let(::File)
        val s = System.getenv("KK_SENSEVOICE_DIR")?.let(::File)
        val exam = File(x, "exam")
        assumeTrue(s != null && x != null && File(exam, "lines.txt").exists() &&
            File(x, "fusion-model.json").isFile)
        fun chars(line: String) = line.filter { it.isLetterOrDigit() }
        fun errors(a: String, b: String): Int {
            var row = IntArray(b.length + 1) { it }
            for (i in a.indices) {
                val next = IntArray(row.size)
                next[0] = i + 1
                for (j in b.indices) next[j+1] = minOf(next[j]+1, row[j+1]+1,
                    row[j] + if (a[i] == b[j]) 0 else 1)
                row = next
            }
            return row.last()
        }
        val fusion = com.kk.shurufa.voice.SpeechFusion(File(x, "fusion-model.json").readText())
        val lines = File(exam, "lines.txt").readLines()
        var nChars = 0; var svTime = 0L; var xTime = 0L
        val totals = IntArray(3)
        val hits = IntArray(3)
        SenseVoice(File(s!!, "model.int8.onnx"), File(s, "tokens.txt"), 4).use { sv ->
            com.kk.shurufa.voice.StreamRecognizer.open(x!!, 2).use { model ->
                for ((i, line) in lines.withIndex()) {
                    val bytes = File(exam, "$i.wav").readBytes()
                    val at = String(bytes, Charsets.ISO_8859_1).indexOf("data") + 8
                    val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                    val audio = FloatArray(bb.getInt(at-4)/2) { bb.getShort(at+2*it)/32768f }
                    val a = System.nanoTime()
                    val h = sv.hear(audio, lang = "zh")
                    val b = System.nanoTime()
                    val draft = model.accept(audio, true)
                    model.reset()
                    val c = System.nanoTime()
                    svTime += b-a; xTime += c-b
                    val both = sv.hear(audio, lang = "zh", draft = draft, fusion = fusion)
                    val target = chars(line)
                    nChars += target.length
                    listOf(h.text, draft, both.text).forEachIndexed { k, txt ->
                        val n = errors(target, chars(txt))
                        totals[k] += n
                        if (n == 0) hits[k]++
                    }
                }
                assertEquals(true, nChars > 0 && hits.all { it in 0..lines.size })
                println("EXAM n="+lines.size+" chars="+nChars+" errors="+totals.toList()+
                    " exact="+hits.toList()+" singlePassMs="+listOf(svTime/1000000,xTime/1000000))
                val sample = wav(File(res, "zh.wav"))
                val streamText = model.accept(sample, true)
                model.reset()
                val fused = sv.hear(sample, lang = "zh", draft = streamText, fusion = fusion)
                println("bundled test clip: "+fused.text)
                assertEquals(true, "早上" in fused.text && "下午" in fused.text)
                val audio = FloatArray(sample.size*3) { sample[it%sample.size] }
                for (mode in listOf("sense", "stream", "dual")) {
                    val stream = mode != "sense"
                    val d = com.kk.shurufa.voice.Dictation(if (stream) model::accept else null,
                        { model.reset() }, if (mode == "stream") null else { pcm, draft -> sv.hear(pcm, lang = "zh", draft = draft, fusion = fusion) })
                    val seg = com.kk.shurufa.voice.Segmenter({ 1f }, 700, 2000, 0)
                    val at = System.nanoTime()
                    var previews = 0
                    var longest = 0L
                    for (i in 0..audio.size-512 step 512) {
                        for (e in seg.feed(audio.copyOfRange(i,i+512), streaming = stream)) {
                            if (e is com.kk.shurufa.voice.Segmenter.Event.Partial) {
                                val t = System.nanoTime()
                                d.preview(e)
                                longest = maxOf(longest, System.nanoTime()-t)
                                previews++
                            }
                        }
                    }
                    val before = System.nanoTime()
                    val heard = d.finish(seg.flush()!!.pcm)
                    val after = System.nanoTime()
                    assertEquals(true, heard.text.isNotBlank())
                    println("PREVIEW mode=$mode audioMs="+audio.size/16+" count=$previews maxMs="+longest/1000000+
                        " totalMs="+(after-at)/1000000+" finishMs="+(after-before)/1000000)
                }
            }
        }
    }

}
