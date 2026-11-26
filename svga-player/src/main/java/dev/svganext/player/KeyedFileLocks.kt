// SPDX-License-Identifier: Apache-2.0
package dev.svganext.player

import java.util.concurrent.locks.ReentrantReadWriteLock

/** Serializes writes to one cache target without retaining keys after the last caller. */
internal class KeyedFileLocks {
    private class Slot(var users: Int = 0, val lock: ReentrantReadWriteLock = ReentrantReadWriteLock())
    private val slots = HashMap<String, Slot>()

    fun <T> withLock(key: String, block: () -> T): T = withAccess(key, true, block)

    fun <T> read(key: String, block: () -> T): T = withAccess(key, false, block)

    /** Runs [block] under an exclusive lock only when [key] currently has no active readers or writers. */
    fun tryWithLockIfIdle(key: String, block: () -> Unit): Boolean {
        val slot = synchronized(slots) {
            if (slots.containsKey(key)) return false
            Slot(users = 1).also { slots[key] = it }
        }
        val access = slot.lock.writeLock()
        return runWithSlot(key, slot, access) {
            block()
            true
        }
    }

    private fun <T> withAccess(key: String, write: Boolean, block: () -> T): T {
        val slot = synchronized(slots) { slots.getOrPut(key) { Slot() }.also { it.users++ } }
        val access = if (write) slot.lock.writeLock() else slot.lock.readLock()
        return runWithSlot(key, slot, access, block)
    }

    private inline fun <T> runWithSlot(
        key: String,
        slot: Slot,
        access: java.util.concurrent.locks.Lock,
        block: () -> T,
    ): T {
        var locked = false
        return try {
            access.lock()
            locked = true
            block()
        } finally {
            if (locked) access.unlock()
            synchronized(slots) {
                if (--slot.users == 0) slots.remove(key)
            }
        }
    }
}
