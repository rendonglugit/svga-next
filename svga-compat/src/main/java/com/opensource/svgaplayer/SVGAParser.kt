// SPDX-License-Identifier: Apache-2.0
package com.opensource.svgaplayer

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import dev.svganext.player.SVGAParser as CoreParser
import java.io.File
import java.io.InputStream
import java.net.URL
import java.util.concurrent.ThreadPoolExecutor

/**
 * Drop-in replacement for com.opensource.svgaplayer.SVGAParser.
 *
 * Delegates decoding to dev.svganext.player.SVGAParser with integrated in-memory
 * caching via [SVGAActivitiesCache] to avoid duplicate parsing of recurring assets,
 * while retaining exact upstream callback signatures and error dispatching.
 */
class SVGAParser(context: Context?) {
    private val settingsLock = Any()
    private var application = context?.applicationContext
    private var frameWidth = 0
    private var frameHeight = 0
    private var downloader = CoreParser.FileDownloader()

    init {
        SVGACache.onCreate(context)
    }

    // Capture all parser settings before checking the entity cache or joining a
    // flight. A concurrent setFrameSize must not make the actual decoder use a
    // different size than the cache key. Construct a CoreParser only on misses
    // and give it those captured dimensions for the lifetime of that request.
    private class RequestSettings(
        val application: Context?,
        val width: Int,
        val height: Int,
        val downloader: CoreParser.FileDownloader,
        val noCache: Boolean,
    ) {
        val defaultDownloader = downloader.javaClass == CoreParser.FileDownloader::class.java
        fun key(source: String) = CompatCacheKey(source, width, height)
        fun parser() = CoreParser(application).apply {
            setFrameSize(width, height)
            fileDownloader = if (defaultDownloader) {
                CoreParser.FileDownloader().also { it.noCache = this@RequestSettings.noCache }
            } else downloader
        }
    }

    private fun requestSettings(): RequestSettings = synchronized(settingsLock) {
        RequestSettings(application, frameWidth, frameHeight, downloader, downloader.noCache)
    }

    interface ParseCompletion {
        fun onComplete(videoItem: SVGAVideoEntity)
        fun onError() {}
        fun onError(error: Exception) { onError() }
        fun onError(error: Exception, alias: String) { onError(error) }
    }

    interface PlayCallback {
        fun onPlay(file: List<File>)
    }

    open class FileDownloader : CoreParser.FileDownloader()

    var fileDownloader: CoreParser.FileDownloader
        get() = synchronized(settingsLock) { downloader }
        set(value) { synchronized(settingsLock) { downloader = value } }

    fun init(context: Context) {
        val app = context.applicationContext
        SVGACache.onCreate(app)
        synchronized(settingsLock) { application = app }
    }

    fun setFrameSize(frameWidth: Int, frameHeight: Int) {
        synchronized(settingsLock) {
            // The core decoder only samples when both dimensions are positive;
            // collapse all disabled sampling settings to the original identity.
            val enabled = frameWidth > 0 && frameHeight > 0
            this.frameWidth = if (enabled) frameWidth else 0
            this.frameHeight = if (enabled) frameHeight else 0
        }
    }

    @JvmOverloads
    fun decodeFromAssets(
        name: String,
        callback: ParseCompletion?,
        playCallback: PlayCallback? = null,
        alias: String? = null,
        needCache: Boolean = true,
    ) {
        val cacheKey = SVGACache.buildCacheKey("assets://$name")
        val settings = requestSettings()
        loadCached(settings.key(cacheKey), callback, playCallback, alias, needCache) { completion, play ->
            settings.parser().decodeFromAssetsCancellable(name, completion, play)
        }
    }

    @JvmOverloads
    fun decodeFromURL(
        url: URL,
        callback: ParseCompletion?,
        playCallback: PlayCallback? = null,
        alias: String? = null,
        needCache: Boolean = true,
    ): (() -> Unit)? {
        val cacheKey = SVGACache.buildCacheKey(url)
        // Custom downloaders may serve different bytes for the same URL.
        val settings = requestSettings()
        val share = needCache && settings.defaultDownloader && !settings.noCache
        return loadCached(settings.key(cacheKey), callback, playCallback, alias, share) { completion, play ->
            settings.parser().decodeFromURL(url, completion, play)
        }
    }

