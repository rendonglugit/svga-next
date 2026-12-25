// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample.performance

import org.junit.Assert.*
import org.junit.Test

class ScrollDecodeAdmissionTest {
    private class Resource : AutoCloseable {
        var closes = 0
        override fun close() { closes++ }
    }

    @Test fun cancelledRunningWorkKeepsAdmissionUntilActualCallback() {
        val limiter = ScrollDecodeAdmission<Resource>(2, 3)
        val started = mutableListOf<Int>()
        val callbacks = mutableMapOf<Int, (Result<Resource>) -> Unit>()
        val delivered = mutableListOf<Int>()
        fun submit(id: Int) = limiter.submit({ done -> started += id; callbacks[id] = done }, { result ->
            assertTrue(result.isSuccess)
            delivered += id
            result.getOrThrow().close()
        })
        val first = submit(1)
        submit(2)
        val obsolete = submit(3)
        submit(4)
        submit(5)
        assertEquals(listOf(1, 2), started)
        first.cancel()
        obsolete.cancel()
        assertEquals(2, limiter.active)
        assertEquals(2, limiter.queued)
        val stale = Resource()
        callbacks.getValue(1)(Result.success(stale))
        assertEquals(1, stale.closes)
        assertFalse(1 in delivered)
        assertEquals(listOf(1, 2, 4), started)
        callbacks.getValue(2)(Result.success(Resource()))
        assertEquals(listOf(1, 2, 4, 5), started)
        callbacks.getValue(4)(Result.success(Resource()))
        callbacks.getValue(5)(Result.success(Resource()))
        assertEquals(listOf(2, 4, 5), delivered)
        assertEquals(0, limiter.active)
        assertEquals(0, limiter.queued)
        assertEquals(2, limiter.highWaterActive)
    }

    @Test fun queueIsBoundedAndSynchronousTerminalDoesNotStrandSlot() {
        val limiter = ScrollDecodeAdmission<Resource>(1, 1)
        lateinit var done: (Result<Resource>) -> Unit
        limiter.submit({ done = it }, { it.getOrThrow().close() })
        val queued = limiter.submit({ error("cancelled before start") }, { fail() })
        var rejected = false
        limiter.submit({ fail() }, { rejected = it.isFailure })
        assertTrue(rejected)
        queued.cancel()
        var completed = false
        limiter.submit({ it(Result.success(Resource())) }, { completed = true; it.getOrThrow().close() })
        done(Result.success(Resource()))
        assertTrue(completed)
        assertEquals(0, limiter.active)
        assertEquals(0, limiter.queued)
    }

    @Test fun thrownStartAndFailedCallbackReleaseSlot() {
        val limiter = ScrollDecodeAdmission<Resource>(1, 1)
        var failed = 0
        limiter.submit({ throw IllegalArgumentException("start failed") }, { if (it.isFailure) failed++ })
        limiter.submit({ it(Result.failure(IllegalStateException("parse failed"))) }, { if (it.isFailure) failed++ })
        assertEquals(2, failed)
        assertEquals(0, limiter.active)
        assertEquals(0, limiter.queued)
    }
}
