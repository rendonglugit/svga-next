// SPDX-License-Identifier: Apache-2.0
package dev.svganext.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import dev.svganext.player.drawer.SGVADrawer
import dev.svganext.player.drawer.SVGACanvasDrawer
import dev.svganext.player.proto.FrameEntity
import dev.svganext.player.proto.Layout
import dev.svganext.player.proto.MovieEntity
import dev.svganext.player.proto.MovieParams
import dev.svganext.player.proto.SpriteEntity
import dev.svganext.player.proto.Transform
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RendererScratchTest {
    @get:Rule val temp = TemporaryFolder()

    private fun frame(width: Float, x: Float = 0f, alpha: Float = 1f) =
        FrameEntity(alpha, Layout(0f, 0f, width, 8f),
            Transform(1f, 0f, 0f, 1f, x, 0f), null, emptyList())

    private fun video(sprites: List<SpriteEntity>) = SVGAVideoEntity(
        MovieEntity("2.0", MovieParams(20f, 8f, 20, 2), emptyMap(), sprites, emptyList()), temp.root)

    @Test fun scratchSlotsReuseIdentityWithoutRetainingReleasedFrameOrStaleMask() {
        val video = video(listOf(
            SpriteEntity("a.matte", listOf(frame(4f)), null),
            SpriteEntity("b", listOf(frame(8f), frame(8f, alpha = 0f)), "a.matte"),
            SpriteEntity("c", listOf(frame(4f), frame(4f, 8f)), "a.matte")))
        val drawer = SGVADrawer(video)
        val first = drawer.requestFrameSprites(0)
        val mask = first[0]
        val c = first[2]
        drawer.rememberMatte(mask)
        assertSame(mask, drawer.findMatte(c))
        drawer.releaseFrameSprites(first)
        assertNull(mask.frame)
        assertNull(c.frame)
        val second = drawer.requestFrameSprites(1)
        assertSame(first, second)
        assertEquals(1, second.size)
        assertSame(c, second.single())
        assertNull(drawer.findMatte(c))
        assertEquals(8f, c.frameEntity.frameData[2], 0f)
        drawer.releaseFrameSprites(second)
        video.clear()
        assertTrue(drawer.requestFrameSprites(0).isEmpty())
    }

    @Test fun matteGroupsKeepOrderAndMissingMaskDoesNotReusePreviousFrame() {
        val video = video(listOf(
            SpriteEntity("first.matte", listOf(frame(3f), frame(3f, alpha = 0f)), null),
            SpriteEntity("second.matte", listOf(frame(3f, 8f)), null),
            SpriteEntity("red", listOf(frame(6f), frame(6f)), "first.matte"),
            SpriteEntity("green", listOf(frame(6f, 8f), frame(6f, 8f)), "second.matte"),
            SpriteEntity("blue", listOf(frame(4f, 16f), frame(4f, 16f)), null)))
        fun bitmap(color: Int) = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        video.imageMap["first"] = bitmap(Color.WHITE)
        video.imageMap["second"] = bitmap(Color.WHITE)
        video.imageMap["red"] = bitmap(Color.RED)
        video.imageMap["green"] = bitmap(Color.GREEN)
        video.imageMap["blue"] = bitmap(Color.BLUE)
        val output = Bitmap.createBitmap(20, 8, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val drawable = SVGADrawable(video).apply { antiAlias = false }
        try {
            val count = canvas.saveCount
            drawable.drawFrame(canvas, 0)
            assertEquals(Color.RED, output.getPixel(1, 4))
            assertEquals(Color.TRANSPARENT, output.getPixel(4, 4))
            assertEquals(Color.GREEN, output.getPixel(9, 4))
            assertEquals(Color.TRANSPARENT, output.getPixel(12, 4))
            assertEquals(Color.BLUE, output.getPixel(18, 4))
            assertEquals(count, canvas.saveCount)
            output.eraseColor(Color.TRANSPARENT)
            drawable.drawFrame(canvas, 1)
            assertEquals(Color.TRANSPARENT, output.getPixel(1, 4))
            assertEquals(Color.GREEN, output.getPixel(12, 4))
            assertEquals(Color.BLUE, output.getPixel(18, 4))
            assertEquals(count, canvas.saveCount)
        } finally {
            drawable.clear()
            video.clear()
            output.recycle()
        }
    }

    @Test fun dashCacheIsExactBoundedAndClears() {
        val cache = SVGACanvasDrawer.DashEffectCache()
        val first = cache.get(3f, 2f, 0f)
        assertSame(first, cache.get(3f, 2f, 0f))
        assertNotSame(first, cache.get(3.01f, 2f, 0f))
        for (index in 0..16) cache.get(5f + index, 2f, 0f)
        assertNotSame(first, cache.get(3f, 2f, 0f))
        val last = cache.get(3f, 2f, 0f)
        cache.clear()
        assertNotSame(last, cache.get(3f, 2f, 0f))
    }
}
