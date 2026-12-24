// SPDX-License-Identifier: Apache-2.0
package dev.svganext.runtime

import android.os.Looper
import android.content.ComponentCallbacks2
import dev.svganext.core.ResourceLease
import dev.svganext.player.SVGAVideoEntity
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class SvgaLoaderTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var decoder: FakeVideoDecoder
    private lateinit var loader: SvgaLoader
    private val disposed = mutableListOf<SVGAVideoEntity>()
    private val leases = mutableListOf<ResourceLease<SVGAVideoEntity>>()
    private val request = SvgaRequest(SvgaSource.Asset("demo.svga"))

    @Before fun setUp() {
        decoder = FakeVideoDecoder()
        loader = SvgaLoader(context, SvgaConfig(4096), decoder) {
            disposed.add(it)
            it.clear()
        }
    }

    @After fun tearDown() {
        leases.forEach { it.close() }
        loader.close()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun scheduledIdleScanDisposesIdleButNotActiveVideo() {
        val main = shadowOf(Looper.getMainLooper())
        val other = request.copy(source = SvgaSource.Asset("other.svga"))
        val idleVideo = emptyVideo(context)
        val activeVideo = emptyVideo(context)
        loader.load(request) { leases.add(it.getOrThrow()) }
        decoder.calls[0].succeed(idleVideo)
        main.idle()
        leases.single().close()
        loader.load(other) { leases.add(it.getOrThrow()) }
        decoder.calls[1].succeed(activeVideo)
        main.idle()
        main.idleFor(59_999, TimeUnit.MILLISECONDS)
        assertTrue(disposed.isEmpty())
        main.idleFor(1, TimeUnit.MILLISECONDS)
        assertEquals(listOf(idleVideo), disposed)
        assertSame(activeVideo, leases.last().value)
        loader.load(request) { leases.add(it.getOrThrow()) }
        assertEquals(3, decoder.calls.size)
        loader.close()
        main.idleFor(120, TimeUnit.SECONDS)
        assertEquals(listOf(idleVideo), disposed)
    }

    @Test fun identicalRequestsShareDecodeButEachReceiveOwnership() {
        repeat(2) {
            loader.load(request) { result ->
                assertSame(Looper.getMainLooper(), Looper.myLooper())
                leases.add(result.getOrThrow())
            }
        }
        assertEquals(1, decoder.calls.size)
        val video = emptyVideo(context)
        decoder.calls.single().succeed(video)
        assertTrue(leases.isEmpty())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, leases.size)
        assertNotSame(leases[0], leases[1])
        assertSame(video, leases[0].value)
        assertSame(video, leases[1].value)
        loader.close()
        assertTrue(disposed.isEmpty())
        leases[0].close()
        assertTrue(disposed.isEmpty())
        leases[1].close()
        assertEquals(listOf(video), disposed)
    }

    @Test fun burstCoalescesRepeatedSourcesAndReleasesCancelledSubscribers() {
        val all = (0 until 100).map { i ->
            loader.load(SvgaRequest(SvgaSource.Asset("gift-${i % 10}.svga"))) {
                leases.add(it.getOrThrow())
            }
        }
        assertEquals(10, decoder.calls.size)
        // Cancel one of every two rounds, preserving a waiter for all ten keys.
        all.forEachIndexed { i, handle -> if ((i / 10) % 2 == 0) handle.cancel() }
        decoder.calls.forEach { it.succeed(emptyVideo(context)) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(50, leases.size)
        loader.clearMemoryCache()
        assertEquals(10, loader.liveResourceStats().entityCount)
        leases.forEach { it.close() }
        assertEquals(0, loader.liveResourceStats().entityCount)
        assertEquals(10, disposed.size)
    }

    @Test fun differentSamplingTiersDoNotShareAnEntityButSameTierDoes() {
        loader.load(request) { leases.add(it.getOrThrow()) }
        val small = request.copy(decodeTier = SvgaDecodeTier.SMALL)
        repeat(2) { loader.load(small) { leases.add(it.getOrThrow()) } }
        assertEquals(listOf(request, small), decoder.calls.map { it.request })
        val full = emptyVideo(context)
        val sampled = emptyVideo(context)
        decoder.calls[0].succeed(full)
        decoder.calls[1].succeed(sampled)
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(full, leases[0].value)
        assertSame(sampled, leases[1].value)
        assertSame(sampled, leases[2].value)
    }

    @Test fun differentSourcesAreNotCoalesced() {
        loader.load(request) { leases.add(it.getOrThrow()) }
        loader.load(SvgaRequest(SvgaSource.Asset("other.svga"))) { leases.add(it.getOrThrow()) }
        assertEquals(2, decoder.calls.size)
    }

    @Test fun liveResourceStatsIncludeEvictedClientUntilClose() {
        val video = emptyVideo(context)
        loader.load(request) { leases.add(it.getOrThrow()) }
        decoder.calls.single().succeed(video)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, loader.liveResourceStats().entityCount)
        assertTrue(loader.liveResourceStats().estimatedBytes > 1L)
        loader.clearMemoryCache()
        assertEquals(0, loader.stats().entryCount)
        assertEquals(1, loader.liveResourceStats().entityCount)
        leases.single().close()
        assertEquals(0, loader.liveResourceStats().entityCount)
    }

    @Test fun cancellationAfterQueueingSuccessReleasesUndeliveredLease() {
        var called = false
        val handle = loader.load(request) { called = true }
        val video = emptyVideo(context)
        decoder.calls.single().succeed(video)
        handle.cancel()
        loader.clearMemoryCache()
        assertEquals(listOf(video), disposed)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(called)
    }

    @Test fun lastSubscriberCancellationDisposesAnUnavoidableLateDecode() {
        var called = false
        val handle = loader.load(request) { called = true }
        handle.cancel()
        val call = decoder.calls.single()
        assertEquals(1, call.cancelCount)
        val video = emptyVideo(context)
        call.succeed(video)
        assertEquals(listOf(video), disposed)
        assertEquals(0, loader.stats().entryCount)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(called)
    }

    @Test fun oneSubscriberCannotCancelAnotherSubscriber() {
        val first = loader.load(request) { fail("cancelled callback delivered") }
        loader.load(request) { leases.add(it.getOrThrow()) }
        first.cancel()
        assertEquals(0, decoder.calls.single().cancelCount)
        val video = emptyVideo(context)
        decoder.calls.single().succeed(video)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, leases.size)
        assertSame(video, leases.single().value)
    }

    @Test fun cacheHitIsAsynchronousAndCreatesANewLease() {
        loader.load(request) { leases.add(it.getOrThrow()) }
        val video = emptyVideo(context)
        decoder.calls.single().succeed(video)
        shadowOf(Looper.getMainLooper()).idle()
        val previous = leases.single()
        previous.close()
        loader.load(request) { leases.add(it.getOrThrow()) }
        assertEquals(1, leases.size)
        assertEquals(1, decoder.calls.size)
        shadowOf(Looper.getMainLooper()).idle()
        assertNotSame(previous, leases.last())
        assertSame(video, leases.last().value)
    }

    @Test fun closeSuppressesAlreadyQueuedDelivery() {
        var called = false
        loader.load(request) { called = true }
        val video = emptyVideo(context)
        decoder.calls.single().succeed(video)
        loader.close()
        assertEquals(listOf(video), disposed)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(called)
    }

    @Test fun loadingAfterCloseReportsFailureOnMainThread() {
        loader.close()
        var error: Throwable? = null
        loader.load(request) { error = it.exceptionOrNull() }
        assertNull(error)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(error is IllegalStateException)
        assertTrue(decoder.calls.isEmpty())
    }

    @Test fun duplicateSuccessDoesNotDisposeTheFirstCachedVideo() {
        loader.load(request) { leases.add(it.getOrThrow()) }
        val video = emptyVideo(context)
        val call = decoder.calls.single()
        call.succeed(video)
        call.succeed(video)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, leases.size)
        assertTrue(disposed.isEmpty())
        val unexpected = emptyVideo(context)
        call.succeed(unexpected)
        assertEquals(listOf(unexpected), disposed)
        assertSame(video, leases.single().value)
    }

    @Test fun synchronousDecoderCompletionStillProducesOneDeferredCallback() {
        loader.close()
        val video = emptyVideo(context)
        val immediate = VideoDecoder { _, complete ->
            complete(Result.success(video))
            CancelHandle { }
        }
        loader = SvgaLoader(context, SvgaConfig(0), immediate) { disposed.add(it); it.clear() }
        loader.load(request) { leases.add(it.getOrThrow()) }
        assertTrue(leases.isEmpty())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, leases.size)
        assertEquals(0, loader.stats().entryCount)
        assertSame(video, leases.single().value)
    }

    @Test fun anEvictionCleanupFailureCannotInvalidateTheIncomingCachedVideo() {
        loader.close()
        val previous = emptyVideo(context)
        val attempts = mutableListOf<SVGAVideoEntity>()
        loader = SvgaLoader(context, SvgaConfig(previous.estimatedCacheWeightBytes * 2), decoder) { video ->
            attempts.add(video)
            if (video === previous) throw IllegalStateException("Simulated platform cleanup failure")
            video.clear()
        }
        loader.load(request) { leases.add(it.getOrThrow()) }
        decoder.calls[0].succeed(previous)
        shadowOf(Looper.getMainLooper()).idle()
        leases[0].close()
        val nextRequest = request.copy(source = SvgaSource.Asset("next.svga"))
        loader.load(nextRequest) { leases.add(it.getOrThrow()) }
        val incoming = emptyVideo(context)
        decoder.calls[1].succeed(incoming)
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(incoming, leases.last().value)
        // Both fit while incoming is active; the 50% idle budget evicts
        // the older entity once the incoming lease becomes idle.
        assertTrue(attempts.isEmpty())
        leases.last().close()
        assertEquals(listOf(previous), attempts)
        loader.load(nextRequest) { leases.add(it.getOrThrow()) }
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(incoming, leases.last().value)
        assertEquals(2, decoder.calls.size)
        loader.close()
        leases.last().close()
        assertEquals(listOf(previous, incoming), attempts)
    }

    @Test fun blockingEvictionDoesNotHoldLoaderMonitorOrHideCommittedFlight() {
        loader.close()
        val previous = emptyVideo(context)
        val active = emptyVideo(context)
        val incoming = emptyVideo(context)
        val enteredDisposal = CountDownLatch(1)
        val releaseDisposal = CountDownLatch(1)
        val disposals = java.util.concurrent.ConcurrentLinkedQueue<SVGAVideoEntity>()
        loader = SvgaLoader(context, SvgaConfig(previous.estimatedCacheWeightBytes * 2), decoder) { video ->
            disposals.add(video)
            if (video === previous) {
                enteredDisposal.countDown()
                check(releaseDisposal.await(10, TimeUnit.SECONDS))
            }
            video.clear()
        }
        val main = shadowOf(Looper.getMainLooper())
        loader.load(request) { leases.add(it.getOrThrow()) }
        decoder.calls[0].succeed(previous)
        main.idle()
        leases.single().close()
        loader.load(request.copy(source = SvgaSource.Asset("active.svga"))) {
            leases.add(it.getOrThrow())
        }
        decoder.calls[1].succeed(active)
        main.idle()
        val next = request.copy(source = SvgaSource.Asset("incoming.svga"))
        val original = loader.load(next) { fail("The cancelled delivery must be suppressed") }
        val workers = Executors.newFixedThreadPool(2)
        try {
            val completing = workers.submit { decoder.calls[2].succeed(incoming) }
            assertTrue(enteredDisposal.await(5, TimeUnit.SECONDS))
            // The completion thread is now stuck inside a simulated native
            // disposer. Cache-hit lookup, diagnostics and cancellation must
            // all finish without waiting for that disposer.
            val probe = workers.submit {
                assertEquals(0, loader.diagnostics().activeFlights)
                loader.load(next) { leases.add(it.getOrThrow()) }
                original.cancel()
            }
            probe.get(2, TimeUnit.SECONDS)
            assertFalse(previous.isReleased)
            main.idle()
            assertEquals(3, decoder.calls.size)
            assertSame(incoming, leases.last().value)
            assertEquals(1L, loader.diagnostics().cacheHits)
            assertEquals(1L, loader.diagnostics().cancelledRequests)
            assertEquals(listOf(previous), disposals.toList())
            releaseDisposal.countDown()
            completing.get(5, TimeUnit.SECONDS)
            assertTrue(previous.isReleased)
            assertFalse(incoming.isReleased)
        } finally {
            releaseDisposal.countDown()
            workers.shutdownNow()
        }
    }

    @Test fun closeCompletesAllCancellationAndCacheCleanupWhenDecoderCancelThrows() {
        loader.close()
        val cached = emptyVideo(context)
        val first = SvgaRequest(SvgaSource.Asset("first-throw.svga"))
        val second = SvgaRequest(SvgaSource.Asset("second-throw.svga"))
        val pendingCompletions = mutableMapOf<SvgaRequest, (Result<SVGAVideoEntity>) -> Unit>()
        val cancellationAttempts = mutableSetOf<SvgaRequest>()
        val failure = IllegalStateException("decoder cancellation failed")
        val custom = VideoDecoder { selected, complete ->
            if (selected == request) complete(Result.success(cached))
            else pendingCompletions[selected] = complete
            CancelHandle {
                cancellationAttempts += selected
                if (selected == first) throw failure
            }
        }
        loader = SvgaLoader(context, SvgaConfig(4096), custom) {
            disposed.add(it)
            it.clear()
        }
        loader.load(request) { it.getOrThrow().close() }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, loader.stats().entryCount)
        loader.load(first) { fail("closed waiter was delivered") }
        loader.load(second) { fail("closed waiter was delivered") }

        try {
            loader.close()
            fail("Cancellation fault was swallowed")
        } catch (caught: IllegalStateException) {
            assertSame(failure, caught)
        }
        assertEquals(setOf(first, second), cancellationAttempts)
        assertEquals(0, loader.stats().entryCount)
        assertEquals(0, loader.diagnostics().pendingCallbacks)
        assertEquals(0, loader.diagnostics().activeFlights)
        assertEquals(listOf(cached), disposed)
        // Transport cancellation is best effort; even late successful values
        // after a throwing cancellation still belong to the closed loader.
        val late = emptyVideo(context)
        pendingCompletions.getValue(first)(Result.success(late))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(cached, late), disposed)
        loader.close() // idempotent after exception
    }

    @Test fun failedCallbackPostingDoesNotStrandOtherWaiterLeases() {
        loader.close()
        val failedPosts = AtomicInteger()
        val failure = AssertionError("posting failed after enqueue")
        loader = SvgaLoader(context, SvgaConfig(0), decoder, postDelivery = { handler, runnable ->
            val posted = handler.post(runnable)
            if (failedPosts.getAndIncrement() == 0) throw failure
            posted
        }, dispose = { video ->
            disposed.add(video)
            video.clear()
        })
        loader.load(request) { fail("failed handoff must not reach observer") }
        loader.load(request) { leases.add(it.getOrThrow()) }
        val video = emptyVideo(context)
        try {
            decoder.calls.single().succeed(video)
            fail("fatal posting fault was swallowed")
        } catch (caught: AssertionError) {
            assertSame(failure, caught)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, leases.size)
        assertSame(video, leases.single().value)
        assertEquals(0, loader.diagnostics().pendingCallbacks)
        assertEquals(1L, loader.diagnostics().cancelledRequests)
        assertFalse(video.isReleased)
        leases.single().close()
        assertEquals(listOf(video), disposed)
        assertTrue(video.isReleased)
    }

    @Test fun cacheMaintenanceAfterCloseIsHarmless() {
        loader.close()
        loader.clearMemoryCache()
        loader.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        loader.onLowMemory()
        assertEquals(0, loader.stats().entryCount)
    }

    @Test fun closeAlsoSuppressesAQueuedSourceIdentityFailure() {
        val broken = object : File("broken.svga") {
            override fun getCanonicalPath(): String = throw IOException("Identity unavailable")
        }
        var called = false
        loader.load(SvgaRequest(SvgaSource.File(broken))) { called = true }
        loader.close()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(called)
        assertTrue(decoder.calls.isEmpty())
    }

    @Test fun concurrentCancellationAndDecodeCompletionDisposeExactlyOnce() {
        loader.close()
        val cleanup = AtomicInteger()
        loader = SvgaLoader(context, SvgaConfig(0), decoder) { cleanup.incrementAndGet(); it.clear() }
        val workers = Executors.newFixedThreadPool(2)
        try {
            repeat(16) { index ->
                var called = false
                val handle = loader.load(request.copy(source = SvgaSource.Asset("race-$index.svga"))) { called = true }
                val call = decoder.calls.last()
                val video = emptyVideo(context)
                val ready = CountDownLatch(2)
                val release = CountDownLatch(1)
                val cancel = workers.submit {
                    ready.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    handle.cancel()
                }
                val complete = workers.submit {
                    ready.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    call.succeed(video)
                }
                assertTrue(ready.await(5, TimeUnit.SECONDS))
                release.countDown()
                cancel.get(5, TimeUnit.SECONDS)
                complete.get(5, TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
                assertFalse(called)
                assertEquals(index + 1, cleanup.get())
            }
        } finally {
            workers.shutdownNow()
        }
    }

    @Test fun moderateTrimCannotOverflowALongCacheBudget() {
        loader.close()
        loader = SvgaLoader(context, SvgaConfig(Long.MAX_VALUE), decoder)
        loader.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE)
        assertEquals(Long.MAX_VALUE, loader.stats().maxBytes)
        assertEquals(0L, loader.stats().cachedBytes)
    }
    @Test fun foregroundPromotesMatchingQueuedPrefetchAndOtherSpeculationWaits() {
        val main = shadowOf(Looper.getMainLooper())
        val other = request.copy(source = SvgaSource.Asset("other.svga"))
        var prepared = 0
        loader.prefetch(request) { it.getOrThrow(); prepared++ }
        loader.prefetch(other) { it.getOrThrow(); prepared++ }
        assertTrue(decoder.calls.isEmpty())
        assertEquals(2, loader.diagnostics().queuedPrefetchFlights)

        loader.load(other) { leases.add(it.getOrThrow()) }
        assertEquals(listOf(other), decoder.calls.map { it.request })
        main.idle()
        assertEquals(1, decoder.calls.size)
        val video = emptyVideo(context)
        decoder.calls.single().succeed(video)
        main.idle()
        assertEquals(1, prepared)
        assertSame(video, leases.single().value)
        assertEquals(listOf(other, request), decoder.calls.map { it.request })
        assertEquals(1, loader.diagnostics().activeFlights)

        // Once speculation is running, foreground can bypass the queue without
        // tearing down prepared work or starting a duplicate exact-key flight.
        loader.load(request) { leases.add(it.getOrThrow()) }
        val third = request.copy(source = SvgaSource.Asset("third.svga"))
        loader.load(third) { leases.add(it.getOrThrow()) }
        assertEquals(listOf(other, request, third), decoder.calls.map { it.request })
        decoder.calls[1].succeed(emptyVideo(context))
        decoder.calls[2].succeed(emptyVideo(context))
        main.idle()
        assertEquals(2, prepared)
        val diag = loader.diagnostics()
        assertEquals(5L, diag.requests)
        assertEquals(2L, diag.prefetchRequests)
        assertEquals(2L, diag.coalescedRequests)
        assertEquals(3L, diag.startedDecodes)
        assertEquals(5L, diag.deliveredSuccesses)
        assertEquals(0, diag.activeFlights)
        assertEquals(0, diag.pendingCallbacks)
        assertNotNull(diag.meanReadyLatencyMs)
        assertNotNull(diag.maxReadyLatencyMs)
    }

    @Test fun prefetchQueueIsBoundedAndCancellationReleasesSlots() {
        val main = shadowOf(Looper.getMainLooper())
        var rejected: Throwable? = null
        val handles = (0..15).map { number ->
            loader.prefetch(request.copy(source = SvgaSource.Asset("queued-$number.svga"))) {
                fail("Unexpected speculative callback")
            }
        }
        loader.prefetch(request) { rejected = it.exceptionOrNull() }
        assertEquals(16, loader.diagnostics().queuedPrefetchFlights)
        assertEquals(1L, loader.diagnostics().rejectedPrefetchRequests)
        handles.forEach { it.cancel() }
        main.idle()
        assertTrue(rejected is java.util.concurrent.RejectedExecutionException)
        assertEquals(16L, loader.diagnostics().cancelledRequests)
        assertTrue(decoder.calls.isEmpty())
        assertEquals(0, loader.diagnostics().queuedPrefetchFlights)
        loader.prefetch(request) { it.getOrThrow() }
        main.idle()
        assertEquals(1, decoder.calls.size)
        val video = emptyVideo(context)
        decoder.calls.single().succeed(video)
        main.idle()
        loader.load(request) { leases.add(it.getOrThrow()) }
        main.idle()
        assertSame(video, leases.single().value)
        assertEquals(1L, loader.diagnostics().cacheHits)
        assertEquals(1, decoder.calls.size)
    }

    @Test fun closeAndRejectedDecodeSuppressSpeculationAndKeepDiagnosticsAccurate() {
        val main = shadowOf(Looper.getMainLooper())
        val other = request.copy(source = SvgaSource.Asset("other.svga"))
        var failure: Throwable? = null
        loader.load(request) { failure = it.exceptionOrNull() }
        loader.prefetch(other) { fail("No speculative delivery after close") }
        decoder.calls.single().complete(Result.failure(SvgaDecodeException(request.source,
            java.util.concurrent.RejectedExecutionException("test full decode queue"))))
        main.idle()
        assertTrue(failure is SvgaDecodeException)
        assertEquals(1L, loader.diagnostics().rejectedDecodes)
        assertEquals(1L, loader.diagnostics().deliveredFailures)
        assertNull(loader.diagnostics().meanReadyLatencyMs)
        loader.close()
        val late = emptyVideo(context)
        decoder.calls.last().succeed(late)
        main.idle()
        assertTrue(late.isReleased)
        assertEquals(0, loader.diagnostics().activeFlights)
    }

}
