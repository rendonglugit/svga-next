// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample

import android.app.Activity
import android.animation.ValueAnimator
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import dev.svganext.player.SVGAImageView
import dev.svganext.player.SVGAParser
import dev.svganext.player.SVGAVideoEntity
import dev.svganext.sample.performance.BenchmarkConfig
import dev.svganext.sample.performance.BenchmarkGcScope
import dev.svganext.sample.performance.BenchmarkRunner
import dev.svganext.sample.performance.BenchmarkScenario
import dev.svganext.sample.performance.localizedEngineLabel
import dev.svganext.sample.performance.BenchmarkSource
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.util.Locale

/** Same-resource, sequential device measurements; no prefilled performance scores. */
class PerformanceActivity : Activity() {
    private val gcScope = BenchmarkGcScope()
    private lateinit var sourceSpinner: Spinner
    private lateinit var scenarioSpinner: Spinner
    private lateinit var roundsSpinner: Spinner
    private lateinit var customUrlEdit: EditText
    private lateinit var refreshPreviewButton: Button
    private lateinit var gcButton: Button
    private lateinit var start: Button
    private lateinit var stop: Button
    private lateinit var export: Button
    private lateinit var status: TextView
    private lateinit var conditions: TextView
    private lateinit var previewStatus: TextView
    private lateinit var preview: FrameLayout
    private lateinit var previewSvgaNextBtn: Button
    private lateinit var previewOfficialBtn: Button
    private var activePreviewPlayer: View? = null
    private val cells = LinkedHashMap<String, List<TextView>>()
    private var runner: BenchmarkRunner? = null
    private var report: JSONObject? = null
    private var svgaNextFirst = true
    private var currentPreviewEngine = "svga-next"
    private var running = false
    private val folder get() = File(filesDir, "benchmarks").apply { mkdirs() }
    private val sampleOptions = listOf(3, 5, 10, 20)
    private val sources get() = BenchmarkSource.DEFAULT_SOURCES.sortedBy { it !is BenchmarkSource.Asset }
    private val scenarios = BenchmarkScenario.values().toList()

    private var wasChinese = false