    @JvmOverloads
    fun decodeFromFile(
        file: File,
        callback: ParseCompletion?,
        playCallback: PlayCallback? = null,
        alias: String? = null,
        needCache: Boolean = true,
    ) {
        val cacheKey = SVGACache.buildCacheKey("file:${runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)}:${file.length()}:${file.lastModified()}")
        val settings = requestSettings()
        loadCached(settings.key(cacheKey), callback, playCallback, alias, needCache) { completion, play ->
            settings.parser().decodeFromFileCancellable(file, completion, play)
        }
    }

    @JvmOverloads
    fun decodeFromInputStream(
        inputStream: InputStream,
        cacheKey: String,
        callback: ParseCompletion?,
        closeInputStream: Boolean = false,
        playCallback: PlayCallback? = null,
        alias: String? = null,
        needCache: Boolean = true,
        frequence: Int = 0,
    ) {
        val settings = requestSettings()
        loadCached(settings.key(cacheKey), callback, playCallback, alias, needCache, onSkipped = {
            if (closeInputStream) try { inputStream.close() } catch (_: Exception) {}
        }) { completion, play ->
            settings.parser().decodeFromInputStream(inputStream, cacheKey, completion, closeInputStream, play, alias)
            null
        }
    }

    @JvmOverloads
    fun decodeFromSVGAFileCacheKey(
        cacheKey: String,
        callback: ParseCompletion?,
        playCallback: PlayCallback? = null,
        alias: String? = null,
        needCache: Boolean = true,
    ) {
        val settings = requestSettings()
        loadCached(settings.key(cacheKey), callback, playCallback, alias, needCache) { completion, play ->
            settings.parser().decodeFromSVGAFileCacheKey(cacheKey, completion, play, alias)
            null
        }
    }

    private class Subscriber(val callback: ParseCompletion, val alias: String?) {
        val cancelled = AtomicBoolean(false)
    }

    private class Flight {
        val subscribers = ArrayList<Subscriber>()
        var cancel: (() -> Unit)? = null
        var completed = false
        var completedValue: dev.svganext.player.SVGAVideoEntity? = null
    }

