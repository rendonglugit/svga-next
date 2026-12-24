// SPDX-License-Identifier: Apache-2.0
package dev.svganext.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import dev.svganext.player.proto.FrameEntity
import dev.svganext.player.proto.Layout
import dev.svganext.player.proto.MovieEntity
import dev.svganext.player.proto.MovieParams
import dev.svganext.player.proto.SpriteEntity
import dev.svganext.player.proto.Transform
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RendererLifecycleTest {
    @get:Rule val temp = TemporaryFolder()

    private fun frame(width: Float, x: Float = 0f) =
        FrameEntity(1f, Layout(0f, 0f, width, 8f),
            Transform(1f, 0f, 0f, 1f, x, 0f), null, emptyList())

    private fun video(matte: Boolean = false): SVGAVideoEntity {
        val sprites = mutableListOf<SpriteEntity>()
        if (matte) sprites += SpriteEntity("mask.matte", listOf(frame(3f)), null)
        sprites += SpriteEntity("first", listOf(frame(6f)), if (matte) "mask.matte" else null)
        sprites += SpriteEntity("second", listOf(frame(6f, 8f)), null)
        val video = SVGAVideoEntity(MovieEntity("2.0", MovieParams(16f, 8f, 20, 1),
            emptyMap(), sprites, emptyList()), temp.root)
        fun bitmap(color: Int) = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        if (matte) video.imageMap["mask"] = bitmap(Color.WHITE)
        video.imageMap["first"] = bitmap(Color.RED)
        video.imageMap["second"] = bitmap(Color.BLUE)
        return video
    }

    @Test fun clearInsideCustomDrawerAbortsFollowingSpritesAndAllowsLaterInspection() {
        val video = video()
        val dynamic = SVGADynamicEntity().apply { setClickArea(listOf("first", "second")) }
        val drawable = SVGADrawable(video, dynamic).apply { cleared = false; antiAlias = false }
        val output = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        var sizedCalls = 0
        dynamic.setDynamicDrawer({ c, _ ->
            c.save()
            c.translate(9f, 2f)
            drawable.clear()
            true
        }, "first")
        dynamic.setDynamicDrawerSized({ _, _, _, _ -> sizedCalls++; true }, "first")
        try {
            val saveCount = canvas.saveCount
            drawable.draw(canvas)
            assertEquals(saveCount, canvas.saveCount)
            assertTrue(drawable.cleared)
            assertNull(drawable.hitTest(1f, 4f))
            assertTrue(dynamic.mClickMap.isEmpty())
            assertEquals(Color.TRANSPARENT, output.getPixel(9, 4))
            assertEquals(0, sizedCalls)
            dynamic.clearDynamicObjects()
            output.eraseColor(Color.TRANSPARENT)
            drawable.drawFrame(canvas, 0)
            assertEquals(Color.RED, output.getPixel(1, 4))
            assertEquals(Color.BLUE, output.getPixel(9, 4))
        } finally { drawable.clear(); video.clear(); output.recycle() }
    }

    @Test fun rebindInsideOldViewDrawableAbortsOldTraversal() {
        val old = video()
        val replacement = video()
        val view = SVGAImageView(RuntimeEnvironment.getApplication())
        val dynamic = SVGADynamicEntity()
        view.setVideoItem(old, dynamic)
        val previous = view.drawable as SVGADrawable
        previous.cleared = false
        dynamic.setDynamicDrawer({ _, _ ->
            view.setVideoItem(replacement)
            old.clear()
            true
        }, "first")
        val output = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888)
        try {
            previous.draw(Canvas(output))
            assertSame(replacement, (view.drawable as SVGADrawable).videoItem)
            assertTrue(previous.cleared)
            assertEquals(Color.TRANSPARENT, output.getPixel(9, 4))
        } finally { view.clear(); old.clear(); replacement.clear(); output.recycle() }
    }

    @Test fun nestedDrawDoesNotReplaceOuterScratchAndThrowRestoresMatteCanvas() {
        val video = video(matte = true)
        val dynamic = SVGADynamicEntity().apply { setClickArea("first") }
        val drawable = SVGADrawable(video, dynamic).apply { cleared = false; antiAlias = false }
        val output = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888)
        val nested = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        try {
            var calls = 0
            dynamic.setDynamicDrawer({ _, _ ->
                calls++
                drawable.drawFrame(Canvas(nested), 0)
                true
            }, "first")
            drawable.draw(canvas)
            assertEquals(1, calls)
            assertEquals(Color.TRANSPARENT, nested.getPixel(1, 4))
            assertEquals(Color.RED, output.getPixel(1, 4))
            assertEquals(Color.TRANSPARENT, output.getPixel(4, 4))
            assertEquals(Color.BLUE, output.getPixel(9, 4))
            assertEquals("first", drawable.hitTest(1f, 4f))

            // The mask callback renders on a separate reusable bitmap Canvas.
            // Throw after an unbalanced save: neither that Canvas nor the main
            // Canvas may retain a transform or save stack into the next frame.
            dynamic.setDynamicDrawer({ c, _ ->
                c.save()
                c.translate(11f, 0f)
                throw IllegalStateException("expected")
            }, "mask.matte")
            val count = canvas.saveCount
            try {
                drawable.draw(canvas)
                fail("Expected custom draw exception")
            } catch (expected: IllegalStateException) {
                assertEquals("expected", expected.message)
            }
            assertEquals(count, canvas.saveCount)
            assertNull(drawable.hitTest(1f, 4f))
            dynamic.clearDynamicObjects()
            output.eraseColor(Color.TRANSPARENT)
            drawable.draw(canvas)
            assertEquals(Color.RED, output.getPixel(1, 4))
            assertEquals(Color.TRANSPARENT, output.getPixel(4, 4))
            assertEquals(Color.BLUE, output.getPixel(9, 4))
        } finally { drawable.clear(); video.clear(); output.recycle(); nested.recycle() }
    }

    private fun vectorMovie(color: String) = SVGAVideoEntity(JSONObject("""
        {"movie":{"viewBox":{"width":16,"height":8},"fps":20,"frames":1},
        "sprites":[{"imageKey":"vector","frames":[{"alpha":1,
        "layout":{"width":16,"height":8},"clipPath":"M 0 0 L 12 0 L 12 8 L 0 8 Z",
        "shapes":[{"type":"rect","args":{"x":1,"y":1,"width":8,"height":6,"cornerRadius":0},
        "styles":{"fill":$color}},{"type":"ellipse","args":{"x":12,"y":4,"radiusX":3,"radiusY":3},
        "styles":{"fill":[0,0,1,1]}}]}]}]}
    """.trimIndent()), temp.root)

    private fun render(entity: SVGAVideoEntity): IntArray {
        val bitmap = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888)
        val drawable = SVGADrawable(entity).apply { antiAlias = false }
        return try {
            drawable.drawFrame(Canvas(bitmap), 0)
            IntArray(16 * 8).also { bitmap.getPixels(it, 0, 16, 0, 0, 16, 8) }
        } finally { drawable.clear(); bitmap.recycle() }
    }

    @Test fun concurrentSharedAndIndependentVectorDrawablesMatchSerialPixels() {
        val red = "[1,0,0,1]"
        val green = "[0,1,0,1]"
        val expectedRed = vectorMovie(red).let { try { render(it) } finally { it.clear() } }
        val expectedGreen = vectorMovie(green).let { try { render(it) } finally { it.clear() } }
        assertEquals(Color.RED, expectedRed[3 * 16 + 3])
        assertEquals(Color.GREEN, expectedGreen[3 * 16 + 3])
        assertEquals(Color.TRANSPARENT, expectedRed[3 * 16 + 14])
        val workers = Executors.newFixedThreadPool(3)
        try {
            repeat(8) {
                val shared = vectorMovie(red)
                val independent = vectorMovie(green)
                try {
                    val barrier = CyclicBarrier(3)
                    val futures = listOf(shared, shared, independent).map { entity ->
                        workers.submit(Callable {
                            barrier.await(5, TimeUnit.SECONDS)
                            render(entity)
                        })
                    }
                    assertArrayEquals(expectedRed, futures[0].get(10, TimeUnit.SECONDS))
                    assertArrayEquals(expectedRed, futures[1].get(10, TimeUnit.SECONDS))
                    assertArrayEquals(expectedGreen, futures[2].get(10, TimeUnit.SECONDS))
                } finally { shared.clear(); independent.clear() }
            }
        } finally { workers.shutdownNow() }
    }
}
