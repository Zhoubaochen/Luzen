package com.luzen

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder

import com.google.android.material.progressindicator.LinearProgressIndicator
import java.util.concurrent.Executors

/**
 * 设置页同时承担“模型仓库”的职责：
 * 下载 / 占用空间 / 删除 / 从本地 .tar.bz2 导入。
 */
class SettingsActivity : AppCompatActivity() {
    private var uiLangEn = false

    private lateinit var container: LinearLayout
    private lateinit var tvStorage: TextView
    private lateinit var switchLive: SimpleSwitch
    private lateinit var switchPunct: SimpleSwitch
    private lateinit var switchFillers: SimpleSwitch
    private lateinit var switchPrecision: SimpleSwitch
    private lateinit var switchAutoCopy: SimpleSwitch
    private lateinit var switchStrict: SimpleSwitch
    private lateinit var switchTermFix: SimpleSwitch
    private lateinit var tvSegmentValue: TextView
    private lateinit var tvSceneValue: TextView
    private lateinit var tvSegmentStorage: TextView
    private lateinit var tvLanguageValue: TextView

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var downloadingId: String? = null

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importModel(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        L.en = Prefs.lang == "en"
        uiLangEn = L.en
        try {
            setContentView(R.layout.activity_settings)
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

        container = findViewById(R.id.modelsContainer)
        tvStorage = findViewById(R.id.tvStorage)
        switchLive = findViewById(R.id.switchLive)
        switchPunct = findViewById(R.id.switchPunct)
        switchFillers = findViewById(R.id.switchFillers)
        switchPrecision = findViewById(R.id.switchPrecision)
        switchAutoCopy = findViewById(R.id.switchAutoCopy)
        switchStrict = findViewById(R.id.switchStrict)
        switchTermFix = findViewById(R.id.switchTermFix)
        tvSegmentValue = findViewById(R.id.tvSegmentValue)
        tvSegmentStorage = findViewById(R.id.tvSegmentStorage)
        tvLanguageValue = findViewById(R.id.tvLanguageValue)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnImport).setOnClickListener {
            if (Prefs.strictOffline) toast(L.s("严格离线模式下不联网；本地导入仍然可用"))
            picker.launch(arrayOf("*/*"))
        }

        switchLive.isChecked = Prefs.livePartial
        switchPunct.isChecked = Prefs.punctuate
        switchFillers.isChecked = Prefs.removeFillers
        switchPrecision.isChecked = Prefs.highPrecision
        switchAutoCopy.isChecked = Prefs.autoCopy
        switchStrict.isChecked = Prefs.strictOffline
        switchTermFix.isChecked = Prefs.termFix
        tvSegmentValue.text = L.t("${Prefs.segmentMinutes} 分钟","${Prefs.segmentMinutes} min")
        tvSceneValue = findViewById(R.id.tvSceneValue)
        tvSceneValue.text = sceneLabel()
        findViewById<View>(R.id.rowScene).setOnClickListener { pickScene() }
        findViewById<View>(R.id.rowLanguage).setOnClickListener { pickLanguage() }
        tvLanguageValue.text = if (L.en) "English" else "中文"
        findViewById<View>(R.id.rowSegment).setOnClickListener { pickSegmentMinutes() }
        findViewById<View>(R.id.rowSegments).setOnClickListener { manageSegments() }

        switchLive.setOnCheckedChangeListener { v -> Prefs.livePartial = v }
        switchPunct.setOnCheckedChangeListener { v -> Prefs.punctuate = v }
        switchFillers.setOnCheckedChangeListener { v -> Prefs.removeFillers = v }
        switchPrecision.setOnCheckedChangeListener { v -> Prefs.highPrecision = v }
        switchAutoCopy.setOnCheckedChangeListener { v -> Prefs.autoCopy = v }
        switchTermFix.setOnCheckedChangeListener { v -> Prefs.termFix = v }
        switchStrict.setOnCheckedChangeListener { v ->
            Prefs.strictOffline = v
            rebuildModels()
        }

        findViewById<View>(R.id.btnHotwords).setOnClickListener { editHotwords() }
        findViewById<View>(R.id.btnCorrections)?.setOnClickListener { editCorrections() }
        findViewById<View>(R.id.btnSelfTest).setOnClickListener { selfTest() }
        findViewById<View>(R.id.btnCrashLog).setOnClickListener { showCrashLog() }
        refreshSegmentStorage()
        rebuildModels()
    }

    override fun onResume() {
        super.onResume()
        if (uiLangEn != L.en) { recreate() }
    }

