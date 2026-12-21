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
import android.view.ViewGroup
import android.widget.*
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dev.svganext.runtime.ManagedSvgaImageView
import dev.svganext.runtime.SvgaLoader
import dev.svganext.runtime.SvgaRequest
import dev.svganext.runtime.SvgaSource
import dev.svganext.sample.performance.BenchmarkGcHelper
import dev.svganext.upstream.SVGAImageView as OfficialView
import dev.svganext.upstream.SVGAParser as OfficialParser
import dev.svganext.upstream.SVGAVideoEntity as OfficialVideo
import java.net.URL
import java.util.Locale

/** 专供 Android Studio Memory Profiler 监测列表快速滑动时的内存波动与 GC 频率 */
class ListPerformanceActivity : Activity() {
    private val LOG_TAG = "SVGA_PROFILER"
    private var isSvgaNext = true
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var recyclerView: RecyclerView
    private lateinit var hudText: TextView
    private lateinit var btnSvgaNext: Button
    private lateinit var btnOfficial: Button
    private lateinit var btnMode: Button
    private var svgaNextLoader: SvgaLoader? = null
    private val TOTAL_ITEM_COUNT = 30
    private var stressRunning = false
    private var stressTask: Runnable? = null
    private var disposed = false
    private lateinit var stressButton: Button

    enum class AlternateMode(val label: String, val shortDesc: String) {
        ALL_ALTERNATING("4款动效交替 (3本地+1网络)", "心跳 ➔ 城堡 ➔ 遮罩 ➔ 保时捷 (网络)"),
        LOCAL_ALTERNATING("3款本地交替 (心跳/城堡/遮罩)", "心跳 ➔ 城堡 ➔ 遮罩 (100% 离线)"),
        SINGLE_HEARTBEAT("单一素材 (心跳基准)", "全部 30 个 Item 均为 heartbeat.svga")
    }

    data class FeedAnimationItem(
        val name: String,
        val desc: String,
        val runtimeSource: SvgaSource,
        val isNetwork: Boolean,
        val pathOrUrl: String
    )

    companion object {
        val ALL_ITEMS = listOf(
            FeedAnimationItem(
                name = "心跳动效",
                desc = "本地 Asset · 音频与多层矢量变换",
                runtimeSource = SvgaSource.Asset("heartbeat.svga"),
                isNetwork = false,
                pathOrUrl = "heartbeat.svga"
            ),
            FeedAnimationItem(
                name = "城堡动效",
                desc = "本地 Asset · 4.9MB 多Bitmap大图",
                runtimeSource = SvgaSource.Asset("Castle.svga"),
                isNetwork = false,
                pathOrUrl = "Castle.svga"
            ),
            FeedAnimationItem(
                name = "遮罩矩形",
                desc = "本地 Asset · Matte 遮罩图层",
                runtimeSource = SvgaSource.Asset("matteRect.svga"),
                isNetwork = false,
                pathOrUrl = "matteRect.svga"
            ),
            FeedAnimationItem(
                name = "保时捷跑车",
                desc = "网络 URL · 官方 Samples 动效",
                runtimeSource = SvgaSource.Url("https://cdn.jsdelivr.net/gh/yyued/SVGA-Samples@master/posche.svga"),
                isNetwork = true,
                pathOrUrl = "https://cdn.jsdelivr.net/gh/yyued/SVGA-Samples@master/posche.svga"
            )
        )

        val LOCAL_ITEMS = ALL_ITEMS.filter { !it.isNetwork }
        val SINGLE_ITEMS = listOf(ALL_ITEMS.first())
    }

    private var currentMode = AlternateMode.ALL_ALTERNATING

