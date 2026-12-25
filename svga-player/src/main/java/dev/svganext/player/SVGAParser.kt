package dev.svganext.player

import android.content.Context
import android.net.http.HttpResponseCache
import android.os.Handler
import android.os.Looper
import dev.svganext.player.proto.MovieEntity
import dev.svganext.player.utils.log.LogUtils
import org.json.JSONObject
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.Inflater
import java.util.zip.ZipInputStream

/**
 * Created by PonyCui 16/6/18.
 */
internal val fileLocks = KeyedFileLocks()

data class SvgaDecodeLimits @JvmOverloads constructor(
    val maxInputBytes: Int = 32 * 1024 * 1024,
    val maxInflatedBytes: Int = 128 * 1024 * 1024,
    val maxZipEntries: Int = 4096,
    val maxBitmapPixels: Long = 32L * 1024 * 1024,
    val maxDecodedBitmapBytes: Long = 96L * 1024 * 1024,
    val maxInFlightBytes: Long = 256L * 1024 * 1024,
) {
    init {
        require(maxInputBytes > 0 && maxInflatedBytes > 0 && maxZipEntries > 0 &&
            maxBitmapPixels > 0 && maxDecodedBitmapBytes > 0 && maxInFlightBytes > 0)
    }
}

internal fun readBounded(input: InputStream, maxBytes: Int, cancelled: () -> Boolean = { false }): ByteArray =
    DecodeBudget.open().use { budget -> readBounded(input, maxBytes, cancelled, budget) }

internal fun readBounded(input: InputStream, maxBytes: Int, cancelled: () -> Boolean = { false }, budget: DecodeBudget.Scope): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        if (cancelled()) throw java.util.concurrent.CancellationException("SVGA request cancelled")
        val count = input.read(buffer)
        if (count < 0) break
        if (count == 0) continue
        writeBounded(output, buffer, count, maxBytes, budget)
    }
    return output.toByteArray()
}

private fun writeBounded(output: ByteArrayOutputStream, buffer: ByteArray, count: Int, maximum: Int, budget: DecodeBudget.Scope) {
    if (count > maximum - output.size()) throw DecodeLimitException("SVGA exceeds byte limit ($maximum)")
    // Account for growing backing arrays and the final copy conservatively.
    budget.reserve(count.toLong() * 3)
    output.write(buffer, 0, count)
}

class SVGAParser(context: Context?) {
    private var mContext = context?.applicationContext
    private val frameLock = Any()

    init {
        SVGACache.onCreate(context)
    }

    @Volatile
    private var mFrameWidth: Int = 0

    @Volatile
    private var mFrameHeight: Int = 0

    interface ParseCompletion {
        fun onComplete(videoItem: SVGAVideoEntity)
        fun onError()
        fun onError(error: Exception) { onError() }
    }

    interface PlayCallback{
        fun onPlay(file: List<File>)
    }

    open class FileDownloader {

        var noCache = false

        open fun resume(url: URL, complete: (inputStream: InputStream) -> Unit, failure: (e: Exception) -> Unit): () -> Unit {
            val cancelled = AtomicBoolean(false)
            val connection = AtomicReference<HttpURLConnection?>()
            val callbackLock = Any()
            fun disconnect(value: HttpURLConnection?) {
                try { value?.disconnect() } catch (e: Exception) { LogUtils.error(TAG, e) }
            }
            val cancelBlock = {
                synchronized(callbackLock) { cancelled.set(true) }
                disconnect(connection.getAndSet(null))
            }
            networkExecutor().execute {
                var activeConnection: HttpURLConnection? = null
                try {
                    if (cancelled.get()) return@execute
                    require(url.protocol == "http" || url.protocol == "https") {
                        "SVGA downloads support HTTP(S) only"
                    }
                    if (HttpResponseCache.getInstalled() == null && !noCache) {
                        LogUtils.warn(TAG, "HttpResponseCache is not installed; URL downloads are not cached")
                    }
                    val opened = url.openConnection() as? HttpURLConnection
                        ?: throw IOException("URL did not provide an HTTP connection")
                    activeConnection = opened
                    connection.set(opened)
                    if (cancelled.get()) return@execute
                    opened.connectTimeout = 20_000
                    opened.readTimeout = 20_000
                    opened.requestMethod = "GET"
                    opened.setRequestProperty("Connection", "close")
                    opened.connect()
                    opened.inputStream.use { input ->
                        DecodeBudget.open().use { budget ->
                            val bytes = readBounded(input, budget.limits.maxInputBytes, cancelled::get, budget)
                            synchronized(callbackLock) {
                                if (!cancelled.get()) BudgetedDownloadStream(DownloadPayload(bytes, budget)).use(complete)
                            }
                        }
                    }
                } catch (e: Exception) {
                    synchronized(callbackLock) {
                        if (!cancelled.get()) failure(e)
                    }
                } catch (oom: OutOfMemoryError) {
                    synchronized(callbackLock) {
                        if (!cancelled.get()) failure(IOException("SVGA download allocation failed", oom))
                    }
                } finally {
                    connection.compareAndSet(activeConnection, null)
                    disconnect(activeConnection)
                }
            }
            return cancelBlock
        }
    }

