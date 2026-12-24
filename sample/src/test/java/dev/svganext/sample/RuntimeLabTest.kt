// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import dev.svganext.runtime.ManagedSvgaImageView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class RuntimeLabTest {
    private fun descendants(view: View): List<View> =
        listOf(view) + if (view is ViewGroup) {
            (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }
        } else emptyList()

    @Test fun initialEnglishControlsAndCancellingQueuedPrefetchReportOnlyObservedResults() {
        val context = RuntimeEnvironment.getApplication()
        val previous = SampleI18n.isZh
        SampleI18n.setChinese(context, false)
        val controller = Robolectric.buildActivity(RuntimeLabActivity::class.java).setup()
        try {
            val screen = controller.get()
            fun nodes() = descendants(screen.findViewById<View>(android.R.id.content))
            fun button(text: String) = nodes().filterIsInstance<Button>().single { it.text.toString() == text }
            fun text() = nodes().filterIsInstance<TextView>().joinToString("\n") { it.text.toString() }
            assertTrue(text().contains("Not run yet."))
            assertTrue(text().contains("Observed results appear here."))
            assertFalse(text().contains("Decodes="))
            assertFalse(button("Simulate leaving viewport").isEnabled)
            assertTrue(button("Cold / warm · 6 requests").minimumHeight >= DemoUi.dp(screen, 48))

            // A prefetch is posted to the main looper. Cancel before dispatch,
            // so no real decode is needed and the result is deterministic.
            button("Prefetch, then foreground load").performClick()
            assertTrue(text().contains("Low-priority prefetch queued"))
            button("Cancel and release this run").performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(text().contains("Run cancelled"))
            assertTrue(text().contains("Decodes=0"))
            assertTrue(text().contains("cancellations=1"))
            assertFalse(text().contains("Prefetch experiment complete"))
            assertNull(nodes().filterIsInstance<ManagedSvgaImageView>().single().drawable)

            button("Clear lab memory cache").performClick()
            assertTrue(text().contains("Cache entries=0"))
        } finally {
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
            SampleI18n.setChinese(context, previous)
        }
    }
    @Test
    @Config(shadows = [DemoLocalizationTest.ParserNoIO::class])
    fun queuedPrefetchPromotionObservesExactKeyAndLeavesOtherTierQueued() {
        val context = RuntimeEnvironment.getApplication()
        val previous = SampleI18n.isZh
        SampleI18n.setChinese(context, false)
        val controller = Robolectric.buildActivity(RuntimeLabActivity::class.java).setup()
        try {
            val screen = controller.get()
            fun nodes() = descendants(screen.findViewById<View>(android.R.id.content))
            fun button(text: String) = nodes().filterIsInstance<Button>().single { it.text.toString() == text }
            fun text() = nodes().filterIsInstance<TextView>().joinToString("\n") { it.text.toString() }
            button("Promote a queued prefetch").performClick()
            assertTrue(text().contains("Before promotion: queued=2; new decodes=0"))
            assertTrue(text().contains("After promotion: queued=1; new decodes=1; joined=1; decode/prefetch rejections=0 / 0"))
            assertTrue(text().contains("Observed exact-key promotion"))
            button("Cancel and release this run").performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(text().contains("cancellations=3"))
            assertFalse(text().contains("Promotion experiment complete"))
        } finally {
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
            SampleI18n.setChinese(context, previous)
        }
    }
}
