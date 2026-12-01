package com.luzen

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 主界面：一颗麦克风按钮，说完直接出文字。
 *
 * 长录音的处理方式是「边录边精转」：录音过程中每攒够一段（约 4 分钟且遇到停顿，
 * 最多 6 分钟硬切），就把这段音频交给另一条线程用离线模型处理，录音继续不中断。
 * 所以录 30 分钟不用录完再等，停止时通常只剩最后一小段。
 */
class MainActivity : AppCompatActivity() {
    private var uiLangEn = false

    private lateinit var btnRecord: View
    private lateinit var wave: WaveformView
    private lateinit var scrollList: android.widget.ScrollView
    private lateinit var segList: LinearLayout
    private lateinit var tvEmptyHint: TextView
    private lateinit var tvStatus: TextView
    private lateinit var statusDot: View
    private lateinit var cardLast: View
    private lateinit var tvLastMeta: TextView
    private lateinit var tvLastTime: TextView
    private lateinit var tvLastBody: TextView
    private lateinit var emptyBlock: View
    private lateinit var actionRow: View
    private lateinit var tvTimer: TextView

    private lateinit var tvLive: TextView
    private lateinit var segBar: LinearLayout
    private lateinit var tvSegInfo: TextView

    /** 一路共用的播放器：同一时刻只播一段 */
    private val player = SegmentPlayer()
    private var playingCard: CardRef? = null

    /** 自动跟随到底部；用户一旦往上滑就暂停跟随，滑回底部再恢复 */
    private var followBottom = true

    private lateinit var sceneRow: LinearLayout
    private lateinit var recordRow: LinearLayout
    private lateinit var btnPause: TextView
    private lateinit var btnStop: TextView
    private lateinit var tvMicHint: TextView
    private lateinit var tvSceneHint: TextView
    private val sceneChips = ArrayList<TextView>()

    /** 录音是否处于暂停（暂停期间不收音频，但一句都没丢） */
    @Volatile private var paused = false
    /** 暂停之前累计的录音时长，用于计时与最终时长 */
    private var elapsedBase = 0L

