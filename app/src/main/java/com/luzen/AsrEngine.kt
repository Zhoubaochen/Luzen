package com.luzen

import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File

/**
 * sherpa-onnx 的薄封装。所有推理都在本机 CPU 上跑，没有任何网络请求。
 * 只允许在同一个工作线程里调用（MainActivity 的 singleThreadExecutor）。
 */
object AsrEngine {

    private var online: OnlineRecognizer? = null
    private var onlineDir: String = ""

    /** 最近一次加载/推理失败的原始错误，用于界面展示和排查 */
    @Volatile
    var lastError: String = ""
        private set
    private var stream: OnlineStream? = null

    private var offline: OfflineRecognizer? = null
    private var offlineDir: String = ""

    fun isStreamingReady() = online != null

    /** 诊断计数：收到多少块、触发多少次 decode、最近一次结果字数、流重建失败次数 */
    @Volatile var debugChunks: Int = 0
    @Volatile var debugDecodes: Int = 0
    @Volatile var debugTextLen: Int = 0
    @Volatile var debugStreamFails: Int = 0

    fun resetDebug() { debugChunks = 0; debugDecodes = 0; debugTextLen = 0; debugStreamFails = 0 }

    fun isOfflineReady() = offline != null

    /**
     * 流式解码线程数。2 线程在低端机上跑不满实时（100ms 音频要 150ms 才解完，
     * 队列越积越长，界面看起来就是“一个字都不出”），按核数给到 3~4。
     */
    fun streamingThreads(): Int {
        val cores = Runtime.getRuntime().availableProcessors()
        return (cores / 2).coerceIn(2, 4)
    }

    fun loadStreaming(spec: ModelSpec): Boolean {
        val dir = ModelRepo.dirOf(spec)
        if (online != null && onlineDir == dir.absolutePath) return true
        releaseStreaming()
        return try {
            val config = OnlineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = File(dir, "encoder.int8.onnx").absolutePath,
                        decoder = File(dir, "decoder.onnx").absolutePath,
                        joiner = File(dir, "joiner.int8.onnx").absolutePath
                    ),
                    tokens = File(dir, "tokens.txt").absolutePath,
                    numThreads = streamingThreads(),
                    provider = "cpu",
                    modelType = "zipformer2"
                ),
                enableEndpoint = true,
                endpointConfig = EndpointConfig(
                    rule1 = EndpointRule(false, 2.4f, 0f),
                    rule2 = EndpointRule(true, 1.2f, 0f),
                    rule3 = EndpointRule(false, 0f, 20f)
                ),
                decodingMethod = "greedy_search"
            )

            online = OnlineRecognizer(null, config)
            onlineDir = dir.absolutePath
            true
        } catch (t: Throwable) {
            lastError = describe(t)
            online = null
            onlineDir = ""
            false
        }
    }

    fun startUtterance(): Boolean {
        try { stream?.release() } catch (ignored: Throwable) { }
        stream = try {
            online?.createStream()
        } catch (t: Throwable) {
            lastError = describe(t)
            null
        }
        return stream != null
    }

    fun hasStream(): Boolean = stream != null

    /** 送入一段 16k 单声道 float 采样，返回当前整段是否是语音端点。 */
    fun accept(chunk: FloatArray): Boolean {
        val rec = online ?: return false
        // 流可能因为一次失败的 reset 变成 null；这里自愈重建，否则会整段录音一直沉默
        var s = stream
        if (s == null) {
            debugStreamFails += 1
            s = try { rec.createStream() } catch (t: Throwable) {
                lastError = describe(t)
                null
            }
            stream = s
            if (s == null) return false
        }
        s.acceptWaveform(chunk, 16000)
        debugChunks += 1
        while (rec.isReady(s)) { rec.decode(s); debugDecodes += 1 }
        return rec.isEndpoint(s)
    }

    fun partialText(): String {
        val s = stream ?: return ""
        val rec = online ?: return ""
        return try {
            val t = rec.getResult(s).text
            debugTextLen = t.length
            t
        } catch (t: Throwable) {
            lastError = describe(t)
            ""
        }
    }

    /**
     * 断句后重建流。返回是否成功——失败必须让调用方知道，
     * 否则后面的音频全喂给 null，界面看起来就是“录了半天一个字都没有”。
     */
    fun resetStream(): Boolean {
        val old = stream
        stream = null
        try { old?.release() } catch (ignored: Throwable) { }
        val rec = online ?: return false
        return try {
            val s = rec.createStream()
            stream = s
            s != null
        } catch (t: Throwable) {
            lastError = describe(t)
            debugStreamFails += 1
            false
        }
    }

    fun loadOffline(spec: ModelSpec): Boolean {
        val dir = ModelRepo.dirOf(spec)
        if (offline != null && offlineDir == dir.absolutePath) return true
        releaseOffline()
        return try {
            val modelConfig = if (spec.kind == ModelKind.OFFLINE_SENSEVOICE) {
                OfflineModelConfig(
                    senseVoice = OfflineSenseVoiceModelConfig(
                        model = File(dir, "model.int8.onnx").absolutePath,
                        // 固定中文：auto 在中英混说时会偶发跳到日/韩，识别结果直接崩
                        language = "zh",
                        useInverseTextNormalization = true
                    ),
                    tokens = File(dir, "tokens.txt").absolutePath,
                    numThreads = 2,
                    provider = "cpu",
                    modelType = "sense_voice"
                )
            } else {
                OfflineModelConfig(
                    paraformer = OfflineParaformerModelConfig(
                        model = File(dir, "model.int8.onnx").absolutePath
                    ),
                    tokens = File(dir, "tokens.txt").absolutePath,
                    numThreads = 2,
                    provider = "cpu",
                    modelType = "paraformer"
                )
            }
            val config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                modelConfig = modelConfig,
                decodingMethod = "greedy_search"
            )
            offline = OfflineRecognizer(null, config)
            offlineDir = dir.absolutePath
            true
        } catch (t: Throwable) {
            lastError = describe(t)
            offline = null
            offlineDir = ""
            false
        }
    }

    /** 整段高精度转写；未加载离线模型时返回 null。加锁：实时字幕与手动精转会同时进来 */
    @Synchronized
    fun transcribeOffline(samples: FloatArray): String? {
        val rec = offline ?: return null
        return try {
            val s = rec.createStream()
            s.acceptWaveform(samples, 16000)
            rec.decode(s)
            val text = rec.getResult(s).text
            s.release()
            text
        } catch (t: Throwable) {
            lastError = describe(t)
            null
        }
    }

    private fun describe(t: Throwable): String {
        val msg = t.message?.take(180) ?: ""
        return t.javaClass.simpleName + (if (msg.isNotBlank()) "：$msg" else "")
    }

    fun releaseStreaming() {
        stream?.release()
        stream = null
        online?.release()
        online = null
        onlineDir = ""
    }

    fun releaseOffline() {
        offline?.release()
        offline = null
        offlineDir = ""
    }

    fun releaseAll() {
        releaseStreaming()
        releaseOffline()
    }
}
