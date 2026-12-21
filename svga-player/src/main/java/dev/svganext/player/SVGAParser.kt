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

data class SvgaDecodeLimits(
    val maxInputBytes: Int = 32 * 1024 * 1024,
    val maxInflatedBytes: Int = 128 * 1024 * 1024,
    val maxZipEntries: Int = 4096,
) {
    init {
        require(maxInputBytes > 0 && maxInflatedBytes > 0 && maxZipEntries > 0)
    }
}

internal fun readBounded(input: InputStream, maxBytes: Int, cancelled: () -> Boolean = { false }): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        if (cancelled()) throw java.util.concurrent.CancellationException("SVGA request cancelled")
        val count = input.read(buffer)
        if (count < 0) break
        if (count == 0) continue
        writeBounded(output, buffer, count, maxBytes)
    }
    return output.toByteArray()
}

private fun writeBounded(output: ByteArrayOutputStream, buffer: ByteArray, count: Int, maximum: Int) {
    if (count > maximum - output.size()) throw IOException("SVGA exceeds byte limit ($maximum)")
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
                        val bytes = readBounded(input, decodeLimits.maxInputBytes) { cancelled.get() }
                        synchronized(callbackLock) {
                            if (!cancelled.get()) ByteArrayInputStream(bytes).use(complete)
                        }
                    }
                } catch (e: Exception) {
                    synchronized(callbackLock) {
                        if (!cancelled.get()) failure(e)
                    }
                } finally {
                    connection.compareAndSet(activeConnection, null)
                    disconnect(activeConnection)
                }
            }
            return cancelBlock
        }
    }

    private class DownloadFlight {
        val listeners = LinkedHashMap<Any, (Result<ByteArray>) -> Unit>()
        var cancel: (() -> Unit)? = null
        var abandoned = false
    }

    private class DownloadKey(val backend: Any, val noCache: Boolean, val url: String) {
        override fun equals(other: Any?): Boolean = other is DownloadKey &&
            backend === other.backend && noCache == other.noCache && url == other.url
        override fun hashCode(): Int = 31 * (31 * System.identityHashCode(backend) + noCache.hashCode()) + url.hashCode()
    }

    private fun downloadShared(url: URL, complete: (InputStream) -> Unit, failure: (Exception) -> Unit): () -> Unit {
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
                    { bytes -> try { ByteArrayInputStream(bytes).use(complete) } catch (e: Exception) { failure(e) } },
                    { error -> failure(error as Exception) }
                )
            }
            selected to (existing == null)
        }
        fun finish(result: Result<ByteArray>) {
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
                    val result = try { Result.success(readBounded(input, decodeLimits.maxInputBytes)) } catch (e: Exception) { Result.failure(e) }
                    finish(result)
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
            if (cancelled.get()) return@Runnable
            try { work(guarded, cancelled::get) }
            catch (e: Exception) { invokeErrorCallback(e, guarded, alias) }
        }
        try { executor.execute(task) }
        catch (e: Exception) { invokeErrorCallback(e, guarded, alias) }
        return {
            cancelled.set(true)
            (executor as? ThreadPoolExecutor)?.remove(task)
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
                        val cancel = downloadShared(url, { input ->
                            if (!cancelled.get()) {
                                val artifact = fileLocks.withLock(key) {
                                    if (cancelled.get()) null else cachedUrlArtifact(key) ?: SVGACache.buildSvgaFile(key).also { file ->
                                        publishCacheFile(file, commit = { publish ->
                                            synchronized(publicationLock) {
                                                if (cancelled.get()) throw java.util.concurrent.CancellationException()
                                                publish()
                                            }
                                        }) { output ->
                                            val buffer = ByteArray(8192)
                                            var hasBytes = false
                                            while (!cancelled.get()) {
                                                val count = input.read(buffer)
                                                if (count < 0) break
                                                if (count > 0) hasBytes = true
                                                output.write(buffer, 0, count)
                                            }
                                            if (cancelled.get()) throw java.util.concurrent.CancellationException()
                                            if (!hasBytes) throw IOException("Empty SVGA download")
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
        // This probe only selects a route. Actual reads take the keyed lock on the worker.
        val artifact = cachedUrlArtifact(cacheKey)
        if (artifact != null) {
            LogUtils.info(TAG, "this url cached")
            return enqueueLocal(callback, urlPath) { guarded, cancelled ->
                if (artifact.isDirectory) {
                    if (!cancelled()) decodeFromCacheKey(cacheKey, guarded, urlPath, playCallback, targetSize)
                } else {
                    decodeFromSVGAFileCacheKeyWithSize(cacheKey, guarded, playCallback, urlPath, targetSize,
                        dispatch = false, cancelled = cancelled)
                }
            }
        }
        LogUtils.info(TAG, "no cached, prepare to download")
        val cancelled = AtomicBoolean(false)
        val local = AtomicReference<(() -> Unit)?>(null)
        val guard = object : ParseCompletion {
            override fun onComplete(videoItem: SVGAVideoEntity) {
                if (cancelled.get() || callback == null) videoItem.clear()
                else callback.onComplete(videoItem)
            }
            override fun onError() { if (!cancelled.get()) callback?.onError() }
            override fun onError(error: Exception) { if (!cancelled.get()) callback?.onError(error) }
        }
        val cancelDownload = downloadShared(url, { input ->
            if (!cancelled.get()) {
                // downloadShared delivers a private ByteArrayInputStream per
                // subscriber; closing it after scheduling is harmless.
                val cancelDecode = enqueueLocal(guard, urlPath) { completion, stopped ->
                    decodeFromInputStreamWithSize(input, cacheKey, completion, false, playCallback,
                        alias = urlPath, targetSize = targetSize, dispatch = false,
                        cancelled = { cancelled.get() || stopped() })
                }
                local.set(cancelDecode)
                if (cancelled.get()) local.getAndSet(null)?.invoke()
            }
        }, { invokeErrorCallback(it, guard, alias = urlPath) })
        return {
            cancelled.set(true)
            cancelDownload()
            local.getAndSet(null)?.invoke()
            Unit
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
                LogUtils.info(TAG, "================ decode $alias from svga cachel file to entity ================")
                val cachedBytes = fileLocks.read(cacheKey) {
                    SVGACache.buildSvgaFile(cacheKey).let { file ->
                        SVGACache.touch(file)
                        FileInputStream(file).use { readBounded(it, decodeLimits.maxInputBytes, cancelled) }
                    }
                }
                run {
                    cachedBytes?.let { bytes ->
                        if (isZipFile(bytes)) {
                            fileLocks.withLock(cacheKey) {
                                if (cachedUrlArtifact(cacheKey)?.isDirectory != true) {
                                    ByteArrayInputStream(bytes).use { unzip(it, cacheKey, cancelled) }
                                }
                            }
                            this.decodeFromCacheKey(cacheKey, callback, alias, playCallback, targetSize)
                        } else {
                            LogUtils.info(TAG, "inflate start")
                            inflate(bytes, cancelled)?.let {
                                LogUtils.info(TAG, "inflate complete")
                                val videoItem = SVGAVideoEntity(
                                    MovieEntity.ADAPTER.decode(it),
                                    File(cacheKey),
                                    targetSize.first,
                                    targetSize.second
                                )
                                LogUtils.info(TAG, "SVGAVideoEntity prepare start")
                                prepareForPlayback(videoItem, {
                                    LogUtils.info(TAG, "SVGAVideoEntity prepare success")
                                    this.invokeCompleteCallback(videoItem, callback, alias)
                                },playCallback)

                            } ?: this.invokeErrorCallback(
                                Exception("inflate(bytes) cause exception"),
                                callback,
                                alias
                            )
                        }
                    } ?: this.invokeErrorCallback(
                        Exception("readAsBytes(inputStream) cause exception"),
                        callback,
                        alias
                    )
                }
            } catch (e: java.lang.Exception) {
                this.invokeErrorCallback(e, callback, alias)
            } finally {
                LogUtils.info(TAG, "================ decode $alias from svga cachel file to entity end ================")
            }
        }
        if (!dispatch) task.run()
        else try { threadPoolExecutor.execute(task) } catch (e: Exception) { invokeErrorCallback(e, callback, alias) }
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
                readBounded(inputStream, decodeLimits.maxInputBytes, cancelled).let { bytes ->
                    if (isZipFile(bytes)) {
                        LogUtils.info(TAG, "decode from zip file")
                        fileLocks.withLock(cacheKey) {
                            val cacheDir = SVGACache.buildCacheDir(cacheKey)
                            if (!hasValidCacheManifest(cacheDir)) {
                                LogUtils.info(TAG, "no cached, prepare to unzip")
                                ByteArrayInputStream(bytes).use { unzip(it, cacheKey, cancelled) }
                                LogUtils.info(TAG, "unzip success")
                            }
                        }
                        this.decodeFromCacheKey(cacheKey, callback, alias, playCallback, targetSize)
                    } else {
                        if (!SVGACache.isDefaultCache()) {
                            // 如果 SVGACache 设置类型为 FILE
                            try { threadPoolExecutor.execute {
                                fileLocks.withLock(cacheKey) {
                                    SVGACache.buildSvgaFile(cacheKey).let { cacheFile ->
                                        try {
                                            publishCacheFile(cacheFile) { it.write(bytes) }
                                            SVGACache.touch(cacheFile)
                                            SVGACache.scheduleTrimIfNeeded()
                                        } catch (e: Exception) {
                                            LogUtils.error(TAG, "create cache file fail.", e)
                                        }
                                    }
                                }
                            } } catch (e: java.util.concurrent.RejectedExecutionException) {
                                LogUtils.warn(TAG, "Skipping optional cache publication: decode queue full")
                            }
                        }
                        if (cancelled()) throw java.util.concurrent.CancellationException()
                        LogUtils.info(TAG, "inflate start")
                        inflate(bytes, cancelled)?.let {
                            LogUtils.info(TAG, "inflate complete")
                            val videoItem = SVGAVideoEntity(
                                    MovieEntity.ADAPTER.decode(it),
                                    File(cacheKey),
                                    targetSize.first,
                                    targetSize.second
                            )
                            LogUtils.info(TAG, "SVGAVideoEntity prepare start")
                            prepareForPlayback(videoItem, {
                                LogUtils.info(TAG, "SVGAVideoEntity prepare success")
                                this.invokeCompleteCallback(videoItem, callback, alias)
                            },playCallback)

                        } ?: this.invokeErrorCallback(
                                Exception("inflate(bytes) cause exception"),
                                callback,
                                alias
                        )
                    }
                } ?: this.invokeErrorCallback(
                        Exception("readAsBytes(inputStream) cause exception"),
                        callback,
                        alias
                )
            } catch (e: java.lang.Exception) {
                this.invokeErrorCallback(e, callback, alias)
            } finally {
                if (closeInputStream) {
                    inputStream.close()
                }
                LogUtils.info(TAG, "================ decode $alias from input stream end ================")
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
        videoItem: SVGAVideoEntity,
        callback: () -> Unit,
        playCallback: PlayCallback?
    ) {
        try {
            videoItem.validateForPlayback()
            videoItem.prepare(callback, playCallback)
        } catch (e: Exception) {
            videoItem.clear()
            throw e
        }
    }

    private fun invokeCompleteCallback(
            videoItem: SVGAVideoEntity,
            callback: ParseCompletion?,
            alias: String?
    ) {
        Handler(Looper.getMainLooper()).post {
            LogUtils.info(TAG, "================ $alias parser complete ================")
            callback?.onComplete(videoItem)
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

    private class PreserveCacheValidationException(override val cause: Exception) : Exception(cause)

    private fun decodeFromCacheKey(
        cacheKey: String,
        callback: ParseCompletion?,
        alias: String?,
        playCallback: PlayCallback?,
        targetSize: Pair<Int, Int>
    ) {
        try {
            val videoItem = try {
                fileLocks.read(cacheKey) {
                    decodeCachedDirectory(cacheKey, targetSize).also { item ->
                        try {
                            item.validateForPlayback()
                        } catch (e: Exception) {
                            val oom = item.decodingFailure is OutOfMemoryError
                            item.clear()
                            if (oom) throw PreserveCacheValidationException(e)
                            throw e
                        }
                    }
                }
            } catch (e: PreserveCacheValidationException) {
                throw e.cause
            } catch (e: Exception) {
                clearCorruptCacheDirectoryIfInvalid(cacheKey, targetSize)
                throw e
            }
            prepareForPlayback(videoItem, { invokeCompleteCallback(videoItem, callback, alias) }, playCallback)
        } catch (e: Exception) {
            invokeErrorCallback(e, callback, alias)
        }
    }

    private fun decodeCachedDirectory(cacheKey: String, targetSize: Pair<Int, Int>): SVGAVideoEntity {
        val cacheDir = SVGACache.buildCacheDir(cacheKey)
        SVGACache.touch(cacheDir)
        val binaryFile = File(cacheDir, "movie.binary")
        val jsonFile = File(cacheDir, "movie.spec")
        return when {
            binaryFile.isFile -> FileInputStream(binaryFile).use {
                SVGAVideoEntity(MovieEntity.ADAPTER.decode(it), cacheDir,
                    targetSize.first, targetSize.second)
            }
            jsonFile.isFile -> FileInputStream(jsonFile).use {
                SVGAVideoEntity(JSONObject(it.bufferedReader(Charsets.UTF_8).readText()), cacheDir,
                    targetSize.first, targetSize.second)
            }
            else -> throw FileNotFoundException("SVGA cache has neither movie.binary nor movie.spec")
        }
    }

    private fun clearCorruptCacheDirectoryIfInvalid(cacheKey: String, targetSize: Pair<Int, Int>) {
        try {
            fileLocks.withLock(cacheKey) {
                val cacheDir = SVGACache.buildCacheDir(cacheKey)
                if (!cacheDir.exists()) return@withLock
                val rebuilt = try {
                    decodeCachedDirectory(cacheKey, targetSize)
                } catch (_: Exception) {
                    SVGACache.clearDir(cacheDir.absolutePath)
                    cacheDir.delete()
                    return@withLock
                }
                try {
                    rebuilt.validateForPlayback()
                } catch (_: Exception) {
                    val oom = rebuilt.decodingFailure is OutOfMemoryError
                    rebuilt.clear()
                    if (!oom) {
                        SVGACache.clearDir(cacheDir.absolutePath)
                        cacheDir.delete()
                    }
                    return@withLock
                }
                rebuilt.clear()
            }
        } catch (_: Exception) {
            // Best-effort cache cleanup; preserve the original decode failure.
        }
    }

    private fun inflate(byteArray: ByteArray, cancelled: () -> Boolean = { false }): ByteArray? {
        val inflater = Inflater()
        val maximum = decodeLimits.maxInflatedBytes
        try {
            inflater.setInput(byteArray)
            val buffer = ByteArray(8192)
            ByteArrayOutputStream().use { output ->
                while (!inflater.finished()) {
                    if (cancelled()) throw java.util.concurrent.CancellationException()
                    val count = inflater.inflate(buffer)
                    if (count > 0) writeBounded(output, buffer, count, maximum)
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
                        if (++entryCount > limits.maxZipEntries) throw IOException("SVGA ZIP has too many entries")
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
                                if (expandedBytes > limits.maxInflatedBytes) throw IOException("SVGA ZIP exceeds expanded byte limit")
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