    private val currentItems: List<FeedAnimationItem>
        get() = when (currentMode) {
            AlternateMode.ALL_ALTERNATING -> ALL_ITEMS
            AlternateMode.LOCAL_ALTERNATING -> LOCAL_ITEMS
            AlternateMode.SINGLE_HEARTBEAT -> SINGLE_ITEMS
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        svgaNextLoader = SvgaLoader(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 247, 250))
        }

        // 顶部控制条
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(10))
            setBackgroundColor(Color.WHITE)
        }
        header.addView(TextView(this).apply { text = "列表场景 · 快速滑动与复用测试"; textSize = 20f; setTextColor(Color.rgb(24, 34, 52)) })
        header.addView(TextView(this).apply {
            text = "30 个 Item 快速滚动。在 Android Studio Memory Profiler 中观测多动效交替加载时的内存抖动与 GC 频率。"
            textSize = 12f
            setTextColor(Color.rgb(100, 110, 125))
        })

        val engineRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(4))
        }
        btnSvgaNext = Button(this).apply {
            text = "SVGA-Next (缓存租借复用)"
            textSize = 11f
            setOnClickListener { switchEngine(true) }
        }
        btnOfficial = Button(this).apply {
            text = "官方 (无缓存各自分配)"
            textSize = 11f
            setOnClickListener { switchEngine(false) }
        }
        engineRow.addView(btnSvgaNext, LinearLayout.LayoutParams(0, dp(44), 1f))
        engineRow.addView(btnOfficial, LinearLayout.LayoutParams(0, dp(44), 1f))
        header.addView(engineRow)

        // 模式切换行
        btnMode = Button(this).apply {
            textSize = 11f
            setOnClickListener { toggleMode() }
        }
        header.addView(btnMode, LinearLayout.LayoutParams(-1, dp(38)).apply { topMargin = dp(2); bottomMargin = dp(4) })

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(Button(this).apply {
            text = "强制 GC"
            textSize = 11f
            setOnClickListener {
                Log.i(LOG_TAG, ">>> LIST_FORCED_GC <<<")
                BenchmarkGcHelper.forceGcAndStabilize {
                    Toast.makeText(this@ListPerformanceActivity, "GC 完成，基准堆：${it.javaHeapBytes / 1048576} MiB", Toast.LENGTH_SHORT).show()
                }
            }
        }, LinearLayout.LayoutParams(0, dp(38), 1f))
        btnRow.addView(Button(this).apply {
            text = "快速滑到底部 (Fling)"
            textSize = 11f
            setOnClickListener {
                Log.i(LOG_TAG, ">>> LIST_FAST_FLING_DOWN <<<")
                recyclerView.smoothScrollToPosition(TOTAL_ITEM_COUNT - 1)
            }
        }, LinearLayout.LayoutParams(0, dp(38), 1f))
        btnRow.addView(Button(this).apply {
            text = "快速滑到顶部"
            textSize = 11f
            setOnClickListener {
                Log.i(LOG_TAG, ">>> LIST_FAST_FLING_UP <<<")
                recyclerView.smoothScrollToPosition(0)
            }
        }, LinearLayout.LayoutParams(0, dp(38), 1f))
        header.addView(btnRow)
        stressButton = Button(this).apply {
            text = "30 秒混合素材滚动压力测试"
            textSize = 11f
            setOnClickListener { if (stressRunning) stopStress() else startStress() }
        }
        header.addView(stressButton, LinearLayout.LayoutParams(-1, dp(38)))

        hudText = TextView(this).apply {
            textSize = 12f
            setPadding(dp(8), dp(6), dp(8), dp(6))
            val bg = GradientDrawable().apply {
                setColor(Color.rgb(238, 243, 250))
                cornerRadius = dp(6).toFloat()
            }
            background = bg
        }
        header.addView(hudText, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        root.addView(header)

        // 列表控件
        recyclerView = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@ListPerformanceActivity)
            setHasFixedSize(true)
        }
        root.addView(recyclerView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
        updateButtonStyles()
        updateModeButtonText()
        startHudLoop()
        bindAdapter()
    }

    private fun toggleMode() {
        stopStress()
        currentMode = when (currentMode) {
            AlternateMode.ALL_ALTERNATING -> AlternateMode.LOCAL_ALTERNATING
            AlternateMode.LOCAL_ALTERNATING -> AlternateMode.SINGLE_HEARTBEAT
            AlternateMode.SINGLE_HEARTBEAT -> AlternateMode.ALL_ALTERNATING
        }
        updateModeButtonText()
        Log.i(LOG_TAG, ">>> LIST_MODE_CHANGED: ${currentMode.name} <<<")
        Toast.makeText(this, "素材模式已切换: ${currentMode.label}", Toast.LENGTH_SHORT).show()
        bindAdapter()
    }

    private fun updateModeButtonText() {
        btnMode.text = "🔄 ${currentMode.label} (点击切换)"
    }

    private fun switchEngine(svgaNext: Boolean) {
        stopStress()
        if (isSvgaNext == svgaNext) return
        isSvgaNext = svgaNext
        Log.i(LOG_TAG, ">>> LIST_SWITCH_ENGINE: ${if (isSvgaNext) "SVGA-Next" else "Official"} <<<")
        Toast.makeText(this, "列表已切换为: ${if (isSvgaNext) "SVGA-Next" else "官方 SVGAPlayer"}", Toast.LENGTH_SHORT).show()
        updateButtonStyles()
        bindAdapter()
    }

    private fun updateButtonStyles() {
        if (isSvgaNext) {
            btnSvgaNext.text = "🟢 SVGA-Next (缓存复用)"
            btnSvgaNext.setBackgroundColor(Color.rgb(46, 139, 87))
            btnSvgaNext.setTextColor(Color.WHITE)
            btnOfficial.text = "⚪ 官方 (独立分配)"
            btnOfficial.setBackgroundColor(Color.rgb(230, 235, 242))
            btnOfficial.setTextColor(Color.rgb(60, 70, 85))
        } else {
            btnSvgaNext.text = "⚪ SVGA-Next (缓存复用)"
            btnSvgaNext.setBackgroundColor(Color.rgb(230, 235, 242))
            btnSvgaNext.setTextColor(Color.rgb(60, 70, 85))
            btnOfficial.text = "🔵 官方 (独立分配)"
            btnOfficial.setBackgroundColor(Color.rgb(30, 144, 255))
            btnOfficial.setTextColor(Color.WHITE)
        }
    }

    private fun bindAdapter() {
        recyclerView.adapter = null
        recyclerView.recycledViewPool.clear()
        recyclerView.adapter = ListAdapter()
    }

    private fun startStress() {
        // Local assets avoid Internet variability. Rebind from both ends on a
        // fixed cadence for 30 seconds; use Perfetto for frame/presentation data.
        currentMode = AlternateMode.LOCAL_ALTERNATING
        updateModeButtonText()
        bindAdapter()
        stressRunning = true
        stressButton.text = "停止压力测试"
        val start = android.os.SystemClock.elapsedRealtime()
        var down = true
        Log.i(LOG_TAG, "STRESS_START engine=${if (isSvgaNext) "next" else "official"} durationMs=30000")
        val task = object : Runnable {
            override fun run() {
                if (!stressRunning || disposed) return
                if (android.os.SystemClock.elapsedRealtime() - start >= 30_000) {
                    stopStress()
                    return
                }
                recyclerView.smoothScrollToPosition(if (down) TOTAL_ITEM_COUNT - 1 else 0)
                down = !down
                handler.postDelayed(this, 700)
            }
        }
        stressTask = task
        handler.post(task)
    }

    private fun stopStress() {
        stressTask?.let(handler::removeCallbacks)
        stressTask = null
        if (!stressRunning) return
        stressRunning = false
        recyclerView.stopScroll()
        stressButton.text = "30 秒混合素材滚动压力测试"
        Log.i(LOG_TAG, "STRESS_END")
    }

    private class ItemHolder(
        view: View,
        val container: FrameLayout,
        val titleView: TextView,
        val descView: TextView,
        val managedPlayer: ManagedSvgaImageView?,
        val officialPlayer: OfficialView?,
        var officialCancel: (() -> Unit)? = null,
        var officialVideo: OfficialVideo? = null,
        var officialGeneration: Long = 0L
    ) : RecyclerView.ViewHolder(view)

    private inner class ListAdapter : RecyclerView.Adapter<ItemHolder>() {
        override fun getItemCount(): Int = TOTAL_ITEM_COUNT

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ItemHolder {
            val itemView = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(8))
                val bg = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    setStroke(dp(1), Color.rgb(230, 235, 245))
                    cornerRadius = dp(6).toFloat()
                }
                background = bg
                layoutParams = RecyclerView.LayoutParams(-1, dp(88)).apply {
                    setMargins(dp(12), dp(4), dp(12), dp(4))
                }
            }

            val svgaContainer = FrameLayout(parent.context)
            itemView.addView(svgaContainer, LinearLayout.LayoutParams(dp(72), dp(72)))

            val managedPlayer = if (isSvgaNext) {
                ManagedSvgaImageView(parent.context).also { svgaContainer.addView(it, FrameLayout.LayoutParams(-1, -1)) }
            } else null

            val officialPlayer = if (!isSvgaNext) {
                OfficialView(parent.context).apply { loops = 0 }.also { svgaContainer.addView(it, FrameLayout.LayoutParams(-1, -1)) }
            } else null

            val textColumn = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            val title = TextView(parent.context).apply { textSize = 14f; setTextColor(Color.rgb(24, 34, 52)) }
            val desc = TextView(parent.context).apply { textSize = 11f; setTextColor(Color.rgb(120, 130, 145)) }
            textColumn.addView(title)
            textColumn.addView(desc)
            itemView.addView(textColumn, LinearLayout.LayoutParams(-1, -2))

            return ItemHolder(itemView, svgaContainer, title, desc, managedPlayer, officialPlayer)
        }

        override fun onBindViewHolder(holder: ItemHolder, position: Int) {
            val items = currentItems
            val item = items[position % items.size]
            holder.titleView.text = "Item #${position + 1} · ${item.name}"

            if (isSvgaNext) {
                holder.descView.text = "SVGA-Next · ${item.desc}"
                val loader = svgaNextLoader ?: return
                val req = SvgaRequest(item.runtimeSource)
                holder.managedPlayer?.bind(loader, req)
            } else {
                holder.descView.text = "官方 · ${item.desc}"
                val player = holder.officialPlayer ?: return
                clearOfficial(holder)
                val parser = OfficialParser(this@ListPerformanceActivity)
                parser.setFrameSize(dp(72), dp(72))
                val generation = holder.officialGeneration
                val completion = object : OfficialParser.ParseCompletion {
                    override fun onComplete(videoItem: OfficialVideo) {
                        runOnUiThread {
                            if (holder.officialVideo === videoItem) return@runOnUiThread
                            if (!disposed && holder.officialGeneration == generation &&
                                holder.bindingAdapterPosition == position) {
                                holder.officialVideo = videoItem
                                player.setVideoItem(videoItem)
                                player.startAnimation()
                            } else videoItem.clear()
                        }
                    }
                    override fun onError() {}
                }
                if (item.isNetwork) {
                    try {
                        holder.officialCancel = parser.decodeFromURL(URL(item.pathOrUrl), completion)
                    } catch (_: Exception) {}
                } else {
                    parser.decodeFromAssets(item.pathOrUrl, completion)
                }
            }
        }

        override fun onViewRecycled(holder: ItemHolder) {
            holder.managedPlayer?.clearRequest()
            clearOfficial(holder)
        }
    }

    private fun clearOfficial(holder: ItemHolder) {
        holder.officialGeneration++
        holder.officialCancel?.invoke()
        holder.officialCancel = null
        holder.officialPlayer?.stopAnimation(false)
        holder.officialPlayer?.setImageDrawable(null)
        holder.officialVideo?.clear()
        holder.officialVideo = null
    }

    private fun startHudLoop() {
        val r = object : Runnable {
            override fun run() {
                val rt = Runtime.getRuntime()
                val heapMiB = (rt.totalMemory() - rt.freeMemory()) / 1048576.0
                val nativeMiB = Debug.getNativeHeapAllocatedSize() / 1048576.0
                val cacheInfo = if (isSvgaNext) {
                    val s = svgaNextLoader?.stats()
                    val live = svgaNextLoader?.liveResourceStats()
                    "缓存: ${s?.entryCount ?: 0} 个 / ${(s?.cachedBytes ?: 0) / 1024} KiB | 存活实体: ${live?.entityCount ?: 0} / ${(live?.estimatedBytes ?: 0) / 1024} KiB"
                } else {
                    "无内存缓存，每个 View 独立持有 Bitmap"
                }
                val engineLabel = if (isSvgaNext) "SVGA-Next (共享租借)" else "官方 (无缓存)"
                hudText.text = "📊 当前: $engineLabel  |  模式: ${currentMode.shortDesc}\n$cacheInfo\n💾 Java堆: ${String.format(Locale.US, "%.1f", heapMiB)} MB  |  Native堆: ${String.format(Locale.US, "%.1f", nativeMiB)} MB"
                if (stressRunning) Log.i(LOG_TAG, "STRESS_SAMPLE javaMiB=$heapMiB nativeMiB=$nativeMiB $cacheInfo")
                handler.postDelayed(this, 500)
            }
        }
        handler.postDelayed(r, 500)
    }

    override fun onDestroy() {
        disposed = true
        stopStress()
        recyclerView.adapter = null
        recyclerView.recycledViewPool.clear()
        handler.removeCallbacksAndMessages(null)
        svgaNextLoader?.close()
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
