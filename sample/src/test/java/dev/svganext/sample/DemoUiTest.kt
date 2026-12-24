// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample

import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DemoUiTest {
    @Test fun networkPreviewRejectsInvalidAddressInsteadOfFallingBackToUnrelatedAsset() {
        assertTrue(DemoUi.isHttpUrl("https://example.test/gift.svga"))
        assertTrue(DemoUi.isHttpUrl("http://127.0.0.1:8080/demo"))
        assertFalse(DemoUi.isHttpUrl("https://"))
        assertFalse(DemoUi.isHttpUrl("file:///tmp/demo.svga"))
        assertFalse(DemoUi.isHttpUrl("https://bad host/demo"))
    }

    @Test fun narrowControlRowAllowsWrappingAndFortyEightDpTargets() {
        val context = RuntimeEnvironment.getApplication()
        val row = LinearLayout(context)
        val first = Button(context)
        val second = Button(context)
        row.addView(first, LinearLayout.LayoutParams(0, DemoUi.dp(context, 38), 1f))
        row.addView(second, LinearLayout.LayoutParams(0, DemoUi.dp(context, 38), 1f))
        DemoUi.polish(row)
        assertTrue(first.minimumHeight >= DemoUi.dp(context, 48))
        assertTrue(second.minimumHeight >= DemoUi.dp(context, 48))
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, second.layoutParams.height)
        assertTrue((second.layoutParams as LinearLayout.LayoutParams).marginStart >= DemoUi.dp(context, 6))
        DemoUi.styleButton(second, true)
        assertTrue(second.isSelected)
        DemoUi.styleButton(second, false)
        assertFalse(second.isSelected)
    }
}
