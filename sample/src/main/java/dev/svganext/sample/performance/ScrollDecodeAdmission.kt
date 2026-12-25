// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample.performance

import dev.svganext.runtime.CancelHandle
import java.util.ArrayDeque

/**
 * Main-thread confined admission around the unmodified official parser.
 * A cancelled running asset parse is not interruptible: it must keep its slot
 * until the real terminal callback, then dispose its result without delivery.
 * Only queued requests are removed immediately. No speculative parallel work.
 */
internal class ScrollDecodeAdmission<T : AutoCloseable>(
    private val maxActive: Int,
    private val maxQueued: Int,
) {
    init { require(maxActive > 0 && maxQueued > 0) }

    private class Job<T>(
        val start: ((Result<T>) -> Unit) -> Unit,
        val deliver: (Result<T>) -> Unit,
        var running: Boolean = false,
        var cancelled: Boolean = false,
        var finished: Boolean = false,
    )

    private val queue = ArrayDeque<Job<T>>()
    var active: Int = 0
        private set
    val queued: Int get() = queue.size
    var highWaterActive: Int = 0
        private set
    private var draining = false

    fun submit(start: ((Result<T>) -> Unit) -> Unit, callback: (Result<T>) -> Unit): CancelHandle {
        if (queue.size >= maxQueued) {
            callback(Result.failure(IllegalStateException("Official scroll decode queue is full")))
            return CancelHandle {}
        }
        val job = Job(start, callback)
        queue.addLast(job)
        drain()
        return CancelHandle {
            if (!job.finished && !job.cancelled) {
                job.cancelled = true
                if (!job.running) queue.remove(job)
                // Never release a running slot on cancellation: raw upstream
                // asset decoding keeps working even after the row is recycled.
            }
        }
    }

    private fun drain() {
        if (draining) return
        draining = true
        try {
            while (active < maxActive && queue.isNotEmpty()) {
                val job = queue.removeFirst()
                if (job.cancelled) continue
                job.running = true
                active++
                highWaterActive = maxOf(active, highWaterActive)
                try {
                    job.start { result -> finish(job, result) }
                } catch (error: Exception) {
                    if (job.finished) throw error
                    finish(job, Result.failure(error))
                }
            }
        } finally { draining = false }
    }

    private fun finish(job: Job<T>, result: Result<T>) {
        check(job.running && !job.finished) { "Official parser must deliver one terminal result" }
        job.finished = true
        active--
        try {
            if (job.cancelled) result.getOrNull()?.close() else job.deliver(result)
        } finally { drain() }
    }
}