    private class DownloadPayload(val bytes: ByteArray, val budget: DecodeBudget.Scope)
    private class BudgetedDownloadStream(val payload: DownloadPayload) : ByteArrayInputStream(payload.bytes)

    private class DownloadFlight {
        val listeners = LinkedHashMap<Any, (Result<DownloadPayload>) -> Unit>()
        var cancel: (() -> Unit)? = null
        var abandoned = false
    }

    private class DownloadKey(val backend: Any, val noCache: Boolean, val url: String) {
        override fun equals(other: Any?): Boolean = other is DownloadKey &&
            backend === other.backend && noCache == other.noCache && url == other.url
        override fun hashCode(): Int = 31 * (31 * System.identityHashCode(backend) + noCache.hashCode()) + url.hashCode()
    }

    private fun downloadShared(url: URL, complete: (DownloadPayload) -> Unit, failure: (Exception) -> Unit): () -> Unit {
        val downloader = fileDownloader
        val backend = if (downloader.javaClass == FileDownloader::class.java) FileDownloader::class.java else downloader
        val key = DownloadKey(backend, downloader.noCache, url.toExternalForm())
        val token = Any()
        val cancelled = AtomicBoolean(false)
        val (flight, start) = synchronized(downloads) {
            val existing = downloads[key]
            val selected = existing ?: DownloadFlight().also { downloads[key] = it }
            selected.listeners[token] = { result ->
                if (!cancelled.get()) result.fold(
                    { payload -> try { complete(payload) } catch (e: Exception) { failure(e) } },
                    { error -> failure(error as Exception) }
                )
            }
            selected to (existing == null)
        }
        fun finish(result: Result<DownloadPayload>) {
            val listeners = synchronized(downloads) {
                if (downloads[key] !== flight) return
                downloads.remove(key)
                flight.listeners.values.toList().also { flight.listeners.clear() }
            }
            listeners.forEach { listener ->
                try { listener(result) } catch (e: Exception) { LogUtils.error(TAG, e) }
            }
        }
        if (start) {
            try {
                val cancel = downloader.resume(url, { input ->
                    if (input is BudgetedDownloadStream) {
                        // Default backend already read and charged this exact array.
                        // Avoid a second full response copy; queued listeners retain its budget.
                        finish(Result.success(input.payload))
                    } else {
                        DecodeBudget.open().use { budget ->
                            val result = try {
                                Result.success(DownloadPayload(readBounded(input, budget.limits.maxInputBytes, {
                                    synchronized(downloads) { flight.abandoned }
                                }, budget), budget))
                            } catch (e: Exception) { Result.failure(e) }
                            catch (oom: OutOfMemoryError) { Result.failure(IOException("SVGA download allocation failed", oom)) }
                            finish(result)
                        }
                    }
                }, { finish(Result.failure(it)) })
                val abandoned = synchronized(downloads) {
                    if (downloads[key] === flight) flight.cancel = cancel
                    flight.abandoned
                }
                if (abandoned) cancel()
            } catch (e: Exception) {
                finish(Result.failure(e))
            }
        }
        return {
            cancelled.set(true)
            val cancel = synchronized(downloads) {
                flight.listeners.remove(token)
                if (downloads[key] === flight && flight.listeners.isEmpty()) {
                    downloads.remove(key)
                    flight.abandoned = true
                    flight.cancel
                } else null
            }
            cancel?.invoke()
        }
    }

    var fileDownloader = FileDownloader()

    companion object {
        private val downloads = HashMap<DownloadKey, DownloadFlight>()
        @Volatile private var decodeLimits = SvgaDecodeLimits()

        /** Bounds future downloads and decompression, including ZIP-expanded bytes. */
        @JvmStatic fun setDecodeLimits(limits: SvgaDecodeLimits) { decodeLimits = limits }
        internal fun currentDecodeLimits(): SvgaDecodeLimits = decodeLimits
        private const val TAG = "SVGAParser"

        private val threadNum = AtomicInteger(0)
        private var mShareParser = SVGAParser(null)

        private fun createBoundedExecutor(
            corePoolSize: Int,
            maxPoolSize: Int,
            prefix: String,
        ): ThreadPoolExecutor = ThreadPoolExecutor(
            corePoolSize,
            maxPoolSize,
            10L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(64)
        ) { r ->
            Thread(r, "$prefix-${threadNum.getAndIncrement()}")
        }.apply {
            allowCoreThreadTimeOut(true)
        }

        private val defaultDecodeExecutor: ThreadPoolExecutor =
            createBoundedExecutor(4, 4, "SVGAParser-Thread")

        private val defaultNetworkExecutor: ThreadPoolExecutor =
            createBoundedExecutor(4, 4, "SVGAParser-Network")

        @Volatile
        internal var threadPoolExecutor: ExecutorService = defaultDecodeExecutor

        internal fun networkExecutor(): ExecutorService =
            if (threadPoolExecutor === defaultDecodeExecutor) defaultNetworkExecutor else threadPoolExecutor

        fun setThreadPoolExecutor(executor: ThreadPoolExecutor) {
            threadPoolExecutor = executor
        }

        fun shareParser(): SVGAParser {
            return mShareParser
        }
    }

