// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.svganext.core.ResourceLease
import dev.svganext.player.SVGADrawable
import dev.svganext.player.SVGADynamicEntity
import dev.svganext.player.SVGAVideoEntity
import dev.svganext.runtime.ManagedSvgaImageView
import dev.svganext.runtime.SvgaConfig
import dev.svganext.runtime.SvgaLoader
import dev.svganext.runtime.SvgaRequest
import dev.svganext.runtime.SvgaSource
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Android framework smoke: actual parser, Canvas and attached Views; not a GPU benchmark. */
@RunWith(AndroidJUnit4::class)
class DeviceStabilityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val request = SvgaRequest(SvgaSource.Asset("dynamic_gift.svga"))

    @Test fun preparedAssetCoalescesAndRetainedLeasesSurviveEviction() {
        val loader = SvgaLoader(context, SvgaConfig(64L * 1024 * 1024))
        val results = mutableListOf<Result<ResourceLease<SVGAVideoEntity>>>()
        val done = CountDownLatch(2)
        try {
            instrumentation.runOnMainSync {
                repeat(2) { loader.load(request) { result -> results += result; done.countDown() } }
            }
            assertTrue("Timed out waiting for local asset", done.await(30, TimeUnit.SECONDS))
            val first = results[0].getOrThrow()
            val second = results[1].getOrThrow()
            val entity = first.value
            assertSame(entity, second.value)
            assertNotSame(first, second)
            assertEquals(1L, loader.diagnostics().startedDecodes)
            loader.clearMemoryCache()
            first.close()
            assertFalse(entity.isReleased)
            val bitmap = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888)
            val drawable = SVGADrawable(second.value)
            try {
                // This is actual Canvas rendering from the packaged fixture.
                drawable.drawFrame(Canvas(bitmap), entity.frames / 2, ImageView.ScaleType.FIT_CENTER)
                val pixels = IntArray(160 * 160)
                bitmap.getPixels(pixels, 0, 160, 0, 0, 160, 160)
                assertTrue("Fixture rendered no visible pixels", pixels.any { Color.alpha(it) != 0 })
            } finally {
                drawable.clear()
                bitmap.recycle()
            }
            second.close()
            assertTrue(entity.isReleased)
            assertEquals(0, loader.liveResourceStats().entityCount)
        } finally {
            instrumentation.runOnMainSync { results.forEach { it.getOrNull()?.close() } }
            loader.close()
        }
    }

    @Test fun actualAttachedViewsRebindAndReleaseIndependently() {
        val loader = SvgaLoader(context, SvgaConfig(64L * 1024 * 1024))
        val firstDraws = CountDownLatch(2)
        val failure = AtomicReference<Throwable?>()
        var first: ManagedSvgaImageView? = null
        var second: ManagedSvgaImageView? = null
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                scenario.onActivity { activity ->
                    val row = LinearLayout(activity)
                    activity.setContentView(row)
                    fun attach(): ManagedSvgaImageView = ManagedSvgaImageView(activity).apply {
                        autoPlay = false
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        layoutParams = LinearLayout.LayoutParams(120, 120)
                        onLoadError = { failure.set(it); firstDraws.countDown() }
                        onFirstFrameDrawn = { _, _ -> firstDraws.countDown() }
                        row.addView(this)
                        bind(loader, request)
                    }
                    first = attach()
                    second = attach()
                }
                assertTrue("Attached Views did not both draw", firstDraws.await(30, TimeUnit.SECONDS))
                failure.get()?.let { throw AssertionError("Asset load failed", it) }
                scenario.onActivity {
                    val first = checkNotNull(first)
                    val second = checkNotNull(second)
                    assertSame((first.drawable as SVGADrawable).videoItem, (second.drawable as SVGADrawable).videoItem)
                    loader.clearMemoryCache()
                    first.clearRequest()
                    assertNull(first.drawable)
                    assertFalse((second.drawable as SVGADrawable).videoItem.isReleased)
                    second.clearRequest()
                    assertNull(second.drawable)
                    assertEquals(0, loader.liveResourceStats().entityCount)
                }
                val returned = CountDownLatch(1)
                scenario.onActivity {
                    val first = checkNotNull(first)
                    first.viewportVisible = false
                    first.onFirstFrameDrawn = { _, _ -> returned.countDown() }
                    first.bind(loader, request)
                    assertNull(first.drawable)
                    first.viewportVisible = true
                }
                assertTrue("Visible rebind did not draw", returned.await(30, TimeUnit.SECONDS))
            } finally {
                scenario.onActivity {
                    first?.clearRequest()
                    second?.clearRequest()
                }
                loader.close()
            }
        }
    }

    @Test fun nativeCanvasCallbackClearAbortsSecondLayerAndRestoresCanvas() {
        val entity = SVGAVideoEntity(JSONObject("""
            {"movie":{"viewBox":{"width":16,"height":8},"fps":20,"frames":1},
             "sprites":[
               {"imageKey":"first","frames":[{"alpha":1,"layout":{"width":16,"height":8},
                 "shapes":[{"type":"rect","args":{"x":0,"y":0,"width":6,"height":8,"cornerRadius":0},"styles":{"fill":[1,0,0,1]}}]}]},
               {"imageKey":"second","frames":[{"alpha":1,"layout":{"width":16,"height":8},
                 "shapes":[{"type":"rect","args":{"x":8,"y":0,"width":6,"height":8,"cornerRadius":0},"styles":{"fill":[0,0,1,1]}}]}]}
             ]}
        """.trimIndent()), context.cacheDir)
        val dynamic = SVGADynamicEntity()
        val drawable = SVGADrawable(entity, dynamic)
        val bitmap = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        try {
            drawable.drawFrame(canvas, 0)
            assertEquals(Color.RED, bitmap.getPixel(3, 4))
            assertEquals(Color.BLUE, bitmap.getPixel(10, 4))
            bitmap.eraseColor(Color.TRANSPARENT)
            dynamic.setDynamicDrawer({ target, _ ->
                target.save()
                target.translate(3f, 0f)
                drawable.clear()
                true
            }, "first")
            val count = canvas.saveCount
            drawable.drawFrame(canvas, 0)
            assertEquals(count, canvas.saveCount)
            assertEquals(Color.TRANSPARENT, bitmap.getPixel(10, 4))
        } finally {
            drawable.clear()
            entity.clear()
            bitmap.recycle()
        }
    }
}
