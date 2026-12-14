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
        SampleI18n.init(this)
        loader = SvgaLoader(this)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(20))
            fitsSystemWindows = true
            setBackgroundColor(Color.rgb(246, 248, 252))
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(body) }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(this).apply {
            text = SampleI18n.str(this@MainActivity, R.string.main_title)
            textSize = 24f
            setTextColor(Color.rgb(24, 34, 52))
        })
        titleCol.addView(TextView(this).apply {
            text = SampleI18n.str(this@MainActivity, R.string.main_subtitle)
            textSize = 12f
            setTextColor(Color.rgb(100, 115, 130))
            setPadding(0, dp(2), 0, dp(12))
        })
        headerRow.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))
        headerRow.addView(Button(this).apply {
            text = SampleI18n.str(this@MainActivity, R.string.lang_switch)
            textSize = 12f
            setOnClickListener {
                SampleI18n.toggle(this@MainActivity)
                recreate()
            }
        })
        body.addView(headerRow)

        // ================= Section 1: Profiler 专项实验室 =================
        val sectionProfiler = makeSection(SampleI18n.str(this, R.string.section_profiler))
        sectionProfiler.addView(TextView(this).apply {
            text = SampleI18n.str(this@MainActivity, R.string.section_profiler_desc)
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
        addNavBtn(
            sectionProfiler,
            SampleI18n.str(this, R.string.nav_normal_title),
            SampleI18n.str(this, R.string.nav_normal_sub),
            NormalPerformanceActivity::class.java
        )
        addNavBtn(
            sectionProfiler,
            SampleI18n.str(this, R.string.nav_fullscreen_title),
            SampleI18n.str(this, R.string.nav_fullscreen_sub),
            FullscreenPerformanceActivity::class.java
        )
        addNavBtn(
            sectionProfiler,
            SampleI18n.str(this, R.string.nav_list_title),
            SampleI18n.str(this, R.string.nav_list_sub),
            ListPerformanceActivity::class.java
        )
        addNavBtn(
            sectionProfiler,
            SampleI18n.str(this, R.string.nav_downsample_title),
            SampleI18n.str(this, R.string.nav_downsample_sub),
            DownsamplePerformanceActivity::class.java
        )
        body.addView(sectionProfiler, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })

        // ================= Section 2: 全自动化跑分报告 =================
        val sectionBenchmark = makeSection(SampleI18n.str(this, R.string.section_benchmark))
        addNavBtn(
            sectionBenchmark,
            SampleI18n.str(this, R.string.nav_benchmark_title),
            SampleI18n.str(this, R.string.nav_benchmark_sub),
            PerformanceActivity::class.java
        )
        body.addView(sectionBenchmark, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })

        // ================= Section 3: 核心特性与功能演示 =================
        val sectionCompat = makeSection(SampleI18n.str(this, R.string.section_features))
        addNavBtn(
            sectionCompat,
            SampleI18n.str(this, R.string.nav_dynamic_title),
            SampleI18n.str(this, R.string.nav_dynamic_sub),
            DynamicDemoActivity::class.java
        )
        addNavBtn(
            sectionCompat,
            SampleI18n.str(this, R.string.nav_compat_title),
            SampleI18n.str(this, R.string.nav_compat_sub),
            CompatDemoActivity::class.java
        )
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
