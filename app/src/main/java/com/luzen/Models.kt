package com.luzen

import android.content.Context
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

enum class ModelKind { STREAMING_ZIPFORMER, OFFLINE_PARAFORMER, OFFLINE_SENSEVOICE }

/**
 * 模型清单。全部来自 k2-fsa/sherpa-onnx 官方发布页，下载后完全离线运行。
 */
data class ModelSpec(
    val id: String,
    val titleZh: String,
    val subtitleZh: String,
    val archiveUrl: String,
    val archiveBytes: Long,
    val requiredFiles: List<String>,
    val kind: ModelKind
) {
    val approxMb: Int get() = (archiveBytes / 1024 / 1024).toInt()
    val title: String get() = L.s(titleZh)
    val subtitle: String get() = L.s(subtitleZh)
}

object Models {
    private const val BASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/"

    /** 实时听写（流式 Zipformer，边说边出字） */
    val streaming = ModelSpec(
        id = "asr-stream-zh",
        titleZh = "实时引擎 · 中文",
        subtitleZh = "Zipformer INT8 · 边说边出字 · 127 MB",
        archiveUrl = BASE + "sherpa-onnx-streaming-zipformer-zh-int8-2025-06-30.tar.bz2",
        archiveBytes = 132634597L,
        requiredFiles = listOf("encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx", "tokens.txt"),
        kind = ModelKind.STREAMING_ZIPFORMER
    )

    /** 精转（SenseVoice small，中文更稳，自带标点与数字规范化） */
    val senseVoice = ModelSpec(
        id = "asr-sense-zh",
        titleZh = "精转引擎 · 中文增强",
        subtitleZh = "SenseVoice INT8 · 中文更准 · 155 MB",
        archiveUrl = BASE + "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2",
        archiveBytes = 163002883L,
        requiredFiles = listOf("model.int8.onnx", "tokens.txt"),
        kind = ModelKind.OFFLINE_SENSEVOICE
    )

    /** 精转（离线 Paraformer-small） */
    val paraformer = ModelSpec(
        id = "asr-off-zh",
        titleZh = "精转引擎 · 中文标准",
        subtitleZh = "Paraformer INT8 · 分句重算 · 217 MB",
        archiveUrl = BASE + "sherpa-onnx-paraformer-zh-int8-2025-10-07.tar.bz2",
        archiveBytes = 228262632L,
        requiredFiles = listOf("model.int8.onnx", "tokens.txt"),
        kind = ModelKind.OFFLINE_PARAFORMER
    )

    val all = listOf(streaming, senseVoice, paraformer)

    /** 精转候选：中文增强优先，没装再退回标准版 */
    fun offlineModels() = listOf(senseVoice, paraformer)
}

object ModelRepo {

    fun dirOf(spec: ModelSpec): File = File(App.instance.filesDir, "models/${spec.id}")

    fun isInstalled(spec: ModelSpec): Boolean {
        val dir = dirOf(spec)
        return spec.requiredFiles.all { File(dir, it).let { f -> f.isFile && f.length() > 0 } }
    }

