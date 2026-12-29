package com.kk.shurufa.online

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.DrawableRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kk.shurufa.R
import com.kk.shurufa.keyboard.Ui
import com.kk.shurufa.said
import com.kk.shurufa.voice.VoiceModels
import java.io.File

/**
 * A font to have if one likes: not in the app, fetched from its maker's own release page when it is
 * asked for, and checked against the sum published there before it is used. How far it has come is
 * kept here, not on the page, so that leaving the page does not lose sight of it.
 */
internal class FontPack(
    val id: String, val name: String, val note: String,
    /** Its name written in itself, to see it before it is fetched. */
    @DrawableRes val sample: Int,
    val size: Long, private val url: String, private val sha256: String,
) {
    /** 0..1 while it is being fetched. */
    var progress by mutableStateOf<Float?>(null); private set
    var problem by mutableStateOf<String?>(null); private set
    @Volatile private var stopped = false

    val megabytes get() = Math.round(size / 1_000_000f)

    fun installed(ctx: Context) = Ui.fontFile(ctx, id).length() == size

    /** [done] once it is there and whole, on the main thread. */
    fun fetch(ctx: Context, done: () -> Unit) {
        if (progress != null) return
        progress = 0f; problem = null; stopped = false
        val file = Ui.fontFile(ctx, id)
        val main = Handler(Looper.getMainLooper())
        Thread({
            val r = runCatching {
                file.parentFile!!.mkdirs()
                val whole = File(file.path + ".download")
                VoiceModels.fetch(url, whole, { p -> main.post { if (progress != null) progress = p } }, { stopped })
                if (!stopped) VoiceModels.verifyDownloaded(whole, file, size, sha256, "字体")
            }
            main.post {
                progress = null
                r.onSuccess { if (!stopped) done() }.onFailure { if (!stopped) problem = "没下完：${it.said("网络错误")}。再点一次接着下" }
            }
        }, "font").start()
    }

    /** What has come so far is kept, and the next time goes on from there. */
    fun stop() { stopped = true }

    fun delete(ctx: Context) {
        val file = Ui.fontFile(ctx, id)
        listOf("", ".download", ".download.part").forEach { File(file.path + it).delete() }
    }

    companion object {
        private const val LXGW = "https://github.com/lxgw/"
        val ALL = listOf(
            FontPack("wenkai", "霞鹜文楷", "楷书，配纸墨", R.drawable.font_wenkai, 25_928_940, LXGW + "LxgwWenKai/releases/download/v1.530/LXGWWenKai-Regular.ttf",
                "2d73eea94ad808999d90c0000c239a84a33b09d4bc6ab6c5b8bbf1eda8a7fc8b"),
            FontPack("yuan", "霞鹜 975 圆体", "圆润，配简约", R.drawable.font_yuan, 14_525_950, LXGW + "975Yuan/releases/download/26.07.26/LXGW975YuanSC-400W.ttf",
                "d14f5a453a221525f0db4887412712cbc03a84d0dc44ce2d22d51d1c136ed9a1"),
            FontPack("xihei", "霞鹜新晰黑", "清瘦的黑体", R.drawable.font_xihei, 7_475_784, LXGW + "LxgwNeoXiHei/releases/download/v1.309/LXGWNeoXiHei.ttf",
                "2e938517d1bb2d23c452829bac6c2830a4577d9eebbad22445c5c4191eb4308f"),
            FontPack("yozai", "悠哉字体", "随手写的，活泼", R.drawable.font_yozai, 15_605_374, LXGW + "yozai-font/releases/download/v0.868/Yozai-Regular.ttf",
                "25071998a0fe6a72f54c235e714986d259633e5ff670b1a2b5e264387f3316ac"),
            FontPack("xiaolai", "小赖字体", "孩子气的手写", R.drawable.font_xiaolai, 22_220_806, LXGW + "kose-font/releases/download/v3.126/Xiaolai-Regular.ttf",
                "e2f68daf0e72777a8cf58bc83de1b98634b251e537ddbfca24b0ae50d1802da2"),
        )
    }
}
