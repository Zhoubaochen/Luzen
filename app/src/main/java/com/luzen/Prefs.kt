package com.luzen

import android.content.Context
import android.content.SharedPreferences

/**
 * 所有偏好都存在本地，不上传任何东西。
 */
object Prefs {
    private const val NAME = "luzen_prefs"
    private var spRef: SharedPreferences? = null

    private val sp: SharedPreferences
        get() = spRef ?: error("Prefs 未初始化")

    fun init(context: Context) {
        spRef = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    }

    /** 实时上屏：边说边出字 */
    var livePartial: Boolean
        get() = sp.getBoolean("live_partial", true)
        set(value) = sp.edit().putBoolean("live_partial", value).apply()

    /** 自动断句与标点 */
    var punctuate: Boolean
        get() = sp.getBoolean("punctuate", true)
        set(value) = sp.edit().putBoolean("punctuate", value).apply()

    /** 过滤“嗯 / 呃 / 那个”这类口水词 */
    var removeFillers: Boolean
        get() = sp.getBoolean("remove_fillers", true)
        set(value) = sp.edit().putBoolean("remove_fillers", value).apply()

    /** 停止后用高精度离线模型再跑一遍 */
    var highPrecision: Boolean
        get() = sp.getBoolean("high_precision", true)
        set(value) = sp.edit().putBoolean("high_precision", value).apply()

    /** 每段多少分钟封一次（用于分段，由用户决定要不要精转） */
    var segmentMinutes: Int
        get() = sp.getInt("segment_minutes", 4)
        set(value) = sp.edit().putInt("segment_minutes", value).apply()

    /** 结束后自动复制到剪贴板 */
    var autoCopy: Boolean
        get() = sp.getBoolean("auto_copy", false)
        set(value) = sp.edit().putBoolean("auto_copy", value).apply()

    /** 严格离线：隐藏任何下载入口 */
    var strictOffline: Boolean
        get() = sp.getBoolean("strict_offline", false)
        set(value) = sp.edit().putBoolean("strict_offline", value).apply()

    /** 软件开发热词：统一 API / K8s 这类写法 */
    var termFix: Boolean
        get() = sp.getBoolean("term_fix", true)
        set(value) = sp.edit().putBoolean("term_fix", value).apply()

    /** 用户自定义热词，一行一个 */
    var customHotwords: String
        get() = spRef?.getString("custom_hotwords", "") ?: ""
        set(value) = sp.edit().putString("custom_hotwords", value).apply()

    /** 同音纠正表，一行一个「错字=正确写法」 */
    var customCorrections: String
        get() = spRef?.getString("custom_corrections", "") ?: ""
        set(value) = sp.edit().putString("custom_corrections", value).apply()

    /** 断句场景：0 速记 / 1 讨论 / 2 会议，决定停顿阈值与最长片段 */
    var scene: Int
        get() = sp.getInt("scene", 1)
        set(value) = sp.edit().putInt("scene", value.coerceIn(0, 2)).apply()

    /** 界面语言：zh / en */
    var lang: String
        get() = spRef?.getString("lang", "zh") ?: "zh"
        set(value) = sp.edit().putString("lang", value).apply()

    /** 精转时优先使用的离线模型 id */
    var preferredOfflineModel: String?
        get() = sp.getString("preferred_offline", null)
        set(value) = sp.edit().putString("preferred_offline", value).apply()
}