    fun installedSizeMb(spec: ModelSpec): Long {
        val dir = dirOf(spec)
        if (!dir.exists()) return 0
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } / 1024 / 1024
    }

    fun delete(spec: ModelSpec) {
        dirOf(spec).deleteRecursively()
    }

    /** 第一个已安装的流式模型 */
    fun installedStreaming(): ModelSpec? = Models.all.firstOrNull { it.kind == ModelKind.STREAMING_ZIPFORMER && isInstalled(it) }

    /** 精转优先：用户指定 → SenseVoice → Paraformer */
    fun installedOffline(): ModelSpec? {
        val preferred = Prefs.preferredOfflineModel?.let { id -> Models.offlineModels().firstOrNull { it.id == id } }
        if (preferred != null && isInstalled(preferred)) return preferred
        return Models.offlineModels().firstOrNull { isInstalled(it) }
    }

    /**
     * 下载并解包到 filesDir/models/<id>。
     * @param onProgress (已下载字节, 总字节)
     * @param onStage 当前阶段提示
     */
    fun download(
        context: Context,
        spec: ModelSpec,
        onProgress: (Long, Long) -> Unit,
        onStage: (String) -> Unit
    ) {
        val target = dirOf(spec)
        val cache = File(context.cacheDir, "${spec.id}.tar.bz2")
        if (cache.exists()) cache.delete()

        onStage(L.s("正在连接模型仓库…"))
        val conn = (URL(spec.archiveUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "ShengJian/1.0 (Android offline dictation)")
        }
        conn.connect()
        if (conn.responseCode !in 200..299) {
            throw IOExceptionWithCode("HTTP ${conn.responseCode}")
        }
        val total = if (conn.contentLengthLong > 0) conn.contentLengthLong else spec.archiveBytes
        conn.inputStream.use { input ->
            FileOutputStream(cache).use { out ->
                val buf = ByteArray(256 * 1024)
                var downloaded = 0L
                var lastReport = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    downloaded += n
                    if (downloaded - lastReport > 512 * 1024) {
                        lastReport = downloaded
                        onProgress(downloaded, total)
                    }
                }
                out.flush()
                onProgress(downloaded, total)
            }
        }
        conn.disconnect()

        if (cache.length() < spec.archiveBytes / 2) {
            cache.delete()
            throw IOExceptionWithCode(L.s("下载不完整，请重试"))
        }

        onStage(L.s("正在解包模型…"))
        target.mkdirs()
        extractTarBz2(cache, target)
        cache.delete()

        if (!isInstalled(spec)) throw IOExceptionWithCode(L.s("解包失败，缺少必要模型文件"))
        onStage(L.s("已完成"))
    }

    /** 从用户选的 .tar.bz2 文件导入，自动识别是哪个模型 */
    fun importArchive(context: Context, uri: android.net.Uri): ModelSpec {
        val tmp = File(context.cacheDir, "import_tmp")
        tmp.deleteRecursively()
        tmp.mkdirs()
        context.contentResolver.openInputStream(uri)?.use { input ->
            extractTarBz2(input, tmp)
        } ?: throw IOExceptionWithCode(L.s("无法读取该文件"))

        val name = runCatching {
            context.contentResolver.query(
                uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull().orEmpty().ifBlank { uri.lastPathSegment.orEmpty() }.lowercase()

        val matched = Models.all.filter { spec -> spec.requiredFiles.all { File(tmp, it).isFile } }
        if (matched.isEmpty()) {
            tmp.deleteRecursively()
            throw IOExceptionWithCode(L.s("这个压缩包里没有找到模型文件"))
        }
        // 精转的两个模型需要文件同名（model.int8.onnx + tokens.txt），光看内容是分不开的，
        // 先按压缩包文件名判断，再退回目录里的线索。
        val spec = matched.firstOrNull { s ->
            when {
                s.kind == ModelKind.OFFLINE_SENSEVOICE -> name.contains("sense")
                s.kind == ModelKind.OFFLINE_PARAFORMER -> name.contains("paraformer")
                s.kind == ModelKind.STREAMING_ZIPFORMER -> name.contains("streaming") || name.contains("zipformer")
                else -> false
            }
        }
            ?: matched.firstOrNull { it.kind == ModelKind.STREAMING_ZIPFORMER }
            ?: matched.firstOrNull { it.kind == ModelKind.OFFLINE_SENSEVOICE && tmp.walkTopDown().any { f -> f.name.contains("sense", true) } }
            ?: matched.first()
        val dest = dirOf(spec)
        dest.deleteRecursively()
        dest.mkdirs()
        spec.requiredFiles.forEach { name ->
            File(tmp, name).copyTo(File(dest, name), overwrite = true)
        }
        tmp.deleteRecursively()
        return spec
    }

    private fun extractTarBz2(file: File, target: File) {
        file.inputStream().use { extractTarBz2(it, target) }
    }

    private fun extractTarBz2(input: InputStream, target: File) {
        TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(input), true)).use { tar ->
            var entry = tar.nextEntry
            while (entry != null) {
                val name = entry.name.removePrefix("./")
                if (!entry.isDirectory) {
                    // 只保留运行需要的文件，跳过测试音频 / 说明文档 / 导出脚本
                    val payload = name.substringAfter('/', "")
                    if (payload.isNotEmpty() &&
                        !payload.startsWith("test_wavs/") &&
                        !payload.endsWith(".md") &&
                        !payload.endsWith(".py") &&
                        !payload.endsWith(".yaml") &&
                        !payload.endsWith(".mvn")
                    ) {
                        val out = File(target, payload)
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { fos ->
                            val buf = ByteArray(256 * 1024)
                            var n = tar.read(buf)
                            while (n > 0) {
                                fos.write(buf, 0, n)
                                n = tar.read(buf)
                            }
                        }
                    }
                }
                entry = tar.nextEntry
            }
        }
    }
}

class IOExceptionWithCode(message: String) : Exception(message)
