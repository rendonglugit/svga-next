// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample.performance

import dev.svganext.sample.SampleI18n

import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.svganext.core.ByteSizedCache
import dev.svganext.core.ResourceLease
import java.util.concurrent.atomic.AtomicBoolean
import android.graphics.Canvas
import android.os.SystemClock
import android.view.View
import android.widget.ImageView
import dev.svganext.player.SVGAImageView
import dev.svganext.player.SVGAParser
import dev.svganext.player.SVGAVideoEntity
import dev.svganext.runtime.CancelHandle
import dev.svganext.runtime.SvgaLoader
import dev.svganext.runtime.SvgaRequest
import dev.svganext.runtime.SvgaSource
import dev.svganext.upstream.UpstreamBenchmarkAccess
import dev.svganext.upstream.SVGAImageView as OfficialView
import dev.svganext.upstream.SVGAParser as OfficialParser
import dev.svganext.upstream.SVGAVideoEntity as OfficialVideo
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

interface LoadedBenchmarkAnimation : AutoCloseable {
    val estimatedBytes: Long
    val sourceFps: Int
    fun createPlayback(context: Context, recorder: DrawRecorder): BenchmarkPlayback
}

interface BenchmarkPlayback : AutoCloseable {
    val view: View
    fun start()
}

data class RepeatLoadCounters(val requests: Long, val cacheHits: Long) {
    fun since(before: RepeatLoadCounters) = RepeatLoadCounters(requests - before.requests, cacheHits - before.cacheHits)
}

interface BenchmarkEngine : AutoCloseable {
    val id: String
    val label: String
    fun kernelLoad(config: BenchmarkConfig, callback: (Result<LoadedBenchmarkAnimation>) -> Unit): CancelHandle
    fun repeatedLoad(config: BenchmarkConfig, callback: (Result<LoadedBenchmarkAnimation>) -> Unit): CancelHandle
    fun clearCache()
    fun clearDiskCache() {}
    fun cachedBytes(): Long
    fun repeatCounters(): RepeatLoadCounters? = null
}

typealias ReadableBenchmarkEngine = SvgaNextBenchmarkEngine

class SvgaNextBenchmarkEngine(private val context: Context) : BenchmarkEngine {
    override val id = "svga-next"
    override val label = "SVGA-Next"
    private val loader = SvgaLoader(context)
    init {
        dev.svganext.player.SVGASoundManager.init()
        dev.svganext.player.SVGASoundManager.setVolume(0f)
        dev.svganext.player.SVGACache.onCreate(context)
    }

    override fun kernelLoad(config: BenchmarkConfig, callback: (Result<LoadedBenchmarkAnimation>) -> Unit): CancelHandle {
        val parser = SVGAParser(context)
        parser.setFrameSize(config.width, config.height)
        val completion = object : SVGAParser.ParseCompletion {
            override fun onComplete(videoItem: SVGAVideoEntity) = callback(Result.success(SvgaNextAnimation(videoItem) { videoItem.clear() }))
            override fun onError() = callback(Result.failure(IllegalStateException("SVGA-Next parse failed")))
            override fun onError(error: Exception) = callback(Result.failure(error))
        }
        return when (val source = config.source) {
            is BenchmarkSource.Asset -> {
                val cancel = parser.decodeFromAssetsCancellable(source.path, completion)
                CancelHandle { cancel() }
            }
            is BenchmarkSource.Network -> {
                val cancel = parser.decodeFromURL(URL(source.url), completion)
                CancelHandle { cancel?.invoke() }
            }
        }
    }

    // repeatedLoad benchmarks SvgaLoader's full-resolution single-entity cache sharing per SvgaSource,
    // whereas kernelLoad isolates raw SVGAParser decoding at the scenario's target frame size.
    override fun repeatedLoad(config: BenchmarkConfig, callback: (Result<LoadedBenchmarkAnimation>) -> Unit): CancelHandle {
        val runtimeSource = when (val s = config.source) {
            is BenchmarkSource.Asset -> SvgaSource.Asset(s.path)
            is BenchmarkSource.Network -> SvgaSource.Url(s.url)
        }
        return loader.load(SvgaRequest(runtimeSource)) { result ->
            callback(result.map { lease -> SvgaNextAnimation(lease.value, lease::close) })
        }
    }

