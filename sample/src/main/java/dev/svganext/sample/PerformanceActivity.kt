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
import dev.svganext.sample.performance.BenchmarkGcHelper
import dev.svganext.sample.performance.BenchmarkRunner
import dev.svganext.sample.performance.BenchmarkScenario
import dev.svganext.sample.performance.BenchmarkSource
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.util.Locale

/** Same-resource, sequential device measurements; no prefilled performance scores. */
class PerformanceActivity : Activity() {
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
    private val sampleOptions = listOf(3, 5, 10)
    private val sources = BenchmarkSource.DEFAULT_SOURCES
    private val scenarios = BenchmarkScenario.values().toList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SampleI18n.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(16)) }
        val scroll = ScrollView(this).apply { isFillViewport = true; fitsSystemWindows = true; setBackgroundColor(DemoUi.surface); addView(body) }

        body.addView(DemoUi.back(this), LinearLayout.LayoutParams(-2, -2))
        body.addView(text("性能对比与基准", 25f, Color.rgb(24, 34, 52)))
        body.addView(text("SVGA-Next  ·  官方 SVGAPlayer", 15f))
        body.addView(text("相同素材、相同场景，分开比较解析、缓存与播放成本。", 12f))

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
            text = "💡 提示：本页用于自动化多轮采样对比。若要在 Android Studio 中录制 CPU Trace 或 Dump 堆内存，请使用首页「Profiler 专项监测实验室」对应专区页面。"
            textSize = 11f
            setTextColor(Color.rgb(20, 80, 160))
        })
        body.addView(tipBanner, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(6) })

        // 场景选择
        body.addView(text("测试场景维度：", 12f, Color.rgb(80, 90, 105)))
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
        body.addView(text("资源来源与采样轮数：", 12f, Color.rgb(80, 90, 105)))
        sourceSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@PerformanceActivity, android.R.layout.simple_spinner_dropdown_item,
                sources.map { it.displayName } + listOf("自定义网络 URL…"))
        }
        roundsSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@PerformanceActivity, android.R.layout.simple_spinner_dropdown_item,
                sampleOptions.map { "$it 轮采样" }); setSelection(1)
        }
        val selectors = LinearLayout(this)
        selectors.addView(sourceSpinner, LinearLayout.LayoutParams(0, dp(44), 2.2f))
        selectors.addView(roundsSpinner, LinearLayout.LayoutParams(0, dp(44), 1f))
        body.addView(selectors)

        customUrlEdit = EditText(this).apply {
            hint = "输入公开 SVGA 网络地址 (http:// 或 https://)"
            visibility = View.GONE
            textSize = 12f
        }
        body.addView(customUrlEdit, LinearLayout.LayoutParams(-1, -2))
        refreshPreviewButton = Button(this).apply {
            text = "预览网络素材"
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
        gcButton = Button(this).apply { text = "手动 GC"; setOnClickListener { runManualGc() } }
        start = Button(this).apply { text = "开始对比"; setOnClickListener { begin() } }
        stop = Button(this).apply { text = "停止"; isEnabled = false; setOnClickListener { cancel() } }
        export = Button(this).apply { text = "导出 JSON"; isEnabled = false; setOnClickListener { export() } }
        listOf(start, stop).forEach { buttons.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        body.addView(buttons)
        val reportActions = LinearLayout(this)
        listOf(gcButton, export).forEach { reportActions.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        body.addView(reportActions)

        status = text("初始化中：正在执行页面进入 GC 归一化…", 13f, DemoUi.accent)
        DemoUi.status(status)
        body.addView(status)

        conditions = text("480 × 270 px · 预热 1 轮 · 每库播放 3 秒 · 官方基线 662d0dc", 11f)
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
        previewHeaderBar.addView(text("动画展示视窗", 14f, Color.rgb(24, 34, 52)), LinearLayout.LayoutParams(0, -2, 1f))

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
            text = "⚪ 官方"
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

        previewStatus = text("正在加载初始动画预览…", 11f, DemoUi.secondary)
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
        body.addView(DemoUi.heading(this, "基准实测结果"))
        body.addView(text("— 表示未测量，不代表 0。缓存、CPU 记录耗时与进程内存快照不可等同 GPU 或实际峰值。", 13f, DemoUi.secondary))
        val table = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0) }
        // Keep all 3 engines readable on a narrow phone and with larger font sizes.
        val resultScroll = android.widget.HorizontalScrollView(this).apply { isFillViewport = true }
        table.minimumWidth = dp(560)
        resultScroll.addView(table, android.widget.FrameLayout.LayoutParams(-2, -2))
        body.addView(resultScroll)
        table.addView(metricRow("指标", "SVGA-Next", "官方", "官方+缓存", header = true))
        listOf(
            "parse" to "内核/网络解析中位 / P95 ms", "repeat" to "重复加载中位 / P95 ms",
            "fps" to "实际绘制 / 素材 FPS", "draw" to "onDraw P95 ms", "interval" to "主线程帧间隔 P95 ms",
            "resource" to "位图+编码估算 MiB", "cache" to "重复加载缓存权重 KiB",
            "java" to "Java 堆快照变化 MiB", "pss" to "进程 PSS 变化 MiB"
        ).forEach { (id, label) ->
            val row = metricRow(label, "—", "—", "—")
            cells[id] = (1..3).map { row.getChildAt(it) as TextView }
            table.addView(row)
        }

        body.addView(text("测试说明：\n1. 普通页面：标准分辨率单 View 渲染对比。\n2. 全屏：内容区实际画布，导出实际 View 尺寸。\n3. 六 View：同一已解析实体共播（不代表滚动重绑或并发解码）。\n4. 大图小控件：64×64 dp 小控件测试降采样能力与 Bitmap 内存节约。\n测试启动前与各引擎开始前均自动执行深度 GC 归一化。测试期间视窗实时展示实测画面，测试完成后持续回放当前动画。", 11f))
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) body.addView(text("当前为调试构建。结果用于本场景对比，不代表发布版或所有设备。", 11f))

        DemoUi.polish(body)
        DemoUi.styleButton(start, true)
        setContentView(scroll)

        val prior = File(folder, "latest.json")
        if (prior.isFile) runCatching { showReport(JSONObject(prior.readText()), previous = true) }.onFailure { report = null }

        updatePreviewButtons()
        updatePreviewContainerHeight()

        // 进入页面前自动执行一次 GC 归一化，并展示初始动画预览
        BenchmarkGcHelper.forceGcAndStabilize {
            status.text = "已完成页面进入 GC 归一化，基准内存：${it.javaHeapBytes / 1048576} MiB"
            showLivePreview(currentPreviewEngine)
        }

        applyLaunchRequest(intent)
    }

    private fun updatePreviewButtons() {
        if (currentPreviewEngine == "svga-next" || currentPreviewEngine == "readable") {
            previewSvgaNextBtn.text = "SVGA-Next ✓"
            DemoUi.styleButton(previewSvgaNextBtn, true)
            previewOfficialBtn.text = "官方"
            DemoUi.styleButton(previewOfficialBtn)
        } else {
            previewSvgaNextBtn.text = "SVGA-Next"
            DemoUi.styleButton(previewSvgaNextBtn)
            previewOfficialBtn.text = "官方 ✓"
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
            if (DemoUi.isHttpUrl(url)) BenchmarkSource.Network(url, "自定义 · $url") else null
        }
    }

    private fun showLivePreview(engineId: String) {
        if (running) return
        stopCurrentPreview()
        preview.removeAllViews()
        val currentSource = getSelectedSource() ?: run {
            previewStatus.text = "请输入有效的网络地址，再点击预览"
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
            previewStatus.text = "SVGA-Next · 正在加载预览…"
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
                            previewStatus.text = "【SVGA-Next 正在播放】FPS: ${videoItem.FPS} · ${videoItem.videoSize.width.toInt()}×${videoItem.videoSize.height.toInt()}"
                        } else videoItem.clear()
                    }
                }
                override fun onError() { runOnUiThread { if (activePreviewPlayer === player) previewStatus.text = "SVGA-Next 加载失败 · 请检查地址后重试" } }
            }
            when (currentSource) {
                is BenchmarkSource.Asset -> parser.decodeFromAssets(currentSource.path, callback)
                is BenchmarkSource.Network -> parser.decodeFromURL(URL(currentSource.url), callback)
            }
        } else {
            previewStatus.text = "官方 SVGAPlayer · 正在加载预览…"
            val player = dev.svganext.upstream.SVGAImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                loops = 0
            }
            activePreviewPlayer = player
            preview.addView(player, FrameLayout.LayoutParams(w, h, Gravity.CENTER))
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
                            previewStatus.text = "【官方 SVGAPlayer 正在播放】FPS: ${videoItem.FPS} · ${videoItem.videoSize.width.toInt()}×${videoItem.videoSize.height.toInt()}"
                        } else videoItem.clear()
                    }
                }
                override fun onError() { runOnUiThread { if (activePreviewPlayer === player) previewStatus.text = "官方加载失败 · 请检查地址后重试" } }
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
        status.text = "正在执行深度 GC 归一化与引用清理…"
        BenchmarkGcHelper.forceGcAndStabilize {
            gcButton.isEnabled = true
            status.text = "手动 GC 归一化完成，当前 Java 堆：${it.javaHeapBytes / 1048576} MiB"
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
        val enabled = if (Build.VERSION.SDK_INT >= 26) ValueAnimator.areAnimatorsEnabled()
                      else Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0
        if (!enabled) { status.text = "系统已禁用动画，启用后才能比较播放性能"; return }
        val selectedScenario = scenarios[scenarioSpinner.selectedItemPosition]
        val selectedSource = getSelectedSource() ?: run {
            status.text = "请输入有效的 http:// 或 https:// 网络地址"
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
        conditions.text = "[${config.scenario.label}] ${config.asset} · ${config.width} × ${config.height} px · ${config.samples} 轮"
        writeState("running")

        val selected = BenchmarkRunner(this, preview)
        runner = selected
        selected.run(config, svgaNextFirst, {
            status.text = it
            previewStatus.text = "【实时实测中】$it"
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
                status.text = "未完成：${error.message}"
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
        status.text = if (failures.isNotEmpty()) "测试结束 · ${failures.joinToString { "${it.getString("label")}：${it.optString("error")}" }}"
            else if (previous) "上次实测 · ${data.getJSONObject("device").getString("model")} / API ${data.getJSONObject("device").getInt("sdk")}" else "实测完成 · ${data.getJSONObject("device").getString("model")} / API ${data.getJSONObject("device").getInt("sdk") }"
        val scenarioLabel = data.optString("scenario_label", data.optString("scenario", "普通页面"))
        conditions.text = "[$scenarioLabel] ${data.getString("asset")} · ${data.getInt("samples")} 轮 · ${data.getInt("width_px")} × ${data.getInt("height_px")} px · ${data.getString("captured_at_utc")}"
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
            status.text = "已停止，未生成本轮结果"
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
            runCatching { checkNotNull(contentResolver.openOutputStream(uri)) { "无法打开目标文件" }.use { it.write(checkNotNull(report).toString(2).toByteArray()) } }
                .onSuccess { Toast.makeText(this, "已导出实测数据", Toast.LENGTH_SHORT).show() }
                .onFailure { Toast.makeText(this, "导出失败：${it.message}", Toast.LENGTH_SHORT).show() }
        }
    }

    override fun onPause() {
        cancel()
        stopCurrentPreview()
        super.onPause()
    }

    private fun writeState(state: String, error: String? = null) = File(folder, "status.json").writeText(JSONObject().put("state", state).put("error", error ?: JSONObject.NULL).toString())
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
