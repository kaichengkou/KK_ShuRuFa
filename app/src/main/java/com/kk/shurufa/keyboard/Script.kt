package com.kk.shurufa.keyboard

/**
 * A line as 小K plays it: the words, and the faces that go with them. In the source a face stands
 * in braces before the words it belongs to: "{happy}螺丝找着了。{hide}一直被我坐着。" A line without
 * any gets its faces from its marks and a few telling words, so a line an AI wrote is played too.
 */
internal class Script private constructor(val text: String, val cues: List<Cue>) {
    /** From character [at] on, the face [name] (one of [FACES]). */
    class Cue(val at: Int, val name: String)

    /** The face to make once [shown] characters are out. */
    fun faceAt(shown: Int): String? {
        var name: String? = null
        for (c in cues) { if (c.at >= maxOf(shown, 1)) break; name = c.name }
        return name
    }

    companion object {
        /** Every face a line can ask for, as 小K makes it. */
        val FACES: Map<String, Shark.Pose> = mapOf(
            "calm" to Shark.Pose(),
            "happy" to Shark.Pose(Shark.Face.HAPPY),
            "heart" to Shark.Pose(Shark.Face.HAPPY, blush = true, extra = Shark.Extra.HEART),
            "star" to Shark.Pose(Shark.Face.STAR),
            "smug" to Shark.Pose(Shark.Face.SMUG),
            "down" to Shark.Pose(Shark.Face.DOWN),
            "up" to Shark.Pose(Shark.Face.LOOKUP),
            "sad" to Shark.Pose(Shark.Face.SAD),
            "wow" to Shark.Pose(Shark.Face.SURPRISED, extra = Shark.Extra.BANG),
            "wink" to Shark.Pose(Shark.Face.WINK, wave = true),
            "wave" to Shark.Pose(Shark.Face.HAPPY, wave = true),
            "sing" to Shark.Pose(Shark.Face.SING, prop = Shark.Prop.NOTES),
            "yawn" to Shark.Pose(Shark.Face.YAWN),
            "shut" to Shark.Pose(Shark.Face.BLINK),
            "shy" to Shark.Pose(Shark.Face.PAT, blush = true),
            "hide" to Shark.Pose(Shark.Face.COVER),
            "cool" to Shark.Pose(Shark.Face.COOL, prop = Shark.Prop.SHADES),
            "sleep" to Shark.Pose(Shark.Face.SLEEP, extra = Shark.Extra.Z, phase = 1),
            "left" to Shark.Pose(look = -1),
            "right" to Shark.Pose(look = 1),
        )

        private val MARK = Regex("\\{([a-z]+)\\}")
        private val END = setOf('。', '！', '？', '!', '?', '\n')
        private val kept = object : LinkedHashMap<String, Script>(32, .75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, Script>) = size > 64
        }

        fun of(raw: String): Script = synchronized(kept) { kept.getOrPut(raw) { parse(raw) } }

        private fun parse(raw: String): Script {
            val out = StringBuilder()
            val cues = ArrayList<Cue>()
            var from = 0
            for (m in MARK.findAll(raw)) {
                out.append(raw, from, m.range.first)
                from = m.range.last + 1
                if (m.groupValues[1] in FACES) cues += Cue(out.length, m.groupValues[1])
            }
            out.append(raw, from, raw.length)
            val text = out.toString()
            return Script(text, cues.ifEmpty { read(text) })
        }

        /** Faces for a line nobody marked: one for each sentence. */
        private fun read(text: String): List<Cue> {
            val out = ArrayList<Cue>()
            var start = 0
            while (start < text.length) {
                var end = start
                while (end < text.length && text[end] !in END) end++
                while (end < text.length && text[end] in END) end++
                val s = text.substring(start, end)
                val face = when {
                    listOf("困", "眯", "睡", "哈欠", "呼……").any { it in s } -> "shut"
                    '？' in s || '?' in s -> "up"
                    listOf("糊", "没有我", "忘了", "破了", "沉了", "漏", "算了").any { it in s } -> "down"
                    '！' in s || '!' in s -> "star"
                    '♪' in s || "啦——" in s || "哼" in s -> "sing"
                    listOf("开心", "高兴", "喜欢", "好听", "笑", "轻", "暖").any { it in s } -> "happy"
                    s.startsWith("……") || s.startsWith("嗯……") -> "down"
                    "偷偷" in s || "秘密" in s || "嘿" in s -> "smug"
                    else -> "calm"
                }
                if (out.lastOrNull()?.name != face) out += Cue(start, face)
                start = end
            }
            return out
        }
    }
}

/** How a line is said: aloud to you, low to itself, half asleep, brightly, or hummed. */
enum class Manner { PLAIN, LOW, DROWSY, BRIGHT, HUM }

/**
 * When each character of a line comes out. Nobody talks at one speed: quicker through a word, a
 * breath at a comma, a longer one where the sentence ends, and the dots of a …… one at a time.
 */
internal object Cadence {
    /** A plain character, with no voice to wait for (ms). */
    const val STEP = 54f

    /** How long [ch] stays the last one out. */
    fun rest(ch: Char, step: Float): Float = when (ch) {
        '，', '、', ',', '；', ';', '：', ':' -> step + 150f
        '。', '.' -> step + 260f
        '！', '？', '!', '?' -> step + 290f
        '…' -> step + 130f
        '—' -> step + 60f
        '～', '~' -> step + 90f
        '\n' -> 0f
        else -> if (ch.code < 0x250 || ch in 'а'..'я') step * .5f else step
    }

    /** The moment each character shows, the first at 0. */
    fun times(text: CharSequence, step: Float = STEP): LongArray {
        val out = LongArray(text.length)
        var t = 0f
        for (i in text.indices) { out[i] = t.toLong(); t += rest(text[i], step) }
        return out
    }

    /** How long the whole line takes to come out, its last breath not counted. */
    fun length(text: CharSequence, step: Float = STEP): Long = times(text, step).lastOrNull()?.plus(step.toLong()) ?: 0L
}