    fun init(context: Context) {
        mContext = context.applicationContext
        SVGACache.onCreate(mContext)
    }

    fun setFrameSize(frameWidth: Int, frameHeight: Int) {
        synchronized(frameLock) {
            mFrameWidth = frameWidth
            mFrameHeight = frameHeight
        }
    }

    private fun frameSize(): Pair<Int, Int> = synchronized(frameLock) { mFrameWidth to mFrameHeight }

    /** Existing API retains its signature; managed loaders can cancel queued work. */
    fun decodeFromFile(file: File, callback: ParseCompletion?, playCallback: PlayCallback? = null) {
        decodeFromFileCancellable(file, callback, playCallback)
    }

    fun decodeFromFileCancellable(file: File, callback: ParseCompletion?, playCallback: PlayCallback? = null): () -> Unit {
        val targetSize = frameSize()
        return enqueueLocal(callback, file.absolutePath) { guarded, cancelled ->
            // A replacement at the same path must not reuse an older ZIP extraction.
            val key = SVGACache.buildCacheKey("file:${file.canonicalPath}:${file.length()}:${file.lastModified()}")
            val input = FileInputStream(file)
            decodeFromInputStreamWithSize(input, key, guarded, true, playCallback, file.absolutePath,
                targetSize, dispatch = false, cancelled = cancelled)
        }
    }

    fun decodeFromAssets(name: String, callback: ParseCompletion?, playCallback: PlayCallback? = null) {
        decodeFromAssetsCancellable(name, callback, playCallback)
    }

    fun decodeFromAssetsCancellable(name: String, callback: ParseCompletion?, playCallback: PlayCallback? = null): () -> Unit {
        val targetSize = frameSize()
        return enqueueLocal(callback, name) { guarded, cancelled ->
            val context = checkNotNull(mContext) { "SVGAParser context is not initialized" }
            val input = context.assets.open(name)
            decodeFromInputStreamWithSize(input, SVGACache.buildCacheKey("file:///assets/$name"),
                guarded, true, playCallback, name, targetSize, dispatch = false, cancelled = cancelled)
        }
    }

    private fun enqueueLocal(
        callback: ParseCompletion?, alias: String?,
        releaseWork: () -> Unit = {},
        work: (ParseCompletion, () -> Boolean) -> Unit,
    ): () -> Unit {
        val cancelled = AtomicBoolean(false)
        val guarded = object : ParseCompletion {
            override fun onComplete(videoItem: SVGAVideoEntity) {
                if (cancelled.get() || callback == null) videoItem.clear()
                else callback.onComplete(videoItem)
            }
            override fun onError() { if (!cancelled.get()) callback?.onError() }
            override fun onError(error: Exception) { if (!cancelled.get()) callback?.onError(error) }
        }
        val executor = threadPoolExecutor
        val task = Runnable {
            try {
                if (!cancelled.get()) work(guarded, cancelled::get)
            } catch (e: Exception) { invokeErrorCallback(e, guarded, alias) }
            catch (oom: OutOfMemoryError) { invokeErrorCallback(IOException("SVGA decode allocation failed", oom), guarded, alias) }
            finally { releaseWork() }
        }
        try { executor.execute(task) }
        catch (e: Exception) { releaseWork(); invokeErrorCallback(e, guarded, alias) }
        return {
            cancelled.set(true)
            if ((executor as? ThreadPoolExecutor)?.remove(task) == true) releaseWork()
            Unit
        }
    }

    /** Warms the URL disk cache without constructing or preparing a playback entity. */
    fun prefetchToDisk(url: URL, callback: (Result<File>) -> Unit): () -> Unit {
        val cancelled = AtomicBoolean(false)
        val publicationLock = Any()
        val cancelDownload = AtomicReference<(() -> Unit)?>(null)
        val main = Handler(Looper.getMainLooper())
        val key = SVGACache.buildCacheKey(url)
        fun deliver(result: Result<File>) {
            main.post { if (!cancelled.get()) callback(result) }
        }
        try {
            threadPoolExecutor.execute {
                if (cancelled.get()) return@execute
                try {
                    checkNotNull(mContext) { "SVGAParser context is not initialized" }
                    val cached = fileLocks.read(key) {
                        cachedUrlArtifact(key)?.also(SVGACache::touch)
                    }
                    if (cached != null) {
                        deliver(Result.success(cached))
                    } else if (!cancelled.get()) {
                        val cancel = downloadShared(url, { payload ->
                            if (!cancelled.get()) {
                                val artifact = fileLocks.withLock(key) {
                                    if (cancelled.get()) null else cachedUrlArtifact(key) ?: SVGACache.buildSvgaFile(key).also { file ->
                                        publishCacheFile(file, commit = { publish ->
                                            synchronized(publicationLock) {
                                                if (cancelled.get()) throw java.util.concurrent.CancellationException()
                                                publish()
                                            }
                                        }) { output ->
                                            if (cancelled.get()) throw java.util.concurrent.CancellationException()
                                            if (payload.bytes.isEmpty()) throw IOException("Empty SVGA download")
                                            output.write(payload.bytes)
                                        }
                                        SVGACache.touch(file)
                                        SVGACache.scheduleTrimIfNeeded()
                                    }
                                }
                                if (artifact != null) deliver(Result.success(artifact))
                            }
                        }, { deliver(Result.failure(it)) })
                        cancelDownload.set(cancel)
                        if (cancelled.get()) cancelDownload.getAndSet(null)?.invoke()
                    }
                } catch (error: Exception) {
                    deliver(Result.failure(error))
                }
            }
        } catch (error: Exception) {
            deliver(Result.failure(error))
        }
        return {
            synchronized(publicationLock) { cancelled.set(true) }
            cancelDownload.getAndSet(null)?.invoke()
        }
    }

