package com.kk.shurufa.rime

/** Five ASCII bytes per position. No coordinates or editor data cross JNI. */
internal class TouchPath {
    private var code = ""
    private var path = ""

    fun clear() { code = ""; path = "" }

    fun next(raw: String, letter: Char, near: Char?, other: Char?, costs: Int): String {
        if (raw.length >= 96 || letter !in 'a'..'z' || raw.any { it !in 'a'..'z' }) return ""
        val base = if (code.startsWith(raw)) path.take(raw.length * 5)
            else raw.map { it + "-A-A" }.joinToString("")
        fun edge(c: Char?, packed: Int) = if (c != null && c in 'a'..'z' && packed in 1..47)
            c.toString() + ('A' + (packed - 1)) else "-A"
        return base + letter + edge(near, costs and 255) + edge(other, (costs ushr 8) and 255)
    }

    fun forCode(raw: String) = if (raw == code) path else ""

    fun back(raw: String): String {
        if (raw != code || raw.isEmpty()) { clear(); return "" }
        code = code.dropLast(1)
        path = path.dropLast(5)
        return path
    }

    fun accept(raw: String, letter: Char, value: String) {
        if (value.length != (raw.length + 1) * 5) { clear(); return }
        code = raw + letter
        path = value
    }
}
