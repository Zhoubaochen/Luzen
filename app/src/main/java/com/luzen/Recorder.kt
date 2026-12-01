package com.luzen

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder

/**
 * 16 kHz / 单声道 / PCM16 采集，切成 100 ms 的 float 块喂给识别器。
 */
class Recorder(
    private val onChunk: (FloatArray) -> Unit,
    private val onLevel: (Float) -> Unit
) {
    private var record: AudioRecord? = null
    private var thread: Thread? = null

    @Volatile
    private var running = false

    val sampleRate = 16000

    companion object {
        /** 上一次启动失败的原因，供界面展示 */
        @Volatile
        var lastError: String = ""
    }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running) return true
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return false
        val chunkSamples = sampleRate / 10 // 100 ms
        val bufferSize = maxOf(minBuf * 2, chunkSamples * 2 * 8)
        // 不同厂商对 VOICE_RECOGNITION 的支持差别很大（有的直接返回 -1 或不出数据），
        // 依次回退到 MIC、DEFAULT，只要有一个能初始化成功就用它。
        // 顺序很关键：VOICE_RECOGNITION 在不少机型上会开远场抑制/降噪，增益压得很低，
        // 用户必须贴到嘴边才有声音。所以先试未处理的 MIC，不行再回退。
        val sources = intArrayOf(
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.DEFAULT
        )
        var rec: AudioRecord? = null
        Recorder.lastError = ""
        for (src in sources) {
            val r = try {
                AudioRecord(
                    src, sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
            } catch (t: Throwable) {
                Recorder.lastError = "source=$src " + (t.message ?: t.javaClass.simpleName)
                null
            }
            if (r != null && r.state == AudioRecord.STATE_INITIALIZED) {
                rec = r
                break
            }
            try { r?.release() } catch (ignored: Throwable) { }
        }
        val recordNow = rec ?: run {
            if (Recorder.lastError.isBlank()) Recorder.lastError = "AudioRecord 初始化失败（所有音源都不可用）"
            return false
        }
        record = recordNow
        running = true
        recordNow.startRecording()
        thread = Thread({
            val shortBuf = ShortArray(chunkSamples)
            while (running) {
                val n = try {
                    recordNow.read(shortBuf, 0, shortBuf.size)
                } catch (t: Throwable) {
                    break
                }
                if (n > 0) {
                    val floats = FloatArray(n)
                    var sum = 0.0
                    for (i in 0 until n) {
                        val raw = shortBuf[i] / 32768f
                        // 软限幅放大：小音量抬约 +9dB，大声时温和压缩，不硬削顶。
                        // 手机离嘴二三十厘米时原始峰值往往只有 0.02~0.05，直接喂给模型会当噪声丢掉。
                        val v = Math.tanh((raw * 3.0).toDouble()).toFloat()
                        floats[i] = v
                        sum += (v * v).toDouble()
                    }
                    val rms = Math.sqrt(sum / n).toFloat()
                    onLevel((rms * 6f).coerceIn(0f, 1f))
                    onChunk(floats)
                } else if (n < 0) {
                    break
                }
            }
        }, "luzen-recorder").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
        return true
    }

    fun stop() {
        running = false
        try {
            thread?.join(600)
        } catch (ignored: InterruptedException) {
        }
        thread = null
        record?.let {
            try {
                if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) it.stop()
            } catch (ignored: Throwable) {
            }
            it.release()
        }
        record = null
        onLevel(0f)
    }
}
