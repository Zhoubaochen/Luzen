package com.luzen

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * 录音时挂一条常驻通知。
 *
 * 作用不是“显示状态”，而是让系统承认这个进程在前台、并且正在合法使用麦克风。
 * 从 Android 11 开始，普通后台 App 拿不到麦克风（只会收到静音数据），
 * 只有带 microphone 类型的 Foreground Service 才能锁屏、切后台继续录。
 */
class RecordingService : Service() {

    companion object {
        private const val CHANNEL = "luzen_recording"
        private const val NOTI_ID = 1001

        const val ACT_START = "com.luzen.START"
        const val ACT_PAUSE = "com.luzen.PAUSE"
        const val ACT_RESUME = "com.luzen.RESUME"
        const val ACT_STOP = "com.luzen.STOP"

        /** 通知栏按钮 → 界面。只在同一进程内，界面对着这个回调发命令 */
        @Volatile var onAction: ((String) -> Unit)? = null

        /** 界面提供的“已录多久”文案，通知栏每秒刷一次 */
        @Volatile var timeText: (() -> String)? = null

        /** 界面提供的“当前识别到的那句”，直接显示在通知第二行 */
        @Volatile var lineText: (() -> String)? = null

        /** 界面上点了暂停时，通知也要跟着变 */
        @Volatile var uiPaused = false

        /** 界面提供的当前识别文字，用来在通知第二行显示“刚才说了什么” */

        @Volatile private var running = false

        fun start(ctx: Context) {
            val i = Intent(ctx, RecordingService::class.java).setAction(ACT_START)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            try {
                ctx.stopService(Intent(ctx, RecordingService::class.java))
            } catch (ignored: Throwable) {
            }
        }

        fun isRunning() = running
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var paused = false
    private var tickerStarted = false
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private var lastText = ""
    private var pulse = false
    private var lastLine = ""

    /** 每秒刷新一次通知，只在文字真的变了才重发，省电 */
    private val ticker = object : Runnable {
        override fun run() {
            try {
                val t = (timeText?.invoke() ?: "") + "|" + (lineText?.invoke() ?: "")
                if (t.isNotEmpty() && t != lastText) {
                    lastText = t
                    notifyState()
                }
            } catch (ignored: Throwable) {
            }
            ui.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            val ch = NotificationChannel(CHANNEL, L.s("录音"), NotificationManager.IMPORTANCE_LOW)
            ch.setShowBadge(false)
            nm.createNotificationChannel(ch)
        }
        // 锁屏/息屏时也保持 CPU 醒着，否则 AudioRecord 会断流
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "luzen:rec").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        } catch (ignored: Throwable) {
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACT_PAUSE -> { paused = true; notifyState(); onAction?.invoke(ACT_PAUSE) }
            ACT_RESUME -> { paused = false; notifyState(); onAction?.invoke(ACT_RESUME) }
            ACT_STOP -> { onAction?.invoke(ACT_STOP) }
            else -> Unit
        }
        startForegroundCompat()
        if (!tickerStarted) {
            tickerStarted = true
            ui.postDelayed(ticker, 1000)
        }
        return START_STICKY
    }

    private fun startForegroundCompat() {
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTI_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTI_ID, n)
        }
    }

    private fun notifyState() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try { nm.notify(NOTI_ID, buildNotification()) } catch (ignored: Throwable) {}
    }

    private fun remote(): android.widget.RemoteViews {
        val rv = android.widget.RemoteViews(packageName, R.layout.notification_recording)
        val pausedNow = paused || uiPaused
        val time = try { timeText?.invoke() ?: "" } catch (t: Throwable) { "" }
        val line = try { lineText?.invoke() ?: "" } catch (t: Throwable) { "" }
        rv.setTextViewText(R.id.notiTitle, if (pausedNow) L.s("声笺 · 已暂停") else L.s("声笺 · 正在听写"))
        rv.setTextViewText(R.id.notiTime, time.replace(L.s("已暂停 · "), "").replace(L.s("已录 "), ""))
        rv.setTextViewText(R.id.notiLine, line.ifBlank { if (pausedNow) L.s("点右边的小三角接着录") else L.s("等待你开口…") })
        // 录音中两张图标交替，做出呼吸的动感；暂停就定住
        rv.setImageViewResource(R.id.notiIcon, when {
            pausedNow -> R.drawable.noti_icon_paused
            pulse -> R.drawable.noti_icon_bright
            else -> R.drawable.noti_icon_on
        })
        rv.setImageViewResource(R.id.notiPause, if (pausedNow) R.drawable.noti_play else R.drawable.noti_pause)
        // 点圆形图标 = 暂停 / 继续；点右边两个小图标也一样
        val toggle = PendingIntent.getService(
            this, 3,
            Intent(this, RecordingService::class.java).setAction(if (pausedNow) ACT_RESUME else ACT_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        rv.setOnClickPendingIntent(R.id.notiIcon, toggle)
        rv.setOnClickPendingIntent(R.id.notiPause, toggle)
        rv.setOnClickPendingIntent(R.id.notiStop, PendingIntent.getService(
            this, 2,
            Intent(this, RecordingService::class.java).setAction(ACT_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        ))
        return rv
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        b.setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(if (paused) L.s("声笺 · 已暂停") else L.s("声笺 · 正在听写"))
        val line = try { lineText?.invoke() ?: "" } catch (t: Throwable) { "" }
        b.setContentText(
            if (paused) L.s("已暂停 · 点「继续」接着录")
            else if (line.isNotBlank()) line
            else L.s("正在听写…")
        )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setShowWhen(false)
            .setCustomContentView(remote())
            .setCustomBigContentView(remote())
        b.addAction(
            0, if (paused) L.s("继续") else L.s("暂停"),
            PendingIntent.getService(this, 1, Intent(this, RecordingService::class.java).setAction(if (paused) ACT_RESUME else ACT_PAUSE), PendingIntent.FLAG_IMMUTABLE)
        )
        b.addAction(
            0, L.s("结束"),
            PendingIntent.getService(this, 2, Intent(this, RecordingService::class.java).setAction(ACT_STOP), PendingIntent.FLAG_IMMUTABLE)
        )
        return b.build()
    }

    override fun onDestroy() {
        running = false
        ui.removeCallbacks(ticker)
        try { wakeLock?.release() } catch (ignored: Throwable) {}
        wakeLock = null
        try {
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
            else @Suppress("DEPRECATION") stopForeground(true)
        } catch (ignored: Throwable) {
        }
        super.onDestroy()
    }
}
