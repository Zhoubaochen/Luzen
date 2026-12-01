package com.luzen

import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.RandomAccessFile

/**
 * 分段音频播放器：按顺序播若干个 wav，进度按「整条累计时长」算，
 * 所以拖动进度条时可以先算该跳到哪个文件的第几毫秒。
 *
 * 时长不靠 MediaPlayer 一个个 prepare（多段时很慢），
 * 直接读 wav 头里的 data 大小推出来，瞬间就能拿到总长。
 */
class SegmentPlayer {

    private val files = ArrayList<File>()
    private val starts = ArrayList<Int>()   // 每个文件在整条里的起始毫秒
    private val durs = ArrayList<Int>()
    private var totalMs = 0
    private var idx = -1
    private var fromMs = 0                    // 本次 play 在文件内的起点
    private var mp: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())

    /** 位置、总长、是否正在播 */
    var onTick: ((Int, Int, Boolean) -> Unit)? = null

    var playing = false
        private set

    val duration: Int get() = totalMs
    val hasAudio: Boolean get() = files.isNotEmpty()

    private val ticker = object : Runnable {
        override fun run() {
            if (!playing) return
            mp?.let { p ->
                val pos = try { p.currentPosition } catch (t: Throwable) { 0 }
                val abs = (starts.getOrNull(idx) ?: 0) + pos
                onTick?.invoke(abs, totalMs, true)
            }
            handler.postDelayed(this, 200)
        }
    }

    /** 换一组音频。列表为空则返回 false */
    fun setFiles(list: List<File>): Boolean {
        reset()
        files.clear(); starts.clear(); durs.clear(); totalMs = 0
        for (f in list) {
            if (!f.exists() || f.length() < 44) continue
            val ms = wavDurationMs(f)
            if (ms <= 0) continue
            starts.add(totalMs)
            durs.add(ms)
            files.add(f)
            totalMs += ms
        }
        return files.isNotEmpty()
    }

    fun toggle() {
        if (playing) pause() else playAt(lastPos)
    }

    private var lastPos = 0

    fun playAt(ms: Int) {
        if (files.isEmpty()) return
        val target = ms.coerceIn(0, maxOf(0, totalMs - 1))
        val i = indexFor(target)
        if (i < 0) return
        val inFile = target - starts[i]
        if (playing && i == idx && inFile >= 0 && inFile <= 2000 && mp != null) {
            try { mp!!.seekTo(inFile) } catch (t: Throwable) { }
            return
        }
        releasePlayer()
        idx = i
        fromMs = inFile
        lastPos = target
        val p = MediaPlayer()
        mp = p
        try {
            p.setDataSource(files[i].absolutePath)
            p.setOnCompletionListener {
                if (i + 1 < files.size) {
                    startFile(i + 1, 0)
                } else {
                    stopInternal()
                    onTick?.invoke(totalMs, totalMs, false)
                }
            }
            p.setOnPreparedListener { pl ->
                if (fromMs > 0) try { pl.seekTo(fromMs) } catch (t: Throwable) { }
                playing = true
                try { pl.start() } catch (t: Throwable) { }
                handler.removeCallbacks(ticker)
                handler.post(ticker)
                onTick?.invoke(lastPos, totalMs, true)
            }
            p.setOnErrorListener { _, _, _ -> stopInternal(); true }
            p.prepareAsync()
        } catch (t: Throwable) {
            stopInternal()
        }
    }

    private fun startFile(i: Int, offset: Int) {
        if (i >= files.size) { stopInternal(); return }
        releasePlayer()
        idx = i
        fromMs = offset
        lastPos = starts[i] + offset
        val p = MediaPlayer()
        mp = p
        try {
            p.setDataSource(files[i].absolutePath)
            p.setOnCompletionListener {
                if (i + 1 < files.size) startFile(i + 1, 0) else {
                    stopInternal()
                    onTick?.invoke(totalMs, totalMs, false)
                }
            }
            p.setOnPreparedListener { pl ->
                if (offset > 0) try { pl.seekTo(offset) } catch (t: Throwable) { }
                playing = true
                try { pl.start() } catch (t: Throwable) { }
                handler.removeCallbacks(ticker)
                handler.post(ticker)
                onTick?.invoke(lastPos, totalMs, true)
            }
            p.setOnErrorListener { _, _, _ -> stopInternal(); true }
            p.prepareAsync()
        } catch (t: Throwable) {
            stopInternal()
        }
    }

    fun pause() {
        if (!playing) return
        try { mp?.pause() } catch (t: Throwable) {}
        playing = false
        val pos = try { (starts.getOrNull(idx) ?: 0) + (mp?.currentPosition ?: 0) } catch (t: Throwable) { lastPos }
        lastPos = pos
        handler.removeCallbacks(ticker)
        onTick?.invoke(pos, totalMs, false)
    }

    fun seek(ms: Int) {
        val target = ms.coerceIn(0, maxOf(0, totalMs - 1))
        lastPos = target
        if (playing) playAt(target) else onTick?.invoke(target, totalMs, false)
    }

    fun stop() {
        stopInternal()
    }

    private fun stopInternal() {
        playing = false
        handler.removeCallbacks(ticker)
        releasePlayer()
        idx = -1
        fromMs = 0
    }

    fun reset() {
        stop()
        lastPos = 0
    }

    fun release() {
        stop()
        onTick = null
        files.clear(); starts.clear(); durs.clear(); totalMs = 0
    }

    private fun releasePlayer() {
        try { mp?.stop() } catch (t: Throwable) {}
        try { mp?.release() } catch (t: Throwable) {}
        mp = null
    }

    private fun indexFor(ms: Int): Int {
        if (files.isEmpty()) return -1
        for (i in files.indices.reversed()) if (ms >= starts[i]) return i
        return 0
    }

    companion object {
        /** 读 wav 头算时长；不是标准 16k 单声道也照样能用，靠 fmt 里的采样率与位深 */
        fun wavDurationMs(f: File): Int {
            return try {
                RandomAccessFile(f, "r").use { raf ->
                    var rate = 16000
                    var channels = 1
                    var bits = 16
                    var dataBytes = 0L
                    var pos = 12L
                    val len = raf.length()
                    while (pos + 8 < len) {
                        raf.seek(pos)
                        val id = ByteArray(4).also { raf.readFully(it) }
                        val size = readIntLE(raf)
                        val name = String(id, Charsets.US_ASCII)
                        when (name) {
                            "fmt " -> {
                                raf.seek(pos + 8)
                                readShortLE(raf)
                                channels = readShortLE(raf)
                                rate = readIntLE(raf)
                                raf.readInt()
                                raf.readShort()
                                bits = readShortLE(raf)
                            }
                            "data" -> {
                                dataBytes = if (size > 0) minOf(size.toLong(), len - pos - 8) else len - pos - 8
                                break
                            }
                        }
                        pos += 8 + size
                        if (size < 0) break
                    }
                    if (dataBytes <= 0) return 0
                    val bytesPerFrame = (channels * bits / 8).coerceAtLeast(1)
                    val frames = dataBytes / bytesPerFrame
                    (frames * 1000L / rate).toInt()
                }
            } catch (t: Throwable) {
                0
            }
        }

        private fun readIntLE(raf: RandomAccessFile): Int {
            val b = ByteArray(4).also { raf.readFully(it) }
            return (b[0].toInt() and 0xFF) or ((b[1].toInt() and 0xFF) shl 8) or
                (((b[2].toInt() and 0xFF)) shl 16) or ((b[3].toInt() and 0xFF) shl 24)
        }

        private fun readShortLE(raf: RandomAccessFile): Int {
            val b = ByteArray(2).also { raf.readFully(it) }
            return (b[0].toInt() and 0xFF) or ((b[1].toInt() and 0xFF) shl 8)
        }
    }
}
