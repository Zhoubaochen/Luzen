package com.luzen

/**
 * 纯本地规则的后处理：口水词、断句、收尾标点。
 * 不做任何“AI 润色”，避免改变你原本说的话。
 */
object TextPost {

    private const val SEPARATORS = "，,。.！!？?、；;：: \n\t"

    private val HARD_FILLERS = setOf('呃', '诶', '唔', '额') // 基本不会被当作实词

    private fun isSep(c: Char): Boolean = c in SEPARATORS

    /** 去掉夹在停顿处的“嗯 / 呃 / 诶 / 唔 / 额” */
    fun stripFillers(text: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c in HARD_FILLERS) {
                var j = i
                while (j < text.length && text[j] in HARD_FILLERS) j++
                i = j
                continue
            }
            if (c == '嗯') {
                var j = i
                while (j < text.length && text[j] == '嗯') j++
                val prevSep = sb.isEmpty() || isSep(sb.last())
                val nextSep = j >= text.length || isSep(text[j])
                // “嗯”也可能是在回答“行/好”，只在停顿处或句首才当作口水词
                if (prevSep && nextSep) {
                    i = j
                    continue
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString().replace("，，", "，").replace("，。", "。")
    }

    /** 合并重复标点、清掉多余空格 */
    fun tidy(text: String): String {
        var s = text.replace(Regex("[，,。.！!？?、；;：:]{2,}"), "。")
        s = s.replace(Regex("\\s{2,}"), " ")
        s = s.replace(Regex("^[，,。.！!？?、；;：:\\s]+"), "")
        s = s.replace(Regex("[，,、；;：:]+\$"), "")
        return s.trim()
    }

    private fun endsWithSentence(s: String): Boolean {
        if (s.isEmpty()) return false
        return s.last() in "。！？!?…"
    }

    /** 一句说完时补上句末标点 */
    fun finishSegment(text: String, punctuate: Boolean): String {
        var s = tidy(text)
        if (s.isEmpty()) return ""
        if (!punctuate) return s
        s = s.replace(Regex("[，,、；;：:]+\$"), "")
        if (!endsWithSentence(s)) s = "$s。"
        return s
    }

    /**
     * 高精度整段转写结果没有标点，用音频停顿来做断句：
     * 停顿超过 0.8 秒的位置补句号，0.4~0.8 秒补逗号（同一段内最多每 4 个字一次）。
     */
    fun punctuateByPauses(text: String, samples: FloatArray, sampleRate: Int): String {
        var s = tidy(text)
        if (s.isEmpty()) return s
        // SenseVoice 这类模型本身就带标点，直接收尾即可，避免重复加标点
        if (s.contains('。') || s.count { it in "，、；" } >= 2) return finishSegment(s, true)
        if (samples.isEmpty()) return finishSegment(s, true)

        val frame = sampleRate / 50 // 20 ms
        val gapTimes = mutableListOf<Float>()
        var speechStarted = false
        var silenceFrames = 0
        var idx = 0
        while (idx + frame <= samples.size) {
            var sum = 0.0
            for (k in idx until idx + frame) sum += samples[k] * samples[k]
            val rms = Math.sqrt(sum / frame)
            if (rms < 0.004f) {
                silenceFrames++
            } else {
                if (speechStarted && silenceFrames * 20 >= 400) {
                    gapTimes.add((idx.toFloat()) / sampleRate)
                }
                speechStarted = true
                silenceFrames = 0
            }
            idx += frame
        }
        if (gapTimes.isEmpty()) return finishSegment(s, true)

        val totalSec = samples.size.toFloat() / sampleRate
        val marks = StringBuilder(s)
        val insertAt = mutableMapOf<Int, Char>()
        var lastPos = 0
        gapTimes.forEach { t ->
            val ratio = (t / totalSec).coerceIn(0f, 1f)
            val pos = (ratio * s.length).toInt()
            if (pos in 1 until s.length) {
                val ch = marks[pos - 1]
                if (ch !in SEPARATORS && ch !in "。！？!?…") {
                    insertAt[pos] = if (pos - lastPos >= 4) '。' else '，'
                    lastPos = pos
                }
            }
        }
        val out = StringBuilder()
        for (i in marks.indices) {
            out.append(marks[i])
            insertAt[i + 1]?.let { out.append(it) }
        }
        return finishSegment(out.toString().replace("。，", "。").replace("，，", "，"), true)
    }

    private fun lastInsert(map: Map<Int, Char>): Int = map.keys.maxOrNull() ?: 0

    /** 英文句子首字母大写（中英混排时保持中文不动） */
    fun capitalizeLatin(text: String): String {
        if (text.none { it.isLetter() && it.code < 128 }) return text
        val sb = StringBuilder()
        var newSentence = true
        for (c in text) {
            if (newSentence && c.isLetter() && c.code < 128) {
                sb.append(c.uppercaseChar())
                newSentence = false
            } else {
                sb.append(c)
                if (c in "。！？.!?\n") newSentence = true
                else if (c.isLetterOrDigit()) newSentence = false
            }
        }
        return sb.toString()
    }
}
