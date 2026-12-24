// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.*
import dev.svganext.player.SVGAImageView
import dev.svganext.player.SVGAParser
import dev.svganext.player.SVGAVideoEntity
import dev.svganext.sample.performance.BenchmarkGcHelper
import dev.svganext.sample.performance.BenchmarkSource
import dev.svganext.upstream.SVGAImageView as OfficialView
import dev.svganext.upstream.SVGAParser as OfficialParser
import dev.svganext.upstream.SVGAVideoEntity as OfficialVideo
import java.net.URL

/** 专供 Android Studio Profiler 监测的普通页面独立单体测试 */
class NormalPerformanceActivity : Activity() {
    private val LOG_TAG = "SVGA_PROFILER"
    private var isSvgaNext = true
    private var isPlaying = false
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var container: FrameLayout
    private lateinit var hudText: TextView
    private lateinit var statusText: TextView
    private lateinit var btnSvgaNext: Button
    private lateinit var btnOfficial: Button
    private lateinit var sourceSpinner: Spinner
    private var svgaNextPlayer: SVGAImageView? = null
    private var officialPlayer: OfficialView? = null
    private var drawCount = 0
    private var lastFpsTime = 0L
    private var currentFps = 0.0
    private var currentSourceFps = 0

    private val sources = listOf(
        BenchmarkSource.Network("https://cdn.jsdelivr.net/gh/yyued/SVGA-Samples@master/posche.svga", "官方网络 · 保时捷 (posche.svga)"),
        BenchmarkSource.Network("https://cdn.jsdelivr.net/gh/yyued/SVGA-Samples@master/kingset.svga", "官方网络 · 国王 (kingset.svga)"),
        BenchmarkSource.Asset("heartbeat.svga", "本地 Asset · 心跳 (heartbeat)"),
        BenchmarkSource.Asset("Castle.svga", "本地 Asset · 城堡 (Castle)")
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SampleI18n.init(this)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setBackgroundColor(DemoUi.surface)
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; fitsSystemWindows = true; addView(body) }

        body.addView(DemoUi.back(this), LinearLayout.LayoutParams(-2, -2))
        body.addView(TextView(this).apply { text = "普通页面 · Profiler 专区"; textSize = 22f; setTextColor(Color.rgb(24, 34, 52)) })
        body.addView(TextView(this).apply { text = "单 View 纯净隔离，支持 Profiler 抓取 CPU Trace 与 Dump Heap"; textSize = 12f; setTextColor(DemoUi.secondary) })

