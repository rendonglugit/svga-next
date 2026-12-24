// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample.performance

import dev.svganext.sample.SampleI18n

import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.ceil

internal fun localizedEngineLabel(id: String): String = when (id) {
    "svga-next", "readable", "next" -> "SVGA-Next"
    "official" -> SampleI18n.t("官方 SVGAPlayer", "Official SVGAPlayer")
    "official-cache" -> SampleI18n.t("官方 + 实体缓存", "Official + entity cache")
    else -> id
}

sealed class BenchmarkSource {
    abstract val key: String
    abstract val displayName: String

    data class Asset(val path: String, val name: String = path) : BenchmarkSource() {
        override val key: String = "asset:$path"
        override val displayName: String = name
    }

    data class Network(val url: String, val name: String = url) : BenchmarkSource() {
        init {
            val parsed = URL(url)
            require(parsed.protocol == "http" || parsed.protocol == "https") { "Only HTTP(S) URLs supported" }
        }
        override val key: String = "url:$url"
        override val displayName: String = name
    }

    companion object {
        val DEFAULT_SOURCES get() = listOf(
            Network("https://cdn.jsdelivr.net/gh/yyued/SVGA-Samples@master/posche.svga", SampleI18n.t("官方网络 · 保时捷 (posche.svga)", "Upstream network · Porsche (posche.svga)")),
            Network("https://cdn.jsdelivr.net/gh/yyued/SVGA-Samples@master/kingset.svga", SampleI18n.t("官方网络 · 国王 (kingset.svga)", "Upstream network · Kingset (kingset.svga)")),
            Network("https://cdn.jsdelivr.net/gh/yyued/SVGA-Samples@master/PinCoach.svga", SampleI18n.t("官方网络 · 教学 (PinCoach.svga)", "Upstream network · PinCoach (PinCoach.svga)")),
            Asset("heartbeat.svga", SampleI18n.t("本地 Asset · 心跳 (heartbeat)", "Local asset · Heartbeat")),
            Asset("matteRect.svga", SampleI18n.t("本地 Asset · 遮罩 (matteRect)", "Local asset · Matte rectangle")),
            Asset("Castle.svga", SampleI18n.t("本地 Asset · 城堡 (Castle)", "Local asset · Castle"))
        )
    }
}

enum class BenchmarkScenario(private val zhLabel: String, private val enLabel: String, private val zhDescription: String, private val enDescription: String) {
    NORMAL("普通页面", "Single view", "标准尺寸单 View 播放", "Standard-size single-view playback"),
    FULLSCREEN("全屏内容区", "Fullscreen content", "实际全屏内容区绘制，记录真实 View 尺寸", "Render the fullscreen content area; record actual view dimensions"),
    LIST("六 View 共播", "Six shared views", "同一已解析实体并发绘制，不代表列表滚动或同时解码", "Shared decoded entity; not scrolling or concurrent decode"),
    DOWNSAMPLE_WIDGET("大图小控件", "Small widget", "64×64 dp 小控件测试降采样解码", "64 × 64 dp target-size decode");
    val label: String get() = SampleI18n.t(zhLabel, enLabel)
    val description: String get() = SampleI18n.t(zhDescription, enDescription)
}

data class BenchmarkConfig(
    val source: BenchmarkSource,
    val scenario: BenchmarkScenario = BenchmarkScenario.NORMAL,
    val width: Int = 480,
    val height: Int = 270,
    val samples: Int = 5,
    val playbackMillis: Long = 3000
) {
    val asset: String get() = when (val s = source) {
        is BenchmarkSource.Asset -> s.path
        is BenchmarkSource.Network -> s.url
    }

    constructor(
        asset: String,
        width: Int = 480,
        height: Int = 270,
        samples: Int = 5,
        playbackMillis: Long = 3000
    ) : this(
        if (asset.startsWith("http://") || asset.startsWith("https://")) BenchmarkSource.Network(asset)
        else {
            require(asset in ASSETS) { "Unknown asset: $asset" }
            BenchmarkSource.Asset(asset)
        },
        BenchmarkScenario.NORMAL,
        width,
        height,
        samples,
        playbackMillis
    )

    init {
        require(width > 0 && height > 0) { "Dimensions must be positive" }
        require(samples in 1..20) { "Samples must be between 1 and 20" }
        require(playbackMillis in 1000..10000) { "Playback duration must be between 1000 and 10000 ms" }
    }

    companion object {
        val ASSETS = listOf("heartbeat.svga", "matteRect.svga", "Castle.svga")
    }
}

