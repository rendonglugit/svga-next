// SPDX-License-Identifier: Apache-2.0
package dev.svganext.runtime

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.svganext.core.ByteSizedCache
import dev.svganext.core.CacheStats
import dev.svganext.core.ResourceLease
import dev.svganext.player.SVGAVideoEntity

/**
 * Loads prepared animations with byte-sized caching and in-flight request sharing.
 *
 * Each successful callback receives its own lease and must close it after detaching
 * the drawable. Cache eviction and loader close never revoke delivered leases.
 * The cache budget measures cache ownership, not total native or leased memory.
 */
data class LiveResourceStats(val entityCount: Int, val estimatedBytes: Long)

/** Process-local, per-loader counters. Ready latency measures request-to-successful
 * main-thread callback delivery, not first rendered frame or GPU performance. */
data class SvgaLoadDiagnostics(
    val requests: Long,
    val prefetchRequests: Long,
    val cacheHits: Long,
    val coalescedRequests: Long,
    val startedDecodes: Long,
    val deliveredSuccesses: Long,
    val deliveredFailures: Long,
    val cancelledRequests: Long,
    val rejectedPrefetchRequests: Long,
    val rejectedDecodes: Long,
    val activeFlights: Int,
    val queuedPrefetchFlights: Int,
    val pendingCallbacks: Int,
    val meanReadyLatencyMs: Double?,
    val maxReadyLatencyMs: Long?,
)