    private fun hasValidCacheManifest(dir: File): Boolean =
        dir.isDirectory && (File(dir, "movie.binary").isFile || File(dir, "movie.spec").isFile)

    private fun cachedUrlArtifact(key: String): File? {
        val folder = SVGACache.buildCacheDir(key)
        return when {
            hasValidCacheManifest(folder) -> folder
            else -> SVGACache.buildSvgaFile(key).takeIf { it.isFile && it.length() > 0 }
        }
    }

    fun decodeFromURL(
            url: URL,
            callback: ParseCompletion?,
            playCallback: PlayCallback? = null
    ): (() -> Unit)? {
        if (mContext == null) {
            invokeErrorCallback(IllegalStateException("SVGAParser context is not initialized"), callback, url.toExternalForm())
            return null
        }
        val targetSize = frameSize()
        val urlPath = url.toString()
        LogUtils.info(TAG, "================ decode from url: $urlPath ================")
        val cacheKey = SVGACache.buildCacheKey(url);
        // The caller-side probe remains an unlocked, read-only hint. A queued hit may
        // disappear (or change cache representation) before the worker runs.
        val hasCacheHint = cachedUrlArtifact(cacheKey) != null
        val cancelled = AtomicBoolean(false)
        val cacheDecode = AtomicReference<(() -> Unit)?>(null)
        val download = AtomicReference<(() -> Unit)?>(null)
        val downloadedDecode = AtomicReference<(() -> Unit)?>(null)
        val guard = object : ParseCompletion {
            override fun onComplete(videoItem: SVGAVideoEntity) {
                if (cancelled.get() || callback == null) videoItem.clear()
                else callback.onComplete(videoItem)
            }
            override fun onError() { if (!cancelled.get()) callback?.onError() }
            override fun onError(error: Exception) { if (!cancelled.get()) callback?.onError(error) }
        }
        fun remember(slot: AtomicReference<(() -> Unit)?>, cancel: () -> Unit) {
            slot.set(cancel)
            if (cancelled.get()) slot.getAndSet(null)?.invoke()
        }
        fun startDownload() {
            if (cancelled.get()) return
            val cancelDownload = downloadShared(url, { payload ->
                if (!cancelled.get()) {
                    // Hold the single shared response reservation through every queued consumer.
                    val owner = payload.budget.retain()
                    val cancelDecode = enqueueLocal(guard, urlPath, releaseWork = owner::close) { completion, stopped ->
                        DecodeBudget.open().use { budget ->
                            val isCancelled = { cancelled.get() || stopped() }
                            decodeAndPrepare(payload.bytes, cacheKey, completion, playCallback, urlPath,
                                targetSize, budget, isCancelled, publishRaw = true)
                        }
                    }
                    remember(downloadedDecode, cancelDecode)
                }
            }, { invokeErrorCallback(it, guard, alias = urlPath) })
            remember(download, cancelDownload)
        }
        if (hasCacheHint) {
            val cancelCacheDecode = enqueueLocal(guard, urlPath) { completion, stopped ->
                val isCancelled = { cancelled.get() || stopped() }
                val found = DecodeBudget.open().use { budget ->
                    if (isCancelled()) return@use true
                    val video = loadCachedUrlIfPresent(cacheKey, targetSize, budget, isCancelled)
                        ?: return@use false
                    if (isCancelled()) video.clear()
                    else prepareForPlayback(video, completion, urlPath, playCallback, budget)
                    true
                }
                // Only a genuine cache miss retries, once, via the existing
                // coalesced transport. Decode/admission failures still surface.
                if (!found && !isCancelled()) startDownload()
            }
            remember(cacheDecode, cancelCacheDecode)
        } else {
            startDownload()
        }
        return {
            cancelled.set(true)
            cacheDecode.getAndSet(null)?.invoke()
            download.getAndSet(null)?.invoke()
            downloadedDecode.getAndSet(null)?.invoke()
            Unit
        }
    }

    private sealed class CachedUrlData {
        class Directory(val video: SVGAVideoEntity) : CachedUrlData()
        class Raw(val bytes: ByteArray) : CachedUrlData()
    }

