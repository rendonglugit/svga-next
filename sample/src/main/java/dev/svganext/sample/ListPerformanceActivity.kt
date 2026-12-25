// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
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
import dev.svganext.sample.performance.BenchmarkGcScope
import dev.svganext.sample.performance.BenchmarkConfig
import dev.svganext.sample.performance.BenchmarkSource
import dev.svganext.sample.performance.BenchmarkStatistics
import dev.svganext.sample.performance.BenchmarkPlayback
import dev.svganext.sample.performance.LoadedBenchmarkAnimation
import dev.svganext.sample.performance.OfficialBenchmarkEngine
import dev.svganext.sample.performance.DrawRecorder
import dev.svganext.runtime.CancelHandle
import java.util.Locale

/** 专供 Android Studio Memory Profiler 监测列表快速滑动时的内存波动与 GC 频率 */
class ListPerformanceActivity : Activity() {
    private val gcScope = BenchmarkGcScope()
    private val LOG_TAG = "SVGA_PROFILER"
    private enum class Engine(val id: String, val label: String) {
        NEXT("next", "SVGA-Next"), OFFICIAL("official", "官方原版"), OFFICIAL_CACHE("official-cache", "官方 + 缓存");
        fun title() = when (this) { NEXT -> label; OFFICIAL -> SampleI18n.t(label, "Official"); OFFICIAL_CACHE -> SampleI18n.t(label, "Official + cache") }
    }
    private var engine = Engine.NEXT
    private val isSvgaNext get() = engine == Engine.NEXT
    private var officialEngine: OfficialBenchmarkEngine? = null
    private val unusedDrawRecorder = DrawRecorder()
    private val visibleRect = Rect()
    private var loadSuccesses = 0
    private var loadFailures = 0
    private val firstDrawSamples = ArrayList<Double>(256)
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var recyclerView: RecyclerView
    private lateinit var hudText: TextView
    private lateinit var btnSvgaNext: Button
    private lateinit var btnOfficial: Button
    private lateinit var btnOfficialCache: Button
    private lateinit var btnMode: Button
    private var svgaNextLoader: SvgaLoader? = null
    private val TOTAL_ITEM_COUNT = 30
    private var stressRunning = false
    private var stressTask: Runnable? = null
    private var disposed = false
    private lateinit var stressButton: Button

    enum class AlternateMode(private val zhLabel: String, private val enLabel: String, private val zhDesc: String, private val enDesc: String) {
        ALL_ALTERNATING("4款动效交替 (3本地+1网络)", "4 mixed assets (3 local + 1 network)", "心跳 ➔ 城堡 ➔ 遮罩 ➔ 保时捷 (网络)", "Heartbeat → Castle → Matte → Porsche (network)"),
        LOCAL_ALTERNATING("3款本地交替 (心跳/城堡/遮罩)", "3 offline assets", "心跳 ➔ 城堡 ➔ 遮罩 (100% 离线)", "Heartbeat → Castle → Matte (offline)"),
        SINGLE_HEARTBEAT("单一素材 (心跳基准)", "Single asset (heartbeat)", "全部 30 个 Item 均为 heartbeat.svga", "All 30 items use heartbeat.svga");
        val label get() = SampleI18n.t(zhLabel, enLabel)
        val shortDesc get() = SampleI18n.t(zhDesc, enDesc)
    }

    data class FeedAnimationItem(
        private val zhName: String,
        private val enName: String,
        private val zhDesc: String,
        private val enDesc: String,
        val runtimeSource: SvgaSource,
        val isNetwork: Boolean,
        val pathOrUrl: String
    ) {
        val name get() = SampleI18n.t(zhName, enName)
        val desc get() = SampleI18n.t(zhDesc, enDesc)
    }