class SvgaLoader internal constructor(
    context: Context,
    config: SvgaConfig,
    private val decoder: VideoDecoder,
    private val postDelivery: (Handler, Runnable) -> Boolean,
    private val dispose: (SVGAVideoEntity) -> Unit,
) : AutoCloseable, ComponentCallbacks2 {
    internal constructor(
        context: Context,
        config: SvgaConfig,
        decoder: VideoDecoder,
        dispose: (SVGAVideoEntity) -> Unit = { it.clear() },
    ) : this(context, config, decoder, { handler, task -> handler.post(task) }, dispose)

    constructor(context: Context, config: SvgaConfig = SvgaConfig()) :
        this(context, config, ParserVideoDecoder(context))

    private val application = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var closed = false
    private val flights = LinkedHashMap<String, Flight>()
    private var prefetchScheduled = false
    private val prefetchDrain = Runnable { drainPrefetch() }
    private var requests = 0L
    private var prefetchRequests = 0L
    private var cacheHits = 0L
    private var coalescedRequests = 0L
    private var startedDecodes = 0L
    private var deliveredSuccesses = 0L
    private var deliveredFailures = 0L
    private var cancelledRequests = 0L
    private var rejectedPrefetchRequests = 0L
    private var rejectedDecodes = 0L
    private var totalReadyLatencyMs = 0.0
    private var maxReadyLatencyMs = 0L
    private val pending = HashSet<Waiter>()
    private val liveResources = java.util.IdentityHashMap<SVGAVideoEntity, Long>()
    private var scanScheduled = false
    private val idleScan = Runnable { scanIdle() }
    private val cache = ByteSizedCache<String, SVGAVideoEntity>(
        config.memoryCacheBytes,
        { it.estimatedCacheWeightBytes },
        retainActive = true,
        maxIdleBytes = config.memoryCacheBytes - config.memoryCacheBytes / 2,
        clockMillis = SystemClock::elapsedRealtime,
        onIdle = ::scheduleIdleScan,
        dispose = ::releaseVideo,
    )

    private fun scheduleIdleScan() = synchronized(lock) {
        if (!closed && !scanScheduled) scanScheduled = handler.postDelayed(idleScan, 60_000L)
    }

    private fun scanIdle() {
        synchronized(lock) {
            scanScheduled = false
            if (closed) return
        }
        if (cache.expireIdle(60_000L)) scheduleIdleScan()
    }

    init {
        cache.setMaxEntries(128)
        application.registerComponentCallbacks(this)
    }

    /** Callback delivery always occurs on the main Looper, including a cache hit or failure. */
    fun load(request: SvgaRequest, callback: (Result<ResourceLease<SVGAVideoEntity>>) -> Unit): CancelHandle =
        loadInternal(request, foreground = true, callback = callback)

    /**
     * Speculatively prepare an entity using the shared memory cache and exact request
     * key. Does not bind a View or transfer a client lease. Success means preparation
     * completed; oversized or subsequently evicted entities are not guaranteed cached.
     * At most 16 distinct speculative flights queue and only one can start while
     * there is no active foreground flight. Foreground loads bypass this queue,
     * promoting an exact queued match instead of decoding twice. An already
     * running decode is not preempted.
     */
    @JvmOverloads
    fun prefetch(request: SvgaRequest, callback: (Result<Unit>) -> Unit = {}): CancelHandle =
        loadInternal(request, foreground = false) { result ->
            callback(result.map { it.close() })
        }

    private fun loadInternal(
        request: SvgaRequest,
        foreground: Boolean,
        callback: (Result<ResourceLease<SVGAVideoEntity>>) -> Unit,
    ): CancelHandle {
        val waiter = Waiter(callback)
        val accepted = synchronized(lock) {
            requests++
            if (!foreground) prefetchRequests++
            if (closed) false
            else {
                pending.add(waiter)
                true
            }
        }
        if (!accepted) {
            waiter.enqueue(Result.failure(IllegalStateException("SvgaLoader is closed")))
            return waiter
        }
        val key = try {
            request.cacheKey
        } catch (error: Exception) {
            waiter.enqueue(Result.failure(error))
            return waiter
        }
        var start: Flight? = null
        var ready: Result<ResourceLease<SVGAVideoEntity>>? = null
        synchronized(lock) {
            if (closed) {
                ready = Result.failure(IllegalStateException("SvgaLoader is closed"))
            } else {
                val cached = cache.acquire(key)
                if (cached != null) {
                    cacheHits++
                    ready = Result.success(cached)
                } else {
                    val existing = flights[key]
                    if (existing == null && !foreground && flights.values.count { !it.started } >= 16) {
                        rejectedPrefetchRequests++
                        ready = Result.failure(java.util.concurrent.RejectedExecutionException("SVGA prefetch queue full"))
                    } else {
                        val flight = existing ?: Flight(key, request).also { flights[key] = it }
                        if (existing != null) coalescedRequests++
                        if (foreground && !flight.started) {
                            flight.started = true
                            start = flight
                        }
                        flight.waiters.add(waiter)
                        waiter.flight = flight
                        schedulePrefetchLocked()
                    }
                }
            }
        }
        ready?.let(waiter::enqueue)
        start?.let(::startDecode)
        return waiter
    }

    // Always called under [lock]. Defer speculation one Looper turn so visible
    // binds in the current layout pass can claim priority first.
    private fun schedulePrefetchLocked() {
        if (!closed && !prefetchScheduled && flights.values.none { it.started } && flights.isNotEmpty()) {
            prefetchScheduled = handler.post(prefetchDrain)
        }
    }

    private fun drainPrefetch() {
        val next = synchronized(lock) {
            prefetchScheduled = false
            if (closed || flights.values.any { it.started }) return
            flights.values.firstOrNull()?.also { it.started = true }
        }
        next?.let(::startDecode)
    }

    private fun startDecode(flight: Flight) {
        synchronized(lock) {
            if (closed || flight.abandoned) return
            startedDecodes++
        }
        val cancel = try {
            decoder.decode(flight.request) { complete(flight, it) }
        } catch (error: Exception) {
            complete(flight, Result.failure(error))
            return
        }
        val cancelNow = synchronized(lock) {
            if (closed || flight.abandoned) true
            else {
                if (!flight.completed) flight.cancelDecode = cancel
                false
            }
        }
        if (cancelNow) cancel.cancel()
    }

    private fun complete(flight: Flight, decoded: Result<SVGAVideoEntity>) {
        val deliveries = ArrayList<Pair<Waiter, Result<ResourceLease<SVGAVideoEntity>>>>()
        var discard: SVGAVideoEntity? = null
        var insertion: ByteSizedCache.DeferredInsertion<SVGAVideoEntity>? = null
        val abandonedDeliveries = ArrayList<ResourceLease<SVGAVideoEntity>>()
        synchronized(lock) {
            if (flight.completed) {
                // A duplicate callback must not clear the already shared first value.
                discard = decoded.getOrNull()?.takeUnless { it === flight.completedValue }
            } else {
                flight.completed = true
                flight.completedValue = decoded.getOrNull()
                if (closed || flight.abandoned || flights[flight.key] !== flight) {
                    discard = decoded.getOrNull()
                } else {
                    flights.remove(flight.key)
                    val failure = decoded.exceptionOrNull()
                    if (failure != null && hasQueueRejection(failure)) rejectedDecodes++
                    val listeners = flight.waiters.toList()
                    flight.waiters.clear()
                    listeners.forEach { it.flight = null }
                    decoded.fold(
                        onSuccess = { entity ->
                            try {
                                liveResources[entity] = entity.estimatedCacheWeightBytes
                                // Publish and pin before removing this synchronization
                                // boundary. Retired owners and the temporary client
                                // must be closed only after releasing the loader lock.
                                val committed = cache.putAndAcquireDeferred(flight.key, entity)
                                insertion = committed
                                listeners.forEach { deliveries.add(it to Result.success(committed.lease.fork())) }
                            } catch (error: Exception) {
                                // Validation failure leaves raw ownership with us.
                                // Once committed, the lease/cache owns the value.
                                if (insertion == null) discard = entity
                                deliveries.forEach { it.second.getOrNull()?.let(abandonedDeliveries::add) }
                                deliveries.clear()
                                listeners.forEach { deliveries.add(it to Result.failure(error)) }
                            }
                        },
                        onFailure = { error -> listeners.forEach { deliveries.add(it to Result.failure(error)) } },
                    )
                }
            }
        }
        // Queue results before retirement: a slow disposer must not delay
        // incoming callbacks or hide the new cache entry from other callers.
        val failures = CleanupFailures()
        deliveries.forEach { (waiter, result) ->
            // enqueue takes responsibility for the supplied lease even when
            // posting fails. A failed waiter must not strand other forks.
            failures.attempt { waiter.enqueue(result) }
        }
        failures.attempt { synchronized(lock) { schedulePrefetchLocked() } }
        failures.attempt { discard?.let(::releaseVideo) }
        abandonedDeliveries.forEach { lease -> failures.attempt { lease.close() } }
        failures.attempt { insertion?.close() }
        failures.attempt { insertion?.lease?.close() }
        failures.rethrow()
    }

    /** Finish every independent cleanup, then preserve the first failure. */
    private class CleanupFailures {
        private var first: Throwable? = null
        inline fun attempt(action: () -> Unit) {
            try { action() } catch (error: Throwable) { record(error) }
        }
        fun record(error: Throwable) {
            val before = first
            if (before == null) first = error
            else if (before !== error) {
                // Do not bury a fatal VM/renderer failure beneath an ordinary
                // cleanup exception; otherwise retain the original failure.
                if (before is Exception && error !is Exception) {
                    error.addSuppressed(before)
                    first = error
                } else before.addSuppressed(error)
            }
        }
        fun rethrow() { first?.let { throw it } }
    }

    // A platform cleanup failure cannot invalidate the new owner committed by
    // the cache. Entity.clear itself releases its Java state in a finally block.
    private fun releaseVideo(entity: SVGAVideoEntity) {
        synchronized(lock) { liveResources.remove(entity) }
        try {
            dispose(entity)
        } catch (error: Exception) {
            Log.e("SvgaLoader", "Failed to release SVGA playback resources", error)
        }
    }

    // Memory callbacks and explicit cache maintenance can race close(). Do
    // not hold the loader lock through cache disposal. A closed loader already
    // relinquished cache ownership, so a concurrent late trim/clear is harmless.
    private inline fun maintainCache(action: () -> Unit) {
        synchronized(lock) { if (closed) return }
        try { action() }
        catch (error: IllegalStateException) {
            if (synchronized(lock) { !closed }) throw error
        }
    }

    fun clearMemoryCache() = maintainCache { cache.clear() }

    /** Trimming relinquishes cache ownership; currently displayed animations keep their leases. */
    fun trimMemory(level: Int) = maintainCache {
        val budget = cache.stats().maxBytes
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> cache.clear()
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> cache.clear()
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> cache.trimToSize(budget / 2)
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> cache.trimToSize(budget - budget / 4)
            else -> Unit
        }
    }

    fun stats(): CacheStats = cache.stats()

    private fun hasQueueRejection(failure: Throwable): Boolean {
        var cause: Throwable? = failure
        repeat(16) {
            if (cause is java.util.concurrent.RejectedExecutionException) return true
            cause = cause?.cause ?: return false
        }
        return false
    }

    /** No identifiers, per-request history, network submission or external telemetry. */
    fun diagnostics(): SvgaLoadDiagnostics = synchronized(lock) {
        SvgaLoadDiagnostics(
            requests, prefetchRequests, cacheHits, coalescedRequests, startedDecodes,
            deliveredSuccesses, deliveredFailures, cancelledRequests,
            rejectedPrefetchRequests, rejectedDecodes,
            flights.values.count { it.started }, flights.values.count { !it.started }, pending.size,
            if (deliveredSuccesses == 0L) null else totalReadyLatencyMs / deliveredSuccesses,
            if (deliveredSuccesses == 0L) null else maxReadyLatencyMs,
        )
    }

    /** Prepared entities still owned by cache or clients, including evicted-but-leased entities.
     * This is an estimate, not a process memory or GPU measurement. */
    fun liveResourceStats(): LiveResourceStats = synchronized(lock) {
        LiveResourceStats(liveResources.size, liveResources.values.sum())
    }

    override fun onTrimMemory(level: Int) = trimMemory(level)
    override fun onLowMemory() = clearMemoryCache()
    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    /** Cancels pending delivery, drops cache ownership and unregisters memory callbacks. */
    override fun close() {
        val requests: List<Waiter>
        synchronized(lock) {
            if (closed) return
            closed = true
            requests = pending.toList()
        }
        val failures = CleanupFailures()
        failures.attempt { handler.removeCallbacks(idleScan) }
        failures.attempt { handler.removeCallbacks(prefetchDrain) }
        requests.forEach { waiter -> failures.attempt { waiter.cancel() } }
        failures.attempt { application.unregisterComponentCallbacks(this) }
        failures.attempt { cache.close() }
        failures.rethrow()
    }

    private class Flight(val key: String, val request: SvgaRequest) {
        val waiters = LinkedHashSet<Waiter>()
        var cancelDecode: CancelHandle? = null
        var started = false
        var completed = false
        var completedValue: SVGAVideoEntity? = null
        var abandoned = false
    }

    private inner class Waiter(callback: (Result<ResourceLease<SVGAVideoEntity>>) -> Unit) : CancelHandle {
        var flight: Flight? = null // Accessed only under loader lock.
        private val stateLock = Any()
        private val requestedAt = SystemClock.elapsedRealtime()
        private var observer: ((Result<ResourceLease<SVGAVideoEntity>>) -> Unit)? = callback
        private var cancelled = false
        private var delivered = false
        private var queued: Result<ResourceLease<SVGAVideoEntity>>? = null

        fun enqueue(result: Result<ResourceLease<SVGAVideoEntity>>) {
            val rejected = synchronized(stateLock) {
                if (cancelled || delivered || queued != null) true
                else {
                    queued = result
                    false
                }
            }
            if (rejected) {
                result.getOrNull()?.close()
                return
            }
            val task = Runnable {
                var listener: ((Result<ResourceLease<SVGAVideoEntity>>) -> Unit)? = null
                val delivery = synchronized(stateLock) {
                    if (cancelled) null
                    else queued?.also {
                        queued = null
                        delivered = true
                        listener = observer
                        observer = null
                    }
                } ?: return@Runnable
                synchronized(lock) {
                    pending.remove(this)
                    if (delivery.isSuccess) {
                        deliveredSuccesses++
                        val elapsed = (SystemClock.elapsedRealtime() - requestedAt).coerceAtLeast(0)
                        totalReadyLatencyMs += elapsed.toDouble()
                        maxReadyLatencyMs = maxOf(maxReadyLatencyMs, elapsed)
                    } else deliveredFailures++
                }
                try {
                    checkNotNull(listener)(delivery)
                } catch (error: Throwable) {
                    val failures = CleanupFailures()
                    failures.record(error)
                    failures.attempt { delivery.getOrNull()?.close() }
                    failures.rethrow()
                }
            }
            val posted = try { postDelivery(handler, task) }
            catch (error: Throwable) {
                // A failed post never transfers ownership to the observer.
                // Cancel atomically so even a poster that queued before
                // throwing cannot deliver a reclaimed result.
                val failures = CleanupFailures()
                failures.record(error)
                failures.attempt { cancel() }
                failures.rethrow()
                false // rethrow above always exits.
            }
            if (!posted) cancel()
        }

        override fun cancel() {
            val release: Result<ResourceLease<SVGAVideoEntity>>?
            synchronized(stateLock) {
                if (cancelled || delivered) return
                cancelled = true
                observer = null
                release = queued
                queued = null
            }
            var cancelDecoder: CancelHandle? = null
            synchronized(lock) {
                pending.remove(this)
                cancelledRequests++
                flight?.let { job ->
                    job.waiters.remove(this)
                    if (!job.completed && job.waiters.isEmpty()) {
                        job.abandoned = true
                        if (flights[job.key] === job) flights.remove(job.key)
                        cancelDecoder = job.cancelDecode
                    }
                }
                flight = null
            }
            val failures = CleanupFailures()
            failures.attempt { synchronized(lock) { schedulePrefetchLocked() } }
            failures.attempt { release?.getOrNull()?.close() }
            failures.attempt { cancelDecoder?.cancel() }
            failures.rethrow()
        }
    }
}
