package dev.svganext.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.text.BoringLayout
import android.text.StaticLayout
import android.text.TextPaint
import dev.svganext.player.bitmap.SVGABitmapByteArrayDecoder
import dev.svganext.player.utils.log.LogUtils
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Created by cuiminghui on 2017/3/30.
 */
open class SVGADynamicEntity internal constructor(
    private val imageExecutor: () -> Executor,
    private val openImageConnection: (URL) -> HttpURLConnection,
) {
    constructor() : this(
        { SVGAParser.networkExecutor() },
        { url -> url.openConnection() as HttpURLConnection },
    )

    private val imageRequestLock = Any()
    private val imageRequests = HashMap<String, ImageRequest>()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }


    internal var dynamicHidden: HashMap<String, Boolean> = hashMapOf()

    internal val dynamicImage = java.util.concurrent.ConcurrentHashMap<String, Bitmap>()

    internal var dynamicText: HashMap<String, String> = hashMapOf()

    internal var dynamicTextPaint: HashMap<String, TextPaint> = hashMapOf()

    internal var dynamicStaticLayoutText: HashMap<String, StaticLayout> = hashMapOf()

    internal var dynamicBoringLayoutText: HashMap<String, BoringLayout> = hashMapOf()

    internal var dynamicDrawer: HashMap<String, (canvas: Canvas, frameIndex: Int) -> Boolean> = hashMapOf()

    //点击事件回调map
    internal var mClickMap : HashMap<String, IntArray> = hashMapOf()
    internal var dynamicIClickArea: HashMap<String, IClickAreaListener> = hashMapOf()
    // Drawables must not use the preceding frame's geometry after a visibility
    // or registration change until their own next draw.
    internal var clickVersion: Long = 0
        private set

    internal var dynamicDrawerSized: HashMap<String, (canvas: Canvas, frameIndex: Int, width: Int, height: Int) -> Boolean> = hashMapOf()


    internal var isTextDirty = false
    internal val textVersion = java.util.concurrent.atomic.AtomicLong(0L)

    private fun markTextDirty() {
        isTextDirty = true
        textVersion.incrementAndGet()
    }

    fun setHidden(value: Boolean, forKey: String) {
        val old = dynamicHidden.put(forKey, value)
        if (old != value) {
            clickVersion++
            mClickMap.remove(forKey)
        }
    }

    /** Replacing a key locally also invalidates any outstanding URL request for it. */
    fun setDynamicImage(bitmap: Bitmap, forKey: String) {
        val previous = synchronized(imageRequestLock) {
            dynamicImage[forKey] = bitmap
            imageRequests.remove(forKey)
        }
        previous?.cancel()
    }

    /**
     * Downloads and decodes an HTTP(S) image under the same admission budget
     * as SVGA assets. The last replacement request for a key wins, irrespective
     * of network completion order. Keep the previous visible image on failure.
     */
    fun setDynamicImage(url: String, forKey: String) {
        val executor = imageExecutor()
        val request = ImageRequest(executor)
        request.task = FutureTask<Unit> { downloadImage(request, url, forKey) }
        val previous = synchronized(imageRequestLock) { imageRequests.put(forKey, request) }
        previous?.cancel()
        try {
            if (!request.cancelled.get()) {
                executor.execute(request.task)
                if (request.cancelled.get()) request.removeQueuedTask()
            }
        } catch (error: RuntimeException) {
            finishRequest(forKey, request)
            request.cancel()
            LogUtils.warn("SVGADynamicEntity", "Unable to enqueue dynamic image")
        }
    }

    private fun downloadImage(request: ImageRequest, url: String, key: String) {
        val scope = DecodeBudget.open()
        var transferred = false
        var connection: HttpURLConnection? = null
        try {
            if (request.cancelled.get()) return
            val target = URL(url)
            require(target.protocol == "http" || target.protocol == "https") { "Only HTTP(S) dynamic images are supported" }
            val opened = openImageConnection(target)
            connection = opened
            request.connection.set(opened)
            if (request.cancelled.get()) return
            opened.connectTimeout = 20_000
            opened.readTimeout = 20_000
            opened.requestMethod = "GET"
            opened.connect()
            if (request.cancelled.get()) return
            if (opened.responseCode !in 200..299) throw IOException("Dynamic image HTTP failure")
            val maxInput = scope.limits.maxInputBytes
            // Use the streaming limit even when Content-Length is absent or incorrect.
            if (opened.contentLength > maxInput) throw IOException("Dynamic image exceeds input limit")
            val data = opened.inputStream.use {
                readBounded(it, maxInput, cancelled = request.cancelled::get, budget = scope)
            }
            if (request.cancelled.get()) return
            val bitmap = SVGABitmapByteArrayDecoder.decodeBitmapFrom(data, 0, 0, scope, preferredConfig = Bitmap.Config.ARGB_8888)
                ?: throw IOException("Invalid dynamic image")
            val result = PendingImage(bitmap, scope)
            // Ownership (including the in-flight byte reservation) follows the
            // unpublished bitmap to the main thread. Cancel and delivery claim it once.
            transferred = true
            request.pending.set(result)
            if (request.cancelled.get()) {
                request.pending.getAndSet(null)?.discard()
                return
            }
            if (!mainHandler.post {
                    val pending = request.pending.getAndSet(null) ?: return@post
                    val installed = synchronized(imageRequestLock) {
                        if (imageRequests[key] !== request || request.cancelled.get()) false
                        else {
                            imageRequests.remove(key)
                            dynamicImage[key] = pending.bitmap
                            true
                        }
                    }
                    if (installed) pending.scope.close() else pending.discard()
                }) {
                request.pending.getAndSet(null)?.discard()
                finishRequest(key, request)
            }
        } catch (error: Exception) {
            if (transferred) request.pending.getAndSet(null)?.discard()
            finishRequest(key, request)
            if (!request.cancelled.get()) LogUtils.warn("SVGADynamicEntity", "Unable to load dynamic image")
        } finally {
            if (!transferred) {
                scope.close()
                finishRequest(key, request)
            }
            request.connection.compareAndSet(connection, null)
            try { connection?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun finishRequest(key: String, request: ImageRequest) {
        synchronized(imageRequestLock) {
            if (imageRequests[key] === request) imageRequests.remove(key)
        }
    }

    private class PendingImage(val bitmap: Bitmap, val scope: DecodeBudget.Scope) {
        fun discard() {
            try { bitmap.recycle() } finally { scope.close() }
        }
    }

    private class ImageRequest(private val executor: Executor) {
        val cancelled = AtomicBoolean(false)
        val connection = AtomicReference<HttpURLConnection?>()
        val pending = AtomicReference<PendingImage?>()
        lateinit var task: FutureTask<Unit>

        fun removeQueuedTask() {
            (executor as? ThreadPoolExecutor)?.remove(task)
        }

        fun cancel() {
            if (!cancelled.compareAndSet(false, true)) return
            task.cancel(true)
            removeQueuedTask()
            pending.getAndSet(null)?.discard()
            try { connection.getAndSet(null)?.disconnect() } catch (_: Exception) {}
        }
    }

    fun setDynamicText(text: String, textPaint: TextPaint, forKey: String) {
        markTextDirty()
        this.dynamicText.put(forKey, text)
        this.dynamicTextPaint.put(forKey, textPaint)
    }

    fun setDynamicText(layoutText: StaticLayout, forKey: String) {
        markTextDirty()
        this.dynamicStaticLayoutText.put(forKey, layoutText)
    }

    fun setDynamicText(layoutText: BoringLayout, forKey: String) {
        markTextDirty()
        BoringLayout.isBoring(layoutText.text,layoutText.paint)?.let {
            this.dynamicBoringLayoutText.put(forKey,layoutText)
        }
    }

    fun setDynamicDrawer(drawer: (canvas: Canvas, frameIndex: Int) -> Boolean, forKey: String) {
        this.dynamicDrawer.put(forKey, drawer)
    }

    fun setClickArea(clickKey: List<String>) {
        clickKey.forEach(::setClickArea)
    }

    fun setClickArea(clickKey: String) {
        if (dynamicIClickArea.containsKey(clickKey)) return
        clickVersion++
        dynamicIClickArea[clickKey] = object : IClickAreaListener {
            override fun onResponseArea(key: String, x0: Int, y0: Int, x1: Int, y1: Int) {
                val rect = mClickMap[key] ?: IntArray(4).also { mClickMap[key] = it }
                rect[0] = x0
                rect[1] = y0
                rect[2] = x1
                rect[3] = y1
            }
        }
    }

    fun setDynamicDrawerSized(drawer: (canvas: Canvas, frameIndex: Int, width: Int, height: Int) -> Boolean, forKey: String) {
        this.dynamicDrawerSized.put(forKey, drawer)
    }

    fun clearDynamicObjects() {
        markTextDirty()
        this.dynamicHidden.clear()
        val outstanding = synchronized(imageRequestLock) {
            val requests = imageRequests.values.toList()
            imageRequests.clear()
            dynamicImage.clear()
            requests
        }
        outstanding.forEach(ImageRequest::cancel)
        this.dynamicText.clear()
        this.dynamicTextPaint.clear()
        this.dynamicStaticLayoutText.clear()
        this.dynamicBoringLayoutText.clear()
        this.dynamicDrawer.clear()
        clickVersion++
        this.dynamicIClickArea.clear()
        this.mClickMap.clear()
        this.dynamicDrawerSized.clear()
    }
}