        // 引擎单选卡片
        val engineCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(10))
        }
        btnSvgaNext = Button(this).apply {
            text = "SVGA-Next (当前)"
            setOnClickListener { selectEngine(true) }
        }
        btnOfficial = Button(this).apply {
            text = "官方 SVGAPlayer"
            setOnClickListener { selectEngine(false) }
        }
        engineCard.addView(btnSvgaNext, LinearLayout.LayoutParams(0, dp(48), 1f))
        engineCard.addView(btnOfficial, LinearLayout.LayoutParams(0, dp(48), 1f))
        body.addView(engineCard)

        // 资源选择
        sourceSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@NormalPerformanceActivity, android.R.layout.simple_spinner_dropdown_item, sources.map { it.displayName })
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    reloadAnimation()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        body.addView(DemoUi.heading(this, "播放素材与操作"))
        body.addView(sourceSpinner, LinearLayout.LayoutParams(-1, dp(44)))

        // 操作控制流按钮
        val ctrlRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun makeBtn(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            textSize = 11f
            setOnClickListener { action() }
        }
        ctrlRow.addView(makeBtn("重新加载") { reloadAnimation() }, LinearLayout.LayoutParams(0, -2, 1f))
        ctrlRow.addView(makeBtn("暂停 / 播放") { togglePlay() }, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(ctrlRow)
        val debugRow = LinearLayout(this)
        debugRow.addView(makeBtn("强制 GC") { triggerGc() }, LinearLayout.LayoutParams(0, -2, 1f))
        debugRow.addView(makeBtn("释放资源") { releaseView() }, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(debugRow)

        statusText = TextView(this).apply { text = "状态：准备就绪"; textSize = 12f; setTextColor(DemoUi.accent); setPadding(0, dp(6), 0, dp(4)) }
        DemoUi.status(statusText)
        body.addView(statusText)

        // HUD 信息条
        hudText = TextView(this).apply {
            textSize = 12f
            setPadding(dp(10), dp(8), dp(10), dp(8))
            val bg = GradientDrawable().apply {
                setColor(Color.rgb(235, 242, 252))
                cornerRadius = dp(6).toFloat()
            }
            background = bg
        }
        body.addView(hudText, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

        // 动画渲染视窗
        container = FrameLayout(this).apply {
            val bg = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(dp(1), Color.rgb(210, 220, 235))
                cornerRadius = dp(8).toFloat()
            }
            background = bg
        }
        body.addView(container, LinearLayout.LayoutParams(-1, dp(260)))

        DemoUi.polish(body)
        setContentView(scroll)
        updateEngineButtons()
        startHudLoop()
        triggerGc { reloadAnimation() }
    }

    private fun selectEngine(svgaNext: Boolean) {
        if (isSvgaNext == svgaNext) return
        isSvgaNext = svgaNext
        Log.i(LOG_TAG, ">>> SWITCH_ENGINE: ${if (isSvgaNext) "SVGA-Next" else "Official SVGAPlayer"} <<<")
        Toast.makeText(this, "已切换为: ${if (isSvgaNext) "SVGA-Next" else "官方 SVGAPlayer"}", Toast.LENGTH_SHORT).show()
        updateEngineButtons()
        releaseView()
        reloadAnimation()
    }

    private fun updateEngineButtons() {
        if (isSvgaNext) {
            btnSvgaNext.text = "🟢 SVGA-Next"
            DemoUi.styleButton(btnSvgaNext, true)
            btnOfficial.text = "⚪ 官方 SVGAPlayer"
            DemoUi.styleButton(btnOfficial)
        } else {
            btnSvgaNext.text = "⚪ SVGA-Next"
            DemoUi.styleButton(btnSvgaNext)
            btnOfficial.text = "🔵 官方 SVGAPlayer"
            DemoUi.styleButton(btnOfficial, true, DemoUi.officialSelected)
        }
    }

    private fun triggerGc(onComplete: (() -> Unit)? = null) {
        Log.i(LOG_TAG, ">>> TRIGGER FORCED GC <<<")
        statusText.text = "状态：正在执行深度 GC 归一化…"
        BenchmarkGcHelper.forceGcAndStabilize {
            statusText.text = "状态：GC 归一化完成，当前堆：${it.javaHeapBytes / 1048576} MiB"
            onComplete?.invoke()
        }
    }

    private fun reloadAnimation() {
        releaseView()
        val source = sources[sourceSpinner.selectedItemPosition]
        val (w, h) = Pair(dp(260), dp(180))
        statusText.text = "状态：正在加载 [${source.displayName}]…"
        Log.i(LOG_TAG, ">>> LOAD_START: ${source.displayName} with ${if (isSvgaNext) "SVGA-Next" else "Official"} <<<")

        if (isSvgaNext) {
            val player = object : SVGAImageView(this) {
                override fun onDraw(canvas: android.graphics.Canvas) {
                    Trace.beginSection("SVGA_Next_onDraw")
                    super.onDraw(canvas)
                    Trace.endSection()
                    drawCount++
                }
            }.apply { scaleType = ImageView.ScaleType.FIT_CENTER; loops = 0 }
            svgaNextPlayer = player
            container.addView(player, FrameLayout.LayoutParams(w, h, Gravity.CENTER))

            val parser = SVGAParser(this)
            parser.setFrameSize(w, h)
            val cb = object : SVGAParser.ParseCompletion {
                override fun onComplete(videoItem: SVGAVideoEntity) {
                    runOnUiThread {
                        if (svgaNextPlayer === player) {
                            currentSourceFps = videoItem.FPS
                            drawCount = 0
                            lastFpsTime = SystemClock.elapsedRealtime()
                            currentFps = 0.0
                            player.setVideoItem(videoItem)
                            player.startAnimation()
                            isPlaying = true
                            statusText.text = "状态：SVGA-Next 播放中 · ${videoItem.videoSize.width.toInt()}×${videoItem.videoSize.height.toInt()} · FPS: ${videoItem.FPS}"
                            Log.i(LOG_TAG, ">>> SVGA_NEXT_PLAY_START <<<")
                        } else videoItem.clear()
                    }
                }
                override fun onError() { runOnUiThread { if (svgaNextPlayer === player) statusText.text = "SVGA-Next 加载失败 · 请检查网络或重新选择素材" } }
            }
            when (source) {
                is BenchmarkSource.Asset -> parser.decodeFromAssets(source.path, cb)
                is BenchmarkSource.Network -> parser.decodeFromURL(URL(source.url), cb)
            }
        } else {
            val player = object : OfficialView(this) {
                override fun onDraw(canvas: android.graphics.Canvas) {
                    Trace.beginSection("SVGA_Official_onDraw")
                    super.onDraw(canvas)
                    Trace.endSection()
                    drawCount++
                }
            }.apply { scaleType = ImageView.ScaleType.FIT_CENTER; loops = 0 }
            officialPlayer = player
            container.addView(player, FrameLayout.LayoutParams(w, h, Gravity.CENTER))

            val parser = OfficialParser(this)
            parser.setFrameSize(w, h)
            val cb = object : OfficialParser.ParseCompletion {
                override fun onComplete(videoItem: OfficialVideo) {
                    runOnUiThread {
                        if (officialPlayer === player) {
                            currentSourceFps = videoItem.FPS
                            drawCount = 0
                            lastFpsTime = SystemClock.elapsedRealtime()
                            currentFps = 0.0
                            player.setVideoItem(videoItem)
                            player.startAnimation()
                            isPlaying = true
                            statusText.text = "状态：官方 播放中 · ${videoItem.videoSize.width.toInt()}×${videoItem.videoSize.height.toInt()} · FPS: ${videoItem.FPS}"
                            Log.i(LOG_TAG, ">>> OFFICIAL_PLAY_START <<<")
                        } else videoItem.clear()
                    }
                }
                override fun onError() { runOnUiThread { if (officialPlayer === player) statusText.text = "官方加载失败 · 请检查网络或重新选择素材" } }
            }
            when (source) {
                is BenchmarkSource.Asset -> parser.decodeFromAssets(source.path, cb)
                is BenchmarkSource.Network -> parser.decodeFromURL(URL(source.url), cb)
            }
        }
    }

    private fun togglePlay() {
        if (isSvgaNext) {
            svgaNextPlayer?.let {
                if (isPlaying) { it.pauseAnimation(); isPlaying = false; statusText.text = "状态：SVGA-Next 已暂停" }
                else { it.startAnimation(); isPlaying = true; statusText.text = "状态：SVGA-Next 播放中" }
            }
        } else {
            officialPlayer?.let {
                if (isPlaying) { it.pauseAnimation(); isPlaying = false; statusText.text = "状态：官方 已暂停" }
                else { it.startAnimation(); isPlaying = true; statusText.text = "状态：官方 播放中" }
            }
        }
    }

    private fun releaseView() {
        Log.i(LOG_TAG, ">>> RELEASE_VIEW <<<")
        svgaNextPlayer?.stopAnimation(false)
        svgaNextPlayer?.setImageDrawable(null)
        svgaNextPlayer = null
        officialPlayer?.stopAnimation(false)
        officialPlayer?.setImageDrawable(null)
        officialPlayer = null
        container.removeAllViews()
        drawCount = 0
        lastFpsTime = SystemClock.elapsedRealtime()
        currentFps = 0.0
        currentSourceFps = 0
        isPlaying = false
        statusText.text = "状态：动画已完全销毁释放"
    }

    private fun startHudLoop() {
        lastFpsTime = SystemClock.elapsedRealtime()
        val runnable = object : Runnable {
            override fun run() {
                val now = SystemClock.elapsedRealtime()
                val delta = now - lastFpsTime
                if (delta >= 500) {
                    currentFps = drawCount * 1000.0 / delta
                    drawCount = 0
                    lastFpsTime = now
                }
                val rt = Runtime.getRuntime()
                val heapMiB = (rt.totalMemory() - rt.freeMemory()) / 1048576.0
                val nativeMiB = Debug.getNativeHeapAllocatedSize() / 1048576.0
                val engineName = if (isSvgaNext) "SVGA-Next" else "官方 SVGAPlayer"
                val fpsText = if (currentSourceFps > 0) {
                    "${String.format(java.util.Locale.US, "%.1f", currentFps)} / $currentSourceFps FPS"
                } else {
                    "${String.format(java.util.Locale.US, "%.1f", currentFps)} FPS"
                }
                hudText.text = "📊 [HUD 监测] 当前引擎: $engineName\n" +
                        "⚡ 实际绘制: $fpsText\n" +
                        "💾 Java 堆: ${String.format(java.util.Locale.US, "%.2f", heapMiB)} MiB  |  Native 显存: ${String.format(java.util.Locale.US, "%.2f", nativeMiB)} MiB"
                handler.postDelayed(this, 500)
            }
        }
        handler.postDelayed(runnable, 500)
    }

    override fun onDestroy() {
        releaseView()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