    private fun loadCachedUrlIfPresent(
        cacheKey: String, targetSize: Pair<Int, Int>, budget: DecodeBudget.Scope, cancelled: () -> Boolean,
    ): SVGAVideoEntity? {
        var directoryAttempted = false
        val data: CachedUrlData? = try {
            fileLocks.read(cacheKey) {
                // Select the CURRENT representation and read it in the same
                // critical section. Idle eviction cannot invalidate this read.
                val artifact = cachedUrlArtifact(cacheKey) ?: return@read null
                if (cancelled()) throw java.util.concurrent.CancellationException()
                if (artifact.isDirectory) {
                    directoryAttempted = true
                    CachedUrlData.Directory(validateEntity(decodeCachedDirectory(cacheKey, targetSize, budget)))
                } else {
                    SVGACache.touch(artifact)
                    CachedUrlData.Raw(FileInputStream(artifact).use {
                        readBounded(it, budget.limits.maxInputBytes, cancelled, budget)
                    })
                }
            }
        } catch (error: Exception) {
            // Do not try to acquire a write lock while still holding a read lock.
            if (directoryAttempted && !isAdmissionFailure(error) && !cancelled()) {
                clearCorruptCacheDirectoryIfInvalid(cacheKey, targetSize)
            }
            throw error
        }
        return when (data) {
            null -> null
            is CachedUrlData.Directory -> data.video
            is CachedUrlData.Raw -> decodeRawCacheBytes(data.bytes, cacheKey, targetSize, budget, cancelled)
        }
    }

    /**
     * 读取解析本地缓存的 svga 文件.
     */
    fun decodeFromSVGAFileCacheKey(
            cacheKey: String,
            callback: ParseCompletion?,
            playCallback: PlayCallback?,
            alias: String? = null
    ) {
        decodeFromSVGAFileCacheKeyWithSize(cacheKey, callback, playCallback, alias, frameSize())
    }

    private fun decodeFromSVGAFileCacheKeyWithSize(
        cacheKey: String,
        callback: ParseCompletion?,
        playCallback: PlayCallback?,
        alias: String?,
        targetSize: Pair<Int, Int>,
        dispatch: Boolean = true,
        cancelled: () -> Boolean = { false },
    ) {
        val task = Runnable {
            try {
                DecodeBudget.open().use { budget ->
                    val bytes = fileLocks.read(cacheKey) {
                        val file = SVGACache.buildSvgaFile(cacheKey)
                        SVGACache.touch(file)
                        FileInputStream(file).use { readBounded(it, budget.limits.maxInputBytes, cancelled, budget) }
                    }
                    val video = decodeRawCacheBytes(bytes, cacheKey, targetSize, budget, cancelled)
                    // Do not treat transient audio preparation errors as corrupt disk content.
                    prepareForPlayback(video, callback, alias, playCallback, budget)
                }
            } catch (error: Exception) {
                invokeErrorCallback(error, callback, alias)
            } catch (oom: OutOfMemoryError) {
                invokeErrorCallback(IOException("SVGA decode allocation failed", oom), callback, alias)
            }
        }
        if (!dispatch) task.run()
        else try { threadPoolExecutor.execute(task) } catch (e: Exception) { invokeErrorCallback(e, callback, alias) }
    }

    private fun decodeRawCacheBytes(
        bytes: ByteArray, cacheKey: String, targetSize: Pair<Int, Int>,
        budget: DecodeBudget.Scope, cancelled: () -> Boolean,
    ): SVGAVideoEntity = try {
        decodeBytes(bytes, cacheKey, targetSize, budget, cancelled)
    } catch (error: Exception) {
        if (!isAdmissionFailure(error) && !cancelled()) removeRawIfUnchanged(cacheKey, bytes)
        throw error
    }

