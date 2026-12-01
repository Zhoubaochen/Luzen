package com.luzen

/**
 * 没有逐字时间戳，就按字数把整段音频摊到每句话上。
 * 中文口语语速基本均匀，按字数分配足够接近，听感就是“读到哪亮到哪”。
 */
object Lyrics {

    /** 按标点切成一行行：句号问号感叹号分号断句，长句再按逗号拆 */
    fun split(text: String): List<String> {
        val raw = text.trim()
        if (raw.isEmpty()) return emptyList()
        val bySentence = raw.split(Regex("(?<=[。！？!?；;])"))
        val lines = ArrayList<String>()
        for (seg in bySentence) {
            val s = seg.trim()
            if (s.isEmpty()) continue
            if (s.length <= 26) {
                lines.add(s)
            } else {
                // 太长的按逗号再拆，每行控制在 20 字上下
                var buf = StringBuilder()
                for (part in s.split(Regex("(?<=[，,、：:])"))) {
                    if (buf.isNotEmpty() && buf.length + part.length > 20) {
                        lines.add(buf.toString().trim())
                        buf = StringBuilder()
                    }
                    buf.append(part)
                }
                if (buf.isNotEmpty()) lines.add(buf.toString().trim())
            }
        }
        // 太碎的行（“嗯。”）并到上一行，避免一行一两个字跳动太频繁
        val merged = ArrayList<String>()
        for (l in lines) {
            if (merged.isNotEmpty() && (l.length <= 4 || merged.last().length <= 4 && l.length <= 8)) {
                merged[merged.size - 1] = merged.last() + l
            } else {
                merged.add(l)
            }
        }
        return if (merged.isEmpty()) listOf(raw) else merged
    }

    /** 每行的起始毫秒（按字数占比） */
    fun starts(lines: List<String>, totalMs: Int): List<Int> {
        if (lines.isEmpty() || totalMs <= 0) return emptyList()
        val weights = lines.map { it.length.coerceAtLeast(1).toFloat() }
        val sum = weights.sum()
        var acc = 0f
        val out = ArrayList<Int>(lines.size)
        for (w in weights) {
            out.add((acc / sum * totalMs).toInt())
            acc += w
        }
        return out
    }


    /**
     * 用真实分段音频时长替代"整段按字数平摊"：
     * 先把每段文字定位回整篇里的字符区间，再把字符偏移换算成时间。
     * 段内有停顿、段间有间隔时，高亮位置比纯字数更贴近实际。
     */
    fun startsWithSegments(
        lines: List<String>,
        fullText: String,
        segTexts: List<String>,
        segDurMs: List<Int>
    ): List<Int> {
        if (lines.isEmpty()) return emptyList()
        if (segTexts.isEmpty() || segTexts.size != segDurMs.size) {
            return starts(lines, segDurMs.sum())
        }
        val text = fullText
        // 每段文字在整篇里的字符区间
        val bounds = ArrayList<IntArray>(segTexts.size)
        var cursor = 0
        for (t in segTexts) {
            val body = t.trim()
            if (body.isEmpty()) {
                bounds.add(intArrayOf(cursor, cursor))
                continue
            }
            val at = text.indexOf(body, cursor)
            if (at < 0) {
                bounds.add(intArrayOf(cursor, cursor))
            } else {
                bounds.add(intArrayOf(at, at + body.length))
                cursor = at + body.length
            }
        }
        val segStart = IntArray(segTexts.size)
        var acc = 0
        for (i in segTexts.indices) {
            segStart[i] = acc
            acc += segDurMs[i].coerceAtLeast(1)
        }
        fun timeAt(offset: Int): Int {
            for (i in bounds.indices) {
                val (s, e) = bounds[i][0] to bounds[i][1]
                if (offset in s..e) {
                    val len = (e - s).coerceAtLeast(1)
                    return segStart[i] + ((offset - s).toFloat() / len * segDurMs[i]).toInt()
                }
                if (offset < s && i > 0) return segStart[i]
            }
            return acc
        }
        var searchFrom = 0
        val out = ArrayList<Int>(lines.size)
        for (line in lines) {
            val body = line.trim()
            val at = if (body.isEmpty()) -1 else text.indexOf(body, searchFrom)
            if (at >= 0) {
                searchFrom = at + body.length
                out.add(timeAt(at))
            } else {
                // 兜底：按已累计的字数占比
                val totalChars = lines.sumOf { it.length }.coerceAtLeast(1)
                val before = out.size.let { idx -> lines.take(idx).sumOf { it.length } }
                out.add((before.toFloat() / totalChars * acc).toInt())
            }
        }
        return out
    }

    fun indexAt(starts: List<Int>, pos: Int): Int {
        if (starts.isEmpty()) return -1
        for (i in starts.indices.reversed()) if (pos >= starts[i]) return i
        return 0
    }
}
