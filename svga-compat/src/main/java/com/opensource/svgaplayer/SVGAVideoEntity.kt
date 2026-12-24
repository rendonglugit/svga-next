// SPDX-License-Identifier: Apache-2.0
package com.opensource.svgaplayer

import dev.svganext.core.ResourceLease
import dev.svganext.player.proto.MovieEntity
import org.json.JSONObject
import java.io.File
import java.util.Collections
import java.util.WeakHashMap

/**
 * Drop-in replacement for com.opensource.svgaplayer.SVGAVideoEntity.
 *
 * Inherits all performance features of dev.svganext.player.SVGAVideoEntity,
 * and adds Safe-Clear protection and reference-based immediate resource disposal:
 * - If an entity is currently bound to any active SVGAImageView or cached in
 *   [SVGAActivitiesCache], calls to [clear] are safely intercepted to prevent black
 *   screens or blank frames on concurrent views.
 * - When the last registered view/cache/client ownership is released, native
 *   resources are cleared; reclamation of Java/native process memory depends on
 *   the platform. A detached View may retain its drawable if configured to do so.
 */
open class SVGAVideoEntity : dev.svganext.player.SVGAVideoEntity {

    var safeClearEnabled: Boolean = true

    private val ownershipLock = Any()
    private var cacheOwners = 0
    private var clientOwners = 0
    private var retiring = false
    internal val isCachedInPool: Boolean get() = synchronized(ownershipLock) { cacheOwners > 0 }
    private val activeViews = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())

    constructor(source: dev.svganext.player.SVGAVideoEntity) : super(source)
    constructor(json: JSONObject, cacheDir: File) : super(json, cacheDir)
    constructor(json: JSONObject, cacheDir: File, frameWidth: Int, frameHeight: Int) : super(json, cacheDir, frameWidth, frameHeight)
    constructor(entity: MovieEntity, cacheDir: File) : super(entity, cacheDir)
    constructor(entity: MovieEntity, cacheDir: File, frameWidth: Int, frameHeight: Int) : super(entity, cacheDir, frameWidth, frameHeight)

    private fun checkAvailable() {
        check(!retiring && !isReleased) { "Cannot acquire a released SVGA entity" }
    }

    // The retirement decision and every acquisition use the same lock. Native
    // release runs after leaving it; once retiring, no new owner can attach.
    private fun retireIfUnused(): Boolean {
        if (retiring || isReleased || cacheOwners != 0 || clientOwners != 0 || activeViews.isNotEmpty()) return false
        retiring = true
        return true
    }

    internal fun attachView(view: Any) = synchronized(ownershipLock) {
        checkAvailable()
        activeViews.add(view)
        Unit
    }

    internal fun detachView(view: Any) {
        val dispose = synchronized(ownershipLock) {
            activeViews.remove(view) && retireIfUnused()
        }
        if (dispose) super.clear()
    }

    internal fun attachCache() = synchronized(ownershipLock) {
        checkAvailable()
        cacheOwners++
    }

    internal fun detachCache(retire: Boolean = true) {
        val dispose = synchronized(ownershipLock) {
            check(cacheOwners > 0)
            cacheOwners--
            retire && retireIfUnused()
        }
        if (dispose) super.clear()
    }

    /** Explicit ownership for legacy clients that keep an entity beyond the callback. */
    fun retain(): ResourceLease<SVGAVideoEntity> {
        synchronized(ownershipLock) {
            checkAvailable()
            clientOwners++
        }
        return ResourceLease.own(this) { it.releaseClient(retire = true) }
    }

    // A parser handoff temporarily pins the raw entity through all callbacks.
    // If the cache has been evicted, a successful raw handoff transfers
    // responsibility to that caller; it must clear or bind the entity.
    internal fun beginDelivery() = synchronized(ownershipLock) {
        checkAvailable()
        clientOwners++
    }

    internal fun finishDelivery(delivered: Boolean) = releaseClient(retire = !delivered)

    private fun releaseClient(retire: Boolean) {
        val dispose = synchronized(ownershipLock) {
            check(clientOwners > 0)
            clientOwners--
            retire && retireIfUnused()
        }
        if (dispose) super.clear()
    }

    val isBoundToActiveView: Boolean
        get() = synchronized(ownershipLock) { activeViews.isNotEmpty() }

    override fun clearAudioList() {
        super.clearAudioList()
    }

    fun clearCallback() {
        releaseCallbackReferences()
    }

    override fun clear() {
        val dispose = synchronized(ownershipLock) {
            if (retiring || isReleased) false
            else if (safeClearEnabled) retireIfUnused()
            else { retiring = true; true }
        }
        if (dispose) super.clear()
    }
}
