// SPDX-License-Identifier: Apache-2.0
package dev.svganext.runtime

import android.app.Activity
import android.os.Looper
import android.widget.FrameLayout
import dev.svganext.player.SVGADrawable
import dev.svganext.player.SVGAImageView
import dev.svganext.player.SVGAVideoEntity
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class ManagedViewClearTest {
    private lateinit var controller: ActivityController<Activity>
    private lateinit var container: FrameLayout
    private lateinit var view: ManagedSvgaImageView
    private lateinit var decoder: FakeVideoDecoder
    private lateinit var loader: SvgaLoader
    private val released = mutableListOf<SVGAVideoEntity>()
    private val request = SvgaRequest(SvgaSource.Asset("first.svga"))
    private var previousWindowVisibility: String? = null

    @Before fun setUp() {
        previousWindowVisibility = System.getProperty("robolectric.areWindowsMarkedVisible")
        System.setProperty("robolectric.areWindowsMarkedVisible", "true")
        controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        container = FrameLayout(activity)
        activity.setContentView(container)
        view = ManagedSvgaImageView(activity).apply { autoPlay = false }
        container.addView(view, FrameLayout.LayoutParams(200, 200))
        controller.visible()
        controller.windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        assertTrue(view.isAttachedToWindow)
        assertTrue(view.isShown)
        decoder = FakeVideoDecoder()
        loader = SvgaLoader(activity, SvgaConfig(0), decoder) { released += it; it.clear() }
    }

    @After fun tearDown() {
        view.clearRequest()
        loader.close()
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        val previous = previousWindowVisibility
        if (previous == null) System.clearProperty("robolectric.areWindowsMarkedVisible")
        else System.setProperty("robolectric.areWindowsMarkedVisible", previous)
    }

    @Test fun inheritedClearCancelsPendingAndEndsBinding() {
        view.bind(loader, request)
        val base: SVGAImageView = view
        base.clear()
        assertEquals(1, decoder.calls.single().cancelCount)
        val stale = emptyVideo(view.context)
        decoder.calls.single().succeed(stale)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(stale), released)
        assertNull(view.drawable)
        container.removeView(view)
        container.addView(view)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, decoder.calls.size)
    }

    @Test fun autoPlayFalseShowsStaticFrameAndClearReleasesOnlyLease() {
        view.bind(loader, request)
        val entity = emptyVideo(view.context)
        decoder.calls.single().succeed(entity)
        shadowOf(Looper.getMainLooper()).idle()
        val drawable = view.drawable as SVGADrawable
        assertFalse(drawable.cleared)
        assertEquals(0, drawable.currentFrame)
        assertFalse(view.isAnimating)
        assertTrue(released.isEmpty())
        view.clear()
        assertEquals(listOf(entity), released)
        assertNull(view.drawable)
        assertTrue(drawable.cleared)
        container.removeView(view)
        container.addView(view)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, decoder.calls.size)
    }

    @Test fun directDrawableReplacementEndsManagedOwnership() {
        view.bind(loader, request)
        val entity = emptyVideo(view.context)
        decoder.calls.single().succeed(entity)
        shadowOf(Looper.getMainLooper()).idle()
        val replacement = android.graphics.drawable.ColorDrawable(android.graphics.Color.BLUE)
        view.setImageDrawable(replacement)
        assertEquals(listOf(entity), released)
        assertSame(replacement, view.drawable)
        container.removeView(view)
        container.addView(view)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, decoder.calls.size)
    }

    @Test fun obsoleteLoadedCallbackFailureDoesNotClearNewBinding() {
        val replacement = request.copy(source = SvgaSource.Asset("replacement.svga"))
        view.onLoaded = {
            if (it == request) {
                view.bind(loader, replacement)
                throw IllegalStateException("test observer failed after rebind")
            }
        }
        view.bind(loader, request)
        val first = emptyVideo(view.context)
        decoder.calls.single().succeed(first)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, decoder.calls.size)
        assertEquals(0, decoder.calls.last().cancelCount)
        assertEquals(listOf(first), released)
        val second = emptyVideo(view.context)
        decoder.calls.last().succeed(second)
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(second, (view.drawable as SVGADrawable).videoItem)
    }
}
