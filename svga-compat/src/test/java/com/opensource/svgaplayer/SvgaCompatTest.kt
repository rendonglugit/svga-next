// SPDX-License-Identifier: Apache-2.0
package com.opensource.svgaplayer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import com.opensource.svgaplayer.internal.SvgaInitProvider
import dev.svganext.player.proto.MovieEntity
import dev.svganext.player.proto.MovieParams
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.zip.DeflaterOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class SvgaCompatTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        SVGAActivitiesCache.instance.clear()
        SVGAActivitiesCache.instance.setMaxSize(20 * 1024 * 1024)
    }

    @Test
    fun initProviderInitializesCacheAndAudioWithoutCrash() {
        val controller = Robolectric.buildContentProvider(SvgaInitProvider::class.java).create()
        assertNotNull(controller.get())
        assertTrue(SVGACache.isInitialized())
    }

    private fun testMovie(): MovieEntity {
        val params = MovieParams.Builder()
            .viewBoxWidth(100f)
            .viewBoxHeight(100f)
            .fps(20)
            .frames(10)
            .build()
        return MovieEntity.Builder()
            .version("2.0")
            .params(params)
            .build()
    }

    @Test
    fun safeClearPreventsDisposalWhileBoundToActiveViewOrCache() {
        val dummyFile = File(context.cacheDir, "test_cache")
        dummyFile.mkdirs()
        val entity = SVGAVideoEntity(testMovie(), dummyFile)

        assertFalse(entity.isBoundToActiveView)
        assertFalse(entity.isReleased)

        val view1 = Any()
        val view2 = Any()
        entity.attachView(view1)
        entity.attachView(view2)
        assertTrue(entity.isBoundToActiveView)

        // SafeClear should intercept clear() because views are attached
        entity.clear()
        assertFalse(entity.isReleased)

        // Detaching view1 still leaves view2 active, so entity remains released = false
        entity.detachView(view1)
        assertTrue(entity.isBoundToActiveView)
        assertFalse(entity.isReleased)

        // Detaching last view (not cached) triggers immediate cliff-drop release
        entity.detachView(view2)
        assertFalse(entity.isBoundToActiveView)
        assertTrue(entity.isReleased)
    }

    @Test
    fun cacheRetainsEntityEvenWhenViewDetachesUntilEvicted() {
        val dummyFile = File(context.cacheDir, "test_cache_cached")
        dummyFile.mkdirs()
        val entity = SVGAVideoEntity(testMovie(), dummyFile)
        val key = "anim_heartbeat"

        SVGAActivitiesCache.instance.put(key, entity)
        assertTrue(entity.isCachedInPool)

        val view = Any()
        entity.attachView(view)

        // View detaches while entity is still in cache
        entity.detachView(view)
        assertFalse(entity.isBoundToActiveView)
        // Must NOT release because it is retained in cache
        assertFalse(entity.isReleased)

        // Cache hit returns the same entity
        val cached = SVGAActivitiesCache.instance.get(key)
        assertSame(entity, cached)

        // Evicting from cache when no views are bound releases it immediately
        SVGAActivitiesCache.instance.remove(key)
        assertFalse(entity.isCachedInPool)
        assertTrue(entity.isReleased)
    }

    @Test
    fun cacheDeliverySurvivesEvictionBeforeMainCallback() {
        val entity = SVGAVideoEntity(testMovie(), context.cacheDir)
        val cache = SVGAActivitiesCache.instance
        val key = "queued-hit"
        cache.put(key, entity)
        val view = SVGAImageView(context)
        var delivered = false
        SVGAParser(context).decodeFromInputStream(ByteArrayInputStream(byteArrayOf()), key,
            object : SVGAParser.ParseCompletion {
                override fun onComplete(videoItem: SVGAVideoEntity) {
                    assertSame(entity, videoItem)
                    assertFalse(videoItem.isReleased)
                    view.setVideoItem(videoItem)
                    delivered = true
                }
                override fun onError() { fail("cache hit must not decode") }
            }, closeInputStream = true)
        cache.remove(key)
        assertFalse(entity.isReleased)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(delivered)
        assertFalse(entity.isReleased)
        view.clear()
        assertTrue(entity.isReleased)
    }

    @Test
    fun retainedRawEntitySurvivesCacheRemovalUntilClientCloses() {
        val entity = SVGAVideoEntity(testMovie(), context.cacheDir)
        val cache = SVGAActivitiesCache.instance
        cache.put("first", entity)
        cache.put("second", entity)
        val retained = cache.acquire("first")!!
        cache.remove("first")
        assertFalse(entity.isReleased)
        cache.remove("second")
        assertFalse(entity.isReleased)
        retained.close()
        assertTrue(entity.isReleased)
    }

    @Test
    fun oversizedEntityDoesNotBypassBudgetAndCanStillBind() {
        val entity = SVGAVideoEntity(testMovie(), context.cacheDir)
        val cache = SVGAActivitiesCache.instance
        cache.setMaxSize(1)
        cache.put("large", entity)
        assertEquals(0, cache.stats().entryCount)
        assertFalse(entity.isReleased)
        val view = SVGAImageView(context)
        view.setImageDrawable(SVGADrawable(entity))
        assertTrue(entity.isBoundToActiveView)
        view.setImageDrawable(null)
        assertTrue(entity.isReleased)
    }

    @Test
    fun concurrentSameKeyInputStreamsShareOneDecodeAndCloseJoinedStream() {
        val executor = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue())
        SVGAParser.setThreadPoolExecutor(executor)
        try {
            val bytes = ByteArrayOutputStream().use { out ->
                DeflaterOutputStream(out).use { it.write(MovieEntity.ADAPTER.encode(testMovie())) }
                out.toByteArray()
            }
            val results = mutableListOf<SVGAVideoEntity>()
            val callback = object : SVGAParser.ParseCompletion {
                override fun onComplete(videoItem: SVGAVideoEntity) { results.add(videoItem) }
                override fun onError() { fail("Unexpected decode error") }
            }
            val key = "same-key"
            var joinedClosed = false
            val joined = object : ByteArrayInputStream(byteArrayOf()) {
                override fun close() { joinedClosed = true; super.close() }
            }
            SVGAParser(context).decodeFromInputStream(ByteArrayInputStream(bytes), key, callback, closeInputStream = true)
            SVGAParser(context).decodeFromInputStream(joined, key, callback, closeInputStream = true)
            assertTrue(joinedClosed)
            executor.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(2, results.size)
            assertSame(results[0], results[1])
        } finally {
            SVGAParser.setThreadPoolExecutor(Executors.newFixedThreadPool(4) as ThreadPoolExecutor)
            executor.shutdownNow()
        }
    }

    @Test
    fun svgaImageViewBindsAndUnbindsCompatEntityWithCliffDrop() {
        val dummyFile = File(context.cacheDir, "test_cache_view")
        dummyFile.mkdirs()
        val entity = SVGAVideoEntity(testMovie(), dummyFile)

        val imageView = SVGAImageView(context)
        imageView.setVideoItem(entity)
        assertTrue(entity.isBoundToActiveView)

        // Setting null unbinds and, because not cached, releases immediately
        imageView.setVideoItem(null)
        assertFalse(entity.isBoundToActiveView)
        assertTrue(entity.isReleased)
    }

    @Test
    fun svgaImageViewClearReleasesUncachedEntity() {
        val dummyFile = File(context.cacheDir, "test_cache_clear")
        dummyFile.mkdirs()
        val entity = SVGAVideoEntity(testMovie(), dummyFile)

        val imageView = SVGAImageView(context)
        imageView.setVideoItem(entity)
        assertTrue(entity.isBoundToActiveView)

        imageView.clear()
        assertFalse(entity.isBoundToActiveView)
        assertTrue(entity.isReleased)
    }

    @Test
    fun svgaImageViewAppointFrameAndLifecycleAPIs() {
        val dummyFile = File(context.cacheDir, "test_cache_appoint")
        dummyFile.mkdirs()
        val entity = SVGAVideoEntity(testMovie(), dummyFile)

        val imageView = SVGAImageView(context)
        imageView.startAfterAttached = true
        assertTrue(imageView.startAfterAttached)

        imageView.startAnimationFromAppointFrame(entity, 3)
        assertTrue(entity.isBoundToActiveView)

        imageView.startAnimationFromAppointFrame(5)
        imageView.clear()
        assertTrue(entity.isReleased)
    }

    @Test
    fun svgaSoundManagerAndActivitiesCacheJavaCompat() {
        SVGASoundManager.init()
        assertTrue(SVGASoundManager.isInit())
        SVGASoundManager.setVolume(0.5f)

        val dummyFile = File(context.cacheDir, "test_cache_sound")
        dummyFile.mkdirs()
        val entity = SVGAVideoEntity(testMovie(), dummyFile)
        SVGASoundManager.setVolume(0f, entity)

        entity.clearAudioList()
        entity.clearCallback()

        assertNotNull(SVGAActivitiesCache.instance)
        assertNotNull(SVGAActivitiesCache.Companion.instance)
        SVGAActivitiesCache.instance.setMaxSize(10 * 1024 * 1024)
        SVGAActivitiesCache.instance.trimCache(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)

        val simpleCallback = object : SVGASimpleCallback() {
            var stepCalled = false
            override fun onStep(frame: Int, percentage: Double) {
                stepCalled = true
            }
        }
        val imageView = SVGAImageView(context)
        imageView.callback = simpleCallback
        simpleCallback.onStep(1, 0.1)
        assertTrue(simpleCallback.stepCalled)

        entity.clear()
    }

    @Test
    fun sharedParserAndCompatTypesAreAccessible() {
        val parser = SVGAParser.shareParser()
        assertNotNull(parser)

        val player = SVGAPlayer(context)
        assertNotNull(player)

        val dynamic = SVGADynamicEntity()
        assertNotNull(dynamic)

        val dummyFile = File(context.cacheDir, "test_cache_drawable")
        dummyFile.mkdirs()
        val entity = SVGAVideoEntity(testMovie(), dummyFile)
        val drawable = SVGADrawable(entity, dynamic)
        assertNotNull(drawable)

        val drawer = com.opensource.svgaplayer.drawer.SVGACanvasDrawer(entity, dynamic)
        assertNotNull(drawer)
        val bitmap = android.graphics.Bitmap.createBitmap(100, 100, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        drawer.drawFrame(canvas, 0)
        entity.clear()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun parserMemoryCacheUsesLegacyCacheKey() {
        val executor = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue())
        SVGAParser.setThreadPoolExecutor(executor)
        try {
            val pngBytes = ByteArrayOutputStream().use { out ->
                val bmp = Bitmap.createBitmap(128, 64, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.BLUE)
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                bmp.recycle()
                out.toByteArray()
            }
            val movie = MovieEntity.Builder()
                .version("2.0")
                .params(MovieParams.Builder().viewBoxWidth(128f).viewBoxHeight(64f).fps(20).frames(10).build())
                .images(mapOf("img" to pngBytes.toByteString()))
                .build()
            val svgaBytes = ByteArrayOutputStream().use { out ->
                DeflaterOutputStream(out).use { it.write(MovieEntity.ADAPTER.encode(movie)) }
                out.toByteArray()
            }

            val parser = SVGAParser(context)
            val cacheKey = "legacy-key-${UUID.randomUUID()}"
            val results = mutableListOf<SVGAVideoEntity>()
            val callback = object : SVGAParser.ParseCompletion {
                override fun onComplete(videoItem: SVGAVideoEntity) {
                    results.add(videoItem)
                }

                override fun onError() {
                    fail("Unexpected parse error")
                }
            }

            parser.setFrameSize(64, 32)
            parser.decodeFromInputStream(ByteArrayInputStream(svgaBytes), cacheKey, callback, closeInputStream = true)
            executor.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()

            assertNotNull(SVGAActivitiesCache.instance.get(cacheKey))

            // Second decode hits its exact sampled variant; the raw legacy accessor still works.
            parser.decodeFromInputStream(ByteArrayInputStream(svgaBytes), cacheKey, callback, closeInputStream = true)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(2, results.size)
            assertSame(results[0], results[1])
            assertEquals(64, results[0].bitmaps.getValue("img").width)

            SVGAActivitiesCache.instance.remove(cacheKey)
            assertNull(SVGAActivitiesCache.instance.get(cacheKey))
        } finally {
            SVGAParser.setThreadPoolExecutor(Executors.newFixedThreadPool(4) as ThreadPoolExecutor)
            executor.shutdownNow()
        }
    }
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun differentSamplingSizesNeverJoinOrHitAnotherVariant() {
        val executor = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue())
        SVGAParser.setThreadPoolExecutor(executor)
        val gate = CountDownLatch(1)
        try {
            // Keep every distinct decode queued until all variants and joins are
            // submitted, so this checks coalescing and immutable request settings.
            executor.execute { check(gate.await(5, TimeUnit.SECONDS)) }
            val image = Bitmap.createBitmap(128, 64, Bitmap.Config.ARGB_8888)
            val png = ByteArrayOutputStream().use {
                image.eraseColor(Color.BLUE)
                image.compress(Bitmap.CompressFormat.PNG, 100, it)
                it.toByteArray().toByteString()
            }
            image.recycle()
            val movie = MovieEntity.Builder()
                .version("2.0")
                .params(MovieParams.Builder().viewBoxWidth(128f).viewBoxHeight(64f).fps(20).frames(10).build())
                .images(mapOf("img" to png))
                .build()
            val bytes = ByteArrayOutputStream().use { out ->
                DeflaterOutputStream(out).use { it.write(MovieEntity.ADAPTER.encode(movie)) }
                out.toByteArray()
            }
            val key = "sample-variants-${UUID.randomUUID()}"
            val parser = SVGAParser(context)
            val secondParser = SVGAParser(context)
            val results = mutableMapOf<String, SVGAVideoEntity>()
            val errors = mutableListOf<String>()

            fun submit(label: String, selected: SVGAParser, width: Int, height: Int, skipInput: Boolean = false) {
                selected.setFrameSize(width, height)
                val input = if (skipInput) {
                    object : ByteArrayInputStream(bytes) {
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            throw AssertionError("Shared request unexpectedly read its input: $label")
                        }
                    }
                } else ByteArrayInputStream(bytes)
                selected.decodeFromInputStream(input, key, object : SVGAParser.ParseCompletion {
                    override fun onComplete(videoItem: SVGAVideoEntity) {
                        results[label] = videoItem
                    }
                    override fun onError() { errors += label }
                }, closeInputStream = true)
            }

            submit("small", parser, 64, 32)
            submit("original", parser, 0, 0)
            submit("tiny", parser, 32, 16)
            submit("smallJoin", secondParser, 64, 32, skipInput = true)
            // A non-positive dimension also disables sampling in the core decoder.
            submit("originalJoin", secondParser, 0, 100, skipInput = true)
            gate.countDown()
            executor.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue(errors.isEmpty())
            assertEquals(5, results.size)
            val small = results.getValue("small")
            val original = results.getValue("original")
            val tiny = results.getValue("tiny")
            assertEquals(64, small.bitmaps.getValue("img").width)
            assertEquals(128, original.bitmaps.getValue("img").width)
            assertEquals(32, tiny.bitmaps.getValue("img").width)
            assertNotSame(small, original)
            assertNotSame(tiny, small)
            assertSame(small, results["smallJoin"])
            assertSame(original, results["originalJoin"])

            // Subsequent cache hits select exact dimensions, even after another
            // parser uses a different variant. The legacy accessor prefers original.
            submit("tinyHit", parser, 32, 16, skipInput = true)
            submit("originalHit", parser, 0, 0, skipInput = true)
            submit("smallHit", secondParser, 64, 32, skipInput = true)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(errors.isEmpty())
            assertSame(tiny, results["tinyHit"])
            assertSame(original, results["originalHit"])
            assertSame(small, results["smallHit"])
            val cache = SVGAActivitiesCache.instance
            assertEquals(3, cache.stats().entryCount)
            assertSame(original, cache.get(key))
            cache.acquire(key)!!.use { assertSame(original, it.value) }
            cache.remove(key)
            assertNull(cache.get(key))
            assertEquals(0, cache.stats().entryCount)
            assertTrue(original.isReleased)
            assertTrue(small.isReleased)
            assertTrue(tiny.isReleased)
        } finally {
            gate.countDown()
            SVGAParser.setThreadPoolExecutor(Executors.newFixedThreadPool(4) as ThreadPoolExecutor)
            executor.shutdownNow()
        }
    }

    @Test
    fun parserLookupKeepsDeliveryPinnedAcrossCacheRemovalAndTemporaryPinRetirement() {
        val cache = SVGAActivitiesCache.instance
        val rawKey = "deferred-pin-${UUID.randomUUID()}"
        val entity = SVGAVideoEntity(testMovie(), File(context.cacheDir, rawKey))
        cache.put(rawKey, entity)
        val lookup = checkNotNull(cache.beginDelivery(CompatCacheKey(rawKey)))
        assertSame(entity, lookup.entity)
        cache.remove(rawKey)
        assertFalse(entity.isReleased)
        lookup.close()
        assertFalse(entity.isReleased)
        lookup.entity!!.finishDelivery(delivered = false)
        assertTrue(entity.isReleased)
    }

    @Test
    fun xmlOwnedCompatWrapperTransfersResourcesAndReleasesAfterResourceReplacement() {
        val controller = Robolectric.buildActivity(android.app.Activity::class.java).setup()
        val activity = controller.get()
        val root = android.widget.FrameLayout(activity)
        activity.setContentView(root)
        SVGACache.onCreate(activity)
        val url = "https://example.invalid/${UUID.randomUUID()}.svga"
        val cached = SVGACache.buildSvgaFile(SVGACache.buildCacheKey(url))
        val executor = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue())
        SVGAParser.setThreadPoolExecutor(executor)
        try {
            DeflaterOutputStream(cached.outputStream()).use {
                it.write(MovieEntity.ADAPTER.encode(testMovie()))
            }
            val attrs = Robolectric.buildAttributeSet()
                .addAttribute(dev.svganext.player.R.attr.source, url)
                .addAttribute(dev.svganext.player.R.attr.autoPlay, "false")
                .build()
            val xml = SVGAImageView(activity, attrs)
            root.addView(xml, android.widget.FrameLayout.LayoutParams(100, 100))
            controller.visible()
            executor.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            val loaded = (xml.drawable as dev.svganext.player.SVGADrawable).videoItem as SVGAVideoEntity
            assertTrue(loaded.isBoundToActiveView)
            assertFalse(loaded.isReleased)
            xml.setImageResource(android.R.drawable.ic_menu_help)
            assertFalse(loaded.isBoundToActiveView)
            assertTrue(loaded.isReleased)
            assertNotNull(xml.drawable)
            xml.clear()
        } finally {
            controller.pause().stop().destroy()
            executor.shutdownNow()
            SVGAParser.setThreadPoolExecutor(Executors.newFixedThreadPool(4) as ThreadPoolExecutor)
            cached.delete()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

}