    /**
     * Pin cached entities until the main-thread callback completes. Coalesce
     * ordinary cacheable requests across parser instances. Calls with a custom
     * downloader, needCache=false, or PlayCallback intentionally decode separately.
     */
    private fun loadCached(
        key: CompatCacheKey,
        callback: ParseCompletion?,
        playCallback: PlayCallback?,
        alias: String?,
        needCache: Boolean,
        onSkipped: () -> Unit = {},
        start: (CoreParser.ParseCompletion?, CoreParser.PlayCallback?) -> (() -> Unit)?,
    ): (() -> Unit)? {
        val share = callback != null && needCache && key.source.isNotEmpty() && playCallback == null
        if (!share || callback == null) {
            val completion = callback?.let { listener ->
                object : CoreParser.ParseCompletion {
                    override fun onComplete(videoItem: dev.svganext.player.SVGAVideoEntity) {
                        listener.onComplete(if (videoItem is SVGAVideoEntity) videoItem else SVGAVideoEntity(videoItem))
                    }
                    override fun onError() = listener.onError()
                    override fun onError(error: Exception) = listener.onError(error, alias ?: "")
                }
            }
            return start(completion, wrapPlayCallback(playCallback))
        }

        val subscriber = Subscriber(callback, alias)
        val cache = SVGAActivitiesCache.instance
        var lookup: SVGAActivitiesCache.DeliveryLookup? = null
        var first = false
        val flight = synchronized(flights) {
            lookup = cache.beginDelivery(key)
            if (lookup?.entity != null) null
            else {
                val selected = flights[key] ?: Flight().also { flights[key] = it; first = true }
                selected.subscribers.add(subscriber)
                selected
            }
        }
        val hit = lookup?.entity
        lookup?.close()
        hit?.let { entity ->
            onSkipped()
            // The pin has one terminal owner: cancellation or the posted callback.
            val claimed = AtomicBoolean(false)
            val posted = Handler(Looper.getMainLooper()).post {
                if (claimed.compareAndSet(false, true)) {
                    try { callback.onComplete(entity) }
                    finally { entity.finishDelivery(delivered = true) }
                }
            }
            if (!posted && claimed.compareAndSet(false, true)) entity.finishDelivery(delivered = false)
            return { if (claimed.compareAndSet(false, true)) entity.finishDelivery(delivered = false) }
        }

        val selected = checkNotNull(flight)
        val cancelSubscriber: () -> Unit = {
            subscriber.cancelled.set(true)
            val cancel = synchronized(flights) {
                selected.subscribers.remove(subscriber)
                if (flights[key] === selected && selected.subscribers.isEmpty() && !selected.completed) {
                    flights.remove(key)
                    selected.cancel
                } else null
            }
            cancel?.invoke()
            Unit
        }
        if (!first) {
            onSkipped()
            return cancelSubscriber
        }

        val completion = object : CoreParser.ParseCompletion {
            override fun onComplete(videoItem: dev.svganext.player.SVGAVideoEntity) {
                val accepted = synchronized(flights) {
                    if (selected.completed) {
                        // A duplicate completion must not clear the first shared value.
                        if (selected.completedValue === videoItem) return
                        false
                    } else {
                        selected.completed = true
                        selected.completedValue = videoItem
                        flights[key] === selected
                    }
                }
                if (!accepted) { videoItem.clear(); return }
                val entity = if (videoItem is SVGAVideoEntity) videoItem else SVGAVideoEntity(videoItem)
                entity.beginDelivery()
                var delivered = false
                try {
                    try { cache.put(key, entity) }
                    catch (error: Exception) { Log.e("SVGAParser-Compat", "Cache insert failed; delivering uncached entity", error) }
                    val listeners = synchronized(flights) {
                        if (flights[key] === selected) flights.remove(key)
                        selected.subscribers.toList().also { selected.subscribers.clear() }
                    }
                    for (listener in listeners) {
                        if (listener.cancelled.get()) continue
                        delivered = true
                        try { listener.callback.onComplete(entity) }
                        catch (error: Exception) { Log.e("SVGAParser-Compat", "Playback callback failed", error) }
                    }
                } finally {
                    entity.finishDelivery(delivered)
                }
            }
            override fun onError() = fail(null)
            override fun onError(error: Exception) = fail(error)
            private fun fail(error: Exception?) {
                val listeners = synchronized(flights) {
                    if (selected.completed) return
                    selected.completed = true
                    if (flights[key] === selected) flights.remove(key)
                    selected.subscribers.toList().also { selected.subscribers.clear() }
                }
                for (listener in listeners) {
                    if (listener.cancelled.get()) continue
                    try {
                        if (error == null) listener.callback.onError()
                        else listener.callback.onError(error, listener.alias ?: "")
                    } catch (failure: Exception) { Log.e("SVGAParser-Compat", "Playback callback failed", failure) }
                }
            }
        }
        try {
            val cancel = start(completion, null)
            val abandoned = synchronized(flights) {
                if (flights[key] === selected && !selected.completed) selected.cancel = cancel
                flights[key] !== selected && !selected.completed
            }
            if (abandoned) cancel?.invoke()
        } catch (error: Exception) {
            Handler(Looper.getMainLooper()).post { completion.onError(error) }
        }
        return cancelSubscriber
    }

    private fun wrapPlayCallback(callback: PlayCallback?): CoreParser.PlayCallback? {
        if (callback == null) return null
        return object : CoreParser.PlayCallback {
            override fun onPlay(file: List<File>) {
                callback.onPlay(file)
            }
        }
    }

    companion object {
        private val flights = HashMap<CompatCacheKey, Flight>()
        private var mShareParser = SVGAParser(null)

        @JvmStatic
        fun shareParser(): SVGAParser = mShareParser

        @JvmStatic
        fun setThreadPoolExecutor(executor: ThreadPoolExecutor) {
            CoreParser.setThreadPoolExecutor(executor)
        }
    }
}
