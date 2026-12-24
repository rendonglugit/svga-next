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
import android.view.Window
import android.view.WindowManager
import android.widget.*
import dev.svganext.player.SVGAImageView
import dev.svganext.player.SVGAParser
import dev.svganext.player.SVGAVideoEntity
import dev.svganext.sample.performance.BenchmarkGcHelper
import dev.svganext.upstream.SVGAImageView as OfficialView
import dev.svganext.upstream.SVGAParser as OfficialParser
import dev.svganext.upstream.SVGAVideoEntity as OfficialVideo
import java.net.URL

/** 专供 Android Studio Profiler 监测全屏 Canvas 绘制吞吐与掉帧 (HWUI Rendering) */
class FullscreenPerformanceActivity : Activity() {
    private val LOG_TAG = "SVGA_PROFILER"
    private var isSvgaNext = true
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var hudText: TextView
    private lateinit var statusText: TextView
    private lateinit var btnSvgaNext: Button
    private lateinit var btnOfficial: Button
    private var svgaNextPlayer: SVGAImageView? = null
    private var officialPlayer: OfficialView? = null
    private var drawCount = 0
    private var lastFpsTime = 0L
    private var currentFps = 0.0
    private var currentSourceFps = 0

    private val assetUrl = "https://cdn.jsdelivr.net/gh/yyued/SVGA-Samples@master/posche.svga"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SampleI18n.init(this)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window.setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(20, 24, 30)) }

        // 顶部悬浮控制栏
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            val bg = GradientDrawable().apply {
                setColor(Color.argb(200, 30, 35, 45))
                cornerRadius = dp(12).toFloat()
            }
            background = bg
        }
        val topLp = FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
            leftMargin = dp(12); rightMargin = dp(12); topMargin = dp(12)
        }

        btnSvgaNext = Button(this).apply {
            text = "SVGA-Next"
            textSize = 11f
            setOnClickListener { switchEngine(true) }
        }
        btnOfficial = Button(this).apply {
            text = "官方"
            textSize = 11f
            setOnClickListener { switchEngine(false) }
        }
        val btnGc = Button(this).apply {
            text = "GC"
            textSize = 11f
            setOnClickListener {
                Log.i(LOG_TAG, ">>> FULLSCREEN FORCED GC <<<")
                BenchmarkGcHelper.forceGcAndStabilize {
                    Toast.makeText(this@FullscreenPerformanceActivity, "GC 完成，基准堆：${it.javaHeapBytes / 1048576} MiB", Toast.LENGTH_SHORT).show()
                }
            }
        }
        val btnClose = Button(this).apply {
            text = "返回"
            textSize = 11f
            setOnClickListener { finish() }
        }

        topBar.addView(btnSvgaNext, LinearLayout.LayoutParams(0, dp(38), 1.2f))
        topBar.addView(btnOfficial, LinearLayout.LayoutParams(0, dp(38), 1.2f))
        topBar.addView(btnGc, LinearLayout.LayoutParams(0, dp(38), 0.8f))
        topBar.addView(btnClose, LinearLayout.LayoutParams(0, dp(38), 0.8f))

        // 底部悬浮 HUD
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            val bg = GradientDrawable().apply {
                setColor(Color.argb(210, 20, 25, 35))
                cornerRadius = dp(8).toFloat()
            }
            background = bg
        }
        val bottomLp = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            leftMargin = dp(12); rightMargin = dp(12); bottomMargin = dp(24)
        }

        statusText = TextView(this).apply {
            text = "全屏大画幅渲染 · 打开 Android Studio HWUI 查看 GPU 绘制条"
            setTextColor(Color.rgb(180, 210, 255))
            textSize = 11f
        }
        hudText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
        }
        bottomBar.addView(statusText)
        bottomBar.addView(hudText)

        root.addView(topBar, topLp)
        root.addView(bottomBar, bottomLp)
        DemoUi.polish(topBar, dark = true)
        setContentView(root)

        updateButtonStyles()
        startHudLoop()
        loadFullscreenAnimation()
    }

    private fun switchEngine(svgaNext: Boolean) {
        if (isSvgaNext == svgaNext && !statusText.text.startsWith("加载失败")) return
        isSvgaNext = svgaNext
        Log.i(LOG_TAG, ">>> FULLSCREEN_SWITCH_ENGINE: ${if (isSvgaNext) "SVGA-Next" else "Official"} <<<")
        Toast.makeText(this, "全屏已切换为: ${if (isSvgaNext) "SVGA-Next" else "官方 SVGAPlayer"}", Toast.LENGTH_SHORT).show()
        updateButtonStyles()
        loadFullscreenAnimation()
    }

    private fun updateButtonStyles() {
        if (isSvgaNext) {
            btnSvgaNext.text = "🟢 SVGA-Next"
            DemoUi.styleButton(btnSvgaNext, true)
            btnOfficial.text = "⚪ 官方"
            DemoUi.styleButton(btnOfficial, true, Color.rgb(54, 66, 79))
        } else {
            btnSvgaNext.text = "⚪ SVGA-Next"
            DemoUi.styleButton(btnSvgaNext, true, Color.rgb(54, 66, 79))
            btnOfficial.text = "🔵 官方"
            DemoUi.styleButton(btnOfficial, true, DemoUi.officialSelected)
        }
    }

    private fun loadFullscreenAnimation() {
        svgaNextPlayer?.let { root.removeView(it); it.stopAnimation(false); it.setImageDrawable(null) }
        svgaNextPlayer = null
        officialPlayer?.let { root.removeView(it); it.stopAnimation(false); it.setImageDrawable(null) }
        officialPlayer = null
        drawCount = 0
        lastFpsTime = SystemClock.elapsedRealtime()
        currentFps = 0.0
        currentSourceFps = 0

        val dm = resources.displayMetrics
        val (w, h) = Pair(dm.widthPixels, dm.heightPixels)
        statusText.text = "全屏画布：${w}×${h} px · 正在加载网络保时捷动画…"

        if (isSvgaNext) {
            val player = object : SVGAImageView(this) {
                override fun onDraw(canvas: android.graphics.Canvas) {
                    Trace.beginSection("SVGA_Fullscreen_Next")
                    super.onDraw(canvas)
                    Trace.endSection()
                    drawCount++
                }
            }.apply { scaleType = ImageView.ScaleType.FIT_CENTER; loops = 0 }
            svgaNextPlayer = player
            root.addView(player, 0, FrameLayout.LayoutParams(-1, -1))

            val parser = SVGAParser(this)
            parser.setFrameSize(w, h)
            parser.decodeFromURL(URL(assetUrl), object : SVGAParser.ParseCompletion {
                override fun onComplete(videoItem: SVGAVideoEntity) {
                    runOnUiThread {
                        if (svgaNextPlayer === player) {
                            currentSourceFps = videoItem.FPS
                            drawCount = 0
                            lastFpsTime = SystemClock.elapsedRealtime()
                            currentFps = 0.0
                            player.setVideoItem(videoItem)
                            player.startAnimation()
                            statusText.text = "全屏 SVGA-Next 正在全速绘制 · FPS: ${videoItem.FPS} · 硬件加速: ${player.isHardwareAccelerated}"
                        } else videoItem.clear()
                    }
                }
                override fun onError() { runOnUiThread { if (svgaNextPlayer === player) statusText.text = "加载失败 · 检查网络后切换引擎重试" } }
            })
        } else {
            val player = object : OfficialView(this) {
                override fun onDraw(canvas: android.graphics.Canvas) {
                    Trace.beginSection("SVGA_Fullscreen_Official")
                    super.onDraw(canvas)
                    Trace.endSection()
                    drawCount++
                }
            }.apply { scaleType = ImageView.ScaleType.FIT_CENTER; loops = 0 }
            officialPlayer = player
            root.addView(player, 0, FrameLayout.LayoutParams(-1, -1))

            val parser = OfficialParser(this)
            parser.setFrameSize(w, h)
            parser.decodeFromURL(URL(assetUrl), object : OfficialParser.ParseCompletion {
                override fun onComplete(videoItem: OfficialVideo) {
                    runOnUiThread {
                        if (officialPlayer === player) {
                            currentSourceFps = videoItem.FPS
                            drawCount = 0
                            lastFpsTime = SystemClock.elapsedRealtime()
                            currentFps = 0.0
                            player.setVideoItem(videoItem)
                            player.startAnimation()
                            statusText.text = "全屏 官方 正在全速绘制 · FPS: ${videoItem.FPS} · 硬件加速: ${player.isHardwareAccelerated}"
                        } else videoItem.clear()
                    }
                }
                override fun onError() { runOnUiThread { if (officialPlayer === player) statusText.text = "加载失败 · 检查网络后切换引擎重试" } }
            })
        }
    }

    private fun startHudLoop() {
        lastFpsTime = SystemClock.elapsedRealtime()
        val r = object : Runnable {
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
                val fpsText = if (currentSourceFps > 0) {
                    "${String.format(java.util.Locale.US, "%.1f", currentFps)} / $currentSourceFps FPS"
                } else {
                    "${String.format(java.util.Locale.US, "%.1f", currentFps)} FPS"
                }
                hudText.text = "⚡ 实时绘制: $fpsText  |  💾 Java堆: ${String.format(java.util.Locale.US, "%.1f", heapMiB)} MB  |  Native: ${String.format(java.util.Locale.US, "%.1f", nativeMiB)} MB"
                handler.postDelayed(this, 500)
            }
        }
        handler.postDelayed(r, 500)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        svgaNextPlayer?.let { player ->
            player.stopAnimation(false)
            (player.drawable as? dev.svganext.player.SVGADrawable)?.videoItem?.clear()
            player.setImageDrawable(null)
        }
        officialPlayer?.let { player ->
            player.stopAnimation(false)
            (player.drawable as? dev.svganext.upstream.SVGADrawable)?.videoItem?.clear()
            player.setImageDrawable(null)
        }
        svgaNextPlayer = null
        officialPlayer = null
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
