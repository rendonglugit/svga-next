// SPDX-License-Identifier: Apache-2.0
package dev.svganext.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import dev.svganext.player.proto.FrameEntity
import dev.svganext.player.proto.Layout
import dev.svganext.player.proto.MovieEntity
import dev.svganext.player.proto.MovieParams
import dev.svganext.player.proto.SpriteEntity
import dev.svganext.player.proto.Transform
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.ArrayDeque
import java.util.concurrent.Executor
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class DynamicImageAndHitAreaTest {
    @get:Rule val temp = TemporaryFolder()

    private class ManualExecutor : Executor {
        private val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { tasks.addLast(command) }
        fun runNext() = tasks.removeFirst().run()
    }

    private class ImageConnection(url: URL, val bytes: ByteArray) : HttpURLConnection(url) {
        var disconnected = false
        var opened = false
        override fun connect() { opened = true }
        override fun usingProxy() = false
        override fun disconnect() { disconnected = true }
        override fun getResponseCode() = HttpURLConnection.HTTP_OK
        override fun getInputStream() = ByteArrayInputStream(bytes)
        override fun getContentLength() = -1 // force streaming size check
    }

    private fun bitmap(color: Int): Bitmap =
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun png(color: Int): ByteArray {
        val bitmap = bitmap(color)
        return try {
            ByteArrayOutputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally { bitmap.recycle() }
    }

    @Test fun newerUrlAndBitmapReplacementsInvalidateQueuedOldResults() {
        val queue = ManualExecutor()
        val created = ArrayList<ImageConnection>()
        val red = png(Color.RED)
        val blue = png(Color.BLUE)
        val dynamic = SVGADynamicEntity({ queue }) { url ->
            ImageConnection(url, if (url.path == "/old") red else blue).also(created::add)
        }
        val baseline = DecodeBudget.reservedBytes()
        val local = bitmap(Color.GREEN)
        try {
            dynamic.setDynamicImage("https://example.invalid/old", "avatar")
            queue.runNext() // old bitmap is now waiting for main-thread delivery
            assertNull(dynamic.dynamicImage["avatar"])
            assertTrue(DecodeBudget.reservedBytes() > baseline)
            dynamic.setDynamicImage("https://example.invalid/new", "avatar")
            assertEquals(baseline, DecodeBudget.reservedBytes()) // old pending result retired immediately
            queue.runNext()
            shadowOf(Looper.getMainLooper()).idle()
            val delivered = dynamic.dynamicImage.getValue("avatar")
            assertEquals(Color.BLUE, delivered.getPixel(0, 0))
            assertEquals(baseline, DecodeBudget.reservedBytes())
            assertTrue(created.all { it.opened && it.disconnected && it.readTimeout == 20_000 })

            dynamic.setDynamicImage("https://example.invalid/old", "avatar")
            queue.runNext()
            dynamic.setDynamicImage(local, "avatar")
            shadowOf(Looper.getMainLooper()).idle()
            assertSame(local, dynamic.dynamicImage["avatar"])
            assertFalse(local.isRecycled)
            assertEquals(baseline, DecodeBudget.reservedBytes())
            delivered.recycle()
        } finally {
            dynamic.clearDynamicObjects()
            local.recycle()
        }
    }

    @Test fun clearCancelsQueuedAndUndeliveredImagesAcrossKeys() {
        val queue = ManualExecutor()
        val bytes = png(Color.RED)
        val created = ArrayList<ImageConnection>()
        val dynamic = SVGADynamicEntity({ queue }) { url -> ImageConnection(url, bytes).also(created::add) }
        val baseline = DecodeBudget.reservedBytes()
        dynamic.setDynamicImage("https://example.invalid/a", "a")
        dynamic.setDynamicImage("https://example.invalid/b", "b")
        queue.runNext()
        dynamic.clearDynamicObjects()
        queue.runNext() // cancelled FutureTask never opens its connection
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(dynamic.dynamicImage.isEmpty())
        assertEquals(1, created.size)
        assertEquals(baseline, DecodeBudget.reservedBytes())
    }

    @Test fun cancellingRunningDownloadDisconnectsAndNeverInstallsLateResult() {
        val readStarted = CountDownLatch(1)
        val disconnected = AtomicBoolean(false)
        val allowRead = CountDownLatch(1)
        val workerDone = CountDownLatch(1)
        val executor = Executor { command ->
            Thread {
                try { command.run() }
                finally { workerDone.countDown() }
            }.start()
        }
        val bytes = png(Color.RED)
        val dynamic = SVGADynamicEntity({ executor }) { url ->
            object : HttpURLConnection(url) {
                override fun connect() {}
                override fun disconnect() {
                    disconnected.set(true)
                    allowRead.countDown()
                }
                override fun usingProxy() = false
                override fun getResponseCode() = HttpURLConnection.HTTP_OK
                override fun getContentLength() = -1
                override fun getInputStream() = object : InputStream() {
                    val source = ByteArrayInputStream(bytes)
                    override fun read() = source.read()
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        readStarted.countDown()
                        // Simulate an HTTP read that does not respond immediately
                        // to interruption, but eventually exits on disconnect.
                        try { allowRead.await(5, TimeUnit.SECONDS) }
                        catch (_: InterruptedException) {}
                        return source.read(buffer, offset, length)
                    }
                }
            }
        }
        val baseline = DecodeBudget.reservedBytes()
        try {
            dynamic.setDynamicImage("https://example.invalid/running", "avatar")
            assertTrue(readStarted.await(5, TimeUnit.SECONDS))
            dynamic.clearDynamicObjects()
            assertTrue(workerDone.await(5, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(disconnected.get())
            assertNull(dynamic.dynamicImage["avatar"])
            assertEquals(baseline, DecodeBudget.reservedBytes())
        } finally {
            allowRead.countDown()
            dynamic.clearDynamicObjects()
            workerDone.await(5, TimeUnit.SECONDS)
        }
    }

    @Test fun invalidOrOversizedRemoteImagePreservesCallerBitmapAndBudget() {
        val queue = ManualExecutor()
        val dynamic = SVGADynamicEntity({ queue }) { url -> ImageConnection(url, ByteArray(128)) }
        val local = bitmap(Color.GREEN)
        val old = SVGAParser.currentDecodeLimits()
        val baseline = DecodeBudget.reservedBytes()
        try {
            dynamic.setDynamicImage(local, "avatar")
            SVGAParser.setDecodeLimits(old.copy(maxInputBytes = 64))
            dynamic.setDynamicImage("https://example.invalid/a", "avatar")
            queue.runNext()
            shadowOf(Looper.getMainLooper()).idle()
            assertSame(local, dynamic.dynamicImage["avatar"])
            assertEquals(baseline, DecodeBudget.reservedBytes())
            assertFalse(local.isRecycled)
        } finally {
            SVGAParser.setDecodeLimits(old)
            dynamic.clearDynamicObjects()
            local.recycle()
        }
    }

    @Test fun rotatedMirroredHiddenAndMissingLayersUseCurrentDrawableGeometry() {
        val root = temp.newFolder()
        val key = "avatar"
        fun frame(transform: Transform, alpha: Float = 1f) =
            FrameEntity(alpha, Layout(0f, 0f, 20f, 10f), transform, null, emptyList())
        val rotate = Transform(0.70710677f, 0.70710677f, -0.70710677f, 0.70710677f, 40f, 20f)
        val mirror = Transform(-1f, 0f, 0f, 1f, 60f, 20f)
        val movie = MovieEntity("2.0", MovieParams(100f, 100f, 20, 3), emptyMap(),
            listOf(SpriteEntity(key, listOf(frame(rotate), frame(mirror), frame(mirror, 0f)), null)), emptyList())
        val video = SVGAVideoEntity(movie, root)
        val sprite = bitmap(Color.RED)
        val output = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        val dynamic = SVGADynamicEntity().apply { setClickArea(key) }
        video.imageMap[key] = sprite
        val drawable = SVGADrawable(video, dynamic).apply { cleared = false }
        val canvas = Canvas(output)
        try {
            drawable.draw(canvas)
            assertEquals(key, drawable.hitTest(43.5f, 30.5f))
            assertNull(drawable.hitTest(34f, 21f)) // inside AABB, outside rotated image
            assertArrayEquals(intArrayOf(32, 20, 55, 42), dynamic.mClickMap[key])
            drawable.drawFrame(canvas, 1) // off-screen query must not overwrite live hit geometry
            assertEquals(key, drawable.hitTest(43.5f, 30.5f))
            assertNull(drawable.hitTest(59f, 21f))

            drawable.currentFrame = 1
            drawable.draw(canvas)
            assertEquals(key, drawable.hitTest(50f, 25f))
            assertNull(drawable.hitTest(61f, 25f))
            assertArrayEquals(intArrayOf(40, 20, 60, 30), dynamic.mClickMap[key])
            dynamic.setHidden(true, key)
            assertNull(drawable.hitTest(50f, 25f))
            drawable.draw(canvas)
            assertTrue(dynamic.mClickMap.isEmpty())
            dynamic.setHidden(false, key)
            assertNull(drawable.hitTest(50f, 25f))
            drawable.draw(canvas)
            assertEquals(key, drawable.hitTest(50f, 25f))
            drawable.currentFrame = 2
            drawable.draw(canvas)
            assertNull(drawable.hitTest(50f, 25f))
            assertTrue(dynamic.mClickMap.isEmpty())

            drawable.currentFrame = 1
            drawable.draw(canvas)
            assertEquals(key, drawable.hitTest(50f, 25f))
            dynamic.clearDynamicObjects()
            dynamic.setClickArea(key)
            assertNull(drawable.hitTest(50f, 25f)) // registration re-created before next draw
            drawable.draw(canvas)
            assertEquals(key, drawable.hitTest(50f, 25f))
        } finally {
            drawable.clear()
            video.clear()
            output.recycle()
        }
    }
}