    companion object {
        val ALL_ITEMS = listOf(
            FeedAnimationItem(
                zhName = "心跳动效", enName = "Heartbeat",
                zhDesc = "本地 Asset · 音频与多层矢量变换", enDesc = "Local asset · Audio and vector transforms",
                runtimeSource = SvgaSource.Asset("heartbeat.svga"),
                isNetwork = false,
                pathOrUrl = "heartbeat.svga"
            ),
            FeedAnimationItem(
                zhName = "城堡动效", enName = "Castle",
                zhDesc = "本地 Asset · 4.9MB 多Bitmap大图", enDesc = "Local asset · Large bitmap layers",
                runtimeSource = SvgaSource.Asset("Castle.svga"),
                isNetwork = false,
                pathOrUrl = "Castle.svga"
            ),
            FeedAnimationItem(
                zhName = "遮罩矩形", enName = "Matte rectangle",
                zhDesc = "本地 Asset · Matte 遮罩图层", enDesc = "Local asset · Matte layers",
                runtimeSource = SvgaSource.Asset("matteRect.svga"),
                isNetwork = false,
                pathOrUrl = "matteRect.svga"
            ),
            FeedAnimationItem(
                zhName = "保时捷跑车", enName = "Porsche",
                zhDesc = "网络 URL · 官方 Samples 动效", enDesc = "Network URL · Upstream sample",
                runtimeSource = SvgaSource.Url("https://cdn.jsdelivr.net/gh/yyued/SVGA-Samples@master/posche.svga"),
                isNetwork = true,
                pathOrUrl = "https://cdn.jsdelivr.net/gh/yyued/SVGA-Samples@master/posche.svga"
            )
        )

        val LOCAL_ITEMS = ALL_ITEMS.filter { !it.isNetwork }
        val SINGLE_ITEMS = listOf(ALL_ITEMS.first())
    }

    private var currentMode = AlternateMode.LOCAL_ALTERNATING

    private val currentItems: List<FeedAnimationItem>
        get() = when (currentMode) {
            AlternateMode.ALL_ALTERNATING -> ALL_ITEMS
            AlternateMode.LOCAL_ALTERNATING -> LOCAL_ITEMS
            AlternateMode.SINGLE_HEARTBEAT -> SINGLE_ITEMS
        }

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
        svgaNextLoader = SvgaLoader(this)
        dev.svganext.player.SVGASoundManager.init()
        dev.svganext.player.SVGASoundManager.setVolume(0f)
        engine = Engine.entries.firstOrNull { it.id == intent.getStringExtra("benchmark_engine") } ?: Engine.NEXT
        if (!isSvgaNext) officialEngine = OfficialBenchmarkEngine(this, engine == Engine.OFFICIAL_CACHE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(DemoUi.surface)
        }

