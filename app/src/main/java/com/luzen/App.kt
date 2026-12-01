package com.luzen

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        Prefs.init(this)

        // 崩溃留证：Java 层异常写到 crash.log，下次启动可以在设置页复制出来
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val file = java.io.File(filesDir, "crash.log")
                val detail = buildString {
                    append("time=").append(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA).format(java.util.Date()))
                    append("\nthread=").append(thread.name)
                    append("\n").append(android.util.Log.getStackTraceString(error))
                }
                file.writeText(detail)
            }
            previous?.uncaughtException(thread, error)
        }
    }

    companion object {
        fun crashLog(context: android.content.Context): String? {
            val file = java.io.File(context.filesDir, "crash.log")
            return if (file.isFile) file.readText() else null
        }

        fun clearCrashLog(context: android.content.Context) {
            java.io.File(context.filesDir, "crash.log").delete()
        }

        lateinit var instance: App
            private set
}
}
