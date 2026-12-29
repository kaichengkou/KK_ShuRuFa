package com.kk.shurufa.ime

import android.content.Context
import com.kk.shurufa.rime.RimeBridge
import com.kk.shurufa.rime.RimeEngine
import java.io.File

/** 简繁: turns text over with the tables Rime deploys. While they are not there it stays as it is. */
internal object Opencc {
    fun simplified(context: Context, t: String) = turn(context, t, "t2s")
    fun traditional(context: Context, t: String) = turn(context, t, "s2t")

    private fun turn(context: Context, t: String, way: String): String {
        if (!RimeEngine.ready || t.isEmpty()) return t
        val config = File(RimeEngine.sharedDir(context), "opencc/$way.json")
        return if (config.isFile) runCatching { RimeBridge.t2s(t, config.absolutePath) }.getOrDefault(t) else t
    }
}
