// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.svganext.core.ResourceLease
import dev.svganext.player.SVGAVideoEntity
import dev.svganext.runtime.CancelHandle
import dev.svganext.runtime.ManagedSvgaImageView
import dev.svganext.runtime.SvgaConfig
import dev.svganext.runtime.SvgaDecodeTier
import dev.svganext.runtime.SvgaLoadDiagnostics
import dev.svganext.runtime.SvgaLoader
import dev.svganext.runtime.SvgaRequest
import dev.svganext.runtime.SvgaSource
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale

/** A local, interactive runtime contract demonstration, not a device benchmark. */
class RuntimeLabActivity : Activity() {
    private val request = SvgaRequest(SvgaSource.Asset("Castle.svga"))
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var loader: SvgaLoader
    private lateinit var preview: ManagedSvgaImageView
    private lateinit var status: TextView
    private lateinit var results: TextView
    private lateinit var viewportButton: Button
    private var generation = 0L
    private var destroyed = false
    private var previewBound = false
    private var viewportReturn: Pair<SvgaLoadDiagnostics, Long>? = null
    private val handles = mutableListOf<CancelHandle>()
    private val owned = mutableListOf<ResourceLease<SVGAVideoEntity>>()
    private val lines = mutableListOf<String>()

    private fun t(zh: String, en: String) = SampleI18n.t(zh, en)
    private fun dp(value: Int) = DemoUi.dp(this, value)
    private fun ms(start: Long) = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
    private fun decimal(value: Double) = String.format(Locale.US, "%.2f", value)
    private fun valid(epoch: Long) = !destroyed && epoch == generation

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SampleI18n.init(this)
        loader = SvgaLoader(this, SvgaConfig(64L * 1024 * 1024))
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
            fitsSystemWindows = true
            setBackgroundColor(DemoUi.surface)
        }
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(body)
        })
        body.addView(DemoUi.navigation(this))
        body.addView(DemoUi.heading(this, t("运行时实验室", "Runtime lab")))
        body.addView(TextView(this).apply {
            text = t(
                "仅本地 Castle.svga。冷/热指本实验室内存实体缓存；不清理系统或磁盘缓存。所有数字均在本次运行产生，不代表真机性能基准。",
                "Local Castle.svga only. Cold/warm refers to this lab's prepared-entity memory cache, not the disk or OS cache. Numbers come from this run; they are not a device benchmark."
            )
            setTextColor(DemoUi.secondary)
            textSize = 14f
        })
        status = TextView(this).apply {
            text = t("尚未运行。选择实验查看实际结果。", "Not run yet. Choose an experiment for real results.")
            DemoUi.status(this)
        }
        body.addView(status)
        fun control(zh: String, en: String, action: () -> Unit): Button =
            Button(this).apply {
                text = t(zh, en)
                setOnClickListener { action() }
                body.addView(this, LinearLayout.LayoutParams(-1, -2))
            }

        body.addView(DemoUi.heading(this, t("请求合并与缓存", "Request sharing and caching")))
        control("冷/热各 2 路请求", "Cold / warm · 2 requests") { runBatch(2) }
        control("冷/热各 6 路请求", "Cold / warm · 6 requests") { runBatch(6) }
        control("预取后前台加载", "Prefetch, then foreground load") { runPrefetch() }
        control("排队预取的前台提升", "Promote a queued prefetch") { runQueuedPromotion() }
        control("比较原图 / SMALL / MEDIUM", "Compare ORIGINAL / SMALL / MEDIUM") { runTiers() }
        body.addView(DemoUi.heading(this, t("可见性与播放", "Visibility and playback")))
        preview = ManagedSvgaImageView(this).apply {
            autoPlay = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = DemoUi.card(this@RuntimeLabActivity)
            contentDescription = t("Castle 动效预览", "Castle animation preview")
        }
        body.addView(preview, LinearLayout.LayoutParams(-1, dp(192)))
        control("绑定播放并测量首个 CPU 绘制", "Bind preview and observe first CPU draw") { runPreview() }
        viewportButton = control("模拟移出视口", "Simulate leaving viewport") { toggleViewport() }
        viewportButton.isEnabled = false
        body.addView(DemoUi.heading(this, t("控制与诊断", "Controls and diagnostics")))
        control("取消并释放本次请求", "Cancel and release this run") { cancelRun() }
        control("清空本实验室内存缓存", "Clear lab memory cache") {
            reset()
            loader.clearMemoryCache()
            append(t("清理后：", "After clear: ") + cacheState())
            status.text = t("已释放实验室绑定并清理缓存。", "Lab binding released and memory cache cleared.")
        }
        results = TextView(this).apply {
            textSize = 14f
            setTextColor(DemoUi.ink)
            setTextIsSelectable(true)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = DemoUi.card(this@RuntimeLabActivity)
            text = t("此处显示实际结果。", "Observed results appear here.")
        }
        body.addView(results)
        DemoUi.polish(body)
    }

    private fun reset(clearResults: Boolean = true): Long {
        generation++
        handler.removeCallbacksAndMessages(null)
        handles.forEach { it.cancel() }
        handles.clear()
        preview.onLoaded = null
        preview.onLoadError = null
        preview.onFirstFrameDrawn = null
        preview.clearRequest()
        preview.viewportVisible = true
        previewBound = false
        viewportReturn = null
        viewportButton.isEnabled = false
        viewportButton.text = t("模拟移出视口", "Simulate leaving viewport")
        owned.forEach { it.close() }
        owned.clear()
        if (clearResults) {
            lines.clear()
            results.text = ""
        }
        return generation
    }

    private fun append(message: String) {
        lines.add(message)
        // This screen is a disposable lab, not an unbounded diagnostic recorder.
        if (lines.size > 32) lines.removeAt(0)
        results.text = lines.joinToString("\n\n")
    }

    private fun cacheState(): String {
        val cache = loader.stats()
        val live = loader.liveResourceStats()
        return t(
            "缓存条目=${cache.entryCount}，缓存估算=${cache.cachedBytes} B，存活实体=${live.entityCount}",
            "Cache entries=${cache.entryCount}; estimated cache=${cache.cachedBytes} B; live entities=${live.entityCount}"
        )
    }

    private fun delta(before: SvgaLoadDiagnostics): String {
        val after = loader.diagnostics()
        return t(
            "解码=${after.startedDecodes - before.startedDecodes}，合并=${after.coalescedRequests - before.coalescedRequests}，命中=${after.cacheHits - before.cacheHits}，失败=${after.deliveredFailures - before.deliveredFailures}，取消=${after.cancelledRequests - before.cancelledRequests}",
            "Decodes=${after.startedDecodes - before.startedDecodes}; joined=${after.coalescedRequests - before.coalescedRequests}; hits=${after.cacheHits - before.cacheHits}; failures=${after.deliveredFailures - before.deliveredFailures}; cancellations=${after.cancelledRequests - before.cancelledRequests}"
        )
    }

    private fun runBatch(count: Int) {
        val epoch = reset()
        loader.clearMemoryCache()
        status.text = t("正在执行冷缓存请求…", "Running empty-memory-cache requests…")
        runRound(epoch, count, t("冷缓存", "Cold memory cache")) {
            if (valid(epoch)) {
                status.text = t("正在执行热缓存请求…", "Running warm-memory-cache requests…")
                runRound(epoch, count, t("热缓存", "Warm memory cache")) {
                    status.text = t("完成。准备耗时不等于首帧呈现。", "Complete. Ready latency is not first-frame presentation.")
                }
            }
        }
    }

    private fun runRound(epoch: Long, count: Int, label: String, done: () -> Unit) {
        val before = loader.diagnostics()
        val distinct = Collections.newSetFromMap(IdentityHashMap<SVGAVideoEntity, Boolean>())
        val times = mutableListOf<Double>()
        val errors = mutableListOf<String>()
        var finished = 0
        repeat(count) {
            val start = SystemClock.elapsedRealtimeNanos()
            handles += loader.load(request) { result ->
                if (!valid(epoch)) {
                    result.getOrNull()?.close()
                    return@load
                }
                result.fold(onSuccess = { lease ->
                    times += ms(start)
                    distinct.add(lease.value)
                    owned.add(lease)
                }, onFailure = { errors.add(it.javaClass.simpleName) })
                if (++finished == count) {
                    val ready = if (times.isEmpty()) t("无成功样本", "No successful samples")
                                else "${decimal(times.average())} / ${decimal(times.maxOrNull()!!)} ms"
                    val unique = distinct.size
                    owned.forEach { it.close() }
                    owned.clear()
                    distinct.clear()
                    append("$label · ${times.size}/$count\n" + delta(before) + "\n" +
                        t("独立实体=$unique；准备均值/最大=$ready", "Unique entities=$unique; mean/max ready=$ready") +
                        (if (errors.isEmpty()) "" else "\n" + errors.joinToString()) + "\n" + cacheState())
                    done()
                }
            }
        }
    }

    private fun runPrefetch() {
        val epoch = reset()
        loader.clearMemoryCache()
        val before = loader.diagnostics()
        val start = SystemClock.elapsedRealtimeNanos()
        status.text = t("低优先级预取已排队…", "Low-priority prefetch queued…")
        handles += loader.prefetch(request) { outcome ->
            if (!valid(epoch)) return@prefetch
            append(t("预取", "Prefetch") + ": " +
                (if (outcome.isSuccess) "${decimal(ms(start))} ms" else outcome.exceptionOrNull()?.javaClass?.simpleName) +
                "\n" + delta(before) + "\n" + cacheState())
            status.text = t("正在验证前台加载实际命中…", "Checking actual foreground cache outcome…")
            runRound(epoch, 1, t("前台请求", "Foreground request")) {
                status.text = t("预取实验完成。以上命中值来自实际缓存查询。", "Prefetch experiment complete. Hits above are observed lookups.")
            }
        }
    }

    private fun runQueuedPromotion() {
        val epoch = reset()
        loader.clearMemoryCache()
        val before = loader.diagnostics()
        var completions = 0
        fun finished(label: String, success: Boolean) {
            if (!valid(epoch)) return
            append("$label: " + if (success) t("成功", "Succeeded") else t("失败", "Failed"))
            if (++completions == 3) {
                append(delta(before) + "\n" + cacheState())
                status.text = t("提升实验完成；队列状态是实测，不代表速度提升。", "Promotion experiment complete; queue states are observed, not a speed claim.")
            }
        }

        // The runtime drains speculative flights on a later main-Looper turn.
        // Enqueue a different tier first, then the exact request to promote.
        // Observe synchronous queue/started counters before yielding the Looper.
        status.text = t("正在观察排队预取的前台提升…", "Observing queued prefetch promotion…")
        handles += loader.prefetch(request.copy(decodeTier = SvgaDecodeTier.SMALL)) {
            finished(t("其它排队预取 (SMALL)", "Other queued prefetch (SMALL)"), it.isSuccess)
        }
        handles += loader.prefetch(request) {
            finished(t("目标预取 (ORIGINAL)", "Target prefetch (ORIGINAL)"), it.isSuccess)
        }
        val queued = loader.diagnostics()
        append(t("提升前：排队=${queued.queuedPrefetchFlights}；新解码=${queued.startedDecodes - before.startedDecodes}",
            "Before promotion: queued=${queued.queuedPrefetchFlights}; new decodes=${queued.startedDecodes - before.startedDecodes}"))
        handles += loader.load(request) { result ->
            result.getOrNull()?.close()
            finished(t("同键前台请求", "Exact foreground request"), result.isSuccess)
        }
        val promoted = loader.diagnostics()
        append(t("提升后：排队=${promoted.queuedPrefetchFlights}；新解码=${promoted.startedDecodes - before.startedDecodes}；合并=${promoted.coalescedRequests - queued.coalescedRequests}；拒绝=${promoted.rejectedDecodes - before.rejectedDecodes} / ${promoted.rejectedPrefetchRequests - before.rejectedPrefetchRequests}",
            "After promotion: queued=${promoted.queuedPrefetchFlights}; new decodes=${promoted.startedDecodes - before.startedDecodes}; joined=${promoted.coalescedRequests - queued.coalescedRequests}; decode/prefetch rejections=${promoted.rejectedDecodes - before.rejectedDecodes} / ${promoted.rejectedPrefetchRequests - before.rejectedPrefetchRequests}"))
        val observed = queued.queuedPrefetchFlights == 2 &&
            promoted.queuedPrefetchFlights == 1 &&
            promoted.startedDecodes - before.startedDecodes == 1L &&
            promoted.coalescedRequests - queued.coalescedRequests == 1L
        append(if (observed) t("已观察到同键提升，另一个预取保持排队。", "Observed exact-key promotion; the other prefetch remains queued.")
            else t("本轮未观察到预期队列状态；请检查计数。", "Expected queue state was not observed in this run; inspect the counters."))
    }

    private fun runTiers() {
        val epoch = reset()
        loader.clearMemoryCache()
        val tiers = listOf(SvgaDecodeTier.ORIGINAL, SvgaDecodeTier.SMALL, SvgaDecodeTier.MEDIUM)
        fun next(index: Int) {
            if (!valid(epoch)) return
            if (index == tiers.size) {
                status.text = t("采样实验完成。估算仅为实体，不是进程内存。", "Tier experiment complete. Estimates are for entities, not process memory.")
                return
            }
            val tier = tiers[index]
            val before = loader.diagnostics()
            val start = SystemClock.elapsedRealtimeNanos()
            status.text = t("加载采样档：", "Loading tier: ") + tier.name
            handles += loader.load(request.copy(decodeTier = tier)) { result ->
                if (!valid(epoch)) {
                    result.getOrNull()?.close()
                    return@load
                }
                result.fold(onSuccess = { lease ->
                    lease.use {
                        val entity = it.value
                        append(t("采样档", "Tier") + " ${tier.name}: ${decimal(ms(start))} ms\n" +
                            t(
                                "实体缓存权重估算=${entity.estimatedCacheWeightBytes} B",
                                "Estimated entity cache weight=${entity.estimatedCacheWeightBytes} B"
                            ) + "\n" + delta(before))
                    }
                }, onFailure = { append("${tier.name}: ${it.javaClass.simpleName}") })
                next(index + 1)
            }
        }
        next(0)
    }

    private fun runPreview() {
        val epoch = reset()
        previewBound = true
        viewportButton.isEnabled = true
        val before = loader.diagnostics()
        val started = SystemClock.elapsedRealtimeNanos()
        status.text = t("正在绑定可见预览…", "Binding visible preview…")
        preview.onLoadError = {
            if (valid(epoch)) status.text = t("预览失败：", "Preview failed: ") + it.javaClass.simpleName
        }
        preview.onLoaded = {
            if (valid(epoch)) {
                status.text = t("预览已准备并绑定。", "Preview is prepared and bound.")
                val returned = viewportReturn
                viewportReturn = null
                if (returned == null) {
                    append(t("预览绑定准备：", "Preview ready and bound: ") + "${decimal(ms(started))} ms\n" + delta(before))
                } else {
                    append(t("重新进入视口并绑定：", "Re-entered viewport and bound: ") +
                        "${decimal(ms(returned.second))} ms\n" + delta(returned.first) + "\n" + cacheState())
                }
            }
        }
        preview.onFirstFrameDrawn = { _, elapsedMs ->
            // The library measures through the real eligible View.onDraw. Post
            // result formatting/layout changes after the measured draw returns.
            if (valid(epoch)) handler.post {
                if (valid(epoch)) append(
                    t("请求至首次有效 CPU onDraw 完成：", "Request to first eligible CPU onDraw completion: ") +
                        "${decimal(elapsedMs)} ms\n" +
                        t("此值包含准备和绘制调度，不是 GPU 或屏幕呈现耗时。",
                            "Includes preparation and draw scheduling; not GPU or display presentation.")
                )
            }
        }
        preview.bind(loader, request)
    }

    private fun toggleViewport() {
        if (!previewBound) return
        val epoch = generation
        val before = loader.diagnostics()
        val visible = !preview.viewportVisible
        val previousDrawable = preview.drawable
        if (visible) viewportReturn = before to SystemClock.elapsedRealtimeNanos()
        else viewportReturn = null
        preview.viewportVisible = visible
        viewportButton.text = if (visible) t("模拟移出视口", "Simulate leaving viewport")
                              else t("返回视口", "Return to viewport")
        if (!visible) {
            // ManagedSvgaImageView posts deferred release; observe after it.
            handler.post {
                if (valid(epoch) && !preview.viewportVisible) {
                    status.text = t("已模拟离开视口。", "Simulated leaving viewport.")
                    append(t("离开视口后：Drawable 已释放=${preview.drawable == null}",
                        "After leaving viewport: drawable released=${preview.drawable == null}") +
                        "\n" + delta(before) + "\n" + cacheState())
                }
            }
        } else if (previousDrawable != null && preview.drawable === previousDrawable) {
            viewportReturn = null
            status.text = t("快速返回视口，保留原 Drawable。", "Quick viewport return; existing drawable retained.")
            append(t("快速返回：无需重新绑定；未完成的首帧观测仍属于原绑定。", "Quick return: no rebind; any pending first-draw observation belongs to the existing binding.") +
                "\n" + delta(before) + "\n" + cacheState())
        } else status.text = t("返回视口，等待重新绑定…", "Returning to viewport; awaiting binding…")
    }

    private fun cancelRun() {
        val before = loader.diagnostics()
        reset(clearResults = false)
        append(t("取消并释放：", "Cancelled and released: ") + delta(before) + "\n" + cacheState())
        status.text = t("本次运行已取消；不持有客户端租约。", "Run cancelled; no client leases retained.")
    }

    override fun onStop() {
        if (!destroyed && ::loader.isInitialized) {
            reset(clearResults = false)
            status.text = t("页面已停止；请求及绑定已释放。", "Screen stopped; requests and binding released.")
        }
        super.onStop()
    }

    override fun onDestroy() {
        if (!destroyed && ::loader.isInitialized) {
            reset(clearResults = false)
            destroyed = true
            loader.close()
        }
        super.onDestroy()
    }
}