    override fun clearCache() = loader.clearMemoryCache()
    override fun clearDiskCache() = dev.svganext.player.SVGACache.clearCache()
    override fun cachedBytes() = loader.stats().cachedBytes
    override fun repeatCounters() = loader.diagnostics().let { RepeatLoadCounters(it.requests, it.cacheHits) }
    override fun close() { loader.close(); dev.svganext.player.SVGASoundManager.release() }

    private class SvgaNextAnimation(private val video: SVGAVideoEntity, private val release: () -> Unit) : LoadedBenchmarkAnimation {
        private var closed = false
        override val estimatedBytes get() = video.estimatedMemoryBytes
        override val sourceFps get() = video.FPS
        override fun createPlayback(context: Context, recorder: DrawRecorder): BenchmarkPlayback {
            val player = object : SVGAImageView(context) {
                override fun onDraw(canvas: Canvas) {
                    val begin = SystemClock.elapsedRealtimeNanos()
                    super.onDraw(canvas)
                    recorder.recordDraw(SystemClock.elapsedRealtimeNanos() - begin)
                }
            }.apply { scaleType = ImageView.ScaleType.FIT_CENTER; loops = 0; setVideoItem(video) }
            return object : BenchmarkPlayback {
                override val view: View = player
                override fun start() = player.startAnimation()
                override fun close() { player.stopAnimation(false); player.setImageDrawable(null) }
            }
        }
        override fun close() { if (!closed) { closed = true; release() } }
    }
}

class OfficialBenchmarkEngine(private val context: Context, private val cacheRepeats: Boolean = false) : BenchmarkEngine {
    companion object {
        // Shared across old/new list engines: a recycled row or engine switch
        // cannot free an in-flight upstream parse's actual resource admission.
        const val SCROLL_MAX_ACTIVE = 2
        const val SCROLL_MAX_QUEUED = 32
        private val scrollAdmission = ScrollDecodeAdmission<LoadedBenchmarkAnimation>(SCROLL_MAX_ACTIVE, SCROLL_MAX_QUEUED)
        fun scrollAdmissionState() = "active=${scrollAdmission.active} queued=${scrollAdmission.queued} highWater=${scrollAdmission.highWaterActive}"
    }
    override val id = if (cacheRepeats) "official-cache" else "official"
    override val label = if (cacheRepeats) SampleI18n.t("官方 + 实体缓存", "Official + entity cache") else SampleI18n.t("官方 SVGAPlayer", "Official SVGAPlayer")
    private val cache = ByteSizedCache<String, LoadedBenchmarkAnimation>(32L * 1024 * 1024,
        { it.estimatedBytes.coerceAtLeast(1L) }) { it.close() }
    private var closed = false
    private var repeatRequests = 0L
    private var repeatHits = 0L
    init {
        OfficialDemoAudio.ensureMuted()
        dev.svganext.upstream.SVGACache.onCreate(context)
    }

    override fun kernelLoad(config: BenchmarkConfig, callback: (Result<LoadedBenchmarkAnimation>) -> Unit): CancelHandle =
        load(config, sampleSize = true, callback)

    private fun load(config: BenchmarkConfig, sampleSize: Boolean, callback: (Result<LoadedBenchmarkAnimation>) -> Unit): CancelHandle {
        val first = AtomicReference<OfficialVideo?>()
        val terminal = AtomicBoolean(false)
        val parser = OfficialParser(context)
        if (sampleSize) parser.setFrameSize(config.width, config.height)
        val completion = object : OfficialParser.ParseCompletion {
            override fun onComplete(videoItem: OfficialVideo) {
                // Observe at most one result without clearing a duplicate of the first entity.
                if (first.compareAndSet(null, videoItem)) {
                    if (terminal.compareAndSet(false, true)) callback(Result.success(OfficialAnimation(videoItem)))
                    else videoItem.clear()
                } else if (first.get() !== videoItem) videoItem.clear()
            }
            override fun onError() {
                if (terminal.compareAndSet(false, true)) callback(Result.failure(IllegalStateException("Official parse failed")))
            }
        }
        return when (val source = config.source) {
            is BenchmarkSource.Asset -> {
                parser.decodeFromAssets(source.path, completion)
                CancelHandle {}
            }
            is BenchmarkSource.Network -> {
                val cancel = parser.decodeFromURL(URL(source.url), completion)
                CancelHandle { cancel?.invoke() }
            }
        }
    }

