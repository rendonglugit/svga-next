// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.*
import dev.svganext.player.SVGAImageView
import dev.svganext.player.SVGAParser
import dev.svganext.player.SVGAVideoEntity
import dev.svganext.sample.performance.BenchmarkGcHelper
import dev.svganext.upstream.SVGAImageView as OfficialView
import dev.svganext.upstream.SVGAParser as OfficialParser
import dev.svganext.upstream.SVGAVideoEntity as OfficialVideo

/** 专供 Android Studio Memory Profiler 验证大图小控件降采样 (Downsampling) 内存节约 */
class DownsamplePerformanceActivity : Activity() {
    private val LOG_TAG = "SVGA_PROFILER"
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var svgaNextContainer: FrameLayout
    private lateinit var officialContainer: FrameLayout
    private lateinit var svgaNextInfoText: TextView
    private lateinit var officialInfoText: TextView
    private lateinit var hudText: TextView
    private var svgaNextPlayer: SVGAImageView? = null
    private var officialPlayer: OfficialView? = null

    private val assetName = "Castle.svga" // 城堡大图动画素材

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setBackgroundColor(Color.rgb(245, 247, 250))
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; fitsSystemWindows = true; addView(body) }

        body.addView(TextView(this).apply { text = "大图小控件 · 降采样对比"; textSize = 22f; setTextColor(Color.rgb(24, 34, 52)) })
        body.addView(TextView(this).apply {
            text = "高分辨率素材渲染进 64×64 dp 小控件。在 Android Studio Heap Dump 中搜索 Bitmap 对比内存分配。"
            textSize = 12f
            setTextColor(Color.rgb(100, 110, 125))
        })

        // 操作按钮
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(8))
        }
        btnRow.addView(Button(this).apply {
            text = "1. 强制 GC 归一化"
            textSize = 11f
            setOnClickListener {
                Log.i(LOG_TAG, ">>> DOWNSAMPLE_FORCED_GC <<<")
                BenchmarkGcHelper.forceGcAndStabilize {
                    Toast.makeText(this@DownsamplePerformanceActivity, "GC 完成，基准内存：${it.javaHeapBytes / 1048576} MiB", Toast.LENGTH_SHORT).show()
                }
            }
        }, LinearLayout.LayoutParams(0, dp(42), 1f))
        btnRow.addView(Button(this).apply {
            text = "2. 重新加载对比"
            textSize = 11f
            setOnClickListener { loadBoth() }
        }, LinearLayout.LayoutParams(0, dp(42), 1f))
        body.addView(btnRow)

        // HUD 监测条
        hudText = TextView(this).apply {
            textSize = 12f
            setPadding(dp(10), dp(8), dp(10), dp(8))
            val bg = GradientDrawable().apply {
                setColor(Color.rgb(235, 242, 252))
                cornerRadius = dp(6).toFloat()
            }
            background = bg
        }
        body.addView(hudText, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        // 卡片 1: SVGA-Next (降采样)
        val cardSvgaNext = makeCard("🟢 SVGA-Next · 开启目标尺寸降采样")
        svgaNextContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(8); bottomMargin = dp(8) }
            background = GradientDrawable().apply { setColor(Color.rgb(240, 245, 240)); setStroke(dp(1), Color.rgb(46, 139, 87)); cornerRadius = dp(4).toFloat() }
        }
        cardSvgaNext.addView(svgaNextContainer)
        svgaNextInfoText = TextView(this).apply { textSize = 11f; setTextColor(Color.rgb(50, 60, 70)); gravity = Gravity.CENTER }
        cardSvgaNext.addView(svgaNextInfoText)
        body.addView(cardSvgaNext, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        // 卡片 2: 官方 SVGAPlayer (无降采样)
        val cardOfficial = makeCard("🔵 官方 SVGAPlayer · 原始分辨率全量解码")
        officialContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(8); bottomMargin = dp(8) }
            background = GradientDrawable().apply { setColor(Color.rgb(240, 245, 252)); setStroke(dp(1), Color.rgb(30, 144, 255)); cornerRadius = dp(4).toFloat() }
        }
        cardOfficial.addView(officialContainer)
        officialInfoText = TextView(this).apply { textSize = 11f; setTextColor(Color.rgb(50, 60, 70)); gravity = Gravity.CENTER }
        cardOfficial.addView(officialInfoText)
        body.addView(cardOfficial, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        // Profiler 指引
        body.addView(TextView(this).apply {
            text = "💡 Android Studio Profiler 监测指引：\n" +
                    "1. 在 Android Studio 打开 Profiler -> 选择当前 App 进程。\n" +
                    "2. 点击 Memory 区域进入内存分析界面。\n" +
                    "3. 点击「Capture Heap Dump」转储堆内存。\n" +
                    "4. 在类列表搜索「android.graphics.Bitmap」并按 Native Size 或 Alloc Size 排序。\n" +
                    "5. 您将清晰看到：SVGA-Next 生成的 Bitmap 像素尺寸极小（已根据 64dp 计算 inSampleSize 降采样），而官方加载了完整的超大 Bitmap，内存相差 10 倍以上！"
            textSize = 11f
            setTextColor(Color.rgb(100, 115, 130))
            setPadding(dp(8), dp(8), dp(8), dp(8))
            val bg = GradientDrawable().apply {
                setColor(Color.rgb(240, 243, 248))
                cornerRadius = dp(6).toFloat()
            }
            background = bg
        })

        setContentView(scroll)
        startHudLoop()
        loadBoth()
    }

    private fun makeCard(title: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(12), dp(12), dp(12))
        val bg = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(dp(1), Color.rgb(220, 230, 242))
            cornerRadius = dp(8).toFloat()
        }
        background = bg
        addView(TextView(this@DownsamplePerformanceActivity).apply { text = title; textSize = 14f; setTextColor(Color.rgb(24, 34, 52)) })
    }

    private fun loadBoth() {
        svgaNextContainer.removeAllViews()
        officialContainer.removeAllViews()
        svgaNextPlayer?.stopAnimation(false); svgaNextPlayer = null
        officialPlayer?.stopAnimation(false); officialPlayer = null

        val widgetSize = dp(64)

        // 1. SVGA-Next 加载 (降采样)
        val rPlayer = SVGAImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; loops = 0 }
        svgaNextPlayer = rPlayer
        svgaNextContainer.addView(rPlayer, FrameLayout.LayoutParams(-1, -1))
        val rParser = SVGAParser(this)
        rParser.setFrameSize(widgetSize, widgetSize)
        rParser.decodeFromAssets(assetName, object : SVGAParser.ParseCompletion {
            override fun onComplete(videoItem: SVGAVideoEntity) {
                runOnUiThread {
                    rPlayer.setVideoItem(videoItem)
                    rPlayer.startAnimation()
                    val estKb = videoItem.estimatedMemoryBytes / 1024
                    svgaNextInfoText.text = "✅ 目标控件: 64×64 dp (${widgetSize}×${widgetSize} px)\n" +
                            "💡 降采样内存估算: ${estKb} KB (已按控件尺寸减小采样率)"
                }
            }
            override fun onError() {}
        })

        // 2. 官方 SVGAPlayer 加载 (原图)
        val oPlayer = OfficialView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; loops = 0 }
        officialPlayer = oPlayer
        officialContainer.addView(oPlayer, FrameLayout.LayoutParams(-1, -1))
        val oParser = OfficialParser(this)
        // 官方即使传入 frameSize，其 bitmap 解码仍持有高分辨率内存
        oParser.decodeFromAssets(assetName, object : OfficialParser.ParseCompletion {
            override fun onComplete(videoItem: OfficialVideo) {
                runOnUiThread {
                    oPlayer.setVideoItem(videoItem)
                    oPlayer.startAnimation()
                    val estKb = dev.svganext.upstream.UpstreamBenchmarkAccess.estimatedMemoryBytes(videoItem) / 1024
                    officialInfoText.text = "⚠️ 目标控件: 64×64 dp (${widgetSize}×${widgetSize} px)\n" +
                            "❌ 原始尺寸内存估算: ${estKb} KB (持有完整高分辨率 Bitmap)"
                }
            }
            override fun onError() {}
        })
    }

    private fun startHudLoop() {
        val r = object : Runnable {
            override fun run() {
                val rt = Runtime.getRuntime()
                val heapMiB = (rt.totalMemory() - rt.freeMemory()) / 1048576.0
                val nativeMiB = Debug.getNativeHeapAllocatedSize() / 1048576.0
                hudText.text = "📊 [当前全局进程内存] Java堆: ${String.format(java.util.Locale.US, "%.1f", heapMiB)} MB  |  Native显存: ${String.format(java.util.Locale.US, "%.1f", nativeMiB)} MB"
                handler.postDelayed(this, 600)
            }
        }
        handler.postDelayed(r, 600)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        svgaNextPlayer?.stopAnimation(false)
        officialPlayer?.stopAnimation(false)
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