    override fun onResume() {
        super.onResume()
        SampleI18n.init(this)
        if (wasChinese != SampleI18n.isZh) recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SampleI18n.init(this)
        wasChinese = SampleI18n.isZh
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(16)) }
        val scroll = ScrollView(this).apply { isFillViewport = true; fitsSystemWindows = true; setBackgroundColor(DemoUi.surface); addView(body) }

        body.addView(DemoUi.navigation(this), LinearLayout.LayoutParams(-1, -2))
        body.addView(text(SampleI18n.t("性能对比与基准", "Performance benchmarks"), 25f, Color.rgb(24, 34, 52)))
        body.addView(text(SampleI18n.t("SVGA-Next  ·  官方 SVGAPlayer", "SVGA-Next · Official SVGAPlayer"), 15f))
        body.addView(text(SampleI18n.t("相同素材、相同场景，分开比较解析、缓存与播放成本。", "Same assets and scenarios; separate decode, cache and playback costs."), 12f))

        // 导航提示 Banner
        val tipBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            val bg = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(235, 245, 255))
                setStroke(dp(1), Color.rgb(180, 215, 250))
                cornerRadius = dp(6).toFloat()
            }
            background = bg
        }
        tipBanner.addView(TextView(this).apply {
            text = SampleI18n.t("💡 提示：本页用于自动化多轮采样对比。若要在 Android Studio 中录制 CPU Trace 或 Dump 堆内存，请使用首页「Profiler 专项监测实验室」对应专区页面。", "Use this page for repeated automated measurements. For CPU traces and heap dumps, use the dedicated Profiler labs.")
            textSize = 11f
            setTextColor(Color.rgb(20, 80, 160))
        })
        body.addView(tipBanner, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(6) })

        // 场景选择
        body.addView(text(SampleI18n.t("测试场景维度：", "Benchmark scenario"), 12f, Color.rgb(80, 90, 105)))
        scenarioSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@PerformanceActivity, android.R.layout.simple_spinner_dropdown_item,
                scenarios.map { "${it.label} — ${it.description}" })
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    updatePreviewContainerHeight()
                    if (!running) {
                        showLivePreview(currentPreviewEngine)
                    }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        body.addView(scenarioSpinner, LinearLayout.LayoutParams(-1, dp(44)))

        // 资源选择与轮数
        body.addView(text(SampleI18n.t("资源来源与采样轮数：", "Asset and sample count"), 12f, Color.rgb(80, 90, 105)))
        sourceSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@PerformanceActivity, android.R.layout.simple_spinner_dropdown_item,
                sources.map { it.displayName } + listOf(SampleI18n.t("自定义网络 URL…", "Custom network URL…")))
        }
        roundsSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@PerformanceActivity, android.R.layout.simple_spinner_dropdown_item,
                sampleOptions.map { SampleI18n.t("$it 轮采样", "$it samples") }); setSelection(1)
        }
        val selectors = LinearLayout(this)
        selectors.addView(sourceSpinner, LinearLayout.LayoutParams(0, dp(44), 2.2f))
        selectors.addView(roundsSpinner, LinearLayout.LayoutParams(0, dp(44), 1f))
        body.addView(selectors)

        customUrlEdit = EditText(this).apply {
            hint = SampleI18n.t("输入公开 SVGA 网络地址 (http:// 或 https://)", "Enter a public SVGA URL (http:// or https://)")
            visibility = View.GONE
            textSize = 12f
        }
        body.addView(customUrlEdit, LinearLayout.LayoutParams(-1, -2))
        refreshPreviewButton = Button(this).apply {
            text = SampleI18n.t("预览网络素材", "Preview network asset")
            visibility = View.GONE
            setOnClickListener { showLivePreview(currentPreviewEngine) }
        }
        body.addView(refreshPreviewButton)

        sourceSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                customUrlEdit.visibility = if (position >= sources.size) View.VISIBLE else View.GONE
                refreshPreviewButton.visibility = customUrlEdit.visibility
                if (!running) {
                    showLivePreview(currentPreviewEngine)
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // 操作按钮行
        val buttons = LinearLayout(this)
        gcButton = Button(this).apply { text = SampleI18n.t("手动 GC", "Force GC"); setOnClickListener { runManualGc() } }
        start = Button(this).apply { text = SampleI18n.t("开始对比", "Start benchmark"); setOnClickListener { begin() } }
        stop = Button(this).apply { text = SampleI18n.t("停止", "Stop"); isEnabled = false; setOnClickListener { cancel() } }
        export = Button(this).apply { text = SampleI18n.t("导出 JSON", "Export JSON"); isEnabled = false; setOnClickListener { export() } }
        listOf(start, stop).forEach { buttons.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        body.addView(buttons)
        val reportActions = LinearLayout(this)
        listOf(gcButton, export).forEach { reportActions.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        body.addView(reportActions)

        status = text(SampleI18n.t("初始化中：正在执行页面进入 GC 归一化…", "Initializing · Normalizing heap with GC…"), 13f, DemoUi.accent)
        DemoUi.status(status)
        body.addView(status)

        conditions = text(SampleI18n.t("480 × 270 px · 预热 1 轮 · 每库播放 3 秒 · 官方基线 662d0dc", "480 × 270 px · 1 warm-up · 3s per engine · upstream baseline 662d0dc"), 11f)
        body.addView(conditions)

        // 动画常驻展示视窗 Card
        val previewCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            val bg = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(dp(1), Color.rgb(215, 225, 238))
                cornerRadius = dp(8).toFloat()
            }
            background = bg
        }
        body.addView(previewCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(8) })

        val previewHeaderBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        previewHeaderBar.addView(text(SampleI18n.t("动画展示视窗", "Animation preview"), 14f, Color.rgb(24, 34, 52)), LinearLayout.LayoutParams(0, -2, 1f))

        previewSvgaNextBtn = Button(this).apply {
            text = "🟢 SVGA-Next"
            textSize = 10f
            setOnClickListener {
                currentPreviewEngine = "svga-next"
                updatePreviewButtons()
                showLivePreview("svga-next")
            }
        }
        previewOfficialBtn = Button(this).apply {
            text = SampleI18n.t("⚪ 官方", "Official")
            textSize = 10f
            setOnClickListener {
                currentPreviewEngine = "official"
                updatePreviewButtons()
                showLivePreview("official")
            }
        }
        previewHeaderBar.addView(previewSvgaNextBtn)
        previewHeaderBar.addView(previewOfficialBtn)
        previewCard.addView(previewHeaderBar)

        previewStatus = text(SampleI18n.t("正在加载初始动画预览…", "Loading animation preview…"), 11f, DemoUi.secondary)
        previewCard.addView(previewStatus)

        preview = FrameLayout(this).apply {
            val innerBg = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(245, 248, 252))
                cornerRadius = dp(6).toFloat()
            }
            background = innerBg
            visibility = View.VISIBLE
        }
        previewCard.addView(preview, LinearLayout.LayoutParams(-1, dp(200)).apply { topMargin = dp(6) })

        // 指标表格
        body.addView(DemoUi.heading(this, SampleI18n.t("基准实测结果", "Benchmark results")))
        body.addView(text(SampleI18n.t("— 表示未测量，不代表 0。缓存、CPU 记录耗时与进程内存快照不可等同 GPU 或实际峰值。", "— means not measured, not zero. Cache, CPU recording time and process snapshots are not GPU timings or peak memory."), 13f, DemoUi.secondary))
        val table = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0) }
        // Keep all 3 engines readable on a narrow phone and with larger font sizes.
        val resultScroll = android.widget.HorizontalScrollView(this).apply { isFillViewport = true }
        table.minimumWidth = dp(560)
        resultScroll.addView(table, android.widget.FrameLayout.LayoutParams(-2, -2))
        body.addView(resultScroll)
        table.addView(metricRow(SampleI18n.t("指标", "Metric"), "SVGA-Next", SampleI18n.t("官方", "Official"), SampleI18n.t("官方+缓存", "Official + cache"), header = true))
        listOf(
            "parse" to SampleI18n.t("内核/网络解析中位 / P95 ms", "Decode / network median / P95 ms"), "repeat" to SampleI18n.t("重复加载中位 / P95 ms", "Repeat load median / P95 ms"),
            "repeat_hits" to SampleI18n.t("重复加载命中 / 请求", "Repeat cache hits / requests"),
            "fps" to SampleI18n.t("实际绘制 / 素材 FPS", "Draw / source FPS"), "draw" to "onDraw P95 ms", "interval" to SampleI18n.t("主线程帧间隔 P95 ms", "Main-thread interval P95 ms"),
            "resource" to SampleI18n.t("位图+编码估算 MiB", "Bitmap + encoded estimate MiB"), "cache" to SampleI18n.t("重复加载缓存权重 KiB", "Repeat-load cache weight KiB"),
            "java" to SampleI18n.t("Java 堆快照变化 MiB", "Java heap change MiB"), "pss" to SampleI18n.t("进程 PSS 变化 MiB", "Process PSS change MiB")
        ).forEach { (id, label) ->
            val row = metricRow(label, "—", "—", "—")
            cells[id] = (1..3).map { row.getChildAt(it) as TextView }
            table.addView(row)
        }

        body.addView(text(SampleI18n.t("测试说明：\n1. 普通页面：标准分辨率单 View 渲染对比。\n2. 全屏：内容区实际画布，导出实际 View 尺寸。\n3. 六 View：同一已解析实体共播（不代表滚动重绑或并发解码）。\n4. 大图小控件：64×64 dp 小控件测试降采样能力与 Bitmap 内存节约。\n测试启动前与各引擎开始前均自动执行深度 GC 归一化。测试期间视窗实时展示实测画面，测试完成后持续回放当前动画。", "Scenarios:\n1. Single view: standard-size rendering.\n2. Fullscreen: actual content canvas; view dimensions are exported.\n3. Six views: one shared decoded entity, not concurrent decode or scrolling.\n4. Small widget: 64 × 64 dp downsampling and bitmap memory.\nGC is run before testing and each engine. The preview shows live measurements, then resumes playback."), 11f))
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) body.addView(text(SampleI18n.t("当前为调试构建。结果用于本场景对比，不代表发布版或所有设备。", "Debug build. Results describe this scenario, not release builds or all devices."), 11f))

        DemoUi.polish(body)
        DemoUi.styleButton(start, true)
        setContentView(scroll)

        val prior = File(folder, "latest.json")
        if (prior.isFile) runCatching { showReport(JSONObject(prior.readText()), previous = true) }.onFailure { report = null }

        updatePreviewButtons()
        updatePreviewContainerHeight()

        // The runner normalizes memory itself; avoid racing it with a second
        // initial GC task (especially on automated launches).
        if (report == null) status.text = SampleI18n.t("就绪 · 启动基准时自动执行 GC", "Ready · GC runs automatically when benchmarking")
        if (!intent.getBooleanExtra("benchmark_auto", false)) showLivePreview(currentPreviewEngine)
        applyLaunchRequest(intent)
    }

    private fun updatePreviewButtons() {
        if (currentPreviewEngine == "svga-next" || currentPreviewEngine == "readable") {
            previewSvgaNextBtn.text = "SVGA-Next ✓"
            DemoUi.styleButton(previewSvgaNextBtn, true)
            previewOfficialBtn.text = SampleI18n.t("官方", "Official")
            DemoUi.styleButton(previewOfficialBtn)
        } else {
            previewSvgaNextBtn.text = "SVGA-Next"
            DemoUi.styleButton(previewSvgaNextBtn)
            previewOfficialBtn.text = SampleI18n.t("官方 ✓", "Official ✓")
            DemoUi.styleButton(previewOfficialBtn, true, DemoUi.officialSelected)
        }
    }

    private fun updatePreviewContainerHeight() {
        val selectedScenario = scenarios[scenarioSpinner.selectedItemPosition]
        val previewHeightDp = when (selectedScenario) {
            BenchmarkScenario.NORMAL -> 220
            BenchmarkScenario.FULLSCREEN -> 320
            BenchmarkScenario.LIST -> 240
            BenchmarkScenario.DOWNSAMPLE_WIDGET -> 140
        }
        preview.layoutParams.height = dp(previewHeightDp)
        preview.requestLayout()
    }

    private fun getSelectedSource(): BenchmarkSource? {
        val index = sourceSpinner.selectedItemPosition
        return if (index in sources.indices) {
            sources[index]
        } else {
            val url = customUrlEdit.text.toString().trim()
            if (DemoUi.isHttpUrl(url)) BenchmarkSource.Network(url, SampleI18n.t("自定义 · $url", "Custom · $url")) else null
        }
    }

    private fun showLivePreview(engineId: String) {
        if (running) return
        stopCurrentPreview()
        preview.removeAllViews()
        val currentSource = getSelectedSource() ?: run {
            previewStatus.text = SampleI18n.t("请输入有效的网络地址，再点击预览", "Enter a valid URL, then tap Preview")
            return
        }
        val dm = resources.displayMetrics
        val selectedScenario = scenarios[scenarioSpinner.selectedItemPosition]
        val (w, h) = when (selectedScenario) {
            BenchmarkScenario.NORMAL -> Pair(dp(260), dp(160))
            BenchmarkScenario.FULLSCREEN -> Pair(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            BenchmarkScenario.LIST -> Pair(dp(260), dp(160))
            BenchmarkScenario.DOWNSAMPLE_WIDGET -> Pair(dp(64), dp(64))
        }

        if (engineId == "svga-next" || engineId == "readable") {
            previewStatus.text = SampleI18n.t("SVGA-Next · 正在加载预览…", "SVGA-Next · Loading preview…")
            val player = SVGAImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                loops = 0
            }
            activePreviewPlayer = player
            preview.addView(player, FrameLayout.LayoutParams(w, h, Gravity.CENTER))
            val parser = SVGAParser(this)
            val parseW = if (w > 0) w else dm.widthPixels
            val parseH = if (h > 0) h else dp(320)
            parser.setFrameSize(parseW, parseH)
            val callback = object : SVGAParser.ParseCompletion {
                override fun onComplete(videoItem: SVGAVideoEntity) {
                    runOnUiThread {
                        if (activePreviewPlayer === player) {
                            player.setVideoItem(videoItem)
                            player.startAnimation()
                            previewStatus.text = SampleI18n.t("【SVGA-Next 正在播放】FPS: ${videoItem.FPS} · ${videoItem.videoSize.width.toInt()}×${videoItem.videoSize.height.toInt()}", "SVGA-Next playing · FPS: ${videoItem.FPS} · ${videoItem.videoSize.width.toInt()}×${videoItem.videoSize.height.toInt()}")
                        } else videoItem.clear()
                    }
                }
                override fun onError() { runOnUiThread { if (activePreviewPlayer === player) previewStatus.text = SampleI18n.t("SVGA-Next 加载失败 · 请检查地址后重试", "SVGA-Next load failed · Check the address and retry") } }
            }
            when (currentSource) {
                is BenchmarkSource.Asset -> parser.decodeFromAssets(currentSource.path, callback)
                is BenchmarkSource.Network -> parser.decodeFromURL(URL(currentSource.url), callback)
            }
        } else {
            previewStatus.text = SampleI18n.t("官方 SVGAPlayer · 正在加载预览…", "Official SVGAPlayer · Loading preview…")
            val player = dev.svganext.upstream.SVGAImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                loops = 0
            }
            activePreviewPlayer = player
            preview.addView(player, FrameLayout.LayoutParams(w, h, Gravity.CENTER))
            dev.svganext.sample.performance.OfficialDemoAudio.ensureMuted()
            val parser = dev.svganext.upstream.SVGAParser(this)
            val parseW = if (w > 0) w else dm.widthPixels
            val parseH = if (h > 0) h else dp(320)
            parser.setFrameSize(parseW, parseH)
            val callback = object : dev.svganext.upstream.SVGAParser.ParseCompletion {
                override fun onComplete(videoItem: dev.svganext.upstream.SVGAVideoEntity) {
                    runOnUiThread {
                        if (activePreviewPlayer === player) {
                            player.setVideoItem(videoItem)
                            player.startAnimation()
                            previewStatus.text = SampleI18n.t("【官方 SVGAPlayer 正在播放】FPS: ${videoItem.FPS} · ${videoItem.videoSize.width.toInt()}×${videoItem.videoSize.height.toInt()}", "Official SVGAPlayer playing · FPS: ${videoItem.FPS} · ${videoItem.videoSize.width.toInt()}×${videoItem.videoSize.height.toInt()}")
                        } else videoItem.clear()
                    }
                }
                override fun onError() { runOnUiThread { if (activePreviewPlayer === player) previewStatus.text = SampleI18n.t("官方加载失败 · 请检查地址后重试", "Official player load failed · Check the address and retry") } }
            }
            when (currentSource) {
                is BenchmarkSource.Asset -> parser.decodeFromAssets(currentSource.path, callback)
                is BenchmarkSource.Network -> parser.decodeFromURL(URL(currentSource.url), callback)
            }
        }
    }

    private fun stopCurrentPreview() {
        val p = activePreviewPlayer
        activePreviewPlayer = null
        if (p is SVGAImageView) {
            p.stopAnimation(false)
            p.setImageDrawable(null)
        } else if (p is dev.svganext.upstream.SVGAImageView) {
            p.stopAnimation(false)
            p.setImageDrawable(null)
        }
    }

    private fun runManualGc() {
        gcButton.isEnabled = false
        start.isEnabled = false
        status.text = SampleI18n.t("正在执行深度 GC 归一化与引用清理…", "Running GC and clearing references…")
        gcScope.run {
            gcButton.isEnabled = true
            start.isEnabled = !running
            status.text = SampleI18n.t("手动 GC 归一化完成，当前 Java 堆：${it.javaHeapBytes / 1048576} MiB", "GC complete · Java heap: ${it.javaHeapBytes / 1048576} MiB")
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyLaunchRequest(intent)
    }

    private fun applyLaunchRequest(request: Intent) {
        if (!request.getBooleanExtra("benchmark_auto", false)) return
        request.removeExtra("benchmark_auto")
        cancel()
        if (request.hasExtra("benchmark_svga_next_first")) {
            svgaNextFirst = request.getBooleanExtra("benchmark_svga_next_first", true)
        }
        val scenarioKey = request.getStringExtra("benchmark_scenario")
        if (!scenarioKey.isNullOrBlank()) {
            val scenarioIdx = scenarios.indexOfFirst { it.name.equals(scenarioKey, ignoreCase = true) }
            if (scenarioIdx >= 0) {
                scenarioSpinner.setSelection(scenarioIdx)
                updatePreviewContainerHeight()
            }
        }
        val assetKey = request.getStringExtra("benchmark_asset") ?: "heartbeat.svga"
        val found = sources.indexOfFirst { (it as? BenchmarkSource.Asset)?.path == assetKey }
        if (found >= 0) sourceSpinner.setSelection(found)
        roundsSpinner.setSelection(sampleOptions.indexOf(request.getIntExtra("benchmark_samples", 5)).takeIf { it >= 0 } ?: 1)
        preview.post { begin() }
    }

    private fun begin() {
        if (running) return
        gcScope.cancel()
        val enabled = if (Build.VERSION.SDK_INT >= 26) ValueAnimator.areAnimatorsEnabled()
                      else Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0
        if (!enabled) { status.text = SampleI18n.t("系统已禁用动画，启用后才能比较播放性能", "System animations are disabled. Enable them before benchmarking playback."); return }
        val selectedScenario = scenarios[scenarioSpinner.selectedItemPosition]
        val selectedSource = getSelectedSource() ?: run {
            status.text = SampleI18n.t("请输入有效的 http:// 或 https:// 网络地址", "Enter a valid http:// or https:// URL")
            return
        }
        stopCurrentPreview()
        preview.removeAllViews()
        report = null
        cells.values.flatten().forEach { it.text = "—" }

        val dm = resources.displayMetrics
        val (w, h, previewHeightDp) = when (selectedScenario) {
            BenchmarkScenario.NORMAL -> Triple(480, 270, 200)
            BenchmarkScenario.FULLSCREEN -> Triple(dm.widthPixels, dm.heightPixels, 360)
            BenchmarkScenario.LIST -> Triple(480, 270, 300)
            BenchmarkScenario.DOWNSAMPLE_WIDGET -> Triple(dp(64), dp(64), 160)
        }

        val config = BenchmarkConfig(
            source = selectedSource,
            scenario = selectedScenario,
            width = w,
            height = h,
            samples = sampleOptions[roundsSpinner.selectedItemPosition]
        )

        preview.layoutParams.height = dp(previewHeightDp)
        preview.requestLayout()

        setRunning(true)
        conditions.text = SampleI18n.t("[${config.scenario.label}] ${config.asset} · ${config.width} × ${config.height} px · ${config.samples} 轮", "[${config.scenario.label}] ${config.asset} · ${config.width} × ${config.height} px · ${config.samples} samples")
        writeState("running")

        val selected = BenchmarkRunner(this, preview)
        runner = selected
        selected.run(config, svgaNextFirst, {
            status.text = it
            previewStatus.text = SampleI18n.t("【实时实测中】$it", "Running · $it")
        }) { result ->
            runner = null
            setRunning(false)
            result.fold(onSuccess = { data ->
                File(folder, "latest.json").writeText(data.toString(2))
                writeState("complete")
                showReport(data, previous = false)
                // 测试完成后，视窗自动持续播放动画，方便用户现场查验
                showLivePreview(currentPreviewEngine)
            }, onFailure = { error ->
                status.text = SampleI18n.t("未完成：${error.message}", "Incomplete: ${error.message}")
                writeState("failed", error.message)
                showLivePreview(currentPreviewEngine)
            })
        }
        svgaNextFirst = !svgaNextFirst
    }

    private fun showReport(data: JSONObject, previous: Boolean) {
        report = data
        val engines = data.getJSONArray("engines")
        val byId = (0 until engines.length()).associate { engines.getJSONObject(it).let { value -> value.getString("id") to value } }
        fun format(value: Double?) = value?.let { String.format(Locale.US, "%.2f", it) } ?: "—"
        fun render(engine: JSONObject): Map<String, String> {
            if (engine.optString("status", "complete") != "complete") return cells.keys.associateWith { "—" }
            val playback = engine.getJSONObject("render")
            val before = engine.getJSONObject("memory_before"); val after = engine.getJSONObject("memory_after")
            val pss = if (before.isNull("process_pss_bytes") || after.isNull("process_pss_bytes")) null
                      else (after.getLong("process_pss_bytes") - before.getLong("process_pss_bytes")) / 1048576.0
            val scenarioName = engine.optString("scenario", data.optString("scenario", "NORMAL"))
            val drawFps = playback.getDouble("draw_fps")
            val sourceFps = engine.getInt("source_fps")
            val fpsText = if (scenarioName == "LIST") {
                "${format(drawFps / 6.0)}×6 / $sourceFps"
            } else {
                "${format(drawFps)} / $sourceFps"
            }
            return mapOf(
                "parse" to "${format(engine.getDouble("kernel_parse_median_ms"))} / ${format(engine.getDouble("kernel_parse_p95_ms"))}",
                "repeat" to "${format(engine.getDouble("repeat_load_median_ms"))} / ${format(engine.getDouble("repeat_load_p95_ms"))}",
                "repeat_hits" to if (engine.has("repeat_requests") && !engine.isNull("repeat_requests") && !engine.isNull("repeat_cache_hits"))
                    "${engine.getLong("repeat_cache_hits")} / ${engine.getLong("repeat_requests")}" else "—",
                "fps" to fpsText,
                "draw" to format(playback.takeUnless { it.isNull("on_draw_p95_ms") }?.getDouble("on_draw_p95_ms")),
                "interval" to format(playback.takeUnless { it.isNull("main_callback_interval_p95_ms") }?.getDouble("main_callback_interval_p95_ms")),
                "resource" to format(engine.getLong("estimated_resource_bytes") / 1048576.0),
                "cache" to format(engine.getLong("cache_owned_bytes") / 1024.0),
                "java" to format((after.getLong("java_heap_bytes") - before.getLong("java_heap_bytes")) / 1048576.0),
                "pss" to format(pss))
        }
        val svgaNext = render(byId["svga-next"] ?: checkNotNull(byId["readable"]))
        val official = render(checkNotNull(byId["official"]))
        val officialCache = byId["official-cache"]?.let(::render)
        cells.forEach { (key, columns) ->
            columns[0].text = svgaNext[key]
            columns[1].text = official[key]
            columns[2].text = officialCache?.get(key) ?: "—"
        }
        val failures = byId.values.filter { it.optString("status", "complete") != "complete" }
        status.text = if (failures.isNotEmpty()) {
            SampleI18n.t("测试结束（部分失败） · ", "Benchmark finished (with failures) · ") +
                failures.joinToString { engine ->
                    localizedEngineLabel(engine.optString("id")) + ": " + SampleI18n.details(engine.optString("error"))
                }
        } else if (previous) SampleI18n.t("上次实测 · ${data.getJSONObject("device").getString("model")} / API ${data.getJSONObject("device").getInt("sdk")}", "Previous result · ${data.getJSONObject("device").getString("model")} / API ${data.getJSONObject("device").getInt("sdk")}")
        else SampleI18n.t("实测完成 · ${data.getJSONObject("device").getString("model")} / API ${data.getJSONObject("device").getInt("sdk")}", "Benchmark complete · ${data.getJSONObject("device").getString("model")} / API ${data.getJSONObject("device").getInt("sdk")}")
        val scenarioLabel = BenchmarkScenario.entries.firstOrNull { it.name == data.optString("scenario") }?.label
            ?: SampleI18n.t("普通页面", "Single view")
        conditions.text = SampleI18n.t("[$scenarioLabel] ${data.getString("asset")} · ${data.getInt("samples")} 轮 · ${data.getInt("width_px")} × ${data.getInt("height_px")} px · ${data.getString("captured_at_utc")}", "[$scenarioLabel] ${data.getString("asset")} · ${data.getInt("samples")} samples · ${data.getInt("width_px")} × ${data.getInt("height_px")} px · ${data.getString("captured_at_utc")}")
        conditions.append("\n" + if (data.optString("repeat_decode_policy") == "ORIGINAL")
            SampleI18n.t("重复加载统一原图；内核解析按场景采样。", "All repeat loads use original resolution; kernel decode uses scenario sampling.")
        else SampleI18n.t("历史结果：重复加载采样策略不一定一致。", "Historical result: repeat-load sampling may differ across engines."))
        export.isEnabled = !running
    }

    private fun setRunning(value: Boolean) {
        running = value
        start.isEnabled = !value; stop.isEnabled = value; gcButton.isEnabled = !value
        export.isEnabled = !value && report != null
        scenarioSpinner.isEnabled = !value; sourceSpinner.isEnabled = !value; roundsSpinner.isEnabled = !value
        customUrlEdit.isEnabled = !value
        refreshPreviewButton.isEnabled = !value
        previewSvgaNextBtn.isEnabled = !value; previewOfficialBtn.isEnabled = !value
    }

    private fun cancel() {
        runner?.close(); runner = null
        if (running) {
            setRunning(false)
            status.text = SampleI18n.t("已停止，未生成本轮结果", "Stopped · No result for this run")
            writeState("cancelled")
            showLivePreview(currentPreviewEngine)
        }
    }

    private fun export() {
        if (report == null) return
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            type = "application/json"; addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_TITLE, "svga-next-performance.json")
        }, 7)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 7 && resultCode == RESULT_OK) data?.data?.let { uri ->
            runCatching { checkNotNull(contentResolver.openOutputStream(uri)) { SampleI18n.t("无法打开目标文件", "Could not open destination file") }.use { it.write(checkNotNull(report).toString(2).toByteArray()) } }
                .onSuccess { Toast.makeText(this, SampleI18n.t("已导出实测数据", "Benchmark data exported"), Toast.LENGTH_SHORT).show() }
                .onFailure { Toast.makeText(this, SampleI18n.t("导出失败：${it.message}", "Export failed: ${it.message}"), Toast.LENGTH_SHORT).show() }
        }
    }

    override fun onPause() {
        gcScope.cancel()
        if (::gcButton.isInitialized) gcButton.isEnabled = true
        if (::start.isInitialized) start.isEnabled = true
        cancel()
        stopCurrentPreview()
        super.onPause()
    }

    private fun writeState(state: String, error: String? = null) = File(folder, "status.json").writeText(JSONObject().put("state", state).put("error", error ?: JSONObject.NULL).toString())
    override fun onStop() {
        gcScope.cancel()
        super.onStop()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun text(value: String, size: Float, color: Int = Color.rgb(65, 75, 90)) = TextView(this).apply { text = value; textSize = size; setTextColor(color); setPadding(0, dp(3), 0, dp(3)) }
    private fun metricRow(label: String, left: String, right: String, control: String, header: Boolean = false) = LinearLayout(this).apply {
        setBackgroundColor(if (header) Color.rgb(226, 236, 235) else Color.WHITE)
        setPadding(dp(8), dp(6), dp(8), dp(6))
        listOf(label, left, right, control).forEachIndexed { index, value ->
            addView(text(value, if (header) 13f else 12f).apply { if (header) setTypeface(typeface, android.graphics.Typeface.BOLD); if (index > 0) gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, -2, if (index == 0) 1.5f else 1f))
        }
    }
}
