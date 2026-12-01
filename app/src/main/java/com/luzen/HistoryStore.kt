package com.luzen

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Note(
    val id: String = UUID.randomUUID().toString(),
    val createdAt: Long = System.currentTimeMillis(),
    val durationMs: Long = 0L,
    val text: String = "",
    /** 分段音频目录（相对 filesDir），空串表示没有留存音频 */
    val segmentDir: String = "",
    /** 每段对应的文字：{"seg_01.wav":"...","seg_02.wav":"..."}，用于重转时只换选中那段 */
    val segTexts: String = "",
    /** 用户可改的标题，空串表示顶部显示时间 */
    val title: String = "",
    /** 标签，可多个 */
    val tags: List<String> = emptyList()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("createdAt", createdAt)
        put("durationMs", durationMs)
        put("text", text)
        put("segmentDir", segmentDir)
        put("segTexts", segTexts)
        put("title", title)
        val tagArr = JSONArray()
        tags.forEach { tagArr.put(it) }
        put("tags", tagArr)
    }

    companion object {
        /** 读分段文字映射 */
        fun segMapOf(jsonText: String): MutableMap<String, String> {
            val out = LinkedHashMap<String, String>()
            if (jsonText.isBlank()) return out
            try {
                val o = JSONObject(jsonText)
                for (k in o.keys()) out[k] = o.optString(k, "")
            } catch (ignored: Throwable) {
            }
            return out
        }

        fun segJsonOf(map: Map<String, String>): String {
            if (map.isEmpty()) return ""
            val o = JSONObject()
            for ((k, v) in map) o.put(k, v)
            return o.toString()
        }

        fun from(json: JSONObject) = Note(
            id = json.optString("id", UUID.randomUUID().toString()),
            createdAt = json.optLong("createdAt"),
            durationMs = json.optLong("durationMs"),
            text = json.optString("text", ""),
            segmentDir = json.optString("segmentDir", ""),
            segTexts = json.optString("segTexts", ""),
            title = json.optString("title", ""),
            tags = run {
                val a = json.optJSONArray("tags") ?: return@run emptyList<String>()
                (0 until a.length()).map { a.optString(it, "") }.filter { it.isNotBlank() }
            }
        )
    }
}

/**
 * 听写历史：直接落成本地 JSON 文件，不引入数据库，卸载即清除。
 */
object HistoryStore {

    private val file: File
        get() = File(App.instance.filesDir, "notes.json")

    fun load(): MutableList<Note> {
        val f = file
        if (!f.isFile) return mutableListOf()
        return try {
            val arr = JSONArray(f.readText())
            val list = mutableListOf<Note>()
            for (i in 0 until arr.length()) list.add(Note.from(arr.getJSONObject(i)))
            list.sortByDescending { it.createdAt }
            list
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    fun add(note: Note) {
        val list = load().toMutableList()
        list.add(0, note)
        save(list)
    }

    fun delete(id: String) {
        val all = load()
        all.firstOrNull { it.id == id }?.let { n ->
            SegmentStore.deleteDir(App.instance.filesDir, n.segmentDir)
        }
        save(all.filterNot { it.id == id }.toMutableList())
    }

    /** 更新某条记录的正文（重转分段后回写） */
    fun updateText(id: String, text: String) {
        val all = load()
        val list = all.map { if (it.id == id) it.copy(text = text) else it }
        save(list.toMutableList())
    }

    /** 正文 + 分段对应一起更新（按段替换时用） */
    fun updateTextAndSegs(id: String, text: String, segTexts: String) {
        val all = load()
        val list = all.map { if (it.id == id) it.copy(text = text, segTexts = segTexts) else it }
        save(list.toMutableList())
    }

    fun updateTitle(id: String, title: String) {
        val list = load().map { if (it.id == id) it.copy(title = title) else it }
        save(list.toMutableList())
    }

    fun updateTags(id: String, tags: List<String>) {
        val list = load().map { if (it.id == id) it.copy(tags = tags) else it }
        save(list.toMutableList())
    }

    fun clear() {
        load().forEach { n -> SegmentStore.deleteDir(App.instance.filesDir, n.segmentDir) }
        save(mutableListOf())
    }

    private fun save(list: List<Note>) {
        val arr = JSONArray()
        list.take(2000).forEach { arr.put(it.toJson()) }
        file.writeText(arr.toString())
    }
}
