package com.luzen

/**
 * 精转前把整段录音按静音切开，逐句送模型。
 * 目的有两个：① 每句只算 1~3 秒，CPU 不会长时间满载，机身不烫；
 * ② 每句独立补标点，位置比整段拍脑袋对齐更准。
 */
object AudioSplit {

    private fun rms(samples: FloatArray, start: Int, count: Int): Float {
        var sum = 0.0
        var i = start
        val end = minOf(start + count, samples.size)
        while (i < end) {
            val v = samples[i]
            sum += v * v
            i++
        }
        return Math.sqrt(sum / maxOf(1, end - start)).toFloat()
    }

    fun bySilence(
        samples: FloatArray,
        sampleRate: Int,
        maxSegmentSec: Float = 20f,
        minSilenceSec: Float = 0.3f
    ): List<FloatArray> {
        if (samples.isEmpty()) return emptyList()
        val frame = sampleRate / 50 // 20 ms
        val minSilenceFrames = (minSilenceSec * 50).toInt()
        val maxLen = (sampleRate * maxSegmentSec).toInt()

        val out = ArrayList<FloatArray>()
        var segStart = 0
        var silenceRun = 0
        var lastSilenceStart = -1
        var i = 0

        while (i + frame <= samples.size) {
            val silent = rms(samples, i, frame) < 0.006f
            if (silent) {
                if (silenceRun == 0) lastSilenceStart = i
                silenceRun++
            } else {
                if (silenceRun >= minSilenceFrames && i - segStart > sampleRate * 1.5f && lastSilenceStart > segStart) {
                    out.add(samples.copyOfRange(segStart, lastSilenceStart))
                    segStart = i
                }
                silenceRun = 0
            }
            if (i - segStart > maxLen) {
                val cut = if (silenceRun > 0 && lastSilenceStart > segStart + sampleRate / 2) lastSilenceStart else i
                if (cut - segStart > sampleRate / 2) {
                    out.add(samples.copyOfRange(segStart, cut))
                    segStart = cut
                }
            }
            i += frame
        }
        if (samples.size - segStart > sampleRate / 3) {
            out.add(samples.copyOfRange(segStart, samples.size))
        }
        return if (out.isEmpty()) listOf(samples) else out
    }

    /**
     * 掐掉开头结尾的静音，前后各留 100ms 余量。
     * 不掐的话，一段话后面挂着的几秒安静会被模型当成语气词，转出「我。我。我。」这种东西，
     * 暂停时把待定音频收尾尤其容易撞上。
     */
    fun trimSilentEdges(samples: FloatArray, sampleRate: Int, threshold: Float = 0.006f): FloatArray {
        if (samples.size < sampleRate / 5) return samples
        val frame = sampleRate / 50
        val margin = sampleRate / 10
        var start = 0
        while (start + frame <= samples.size && rms(samples, start, frame) < threshold) start += frame
        start = (start - margin).coerceAtLeast(0)
        var end = samples.size
        while (end - frame > start && rms(samples, end - frame, frame) < threshold) end -= frame
        end = (end + margin).coerceAtMost(samples.size)
        if (end - start < sampleRate / 3) return samples
        return samples.copyOfRange(start, end)
    }

    /**
     * 峰值归一化：把最响的位置拉到 0.9，小音量录音也能被模型吃进去。
     * 只放大不衰减，且最多放 8 倍，免得把底噪也放大成噪声墙。
     */
    fun normalizePeak(samples: FloatArray): FloatArray {
        if (samples.isEmpty()) return samples
        var peak = 0f
        for (v in samples) {
            val a = kotlin.math.abs(v)
            if (a > peak) peak = a
        }
        if (peak < 0.02f) return samples          // 基本是静音，放大没意义
        if (peak >= 0.9f) return samples          // 已经够响
        val gain = (0.9f / peak).coerceAtMost(8f)
        val out = FloatArray(samples.size)
        for (i in samples.indices) out[i] = (samples[i] * gain).coerceIn(-1f, 1f)
        return out
    }

    /**
     * 把切得太碎的短句合并回 2.5~8 秒。
     * 按静音切句是为了逐句补标点，但切到 0.5 秒一句时模型只剩半句上下文，
     * 人名、地名、术语前后对不上，整段准确率反而掉。合并后再转，长句立刻稳一截。
     */
    fun mergeShort(
        segments: List<FloatArray>,
        sampleRate: Int,
        minSec: Float = 2.5f,
        maxSec: Float = 8f
    ): List<FloatArray> {
        if (segments.size <= 1) return segments
        val minLen = (sampleRate * minSec).toInt()
        val maxLen = (sampleRate * maxSec).toInt()

        val out = ArrayList<FloatArray>()
        var buf = FloatArray(0)
        for (seg in segments) {
            if (seg.isEmpty()) continue
            if (buf.isEmpty()) {
                buf = seg
            } else {
                val mergedLen = buf.size + seg.size
                if (mergedLen <= maxLen) {
                    buf = concat(buf, seg)
                } else {
                    out.add(buf)
                    buf = seg
                }
            }
            if (buf.size >= minLen) {
                out.add(buf)
                buf = FloatArray(0)
            }
        }
        if (buf.isNotEmpty()) {
            // 尾巴太短就并进上一段，避免一句“嗯”单独成段
            if (buf.size < sampleRate / 2 && out.isNotEmpty()) {
                out[out.size - 1] = concat(out[out.size - 1], buf)
            } else {
                out.add(buf)
            }
        }
        return if (out.isEmpty()) segments else out
    }

    private fun concat(a: FloatArray, b: FloatArray): FloatArray {
        val r = FloatArray(a.size + b.size)
        System.arraycopy(a, 0, r, 0, a.size)
        System.arraycopy(b, 0, r, a.size, b.size)
        return r
    }
}
