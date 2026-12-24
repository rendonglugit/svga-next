// SPDX-License-Identifier: Apache-2.0
package dev.svganext.player

import java.io.IOException

/** Admission rejection is not evidence of corrupt disk data. */
internal class DecodeLimitException(message: String) : IOException(message)

/**
 * Shared, fail-fast accounting for library-owned in-flight encoded data and
 * decoded bitmap estimates. This is not a process, native or GPU heap cap.
 */
internal object DecodeBudget {
    private val lock = Any()
    private var reserved = 0L

    fun open(): Scope = Scope(SVGAParser.currentDecodeLimits())
    fun reservedBytes(): Long = synchronized(lock) { reserved }

    class Scope internal constructor(val limits: SvgaDecodeLimits) : AutoCloseable {
        private var bytes = 0L
        private var bitmapBytes = 0L
        private var refs = 1
        private var ownerClosed = false

        fun reserve(amount: Long) = synchronized(lock) {
            check(refs > 0)
            require(amount >= 0)
            // Observe decreases to the global budget too, without revoking existing reservations.
            val max = minOf(limits.maxInFlightBytes, SVGAParser.currentDecodeLimits().maxInFlightBytes)
            if (amount > max - reserved) throw DecodeLimitException("SVGA in-flight decode byte budget exceeded")
            reserved += amount
            bytes += amount
        }

        fun reserveBitmap(amount: Long) = synchronized(lock) {
            if (amount > limits.maxDecodedBitmapBytes - bitmapBytes) {
                throw DecodeLimitException("SVGA decoded bitmap byte budget exceeded")
            }
            reserve(amount)
            bitmapBytes += amount
        }

        /** An additional owner can keep a shared response charged while queued. */
        fun retain(): AutoCloseable {
            synchronized(lock) {
                check(refs > 0)
                refs++
            }
            val closed = java.util.concurrent.atomic.AtomicBoolean(false)
            return AutoCloseable { if (closed.compareAndSet(false, true)) release() }
        }

        private fun release() = synchronized(lock) {
            check(refs > 0)
            if (--refs == 0) {
                reserved -= bytes
                bytes = 0L
                bitmapBytes = 0L
            }
        }

        override fun close() {
            synchronized(lock) {
                if (ownerClosed) return
                ownerClosed = true
                release()
            }
        }
    }
}