    private fun sceneLabel(): String = when (Prefs.scene) {
        0 -> L.s("速记")
        1 -> L.s("讨论")
        else -> L.s("会议")
    }

    private fun pickLanguage() {
        val labels = arrayOf("中文", "English")
        MaterialAlertDialogBuilder(this)
            .setTitle(L.t("界面语言", "Language"))
            .setItems(labels) { _, which ->
                val code = if (which == 0) "zh" else "en"
                if (Prefs.lang != code) {
                    Prefs.lang = code
                    L.en = code == "en"
                    recreate()
                }
            }
            .show()
    }

    private fun pickScene() {
        val labels = arrayOf(L.s("速记 · 停顿 0.6s 断句"), L.s("讨论 · 停顿 1.2s 断句"), L.s("会议 · 停顿 2s 断句"))
        MaterialAlertDialogBuilder(this)
            .setTitle(L.s("默认场景"))
            .setItems(labels) { _, which ->
                Prefs.scene = which
                tvSceneValue.text = sceneLabel()
            }
            .show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun refreshSegmentStorage() {
        try {
            val list = SegmentStore.sessions(filesDir)
            val mb = list.sumOf { SegmentStore.sizeMb(it) }
            val count = list.sumOf { SegmentStore.listWavs(it).size }
            tvSegmentStorage.text = if (list.isEmpty()) L.s("没有") else L.t("$count 段 · $mb MB · 可导出","$count segments · $mb MB · exportable")
        } catch (t: Throwable) {
            tvSegmentStorage.text = L.s("读取失败")
        }
    }

    /** 分段音频在哪、有多少、要不要清 */
    private fun manageSegments() {
        val list = SegmentStore.sessions(filesDir)
        if (list.isEmpty()) {
            MaterialAlertDialogBuilder(this)
                .setTitle(L.s("没有保留的音频"))
                .setMessage(L.s("录音每满一段会存一份 16k WAV 到 App 私有目录：\n/data/data/com.luzen/files/segments/<场次>/\n文件管理器看不见，这里可以逐段精转、删除，或导出到手机「下载」目录取出来。"))
                .setPositiveButton(L.s("知道了"), null)
                .show()
            return
        }
        val labels = list.map { dir ->
            val parts = SegmentStore.listWavs(dir).size
            L.s("%s · %d 段 · %d MB").format(
                java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(dir.name.toLongOrNull() ?: 0L)),
                parts, SegmentStore.sizeMb(dir)
            )
        }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(L.s("保留的分段音频"))
            .setItems(labels) { _, which -> manageSession(list[which]) }
            .setPositiveButton(L.s("导出到下载")) { _, _ ->
                toast(L.t("正在导出 ${list.size} 场音频…","Exporting ${list.size} sessions…"))
                io.execute {
                    var total = 0
                    list.forEach { d -> total += SegmentStore.exportSession(this, d) }
                    main.post {
                        if (total > 0) toast(L.t("已导出 $total 段到${SegmentStore.exportHint()}","Exported $total segments to ${SegmentStore.exportHint()}"))
                        else toast(L.s("导出失败，可能是存储空间不足"))
                    }
                }
            }
            .setNeutralButton(L.s("全部删除")) { _, _ ->
                SegmentStore.root(filesDir).deleteRecursively()
                refreshSegmentStorage()
                toast(L.s("已清空所有保留音频，文字记录不受影响"))
            }
            .setNegativeButton(L.s("关闭"), null)
            .show()
    }

    private fun manageSession(dir: java.io.File) {
        val files = SegmentStore.listWavs(dir)
        if (files.isEmpty()) {
            toast(L.s("这场已经没有音频了"))
            refreshSegmentStorage()
            return
        }
        val labels = files.mapIndexed { i, f ->
            L.t("第 ${i + 1} 段 · ${formatSec(SegmentStore.durationSec(f))}","Segment ${i + 1} · ${formatSec(SegmentStore.durationSec(f))}")
        }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(L.t("这场共 ${files.size} 段 · ${dir.name}","${files.size} segments · ${dir.name}"))
            .setItems(labels) { _, which -> segmentActions(files[which], which + 1, dir) }
            .setPositiveButton(L.s("导出这场")) { _, _ ->
                io.execute {
                    val n = SegmentStore.exportSession(this, dir)
                    main.post { toast(if (n > 0) L.t("已导出 $n 段到${SegmentStore.exportHint()}","Exported $n segments to ${SegmentStore.exportHint()}") else L.s("导出失败")) }
                }
            }
            .setNeutralButton(L.s("删整场")) { _, _ ->
                dir.deleteRecursively()
                refreshSegmentStorage()
                toast(L.s("已删除这一场的全部音频"))
            }
            .setNegativeButton(L.s("关闭"), null)
            .show()
    }

