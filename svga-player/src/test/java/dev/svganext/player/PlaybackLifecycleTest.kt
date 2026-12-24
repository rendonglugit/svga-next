// SPDX-License-Identifier: Apache-2.0
package dev.svganext.player

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import dev.svganext.player.entities.SVGAAudioEntity
import dev.svganext.player.proto.AudioEntity
import dev.svganext.player.proto.MovieEntity
import dev.svganext.player.proto.MovieParams
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class PlaybackLifecycleTest {
    private lateinit var controller: ActivityController<Activity>
    private lateinit var view: SVGAImageView
    private var previousWindowVisibility: String? = null

    @Before fun setUp() {
        previousWindowVisibility = System.getProperty("robolectric.areWindowsMarkedVisible")
        System.setProperty("robolectric.areWindowsMarkedVisible", "true")
        controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val container = FrameLayout(activity)
        activity.setContentView(container)
        view = SVGAImageView(activity)
        container.addView(view, FrameLayout.LayoutParams(100, 100))
        controller.visible()
        controller.windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        assertTrue(view.isAttachedToWindow)
        assertTrue(view.isShown)
        assertEquals(View.VISIBLE, view.windowVisibility)
    }

    @After fun tearDown() {
        view.clear()
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        val previous = previousWindowVisibility
        if (previous == null) System.clearProperty("robolectric.areWindowsMarkedVisible")
        else System.setProperty("robolectric.areWindowsMarkedVisible", previous)
    }

    private fun video(): SVGAVideoEntity = SVGAVideoEntity(
        MovieEntity.Builder().params(
            MovieParams.Builder().fps(10).frames(20)
                .viewBoxWidth(16f).viewBoxHeight(16f).build()
        ).build(),
        RuntimeEnvironment.getApplication().cacheDir,
    )

    private fun cue(id: Int, start: Int, end: Int): SVGAAudioEntity =
        SVGAAudioEntity(AudioEntity.Builder().audioKey("cue-$id")
            .startFrame(start).endFrame(end).build()).apply { soundID = id }

    private class Recorder : SVGAAudioPlayback.StreamPlayer {
        val samples = mutableListOf<Int>()
        val stopped = mutableListOf<Int>()
        override fun play(sampleId: Int): Int = (100 + samples.size).also { samples += sampleId }
        override fun stop(streamId: Int) { stopped += streamId }
        override fun pause(streamId: Int) = Unit
        override fun resume(streamId: Int) = Unit
        override fun setVolume(streamId: Int, volume: Float) = Unit
    }

    @Test fun crossedActiveCueStartsOnceButExpiredCueIsNotReplayed() {
        val entity = video().apply { audioList = listOf(cue(1, 2, 4), cue(2, 5, 9)) }
        val recorder = Recorder()
        val playback = SVGAAudioPlayback(entity, recorder)
        try {
            playback.onFrame(1)
            playback.onFrame(6)
            playback.onFrame(6)
            playback.onFrame(8)
            assertEquals(listOf(2), recorder.samples)
            assertTrue(recorder.stopped.isEmpty())
            playback.onFrame(9)
            assertEquals(listOf(100), recorder.stopped)
        } finally {
            playback.stop()
            entity.clear()
        }
    }

    @Test fun rangeSeekRepeatAndReverseHaveExplicitCueBoundaries() {
        val entity = video().apply { audioList = listOf(cue(1, 0, 8), cue(2, 5, 9)) }
        val recorder = Recorder()
        val playback = SVGAAudioPlayback(entity, recorder)
        try {
            playback.begin(4)
            playback.onFrame(6)
            assertEquals(listOf(2), recorder.samples)
            playback.begin(4) // explicit repeat
            assertEquals(listOf(100), recorder.stopped)
            playback.onFrame(5)
            assertEquals(listOf(2, 2), recorder.samples)
            playback.begin(9, reverse = true)
            playback.onFrame(8)
            playback.onFrame(5)
            playback.onFrame(0)
            assertEquals(listOf(2, 2), recorder.samples)
            assertEquals(listOf(100, 101), recorder.stopped)
        } finally {
            playback.stop()
            entity.clear()
        }
    }

    // Use a synthetic locally cached movie; no external network is contacted.
    private fun withXmlSource(
        create: (android.content.Context, android.util.AttributeSet) -> SVGAImageView = { context, attrs -> SVGAImageView(context, attrs) },
        block: (SVGAImageView, java.util.concurrent.ThreadPoolExecutor) -> Unit,
    ) {
        val context = controller.get()
        SVGACache.onCreate(context)
        val url = "https://example.invalid/${java.util.UUID.randomUUID()}.svga"
        val cached = SVGACache.buildSvgaFile(SVGACache.buildCacheKey(url))
        val movie = MovieEntity.Builder().version("2.0").params(
            MovieParams.Builder().fps(20).frames(3).viewBoxWidth(16f).viewBoxHeight(16f).build()
        ).build()
        java.util.zip.DeflaterOutputStream(cached.outputStream()).use {
            it.write(MovieEntity.ADAPTER.encode(movie))
        }
        val original = SVGAParser.threadPoolExecutor
        val executor = java.util.concurrent.ThreadPoolExecutor(
            1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
            java.util.concurrent.LinkedBlockingQueue()
        )
        SVGAParser.threadPoolExecutor = executor
        val xml = create(context, Robolectric.buildAttributeSet()
            .addAttribute(R.attr.source, url).addAttribute(R.attr.autoPlay, "false").build())
        try { block(xml, executor) }
        finally {
            xml.clear()
            executor.shutdownNow()
            SVGAParser.threadPoolExecutor = original
            cached.delete()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun clearedXmlSourceCannotInstallQueuedDecodeAfterAttach() {
        withXmlSource { xml, executor ->
            xml.clear()
            executor.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS)
            (view.parent as FrameLayout).addView(xml, FrameLayout.LayoutParams(100, 100))
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(xml.drawable)
        }
    }

    @Test fun pendingXmlSourceCannotReplaceManuallyBoundItem() {
        withXmlSource { xml, executor ->
            executor.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(xml.drawable) // prepared, waiting for attachment
            val manual = video()
            try {
                xml.setVideoItem(manual)
                (view.parent as FrameLayout).addView(xml, FrameLayout.LayoutParams(100, 100))
                shadowOf(Looper.getMainLooper()).idle()
                assertSame(manual, (xml.drawable as SVGADrawable).videoItem)
            } finally {
                xml.clear()
                manual.clear()
            }
        }
    }

    @Test fun xmlSourceStillInstallsStaticFrameOnFirstAttach() {
        withXmlSource { xml, executor ->
            executor.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(xml.drawable)
            (view.parent as FrameLayout).addView(xml, FrameLayout.LayoutParams(100, 100))
            shadowOf(Looper.getMainLooper()).idle()
            val loaded = xml.drawable as SVGADrawable
            assertEquals(3, loaded.videoItem.frames)
            assertFalse(loaded.cleared)
            assertFalse(xml.isAnimating)
            assertFalse(loaded.videoItem.isReleased)
            xml.clear()
            assertTrue("XML-owned video must be released on clear", loaded.videoItem.isReleased)
        }
    }

    @Test fun installedXmlSourceReleasesOnManualReplacementWithoutClearingCallerItem() {
        withXmlSource { xml, executor ->
            executor.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS)
            (view.parent as FrameLayout).addView(xml, FrameLayout.LayoutParams(100, 100))
            shadowOf(Looper.getMainLooper()).idle()
            val owned = (xml.drawable as SVGADrawable).videoItem
            val manual = video()
            try {
                xml.setVideoItem(manual)
                assertTrue(owned.isReleased)
                assertSame(manual, (xml.drawable as SVGADrawable).videoItem)
                xml.clear()
                assertFalse("The externally supplied video remains caller-owned", manual.isReleased)
            } finally { manual.clear() }
        }
    }

    @Test fun imageResourceReplacementCancelsPendingXmlSourceBeforeAttach() {
        withXmlSource { xml, executor ->
            executor.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            xml.setImageResource(android.R.drawable.ic_menu_help)
            (view.parent as FrameLayout).addView(xml, FrameLayout.LayoutParams(100, 100))
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull(xml.drawable)
            assertFalse(xml.drawable is SVGADrawable)
        }
    }

    @Test fun failedXmlInstallationClosesPrivatelyDecodedVideo() {
        var rejected: SVGAVideoEntity? = null
        withXmlSource(create = { context, attrs ->
            object : SVGAImageView(context, attrs) {
                override fun setVideoItem(videoItem: SVGAVideoEntity?) {
                    rejected = videoItem
                    throw IllegalStateException("Test failure before installation")
                }
            }
        }) { xml, executor ->
            executor.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS)
            (view.parent as FrameLayout).addView(xml, FrameLayout.LayoutParams(100, 100))
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull(rejected)
            assertTrue(rejected!!.isReleased)
            assertNull(xml.drawable)
        }
    }

    @Test fun bitmapReplacementStopsOldAudioBeforeAndroidDropsDrawableReference() {
        val entity = video().apply { audioList = listOf(cue(1, 0, 9)) }
        val recorder = Recorder()
        val drawable = SVGADrawable(entity, SVGAAudioPlayback(entity, recorder))
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        try {
            view.setImageDrawable(drawable)
            view.startAnimation()
            animator(view).currentPlayTime = 100
            assertEquals(listOf(1), recorder.samples)
            view.setImageBitmap(bitmap)
            assertEquals(listOf(100), recorder.stopped)
            assertFalse(view.isAnimating)
            assertTrue(drawable.cleared)
            assertFalse(entity.isReleased)
            assertFalse(view.drawable is SVGADrawable)
        } finally {
            view.clear()
            entity.clear()
            bitmap.recycle()
        }
    }

    private fun animator(view: SVGAImageView): ValueAnimator =
        SVGAImageView::class.java.getDeclaredField("mAnimator").apply { isAccessible = true }.get(view) as ValueAnimator

    @Test fun animatorAdvancesAudioWithoutDrawAndStopOrStaticSeekCannotRestartIt() {
        val entity = video().apply { audioList = listOf(cue(1, 5, 9)) }
        val recorder = Recorder()
        val drawable = SVGADrawable(entity, SVGAAudioPlayback(entity, recorder))
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        try {
            view.setImageDrawable(drawable)
            view.startAnimation()
            animator(view).currentPlayTime = 400
            animator(view).currentPlayTime = 600 // skip frame 5
            assertEquals(listOf(1), recorder.samples)
            drawable.draw(canvas)
            drawable.draw(canvas)
            assertEquals(listOf(1), recorder.samples)
            view.stopAnimation(false)
            assertEquals(listOf(100), recorder.stopped)
            view.stepToFrame(5, andPlay = false)
            drawable.draw(canvas)
            drawable.draw(canvas)
            assertEquals(5, drawable.currentFrame)
            assertFalse(drawable.cleared)
            assertEquals(listOf(1), recorder.samples)
        } finally {
            view.clear()
            entity.clear()
            bitmap.recycle()
        }
    }

    @Test fun seekingAndPlayingDoesNotStartSkippedEarlierAudio() {
        val entity = video().apply { audioList = listOf(cue(1, 0, 9), cue(2, 5, 9)) }
        val recorder = Recorder()
        val drawable = SVGADrawable(entity, SVGAAudioPlayback(entity, recorder))
        try {
            view.setImageDrawable(drawable)
            view.stepToFrame(5, andPlay = true)
            assertEquals(5, drawable.currentFrame)
            assertEquals(listOf(2), recorder.samples)
            view.stopAnimation(false)
            view.startAnimation(null, reverse = true)
            animator(view).currentPlayTime = 1_400
            assertEquals(listOf(2), recorder.samples)
        } finally {
            view.clear()
            entity.clear()
        }
    }

    @Test fun invisibleTraversalStopsAudioAndDoesNotReplayInvisibleCues() {
        val entity = video().apply { audioList = listOf(cue(1, 0, 12), cue(2, 5, 12), cue(3, 8, 12)) }
        val recorder = Recorder()
        val drawable = SVGADrawable(entity, SVGAAudioPlayback(entity, recorder))
        try {
            view.setImageDrawable(drawable)
            view.startAnimation()
            animator(view).currentPlayTime = 100
            assertEquals(listOf(1), recorder.samples)
            view.visibility = View.INVISIBLE
            assertEquals(listOf(100), recorder.stopped)
            animator(view).currentPlayTime = 600
            assertEquals(listOf(1), recorder.samples)
            view.visibility = View.VISIBLE
            animator(view).currentPlayTime = 700
            assertEquals(listOf(1), recorder.samples)
            animator(view).currentPlayTime = 800
            assertEquals(listOf(1, 3), recorder.samples)
        } finally {
            view.clear()
            entity.clear()
        }
    }

    @Test fun directlyReplacingDrawableStopsOldTraversal() {
        val entity = video().apply { audioList = listOf(cue(1, 0, 9)) }
        val recorder = Recorder()
        val drawable = SVGADrawable(entity, SVGAAudioPlayback(entity, recorder))
        val replacement = video()
        try {
            view.setImageDrawable(drawable)
            view.startAnimation()
            animator(view).currentPlayTime = 100
            assertEquals(listOf(1), recorder.samples)
            view.setImageDrawable(SVGADrawable(replacement))
            assertFalse(view.isAnimating)
            assertEquals(listOf(100), recorder.stopped)
            assertTrue(drawable.cleared)
        } finally {
            view.clear()
            entity.clear()
            replacement.clear()
        }
    }

    @Test fun onPauseRebindingCannotSeekTheReplacement() {
        val original = video()
        val replacement = video()
        try {
            view.setVideoItem(original)
            view.callback = object : SVGACallback {
                override fun onPause() { view.setVideoItem(replacement) }
                override fun onRepeat() = Unit
                override fun onStep(frame: Int, percentage: Double) = Unit
                override fun onFinished() = Unit
            }
            view.stepToFrame(7, andPlay = true)
            val current = view.drawable as SVGADrawable
            assertSame(replacement, current.videoItem)
            assertEquals(0, current.currentFrame)
            assertFalse(view.isAnimating)
        } finally {
            view.clear()
            original.clear()
            replacement.clear()
        }
    }
}
