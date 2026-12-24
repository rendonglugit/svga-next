// SPDX-License-Identifier: Apache-2.0
package dev.svganext.player

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import dev.svganext.player.proto.MovieEntity
import dev.svganext.player.proto.MovieParams
import dev.svganext.player.bitmap.SVGABitmapByteArrayDecoder
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch
import java.util.zip.DeflaterOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class P0ParserSafetyTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var original: ExecutorService
    private lateinit var executor: ThreadPoolExecutor
    private lateinit var parser: SVGAParser
    private var baseline = 0L

    @Before fun setup() {
        original = SVGAParser.threadPoolExecutor
        executor = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, LinkedBlockingQueue())
        SVGAParser.setThreadPoolExecutor(executor)
        parser = SVGAParser(RuntimeEnvironment.getApplication())
        baseline = DecodeBudget.reservedBytes()
    }

    @After fun teardown() {
        executor.shutdownNow()
        SVGAParser.threadPoolExecutor = original
        SVGAParser.setDecodeLimits(SvgaDecodeLimits())
    }

    private fun movie(images: Map<String, ByteString> = emptyMap()) =
        MovieEntity.Builder().version("2.0")
            .params(MovieParams.Builder().viewBoxWidth(64f).viewBoxHeight(64f).fps(20).frames(2).build())
            .images(images).build()

    private fun bytes(movie: MovieEntity): ByteArray = ByteArrayOutputStream().use { out ->
        DeflaterOutputStream(out).use { it.write(MovieEntity.ADAPTER.encode(movie)) }
        out.toByteArray()
    }

    private fun png(width: Int, height: Int): ByteArray = ByteArrayOutputStream().use { out ->
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.RED)
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            out.toByteArray()
        } finally { bitmap.recycle() }
    }

    private fun drain() {
        executor.submit {}.get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private class Observer : SVGAParser.ParseCompletion {
        val videos = ArrayList<SVGAVideoEntity>()
        val errors = ArrayList<Exception>()
        override fun onComplete(videoItem: SVGAVideoEntity) { videos += videoItem }
        override fun onError() { fail("Expected original error") }
        override fun onError(error: Exception) { errors += error }
    }

    @Test fun externalImageReferencesRemainInsideMaterialForJsonAndProtobuf() {
        val root = temp.newFolder()
        val material = root.resolve("material").apply { mkdir() }
        val image = root.resolve("outside.png").apply { writeBytes(png(8, 8)) }
        material.resolve("inside.png").writeBytes(image.readBytes())
        fun json(name: String) = JSONObject().apply {
            put("movie", JSONObject().put("fps", 20).put("frames", 2)
                .put("viewBox", JSONObject().put("width", 64).put("height", 64)))
            put("images", JSONObject().put("slot", name))
        }
        val valid = SVGAVideoEntity(json("inside.png"), material)
        valid.validateForPlayback()
        assertEquals(8, valid.bitmaps.getValue("slot").width)
        valid.clear()
        val bad = listOf(
            SVGAVideoEntity(json("../outside.png"), material),
            SVGAVideoEntity(json(image.absolutePath), material),
            SVGAVideoEntity(movie(mapOf("slot" to "../outside.png".encodeUtf8())), material),
            SVGAVideoEntity(movie(mapOf("../outside" to "missing".encodeUtf8())), material),
        )
        bad.forEach {
            assertThrows(IOException::class.java) { it.validateForPlayback() }
            assertTrue(it.bitmaps.isEmpty())
            it.clear()
        }
        assertTrue(image.isFile)
        assertThrows(IllegalArgumentException::class.java) { SVGACache.buildCacheDir("../outside") }
        assertThrows(IllegalArgumentException::class.java) { SVGACache.buildSvgaFile("/absolute") }
    }

    @Test fun sourcePixelAndAggregateBitmapLimitsRejectBeforePublicationWithoutResampling() {
        val data = png(16, 16)
        SVGAParser.setDecodeLimits(SvgaDecodeLimits(maxBitmapPixels = 255))
        DecodeBudget.open().use { scope ->
            assertThrows(DecodeLimitException::class.java) {
                SVGABitmapByteArrayDecoder.decodeBitmapFrom(data, 0, 0, scope)
            }
        }
        assertEquals(baseline, DecodeBudget.reservedBytes())
        SVGAParser.setDecodeLimits(SvgaDecodeLimits(maxBitmapPixels = 512, maxDecodedBitmapBytes = 1500))
        val key = UUID.randomUUID().toString()
        val rejected = Observer()
        val image = data.toByteString()
        parser.decodeFromInputStream(ByteArrayInputStream(bytes(movie(mapOf("a" to image, "b" to image)))),
            key, rejected, true)
        drain()
        assertEquals(1, rejected.errors.size)
        assertTrue(rejected.videos.isEmpty())
        assertTrue(rejected.errors.single().cause is DecodeLimitException)
        assertEquals(baseline, DecodeBudget.reservedBytes())
        val allowed = Observer()
        parser.decodeFromInputStream(ByteArrayInputStream(bytes(movie(mapOf("a" to image)))), key, allowed, true)
        drain()
        assertTrue(allowed.errors.isEmpty())
        assertEquals(16, allowed.videos.single().bitmaps.getValue("a").width)
        allowed.videos.single().clear()
        assertEquals(baseline, DecodeBudget.reservedBytes())
    }

    @Test fun sharedInFlightBudgetRejectsOvercommitAndReleasesOnLastClaim() {
        SVGAParser.setDecodeLimits(SvgaDecodeLimits(maxInFlightBytes = baseline + 100))
        val first = DecodeBudget.open()
        val queued = first.retain()
        first.reserve(80)
        first.close()
        try {
            DecodeBudget.open().use { second ->
                assertThrows(DecodeLimitException::class.java) { second.reserve(21) }
                second.reserve(20)
                assertEquals(baseline + 100, DecodeBudget.reservedBytes())
            }
            assertEquals(baseline + 80, DecodeBudget.reservedBytes())
        } finally { queued.close() }
        assertEquals(baseline, DecodeBudget.reservedBytes())
    }

    @Test fun sharedDownloadQueuedConsumerReleasesBudgetWhenCancelled() {
        val gate = CountDownLatch(1)
        executor.execute { gate.await(5, TimeUnit.SECONDS) }
        val valid = bytes(movie())
        try {
            parser.fileDownloader = object : SVGAParser.FileDownloader() {
                override fun resume(url: URL, complete: (InputStream) -> Unit, failure: (Exception) -> Unit): () -> Unit {
                    ByteArrayInputStream(valid).use(complete)
                    return {}
                }
            }
            val observer = Observer()
            val cancel = checkNotNull(parser.decodeFromURL(URL("https://example.invalid/${UUID.randomUUID()}"), observer))
            assertTrue(DecodeBudget.reservedBytes() > baseline)
            cancel()
            assertEquals(baseline, DecodeBudget.reservedBytes())
            gate.countDown()
            drain()
            assertTrue(observer.videos.isEmpty())
            assertTrue(observer.errors.isEmpty())
        } finally { gate.countDown() }
    }

    @Test fun corruptRawCacheEvictsOnlyBadDataAndNextRequestDownloads() {
        val url = URL("https://example.invalid/${UUID.randomUUID()}")
        val raw = SVGACache.buildSvgaFile(SVGACache.buildCacheKey(url))
        raw.writeBytes(byteArrayOf(1, 2, 3))
        var downloads = 0
        parser.fileDownloader = object : SVGAParser.FileDownloader() {
            override fun resume(url: URL, complete: (InputStream) -> Unit, failure: (Exception) -> Unit): () -> Unit {
                downloads++
                ByteArrayInputStream(bytes(movie())).use(complete)
                return {}
            }
        }
        try {
            val rejected = Observer()
            parser.decodeFromURL(url, rejected)
            drain()
            assertEquals(1, rejected.errors.size)
            assertFalse(raw.exists())
            assertEquals(0, downloads)
            val next = Observer()
            parser.decodeFromURL(url, next)
            drain()
            assertTrue(next.errors.isEmpty())
            assertEquals(1, downloads)
            next.videos.single().clear()
            assertEquals(baseline, DecodeBudget.reservedBytes())
        } finally { raw.delete() }
    }

    @Test fun fileModePublishesOnlyValidatedRawBytes() {
        // The singleton is initialized once per process; isolate the optional
        // FILE policy for this test without changing any other test's defaults.
        val field = SVGACache::class.java.getDeclaredField("type").apply { isAccessible = true }
        val previous = field.get(SVGACache)
        val key = UUID.randomUUID().toString()
        val raw = SVGACache.buildSvgaFile(key)
        val valid = bytes(movie())
        try {
            field.set(SVGACache, SVGACache.Type.FILE)
            val broken = Observer()
            parser.decodeFromInputStream(ByteArrayInputStream(byteArrayOf(1, 2, 3)), key, broken, true)
            drain()
            assertEquals(1, broken.errors.size)
            assertFalse(raw.exists())
            val ready = Observer()
            parser.decodeFromInputStream(ByteArrayInputStream(valid), key, ready, true)
            drain()
            assertTrue(ready.errors.isEmpty())
            assertArrayEquals(valid, raw.readBytes())
            ready.videos.single().clear()
            assertEquals(baseline, DecodeBudget.reservedBytes())
        } finally {
            field.set(SVGACache, previous)
            raw.delete()
        }
    }

    @Test fun validRawCacheSurvivesAdmissionRejection() {
        val key = UUID.randomUUID().toString()
        val raw = SVGACache.buildSvgaFile(key)
        val data = bytes(movie())
        raw.writeBytes(data)
        try {
            SVGAParser.setDecodeLimits(SvgaDecodeLimits(maxInputBytes = 1))
            val rejected = Observer()
            parser.decodeFromSVGAFileCacheKey(key, rejected, null)
            drain()
            assertEquals(1, rejected.errors.size)
            assertArrayEquals(data, raw.readBytes())
            SVGAParser.setDecodeLimits(SvgaDecodeLimits())
            val recovered = Observer()
            parser.decodeFromSVGAFileCacheKey(key, recovered, null)
            drain()
            assertTrue(recovered.errors.isEmpty())
            recovered.videos.single().clear()
            assertEquals(baseline, DecodeBudget.reservedBytes())
        } finally { raw.delete() }
    }
}