    private fun segmentActions(file: java.io.File, index: Int, dir: java.io.File) {
        MaterialAlertDialogBuilder(this)
            .setTitle(L.t("第 $index 段 · ${formatSec(SegmentStore.durationSec(file))}","Segment $index · ${formatSec(SegmentStore.durationSec(file))}"))
            .setMessage(L.s("可以现在重转这一段，或者把音频删掉（文字记录不受影响）。"))
            .setPositiveButton(L.s("精转这段")) { _, _ -> transcribeSegment(file, index, dir) }
            .setNeutralButton(L.s("删除音频")) { _, _ ->
                file.delete()
                if (SegmentStore.listWavs(dir).isEmpty()) dir.deleteRecursively()
                refreshSegmentStorage()
                toast(L.s("已删除这段音频"))
            }
            .setNegativeButton(L.s("取消"), null)
            .show()
    }

    private fun transcribeSegment(file: java.io.File, index: Int, dir: java.io.File) {
        toast(L.t("正在精转第 $index 段…","Re-transcribing segment $index…"))
        io.execute {
            val offline = ModelRepo.installedOffline()
            val ready = offline != null && (AsrEngine.isOfflineReady() || AsrEngine.loadOffline(offline))
            if (!ready) {
                main.post { toast(L.t("精转模型没装好或加载失败：${AsrEngine.lastError.ifBlank { "未知" }}","Re-transcription model missing or failed to load: ${AsrEngine.lastError.ifBlank { "unknown" }}")) }
                return@execute
            }
            val audio = SegmentStore.readWavSamples(file)
            val sb = StringBuilder()
            AudioSplit.bySilence(audio, 16000).forEach { seg ->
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
            val text = sb.toString().trim()
            main.post {
                if (text.isBlank()) {
                    toast(L.s("这段没识别出内容"))
                } else {
                MaterialAlertDialogBuilder(this)
                    .setTitle(L.t("第 $index 段 · 精转结果","Segment $index · result"))
                    .setMessage(text)
                    .setPositiveButton(L.s("复制")) { _, _ ->
                        val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText(L.s("声笺"), text))
                        toast(L.s("已复制"))
                    }
                    .setNegativeButton(L.s("关闭"), null)
                    .show()
                }
            }
        }
    }

    private fun formatSec(sec: Int): String =
        if (sec >= 60) L.t("${sec / 60} 分 ${sec % 60} 秒","${sec / 60} min ${sec % 60} s") else L.t("$sec 秒","$sec s")

    private fun pickSegmentMinutes() {
        val options = arrayOf(2, 3, 4, 5, 6, 8, 10)
        val labels = options.map { L.t("$it 分钟","$it min") }.toTypedArray()
        val current = options.indexOf(Prefs.segmentMinutes).let { if (it < 0) 2 else it }
        MaterialAlertDialogBuilder(this)
            .setTitle(L.s("每段多少分钟封一次"))
            .setSingleChoiceItems(labels, current) { dialog, which ->
                val v = options[which]
                Prefs.segmentMinutes = v
                tvSegmentValue.text = L.t("$v 分钟","$v min")
                toast(L.t("下次录音起按 $v 分钟一段","Next recording splits every $v min"))
                dialog.dismiss()
            }
            .setNegativeButton(L.s("取消"), null)
            .show()
    }

