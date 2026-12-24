// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.text.TextPaint
import dev.svganext.player.SVGADrawable
import dev.svganext.player.SVGADynamicEntity
import dev.svganext.player.SVGAParser
import dev.svganext.player.SVGAVideoEntity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class DynamicEntityTest {

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun shippedGiftFixtureHasActualNonTransparentMiddleFrame() {
        val context = RuntimeEnvironment.getApplication()
        val loader = dev.svganext.runtime.SvgaLoader(context)
        var result: Result<dev.svganext.core.ResourceLease<SVGAVideoEntity>>? = null
        val received = CountDownLatch(1)
        val handle = loader.load(dev.svganext.runtime.SvgaRequest(dev.svganext.runtime.SvgaSource.Asset("dynamic_gift.svga"))) {
            result = it
            received.countDown()
        }
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (result == null && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                if (received.await(10, TimeUnit.MILLISECONDS)) break
            }
            val lease = checkNotNull(result) { "No real fixture decode callback" }.getOrThrow()
            lease.use {
                val bitmap = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888)
                val drawable = SVGADrawable(lease.value)
                try {
                    drawable.drawFrame(Canvas(bitmap), lease.value.frames / 2, android.widget.ImageView.ScaleType.FIT_CENTER)
                    val pixels = IntArray(160 * 160)
                    bitmap.getPixels(pixels, 0, 160, 0, 0, 160, 160)
                    assertTrue("Shipped fixture must produce visible pixels", pixels.any { Color.alpha(it) != 0 })
                } finally { drawable.clear(); bitmap.recycle() }
            }
        } finally { handle.cancel(); loader.close() }
    }

    @Test
    fun dynamicGiftAssetLoadsAndReplacesAvatarAndNicknameCleanly() {
        val context = RuntimeEnvironment.getApplication()
        val inputStream = context.assets.open("dynamic_gift.svga")
        assertNotNull("dynamic_gift.svga must be present in assets", inputStream)

        var loadedVideo: SVGAVideoEntity? = null
        var parseError: Throwable? = null
        val latch = CountDownLatch(1)
        val parser = SVGAParser(context)
        parser.decodeFromInputStream(inputStream, "dynamic_gift_test", object : SVGAParser.ParseCompletion {
            override fun onComplete(videoItem: SVGAVideoEntity) {
                loadedVideo = videoItem
                latch.countDown()
            }
            override fun onError() {
                latch.countDown()
            }
            override fun onError(e: Exception) {
                parseError = e
                latch.countDown()
            }
        }, true)

        for (i in 0 until 50) {
            shadowOf(Looper.getMainLooper()).idle()
            if (latch.await(100, TimeUnit.MILLISECONDS)) break
        }
        shadowOf(Looper.getMainLooper()).idle()
        if (parseError != null) {
            throw AssertionError("Parse failed with error", parseError)
        }
        val video = checkNotNull(loadedVideo) { "Parsed SVGAVideoEntity should not be null" }

        assertEquals(600.0, video.videoSize.width, 0.01)
        assertEquals(200.0, video.videoSize.height, 0.01)
        assertEquals(60, video.frames)
        assertEquals(30, video.FPS)

        // Verify default keys in bitmaps
        assertTrue(video.bitmaps.containsKey("banner_bg"))
        assertTrue(video.bitmaps.containsKey("avatar"))
        assertTrue(video.bitmaps.containsKey("nickname"))
        assertTrue(video.bitmaps.containsKey("message"))
        assertTrue(video.bitmaps.containsKey("gift_icon"))

        // Create dynamic entity
        val dynamic = SVGADynamicEntity()

        // 1. Dynamic Text (Nickname & Message)
        val nickPaint = TextPaint().apply {
            color = Color.YELLOW
            textSize = 28f
            isAntiAlias = true
        }
        dynamic.setDynamicText("测试尊贵用户", nickPaint, "nickname")

        val msgPaint = TextPaint().apply {
            color = Color.WHITE
            textSize = 20f
            isAntiAlias = true
        }
        dynamic.setDynamicText("送出一台超级跑车 🏎️", msgPaint, "message")

        // 2. Dynamic Image (Avatar replacement)
        val customAvatar = Bitmap.createBitmap(110, 110, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.MAGENTA)
        }
        dynamic.setDynamicImage(customAvatar, "avatar")

        // 3. Dynamic Click Areas
        dynamic.setClickArea(listOf("avatar", "nickname", "gift_icon"))

        // 4. Render to Canvas via SVGADrawable
        val drawable = SVGADrawable(video, dynamic)
        val outputBitmap = Bitmap.createBitmap(600, 200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(outputBitmap)

        drawable.drawFrame(canvas, 0)

        // 5. Test SVGAImageView Touch Interaction with Dynamic Click Area
        val imageView = dev.svganext.player.SVGAImageView(context).apply {
            setImageDrawable(drawable)
            layout(0, 0, 600, 200)
        }
        var clickedKey: String? = null
        imageView.setOnAnimKeyClickListener(object : dev.svganext.player.SVGAClickAreaListener {
            override fun onClick(key: String) {
                clickedKey = key
            }
        })

        // Tap inside avatar area (around x=95, y=100)
        val downEventAvatar = android.view.MotionEvent.obtain(0L, 0L, android.view.MotionEvent.ACTION_DOWN, 95f, 100f, 0)
        // The preceding drawFrame was an off-screen inspection, not a visible View.
        imageView.onTouchEvent(downEventAvatar)
        assertNull("Cleared/off-screen drawable must not be clickable", clickedKey)
        imageView.stepToFrame(0, false)
        drawable.draw(canvas)
        imageView.onTouchEvent(downEventAvatar)
        assertEquals("avatar", clickedKey)

        // Tap inside nickname area (around x=250, y=75)
        clickedKey = null
        val downEventNick = android.view.MotionEvent.obtain(0L, 0L, android.view.MotionEvent.ACTION_DOWN, 250f, 75f, 0)
        imageView.onTouchEvent(downEventNick)
        assertEquals("nickname", clickedKey)

        // Cleanup
        drawable.clear()
        video.clear()
        outputBitmap.recycle()
        customAvatar.recycle()
        downEventAvatar.recycle()
        downEventNick.recycle()
    }

    @Test
    fun kingsetOfficialAssetLoadsAndReplacesAvatar99AndBannerTextCleanly() {
        val context = RuntimeEnvironment.getApplication()
        val inputStream = context.assets.open("kingset.svga")
        assertNotNull("kingset.svga must be present in assets", inputStream)

        var loadedVideo: SVGAVideoEntity? = null
        var parseError: Throwable? = null
        val latch = CountDownLatch(1)
        val parser = SVGAParser(context)
        parser.decodeFromInputStream(inputStream, "kingset_test", object : SVGAParser.ParseCompletion {
            override fun onComplete(videoItem: SVGAVideoEntity) {
                loadedVideo = videoItem
                latch.countDown()
            }
            override fun onError() { latch.countDown() }
            override fun onError(e: Exception) { parseError = e; latch.countDown() }
        }, true)

        for (i in 0 until 50) {
            shadowOf(Looper.getMainLooper()).idle()
            if (latch.await(100, TimeUnit.MILLISECONDS)) break
        }
        shadowOf(Looper.getMainLooper()).idle()
        if (parseError != null) throw AssertionError("Parse failed with error", parseError)
        val video = checkNotNull(loadedVideo)

        assertEquals(750.0, video.videoSize.width, 0.01)
        assertEquals(750.0, video.videoSize.height, 0.01)
        assertTrue(video.bitmaps.containsKey("99"))
        assertTrue(video.bitmaps.containsKey("banner"))

        val dynamic = SVGADynamicEntity()
        // Test hiding crown 01 and wings 02
        dynamic.setHidden(true, "01")
        dynamic.setHidden(true, "02")
        val avatar = Bitmap.createBitmap(168, 168, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        dynamic.setDynamicImage(avatar, "99")

        val paint = TextPaint().apply {
            color = Color.YELLOW
            textSize = 28f
        }
        dynamic.setDynamicText("Pony send Kitty flowers.", paint, "banner")
        dynamic.setClickArea(listOf("99", "banner", "qz"))

        val drawable = SVGADrawable(video, dynamic)
        val out = Bitmap.createBitmap(750, 750, Bitmap.Config.ARGB_8888)
        drawable.drawFrame(Canvas(out), 0)

        val imageView = dev.svganext.player.SVGAImageView(context).apply {
            setImageDrawable(drawable)
            layout(0, 0, 750, 750)
        }
        var clickedKey: String? = null
        imageView.setOnAnimKeyClickListener(object : dev.svganext.player.SVGAClickAreaListener {
            override fun onClick(key: String) {
                clickedKey = key
            }
        })

        // Tap inside avatar 99 area (around x=375, y=537)
        val downEvent = android.view.MotionEvent.obtain(0L, 0L, android.view.MotionEvent.ACTION_DOWN, 375f, 537f, 0)
        imageView.onTouchEvent(downEvent)
        assertNull("Off-screen inspection must not register live hit regions", clickedKey)
        imageView.stepToFrame(0, false)
        drawable.draw(Canvas(out))
        imageView.onTouchEvent(downEvent)
        assertEquals("99", clickedKey)

        drawable.clear()
        video.clear()
        out.recycle()
        avatar.recycle()
        downEvent.recycle()
    }

    @Test
    fun dynamicNicknameAutoShrinksAndRendersSvipCleanly() {
        val shortName = "小明"
        val longName = "全宇宙超级无敌至尊黑金大帝爱吃大汉堡包包包 🍔✨"
        val targetWidth = 400
        val targetHeight = 100

        val configWithSvip = SVGADynamicNickname.Config(
            baseTextSize = 32f,
            badge = SVGADynamicNickname.BadgeConfig("SVIP 9")
        )

        // 测量短昵称在宽松宽度下：应为 1.0 (未缩放)
        val shortMeasure = SVGADynamicNickname.measure(shortName, 500, configWithSvip)
        assertEquals(1.0f, shortMeasure.scale, 0.01f)
        assertTrue(shortMeasure.badgeWidth > 0f)

        // 测量长昵称在受限宽度下（即使在 Robolectric 简易测距环境下也必然触发缩小）：应 < 1.0
        val narrowWidth = 30
        val longMeasure = SVGADynamicNickname.measure(longName, narrowWidth, configWithSvip.copy(paddingHorizontal = 2f))
        assertTrue("Long nickname in constrained width must auto-shrink scale < 1.0f", longMeasure.scale < 1.0f)
        assertTrue("Scale must respect minScale floor", longMeasure.scale >= configWithSvip.minScale)

        // 生成位图：尺寸必须严格等于 targetWidth x targetHeight
        val bitmap = SVGADynamicNickname.createBitmap(longName, targetWidth, targetHeight, configWithSvip)
        assertEquals(targetWidth, bitmap.width)
        assertEquals(targetHeight, bitmap.height)
        assertFalse(bitmap.isRecycled)
        bitmap.recycle()
    }

    @Test
    fun dynamicDemoActivityLaunchesAndBindsCleanly() {
        val controller = org.robolectric.Robolectric.buildActivity(DynamicDemoActivity::class.java).setup()
        val activity = controller.get()
        assertNotNull(activity)
        shadowOf(Looper.getMainLooper()).idle()
        controller.pause().stop().destroy()
    }

    @Test
    fun sampleI18nTogglesBetweenChineseAndEnglish() {
        val context = RuntimeEnvironment.getApplication()
        SampleI18n.setChinese(context, false)
        assertEquals("English", SampleI18n.t("中文", "English"))
        assertEquals("SVGA-Next Demo & Profiler", SampleI18n.str(context, R.string.main_title))

        val next = SampleI18n.toggle(context)
        assertTrue(next)
        assertEquals("中文", SampleI18n.t("中文", "English"))
        assertEquals("SVGA-Next 演示与测试", SampleI18n.str(context, R.string.main_title))

        SampleI18n.init(context)
        assertTrue(SampleI18n.isZh)
    }
}
