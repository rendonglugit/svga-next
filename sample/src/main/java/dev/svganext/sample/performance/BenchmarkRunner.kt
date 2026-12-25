// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample.performance

import dev.svganext.sample.SampleI18n

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.GridLayout
import dev.svganext.runtime.CancelHandle
import dev.svganext.sample.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Sequential in-process comparison. Parsing and runtime-cache results are separate workloads. */
class BenchmarkRunner internal constructor(
    private val activity: Activity,
    private val preview: FrameLayout,
    private val engines: List<BenchmarkEngine>,
    private val background: java.util.concurrent.ExecutorService,
) : AutoCloseable {
    constructor(activity: Activity, preview: FrameLayout) : this(activity, preview,
        listOf(SvgaNextBenchmarkEngine(activity), OfficialBenchmarkEngine(activity), OfficialBenchmarkEngine(activity, cacheRepeats = true)), Executors.newSingleThreadExecutor())
    private val handler = Handler(Looper.getMainLooper())
    private val active = AtomicBoolean(true)
    private var phase = 0
    private var pending: CancelHandle? = null
    private var held: LoadedBenchmarkAnimation? = null
    private var playback: BenchmarkPlayback? = null
    private var extraPlaybacks: List<BenchmarkPlayback> = emptyList()
    private var recorder: DrawRecorder? = null
    private var fullscreenHost: FrameLayout? = null
    private var frameCallback: Choreographer.FrameCallback? = null
    private lateinit var config: BenchmarkConfig
    private lateinit var progress: (String) -> Unit
    private lateinit var completion: (Result<JSONObject>) -> Unit
    private val reports = ArrayList<JSONObject>()
    private val closedEngines = HashSet<BenchmarkEngine>()
    private var currentEngineIndex = -1
    private var assetSha256: String? = null
    private var engineOrder: List<BenchmarkEngine> = emptyList()

    fun run(config: BenchmarkConfig, svgaNextFirst: Boolean, progress: (String) -> Unit, completion: (Result<JSONObject>) -> Unit) {
        check(Looper.myLooper() == Looper.getMainLooper())
        check(!this::config.isInitialized) { "Each runner executes one comparison" }
        this.config = config; this.progress = progress; this.completion = completion
        engineOrder = if (svgaNextFirst) engines else engines.reversed()
        when (val source = config.source) {
            is BenchmarkSource.Asset -> {
                progress(SampleI18n.t("读取测试资源…", "Reading benchmark asset…"))
                background.execute {
                    val hash = runCatching {
                        val digest = MessageDigest.getInstance("SHA-256")
                        activity.assets.open(source.path).use { stream ->
                            val buffer = ByteArray(8192)
                            var read = stream.read(buffer)
                            while (read >= 0) { if (read > 0) digest.update(buffer, 0, read); read = stream.read(buffer) }
                        }
                        digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                    }
                    handler.post {
                        if (!active.get()) return@post
                        hash.fold(onSuccess = { assetSha256 = it; prepareRun() }, onFailure = ::fail)
                    }
                }
            }
            is BenchmarkSource.Network -> {
                // URLs can change between arms. Do not present the URL as a
                // checksum or claim byte-identical input for a remote run.
                prepareRun()
            }
        }
    }

    private fun prepareRun() {
        progress(SampleI18n.t("基准归一化：执行 GC…", "Normalizing baseline with GC…"))
        BenchmarkGcHelper.forceGcAndStabilize(background) {
            if (!active.get()) return@forceGcAndStabilize
            measureEngine(0)
        }
    }

    private fun measureEngine(index: Int) {
        if (!active.get()) return
        currentEngineIndex = index
        if (index == engineOrder.size) { finish(); return }
        // The reported workloads are warmed decoder and entity-cache loads.
        // Leave disk/OS caches intact; asynchronous disk deletion races decode.
        engines.filterNot { it in closedEngines }.forEach { it.clearCache() }
        val engine = engineOrder[index]
        progress(SampleI18n.t("${engine.label} · 深度 GC 归一化", "${engine.label} · Normalizing memory with GC"))
        BenchmarkGcHelper.forceGcAndStabilize(background) { baseline ->
            if (!active.get()) return@forceGcAndStabilize
            val before = baseline
            progress(SampleI18n.t("${engine.label} · 内核预热", "${engine.label} · Warming up decoder"))
            load(engine, repeated = false) { warm, _ ->
                warm.close()
                val kernel = ArrayList<Double>()
                progress(SampleI18n.t("${engine.label} · 内核解析 ${config.samples} 轮", "${engine.label} · Decoding ${config.samples} samples"))
                fun trial() {
                    load(engine, repeated = false) { loaded, millis ->
                        kernel.add(millis)
                        if (kernel.size < config.samples) { loaded.close(); handler.post(::trial) }
                        else {
                            held = loaded
                            val estimate = loaded.estimatedBytes
                            val fps = loaded.sourceFps
                            render(engine, loaded) { rendering ->
                                snapshot { after ->
                                    releasePlayback()
                                    measureRepeated(engine) { repeated, repeatBytes, counters ->
                                        reports.add(EngineMeasurements(engine.id, engine.label, fps, kernel.toList(), repeated,
                                            rendering, estimate, engine.cachedBytes(), before, after, config.scenario).toJson()
                                            .put("repeat_decode_policy", "ORIGINAL")
                                            .put("repeat_estimated_resource_bytes", JSONArray(repeatBytes))
                                            .put("repeat_requests", counters?.requests ?: JSONObject.NULL)
                                            .put("repeat_cache_hits", counters?.cacheHits ?: JSONObject.NULL)
                                            .put("status", "complete"))
                                        handler.post { measureEngine(index + 1) }
                                    }
                                }
                            }
                        }
                    }
                }
                handler.postDelayed(::trial, 100)
            }
        }
    }

    private fun measureRepeated(engine: BenchmarkEngine, done: (List<Double>, List<Long>, RepeatLoadCounters?) -> Unit) {
        progress(SampleI18n.t("${engine.label} · 重复加载预热", "${engine.label} · Warming up repeat loads"))
        engine.clearCache()
        load(engine, repeated = true) { warm, _ ->
            warm.close()
            val samples = ArrayList<Double>()
            val estimates = ArrayList<Long>()
            val before = engine.repeatCounters()
            progress(SampleI18n.t("${engine.label} · 重复加载 ${config.samples} 轮", "${engine.label} · Repeat loading ${config.samples} samples"))
            fun trial() {
                load(engine, repeated = true) { value, millis ->
                    samples.add(millis)
                    estimates.add(value.estimatedBytes)
                    value.close()
                    if (samples.size < config.samples) handler.post(::trial)
                    else done(samples.toList(), estimates.toList(), before?.let { engine.repeatCounters()?.since(it) })
                }
            }
            handler.postDelayed(::trial, 100)
        }
    }

    private fun load(engine: BenchmarkEngine, repeated: Boolean, done: (LoadedBenchmarkAnimation, Double) -> Unit) {
        val token = ++phase
        val begin = System.nanoTime()
        var received = false
        val timeout = Runnable { if (active.get() && token == phase && !received) fail(IllegalStateException(SampleI18n.t("${engine.label} 加载超过 30 秒", "${engine.label} load exceeded 30 seconds"))) }
        handler.postDelayed(timeout, 30_000)
        val callback: (Result<LoadedBenchmarkAnimation>) -> Unit = callback@{ result ->
            check(Looper.myLooper() == Looper.getMainLooper())
            if (!active.get() || phase != token || received) { result.getOrNull()?.close(); return@callback }
            val elapsed = (System.nanoTime() - begin) / 1_000_000.0
            received = true; pending = null; handler.removeCallbacks(timeout)
            result.fold(onSuccess = { value ->
                try { done(value, elapsed) } catch (error: Exception) { value.close(); fail(error) }
            }, onFailure = ::fail)
        }
        try {
            val request = if (repeated) engine.repeatedLoad(config, callback) else engine.kernelLoad(config, callback)
            if (!received) pending = request
        } catch (error: Exception) { handler.removeCallbacks(timeout); fail(error) }
    }

    private fun render(engine: BenchmarkEngine, loaded: LoadedBenchmarkAnimation, done: (RenderMeasurements) -> Unit) {
        progress(SampleI18n.t("${engine.label} · [${config.scenario.label}] 播放采样 ${config.playbackMillis / 1000.0} 秒", "${engine.label} · [${config.scenario.label}] Sampling playback for ${config.playbackMillis / 1000.0}s"))
        val draws = DrawRecorder()
        recorder = draws
        preview.removeAllViews()
        val playbacks = ArrayList<BenchmarkPlayback>()

        when (config.scenario) {
            BenchmarkScenario.NORMAL -> {
                val p = loaded.createPlayback(activity, draws)
                playbacks.add(p)
                preview.addView(p.view, FrameLayout.LayoutParams(config.width, config.height, Gravity.CENTER))
                p.start()
            }
            BenchmarkScenario.FULLSCREEN -> {
                val p = loaded.createPlayback(activity, draws)
                playbacks.add(p)
                val root = activity.findViewById<FrameLayout>(android.R.id.content)
                val host = FrameLayout(activity).apply { setBackgroundColor(android.graphics.Color.BLACK) }
                fullscreenHost = host
                root.addView(host, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                host.addView(p.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                p.start()
            }
            BenchmarkScenario.DOWNSAMPLE_WIDGET -> {
                val p = loaded.createPlayback(activity, draws)
                playbacks.add(p)
                preview.addView(p.view, FrameLayout.LayoutParams(config.width, config.height, Gravity.CENTER))
                p.start()
            }
            BenchmarkScenario.LIST -> {
                val grid = GridLayout(activity).apply {
                    columnCount = 2
                    rowCount = 3
                }
                preview.addView(grid, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                for (i in 0 until 6) {
                    val p = loaded.createPlayback(activity, draws)
                    playbacks.add(p)
                    val lp = GridLayout.LayoutParams().apply {
                        width = 0
                        height = 0
                        columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                        rowSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    }
                    grid.addView(p.view, lp)
                    p.start()
                }
            }
        }
        playback = playbacks.firstOrNull()
        extraPlaybacks = playbacks.drop(1)

        // On a narrow display the preview can be entirely below the controls.
        // Bring the actual preview into the viewport *after* layout and before
        // measuring. Do this for every arm because progress text can reflow.
        handler.postDelayed({
            if (!active.get() || recorder !== draws) return@postDelayed
            if (config.scenario != BenchmarkScenario.FULLSCREEN) {
                preview.requestRectangleOnScreen(android.graphics.Rect(0, 0, preview.width, preview.height), true)
            }
        }, 100)
        // Exclude initial attach/layout, scroll and class initialization.
        handler.postDelayed({
            if (!active.get() || recorder !== draws) return@postDelayed
            if (playbacks.any { !it.view.getGlobalVisibleRect(android.graphics.Rect()) }) {
                fail(IllegalStateException(SampleI18n.t("测试视窗不可见，请保持预览在前台重试", "Benchmark preview is not visible; keep the preview on screen and retry")))
                return@postDelayed
            }
            draws.begin(playbacks.map { it.view.width to it.view.height })
            var previous = 0L
            val callback = object : Choreographer.FrameCallback {
                override fun doFrame(time: Long) {
                    if (!active.get() || recorder !== draws) return
                    if (previous != 0L) draws.recordMainInterval(time - previous)
                    previous = time
                    Choreographer.getInstance().postFrameCallback(this)
                }
            }
            frameCallback = callback
            Choreographer.getInstance().postFrameCallback(callback)
            handler.postDelayed({
                if (!active.get()) return@postDelayed
                Choreographer.getInstance().removeFrameCallback(callback)
                frameCallback = null
                val result = draws.finish()
                if (result.draws == 0) fail(IllegalStateException(SampleI18n.t("${engine.label} 未产生可见绘制，结果不可用于比较", "${engine.label} produced no visible draws; result cannot be compared")))
                else done(result)
            }, config.playbackMillis)
        }, 350)
    }

    private fun snapshot(done: (MemorySnapshot) -> Unit) {
        background.execute {
            val value = MemorySnapshot.capture()
            handler.post { if (active.get()) done(value) }
        }
    }

    private fun finish() {
        val data = JSONObject().put("schema", "svga-next-performance-v3")
            .put("captured_at_utc", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date()))
            .put("device", JSONObject().put("model", Build.MODEL).put("manufacturer", Build.MANUFACTURER).put("sdk", Build.VERSION.SDK_INT))
            .put("debuggable", activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            .put("svga_next_version", BuildConfig.VERSION_NAME).put("official_commit", "662d0dc11824e35a3f3fcd247f491efce2bf5ec5")
            .put("asset", config.asset).put("asset_sha256", assetSha256 ?: JSONObject.NULL)
            .put("same_source_bytes_verified", assetSha256 != null)
            .put("disk_cache_policy", "not reset; warmed workload")
            .put("scenario", config.scenario.name).put("scenario_label", config.scenario.label)
            .put("width_px", config.width).put("height_px", config.height)
            .put("warmup_per_workload", 1).put("samples", config.samples).put("playback_ms", config.playbackMillis)
            .put("engine_order", JSONArray(engineOrder.map { it.id })).put("engines", JSONArray(reports))
            .put("partial", reports.any { it.optString("status") != "complete" })
            .put("repeat_decode_policy", "ORIGINAL")
            .put("kernel_decode_policy", "scenario target size; power-of-two sampling")
            .put("audio_policy", "Both public shared SoundManagers initialized before measurement; volume zero; preparation remains measured")
            .put("definitions", JSONObject().put("kernel", "asset/URL decode to prepared main-thread callback; no parsed entity cache")
                .put("repeat", "All repeat-load arms use ORIGINAL resolution after one unmeasured load; requested source, resolution policy and sample count match. Remote source bytes are not verified. Next runtime cache vs upstream without entity cache vs upstream with lease cache (same nominal 32 MiB; weight estimates differ).")
                .put("draw_fps", "actual View.onDraw calls per second across active benchmark views; other invalidations may draw the same animation frame more than once; not screen refresh or presented FPS")
                .put("on_draw", "CPU recording time inside View.onDraw; excludes GPU/presentation")
                .put("main_interval", "Choreographer callback intervals; not official FrameMetrics jank")
                .put("resource_bytes", "bitmap allocation bytes plus retained encoded media; excludes object graph/native audio")
                .put("memory", "same-process snapshots before warmup and after playback; stabilized with pre-test GC"))
        completion(Result.success(data))
        close()
    }

    private fun fail(error: Throwable) {
        if (active.get() && currentEngineIndex in engineOrder.indices) {
            val index = currentEngineIndex
            val failed = engineOrder[index]
            phase++
            handler.removeCallbacksAndMessages(null)
            pending?.cancel(); pending = null
            releasePlayback()
            reports.add(JSONObject().put("id", failed.id).put("label", failed.label).put("status", "failed")
                .put("error", error.message ?: error.javaClass.simpleName))
            closeEngine(failed)
            handler.post { measureEngine(index + 1) }
            return
        }
        if (!active.getAndSet(false)) return
        completion(Result.failure(error))
        cleanup()
    }

    private fun releasePlayback() {
        frameCallback?.let { Choreographer.getInstance().removeFrameCallback(it) }
        frameCallback = null
        recorder?.cancel(); recorder = null
        playback?.close(); playback = null
        extraPlaybacks.forEach { it.close() }
        extraPlaybacks = emptyList()
        preview.removeAllViews()
        fullscreenHost?.let { host -> (host.parent as? android.view.ViewGroup)?.removeView(host) }
        fullscreenHost = null
        held?.close(); held = null
    }

    override fun close() { active.set(false); cleanup() }
    private fun cleanup() {
        phase++
        handler.removeCallbacksAndMessages(null)
        pending?.cancel(); pending = null
        releasePlayback()
        engines.forEach(::closeEngine)
        background.shutdownNow()
    }
    private fun closeEngine(engine: BenchmarkEngine) { if (closedEngines.add(engine)) engine.close() }
}