    /** All repeat arms use ORIGINAL decode; kernel comparisons retain scenario sampling. */
    override fun repeatedLoad(config: BenchmarkConfig, callback: (Result<LoadedBenchmarkAnimation>) -> Unit): CancelHandle {
        repeatRequests++
        return if (!cacheRepeats) load(config, sampleSize = false, callback)
        else loadCached(config, callback, onHit = { repeatHits++ })
    }

    override fun repeatCounters() = RepeatLoadCounters(repeatRequests, repeatHits)

    /**
     * RecyclerView baseline: ORIGINAL resolution, unchanged upstream parser.
     * The host bounds decode admission to avoid its unbounded cached thread pool.
     * Cached hits bypass admission; misses use the same conservative cap in both
     * official arms. The separate sequential kernel/repeat benchmark is unchanged.
     */
    fun loadForScroll(config: BenchmarkConfig, callback: (Result<LoadedBenchmarkAnimation>) -> Unit): CancelHandle =
        if (cacheRepeats) loadCached(config, callback, forScroll = true) else loadScrollMiss(config, callback)

    private fun loadScrollMiss(config: BenchmarkConfig, callback: (Result<LoadedBenchmarkAnimation>) -> Unit): CancelHandle =
        scrollAdmission.submit({ done ->
            // Do not invoke the vendor cancel handle for running scroll misses:
            // its cancellation need not deliver a terminal callback.
            load(config, sampleSize = false, done)
        }, callback)

    private fun loadCached(config: BenchmarkConfig, callback: (Result<LoadedBenchmarkAnimation>) -> Unit,
                           forScroll: Boolean = false, onHit: () -> Unit = {}): CancelHandle {
        val cancelled = AtomicBoolean(false)
        val cacheKey = config.source.key
        cache.acquire(cacheKey)?.let { lease ->
            onHit()
            Handler(Looper.getMainLooper()).post {
                if (cancelled.get() || closed) lease.close()
                else callback(Result.success(CachedOfficialAnimation(lease)))
            }
            return CancelHandle { cancelled.set(true) }
        }
        // Same full-resolution reload policy and nominal byte budget as runtime.
        val deliver: (Result<LoadedBenchmarkAnimation>) -> Unit = { result ->
            if (cancelled.get() || closed) result.getOrNull()?.close()
            else callback(result.map { CachedOfficialAnimation(cache.putAndAcquire(cacheKey, it)) })
        }
        val handle = if (forScroll) loadScrollMiss(config, deliver) else load(config, sampleSize = false, deliver)
        return CancelHandle { cancelled.set(true); handle.cancel() }
    }
    override fun clearCache() { if (!closed) cache.clear() }
    override fun clearDiskCache() = dev.svganext.upstream.SVGACache.clearCache()
    override fun cachedBytes() = cache.stats().cachedBytes
    override fun close() {
        if (closed) return
        closed = true
        cache.close()
        // Upstream release() only clears its process-global callback map.
        // Pending parses may still need their callbacks; per-entity clear unloads samples.
    }

    private class CachedOfficialAnimation(private val lease: ResourceLease<LoadedBenchmarkAnimation>) : LoadedBenchmarkAnimation {
        override val estimatedBytes get() = lease.value.estimatedBytes
        override val sourceFps get() = lease.value.sourceFps
        override fun createPlayback(context: Context, recorder: DrawRecorder) = lease.value.createPlayback(context, recorder)
        override fun close() = lease.close()
    }

    private class OfficialAnimation(private val video: OfficialVideo) : LoadedBenchmarkAnimation {
        private var closed = false
        override val estimatedBytes get() = UpstreamBenchmarkAccess.estimatedMemoryBytes(video)
        override val sourceFps get() = video.FPS
        override fun createPlayback(context: Context, recorder: DrawRecorder): BenchmarkPlayback {
            val player = object : OfficialView(context) {
                override fun onDraw(canvas: Canvas) {
                    val begin = SystemClock.elapsedRealtimeNanos()
                    super.onDraw(canvas)
                    recorder.recordDraw(SystemClock.elapsedRealtimeNanos() - begin)
                }
            }.apply { scaleType = ImageView.ScaleType.FIT_CENTER; loops = 0; setVideoItem(video) }
            return object : BenchmarkPlayback {
                override val view: View = player
                override fun start() = player.startAnimation()
                override fun close() { player.stopAnimation(false); player.setImageDrawable(null) }
            }
        }
        override fun close() { if (!closed) { closed = true; video.clear() } }
    }
}
