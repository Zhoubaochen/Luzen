package com.luzen

import java.io.File
import java.io.RandomAccessFile

/**
 * 分段音频落盘：16k 单声道 PCM16 的 WAV，直接当普通文件读写。
 * 一段音频存下来，用户以后想重转就重转；不想要就删。
 */
object SegmentStore {

    private const val HEADER = 44

    fun sessionDir(root: File, id: String): File {
        val dir = File(root, "segments/$id")
        dir.mkdirs()
        return dir
    }

    fun dirOf(root: File, relative: String): File = File(root, relative)

    fun writeWav(file: File, samples: FloatArray) {
        file.parentFile?.mkdirs()
        val dataBytes = samples.size * 2
        RandomAccessFile(file, "rw").use { raf ->
            raf.setLength(0)
            val header = ByteArray(HEADER)
            fun putString(offset: Int, s: String) {
                s.toByteArray(Charsets.US_ASCII).copyInto(header, offset)
            }
            fun putInt(offset: Int, v: Int) {
                header[offset] = (v and 0xFF).toByte()
                header[offset + 1] = ((v shr 8) and 0xFF).toByte()
                header[offset + 2] = ((v shr 16) and 0xFF).toByte()
                header[offset + 3] = ((v shr 24) and 0xFF).toByte()
            }
            fun putShort(offset: Int, v: Int) {
                header[offset] = (v and 0xFF).toByte()
                header[offset + 1] = ((v shr 8) and 0xFF).toByte()
            }
            putString(0, "RIFF")
            putInt(4, 36 + dataBytes)
            putString(8, "WAVE")
            putString(12, "fmt ")
            putInt(16, 16)
            putShort(20, 1)          // PCM
            putShort(22, 1)          // 单声道
            putInt(24, 16000)        // 采样率
            putInt(28, 16000 * 2)    // 字节率
            putShort(32, 2)          // 块对齐
            putShort(34, 16)         // 位深
            putString(36, "data")
            putInt(40, dataBytes)

            raf.write(header)
            val buf = ByteArray(samples.size * 2)
            var i = 0
            for (s in samples) {
                val v = (s.coerceIn(-1f, 1f) * 32767f).toInt()
                buf[i++] = (v and 0xFF).toByte()
                buf[i++] = ((v shr 8) and 0xFF).toByte()
            }
            raf.write(buf)
        }
    }

    fun readWavSamples(file: File): FloatArray {
        if (!file.isFile) return FloatArray(0)
        RandomAccessFile(file, "r").use { raf ->
            val size = ((raf.length() - HEADER) / 2).toInt().coerceAtLeast(0)
            raf.seek(HEADER.toLong())
            val buf = ByteArray(size * 2)
            raf.readFully(buf)
            val out = FloatArray(size)
            var i = 0
            for (k in 0 until size) {
                val lo = buf[i++].toInt() and 0xFF
                val hi = buf[i++].toInt()
                out[k] = (((hi shl 8) or lo).toShort() / 32768f)
            }
            return out
        }
    }

    fun durationSec(file: File): Int {
        if (!file.isFile) return 0
        return (((file.length() - HEADER) / 2) / 16000).toInt().coerceAtLeast(0)
    }

    fun deleteDir(root: File, relative: String) {
        if (relative.isBlank()) return
        runCatching { File(root, relative).deleteRecursively() }
    }

    fun root(root: File): File = File(root, "segments")

    /** 所有留存过分段音频的场次 */
    fun sessions(root: File): List<File> =
        root(root).listFiles { f -> f.isDirectory }?.sortedByDescending { it.name } ?: emptyList()

    fun sizeMb(dir: File): Long {
        val bytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        return bytes / (1024 * 1024)
    }

    fun listWavs(dir: File): List<File> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".wav") }?.sortedBy { it.name } ?: emptyList()

    /**
     * 把某一场的 wav 复制到系统「下载」目录，方便用文件管理器/数据线取出来。
     * Android 10+ 走 MediaStore（不需要存储权限）；更老的版本写入 App 外部私有目录，
     * 那里文件管理器同样看得到，只是带 Android/data 前缀。
     */
    fun exportSession(context: android.content.Context, dir: File): Int {
        val files = listWavs(dir)
        if (files.isEmpty()) return 0
        val folder = "声笺音频/" + stamp(dir.name)
        var ok = 0
        files.forEach { f ->
            val target = f.name
            try {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.Downloads.DISPLAY_NAME, target)
                        put(android.provider.MediaStore.Downloads.MIME_TYPE, "audio/wav")
                        put(android.provider.MediaStore.Downloads.RELATIVE_PATH, "Download/$folder")
                        put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = context.contentResolver.insert(
                        android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                    ) ?: return@forEach
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        f.inputStream().use { it.copyTo(out) }
                    }
                    values.clear()
                    values.put(android.provider.MediaStore.Downloads.IS_PENDING, 0)
                    context.contentResolver.update(uri, values, null, null)
                    ok++
                } else {
                    val outDir = File(context.getExternalFilesDir(null), folder)
                    outDir.mkdirs()
                    f.copyTo(File(outDir, target), overwrite = true)
                    ok++
                }
            } catch (t: Throwable) {
                // 单个失败不影响其它段
            }
        }
        return ok
    }

    private fun stamp(id: String): String {
        val ms = id.toLongOrNull() ?: return id
        return java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.CHINA).format(java.util.Date(ms))
    }

    /** 给人看的路径说明 */
    fun exportHint(): String =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q)
            "手机文件管理器的「下载/Download」里，子目录 声笺音频"
        else "手机文件管理器的 Android/data/com.luzen/files 里"
}