    private fun isAdmissionFailure(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.any {
            it is DecodeLimitException || it is OutOfMemoryError || it is java.util.concurrent.CancellationException
        }

    /** A concurrent valid replacement must survive a failure from older bytes. */
    private fun removeRawIfUnchanged(cacheKey: String, failedBytes: ByteArray) {
        try {
            fileLocks.withLock(cacheKey) {
                val file = SVGACache.buildSvgaFile(cacheKey)
                if (!file.isFile || file.length() != failedBytes.size.toLong()) return@withLock
                val equal = FileInputStream(file).use { input ->
                    val buffer = ByteArray(8192)
                    var offset = 0
                    while (offset < failedBytes.size) {
                        val n = input.read(buffer, 0, minOf(buffer.size, failedBytes.size - offset))
                        if (n <= 0) return@use false
                        for (i in 0 until n) if (buffer[i] != failedBytes[offset + i]) return@use false
                        offset += n
                    }
                    input.read() == -1
                }
                if (equal) file.delete()
            }
        } catch (_: Exception) { /* Preserve original parse error. */ }
    }

    fun decodeFromInputStream(
            inputStream: InputStream,
            cacheKey: String,
            callback: ParseCompletion?,
            closeInputStream: Boolean = false,
            playCallback: PlayCallback? = null,
            alias: String? = null
    ) {
        decodeFromInputStreamWithSize(inputStream, cacheKey, callback, closeInputStream,
                playCallback, alias, frameSize())
    }

    private fun decodeFromInputStreamWithSize(
        inputStream: InputStream,
        cacheKey: String,
        callback: ParseCompletion?,
        closeInputStream: Boolean,
        playCallback: PlayCallback?,
        alias: String?,
        targetSize: Pair<Int, Int>,
        dispatch: Boolean = true,
        cancelled: () -> Boolean = { false },
    ) {
        if (mContext == null) {
            LogUtils.error(TAG, "在配置 SVGAParser context 前, 无法解析 SVGA 文件。")
            if (closeInputStream) inputStream.close()
            invokeErrorCallback(IllegalStateException("SVGAParser context is not initialized"), callback, alias)
            return
        }
        LogUtils.info(TAG, "================ decode $alias from input stream ================")
        val decodeTask = Runnable {
            try {
                DecodeBudget.open().use { budget ->
                    val bytes = readBounded(inputStream, budget.limits.maxInputBytes, cancelled, budget)
                    decodeAndPrepare(bytes, cacheKey, callback, playCallback, alias, targetSize,
                        budget, cancelled, publishRaw = true)
                }
            } catch (error: Exception) {
                invokeErrorCallback(error, callback, alias)
            } catch (oom: OutOfMemoryError) {
                invokeErrorCallback(IOException("SVGA decode allocation failed", oom), callback, alias)
            } finally {
                if (closeInputStream) {
                    try { inputStream.close() } catch (error: Exception) { LogUtils.error(TAG, error) }
                }
            }
        }
        if (!dispatch) {
            decodeTask.run()
            return
        }
        try {
            threadPoolExecutor.execute(decodeTask)
        } catch (e: Exception) {
            if (closeInputStream) {
                try { inputStream.close() } catch (closeError: Exception) { e.addSuppressed(closeError) }
            }
            invokeErrorCallback(e, callback, alias)
        }
    }

    private fun decodeAndPrepare(
        bytes: ByteArray, cacheKey: String, callback: ParseCompletion?, playCallback: PlayCallback?,
        alias: String?, targetSize: Pair<Int, Int>, budget: DecodeBudget.Scope,
        cancelled: () -> Boolean, publishRaw: Boolean,
    ) {
        val video = decodeBytes(bytes, cacheKey, targetSize, budget, cancelled)
        try {
            if (cancelled()) throw java.util.concurrent.CancellationException()
            // Only cache successfully parsed and validated raw data. Synchronous
            // optional publication avoids retaining large arrays in a second queue.
            if (publishRaw && !isZipFile(bytes) && !SVGACache.isDefaultCache()) {
                try {
                    fileLocks.withLock(cacheKey) {
                        if (!cancelled()) {
                            val file = SVGACache.buildSvgaFile(cacheKey)
                            file.parentFile?.mkdirs()
                            publishCacheFile(file) { it.write(bytes) }
                            SVGACache.touch(file)
                            SVGACache.scheduleTrimIfNeeded()
                        }
                    }
                } catch (error: Exception) { LogUtils.error(TAG, "SVGA cache publication failed", error) }
            }
            if (cancelled()) throw java.util.concurrent.CancellationException()
        } catch (error: Exception) {
            video.clear()
            throw error
        }
        prepareForPlayback(video, callback, alias, playCallback, budget)
    }

    private fun decodeBytes(
        bytes: ByteArray, cacheKey: String, targetSize: Pair<Int, Int>,
        budget: DecodeBudget.Scope, cancelled: () -> Boolean,
    ): SVGAVideoEntity {
        if (cancelled()) throw java.util.concurrent.CancellationException()
        // Validate caller-provided keys before any fallback lookup or extraction.
        val cacheDir = SVGACache.buildCacheDir(cacheKey)
        if (isZipFile(bytes)) {
            return loadValidatedZipDirectory(bytes, cacheKey, targetSize, budget, cancelled)
        }
        val inflated = inflate(bytes, cancelled, budget)
        val entity = SVGAVideoEntity(MovieEntity.ADAPTER.decode(inflated), cacheDir,
            targetSize.first, targetSize.second, budget)
        return validateEntity(entity)
    }

    private fun validateEntity(entity: SVGAVideoEntity): SVGAVideoEntity {
        try { entity.validateForPlayback(); return entity }
        catch (error: Exception) { entity.clear(); throw error }
    }

    /**
     * @deprecated from 2.4.0
     */
    @Deprecated("This method has been deprecated from 2.4.0.", ReplaceWith("this.decodeFromAssets(assetsName, callback)"))
    fun parse(assetsName: String, callback: ParseCompletion?) {
        this.decodeFromAssets(assetsName, callback,null)
    }

    /**
     * @deprecated from 2.4.0
     */
    @Deprecated("This method has been deprecated from 2.4.0.", ReplaceWith("this.decodeFromURL(url, callback)"))
    fun parse(url: URL, callback: ParseCompletion?) {
        this.decodeFromURL(url, callback,null)
    }

    /**
     * @deprecated from 2.4.0
     */
    @Deprecated("This method has been deprecated from 2.4.0.", ReplaceWith("this.decodeFromInputStream(inputStream, cacheKey, callback, closeInputStream)"))
    fun parse(
            inputStream: InputStream,
            cacheKey: String,
            callback: ParseCompletion?,
            closeInputStream: Boolean = false
    ) {
        this.decodeFromInputStream(inputStream, cacheKey, callback, closeInputStream,null)
    }

    private fun prepareForPlayback(
        videoItem: SVGAVideoEntity, callback: ParseCompletion?, alias: String?,
        playCallback: PlayCallback?, budget: DecodeBudget.Scope,
    ) {
        val main = Handler(Looper.getMainLooper())
        val terminal = AtomicBoolean(false)
        val reservation = budget.retain()
        val timeout = Runnable {
            if (terminal.compareAndSet(false, true)) {
                try {
                    try { videoItem.clear() } catch (error: Exception) { LogUtils.error(TAG, error) }
                    callback?.onError(IOException("SVGA audio preparation timed out"))
                } finally { reservation.close() }
            }
        }
        // Native SoundPool loading is asynchronous; retain the decode budget until
        // delivery and guarantee a terminal cleanup if callbacks never arrive.
        if (!main.postDelayed(timeout, 30_000L)) {
            try { videoItem.clear() } finally { reservation.close() }
            throw IOException("SVGA playback callback queue unavailable")
        }
        fun failPreparation(error: Exception) {
            if (terminal.compareAndSet(false, true)) {
                main.removeCallbacks(timeout)
                try { videoItem.clear() }
                catch (cleanup: Exception) { if (cleanup !== error) error.addSuppressed(cleanup) }
                finally { reservation.close() }
                throw error
            }
        }
        try {
            videoItem.prepare({
                if (terminal.compareAndSet(false, true)) {
                    main.removeCallbacks(timeout)
                    val posted = main.post {
                        try {
                            if (callback == null) videoItem.clear()
                            else callback.onComplete(videoItem)
                        } finally { reservation.close() }
                    }
                    if (!posted) {
                        try { videoItem.clear() } finally { reservation.close() }
                    }
                }
            }, playCallback)
        } catch (error: Exception) {
            failPreparation(error)
        } catch (oom: OutOfMemoryError) {
            failPreparation(IOException("SVGA playback preparation allocation failed", oom))
        }
    }

    private fun invokeErrorCallback(
            e: Exception,
            callback: ParseCompletion?,
            alias: String?
    ) {
        e.printStackTrace()
        LogUtils.error(TAG, "================ $alias parser error ================")
        LogUtils.error(TAG, "$alias parse error", e)
        Handler(Looper.getMainLooper()).post {
            callback?.onError(e)
        }
    }

    private fun loadValidatedZipDirectory(
        bytes: ByteArray, cacheKey: String, targetSize: Pair<Int, Int>,
        budget: DecodeBudget.Scope, cancelled: () -> Boolean,
    ): SVGAVideoEntity {
        val cacheDir = SVGACache.buildCacheDir(cacheKey)
        try {
            // Existing manifests still allow parallel readers. On a miss,
            // publish and perform the FIRST read under one exclusive lock.
            return fileLocks.read(cacheKey) {
                if (cancelled()) throw java.util.concurrent.CancellationException()
                if (hasValidCacheManifest(cacheDir)) {
                    validateEntity(decodeCachedDirectory(cacheKey, targetSize, budget))
                } else null
            } ?: fileLocks.withLock(cacheKey) {
                if (cancelled()) throw java.util.concurrent.CancellationException()
                if (!hasValidCacheManifest(cacheDir)) ByteArrayInputStream(bytes).use { unzip(it, cacheKey, cancelled) }
                validateEntity(decodeCachedDirectory(cacheKey, targetSize, budget))
            }
        } catch (error: Exception) {
            if (!isAdmissionFailure(error) && !cancelled()) clearCorruptCacheDirectoryIfInvalid(cacheKey, targetSize)
            throw error
        }
    }

    private fun decodeCachedDirectory(cacheKey: String, targetSize: Pair<Int, Int>, budget: DecodeBudget.Scope): SVGAVideoEntity {
        val cacheDir = SVGACache.buildCacheDir(cacheKey)
        SVGACache.touch(cacheDir)
        val binaryFile = File(cacheDir, "movie.binary")
        val jsonFile = File(cacheDir, "movie.spec")
        val root = cacheDir.canonicalPath + File.separator
        fun readManifest(file: File): ByteArray {
            require(file.canonicalPath.startsWith(root)) { "SVGA manifest escapes its directory" }
            return FileInputStream(file).use { readBounded(it, budget.limits.maxInflatedBytes, budget = budget) }
        }
        return when {
            binaryFile.isFile -> SVGAVideoEntity(MovieEntity.ADAPTER.decode(readManifest(binaryFile)), cacheDir,
                targetSize.first, targetSize.second, budget)
            jsonFile.isFile -> SVGAVideoEntity(JSONObject(String(readManifest(jsonFile), Charsets.UTF_8)), cacheDir,
                targetSize.first, targetSize.second, budget)
            else -> throw FileNotFoundException("SVGA cache has neither movie.binary nor movie.spec")
        }
    }

    private fun clearCorruptCacheDirectoryIfInvalid(cacheKey: String, targetSize: Pair<Int, Int>) {
        try {
            fileLocks.withLock(cacheKey) {
                val cacheDir = SVGACache.buildCacheDir(cacheKey)
                if (!cacheDir.exists()) return@withLock
                try {
                    DecodeBudget.open().use { budget ->
                        validateEntity(decodeCachedDirectory(cacheKey, targetSize, budget)).clear()
                    }
                } catch (error: Exception) {
                    if (!isAdmissionFailure(error)) {
                        SVGACache.clearDir(cacheDir.absolutePath)
                        cacheDir.delete()
                    }
                }
            }
        } catch (_: Exception) { /* Preserve the original decode failure. */ }
    }

    private fun inflate(byteArray: ByteArray, cancelled: () -> Boolean, budget: DecodeBudget.Scope): ByteArray {
        val inflater = Inflater()
        val maximum = budget.limits.maxInflatedBytes
        try {
            inflater.setInput(byteArray)
            val buffer = ByteArray(8192)
            ByteArrayOutputStream().use { output ->
                while (!inflater.finished()) {
                    if (cancelled()) throw java.util.concurrent.CancellationException()
                    val count = inflater.inflate(buffer)
                    if (count > 0) writeBounded(output, buffer, count, maximum, budget)
                    else if (!inflater.finished()) throw IOException("Truncated or unsupported SVGA compressed stream")
                }
                return output.toByteArray()
            }
        } finally { inflater.end() }
    }

    // 是否是 zip 文件
    private fun isZipFile(bytes: ByteArray): Boolean {
        return bytes.size > 4 && bytes[0].toInt() == 80 && bytes[1].toInt() == 75 && bytes[2].toInt() == 3 && bytes[3].toInt() == 4
    }

    // 解压到临时目录后原子发布，避免崩溃残留半截目录
    private fun unzip(inputStream: InputStream, cacheKey: String, cancelled: () -> Boolean = { false }) {
        LogUtils.info(TAG, "================ unzip prepare ================")
        val cacheDir = SVGACache.buildCacheDir(cacheKey)
        val parentDir = cacheDir.absoluteFile.parentFile
            ?: throw IOException("SVGA cache root directory is unavailable")
        if (!parentDir.exists()) {
            parentDir.mkdirs()
        }
        val stagingDir = File(parentDir, ".unzip-${cacheDir.name}-${System.nanoTime()}")
        if (!stagingDir.mkdirs() && !stagingDir.isDirectory) {
            throw IOException("Unable to create SVGA unzip staging directory")
        }
        try {
            BufferedInputStream(inputStream).use {
                ZipInputStream(it).use { zipInputStream ->
                    val limits = decodeLimits
                    var entryCount = 0
                    var expandedBytes = 0L
                    val buffer = ByteArray(8192)
                    while (true) {
                        if (cancelled()) throw java.util.concurrent.CancellationException()
                        val zipItem = zipInputStream.nextEntry ?: break
                        if (++entryCount > limits.maxZipEntries) throw DecodeLimitException("SVGA ZIP has too many entries")
                        val allowed = !zipItem.isDirectory && !zipItem.name.contains("/") && !zipItem.name.contains("\\")
                        val file = File(stagingDir, zipItem.name)
                        val output = if (allowed) {
                            ensureUnzipSafety(file, stagingDir.absolutePath)
                            FileOutputStream(file)
                        } else null
                        try {
                            while (true) {
                                if (cancelled()) throw java.util.concurrent.CancellationException()
                                val count = zipInputStream.read(buffer)
                                if (count < 0) break
                                expandedBytes += count
                                if (expandedBytes > limits.maxInflatedBytes) throw DecodeLimitException("SVGA ZIP exceeds expanded byte limit")
                                output?.write(buffer, 0, count)
                            }
                        } finally { output?.close() }
                        zipInputStream.closeEntry()
                    }
                }
            }
            if (cacheDir.exists() && !hasValidCacheManifest(cacheDir)) {
                if (cacheDir.isDirectory) {
                    SVGACache.clearDir(cacheDir.absolutePath)
                }
                cacheDir.delete()
            }
            if (!cacheDir.exists()) {
                if (!stagingDir.renameTo(cacheDir)) {
                    throw IOException("Unable to publish unzipped SVGA cache directory")
                }
                SVGACache.touch(cacheDir)
                SVGACache.scheduleTrimIfNeeded()
            }
        } catch (e: Exception) {
            LogUtils.error(TAG, "================ unzip error ================")
            LogUtils.error(TAG, "error", e)
            throw e
        } finally {
            if (stagingDir.exists()) {
                SVGACache.clearDir(stagingDir.absolutePath)
                stagingDir.delete()
            }
        }
    }

    // 检查 zip 路径穿透
    private fun ensureUnzipSafety(outputFile: File, dstDirPath: String) {
        val dstDirCanonicalPath = File(dstDirPath).canonicalPath
        val outputFileCanonicalPath = outputFile.canonicalPath
        if (!outputFileCanonicalPath.startsWith(dstDirCanonicalPath + File.separator)) {
            throw IOException("Found Zip Path Traversal Vulnerability with $dstDirCanonicalPath")
        }
    }
}
