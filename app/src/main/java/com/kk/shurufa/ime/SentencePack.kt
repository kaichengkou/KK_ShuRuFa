package com.kk.shurufa.ime

import android.content.Context
import com.kk.shurufa.voice.VoiceModels
import java.io.File

/** Downloaded only by the explicit button in Chinese settings. No text goes into these requests. */
internal object SentencePack {
    private const val BASE = "https://raw.githubusercontent.com/Cyletix/CyIME/bd4631c52619bcbc3067f6397324213d0266d926/app/src/main/assets/rime_chinese/t9_sentence."
    private const val MODEL = "159576a96e282f929f5726d53bae5322dc41235d3deef40e806297d9e69ca4fc"
    private const val VOCAB = "45bbac6b341c319adc98a532532882e91a9cefc0329aa57bac9ae761c27b291c"
    private const val EXPANDED = "8bf6a91ceea53a4910e7f6c63b2ef0f34fb41899ca49a038e0ac48f18e7dff42"

    fun dir(context: Context) = File(context.noBackupFilesDir, "sentence-uer-v1")
    fun present(dir: File) = File(dir, "full.onnx").length() == 35300050L && File(dir, "vocab").length() == 109540L

    fun download(dir: File, progress: (Float) -> Unit, cancelled: () -> Boolean) {
        check(dir.mkdirs() || dir.isDirectory)
        for (suffix in listOf("vocab", "onnx")) {
            val part = File(dir, "raw-" + suffix)
            VoiceModels.fetch(BASE + suffix, part, { if (suffix == "onnx") progress(it) }, cancelled)
            if (cancelled()) return
            verify(dir, part, suffix)
        }
        expand(dir)
    }

    internal fun verify(dir: File, part: File, suffix: String) {
        val vocab = suffix == "vocab"
        VoiceModels.verifyDownloaded(part, File(dir, suffix), if (vocab) 109540L else 35300003L,
            if (vocab) VOCAB else MODEL, "整句增强")
    }

    // Only the pinned export has this exact GraphProto layout. Expose its existing
    // LogSoftmax tensor as a second output. No change to weights, nodes or tokenizer.
    // Stream to disk so the phone never needs two whole model copies in the heap.
    internal fun expand(dir: File) {
        val original = File(dir, "onnx")
        val temp = File(dir, "expanded.tmp")
        val output = "622d0a142f4c6f67536f66746d61785f6f75747075745f3012150a130801120f0a07120562617463680a040888a501"
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        try {
            original.inputStream().buffered().use { input ->
                temp.outputStream().buffered().use { out ->
                    val header = ByteArray(29)
                    java.io.DataInputStream(input).readFully(header)
                    check(header[24].toInt() == 58)
                    byteArrayOf(0x90.toByte(), 0xc5.toByte(), 0xea.toByte(), 0x10).copyInto(header, 25)
                    out.write(header)
                    val block = ByteArray(128 * 1024)
                    var left = 35299966 - header.size
                    while (left > 0) {
                        val n = input.read(block, 0, minOf(block.size, left))
                        check(n > 0)
                        out.write(block, 0, n)
                        left -= n
                    }
                    out.write(output)
                    input.copyTo(out)
                }
            }
            VoiceModels.verifyDownloaded(temp, File(dir, "full.onnx"), 35300050L, EXPANDED, "整句增强")
        } finally {
            original.delete()
            temp.delete()
        }
    }

    fun remove(dir: File) {
        for (name in listOf("vocab", "onnx", "full.onnx", "expanded.tmp", "raw-onnx", "raw-vocab",
                "raw-onnx.part", "raw-vocab.part")) {
            val file = File(dir, name)
            check(!file.exists() || file.delete())
        }
    }
}
