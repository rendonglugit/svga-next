// SPDX-License-Identifier: Apache-2.0
package com.opensource.svgaplayer

import android.content.ComponentCallbacks2
import android.util.Log
import dev.svganext.core.ByteSizedCache
import dev.svganext.core.CacheStats
import dev.svganext.core.ResourceLease

/**
 * Parsed entity identity; disk/source identity remains unchanged. Using a typed key
 * avoids collisions between arbitrary legacy strings and sampling variants.
 */
internal data class CompatCacheKey(val source: String, val width: Int = 0, val height: Int = 0)

/**
 * Legacy cache facade using the same byte/entry-bounded lease cache as runtime.
 * Large entries are delivered to callers but never retained outside the budget.
 */
class SVGAActivitiesCache private constructor() {
    companion object {
        const val TAG = "SVGAParser-Act-Cache"
        @JvmStatic
        val instance: SVGAActivitiesCache by lazy(mode = LazyThreadSafetyMode.SYNCHRONIZED) { SVGAActivitiesCache() }
        private const val DEFAULT_MAX_SIZE = 20 * 1024 * 1024
        @Volatile
        var mInitCacheSize: Boolean = false
            private set
    }

    private class Owner(val entity: SVGAVideoEntity)
    private val cache = ByteSizedCache<CompatCacheKey, Owner>(
        DEFAULT_MAX_SIZE.toLong(), { it.entity.estimatedCacheWeightBytes }, retainActive = false,
        dispose = { owner ->
            try { owner.entity.detachCache() }
            catch (error: Exception) { Log.e(TAG, "Failed to release cached SVGA resources", error) }
        },
    ).apply { setMaxEntries(128) }

    fun setMaxSize(size: Int) {
        require(size >= 0)
        mInitCacheSize = true
        cache.resize(size.toLong())
    }

    fun stats(): CacheStats = cache.stats()

    /** If over the budget, the entity remains owned by the raw caller. */
    fun put(key: String, entity: SVGAVideoEntity) = put(CompatCacheKey(key), entity)

    internal fun put(key: CompatCacheKey, entity: SVGAVideoEntity) {
        entity.attachCache()
        val owner = Owner(entity)
        val lease = try { cache.putIfFitsAndAcquire(key, owner) }
        catch (error: Exception) { entity.detachCache(retire = false); throw error }
        if (lease == null) entity.detachCache(retire = false) else lease.close()
    }

    /**
     * Legacy string access prefers the unsampled variant, then the most recently
     * accessed sampled variant if no original is cached. The parser never uses
     * this fallback: it always looks up the exact requested sampling key.
     */
    private fun acquireLegacy(key: String): ResourceLease<Owner>? {
        val original = CompatCacheKey(key)
        cache.acquire(original)?.let { return it }
        for (variant in cache.keysSnapshot().asReversed()) {
            if (variant.source == key && variant != original) {
                cache.acquire(variant)?.let { return it }
            }
        }
        return null
    }

    /** Explicit lease for callers retaining a cache hit asynchronously. */
    fun acquire(key: String): ResourceLease<SVGAVideoEntity>? {
        val cacheLease = acquireLegacy(key) ?: return null
        return try {
            val entity = cacheLease.value.entity
            if (entity.isReleased) null else try { entity.retain() } catch (_: IllegalStateException) { null }
        } finally { cacheLease.close() }
    }

    // Keep the historical raw accessor for immediate use. For asynchronous
    // ownership use acquire(), or the parser's pinned delivery.
    fun get(key: String): SVGAVideoEntity? {
        val lease = acquireLegacy(key) ?: return null
        return try { lease.value.entity.takeUnless { it.isReleased } }
        finally { lease.close() }
    }

    // The parser acquires the raw delivery pin while checking its flight map.
    // Retire the temporary cache pin OUTSIDE that outer lock: a concurrent
    // removal could have made it the final cache lease.
    internal class DeliveryLookup(val entity: SVGAVideoEntity?, private val cachePin: AutoCloseable) : AutoCloseable {
        override fun close() = cachePin.close()
    }

    internal fun beginDelivery(key: CompatCacheKey): DeliveryLookup? {
        val lease = cache.acquire(key) ?: return null
        val entity = lease.value.entity
        val pinned = if (entity.isReleased) null else try { entity.also { it.beginDelivery() } } catch (_: IllegalStateException) { null }
        return DeliveryLookup(pinned, lease)
    }

    /** Remove every cached sampling variant of the legacy source key. */
    fun remove(cacheKey: String) {
        cache.keysSnapshot().filter { it.source == cacheKey }.forEach(cache::remove)
    }
    fun clear() = cache.clear()

    // Compatibility shims. There is no unbudgeted large-resource slot now.
    fun clearBigEntity() = Unit
    fun isBigEntity(entity: SVGAVideoEntity?): Boolean = false
    fun isBigEntity(key: String?): Boolean = false

    fun trimCache(level: Int) {
        val size = cache.stats().maxBytes
        when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> cache.trimToSize(size * 8 / 10)
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> cache.trimToSize(size * 7 / 10)
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> cache.trimToSize(size * 3 / 10)
            else -> clear()
        }
    }
}