object BenchmarkGcHelper {
    // Manual GC requests share one short-lived worker; repeated clicks can
    // cancel queued work rather than leaking one executor/thread per click.
    private val manualExecutor = java.util.concurrent.ThreadPoolExecutor(
        0, 1, 1L, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue<Runnable>()
    ) { task -> Thread(task, "SVGA-Benchmark-GC").apply { isDaemon = true } }

    fun forceGcAndStabilize(
        executor: java.util.concurrent.Executor = manualExecutor,
        onComplete: (MemorySnapshot) -> Unit,
    ): dev.svganext.runtime.CancelHandle {
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val task = java.util.concurrent.FutureTask<Unit> {
            repeat(3) {
                if (cancelled.get() || Thread.currentThread().isInterrupted) return@FutureTask
                Runtime.getRuntime().runFinalization()
                System.gc()
                if (Looper.myLooper() != Looper.getMainLooper()) {
                    try { Thread.sleep(20) }
                    catch (_: InterruptedException) { Thread.currentThread().interrupt(); return@FutureTask }
                }
            }
            if (cancelled.get()) return@FutureTask
            val snapshot = MemorySnapshot.capture()
            Handler(Looper.getMainLooper()).post {
                if (!cancelled.get()) onComplete(snapshot)
            }
        }
        executor.execute(task)
        return dev.svganext.runtime.CancelHandle {
            cancelled.set(true)
            task.cancel(true)
            (executor as? java.util.concurrent.ThreadPoolExecutor)?.remove(task)
        }
    }
}

/** Latest manual GC request belongs only to the current Activity lifecycle. */
internal class BenchmarkGcScope {
    private var pending: dev.svganext.runtime.CancelHandle? = null
    fun run(onComplete: (MemorySnapshot) -> Unit) {
        cancel()
        pending = BenchmarkGcHelper.forceGcAndStabilize { snapshot ->
            pending = null
            onComplete(snapshot)
        }
    }
    fun cancel() {
        pending?.cancel()
        pending = null
    }
}

/** Nearest-rank p95; median interpolates the middle pair of an even sample count. */
object BenchmarkStatistics {
    fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        require(values.all { it.isFinite() })
        val sorted = values.sorted()
        return if (sorted.size % 2 == 1) sorted[sorted.size / 2]
        else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2
    }
    fun p95(values: List<Double>): Double? = percentile(values, 0.95)
    fun p99(values: List<Double>): Double? = percentile(values, 0.99)

    private fun percentile(values: List<Double>, fraction: Double): Double? {
        if (values.isEmpty()) return null
        require(values.all { it.isFinite() })
        return values.sorted()[(ceil(values.size * fraction).toInt() - 1).coerceAtLeast(0)]
    }
}

data class MemorySnapshot(val javaHeapBytes: Long, val nativeHeapBytes: Long, val processPssBytes: Long?) {
    companion object {
        fun capture(): MemorySnapshot {
            val runtime = Runtime.getRuntime()
            val pss = try { Debug.MemoryInfo().also(Debug::getMemoryInfo).totalPss.toLong() * 1024 }
                      catch (_: RuntimeException) { null }
            return MemorySnapshot(runtime.totalMemory() - runtime.freeMemory(), Debug.getNativeHeapAllocatedSize(), pss)
        }
    }
    fun toJson() = JSONObject().put("java_heap_bytes", javaHeapBytes).put("native_heap_bytes", nativeHeapBytes)
        .put("process_pss_bytes", processPssBytes ?: JSONObject.NULL)
}

