package com.luzen

import org.json.JSONArray
import java.io.File

/**
 * 标签池：记录某一堆人为建过的标签名，新建后一直留着，
 * 方便下次从列表里直接勾。只存名字，轻量，不引数据库。
 */
object TagStore {

    private val file: File
        get() = File(App.instance.filesDir, "tags.json")

    fun all(): MutableList<String> {
        val f = file
        val saved = if (!f.isFile) mutableListOf() else try {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { arr.optString(it, "") }.filter { it.isNotBlank() }
                .toMutableList()
        } catch (e: Throwable) {
            mutableListOf()
        }
        // 池子里补上历史记录里出现过的标签，避免老数据看不到
        val used = HistoryStore.load().flatMap { it.tags }.filter { it.isNotBlank() }
        val merged = LinkedHashSet<String>()
        merged.addAll(used)
        merged.addAll(saved)
        return merged.toMutableList()
    }

    fun add(name: String) {
        val n = name.trim()
        if (n.isBlank()) return
        val list = all()
        if (list.any { it.equals(n, true) }) return
        list.add(n)
        save(list)
    }

    fun rename(old: String, newName: String) {
        val n = newName.trim()
        if (n.isBlank()) return
        val list = all()
        val idx = list.indexOfFirst { it.equals(old, true) }
        if (idx >= 0) list[idx] = n else list.add(n)
        save(list)
        // 同步到记录里
        val notes = HistoryStore.load()
        notes.filter { it.tags.any { t -> t.equals(old, true) } }.forEach { note ->
            HistoryStore.updateTags(note.id, note.tags.map { if (it.equals(old, true)) n else it })
        }
    }

    fun remove(name: String) {
        save(all().filterNot { it.equals(name, true) })
        val notes = HistoryStore.load()
        notes.filter { it.tags.any { t -> t.equals(name, true) } }.forEach { note ->
            HistoryStore.updateTags(note.id, note.tags.filterNot { it.equals(name, true) })
        }
    }

    private fun save(list: List<String>) {
        val arr = JSONArray()
        list.distinct().forEach { arr.put(it) }
        file.writeText(arr.toString())
    }
}
