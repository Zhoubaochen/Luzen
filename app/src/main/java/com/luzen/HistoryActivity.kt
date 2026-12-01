package com.luzen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class HistoryActivity : AppCompatActivity() {
    private var uiLangEn = false

    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var etSearch: android.widget.EditText
    private lateinit var tvSummary: TextView
    private lateinit var filterScroll: android.widget.HorizontalScrollView
    private lateinit var filterChips: android.widget.LinearLayout
    private lateinit var btnClearSearch: View
    private val allItems = mutableListOf<Note>()
    private val items = mutableListOf<Note>()
    private var query = ""
    private lateinit var btnSort: TextView
    private val selTags = LinkedHashSet<String>()
    private var timeFilter = 0   // 0 不限 / 1 今天 / 2 本周 / 3 本月
    private var sortMode = 0     // 0 最新在前 / 1 最长在前 / 2 按标题
    private val io = Executors.newSingleThreadExecutor()
    private val adapter = NoteAdapter()

    private val createDoc = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) exportTo(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        L.en = Prefs.lang == "en"
        uiLangEn = L.en
        try {
            setContentView(R.layout.activity_history)
            L.applyActivity(this)
        } catch (t: Throwable) {
            val tv = TextView(this).apply {
                text = L.s("界面加载失败\n\n") + android.util.Log.getStackTraceString(t).take(900)
                setTextColor(0xFFFFFFFF.toInt())
                setPadding(48, 96, 48, 48)
                textSize = 13f
            }
            setContentView(tv)
            return
        }
        list = findViewById(R.id.recycler)
        empty = findViewById(R.id.tvEmpty)
        etSearch = findViewById(R.id.etSearch)
        tvSummary = findViewById(R.id.tvSummary)
        filterScroll = findViewById(R.id.filterScroll)
        filterChips = findViewById(R.id.filterChips)
        btnClearSearch = findViewById(R.id.btnClearSearch)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter

        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.btnSearch).setOnClickListener {
            etSearch.requestFocus()
            val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                    as android.view.inputmethod.InputMethodManager
            imm.showSoftInput(etSearch, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
        findViewById<ImageButton>(R.id.btnFilter).setOnClickListener { showFilterSheet() }
        btnSort = findViewById(R.id.btnSort)
        btnSort.setOnClickListener { v ->
            val menu = android.widget.PopupMenu(this, v)
            menu.menu.add(0, 0, 0, L.s("最新在前"))
            menu.menu.add(0, 1, 1, L.s("最长在前"))
            menu.menu.add(0, 2, 2, L.s("按标题"))
            menu.setOnMenuItemClickListener { item ->
                sortMode = item.itemId
                reload()
                true
            }
            menu.show()
        }
        btnClearSearch.setOnClickListener {
            etSearch.setText("")
            query = ""
            etSearch.clearFocus()
            reload()
        }
        etSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                query = s?.toString()?.trim().orEmpty()
                btnClearSearch.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
                reload()
            }
        })
    }

    override fun onResume() {
        super.onResume()
        if (uiLangEn != L.en) { recreate(); return }
        reload()
    }

    private fun reload() {
        allItems.clear()
        allItems.addAll(HistoryStore.load())
        items.clear()
        items.addAll(allItems.filter { matches(it) })
        when (sortMode) {
            1 -> items.sortByDescending { it.durationMs }
            2 -> items.sortBy { if (it.title.isBlank()) it.text.take(12) else it.title }
            else -> items.sortByDescending { it.createdAt }
        }
        adapter.notifyDataSetChanged()

        val hasCond = selTags.isNotEmpty() || query.isNotEmpty() || timeFilter > 0
        tvSummary.text = when {
            !hasCond -> L.t("共 ${allItems.size} 条","${allItems.size} notes total")
            items.isEmpty() -> if (query.isNotEmpty()) L.t("没有匹配「$query」的记录","No notes match “$query”") else L.s("没有带这些标签的记录")
            else -> L.t("筛选出 ${items.size} 条 · 全部 ${allItems.size} 条","${items.size} filtered · ${allItems.size} total")
        }
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        empty.text = if (hasCond) L.s("没有符合条件的记录\n换个关键字或去掉几个标签试试") else getString(R.string.empty_history)
        list.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        btnSort.text = when (sortMode) {
            1 -> L.s("最长在前 ▾")
            2 -> L.s("按标题 ▾")
            else -> L.s("最新在前 ▾")
        }
        rebuildFilterChips()
    }

    /** 标签之间是「或」，关键字对标题 / 正文 / 标签都算命中 */
    private fun matches(n: Note): Boolean {
        if (selTags.isNotEmpty() && n.tags.none { t -> selTags.any { it.equals(t, true) } }) return false
        if (timeFilter > 0 && !inTimeRange(n.createdAt)) return false
        if (query.isBlank()) return true
        val q = query.lowercase()
        return n.text.lowercase().contains(q) ||
            n.title.lowercase().contains(q) ||
            n.tags.any { it.lowercase().contains(q) }
    }

    private fun rebuildFilterChips() {
        filterChips.removeAllViews()
        if (selTags.isEmpty()) {
            filterScroll.visibility = View.GONE
            return
        }
        filterScroll.visibility = View.VISIBLE
        selTags.forEach { tag ->
            filterChips.addView(chip(tag, true, true) {
                selTags.remove(tag)
                reload()
            }, lp(8))
        }
        filterChips.addView(chip(L.s("+ 标签"), false, false, dashed = true) {
            showFilterSheet()
        }, lp(8))
        filterChips.addView(chip(L.s("清除"), false, false, plain = true) {
            selTags.clear()
            reload()
        }, lp(10))
    }

    private fun lp(marginDp: Int): android.widget.LinearLayout.LayoutParams =
        android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(marginDp) }

    private fun chip(
        label: String,
        selected: Boolean,
        closable: Boolean,
        dashed: Boolean = false,
        plain: Boolean = false,
        onClick: () -> Unit
    ): TextView = TextView(this).apply {
        text = if (closable) "$label  ×" else label
        textSize = 12.5f
        gravity = android.view.Gravity.CENTER
        setTextColor(
            getColor(
                when {
                    plain -> R.color.text_dim
                    selected -> R.color.accent
                    else -> R.color.text_secondary
                }
            )
        )
        setPadding(dp(12), dp(7), dp(12), dp(7))
        setBackgroundResource(
            when {
                selected -> R.drawable.bg_chip_sel
                dashed -> R.drawable.bg_chip_dash
                else -> R.drawable.bg_chip
            }
        )
        setOnClickListener { onClick() }
    }

    private fun inTimeRange(ts: Long): Boolean {
        val cal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }
        return when (timeFilter) {
            1 -> ts >= cal.timeInMillis
            2 -> {
                val c2 = cal.clone() as java.util.Calendar
                c2.add(java.util.Calendar.DAY_OF_YEAR, -((c2.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7))
                ts >= c2.timeInMillis
            }
            3 -> {
                val c3 = cal.clone() as java.util.Calendar
                c3.set(java.util.Calendar.DAY_OF_MONTH, 1)
                ts >= c3.timeInMillis
            }
            else -> true
        }
    }

    private fun showFilterSheet() {
        val pool = TagStore.all()
        val draftTags = LinkedHashSet(selTags)
        var draftTime = timeFilter
        var draftSort = sortMode

        val sheetRoot = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_sheet_top)
            setPadding(dp(20), dp(10), dp(20), dp(22))
        }
        sheetRoot.addView(View(this).apply { setBackgroundResource(R.drawable.bg_handle) },
            android.widget.LinearLayout.LayoutParams(dp(38), dp(4)).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(14)
            })

        val headRow = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        headRow.addView(TextView(this).apply {
            text = L.s("筛选")
            textSize = 17f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(getColor(R.color.text_primary))
        }, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val resetBtn = TextView(this).apply {
            text = L.s("重置")
            textSize = 12.5f
            setTextColor(getColor(R.color.text_dim))
            setPadding(dp(10), dp(6), 0, dp(6))
        }
        headRow.addView(resetBtn)
        sheetRoot.addView(headRow)
        sheetRoot.addView(TextView(this).apply {
            text = L.s("标签可多选，选中的标签之间是「或」的关系")
            textSize = 11.5f
            setTextColor(getColor(R.color.text_dim))
            setPadding(0, dp(6), 0, dp(14))
        })

        fun sectionLabel(t: String) = TextView(this).apply {
            text = t
            textSize = 12.5f
            setTextColor(getColor(R.color.text_dim))
            setPadding(0, dp(6), 0, dp(10))
        }

        fun chipRow(): android.widget.LinearLayout {
            val flow = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
            }
            return flow
        }

        /** 把 chips 按屏宽折行 */
        fun flowInto(parent: android.widget.LinearLayout, labels: List<Pair<String, Boolean>>, onTap: (Int) -> Unit) {
            parent.removeAllViews()
            var row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
            parent.addView(row)
            var used = 0
            val maxW = resources.displayMetrics.widthPixels - dp(80)
            labels.forEachIndexed { idx, (label, on) ->
                val c = TextView(this).apply {
                    text = label
                    textSize = 12.5f
                    gravity = android.view.Gravity.CENTER
                    setTextColor(getColor(if (on) R.color.accent else R.color.text_secondary))
                    setBackgroundResource(if (on) R.drawable.bg_chip_sel else R.drawable.bg_chip)
                    setPadding(dp(14), dp(8), dp(14), dp(8))
                    setOnClickListener { onTap(idx) }
                }
                c.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
                val w = c.measuredWidth + dp(8)
                if (used + w > maxW && row.childCount > 0) {
                    row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
                    parent.addView(row)
                    used = 0
                }
                row.addView(c, android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8); bottomMargin = dp(8) })
                used += w
            }
        }

        sheetRoot.addView(sectionLabel(L.s("标签")))
        val tagBox = chipRow()
        sheetRoot.addView(tagBox)

        sheetRoot.addView(sectionLabel(L.s("时间")))
        val timeBox = chipRow()
        sheetRoot.addView(timeBox)

        sheetRoot.addView(sectionLabel(L.s("排序")))
        val sortBox = chipRow()
        sheetRoot.addView(sortBox)

        var onDraftChanged: () -> Unit = {}

        val timeNames = listOf(L.s("不限"), L.s("今天"), L.s("本周"), L.s("本月"))
        val sortNames = listOf(L.s("最新在前"), L.s("最长在前"), L.s("按标题"))

        fun renderTags() {
            val all = pool
            val labels = all.map { t -> (if (draftTags.contains(t)) "$t ✓" else t) to draftTags.contains(t) } +
                (listOf(L.s("+ 新建") to false))
            flowInto(tagBox, labels) { idx ->
                if (idx >= all.size) {
                    val input = android.widget.EditText(this).apply {
                        setHint(L.s("新标签名"))
                        isSingleLine = true
                        textSize = 14f
                        setTextColor(getColor(R.color.text_primary))
                        setHintTextColor(getColor(R.color.text_dim))
                        setBackgroundResource(R.drawable.bg_search)
                        setPadding(dp(14), dp(11), dp(14), dp(11))
                    }
                    val box = android.widget.FrameLayout(this).apply {
                        setPadding(dp(20), dp(8), dp(20), dp(4))
                        addView(input)
                    }
                    MaterialAlertDialogBuilder(this)
                        .setTitle(L.s("新建标签"))
                        .setView(box)
                        .setPositiveButton(L.s("创建")) { _, _ ->
                            val name = input.text.toString().trim().take(12)
                            if (name.isNotBlank()) {
                                TagStore.add(name)
                                draftTags.add(name)
                                showFilterSheet()
                            }
                        }
                        .setNegativeButton(L.s("取消"), null)
                        .show()
                } else {
                    val t = all[idx]
                    if (draftTags.contains(t)) draftTags.remove(t) else draftTags.add(t)
                    renderTags(); onDraftChanged()
                }
            }
        }

        fun renderTime() {
            flowInto(timeBox, timeNames.mapIndexed { i, n -> n to (i == draftTime) }) { idx ->
                draftTime = idx
                renderTime(); onDraftChanged()
            }
        }

        fun renderSort() {
            flowInto(sortBox, sortNames.mapIndexed { i, n -> n to (i == draftSort) }) { idx ->
                draftSort = idx
                renderSort(); onDraftChanged()
            }
        }
        renderTags(); renderTime(); renderSort()

        val btnRow = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            setPadding(0, dp(14), 0, 0)
        }
        val clearBtn = TextView(this).apply {
            text = L.s("清空条件")
            textSize = 15f
            gravity = android.view.Gravity.CENTER
            setTextColor(getColor(R.color.text_primary))
            setBackgroundResource(R.drawable.bg_btn_outline)
        }
        val applyBtn = TextView(this).apply {
            text = L.s("查看结果")
            textSize = 15f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER
            setTextColor(getColor(R.color.mic_ink))
            setBackgroundResource(R.drawable.bg_btn_primary)
        }
        btnRow.addView(clearBtn, android.widget.LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(10) })
        btnRow.addView(applyBtn, android.widget.LinearLayout.LayoutParams(0, dp(48), 1.5f))
        sheetRoot.addView(btnRow)

        fun refreshApplyLabel() {
            val n = allItems.count { note ->
                val okTag = draftTags.isEmpty() || note.tags.any { t -> draftTags.any { st -> st.equals(t, true) } }
                val q = query.lowercase()
                val okQ = q.isEmpty() || note.text.lowercase().contains(q) ||
                    note.title.lowercase().contains(q) || note.tags.any { it.lowercase().contains(q) }
                okTag && okQ
            }
            applyBtn.text = L.t("查看 $n 条结果","See $n results")
        }
        onDraftChanged = { refreshApplyLabel() }
        refreshApplyLabel()

        val dlg = android.app.Dialog(this, android.R.style.Theme_Material_NoActionBar)
        dlg.setContentView(sheetRoot)
        dlg.setCanceledOnTouchOutside(true)
        dlg.show()
        dlg.window?.let { w ->
            w.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
            w.setGravity(android.view.Gravity.BOTTOM)
            w.setBackgroundDrawableResource(android.R.color.transparent)
            w.setDimAmount(0.55f)
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }

        fun apply() {
            selTags.clear(); selTags.addAll(draftTags)
            timeFilter = draftTime
            sortMode = draftSort
            dlg.dismiss()
            reload()
        }

        fun resetAll() {
            draftTags.clear(); draftTime = 0; draftSort = 0
            renderTags(); renderTime(); renderSort()
        }
        resetBtn.setOnClickListener { resetAll() }
        clearBtn.setOnClickListener { resetAll() }
        applyBtn.setOnClickListener { apply() }
    }

    private fun exportTo(uri: Uri) {
        try {
            val sb = StringBuilder()
            items.sortedBy { it.createdAt }.forEach { n ->
                sb.append(fmtDate(n.createdAt)).append("  ")
                    .append(formatDuration(n.durationMs)).append('\n')
                sb.append(n.text).append("\n\n")
            }
            contentResolver.openOutputStream(uri)?.use { it.write(sb.toString().toByteArray()) }
            toast(L.t("已导出 ${items.size} 条记录","Exported ${items.size} notes"))
        } catch (t: Throwable) {
            toast(L.t("导出失败：${t.message}","Export failed: ${t.message}"))
        }
    }

    /** 正文为空时给一句说明，别让用户以为是坏的 */
    private fun bodyOf(n: Note): String = n.text.ifBlank {
        if (n.segmentDir.isNotBlank()) L.s("（这段没识别出文字，音频已保存，点「重转分段」可以再试）") else L.s("（空）")
    }

    /** 详情：整页阅读版式（顶栏可改标题，正文大字，底部标签 + 动作 + 全部复制） */
    private fun showDetail(note: Note) {
        val hasSeg = hasSegments(note)
        val segCount = if (note.segmentDir.isBlank()) 0 else
            SegmentStore.listWavs(SegmentStore.dirOf(filesDir, note.segmentDir)).size
        var currentTitle = note.title
        var currentTags = note.tags
        var dialogRef: android.app.Dialog? = null

        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bg_deep))
            setPadding(dp(20), dp(6), dp(20), dp(14))
        }

        val titleTv = TextView(this).apply {
            text = currentTitle.ifBlank { fmtDate(note.createdAt) }
            textSize = 17.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            letterSpacing = 0.01f
            setTextColor(getColor(R.color.text_primary))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = dp(240)
        }

        fun editTitle() {
            val input = android.widget.EditText(this).apply {
                setText(currentTitle)
                setHint(L.s("留空就显示时间"))
                isSingleLine = true
                textSize = 15f
                setTextColor(getColor(R.color.text_primary))
                setHintTextColor(getColor(R.color.text_dim))
                setBackgroundResource(R.drawable.bg_search)
                setPadding(dp(14), dp(11), dp(14), dp(11))
            }
            val box = android.widget.FrameLayout(this).apply {
                setPadding(dp(20), dp(8), dp(20), dp(4))
                addView(input)
            }
            MaterialAlertDialogBuilder(this)
                .setTitle(L.s("标题"))
                .setView(box)
                .setPositiveButton(L.s("保存")) { _, _ ->
                    val t = input.text.toString().trim().take(40)
                    currentTitle = t
                    HistoryStore.updateTitle(note.id, t)
                    titleTv.text = if (t.isBlank()) fmtDate(note.createdAt) else t
                    reload()
                }
                .setNegativeButton(L.s("取消"), null)
                .show()
        }

        // ---------- 顶栏：‹  [标题 ✎]  ⋯ ----------
        val bar = android.widget.FrameLayout(this)
        val backBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            background = null
            contentDescription = L.s("返回")
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener { dialogRef?.dismiss() }
        }
        bar.addView(backBtn, android.widget.FrameLayout.LayoutParams(dp(40), dp(40)).apply {
            gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
        })

        val titleGroup = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setOnClickListener { editTitle() }
        }
        titleGroup.addView(titleTv)
        val editBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_edit)
            contentDescription = L.s("改标题")
            setColorFilter(getColor(R.color.text_primary))
        }
        titleGroup.addView(editBtn, android.widget.LinearLayout.LayoutParams(dp(15), dp(15)).apply {
            marginStart = dp(7)
        })
        bar.addView(titleGroup, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = android.view.Gravity.CENTER
            leftMargin = dp(48); rightMargin = dp(48)
        })

        val moreBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_more)
            background = null
            contentDescription = L.s("更多")
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        bar.addView(moreBtn, android.widget.FrameLayout.LayoutParams(dp(40), dp(40)).apply {
            gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
        })
        moreBtn.setOnClickListener { v ->
            val menu = android.widget.PopupMenu(this, v)
            menu.menu.add(0, 1, 0, L.s("改标题"))
            menu.menu.add(0, 2, 1, L.s("管理标签"))
            menu.menu.add(0, 3, 2, L.s("重转这段"))
            menu.menu.add(0, 4, 3, L.s("删除记录"))
            menu.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> { editTitle(); true }
                    2 -> {
                        pickTags(note, currentTags) { newTags ->
                            currentTags = newTags
                            HistoryStore.updateTags(note.id, newTags)
                            renderTagsRef?.invoke()
                            reload()
                        }
                        true
                    }
                    3 -> {
                        if (!hasSeg) { toast(L.s("这条没有分段音频可重转")) } else {
                            dialogRef?.dismiss(); pickSegments(note)
                        }
                        true
                    }
                    4 -> {
                        MaterialAlertDialogBuilder(this)
                            .setTitle(L.s("删除这条记录？"))
                            .setMessage(L.s("文字和随附的分段音频会一起删掉，不可恢复。"))
                            .setPositiveButton(L.s("删除")) { _, _ ->
                                HistoryStore.delete(note.id)
                                dialogRef?.dismiss()
                                reload()
                            }
                            .setNegativeButton(L.s("取消"), null)
                            .show()
                        true
                    }
                    else -> false
                }
            }
            menu.show()
        }
        root.addView(bar, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT, dp(46)
        ))

        // ---------- 元信息 ----------
        val meta = TextView(this).apply {
            text = buildString {
                append(fmtDate(note.createdAt))
                append(" · ").append(formatDuration(note.durationMs))
                if (segCount > 0) append(" · ").append(if (segCount > 1) L.t("${segCount} 段音频","${segCount} segments") else L.s("1 段音频"))
                if (note.text.isNotBlank()) append(" · ").append(L.t("${note.text.length} 字","${note.text.length} chars"))
            }
            textSize = 12.5f
            setTextColor(getColor(R.color.text_dim))
            setPadding(0, dp(6), 0, dp(2))
        }
        root.addView(meta)

        // ---------- 正文 ----------
        val body = TextView(this).apply {
            text = bodyOf(note)
            setTextColor(getColor(R.color.text_primary))
            textSize = 17f
            setLineSpacing(dp(9).toFloat(), 1f)
            setTextIsSelectable(true)
            setPadding(0, dp(14), 0, dp(14))
        }
        val scroll = android.widget.ScrollView(this).apply { addView(body) }
        root.addView(scroll, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // ---------- 播放时歌词式高亮 ----------
        val lyricList = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }
        val lyricScroll = android.widget.ScrollView(this).apply {
            addView(lyricList)
            visibility = android.view.View.GONE
        }
        root.addView(lyricScroll, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        var lyricViews: List<TextView> = emptyList()
        var lyricTimes: List<Int> = emptyList()
        var lyricIdx = -1
        var lyricBuilt = false

        fun buildLyric(totalMs: Int) {
            lyricList.removeAllViews()
            lyricIdx = -1
            val lines = Lyrics.split(note.text)
            if (lines.size < 2) return
            val views = ArrayList<TextView>(lines.size)
            for (line in lines) {
                val tv = TextView(this).apply {
                    text = line
                    textSize = 15f
                    setLineSpacing(dp(6).toFloat(), 1f)
                    setTextColor(getColor(R.color.text_secondary))
                    setPadding(dp(12), dp(7), dp(12), dp(7))
                }
                lyricList.addView(tv)
                views.add(tv)
            }
            lyricViews = views
            val wavsL = try {
                SegmentStore.listWavs(SegmentStore.dirOf(filesDir, note.segmentDir))
            } catch (t: Throwable) { emptyList<java.io.File>() }
            val dursL = wavsL.map { SegmentStore.durationSec(it) * 1000 }
            val segMapL = Note.segMapOf(note.segTexts)
            val segTextsL = wavsL.map { segMapL[it.name] ?: "" }
            lyricTimes = if (wavsL.isNotEmpty() && segTextsL.count { it.isNotBlank() } == wavsL.size) {
                Lyrics.startsWithSegments(lines, note.text, segTextsL, dursL)
            } else {
                Lyrics.starts(lines, totalMs)
            }
            lyricBuilt = true
        }

        fun showLyric() {
            if (lyricViews.isEmpty()) return
            scroll.visibility = android.view.View.GONE
            lyricScroll.visibility = android.view.View.VISIBLE
        }

        fun hideLyric() {
            lyricScroll.visibility = android.view.View.GONE
            scroll.visibility = android.view.View.VISIBLE
            lyricIdx = -1
        }

        fun updateLyric(pos: Int, isPlaying: Boolean) {
            if (lyricViews.isEmpty() || !isPlaying) return
            val idx = Lyrics.indexAt(lyricTimes, pos)
            if (idx < 0 || idx == lyricIdx) return
            lyricIdx = idx
            for ((i, tv) in lyricViews.withIndex()) {
                val on = i == idx
                tv.setTextColor(getColor(if (on) R.color.text_primary else R.color.text_secondary))
                tv.textSize = if (on) 17f else 15f
                tv.setBackgroundColor(getColor(if (on) R.color.lyric_hl else android.R.color.transparent))
            }
            val tv = lyricViews[idx]
            val target = (tv.top - (lyricScroll.height - tv.height) / 2).coerceAtLeast(0)
            lyricScroll.smoothScrollTo(0, target)
        }

        // ---------- 播放器（设计稿不放进度条，靠歌词高亮表达） ----------
        val player = SegmentPlayer()
        var playBtnRef: TextView? = null
        var playIconRef: ImageView? = null
        if (hasSeg) {
            val wavs = SegmentStore.listWavs(SegmentStore.dirOf(filesDir, note.segmentDir))
            player.setFiles(wavs)
        }

        // ---------- 标签带 ----------
        val tagWrap = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val tagRow = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(10))
        }
        tagWrap.addView(tagRow)
        root.addView(tagWrap)

        fun renderTags() {
            tagRow.removeAllViews()
            currentTags.forEach { t ->
                val c = TextView(this).apply {
                    text = "$t ×"
                    textSize = 12.5f
                    setTextColor(getColor(R.color.accent))
                    setBackgroundResource(R.drawable.bg_chip_sel)
                    setPadding(dp(13), dp(7), dp(13), dp(7))
                    setOnClickListener {
                        currentTags = currentTags - t
                        HistoryStore.updateTags(note.id, currentTags)
                        renderTags()
                        reload()
                    }
                }
                tagRow.addView(c, lp(8))
            }
            val add = TextView(this).apply {
                text = L.s("+ 标签")
                textSize = 12.5f
                setTextColor(getColor(R.color.text_dim))
                setBackgroundResource(R.drawable.bg_chip_dash)
                setPadding(dp(13), dp(7), dp(13), dp(7))
                setOnClickListener {
                    pickTags(note, currentTags) { newTags ->
                        currentTags = newTags
                        HistoryStore.updateTags(note.id, newTags)
                        renderTags()
                        reload()
                    }
                }
            }
            tagRow.addView(add, lp(8))
        }
        renderTags()
        renderTagsRef = { renderTags() }

        root.addView(View(this).apply {
            setBackgroundColor(0xFF172724.toInt())
        }, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT, dp(1)
        ))

        // ---------- 播放进度条 ----------
        val barRow = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, dp(1))
        }
        val tvPos = android.widget.TextView(this).apply {
            text = mmss(0)
            textSize = 11f
            setTextColor(getColor(R.color.text_dim))
        }
        val tvTotal = android.widget.TextView(this).apply {
            text = mmss(player.duration)
            textSize = 11f
            setTextColor(getColor(R.color.text_dim))
        }
        val track = android.widget.FrameLayout(this).apply {
            setBackgroundResource(R.drawable.bg_bar_track)
        }
        val fill = android.view.View(this).apply { setBackgroundResource(R.drawable.bg_bar_fill) }
        track.addView(fill, android.widget.FrameLayout.LayoutParams(0, dp(4)))
        fun updateBar(pos: Int, total: Int) {
            val w = track.width
            val ratio = if (total <= 0 || w <= 0) 0f else (pos.toFloat() / total).coerceIn(0f, 1f)
            val lp = fill.layoutParams as android.widget.FrameLayout.LayoutParams
            lp.width = (w * ratio).toInt()
            fill.layoutParams = lp
            tvPos.text = mmss(pos)
            tvTotal.text = mmss(total)
        }
        track.setOnTouchListener { v, e ->
            if (player.hasAudio && player.duration > 0 && v.width > 0) {
                val p = (e.x / v.width.toFloat()).coerceIn(0f, 1f)
                val ms = (p * player.duration).toInt()
                player.seek(ms)
                updateBar(ms, player.duration)
                if (lyricViews.isNotEmpty()) updateLyric(ms, true)
            }
            true
        }
        barRow.addView(tvPos)
        barRow.addView(track, android.widget.LinearLayout.LayoutParams(0, dp(4), 1f).apply {
            marginStart = dp(9)
            marginEnd = dp(9)
        })
        barRow.addView(tvTotal)
        root.addView(barRow, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        // ---------- 动作图标行：播放 / 复制 / 重转 / 导出 ----------
        val actRow = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
        }
        root.addView(actRow, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        fun act(icon: Int, label: String, onClick: () -> Unit): android.widget.LinearLayout {
            val item = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER
                setPadding(dp(10), dp(12), dp(10), dp(10))
                setOnClickListener { onClick() }
            }
            val iv = ImageView(this).apply {
                setImageResource(icon)
                setColorFilter(getColor(R.color.accent))
                contentDescription = label
            }
            item.addView(iv, android.widget.LinearLayout.LayoutParams(dp(24), dp(24)))
            item.addView(TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(getColor(R.color.accent))
                gravity = android.view.Gravity.CENTER
                setPadding(0, dp(7), 0, 0)
            })
            item.tag = iv
            actRow.addView(item, android.widget.LinearLayout.LayoutParams(
                0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ))
            return item
        }

        var playing = false
        var playItem: android.widget.LinearLayout? = null
        playItem = act(R.drawable.ic_play, L.s("播放")) {
            if (!player.hasAudio) { toast(L.s("这段音频已不存在")) } else {
                if (!lyricBuilt) buildLyric(player.duration)
                if (lyricViews.isNotEmpty()) showLyric()
                player.toggle()
                playing = player.playing
            }
        }
        player.onTick = { pos, total, isPlaying ->
            updateBar(pos, total)
            updateLyric(pos, true)
            playing = isPlaying
            playItem?.let { item ->
                (item.getChildAt(0) as? ImageView)?.setImageResource(
                    if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
                )
                (item.getChildAt(1) as? TextView)?.text = if (isPlaying) L.s("暂停") else L.s("播放")
            }
            if (!isPlaying && total > 0 && pos >= total) hideLyric()
        }
        updateBar(0, player.duration)
        act(R.drawable.ic_copy_small, L.s("复制")) { copy(note.text); toast(L.s("已复制全文")) }
        if (hasSeg) act(R.drawable.ic_retry, L.s("重转")) {
            dialogRef?.dismiss()
            pickSegments(note)
        }
        if (hasSeg) act(R.drawable.ic_export, L.s("导出")) {
            val n = SegmentStore.exportSession(this, SegmentStore.dirOf(filesDir, note.segmentDir))
            toast(if (n > 0) L.t("已导出 $n 段到${SegmentStore.exportHint()}","Exported $n segments to ${SegmentStore.exportHint()}") else L.s("没有可导出的音频"))
        }

        // ---------- 全部复制 ----------
        val copyBtn = TextView(this).apply {
            text = L.s("全部复制")
            textSize = 15.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER
            setTextColor(getColor(R.color.mic_ink))
            setBackgroundResource(R.drawable.bg_btn_primary)
            setOnClickListener { copy(note.text) }
        }
        root.addView(copyBtn, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT, dp(52)
        ).apply { topMargin = dp(8) })

        val dlg = android.app.Dialog(this, android.R.style.Theme_Material_NoActionBar)
        dlg.setContentView(root)
        dlg.setCanceledOnTouchOutside(false)
        dlg.setOnDismissListener { player.release() }
        dlg.show()
        dlg.window?.let { w ->
            w.setLayout(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
            w.setBackgroundDrawableResource(R.color.bg_deep)
        }
        dialogRef = dlg
    }

    private var renderTagsRef: (() -> Unit)? = null

    private fun fmtMs(ms: Int): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun mmss(ms: Int): String {
        val sec = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(sec / 60, sec % 60)
    }

    private fun hasSegments(note: Note): Boolean {
        if (note.segmentDir.isBlank()) return false
        return SegmentStore.listWavs(SegmentStore.dirOf(filesDir, note.segmentDir)).isNotEmpty()
    }

    /** 勾选要重转的分段 */
    /** 整屏看文字：字号大、可滚动、可选中复制 */
    private fun showReader(note: Note) {
        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.reader_bg))
            setPadding(dp(20), dp(18), dp(20), dp(12))
        }
        val title = TextView(this).apply {
            text = L.s("听写全文")
            textSize = 18f
            setTextColor(getColor(R.color.text_primary))
        }
        val meta = TextView(this).apply {
            text = L.t("${fmtDate(note.createdAt)} · ${formatDuration(note.durationMs)} · ${note.text.length} 字","${fmtDate(note.createdAt)} · ${formatDuration(note.durationMs)} · ${note.text.length} chars")
            textSize = 12f
            setTextColor(getColor(R.color.text_secondary))
            setPadding(0, dp(4), 0, dp(10))
        }
        val bodyText = TextView(this).apply {
            text = bodyOf(note)
            textSize = 17f
            setLineSpacing(dp(8).toFloat(), 1f)
            setTextColor(getColor(R.color.text_primary))
            setTextIsSelectable(true)
            setPadding(0, 0, 0, dp(16))
        }
        val scroll = android.widget.ScrollView(this).apply { addView(bodyText) }
        val bar = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.END
            setPadding(0, dp(8), 0, 0)
        }
        val reader = android.app.Dialog(this)
        fun close() = reader.dismiss()
        val copyBtn = TextView(this).apply {
            text = L.s("复制全文")
            textSize = 13f
            gravity = android.view.Gravity.CENTER
            setTextColor(getColor(R.color.accent))
            setBackgroundResource(R.drawable.bg_chip)
            setPadding(dp(18), dp(9), dp(18), dp(9))
            setOnClickListener { copy(note.text) }
        }
        val closeBtn = TextView(this).apply {
            text = L.s("关闭")
            textSize = 13f
            gravity = android.view.Gravity.CENTER
            setTextColor(getColor(R.color.text_primary))
            setBackgroundResource(R.drawable.bg_chip)
            setPadding(dp(18), dp(9), dp(18), dp(9))
            setOnClickListener { close() }
        }
        bar.addView(copyBtn)
        bar.addView(android.view.View(this).apply { layoutParams = android.widget.LinearLayout.LayoutParams(dp(8), 1) })
        bar.addView(closeBtn)
        root.addView(title)
        root.addView(meta)
        root.addView(scroll, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        root.addView(bar)
        reader.setContentView(root)
        reader.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
            setDimAmount(0.9f)
        }
        reader.show()
        reader.window?.apply {
            setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
        }
    }

    /** 多选已有标签，也可以现场输入新建 */
    private fun pickTags(note: Note, current: List<String>, onDone: (List<String>) -> Unit) {
        val pool = TagStore.all().toMutableList()
        val selected = LinkedHashSet(current)
        val wrap = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
        }
        val input = android.widget.EditText(this).apply {
            hint = L.s("新建标签，如「Q4 复盘」")
            isSingleLine = true
            textSize = 13f
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_dim))
            setBackgroundResource(R.drawable.bg_search)
            setPadding(dp(12), 0, dp(12), 0)
        }
        fun render() {
            wrap.removeAllViews()
            var row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
            }
            wrap.addView(row)
            val listAll = pool.distinct()
            for (tag in listAll) {
                val c = chip(tag, selected.contains(tag), false) {
                    if (selected.contains(tag)) selected.remove(tag) else selected.add(tag)
                    render()
                }
                c.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
                val params = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8); bottomMargin = dp(8) }
                var sum = 0
                for (i in 0 until row.childCount) sum += row.getChildAt(i).measuredWidth + dp(8)
                if (sum + c.measuredWidth > resources.displayMetrics.widthPixels - dp(80)) {
                    row = android.widget.LinearLayout(this).apply {
                        orientation = android.widget.LinearLayout.HORIZONTAL
                    }
                    wrap.addView(row)
                }
                row.addView(c, params)
            }
            if (listAll.isEmpty()) {
                row.addView(TextView(this).apply {
                    text = L.s("还没有标签，下面输入框里新建一个")
                    textSize = 12f
                    setTextColor(getColor(R.color.text_dim))
                })
            }
        }
        render()
        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(4))
        }
        root.addView(wrap)
        val addRow = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        addRow.addView(input, android.widget.LinearLayout.LayoutParams(0, dp(42), 1f))
        val addBtn = TextView(this).apply {
            text = L.s("添加")
            textSize = 13f
            setTextColor(getColor(R.color.accent))
            setBackgroundResource(R.drawable.bg_chip_sel)
            gravity = android.view.Gravity.CENTER
            setPadding(dp(14), dp(9), dp(14), dp(9))
            setOnClickListener {
                val name = input.text.toString().trim().take(12)
                if (name.isBlank()) return@setOnClickListener
                TagStore.add(name)
                pool.add(name)
                selected.add(name)
                input.setText("")
                render()
            }
        }
        addRow.addView(addBtn, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8) })
        root.addView(addRow)
        root.addView(TextView(this).apply {
            text = L.s("长按标签可以改名或删除")
            textSize = 11f
            setTextColor(getColor(R.color.text_faint))
            setPadding(0, dp(8), 0, 0)
        })
        MaterialAlertDialogBuilder(this)
            .setTitle(L.s("标签"))
            .setView(root)
            .setPositiveButton(L.s("完成")) { _, _ -> onDone(selected.toList()) }
            .setNegativeButton(L.s("清空这条的标签")) { _, _ -> onDone(emptyList()) }
            .show()
    }

    private fun pickSegments(note: Note) {
        val dir = SegmentStore.dirOf(filesDir, note.segmentDir)
        val files = SegmentStore.listWavs(dir)
        if (files.isEmpty()) {
            toast(L.s("这条记录没有留下音频"))
            return
        }
        val labels = files.mapIndexed { i, f ->
            L.t("第 ${i + 1} 段 · ${SegmentStore.durationSec(f)} 秒","Segment ${i + 1} · ${SegmentStore.durationSec(f)} s")
        }.toTypedArray()
        val checked = BooleanArray(files.size) { true }
        MaterialAlertDialogBuilder(this)
            .setTitle(L.s("选择要重转的分段"))
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton(L.s("开始重转")) { _, _ ->
                val picked = files.filterIndexed { i, _ -> checked[i] }
                if (picked.isEmpty()) {
                    toast(L.s("一段都没选"))
                } else {
                    retranscribe(note, picked)
                }
            }
            .setNegativeButton(L.s("取消"), null)
            .show()
    }

    private fun retranscribe(note: Note, picked: List<java.io.File>) {
        val dir = SegmentStore.dirOf(filesDir, note.segmentDir)
        val allFiles = SegmentStore.listWavs(dir)
        val oldMap = Note.segMapOf(note.segTexts)
        // 老记录没存分段对应：先把所有段都转一遍，重建“哪段是哪句”，否则没法只换选中的那段
        val needRebuild = oldMap.isEmpty() || allFiles.none { oldMap.containsKey(it.name) }
        val targets = if (needRebuild) allFiles else picked
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (needRebuild) L.s("重建分段对应…") else L.s("重转中…"))
            .setMessage(
                if (needRebuild) L.t("这条是旧记录，没记分段文字，需要先把 ${targets.size} 段都转一遍（约 1-3 分钟）","Legacy note without per-segment text: all ${targets.size} segments must be transcribed (about 1–3 min)")
                else L.t("正在重转 ${targets.size} 段，请稍候","Re-transcribing ${targets.size} segments, please wait")
            )
            .setCancelable(false)
            .show()
        io.execute {
            val offline = ModelRepo.installedOffline()
            if (offline == null || !AsrEngine.loadOffline(offline)) {
                runOnUiThread {
                    dialog.dismiss()
                    toast(L.s("精转模型没装好，先去设置里装"))
                }
                return@execute
            }
            val newMap = LinkedHashMap(oldMap)
            val pickedTexts = LinkedHashMap<String, String>()
            targets.forEach { f ->
                val audio = SegmentStore.readWavSamples(f)
                val segs = AudioSplit.bySilence(audio, 16000)
                val sb = StringBuilder()
                segs.forEach { seg ->
                    val raw = AsrEngine.transcribeOffline(seg)
                    if (!raw.isNullOrBlank()) {
                        var t = if (Prefs.removeFillers) TextPost.stripFillers(raw) else raw
                        t = if (Prefs.punctuate) TextPost.punctuateByPauses(t, seg, 16000) else TextPost.tidy(t)
                        t = Hotwords.fix(TextPost.capitalizeLatin(t))
                        if (t.isNotBlank()) {
                            if (sb.isNotEmpty()) sb.append(' ')
                            sb.append(t)
                        }
                    }
                }
                val txt = sb.toString().trim()
                newMap[f.name] = txt
                if (picked.any { it.name == f.name }) pickedTexts[f.name] = txt
            }
            // 整条正文 = 按音频顺序把各段文字拼起来，没重转的段保持原样
            val newText = allFiles.map { newMap[it.name] ?: "" }.filter { it.isNotBlank() }
                .joinToString(" ").trim()
            runOnUiThread {
                dialog.dismiss()
                showRetransResult(
                    note = note,
                    result = pickedTexts.values.joinToString("\n\n"),
                    newText = newText,
                    newMap = newMap,
                    segCount = allFiles.size
                )
            }
        }
    }

    /** 重转结果：只替换选中的那几段，其余段落原样保留 */
    private fun showRetransResult(
        note: Note,
        result: String,
        newText: String,
        newMap: MutableMap<String, String>,
        segCount: Int
    ) {
        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(6))
        }
        val body = TextView(this).apply {
            text = result.ifBlank { L.s("这几段没识别出内容") }
            textSize = 14f
            setLineSpacing(dp(5).toFloat(), 1f)
            setTextColor(getColor(R.color.text_primary))
            setTextIsSelectable(true)
        }
        val scroll = android.widget.ScrollView(this).apply { addView(body) }
        root.addView(scroll, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT, dp(200)
        ))
        val hint = TextView(this).apply {
            text = L.t("「替换」只把这段结果写回对应的那段音频，整条共 $segCount 段，其他段文字原样保留。","Replace writes results back only for these segments (of $segCount); other segments stay unchanged.")
            textSize = 11f
            setTextColor(getColor(R.color.text_secondary))
            setPadding(0, dp(8), 0, dp(4))
        }
        root.addView(hint)

        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle(L.s("重转结果"))
            .setView(root)
            .show()
        fun bar(label: String, accent: Boolean, action: () -> Unit): TextView =
            TextView(this).apply {
                text = label
                textSize = 13f
                gravity = android.view.Gravity.CENTER
                setPadding(dp(6), dp(11), dp(6), dp(11))
                setBackgroundResource(R.drawable.bg_pill)
                setTextColor(getColor(if (accent) R.color.accent else R.color.text_primary))
                setOnClickListener { action() }
            }
        val row = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
        }
        val copyBtn = bar(L.s("复制"), false) { copy(result) }
        val replaceBtn = bar(L.s("替换这一段"), true) {
            HistoryStore.updateTextAndSegs(note.id, newText, Note.segJsonOf(newMap))
            dlg.dismiss()
            reload()
            toast(L.s("已把这几段换成新结果，其他段没动"))
        }
        val closeBtn = bar(L.s("关闭"), false) { dlg.dismiss() }
        val lp = { i: Int ->
            android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) marginStart = dp(8)
            }
        }
        row.addView(copyBtn, lp(0))
        row.addView(replaceBtn, lp(1))
        row.addView(closeBtn, lp(2))
        root.addView(row, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })
    }

    private fun copy(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(L.s("声笺"), text))
        toast(L.s("已复制"))
    }

    private fun share(text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(intent, L.s("分享")))
    }

    private fun formatDuration(ms: Long): String {
        val sec = ms / 1000
        return if (sec >= 60) L.t("${sec / 60}分${sec % 60}秒","${sec / 60}m ${sec % 60}s") else L.t("${sec}秒","${sec}s")
    }

    /** 今天/昨天 HH:mm，更早用 M月d日 HH:mm */
    private fun fmtDate(ts: Long): String {
        val now = Calendar.getInstance()
        val t = Calendar.getInstance().apply { timeInMillis = ts }
        val clock = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
        val sameDay = now.get(Calendar.YEAR) == t.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) == t.get(Calendar.DAY_OF_YEAR)
        val y = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
        val isYest = y.get(Calendar.YEAR) == t.get(Calendar.YEAR) &&
            y.get(Calendar.DAY_OF_YEAR) == t.get(Calendar.DAY_OF_YEAR)
        return when {
            sameDay -> L.t("今天 $clock","Today $clock")
            isYest -> L.t("昨天 $clock","Yesterday $clock")
            else -> SimpleDateFormat(L.s("M月d日 HH:mm"), Locale.getDefault()).format(Date(ts))
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private inner class NoteAdapter : RecyclerView.Adapter<NoteAdapter.Holder>() {

        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val title: TextView = view.findViewById(R.id.tvTitle)
            val meta: TextView = view.findViewById(R.id.tvMeta)
            val body: TextView = view.findViewById(R.id.tvBody)
            val segBadge: TextView = view.findViewById(R.id.tvSegBadge)
            val tagRow: android.widget.LinearLayout = view.findViewById(R.id.tagRow)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_note, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val n = items[position]
            holder.title.text = n.title
            holder.title.visibility = if (n.title.isBlank()) View.GONE else View.VISIBLE
            val segCount = if (n.segmentDir.isBlank()) 0 else
                SegmentStore.listWavs(SegmentStore.dirOf(filesDir, n.segmentDir)).size
            holder.body.text = bodyOf(n)
            holder.meta.text = "${fmtDate(n.createdAt)} · ${formatDuration(n.durationMs)}" +
                if (n.text.isBlank()) L.s(" · 没识别出文字") else ""
            holder.segBadge.visibility = if (segCount > 0) View.VISIBLE else View.GONE
            holder.segBadge.text = if (segCount > 1) L.t("$segCount 段","$segCount segments") else L.s("1 段音频")
            holder.tagRow.removeAllViews()
            n.tags.take(3).forEach { t ->
                holder.tagRow.addView(TextView(this@HistoryActivity).apply {
                    text = t
                    textSize = 11.5f
                    setTextColor(getColor(R.color.accent))
                    setBackgroundResource(R.drawable.bg_tag)
                    setPadding(dp(9), dp(4), dp(9), dp(4))
                }, lp(6))
            }
            if (n.tags.size > 3) {
                holder.tagRow.addView(TextView(this@HistoryActivity).apply {
                    text = "+${n.tags.size - 3}"
                    textSize = 11f
                    setTextColor(getColor(R.color.text_dim))
                }, lp(4))
            }
            holder.tagRow.visibility = if (n.tags.isEmpty()) View.GONE else View.VISIBLE
            holder.itemView.setOnClickListener { showDetail(n) }
        }
    }
}
