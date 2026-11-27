// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.content.Intent
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.svganext.runtime.ManagedSvgaImageView
import dev.svganext.runtime.SvgaLoader
import dev.svganext.runtime.SvgaSource

/** Demo 首页与 Profiler 测试工作台入口 */
class MainActivity : Activity() {
    private lateinit var loader: SvgaLoader
    private var first: ManagedSvgaImageView? = null
    private var second: ManagedSvgaImageView? = null
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loader = SvgaLoader(this)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(20))
            fitsSystemWindows = true
            setBackgroundColor(Color.rgb(246, 248, 252))
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(body) }

        body.addView(TextView(this).apply { text = "SVGA-Next 演示与测试"; textSize = 24f; setTextColor(Color.rgb(24, 34, 52)) })
        body.addView(TextView(this).apply {
            text = "官方 SVGAPlayer 现代增强替代方案 · 专供 Profiler 性能验证"
            textSize = 12f
            setTextColor(Color.rgb(100, 115, 130))
            setPadding(0, dp(2), 0, dp(12))
        })

        // ================= Section 1: Profiler 专项实验室 =================
        val sectionProfiler = makeSection("🔬 Android Studio Profiler 专项监测实验室")
        sectionProfiler.addView(TextView(this).apply {
            text = "各维度纯净独立隔离，带 Trace 标签与实时 HUD，专供抓取 CPU Trace 与 Dump 堆内存。"
            textSize = 11f
            setTextColor(Color.rgb(110, 120, 135))
            setPadding(0, 0, 0, dp(6))
        })
        fun addNavBtn(parent: LinearLayout, title: String, subtitle: String, target: Class<*>) {
            val btnLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                val bg = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    setStroke(dp(1), Color.rgb(215, 225, 240))
                    cornerRadius = dp(10).toFloat()
                }
                background = bg
                isClickable = true
                isFocusable = true
                setOnClickListener { startActivity(Intent(this@MainActivity, target)) }
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            textCol.addView(TextView(this).apply {
                text = title
                textSize = 15f
                setTextColor(Color.rgb(24, 34, 52))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            textCol.addView(TextView(this).apply {
                text = subtitle
                textSize = 11f
                setTextColor(Color.rgb(100, 110, 125))
                setPadding(0, dp(2), 0, 0)
            })
            btnLayout.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))
            btnLayout.addView(TextView(this).apply {
                text = "›"
                textSize = 20f
                setTextColor(Color.rgb(170, 185, 205))
                setPadding(dp(8), 0, 0, 0)
            })
            parent.addView(btnLayout, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        addNavBtn(sectionProfiler, "1. 普通页面 · 单 View 基准与控制", "单体无干扰环境，支持网络加载/GC/单步播放/释放销毁，测 CPU/Memory", NormalPerformanceActivity::class.java)
        addNavBtn(sectionProfiler, "2. 全屏大画幅 · 渲染吞吐与掉帧", "铺满 1080×2400 画布，专供 Android Studio GPU / HWUI 掉帧监测", FullscreenPerformanceActivity::class.java)
        addNavBtn(sectionProfiler, "3. 列表滚动复用 · RecyclerView 实测", "30 个 Item 多动效交替轮播与快速滑屏，验证租约保护、代次取消与 GC 平稳性", ListPerformanceActivity::class.java)
        addNavBtn(sectionProfiler, "4. 大图小控件 · 目标尺寸降采样对比", "1080p 素材渲染进 64dp 控件，对比 Bitmap 内存 (差 15 倍以上)", DownsamplePerformanceActivity::class.java)
        body.addView(sectionProfiler, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })

        // ================= Section 2: 全自动化跑分报告 =================
        val sectionBenchmark = makeSection("📊 全自动双引擎综合对比报告")
        addNavBtn(sectionBenchmark, "5. 自动化测试与多指标综合对比报告", "顺序采样 5 轮内核耗时、绘制耗时、帧间隔与内存快照，支持 JSON 导出", PerformanceActivity::class.java)
        body.addView(sectionBenchmark, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })

        // ================= Section 3: 核心特性与功能演示 =================
        val sectionCompat = makeSection("📦 核心特性与功能演示")
        addNavBtn(sectionCompat, "6. 动态元素替换 · 动态昵称与动态头像", "SVGADynamicEntity 文本/头像替换、热区点击、图层显隐与多 View 独占", DynamicDemoActivity::class.java)
        addNavBtn(sectionCompat, "7. 存量兼容模式 · svga-compat 演示", "无需改动业务代码，模拟零代码迁移官方 SVGAPlayer 存量工程", CompatDemoActivity::class.java)
        body.addView(sectionCompat, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })

        setContentView(scroll)
    }

    private fun makeSection(title: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(this@MainActivity).apply {
            text = title
            textSize = 14f
            setTextColor(Color.rgb(24, 101, 166))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, dp(6))
        })
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        loader.close()
        super.onDestroy()
    }
}