    private fun selfTest() {
        toast(L.s("引擎自检中…"))
        io.execute {
            val lines = ArrayList<String>()
            val streaming = ModelRepo.installedStreaming()
            val offline = ModelRepo.installedOffline()
            if (streaming == null) {
                lines.add(L.s("流式模型：未安装"))
            } else {
                val t0 = System.currentTimeMillis()
                val ok = try { AsrEngine.loadStreaming(streaming) } catch (t: Throwable) { false }
                val loadMs = System.currentTimeMillis() - t0
                lines.add(L.s("流式模型：") + (if (ok) L.t("加载成功（$loadMs ms）","loaded ($loadMs ms)") else L.s("加载失败 → ") + AsrEngine.lastError))
                if (ok) {
                    AsrEngine.resetDebug()
                    val streamOk = AsrEngine.startUtterance()
                    lines.add(L.s("实时流：") + (if (streamOk) L.s("创建成功") else L.s("创建失败 → ") + AsrEngine.lastError))
                    if (streamOk) {
                        // 喂 1 秒正弦 + 1 秒静音，验证解码链路能跑通（内容无意义，只看有没有输出/报错）
                        val tone = FloatArray(16000) { i -> (0.3f * kotlin.math.sin(2.0 * Math.PI * 440.0 * i / 16000.0)).toFloat() }
                        repeat(2) { try { AsrEngine.accept(tone) } catch (t: Throwable) { lines.add(L.s("解码异常：") + t.message) } }
                        val txt = try { AsrEngine.partialText() } catch (t: Throwable) { "" }
                        lines.add(L.t("解码：块 ${AsrEngine.debugChunks} · 次数 ${AsrEngine.debugDecodes} · 输出 ${txt.length} 字","Decode: ${AsrEngine.debugChunks} chunks · ${AsrEngine.debugDecodes} runs · ${txt.length} chars"))
                        lines.add(L.t("引擎错误：${AsrEngine.lastError.ifBlank { "无" }}","Engine error: ${AsrEngine.lastError.ifBlank { "none" }}"))
                        AsrEngine.resetStream()
                    }
                }
            }
            if (offline == null) {
                lines.add(L.s("精转模型：未安装"))
            } else {
                val ok = try { AsrEngine.loadOffline(offline) } catch (t: Throwable) { false }
                // 明确报出“到底在用哪个模型”，避免装了新的却还在跑旧的
                val dir = ModelRepo.dirOf(offline)
                val modelSize = try { java.io.File(dir, "model.int8.onnx").length() / 1048576 } catch (t: Throwable) { 0L }
                lines.add(L.s("精转模型：") + (if (ok) L.s("加载成功") else L.s("加载失败 → ") + AsrEngine.lastError))
                lines.add(L.t("精转在用：${offline.title}（${offline.kind} · ${modelSize} MB）","Offline in use: ${offline.title} (${offline.kind} · ${modelSize} MB)"))
                lines.add(L.t("精转首选：${Prefs.preferredOfflineModel ?: "自动（优先 SenseVoice）"}","Preferred offline: ${Prefs.preferredOfflineModel ?: "auto (SenseVoice first)"}"))
            }
            lines.add(L.t("术语写法统一：${Hotwords.EN_TERMS.size} 个英文术语 + 自定义词","Term normalization: ${Hotwords.EN_TERMS.size} English terms + custom"))
            lines.add(L.s("术语写法统一：") + (if (Prefs.termFix) L.s("已开启") else L.s("已关闭")))
            main.post {
                MaterialAlertDialogBuilder(this)
                    .setTitle(L.s("引擎自检"))
                    .setMessage(lines.joinToString("\n"))
                    .setPositiveButton(L.s("复制")) { _, _ ->
                        val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText(L.s("自检"), lines.joinToString("\n")))
                        toast(L.s("已复制"))
                    }
                    .setNegativeButton(L.s("关闭"), null)
                    .show()
            }
        }
    }

    private fun showCrashLog() {
        val log = App.crashLog(this)
        if (log == null) {
            toast(L.s("没有崩溃记录"))
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(L.s("上次崩溃"))
            .setMessage(log.take(2000))
            .setPositiveButton(L.s("复制")) { _, _ ->
                val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText(L.s("崩溃"), log))
                toast(L.s("已复制，直接发给我"))
                App.clearCrashLog(this)
            }
            .setNeutralButton(L.s("清除")) { _, _ -> App.clearCrashLog(this) }
            .setNegativeButton(L.s("关闭"), null)
            .show()
    }

    private fun editCorrections() {
        val input = android.widget.EditText(this).apply {
            setText(Prefs.customCorrections)
            setTextColor(getColor(R.color.text_primary))
            hint = L.s("一行一条：「错字=正确写法」，比如 在座=在做")
            setHintTextColor(getColor(R.color.text_secondary))
            setPadding(48, 32, 48, 32)
            minLines = 3
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(L.s("同音纠正表"))
            .setMessage(L.t("识别出来是这些错字就整词换成你写的样子。\n\n内置 ${Corrections.builtinCount()} 条已经默认生效","Recognized words here are replaced with your spelling.\n\n${Corrections.builtinCount()} built-in rules already apply") +
                L.s("（异体字，加上「接口/登录/校验/组件库/字段」这类最常见的行业误听），这里只需要补你自己的。") +
                L.s("\n纯文本替换，不耗电、不影响语速，长词优先。"))
            .setView(input)
            .setPositiveButton(L.s("保存")) { _, _ ->
                Prefs.customCorrections = input.text.toString().trim()
                val n = Corrections.customPairs().size
                toast(if (n > 0) L.t("已保存 $n 条纠正","Saved $n corrections") else L.s("已清空纠正表"))
            }
            .setNegativeButton(L.s("取消"), null)
            .show()
    }

    private fun editHotwords() {
        val builtin = Hotwords.ZH_TERMS.size + Hotwords.EN_TERMS.size
        val input = android.widget.EditText(this).apply {
            setText(Prefs.customHotwords)
            setTextColor(getColor(R.color.text_primary))
            hint = L.s("一行一个词，比如 A100、拉取变更、卡点")
            setHintTextColor(getColor(R.color.text_secondary))
            setPadding(48, 32, 48, 32)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(L.s("自定义热词"))
            .setMessage(L.t("内置 $builtin 个软件开发术语，已经默认生效。这里再加你团队的私有术语，中文会用于实时加权，英文会用于写法统一。","$builtin built-in software terms already apply. Add your team's private terms here: Chinese ones boost live recognition, English ones normalize spelling."))
            .setView(input)
            .setPositiveButton(L.s("保存")) { _, _ ->
                Prefs.customHotwords = input.text.toString().trim()
                toast(L.s("已保存，重新开始听写后生效"))
            }
            .setNegativeButton(L.s("取消"), null)
            .show()
    }

    private fun rebuildModels() {
        container.removeAllViews()
        var totalMb = 0L
        val ordered = listOf(Models.senseVoice, Models.streaming, Models.paraformer)
        ordered.forEachIndexed { i, spec ->
            val installed = ModelRepo.isInstalled(spec)
            if (installed) totalMb += ModelRepo.installedSizeMb(spec)
            if (i > 0) container.addView(View(this).apply { setBackgroundColor(0xFF172724.toInt()) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)))
            container.addView(modelRow(spec, installed))
        }
        tvStorage.text = L.t("模型占用：${totalMb} MB（都在应用私有目录，卸载即清除）","Model storage: ${totalMb} MB (app-private; cleared on uninstall)")
    }

    private fun modelRow(spec: ModelSpec, installed: Boolean): View {
        val row = LayoutInflater.from(this).inflate(R.layout.item_model, container, false)
        val title = row.findViewById<TextView>(R.id.tvTitle)
        val sub = row.findViewById<TextView>(R.id.tvSub)
        val action = row.findViewById<TextView>(R.id.btnAction)
        val progress = row.findViewById<LinearProgressIndicator>(R.id.progress)

        title.text = spec.title
        val engine = spec.subtitle.substringBefore(" · ")
        val sizeMb = if (installed) ModelRepo.installedSizeMb(spec) else spec.approxMb
        sub.text = "$engine · $sizeMb MB · " + if (installed) L.s("已安装") else L.s("未安装")

        val offline = spec.kind != ModelKind.STREAMING_ZIPFORMER
        val preferred = Prefs.preferredOfflineModel == spec.id
        when {
            downloadingId == spec.id -> {
                action.text = L.s("准备中…")
                action.setTextColor(getColor(R.color.text_dim))
                action.setOnClickListener(null)
                progress.visibility = View.VISIBLE
                progress.isIndeterminate = true
            }
            installed && offline && preferred -> {
                action.text = L.s("首选 ›")
                action.setTextColor(getColor(R.color.accent))
                action.setOnClickListener { v ->
                    val menu = android.widget.PopupMenu(this, v)
                    menu.menu.add(0, 1, 0, L.s("取消首选"))
                    menu.menu.add(0, 2, 1, L.s("删除模型"))
                    menu.setOnMenuItemClickListener { item ->
                        when (item.itemId) {
                            1 -> { Prefs.preferredOfflineModel = null; rebuildModels(); true }
                            2 -> { confirmDelete(spec); true }
                            else -> false
                        }
                    }
                    menu.show()
                }
            }
            installed && offline -> {
                action.text = L.s("设为首选")
                action.setTextColor(getColor(R.color.accent))
                action.setOnClickListener {
                    Prefs.preferredOfflineModel = spec.id
                    rebuildModels()
                }
            }
            installed -> {
                action.text = L.s("已安装")
                action.setTextColor(getColor(R.color.text_dim))
                action.setOnClickListener { v ->
                    val menu = android.widget.PopupMenu(this, v)
                    menu.menu.add(0, 2, 1, L.s("删除模型"))
                    menu.setOnMenuItemClickListener { item ->
                        if (item.itemId == 2) { confirmDelete(spec); true } else false
                    }
                    menu.show()
                }
            }
            else -> {
                action.text = L.s("下载")
                action.setTextColor(if (Prefs.strictOffline) getColor(R.color.text_dim) else getColor(R.color.accent))
                action.setOnClickListener {
                    if (Prefs.strictOffline) toast(L.s("严格离线模式已开启，不会联网下载")) else confirmDownload(spec)
                }
                progress.visibility = View.GONE
            }
        }
        return row
    }

    private fun confirmDelete(spec: ModelSpec) {
        MaterialAlertDialogBuilder(this)
            .setTitle(L.t("删除 ${spec.title}？","Delete ${spec.title}?"))
            .setMessage(L.s("删除后需要重新下载才能使用这个引擎。"))
            .setPositiveButton(L.s("删除")) { _, _ ->
                ModelRepo.delete(spec)
                if (Prefs.preferredOfflineModel == spec.id) Prefs.preferredOfflineModel = null
                AsrEngine.releaseAll()
                rebuildModels()
            }
            .setNegativeButton(L.s("取消"), null)
            .show()
    }

    private fun confirmDownload(spec: ModelSpec) {
        MaterialAlertDialogBuilder(this)
            .setTitle(L.t("下载 ${spec.title}","Download ${spec.title}"))
            .setMessage(L.t("约 ${spec.approxMb} MB。模型来自 k2-fsa/sherpa-onnx 官方发布页，下载完成后转写完全离线。","About ${spec.approxMb} MB from k2-fsa/sherpa-onnx. Transcription stays fully offline after download."))
            .setPositiveButton(L.s("开始下载")) { _, _ -> startDownload(spec) }
            .setNegativeButton(L.s("取消"), null)
            .show()
    }

    private fun startDownload(spec: ModelSpec) {
        downloadingId = spec.id
        rebuildModels()
        val row = findRow(spec)
        val state = row?.findViewById<TextView>(R.id.tvState)
        val progress = row?.findViewById<LinearProgressIndicator>(R.id.progress)

        main.post { progress?.apply { visibility = View.VISIBLE; isIndeterminate = true } }

        io.execute {
            try {
                ModelRepo.download(
                    this,
                    spec,
                    onProgress = { done, total ->
                        main.post {
                            if (total > 0) {
                                progress?.isIndeterminate = false
                                progress?.max = 100
                                progress?.setProgressCompat(((done * 100) / total).toInt(), true)
                                state?.text = L.t("下载中 ${done / 1024 / 1024} / ${total / 1024 / 1024} MB","Downloading ${done / 1024 / 1024} / ${total / 1024 / 1024} MB")
                            } else {
                                state?.text = L.t("下载中 ${done / 1024 / 1024} MB","Downloading ${done / 1024 / 1024} MB")
                            }
                        }
                    },
                    onStage = { stage -> main.post { state?.text = stage } }
                )
                main.post {
                    downloadingId = null
                    AsrEngine.releaseAll()
                    rebuildModels()
                    toast(L.t("${spec.title} 安装完成","${spec.title} installed"))
                }
            } catch (t: Throwable) {
                main.post {
                    downloadingId = null
                    rebuildModels()
                    MaterialAlertDialogBuilder(this)
                        .setTitle(L.s("下载失败"))
                        .setMessage(t.message ?: L.s("网络异常，请稍后重试。模型也可以离线导入：见页面底部说明。"))
                        .setPositiveButton(L.s("知道了"), null)
                        .show()
                }
            }
        }
    }

    private fun findRow(spec: ModelSpec): View? {
        for (i in 0 until container.childCount) {
            val v = container.getChildAt(i)
            val t = v.findViewById<TextView>(R.id.tvTitle)?.text?.toString()
            if (t == spec.title) return v
        }
        return null
    }

    private fun importModel(uri: Uri) {
        toast(L.s("正在导入…"))
        io.execute {
            try {
                val spec = ModelRepo.importArchive(this, uri)
                main.post {
                    AsrEngine.releaseAll()
                    rebuildModels()
                    toast(L.t("已导入：${spec.title}","Imported: ${spec.title}"))
                }
            } catch (t: Throwable) {
                main.post { toast(L.t("导入失败：${t.message}","Import failed: ${t.message}")) }
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
    }
}