    /** 实时解码线程：只管流式识别 */
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "luzen-asr") }
    /** 精转线程：只用离线模型，和实时解码并行 */
    private val offlineExec = Executors.newSingleThreadExecutor { r -> Thread(r, "luzen-offline") }
    private val main = Handler(Looper.getMainLooper())

    private var recorder: Recorder? = null
    private var recording = false
    private var starting = false

    /** 当前这一段的实时文本 */
    private val committed = StringBuilder()
    private var partial = ""
    /** 暂停瞬间锁住的屏上文字：暂停期间只显示这段，不收尾重排，恢复后清空 */
    private var pauseFrozenText: String? = null

    /** true = 实时字幕用离线模型整段重转；false = 老式流式逐帧。worker 线程要读，必须 volatile */
    @Volatile private var offlineLive = false
    /** 尚未定稿的音频（只在一个 worker 线程里增删） */
    private val rolling = ArrayList<FloatArray>()
    private var rollingSamples = 0
    private var silentMs = 0
    private var lastPreviewAt = 0L
    private var previewSeq = 0

    /** 已切出去精转的段落：先放实时文本，精转完成后替换成更准的版本 */
    private class Block(val stream: String) {
        /** 封存下来的分段音频，落在磁盘上，删了才算放弃 */
        @Volatile var wav: java.io.File? = null
        var seconds: Int = 0
        @Volatile var offline: String? = null
        @Volatile var done: Boolean = false
        /** 这场录音已经存进历史后，记下对应的 Note.id，精转晚到时好回写 */
        @Volatile var noteId: String? = null
    }

    private class CardRef(
        val header: TextView,
        val body: TextView,
        val polish: TextView,
        val del: TextView,
        val playRow: LinearLayout,
        val playBtn: TextView,
        val seek: android.widget.SeekBar,
        val time: TextView,
        val lyricScroll: android.widget.ScrollView,
        val lyricList: LinearLayout
    ) {
        /** 歌词练习：每行起始毫秒、每行的视图 */
        var lyricTimes: List<Int> = emptyList()
        var lyricViews: List<TextView> = emptyList()
        var lyricIdx: Int = -1
        /**
         * 这张卡对应的段。建卡时还不知道（正在录的那段还没封存），
         * 封段时由 settleCard 填进来。按钮回调必须读这里，
         * 不能在建卡时把 null 闭包进去，否则永远提示"没留音频"。
         */
        @Volatile var block: Block? = null
    }

    private val blocks = ArrayList<Block>()
    private val cardBodies = HashMap<Block, CardRef>()
    private var currentCard: CardRef? = null

    /**
     * 正在录的这一段的卡。只在这里写实时字幕，且 block 非空（已定稿）就绝不再写，
     * 否则精转好的文字会被实时文字盖回去。
     */
    private var liveCard: CardRef? = null
    private var pendingBlock: Block? = null
    private var segDir: java.io.File? = null
    private var segCounter = 0
    private val blockAudio = ArrayList<FloatArray>()
    private var blockSamples = 0

    @Volatile
    private var offlineReady = false

    private var sessionStart = 0L

    /** 界面刷新节流用的时间戳 */
    private var lastUiPushAt = 0L

    /** 实时引擎没起来时只提醒一次，避免刷屏 */
    @Volatile
    private var warnedNoStream = false

    /** 本次录音收到的音频块数量，用来判断麦克风到底有没有出数据 */
    @Volatile
    private var chunkCount = 0

    /** 三套场景参数：速记偏快，讨论折中，会议最准（延迟大，但断句最完整） */
    private fun sceneSilentMs(): Int = when (Prefs.scene) { 0 -> 600; 1 -> 1200; else -> 2000 }
    private fun sceneHardCutSamples(): Int = 16000 * when (Prefs.scene) { 0 -> 20; 1 -> 45; else -> 60 }
    private fun scenePreviewEvery(): Long = when (Prefs.scene) { 0 -> 4000L; 1 -> 8000L; else -> 10000L }
    private fun scenePreviewWindow(): Int = 16000 * when (Prefs.scene) { 0 -> 6; 1 -> 10; else -> 12 }
    private fun sceneName(): String = when (Prefs.scene) { 0 -> L.s("速记"); 1 -> L.s("讨论"); else -> L.s("会议") }
    private fun sceneDesc(): String = when (Prefs.scene) {
        0 -> L.s("停顿 0.6s 断句 · 最长 20s · 字幕最快")
        1 -> L.s("停顿 1.2s 断句 · 最长 45s · 折中")
        else -> L.s("停顿 2s 断句 · 最长 60s · 最准但慢")
    }

    private fun applySceneChips() {
        for ((i, chip) in sceneChips.withIndex()) {
            val on = i == Prefs.scene
            chip.setBackgroundResource(if (on) R.drawable.bg_chip_sel else R.drawable.bg_chip)
            chip.setTextColor(getColor(if (on) R.color.accent else R.color.text_secondary))
        }
        tvSceneHint.text = L.t("${sceneName()}模式 · ${sceneDesc()}","${sceneName()} mode · ${sceneDesc()}")
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!recording) return
            val ms = elapsedBase + if (paused) 0L else System.currentTimeMillis() - sessionStart
            tvTimer.text = formatTime(ms)
            tvSegInfo.text = if (offlineLive) L.t("${sceneName()}模式 · ${sceneDesc()}","${sceneName()} mode · ${sceneDesc()}")
            else L.t("块 ${AsrEngine.debugChunks} · 解码 ${AsrEngine.debugDecodes} · 字 ${AsrEngine.debugTextLen}","chunks ${AsrEngine.debugChunks} · decodes ${AsrEngine.debugDecodes} · chars ${AsrEngine.debugTextLen}") +
                if (AsrEngine.debugStreamFails > 0) L.t(" · 流挂 ${AsrEngine.debugStreamFails}"," · stalls ${AsrEngine.debugStreamFails}") else ""
            main.postDelayed(this, 500)
        }
    }

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startSession() else {
            val grantedNow = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (grantedNow) {
                startSession()
            } else {
                toast(L.s("没有麦克风权限，无法听写"))
                MaterialAlertDialogBuilder(this)
                    .setTitle(L.s("需要麦克风权限"))
                    .setMessage(L.s("声笺只在本机录音，不上传。请在系统设置里给「声笺」打开「麦克风」权限，然后回来再点一次麦克风。"))
                    .setPositiveButton(L.s("去设置")) { _, _ ->
                        try {
                            startActivity(
                                Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    android.net.Uri.parse("package:$packageName"))
                            )
                        } catch (t: Throwable) { }
                    }
                    .setNegativeButton(L.s("知道了"), null)
                    .show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        L.en = Prefs.lang == "en"
        uiLangEn = L.en
        try {
            setContentView(R.layout.activity_main)
            L.applyActivity(this)
        } catch (t: Throwable) {
            // 布局本身有问题也绝不让 App 直接退出：给一块能读错误、能进设置的兜底界面
            showBrokenUi(t)
            return
        }

        btnRecord = findViewById(R.id.btnRecord)
        wave = findViewById(R.id.wave)
        statusDot = findViewById(R.id.statusDot)
        cardLast = findViewById(R.id.cardLast)
        tvLastMeta = findViewById(R.id.tvLastMeta)
        tvLastTime = findViewById(R.id.tvLastTime)
        tvLastBody = findViewById(R.id.tvLastBody)
        emptyBlock = findViewById(R.id.emptyBlock)
        actionRow = findViewById(R.id.actionRow)
        scrollList = findViewById(R.id.scrollList)
        segList = findViewById(R.id.segList)
        tvEmptyHint = findViewById(R.id.tvEmptyHint)
        tvStatus = findViewById(R.id.tvStatus)
        tvTimer = findViewById(R.id.tvTimer)
        tvLive = findViewById(R.id.tvLive)
        segBar = findViewById(R.id.segBar)
        tvSegInfo = findViewById(R.id.tvSegInfo)
        findViewById<TextView>(R.id.btnSegPolish).setOnClickListener { polishPending() }
        findViewById<TextView>(R.id.btnSegSkip).setOnClickListener { skipPending() }

        sceneRow = findViewById(R.id.sceneRow)
        recordRow = findViewById(R.id.recordRow)
        btnPause = findViewById(R.id.btnPause)
        btnStop = findViewById(R.id.btnStop)
        tvMicHint = findViewById(R.id.tvMicHint)
        tvSceneHint = findViewById(R.id.tvSceneHint)
        sceneChips.clear()
        for (id in intArrayOf(R.id.btnSceneA, R.id.btnSceneB, R.id.btnSceneC)) {
            val chip = findViewById<TextView>(id)
            sceneChips.add(chip)
            chip.setOnClickListener {
                val idx = sceneChips.indexOf(chip)
                if (recording) { toast(L.s("先结束当前这段再换模式")); return@setOnClickListener }
                Prefs.scene = idx
                applySceneChips()
                setStatus(L.t("已切到「${sceneName()}」· ${sceneDesc()}","Switched to ${sceneName()} · ${sceneDesc()}"))
            }
        }
        applySceneChips()
        setupPlayerTick()
        setupScrollFollow()

        btnPause.setOnClickListener {
            android.util.Log.i("luzen", "btnPause click, paused=" + paused + " recording=" + recording)
            if (paused) resumeCapture() else pauseSession()
        }
        btnStop.setOnClickListener { stopSession() }
        btnRecord.setOnClickListener { if (recording) stopSession() else ensureStart() }
        findViewById<TextView>(R.id.btnCopy).setOnClickListener { copyText() }
        findViewById<TextView>(R.id.btnShare).setOnClickListener { shareText() }
        findViewById<TextView>(R.id.btnClear).setOnClickListener {
            player.reset()
            playingCard = null
            committed.setLength(0)
            partial = ""
            synchronized(blocks) { blocks.clear() }
            segList.removeAllViews()
            cardBodies.clear()
            emptyBlock.visibility = View.VISIBLE
            actionRow.visibility = View.GONE
            refreshLastCard()
        }
        findViewById<ImageButton>(R.id.btnHistory).setOnClickListener {
            startActivity(Intent(this, HistoryActivity::class.java))
        }
        findViewById<ImageButton>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        refreshLastCard()
        refreshStatus()
        warnLastCrash()
        prewarm()
    }

    /**
     * 预热：App 一打开就在后台把两个模型加载好、各跑一次空解码，
     * 这样点麦克风时基本是立刻开始，而不是首次必等几秒。
     */
    private fun prewarm() {
        val streaming = ModelRepo.installedStreaming()
        val offline = ModelRepo.installedOffline()
        if (streaming != null) {
            worker.execute {
                if (!AsrEngine.isStreamingReady()) {
                    try { AsrEngine.loadStreaming(streaming) } catch (t: Throwable) { }
                }
                main.post { if (!recording) refreshStatus() }
            }
        }
        if (Prefs.highPrecision && offline != null) {
            offlineExec.execute {
                try { AsrEngine.loadOffline(offline) } catch (t: Throwable) { }
                main.post { if (!recording) refreshStatus(offlineReadyHint = true) }
            }
        }
    }

    private fun showBrokenUi(t: Throwable) {
        val detail = android.util.Log.getStackTraceString(t).take(1500)
        runCatching { java.io.File(filesDir, "crash.log").writeText(detail) }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }
        box.addView(TextView(this).apply {
            text = L.s("界面加载失败")
            textSize = 20f
            setTextColor(0xFFEAF2F8.toInt())
        })
        box.addView(TextView(this).apply {
            text = detail
            textSize = 12f
            setTextColor(0xFF9AA7B4.toInt())
            setPadding(0, 24, 0, 24)
        })
        box.addView(TextView(this).apply {
            text = L.s("复制错误信息")
            textSize = 14f
            setTextColor(0xFF5FE3C8.toInt())
            setPadding(0, 16, 0, 16)
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(L.s("崩溃"), detail))
                Toast.makeText(this@MainActivity, L.s("已复制"), Toast.LENGTH_SHORT).show()
            }
        })
        box.addView(TextView(this).apply {
            text = L.s("打开设置")
            textSize = 14f
            setTextColor(0xFF5FE3C8.toInt())
            setPadding(0, 16, 0, 16)
            setOnClickListener {
                runCatching { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
            }
        })
        val scroll = android.widget.ScrollView(this).apply { addView(box) }
        setContentView(scroll)
    }

    private fun warnLastCrash() {
        val log = App.crashLog(this) ?: return
        MaterialAlertDialogBuilder(this)
            .setTitle(L.s("上次运行崩溃了"))
            .setMessage(log.take(1200))
            .setPositiveButton(L.s("复制日志")) { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(L.s("崩溃"), log))
                toast(L.s("已复制，发给我就能定位"))
                App.clearCrashLog(this)
            }
            .setNegativeButton(L.s("忽略")) { _, _ -> App.clearCrashLog(this) }
            .show()
    }

    override fun onResume() {
        super.onResume()
        if (uiLangEn != L.en) { recreate(); return }
        refreshStatus()
    }

    /** 状态条：0 待录 1 录音中 2 暂停 3 异常 */
    private fun setStatus(text: String, mode: Int = 0) {
        tvStatus.text = text
        val dot = when (mode) {
            1 -> R.drawable.bg_dot_accent
            2 -> R.drawable.bg_dot_pause
            3 -> R.drawable.bg_dot_pause
            else -> R.drawable.bg_dot_dim
        }
        statusDot.setBackgroundResource(dot)
        tvStatus.setTextColor(getColor(if (mode == 1) R.color.text_primary else R.color.text_secondary))
    }

    private fun refreshStatus(offlineReadyHint: Boolean = false) {
        val streaming = ModelRepo.installedStreaming()
        val offline = ModelRepo.installedOffline()
        // 状态条只留一句短的；完整情况长按才看得到
        setStatus(when {
            offline != null -> L.s("离线就绪 · 模型已加载")
            streaming != null -> L.s("离线就绪 · 模型已加载")
            else -> L.s("未装模型 · 进设置装一个")
        })
        tvStatus.setOnLongClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(L.s("状态"), tvStatus.text))
            toast(L.s("状态已复制"))
            true
        }
        tvStatus.setOnClickListener {
            if (streaming == null && offline == null) startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    private fun ensureStart() {
        if (Prefs.strictOffline && ModelRepo.installedStreaming() == null && ModelRepo.installedOffline() == null) {
            toast(L.s("严格离线模式下不会联网，请先导入模型文件"))
            startActivity(Intent(this, SettingsActivity::class.java))
            return
        }
        if (ModelRepo.installedStreaming() == null && ModelRepo.installedOffline() == null) {
            MaterialAlertDialogBuilder(this)
                .setTitle(L.s("还缺一个识别模型"))
                .setMessage(L.s("离线听写需要一个语音模型。它只会下载一次，装好后断网也能用。"))
                .setPositiveButton(L.s("去安装")) { _, _ ->
                    startActivity(Intent(this, SettingsActivity::class.java))
                }
                .setNegativeButton(L.s("再说"), null)
                .show()
            return
        }
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        startSession()
    }

    private fun startSession() {
        if (recording || starting) return
        starting = true
        val offlineSpec = ModelRepo.installedOffline()
        offlineLive = offlineSpec != null
        val alreadyWarm = if (offlineLive) AsrEngine.isOfflineReady() else AsrEngine.isStreamingReady()
        setStatus(if (alreadyWarm) L.s("正在准备…") else L.s("首次加载模型，几秒钟…"))
        val spec = if (offlineLive) null else ModelRepo.installedStreaming() ?: run {
            starting = false
            setStatus(L.s("没装识别模型 · 进设置装一个"), 3)
            refreshStatus()
            return
        }
        player.reset()
        playingCard?.let { it.playBtn.text = "▶"; it.seek.progress = 0; it.time.text = "0:00" }
        playingCard = null
        committed.setLength(0)
        partial = ""
        warnedNoStream = false
        synchronized(blocks) { blocks.clear() }
        blockAudio.clear()
        blockSamples = 0
        offlineReady = false
        segCounter = 0
        segDir = try {
            SegmentStore.sessionDir(filesDir, System.currentTimeMillis().toString())
        } catch (t: Throwable) {
            null
        }

        // 装了离线模型就走「整段准实时」：每几秒把刚说的一整段重转一次。
        // 不用流式逐帧解，精度直接向精转看齐，代价是字幕慢 2~3 秒。
        if (offlineSpec != null) {
            worker.execute {
                val ok = try { AsrEngine.loadOffline(offlineSpec) } catch (t: Throwable) { false }
                offlineReady = ok
                main.post {
                    starting = false
                    if (!ok) {
                        setStatus(L.s("引擎加载失败：") + AsrEngine.lastError.ifBlank { L.s("未知原因") }, 3)
                        refreshStatus()
                        return@post
                    }
                    AsrEngine.resetDebug()
                    beginCapture()
                }
            }
            return
        }

        worker.execute {
            val loaded = try { AsrEngine.loadStreaming(spec!!) } catch (t: Throwable) { false }
            val streamOk = if (loaded) AsrEngine.startUtterance() else false
            main.post {
                starting = false
                if (!loaded || !AsrEngine.isStreamingReady()) {
                    setStatus(L.s("模型加载失败：") + AsrEngine.lastError.ifBlank { L.s("未知原因") }, 3)
                    toast(L.s("识别引擎启动失败，详情见上方文字（可长按复制）"))
                    refreshStatus()
                    return@post
                }
                if (!streamOk || !AsrEngine.hasStream()) {
                    setStatus(L.s("实时流创建失败：") + AsrEngine.lastError.ifBlank { L.s("模型文件可能不完整") }, 3)
                    toast(L.s("实时流创建失败，先别录了，请把设置页「模型自检」结果发我"))
                    refreshStatus()
                    return@post
                }
                AsrEngine.resetDebug()
                beginCapture()
            }
        }
    }

    /** 只负责把麦克风接上，不动界面状态（暂停后继续也走这里） */
    private fun startRecorder(): Boolean {
        val rec = try {
            Recorder(
                onChunk = { chunk ->
                    if (!paused) {
                        chunkCount += 1
                        worker.execute { handleChunk(chunk) }
                    }
                },
                onLevel = { level -> if (!paused) main.post { wave.pushLevel(level) } }
            )
        } catch (t: Throwable) {
            null
        }
        val started = try { rec?.start() == true } catch (t: Throwable) { false }
        if (rec == null || !started) {
            setStatus(L.s("麦克风启动失败：") + (Recorder.lastError.ifBlank { L.s("无法创建录音器，可能被其它应用占用") }), 3)
            return false
        }
        recorder = rec
        chunkCount = 0
        return true
    }

    private fun beginCapture() {
        if (!startRecorder()) {
            toast(L.s("麦克风启动失败"))
            RecordingService.onAction = null
            RecordingService.stop(this)
            refreshStatus()
            return
        }
        recording = true
        main.postDelayed({
            if (recording && chunkCount == 0) {
                setStatus(L.s("麦克风没有采到数据 · 检查是否被别的 App 占用"), 3)
                toast(L.s("麦克风没有采到数据（0 块）"))
            }
        }, 3000)
        synchronized(blocks) { blocks.clear() }
        cardBodies.clear()
        segList.removeAllViews()
        emptyBlock.visibility = View.GONE
        cardLast.visibility = View.GONE
        liveCard = addCard(L.s("第 1 段 · 录制中 · 实时出字"), "", null)
        currentCard = liveCard
        sessionStart = System.currentTimeMillis()
        followBottom = true
        showRecordingUi(true)
        startForegroundRecording()
        setStatus(L.s("正在听写 · 说完点「结束」"), 1)
        tvLive.visibility = View.VISIBLE
        tvLive.text = "▍"
        main.postDelayed(ticker, 500)
    }

    /** 起前台服务，并接住通知栏的暂停/结束 */
    private fun startForegroundRecording() {
        RecordingService.onAction = { act ->
            main.post {
                when (act) {
                    RecordingService.ACT_PAUSE -> if (!paused) pauseSession()
                    RecordingService.ACT_RESUME -> if (paused) resumeCapture()
                    RecordingService.ACT_STOP -> if (recording) stopSession()
                }
            }
        }
        RecordingService.timeText = {
            val ms = elapsedBase + if (paused) 0L else System.currentTimeMillis() - sessionStart
            (if (paused) L.s("已暂停 · ") else L.s("已录 ")) + formatTime(ms)
        }
        // 通知第二行直接给“当前识别到的那句”，比写模式名有用
        // 通知第二行：取最新那句完整的话；只剩标点就返回空，交给服务显示占位文案
        RecordingService.lineText = {
            val live = (pauseFrozenText ?: synchronized(committed) { (committed.toString() + partial) })
                .replace(Regex("\\s+"), " ").trim()
            val parts = live.split(Regex("[。！？!?；;\\n]"))
                .map { seg -> seg.trim().trim('.', ',', '，', '、') }
                .filter { seg -> seg.isNotEmpty() && seg.any { ch -> ch.isLetterOrDigit() || ch.code in 0x4E00..0x9FFF } }
            val last = parts.lastOrNull() ?: ""
            when {
                last.isEmpty() -> ""
                last.length > 26 -> "…" + last.takeLast(24)
                else -> last
            }
        }
        RecordingService.uiPaused = false
        try { RecordingService.start(this) } catch (t: Throwable) {
            setStatus(L.s("前台服务启动失败：") + (t.message ?: L.s("未知")), 3)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, "android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            try { requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 9001) } catch (ignored: Throwable) {}
        }
    }

    /** 录音中：藏起大麦克风，露出「暂停 / 结束」 */
    private fun showRecordingUi(on: Boolean) {
        btnRecord.visibility = if (on) View.GONE else View.VISIBLE
        tvMicHint.visibility = if (on) View.GONE else View.VISIBLE
        sceneRow.visibility = if (on) View.GONE else View.VISIBLE
        tvSceneHint.visibility = if (on) View.GONE else View.VISIBLE
        recordRow.visibility = if (on) View.VISIBLE else View.GONE
        wave.visibility = if (on) View.VISIBLE else View.GONE
        tvTimer.visibility = if (on) View.VISIBLE else View.GONE
        actionRow.visibility = if (on) View.GONE else actionRow.visibility
        cardLast.visibility = if (on) View.GONE else cardLast.visibility
        if (on) emptyBlock.visibility = View.GONE
        btnPause.text = L.s("暂停")
    }

    /** 待录态顶部「最近一次」卡片 */
    private fun refreshLastCard() {
        try {
            val last = HistoryStore.load().firstOrNull()
            if (last == null) {
                cardLast.visibility = View.GONE
                tvEmptyHint.text = L.s("还没有记录 · 说一句试试")
                return
            }
            cardLast.visibility = View.VISIBLE
            tvLastMeta.text = L.t("最近一次 · ${formatDuration(last.durationMs)}","Latest · ${formatDuration(last.durationMs)}")
            tvLastTime.text = fmtRelative(last.createdAt)
            tvLastBody.text = bodyOf(last).ifBlank { L.s("（这段没识别出文字，音频已保存）") }
            tvEmptyHint.text = L.s("还没有在录 · 上一段在") + fmtRelative(last.createdAt)
        } catch (ignored: Throwable) {
        }
    }

    private fun formatDuration(ms: Long): String {
        val sec = ms / 1000
        val m = sec / 60
        val s2 = sec % 60
        return when {
            m > 0 && s2 > 0 -> L.t("$m 分 $s2 秒","$m min $s2 s")
            m > 0 -> L.t("$m 分","$m min")
            else -> L.t("${s2} 秒","${s2} s")
        }
    }

    private fun fmtClock(ms: Long): String =
        java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA).format(java.util.Date(ms))

    private fun fmtRelative(ms: Long): String {
        val d = java.util.Calendar.getInstance()
        val t = java.util.Calendar.getInstance().apply { timeInMillis = ms }
        val sameDay = d.get(java.util.Calendar.YEAR) == t.get(java.util.Calendar.YEAR) &&
            d.get(java.util.Calendar.DAY_OF_YEAR) == t.get(java.util.Calendar.DAY_OF_YEAR)
        val y = d.clone() as java.util.Calendar
        y.add(java.util.Calendar.DAY_OF_YEAR, -1)
        val isYest = y.get(java.util.Calendar.YEAR) == t.get(java.util.Calendar.YEAR) &&
            y.get(java.util.Calendar.DAY_OF_YEAR) == t.get(java.util.Calendar.DAY_OF_YEAR)
        return when {
            sameDay -> L.t("今天 ${fmtClock(ms)}","Today ${fmtClock(ms)}")
            isYest -> L.t("昨天 ${fmtClock(ms)}","Yesterday ${fmtClock(ms)}")
            else -> java.text.SimpleDateFormat(L.s("M月d日"), java.util.Locale.CHINA).format(java.util.Date(ms))
        }
    }

    private fun bodyOf(n: Note): String = n.text.trim()

    private fun pauseSession() {
        if (!recording || paused) {
            android.util.Log.i("luzen", "pause ignored: recording=" + recording + " paused=" + paused)
            return
        }
        android.util.Log.i("luzen", "pause start")
        paused = true
        elapsedBase += System.currentTimeMillis() - sessionStart
        recorder?.stop()
        recorder = null
        wave.clear()
        btnPause.text = L.s("继续")
        RecordingService.uiPaused = true
        setStatus(L.s("已暂停 · 点「继续」接着录"), 2)
        // 锁住暂停那一刻屏上的文字，后面收尾重转只在后台落库，不让画面缩水或重排
        pauseFrozenText = synchronized(committed) { (committed.toString() + partial).trim() }
        // 把已经攒着的那几秒先转成文字，别因为暂停丢掉半句
        // 同时作废所有在飞的预览任务，否则它们会在“继续”之后把暂停前的话贴到界面上
        previewSeq++
        partial = ""
        worker.execute { if (offlineLive) flushRollingSync() }
        pushLiveUi()
        android.util.Log.i("luzen", "pause done, recorder=" + (recorder != null))
    }

    private fun resumeCapture() {
        if (!recording || !paused) {
            android.util.Log.i("luzen", "resume ignored: recording=" + recording + " paused=" + paused)
            return
        }
        if (!startRecorder()) {
            toast(L.s("麦克风启动失败，再点一次继续试试"))
            return
        }
        // 恢复时清干净上一段的状态，保证第一句只包含“继续”之后的音频
        previewSeq++
        partial = ""
        pauseFrozenText = null
        silentMs = 0
        lastPreviewAt = System.currentTimeMillis()
        if (!offlineLive) {
            try {
                AsrEngine.resetStream()
                AsrEngine.startUtterance()
            } catch (ignored: Throwable) {
            }
        }
        paused = false
        RecordingService.uiPaused = false
        sessionStart = System.currentTimeMillis()
        btnPause.text = L.s("暂停")
        tvStatus.text = L.s("正在听写 · 说完点「结束」")
    }

    /** worker 线程 */
    private fun handleChunk(chunk: FloatArray) {
        if (Prefs.highPrecision) {
            blockAudio.add(chunk)
            blockSamples += chunk.size
        }

        if (offlineLive) {
            handleChunkOffline(chunk)
            return
        }

        if (!AsrEngine.isStreamingReady()) {
            if (!warnedNoStream) {
                warnedNoStream = true
                main.post {
                    tvStatus.text = L.s("实时识别没起来：") + AsrEngine.lastError.ifBlank { L.s("模型未就绪") }
                    toast(L.s("实时识别没起来，这段只能点「精转」"))
                }
            }
            return
        }
        val endpoint = try { AsrEngine.accept(chunk) } catch (t: Throwable) { false }
        val text = AsrEngine.partialText()
        if (endpoint) {
            if (text.isNotBlank()) {
                committed.append(TextPost.finishSegment(process(text), Prefs.punctuate))
                if (!Prefs.punctuate) committed.append(' ')
            }
            AsrEngine.resetStream()
            partial = ""
        } else {
            partial = text
        }
        maybeCloseBlock(chunk)
        val liveNow = (committed.toString() + partial).trim()
        val doneBefore = synchronized(blocks) { blocks.joinToString(" ") { b -> (b.offline ?: b.stream).trim() } }
        // 节流：每 80ms 才刷一次界面，否则每个音频块都 post 会让主线程忙不过来，看着像"不出字"
        val now = System.currentTimeMillis()
        if (now - lastUiPushAt < 80) return
        lastUiPushAt = now
        main.post {
            tvLive.visibility = View.VISIBLE
            tvLive.text = if (liveNow.isEmpty()) "▍" else liveNow.takeLast(80) + "▍"
            val lc = liveCard
            if (lc != null && lc.block == null) {
                lc.body.text = if (liveNow.isEmpty()) L.s("▍ 正在识别…") else liveNow
            }
            copyAllCache = (doneBefore + " " + liveNow).trim()
            scrollToBottom()
        }
    }

    /**
     * 离线「准实时」：不逐帧解码，改成边攒边转。
     * - 停顿 0.7 秒以上，或攒到 30 秒：这一段定稿，交给离线模型整段转，追加到 committed；
     * - 说话过程中每 4 秒把最近 10 秒整段重转一次，只当“待定字幕”，下一次会被覆盖。
     * 结果是字幕比声音慢两三秒，但错字率是流式的几分之一。
     */
    private fun handleChunkOffline(chunk: FloatArray) {
        rolling.add(chunk)
        rollingSamples += chunk.size
        if (rms(chunk) < 0.004f) silentMs += 100 else silentMs = 0

        val now = System.currentTimeMillis()
        // 1) 定稿
        // 太短的片段（“嗯”“啊”）不单独定稿，并进下一段，免得被切成噪声
        // 准确度优先：停顿满 2 秒才算一句说完，一口气说满 60 秒才硬切
        if ((silentMs >= sceneSilentMs() && rollingSamples >= 16000 * 2) || rollingSamples >= sceneHardCutSamples()) {
            val snap = takeRolling()
            lastPreviewAt = now
            if (snap.isEmpty()) return
            val seq = ++previewSeq
            offlineExec.execute {
                val txt = AsrEngine.transcribeOffline(AudioSplit.normalizePeak(AudioSplit.trimSilentEdges(snap, 16000))) ?: ""
                main.post {
                    if (seq != previewSeq) return@post   // 已经有更新的结果，丢弃旧的
                    if (txt.isNotBlank()) {
                        synchronized(committed) {
                            committed.append(TextPost.finishSegment(process(txt), Prefs.punctuate))
                            if (!Prefs.punctuate) committed.append(' ')
                        }
                    }
                    partial = ""
                    pushLiveUi()
                }
            }
            return
        }

        // 2) 说话中：给出待定字幕
        // 硬切放宽到 30 秒后，待定字幕改为每 4 秒刷一次、取最近 10 秒
        if (now - lastPreviewAt >= scenePreviewEvery() && rollingSamples >= 16000L * 3) {
            lastPreviewAt = now
            val snap = snapshotRolling(scenePreviewWindow())
            if (snap.isEmpty()) return
            val seq = ++previewSeq
            offlineExec.execute {
                val txt = AsrEngine.transcribeOffline(AudioSplit.normalizePeak(AudioSplit.trimSilentEdges(snap, 16000))) ?: ""
                main.post {
                    if (seq != previewSeq) return@post
                    partial = txt
                    pushLiveUi()
                }
            }
        }
        maybeCloseBlock(chunk)
    }

    /** 取出并清空待定音频（只有 worker 会调） */
    private fun takeRolling(): FloatArray {
        if (rolling.isEmpty()) {
            rollingSamples = 0
            silentMs = 0
            return FloatArray(0)
        }
        var n = 0
        for (c in rolling) n += c.size
        val out = FloatArray(n)
        var pos = 0
        for (c in rolling) {
            System.arraycopy(c, 0, out, pos, c.size)
            pos += c.size
        }
        rolling.clear()
        rollingSamples = 0
        silentMs = 0
        return out
    }

    /** 只取最后 maxSamples 个采样，不清空（用于待定字幕） */
    private fun snapshotRolling(maxSamples: Int): FloatArray {
        var total = 0
        for (c in rolling) total += c.size
        if (total == 0) return FloatArray(0)
        val keep = minOf(total, maxSamples)
        val out = FloatArray(keep)
        var pos = keep
        for (i in rolling.indices.reversed()) {
            val c = rolling[i]
            val take = minOf(c.size, pos)
            if (take <= 0) break
            System.arraycopy(c, c.size - take, out, pos - take, take)
            pos -= take
            if (pos == 0) break
        }
        return out
    }

    /** 把待定音频立即转成定稿文本（封段/停止时用，会短暂阻塞 worker） */
    private fun flushRollingSync() {
        val snap = takeRolling()
        if (snap.isEmpty()) return
        val txt = try { AsrEngine.transcribeOffline(AudioSplit.normalizePeak(AudioSplit.trimSilentEdges(snap, 16000))) } catch (t: Throwable) { null }
        if (!txt.isNullOrBlank()) {
            synchronized(committed) {
                committed.append(TextPost.finishSegment(process(txt), Prefs.punctuate))
                if (!Prefs.punctuate) committed.append(' ')
            }
        }
        partial = ""
    }

    private fun pushLiveUi() {
        // 暂停期间屏上文字锁住不动，收尾重转的结果只在后台落库，恢复后再按新内容刷新
        val frozen = pauseFrozenText
        if (frozen != null) {
            main.post {
                tvLive.visibility = View.VISIBLE
                tvLive.text = if (frozen.isEmpty()) "▍" else frozen.takeLast(80) + "▍"
                val lc = liveCard
                if (lc != null && lc.block == null) {
                    lc.body.text = if (frozen.isEmpty()) L.s("▍ 已暂停") else frozen
                }
            }
            return
        }
        val liveNow = synchronized(committed) { (committed.toString() + partial).trim() }
        val doneBefore = synchronized(blocks) { blocks.joinToString(" ") { b -> (b.offline ?: b.stream).trim() } }
        main.post {
            tvLive.visibility = View.VISIBLE
            tvLive.text = if (liveNow.isEmpty()) "▍" else liveNow.takeLast(80) + "▍"
            val lc = liveCard
            if (lc != null && lc.block == null) {
                lc.body.text = if (liveNow.isEmpty()) L.s("▍ 正在识别…") else liveNow
            }
            copyAllCache = (doneBefore + " " + liveNow).trim()
            scrollToBottom()
        }
    }

    /**
     * 攒够用户设定的分钟数（默认 4）且遇到停顿就封一段，最多再等 30 秒硬封。
     * 封段只做「存音频 + 记实时底稿」，转不转由用户点按钮决定。
     */
    private fun maybeCloseBlock(chunk: FloatArray) {
        if (!Prefs.highPrecision) return
        val target = 16000 * 60 * Prefs.segmentMinutes
        if (blockSamples < target) return
        val silent = rms(chunk) < 0.004f
        if (!silent && blockSamples < target + 16000 * 30) return
        closeBlock()
    }

    private fun rms(chunk: FloatArray): Float {
        var sum = 0.0
        for (v in chunk) sum += (v * v).toDouble()
        return if (chunk.isEmpty()) 0f else Math.sqrt(sum / chunk.size).toFloat()
    }

    private fun closeBlock() {
        if (blockSamples < 16000) {
            blockAudio.clear()
            blockSamples = 0
            return
        }
        if (offlineLive) flushRollingSync()
        val entry = Block(synchronized(committed) { committed.toString().trim() })
        val audio = takeBlockAudio()
        entry.seconds = audio.size / 16000
        entry.wav = saveSegment(audio)
        synchronized(committed) { committed.setLength(0) }
        if (AsrEngine.isStreamingReady()) AsrEngine.resetStream()
        partial = ""
        pendingBlock = entry
        val index = synchronized(blocks) {
            blocks.add(entry)
            blocks.size
        }
        val ref = currentCard
        main.post {
            if (ref != null) cardBodies[entry] = ref
            settleCard(entry)
            liveCard = addCard(L.t("第 ${index + 1} 段 · 录制中 · 实时出字","Segment ${index + 1} · recording · live text"), "", null)
            currentCard = liveCard
            tvSegInfo.text = L.t("第 $index 段（${Prefs.segmentMinutes} 分钟）已封存","Segment $index (${Prefs.segmentMinutes} min) saved")
            segBar.visibility = View.VISIBLE
            tvLive.text = "▍"
        }
    }

    private fun skipPending() {
        val b = pendingBlock ?: return
        b.wav?.delete()
        b.wav = null
        pendingBlock = null
        segBar.visibility = View.GONE
        toast(L.s("这段不精转，音频已删，保留实时结果"))
    }

    private fun polishPending() {
        val b = pendingBlock ?: return
        if (b.wav == null) return
        pendingBlock = null
        segBar.visibility = View.GONE
        val index = synchronized(blocks) { blocks.indexOf(b) + 1 }
        enqueueOffline(b, index)
    }

    /** 把一段采样写成分段 wav，返回文件；失败返回 null（则只能用实时结果） */
    private fun saveSegment(audio: FloatArray): java.io.File? {
        val dir = segDir ?: return null
        return try {
            segCounter += 1
            val f = java.io.File(dir, String.format("seg_%02d.wav", segCounter))
            SegmentStore.writeWav(f, audio)
            f
        } catch (t: Throwable) {
            null
        }
    }

    private fun takeBlockAudio(): FloatArray {
        var total = 0
        blockAudio.forEach { total += it.size }
        val out = FloatArray(total)
        var pos = 0
        for (c in blockAudio) {
            System.arraycopy(c, 0, out, pos, c.size)
            pos += c.size
        }
        blockAudio.clear()
        blockSamples = 0
        return out
    }

    private fun enqueueOffline(entry: Block, index: Int) {
        val wav = entry.wav ?: return
        main.post { tvStatus.text = L.t("精转中 · 第 $index 段…","Re-transcribing · segment $index…") }
        offlineExec.execute {
            val audio = SegmentStore.readWavSamples(wav)
            val text = transcribeLong(audio) { done, total ->
                main.post { tvStatus.text = L.t("精转中 · 第 $index 段 $done/$total 句","Re-transcribing · segment $index $done/$total lines") }
            }
            entry.offline = text
            entry.done = true
            main.post {
                markPolished(entry)
                syncNote(entry)
                if (recording) {
                    tvStatus.text = L.t("正在听写 · 第 $index 段已精转","Dictating · segment $index re-transcribed")
                    copyAllCache = currentAllText()
                } else {
                    tvStatus.text = L.t("第 $index 段已精转 · 已回写历史","Segment $index re-transcribed · saved to history")
                }
            }
        }
    }

    /**
     * 精转常常是在这段已经存进历史之后才跑完的，
     * 不把结果写回那条记录的话，历史里永远还是精转前的实时文字。
     */
    private fun syncNote(entry: Block) {
        val noteId = entry.noteId ?: return
        val group = synchronized(blocks) { blocks.filter { it.noteId == noteId } }
        if (group.isEmpty()) return
        val text = group.joinToString(" ") { b -> (b.offline ?: b.stream).trim() }
            .replace(Regex("\\s+"), " ").trim()
        if (text.isNotEmpty()) HistoryStore.updateText(noteId, text)
    }

    /** 一段音频 → 精转 → 拼成一段文字 */
    private fun transcribeLong(audio: FloatArray, onProgress: (Int, Int) -> Unit): String {
        // SenseVoice 是非流式整段模型，喂得越长上下文越完整。
        // 短音频直接一次送；长的才按静音切，且切完合并到 30 秒上限，别再切成 5 秒碎句。
        val work = AudioSplit.normalizePeak(audio)
        // 准确度优先：能不切就不切。整段一次喂给 SenseVoice，上下文最完整；
        // 只有超过 2 分钟才切成 60 秒一段，防止单次推理时间爆掉。
        val segments = if (work.size <= 16000 * 120) {
            listOf(work)
        } else {
            AudioSplit.mergeShort(AudioSplit.bySilence(work, 16000), 16000, 30f, 60f)
        }
        val sb = StringBuilder()
        segments.forEachIndexed { i, seg ->
            val raw = AsrEngine.transcribeOffline(seg)
            if (!raw.isNullOrBlank()) {
                var s = if (Prefs.removeFillers) TextPost.stripFillers(raw) else raw
                s = if (Prefs.punctuate) TextPost.punctuateByPauses(s, seg, 16000) else TextPost.tidy(s)
                s = TextPost.capitalizeLatin(s)
                s = Hotwords.fix(s)
                s = Corrections.apply(s)
                if (s.isNotBlank()) {
                    if (sb.isNotEmpty()) sb.append(' ')
                    sb.append(s)
                }
            }
            if (i % 4 == 0) onProgress(i + 1, segments.size)
        }
        return sb.toString().trim()
    }

    private fun process(raw: String): String {
        var s = raw
        if (Prefs.removeFillers) s = TextPost.stripFillers(s)
        s = TextPost.tidy(s)
        if (Prefs.punctuate) s = TextPost.capitalizeLatin(s)
        s = Hotwords.fix(s)
        s = Corrections.apply(s)
        return s
    }

    // ---- 分段卡片 UI ----

    private var copyAllCache: String = ""

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun chip(label: String, accent: Boolean = false, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(getColor(if (accent) R.color.accent else R.color.text_secondary))
            setBackgroundResource(if (accent) R.drawable.bg_pill else R.drawable.bg_chip)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnClickListener { onClick() }
        }

    private fun addCard(headerText: String, bodyText: String, block: Block?): CardRef {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card)
            setPadding(dp(14), dp(12), dp(14), dp(10))
        }
        var cardRef: CardRef? = null
        val header = TextView(this).apply {
            text = headerText
            textSize = 11f
            setTextColor(getColor(R.color.text_secondary))
        }
        val body = TextView(this).apply {
            text = if (bodyText.isEmpty()) L.s("▍ 正在识别…") else bodyText
            textSize = 16f
            setTextColor(getColor(R.color.text_primary))
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(0, dp(6), 0, dp(8))
        }
        // 播放行：▶ + 进度条 + 时间，等这段音频存下来后才显示
        val seek = android.widget.SeekBar(this).apply {
            max = 1000
            progress = 0
            setPadding(0, 0, 0, 0)
        }
        val playBtn = TextView(this).apply {
            text = "▶"
            textSize = 13f
            gravity = android.view.Gravity.CENTER
            setTextColor(getColor(R.color.accent))
            setBackgroundResource(R.drawable.bg_play)
            minWidth = dp(38)
            setPadding(dp(10), dp(3), dp(10), dp(3))
        }
        val timeTv = TextView(this).apply {
            text = "0:00"
            textSize = 11f
            setTextColor(getColor(R.color.text_secondary))
            setPadding(dp(8), 0, 0, 0)
        }
        val playRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        playRow.addView(playBtn)
        playRow.addView(seek, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        playRow.addView(timeTv)

        seek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                if (playingCard !== cardRef) return
                player.seek(progress * player.duration / 1000)
            }
            override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {}
        })
        playBtn.setOnClickListener {
            val b = cardRef?.block
            val wav = b?.wav
            if (b == null || wav == null) {
                toast(L.s("这段没有音频"))
                return@setOnClickListener
            }
            if (playingCard === cardRef && player.hasAudio) {
                player.toggle()
            } else {
                startPlayCard(cardRef!!, wav)
            }
        }

        // 播放时的“歌词”区：说话到哪一句，哪一句就亮，并滚到中间
        val lyricList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(6), dp(2), dp(6))
        }
        val lyricScroll = android.widget.ScrollView(this).apply {
            addView(lyricList)
            visibility = View.GONE
            isVerticalScrollBarEnabled = false
        }

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.END
        }
        val copyBtn = chip(L.s("复制")) {
            val t = body.text.toString().trim()
            if (t.isEmpty() || t.startsWith("▍")) toast(L.s("这段还没有文字")) else {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(L.s("声笺"), t))
                toast(L.s("已复制这一段"))
            }
        }
        val polishBtn = chip(L.s("精转"), accent = true) {
            val b = cardRef?.block
            val wav = b?.wav
            if (b == null || wav == null) {
                toast(L.s("这段还没存下音频：录满一个分段或点停止后再精转"))
            } else if (b.offline != null) {
                toast(L.s("这段已经精转过了"))
            } else {
                val index = synchronized(blocks) { blocks.indexOf(b) + 1 }
                enqueueOffline(b, index)
            }
        }
        var delBtnRef: TextView? = null
        val delBtn = chip(L.s("删音频")) {
            val b = cardRef?.block
            val wav = b?.wav
            if (b == null || wav == null) {
                toast(L.s("这段没有音频可删"))
            } else {
                android.app.AlertDialog.Builder(this)
                    .setTitle(L.s("删除这段音频？"))
                    .setMessage(L.s("删掉后这段就不能再精转了，已识别出来的文字保留。"))
                    .setPositiveButton(L.s("删除")) { _, _ ->
                        try { wav.delete() } catch (t: Throwable) { }
                        b.wav = null
                        polishBtn.visibility = View.GONE
                        delBtnRef?.visibility = View.GONE
                        toast(L.s("音频已删除，文字保留"))
                    }
                    .setNegativeButton(L.s("取消"), null)
                    .show()
            }
        }
        if (block == null || block.wav == null) polishBtn.visibility = View.GONE
        delBtnRef = delBtn
        if (block == null || block.wav == null) delBtn.visibility = View.GONE
        actions.addView(copyBtn)
        actions.addView(android.view.View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(8), 1) })
        actions.addView(polishBtn)

        // 删音频从前台撤掉，收进长按菜单，卡片更清爽
        delBtn.visibility = View.GONE
        card.isLongClickable = true
        card.setOnLongClickListener {
            val b = cardRef?.block
            val hasWav = b?.wav != null
            val items = if (hasWav) arrayOf(L.s("复制这段文字"), L.s("精转这段"), L.s("删除这段音频"))
            else arrayOf(L.s("复制这段文字"))
            android.app.AlertDialog.Builder(this)
                .setTitle(L.s("这一段"))
                .setItems(items) { _, which ->
                    when (items[which]) {
                        L.s("复制这段文字") -> {
                            val t = body.text.toString().trim()
                            if (t.isEmpty() || t.startsWith("▍")) toast(L.s("这段还没有文字")) else {
                                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText(L.s("声笺"), t))
                                toast(L.s("已复制这一段"))
                            }
                        }
                        L.s("精转这段") -> polishBtn.performClick()
                        else -> delBtn.performClick()
                    }
                }
                .show()
            true
        }

        card.addView(header)
        card.addView(body)
        card.addView(lyricScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(112)
        ).apply { topMargin = dp(2); bottomMargin = dp(6) })
        card.addView(playRow)
        card.addView(actions)
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) }
        segList.addView(card, lp)

        val ref = CardRef(header, body, polishBtn, delBtn, playRow, playBtn, seek, timeTv, lyricScroll, lyricList)
        ref.block = block
        cardRef = ref
        if (block != null) cardBodies[block] = ref
        return ref
    }

    private fun fmtMs(ms: Int): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun startPlayCard(ref: CardRef, wav: java.io.File) {
        // 换到另一段就先把上一段的 UI 复位
        playingCard?.let { old ->
            if (old !== ref) {
                old.playBtn.text = "▶"
                old.seek.progress = 0
                old.time.text = "0:00"
                hideLyric(old)
            }
        }
        if (!player.setFiles(listOf(wav))) {
            toast(L.s("这段音频读不出来，可能已被删除"))
            ref.playRow.visibility = View.GONE
            return
        }
        playingCard = ref
        buildLyric(ref, ref.body.text.toString())
        player.playAt(0)
        ref.playBtn.text = "❚❚"
        ref.time.text = "0:00 / " + fmtMs(player.duration)
        ref.seek.progress = 0
    }

    /** 播放开始时把整段文字切成行，并按字数分配时间 */
    private fun buildLyric(ref: CardRef, src: String) {
        ref.lyricList.removeAllViews()
        ref.lyricViews = emptyList()
        ref.lyricIdx = -1
        val lines = Lyrics.split(src)
        if (lines.size < 2) {   // 只有一句没必要做歌词
            ref.lyricScroll.visibility = View.GONE
            ref.body.visibility = View.VISIBLE
            ref.lyricTimes = emptyList()
            return
        }
        val views = ArrayList<TextView>(lines.size)
        for (line in lines) {
            val tv = TextView(this).apply {
                text = line
                textSize = 13f
                setTextColor(getColor(R.color.text_secondary))
                setLineSpacing(dp(3).toFloat(), 1f)
                setPadding(dp(2), dp(5), dp(2), dp(5))
            }
            ref.lyricList.addView(tv)
            views.add(tv)
        }
        ref.lyricViews = views
        ref.lyricTimes = Lyrics.starts(lines, player.duration)
        ref.body.visibility = View.GONE
        ref.lyricScroll.visibility = View.VISIBLE
        ref.lyricScroll.scrollTo(0, 0)
    }

    /** 跟着播放进度高亮当前一行，并让它停在中间 */
    private fun updateLyric(ref: CardRef, pos: Int) {
        if (ref.lyricViews.isEmpty()) return
        val idx = Lyrics.indexAt(ref.lyricTimes, pos)
        if (idx < 0 || idx == ref.lyricIdx) return
        ref.lyricIdx = idx
        for ((i, tv) in ref.lyricViews.withIndex()) {
            val on = i == idx
            tv.setTextColor(getColor(if (on) R.color.text_primary else R.color.text_secondary))
            tv.textSize = if (on) 15f else 13f
            tv.setBackgroundResource(0)
            if (on) {
                tv.setBackgroundColor(getColor(R.color.lyric_hl))
            }
        }
        // 让当前行滚到可视区中间
        val tv = ref.lyricViews.getOrNull(idx) ?: return
        val vh = ref.lyricScroll.height
        val target = (tv.top - (vh - tv.height) / 2).coerceAtLeast(0)
        ref.lyricScroll.smoothScrollTo(0, target)
    }

    private fun hideLyric(ref: CardRef) {
        ref.lyricScroll.visibility = View.GONE
        ref.body.visibility = View.VISIBLE
        ref.lyricIdx = -1
    }

    private fun setupPlayerTick() {
        player.onTick = { pos, total, isPlaying ->
            val ref = playingCard
            if (ref != null) {
                if (total > 0) ref.seek.progress = (pos.toLong() * 1000 / total).toInt().coerceIn(0, 1000)
                ref.time.text = fmtMs(pos) + " / " + fmtMs(total)
                ref.playBtn.text = if (isPlaying) "❚❚" else "▶"
                if (isPlaying) updateLyric(ref, pos)
                if (!isPlaying && total > 0 && pos >= total) hideLyric(ref)
            }
        }
    }

    /** 卡片定稿：变成可点击的精转/复制状态 */
    private fun settleCard(block: Block) {
        val ref = cardBodies[block] ?: return
        ref.block = block
        val index = synchronized(blocks) { blocks.indexOf(block) + 1 }
        val len = L.t("${block.seconds / 60} 分 ${block.seconds % 60} 秒","${block.seconds / 60} min ${block.seconds % 60} s")
        val wavTag = if (block.wav != null) L.s(" · 音频已存") else ""
        // 精转过的段绝不能再渲染回“实时结果”，否则精转等于白做
        val polished = block.offline != null && block.offline != block.stream
        ref.header.text = if (polished) L.t("第 $index 段 · 已精转$wavTag","Segment $index · re-transcribed$wavTag")
        else L.t("第 $index 段 · $len · 实时结果$wavTag","Segment $index · $len · live$wavTag")
        ref.body.text = (block.offline ?: block.stream).ifBlank { L.s("（这段没有声音内容）") }
        if (polished) {
            ref.polish.visibility = if (block.wav != null) View.VISIBLE else View.GONE
            ref.polish.text = L.s("已精转 ✓")
            ref.polish.isEnabled = false
            ref.polish.setTextColor(getColor(R.color.text_secondary))
        } else {
            ref.polish.text = L.s("精转")
            ref.polish.isEnabled = true
            ref.polish.setTextColor(getColor(R.color.accent))
            ref.polish.visibility = if (block.wav != null && block.offline == null) View.VISIBLE else View.GONE
        }
        ref.del.visibility = if (block.wav != null) View.VISIBLE else View.GONE
        ref.playRow.visibility = if (block.wav != null) View.VISIBLE else View.GONE
        if (block.wav == null && playingCard === ref) {
            player.stop(); playingCard = null
        }
    }

    private fun markPolished(block: Block) {
        val ref = cardBodies[block] ?: return
        val index = synchronized(blocks) { blocks.indexOf(block) + 1 }
        ref.body.text = (block.offline ?: block.stream).ifBlank { L.s("（这段没有内容）") }
        ref.header.text = L.t("第 $index 段 · 已精转","Segment $index · re-transcribed")
        ref.polish.text = L.s("已精转 ✓")
        ref.polish.isEnabled = false
        ref.polish.setTextColor(getColor(R.color.text_secondary))
    }

    private fun scrollToBottom() {
        if (!followBottom) return
        scrollList.post {
            if (followBottom) scrollList.fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun atBottom(): Boolean {
        val child = scrollList.getChildAt(0) ?: return true
        return child.height - (scrollList.scrollY + scrollList.height) <= dp(28)
    }

    /** 用户手动滑动列表时，别再抢着滚回底部 */
    private fun setupScrollFollow() {
        scrollList.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> followBottom = false
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> v.post {
                    followBottom = atBottom()
                }
            }
            false
        }
        scrollList.setOnScrollChangeListener { _, _, _, _, _ ->
            if (!recording) followBottom = true else if (atBottom()) followBottom = true
        }
    }

    private fun currentAllText(): String =
        synchronized(blocks) { blocks.joinToString(" ") { b -> (b.offline ?: b.stream).trim() } }
            .replace(Regex("\\s+"), " ").trim()

    private fun stopSession() {
        if (!recording) return
        // 时长只算真正在录的时间：暂停期间不计，暂停中点结束也不会把停着的时间算进去
        val elapsed = if (paused) elapsedBase else elapsedBase + (System.currentTimeMillis() - sessionStart)
        recording = false
        btnRecord.isEnabled = false
        recorder?.stop()
        recorder = null
        main.removeCallbacks(ticker)
        wave.clear()
        tvLive.visibility = View.GONE
        segBar.visibility = View.GONE
        setStatus(L.s("正在整理文字…"), 0)
        currentCard?.header?.text = L.s("收尾中…")
        paused = false
        pauseFrozenText = null
        elapsedBase = 0L
        showRecordingUi(false)
        RecordingService.onAction = null
        RecordingService.timeText = null
        RecordingService.lineText = null
        RecordingService.uiPaused = false
        RecordingService.stop(this)
        val activeCard = currentCard

        worker.execute {
            if (offlineLive) {
                flushRollingSync()
                tvSegInfo.text = ""
            } else if (AsrEngine.isStreamingReady()) {
                val tail = AsrEngine.partialText()
                if (tail.isNotBlank()) {
                    committed.append(TextPost.finishSegment(process(tail), Prefs.punctuate))
                    if (!Prefs.punctuate) committed.append(' ')
                }
                AsrEngine.resetStream()
            }
            val lastStream = synchronized(committed) { committed.toString().trim() }
            synchronized(committed) { committed.setLength(0) }
            val lastAudio = if (Prefs.highPrecision && blockSamples > 16000 * 2) takeBlockAudio() else FloatArray(0)
            if (lastAudio.isNotEmpty()) {
                val entry = Block(lastStream)
                entry.seconds = lastAudio.size / 16000
                entry.wav = saveSegment(lastAudio)
                synchronized(blocks) { blocks.add(entry) }
            } else if (lastStream.isNotBlank()) {
                val entry = Block(lastStream)
                entry.offline = lastStream
                entry.done = true
                synchronized(blocks) { blocks.add(entry) }
            }
            pendingBlock = null

            val waiting = synchronized(blocks) { blocks.filter { it.wav != null && it.offline == null } }
            main.post {
                // 精转完全可选：录完立刻落盘保存，用实时文字收尾，不打断用户
                if (waiting.isNotEmpty()) {
                    tvSegInfo.visibility = View.VISIBLE
                    tvSegInfo.text = L.t("已存 ${waiting.size} 段音频 · 点「精转」更准 · 删音频/导出在设置页「保留的分段音频」","${waiting.size} segments saved · tap Re-transcribe for accuracy · delete/export under Settings › Saved audio")
                }
                finalize(waiting, false, elapsed, activeCard)
            }
        }
    }

    /** 把选定的段落精转（或直接丢弃音频），再拼成最终文字 */
    private fun finalize(toPolish: List<Block>, doPolish: Boolean, elapsed: Long, activeCard: CardRef?) {
        setStatus(if (doPolish) L.t("正在精转 ${toPolish.size} 段…","Re-transcribing ${toPolish.size} segments…") else L.s("正在整理文字…"))
        worker.execute {
            if (doPolish) {
                toPolish.forEachIndexed { i, b ->
                    val wav = b.wav
                    if (wav != null) {
                        val index = i + 1
                        offlineExec.execute {
                            val audio = SegmentStore.readWavSamples(wav)
                            b.offline = transcribeLong(audio) { done, total ->
                                main.post { setStatus(L.t("精转中 · 第 $index/${toPolish.size} 段 $done/$total 句","Re-transcribing · segment $index/${toPolish.size} $done/$total lines")) }
                            }
                            b.done = true
                        }
                    }
                }
                try { offlineExec.submit { }.get(300, TimeUnit.SECONDS) } catch (ignored: Throwable) { }
            }

            val snapshot = synchronized(blocks) { blocks.toList() }
            val finalText = snapshot.joinToString(" ") { b -> (b.offline ?: b.stream).trim() }
                .replace(Regex("\\s+"), " ").trim()
            val segCount = snapshot.size
            val polishedCount = snapshot.count { it.offline != null && it.offline != it.stream }

            main.post {
                btnRecord.isEnabled = true
                synchronized(blocks) {
                    if (activeCard != null && blocks.isNotEmpty()) cardBodies.putIfAbsent(blocks.last(), activeCard)
                    blocks.forEach { b -> settleCard(b) }
                }
                currentCard = null
                liveCard = null
                copyAllCache = finalText
                // 只要录到了音频就落一条记录：实时没识别出字也存，音频留着让用户自己决定精转还是删
                val keptAudio = snapshot.any { it.wav != null }
                if (finalText.isNotBlank() || keptAudio) {
                    val dirRel = try {
                        segDir?.let { "segments/" + it.name } ?: ""
                    } catch (t: Throwable) { "" }
                    // 记下每段音频对应的文字，重转时才能只换选中的那几段
                    val segMap = LinkedHashMap<String, String>()
                    snapshot.forEach { b ->
                        val w = b.wav
                        if (w != null) segMap[w.name] = (b.offline ?: b.stream).trim()
                    }
                    val note = Note(
                        durationMs = elapsed,
                        text = finalText,
                        segmentDir = dirRel,
                        segTexts = Note.segJsonOf(segMap)
                    )
                    HistoryStore.add(note)
                    // 记住这条历史：之后用户再点某一段的精转，结果能回写到这条记录里
                    snapshot.forEach { it.noteId = note.id }
                    if (Prefs.autoCopy && finalText.isNotBlank()) copyText(silent = true)
                    setStatus(
                        if (finalText.isNotBlank())
                            L.t("已保存 · ${finalText.length} 字 · $segCount 段","Saved · ${finalText.length} chars · $segCount segments") +
                                (if (polishedCount > 0) L.t(" · 精转 $polishedCount 段"," · $polishedCount re-transcribed") else "")
                        else L.s("已保存 · 没识别出文字，音频留着可精转")
                    )
                } else {
                    setStatus(L.s("没有听到内容，再试一次？"))
                }
                tvTimer.text = formatTime(0)
                actionRow.visibility = if (finalText.isNotBlank() || keptAudio) View.VISIBLE else View.GONE
                emptyBlock.visibility = if (segList.childCount == 0) View.VISIBLE else View.GONE
                refreshLastCard()
            }
        }
    }

    private fun copyText(silent: Boolean = false) {
        val text = currentAllText().ifBlank { copyAllCache }.trim()
        if (text.isEmpty()) {
            if (!silent) toast(L.s("还没有文字"))
            return
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(L.s("声笺"), text))
        if (!silent) toast(L.s("已复制到剪贴板"))
    }

    private fun shareText() {
        val text = currentAllText().ifBlank { copyAllCache }.trim()
        if (text.isEmpty()) {
            toast(L.s("还没有文字"))
            return
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(intent, L.s("分享这段文字")))
    }

    private fun formatTime(ms: Long): String {
        val total = ms / 1000
        return String.format("%02d:%02d", total / 60, total % 60)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        super.onDestroy()
        player.release()
        recording = false
        recorder?.stop()
        recorder = null
        RecordingService.onAction = null
        RecordingService.timeText = null
        RecordingService.lineText = null
        RecordingService.uiPaused = false
        RecordingService.stop(this)
        worker.shutdownNow()
        offlineExec.shutdownNow()
        AsrEngine.releaseAll()
    }
}