        // 顶部控制条
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(10))
            setBackgroundColor(Color.WHITE)
        }
        val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(DemoUi.back(this), LinearLayout.LayoutParams(-2, dp(48)))
        titleRow.addView(TextView(this).apply {
            text = SampleI18n.t("列表压力测试", "List stress test"); textSize = 18f; setTextColor(DemoUi.ink)
            setPadding(dp(8), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        titleRow.addView(DemoUi.language(this), LinearLayout.LayoutParams(-2, -2))
        header.addView(titleRow)
        header.addView(TextView(this).apply {
            text = SampleI18n.t("原图 · 等视口 · 静音；官方两组限制 2 个在途解析", "Original · equal viewport · muted; official arms cap 2 active decodes")
            textSize = 12f
            setTextColor(Color.rgb(100, 110, 125))
        })

        val engineRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(4))
        }
        btnSvgaNext = Button(this).apply {
            text = SampleI18n.t("SVGA-Next (缓存租借复用)", "SVGA-Next (leased cache)")
            textSize = 11f
            setOnClickListener { switchEngine(Engine.NEXT) }
        }
        btnOfficial = Button(this).apply {
            text = SampleI18n.t("官方 (无缓存各自分配)", "Official (no entity cache)")
            textSize = 11f
            setOnClickListener { switchEngine(Engine.OFFICIAL) }
        }
        btnOfficialCache = Button(this).apply {
            textSize = 11f
            setOnClickListener { switchEngine(Engine.OFFICIAL_CACHE) }
        }
        engineRow.addView(btnSvgaNext, LinearLayout.LayoutParams(0, dp(48), 1f))
        engineRow.addView(btnOfficial, LinearLayout.LayoutParams(0, dp(48), 1f))
        engineRow.addView(btnOfficialCache, LinearLayout.LayoutParams(0, dp(48), 1f))
        header.addView(engineRow)

        // 模式切换行
        btnMode = Button(this).apply {
            textSize = 11f
            setOnClickListener { toggleMode() }
        }
        header.addView(btnMode, LinearLayout.LayoutParams(-1, dp(38)).apply { topMargin = dp(2); bottomMargin = dp(4) })

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(Button(this).apply {
            text = SampleI18n.t("强制 GC", "Force GC")
            textSize = 11f
            setOnClickListener {
                Log.i(LOG_TAG, ">>> LIST_FORCED_GC <<<")
                gcScope.run {
                    Toast.makeText(this@ListPerformanceActivity, SampleI18n.t("GC 完成，基准堆：${it.javaHeapBytes / 1048576} MiB", "GC complete · Java heap: ${it.javaHeapBytes / 1048576} MiB"), Toast.LENGTH_SHORT).show()
                }
            }
        }, LinearLayout.LayoutParams(0, dp(38), 1f))
        btnRow.addView(Button(this).apply {
            text = SampleI18n.t("滑到底部", "Scroll bottom")
            textSize = 11f
            setOnClickListener {
                Log.i(LOG_TAG, ">>> LIST_FAST_FLING_DOWN <<<")
                recyclerView.smoothScrollToPosition(TOTAL_ITEM_COUNT - 1)
            }
        }, LinearLayout.LayoutParams(0, dp(38), 1f))
        btnRow.addView(Button(this).apply {
            text = SampleI18n.t("滑到顶部", "Scroll top")
            textSize = 11f
            setOnClickListener {
                Log.i(LOG_TAG, ">>> LIST_FAST_FLING_UP <<<")
                recyclerView.smoothScrollToPosition(0)
            }
        }, LinearLayout.LayoutParams(0, dp(38), 1f))
        btnRow.visibility = View.GONE
        header.addView(Button(this).apply {
            text = SampleI18n.t("高级控制 ▾", "Advanced controls ▾")
            setOnClickListener {
                val expanded = btnRow.visibility != View.VISIBLE
                btnRow.visibility = if (expanded) View.VISIBLE else View.GONE
                text = if (expanded) SampleI18n.t("收起高级控制 ▴", "Hide advanced ▴") else SampleI18n.t("高级控制 ▾", "Advanced controls ▾")
            }
        }, LinearLayout.LayoutParams(-1, dp(48)))
        header.addView(btnRow)
        stressButton = Button(this).apply {
            text = SampleI18n.t("开始 30 秒混合素材测试", "Start 30s mixed-asset test")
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
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = updateVisibleRows()
            })
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateVisibleRows() }
        }
        root.addView(recyclerView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        DemoUi.polish(root)
        setContentView(root)
        updateButtonStyles()
        updateModeButtonText()
        startHudLoop()
        bindAdapter()
        if (intent.getBooleanExtra("benchmark_stress", false)) recyclerView.post { if (!disposed) startStress() }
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
        Toast.makeText(this, SampleI18n.t("素材模式已切换: ${currentMode.label}", "Asset mode: ${currentMode.label}"), Toast.LENGTH_SHORT).show()
        bindAdapter()
    }

    private fun updateModeButtonText() {
        val modeName = when (currentMode) {
            AlternateMode.ALL_ALTERNATING -> SampleI18n.t("4款素材（含网络）", "4 assets (includes network)")
            AlternateMode.LOCAL_ALTERNATING -> SampleI18n.t("3款离线素材", "3 offline assets")
            AlternateMode.SINGLE_HEARTBEAT -> SampleI18n.t("单一心跳素材", "Single heartbeat asset")
        }
        btnMode.text = SampleI18n.t("素材：", "Assets: ") + modeName
    }

    private fun switchEngine(selected: Engine) {
        stopStress()
        if (engine == selected) return
        recyclerView.adapter = null
        recyclerView.recycledViewPool.clear()
        officialEngine?.close()
        officialEngine = null
        svgaNextLoader?.clearMemoryCache()
        engine = selected
        if (!isSvgaNext) officialEngine = OfficialBenchmarkEngine(this, engine == Engine.OFFICIAL_CACHE)
        Log.i(LOG_TAG, "LIST_SWITCH_ENGINE engine=${engine.id}")
        updateButtonStyles()
        bindAdapter()
    }

    private fun updateButtonStyles() {
        for ((button, candidate) in listOf(btnSvgaNext to Engine.NEXT, btnOfficial to Engine.OFFICIAL, btnOfficialCache to Engine.OFFICIAL_CACHE)) {
            val selected = candidate == engine
            button.text = candidate.title()
            DemoUi.styleButton(button, selected)
            button.contentDescription = candidate.title() + if (selected) SampleI18n.t("，已选中", ", selected") else ""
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
        if (stressRunning) return
        currentMode = AlternateMode.LOCAL_ALTERNATING
        updateModeButtonText()
        recyclerView.adapter = null
        svgaNextLoader?.clearMemoryCache()
        officialEngine?.clearCache()
        loadSuccesses = 0
        loadFailures = 0
        firstDrawSamples.clear()
        stressRunning = true
        bindAdapter()
        stressButton.text = SampleI18n.t("停止压力测试", "Stop stress test")
        val start = android.os.SystemClock.elapsedRealtime()
        var down = true
        Log.i(LOG_TAG, "STRESS_START engine=${engine.id} durationMs=30000 source=local_alternating decode=original admission=${if (isSvgaNext) "runtime-default" else "host2/32"}")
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
        stressButton.text = SampleI18n.t("开始 30 秒混合素材测试", "Start 30s mixed-asset test")
        val firstDraw = if (isSvgaNext) " firstDrawCpuSamples=${firstDrawSamples.size} firstDrawCpuP95Ms=${BenchmarkStatistics.p95(firstDrawSamples)} firstDrawCpuP99Ms=${BenchmarkStatistics.p99(firstDrawSamples)}" else ""
        Log.i(LOG_TAG, "STRESS_END engine=${engine.id} ready=$loadSuccesses failed=$loadFailures$firstDraw ${if (isSvgaNext) "" else OfficialBenchmarkEngine.scrollAdmissionState()}")
    }

    private class ItemHolder(
        view: View,
        val container: FrameLayout,
        val titleView: TextView,
        val descView: TextView,
        val managedPlayer: ManagedSvgaImageView?,
        var officialItem: FeedAnimationItem? = null,
        var officialCancel: CancelHandle? = null,
        var officialAttempted: Boolean = false,
        var officialAnimation: LoadedBenchmarkAnimation? = null,
        var officialPlayback: BenchmarkPlayback? = null,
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

            val textColumn = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            val title = TextView(parent.context).apply { textSize = 14f; setTextColor(Color.rgb(24, 34, 52)) }
            val desc = TextView(parent.context).apply { textSize = 11f; setTextColor(Color.rgb(120, 130, 145)) }
            textColumn.addView(title)
            textColumn.addView(desc)
            itemView.addView(textColumn, LinearLayout.LayoutParams(-1, -2))

            return ItemHolder(itemView, svgaContainer, title, desc, managedPlayer)
        }

        override fun onBindViewHolder(holder: ItemHolder, position: Int) {
            val items = currentItems
            val item = items[position % items.size]
            holder.titleView.text = "Item #${position + 1} · ${item.name}"

            clearOfficial(holder)
            holder.officialItem = null
            if (isSvgaNext) {
                holder.descView.text = "SVGA-Next · ${item.desc}"
                val loader = svgaNextLoader ?: return
                val req = SvgaRequest(item.runtimeSource)
                holder.managedPlayer?.apply {
                    onLoaded = { if (stressRunning) loadSuccesses++ }
                    onFirstFrameDrawn = { _, millis ->
                        if (stressRunning && firstDrawSamples.size < 4096) firstDrawSamples.add(millis)
                    }
                    onLoadError = { if (stressRunning) loadFailures++; holder.descView.text = SampleI18n.t("加载失败 · ${it.javaClass.simpleName}", "Load failed · ${it.javaClass.simpleName}") }
                    viewportVisible = isVisibleHolder(holder)
                    bind(loader, req)
                }
            } else {
                holder.descView.text = "${engine.title()} · ${item.desc}"
                holder.officialItem = item
                if (isVisibleHolder(holder)) loadOfficial(holder)
            }
        }

        override fun onViewAttachedToWindow(holder: ItemHolder) {
            super.onViewAttachedToWindow(holder)
            updateRowVisibility(holder)
        }

        override fun onViewDetachedFromWindow(holder: ItemHolder) {
            holder.managedPlayer?.viewportVisible = false
            clearOfficial(holder)
            super.onViewDetachedFromWindow(holder)
        }

        override fun onViewRecycled(holder: ItemHolder) {
            holder.managedPlayer?.clearRequest()
            holder.managedPlayer?.onLoaded = null
            holder.managedPlayer?.onLoadError = null
            holder.managedPlayer?.onFirstFrameDrawn = null
            clearOfficial(holder)
            holder.officialItem = null
            super.onViewRecycled(holder)
        }
    }

    private fun isVisibleHolder(holder: ItemHolder): Boolean =
        holder.itemView.isAttachedToWindow && holder.itemView.isShown &&
            holder.itemView.getGlobalVisibleRect(visibleRect) && !visibleRect.isEmpty

    private fun updateVisibleRows() {
        for (i in 0 until recyclerView.childCount) {
            val holder = recyclerView.getChildViewHolder(recyclerView.getChildAt(i)) as? ItemHolder ?: continue
            updateRowVisibility(holder)
        }
    }

    private fun updateRowVisibility(holder: ItemHolder) {
        val visible = isVisibleHolder(holder)
        holder.managedPlayer?.viewportVisible = visible
        if (holder.officialItem != null) {
            if (visible) loadOfficial(holder)
            else if (holder.officialAttempted) clearOfficial(holder)
        }
    }

    private fun loadOfficial(holder: ItemHolder) {
        val selected = officialEngine ?: return
        val item = holder.officialItem ?: return
        if (holder.officialAttempted) return
        holder.officialAttempted = true
        val generation = holder.officialGeneration
        val source = if (item.isNetwork) BenchmarkSource.Network(item.pathOrUrl) else BenchmarkSource.Asset(item.pathOrUrl)
        var received = false
        val handle = selected.loadForScroll(BenchmarkConfig(source)) { result ->
            received = true
            if (generation != holder.officialGeneration || selected !== officialEngine || disposed) {
                result.getOrNull()?.close()
                return@loadForScroll
            }
            holder.officialCancel = null
            if (!isVisibleHolder(holder)) {
                holder.officialAttempted = false
                result.getOrNull()?.close()
                return@loadForScroll
            }
            result.fold(onSuccess = { animation ->
                holder.officialAnimation = animation
                try {
                    val playback = animation.createPlayback(this, unusedDrawRecorder)
                    holder.officialPlayback = playback
                    holder.container.addView(playback.view, FrameLayout.LayoutParams(-1, -1))
                    playback.start()
                    if (stressRunning) loadSuccesses++
                } catch (failure: Exception) {
                    clearOfficial(holder)
                    if (stressRunning) loadFailures++
                    holder.descView.text = SampleI18n.t("播放失败 · ${failure.javaClass.simpleName}", "Playback failed · ${failure.javaClass.simpleName}")
                }
            }, onFailure = {
                if (stressRunning) loadFailures++
                holder.descView.text = SampleI18n.t("加载失败 · ${it.javaClass.simpleName}", "Load failed · ${it.javaClass.simpleName}")
            })
        }
        if (!received) holder.officialCancel = handle
    }

    private fun clearOfficial(holder: ItemHolder) {
        holder.officialGeneration++
        holder.officialAttempted = false
        holder.officialCancel?.cancel()
        holder.officialCancel = null
        holder.officialPlayback?.close()
        holder.officialPlayback?.let { holder.container.removeView(it.view) }
        holder.officialPlayback = null
        holder.officialAnimation?.close()
        holder.officialAnimation = null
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
                    val diag = svgaNextLoader?.diagnostics()
                    SampleI18n.t("缓存: ${s?.entryCount ?: 0} 个 / ${(s?.cachedBytes ?: 0) / 1024} KiB | 存活实体: ${live?.entityCount ?: 0} / ${(live?.estimatedBytes ?: 0) / 1024} KiB\n", "Cache: ${s?.entryCount ?: 0} entries / ${(s?.cachedBytes ?: 0) / 1024} KiB | Live entities: ${live?.entityCount ?: 0} / ${(live?.estimatedBytes ?: 0) / 1024} KiB\n") +
                        SampleI18n.t("命中 ${diag?.cacheHits ?: 0} · 合并 ${diag?.coalescedRequests ?: 0} · 在途 ${diag?.activeFlights ?: 0} · 拒绝 ${diag?.rejectedDecodes ?: 0} · 取消 ${diag?.cancelledRequests ?: 0}", "Hits ${diag?.cacheHits ?: 0} · Coalesced ${diag?.coalescedRequests ?: 0} · In flight ${diag?.activeFlights ?: 0} · Rejected ${diag?.rejectedDecodes ?: 0} · Cancelled ${diag?.cancelledRequests ?: 0}")
                } else if (engine == Engine.OFFICIAL_CACHE) {
                    SampleI18n.t("官方实体缓存: ${(officialEngine?.cachedBytes() ?: 0L) / 1024} KiB", "Official entity cache: ${(officialEngine?.cachedBytes() ?: 0L) / 1024} KiB")
                } else {
                    SampleI18n.t("无实体内存缓存", "No entity memory cache")
                }
                val admission = if (isSvgaNext) "" else "\n" + SampleI18n.t("官方宿主准入 2/32：", "Official host admission 2/32: ") + OfficialBenchmarkEngine.scrollAdmissionState()
                val engineLabel = engine.title()
                hudText.text = SampleI18n.t("📊 当前: $engineLabel  |  模式: ${currentMode.shortDesc}\n$cacheInfo$admission\n💾 Java堆: ${String.format(Locale.US, "%.1f", heapMiB)} MB  |  Native堆: ${String.format(Locale.US, "%.1f", nativeMiB)} MB", "Engine: $engineLabel | Mode: ${currentMode.shortDesc}\n$cacheInfo$admission\nJava heap: ${String.format(Locale.US, "%.1f", heapMiB)} MB | Native heap: ${String.format(Locale.US, "%.1f", nativeMiB)} MB")
                if (stressRunning) Log.i(LOG_TAG, "STRESS_SAMPLE javaMiB=$heapMiB nativeMiB=$nativeMiB $cacheInfo$admission")
                handler.postDelayed(this, 500)
            }
        }
        handler.postDelayed(r, 500)
    }

    override fun onDestroy() {
        gcScope.cancel()
        disposed = true
        stopStress()
        recyclerView.adapter = null
        recyclerView.recycledViewPool.clear()
        handler.removeCallbacksAndMessages(null)
        officialEngine?.close()
        svgaNextLoader?.close()
        dev.svganext.player.SVGASoundManager.release()
        super.onDestroy()
    }

    override fun onStop() {
        gcScope.cancel()
        super.onStop()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