data class RenderMeasurements(val draws: Int, val durationMillis: Double, val drawDurationsMs: List<Double>,
                              val mainFrameIntervalsMs: List<Double>, val viewSizesPx: List<Pair<Int, Int>> = emptyList()) {
    val drawFps: Double get() = if (durationMillis > 0) draws * 1000.0 / durationMillis else 0.0
    fun toJson() = JSONObject().put("draw_count", draws).put("duration_ms", durationMillis)
        .put("draw_fps", drawFps).put("on_draw_p95_ms", BenchmarkStatistics.p95(drawDurationsMs) ?: JSONObject.NULL)
        .put("on_draw_p99_ms", BenchmarkStatistics.p99(drawDurationsMs) ?: JSONObject.NULL)
        .put("main_callback_interval_p95_ms", BenchmarkStatistics.p95(mainFrameIntervalsMs) ?: JSONObject.NULL)
        .put("main_callback_interval_p99_ms", BenchmarkStatistics.p99(mainFrameIntervalsMs) ?: JSONObject.NULL)
        .put("on_draw_samples_ms", JSONArray(drawDurationsMs)).put("main_callback_intervals_ms", JSONArray(mainFrameIntervalsMs))
        .put("actual_view_sizes_px", JSONArray(viewSizesPx.map { JSONObject().put("width", it.first).put("height", it.second) }))
}

/** Main-thread only. Counts actual View.onDraw calls, not animator updates or display refreshes. */
class DrawRecorder {
    private var started = 0L
    private var active = false
    private val drawDurations = ArrayList<Double>()
    private val frameIntervals = ArrayList<Double>()
    private var viewSizes = emptyList<Pair<Int, Int>>()
    fun begin(viewSizesPx: List<Pair<Int, Int>> = emptyList()) {
        check(!active)
        viewSizes = viewSizesPx
        drawDurations.clear(); frameIntervals.clear()
        started = SystemClock.elapsedRealtimeNanos(); active = true
    }
    fun recordDraw(nanos: Long) { if (active) drawDurations.add(nanos / 1_000_000.0) }
    fun recordMainInterval(nanos: Long) { if (active && nanos > 0) frameIntervals.add(nanos / 1_000_000.0) }
    fun finish(): RenderMeasurements {
        check(active)
        active = false
        return RenderMeasurements(drawDurations.size, (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0,
                                  drawDurations.toList(), frameIntervals.toList(), viewSizes)
    }
    fun cancel() { active = false }
}

data class EngineMeasurements(val id: String, val label: String, val sourceFps: Int, val kernelMs: List<Double>,
                              val repeatedLoadMs: List<Double>, val render: RenderMeasurements,
                              val estimatedResourceBytes: Long, val cachedBytes: Long,
                              val memoryBefore: MemorySnapshot, val memoryAfter: MemorySnapshot,
                              val scenario: BenchmarkScenario = BenchmarkScenario.NORMAL) {
    fun toJson() = JSONObject().put("id", id).put("label", label).put("source_fps", sourceFps)
        .put("scenario", scenario.name)
        .put("kernel_parse_samples_ms", JSONArray(kernelMs)).put("kernel_parse_median_ms", BenchmarkStatistics.median(kernelMs))
        .put("kernel_parse_p95_ms", BenchmarkStatistics.p95(kernelMs)).put("repeat_load_samples_ms", JSONArray(repeatedLoadMs))
        .put("repeat_load_median_ms", BenchmarkStatistics.median(repeatedLoadMs)).put("repeat_load_p95_ms", BenchmarkStatistics.p95(repeatedLoadMs))
        .put("render", render.toJson()).put("estimated_resource_bytes", estimatedResourceBytes).put("cache_owned_bytes", cachedBytes)
        .put("memory_before", memoryBefore.toJson()).put("memory_after", memoryAfter.toJson())
}
