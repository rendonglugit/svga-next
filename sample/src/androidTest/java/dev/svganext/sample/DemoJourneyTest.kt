// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample

import android.app.Activity
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.svganext.player.SVGADrawable
import dev.svganext.runtime.ManagedSvgaImageView
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Real Demo screens on Android. Functional evidence only: no hardware timing/audio claims. */
@RunWith(AndroidJUnit4::class)
class DemoJourneyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Before fun english() {
        instrumentation.runOnMainSync { SampleI18n.setChinese(context, false) }
    }

    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(views(root.getChildAt(i)))
    }
    private fun views(activity: Activity) = views(activity.window.decorView)
    private fun texts(activity: Activity) = views(activity).filterIsInstance<TextView>().map { it.text.toString() }.toList()
    private fun has(activity: Activity, text: String) = texts(activity).any { it.contains(text) }

    private fun <A : Activity> click(scenario: ActivityScenario<A>, label: String) {
        scenario.onActivity { a ->
            val button = views(a).filterIsInstance<Button>().singleOrNull { it.text.toString() == label }
                ?: throw AssertionError("Missing unique button '$label': ${texts(a)}")
            assertTrue("Disabled button '$label'", button.isEnabled)
            // Invoke the actual user-facing control; no calls into private activity handlers.
            button.requestRectangleOnScreen(android.graphics.Rect(0, 0, button.width, button.height))
            assertTrue("No listener for '$label'", button.performClick())
        }
    }

    private fun <A : Activity> await(
        scenario: ActivityScenario<A>, label: String, timeoutMs: Long = 40_000,
        condition: (A) -> Boolean
    ) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var last = emptyList<String>()
        do {
            var ready = false
            scenario.onActivity { a -> ready = condition(a); if (!ready) last = texts(a) }
            if (ready) return
            SystemClock.sleep(150)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("Timed out: $label. Visible text: $last")
    }

    private fun <A : Activity> awaitText(scenario: ActivityScenario<A>, value: String, timeoutMs: Long = 40_000) =
        await(scenario, value, timeoutMs) { has(it, value) }

    @Test fun workbenchLanguageAndNavigation() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val cards = views(activity).filter { it.isClickable && it.contentDescription?.contains(", ") == true }.toList()
                assertEquals("All eight navigation cards", 8, cards.size)
                assertTrue(has(activity, "Local project build · " + BuildConfig.VERSION_NAME))
            }
            click(scenario, "🌐 中文")
            awaitText(scenario, "SVGA-Next 演示与测试")
            scenario.recreate()
            awaitText(scenario, "SVGA-Next 演示与测试")
            click(scenario, "🌐 EN")
            awaitText(scenario, "SVGA-Next Demo & Profiler")
            val monitor = instrumentation.addMonitor(RuntimeLabActivity::class.java.name, null, false)
            try {
                scenario.onActivity { a ->
                    val card = views(a).single { it.contentDescription?.toString()?.startsWith("Next Runtime Lab,") == true }
                    assertTrue(card.performClick())
                }
                val lab = instrumentation.waitForMonitorWithTimeout(monitor, 15_000)
                    ?: throw AssertionError("Runtime Lab card did not open")
                instrumentation.runOnMainSync { assertTrue(has(lab, "Runtime lab")); lab.finish() }
                awaitText(scenario, "SVGA-Next Demo & Profiler")
            } finally { instrumentation.removeMonitor(monitor) }
        }
    }

    @Test fun runtimeLabColdWarmPromotionViewportAndCancellation() {
        ActivityScenario.launch(RuntimeLabActivity::class.java).use { scenario ->
            click(scenario, "Cold / warm · 6 requests")
            awaitText(scenario, "Complete. Ready latency")
            scenario.onActivity {
                assertTrue(has(it, "Cold memory cache · 6/6\nDecodes=1; joined=5; hits=0; failures=0"))
                assertTrue(has(it, "Warm memory cache · 6/6\nDecodes=0; joined=0; hits=6; failures=0"))
                assertTrue(has(it, "Unique entities=1"))
            }
            click(scenario, "Prefetch, then foreground load")
            awaitText(scenario, "Prefetch experiment complete")
            scenario.onActivity {
                assertTrue(has(it, "Foreground request · 1/1\nDecodes=0; joined=0; hits=1; failures=0"))
            }
            click(scenario, "Promote a queued prefetch")
            awaitText(scenario, "Promotion experiment complete")
            scenario.onActivity {
                assertTrue(has(it, "Observed exact-key promotion"))
                assertTrue(has(it, "Exact foreground request: Succeeded"))
                assertTrue(has(it, "Target prefetch (ORIGINAL): Succeeded"))
                assertTrue(has(it, "Other queued prefetch (SMALL): Succeeded"))
            }
            click(scenario, "Compare ORIGINAL / SMALL / MEDIUM")
            awaitText(scenario, "Tier experiment complete")
            scenario.onActivity {
                for (tier in listOf("ORIGINAL", "SMALL", "MEDIUM")) {
                    assertTrue("Missing actual estimate for $tier", texts(it).any { value ->
                        Regex("Tier $tier: [^\\n]+ ms\\nEstimated entity cache weight=[1-9][0-9]* B").containsMatchIn(value)
                    })
                }
            }
            click(scenario, "Bind preview and observe first CPU draw")
            awaitText(scenario, "Preview is prepared and bound.")
            // Ensure actual eligible draw: request the preview rectangle into the visible scroll area.
            scenario.onActivity { a ->
                val preview = views(a).filterIsInstance<ManagedSvgaImageView>().single()
                preview.requestRectangleOnScreen(android.graphics.Rect(0, 0, preview.width, preview.height), true)
            }
            awaitText(scenario, "Request to first eligible CPU onDraw completion")
            click(scenario, "Simulate leaving viewport")
            awaitText(scenario, "After leaving viewport: drawable released=true")
            click(scenario, "Return to viewport")
            awaitText(scenario, "Re-entered viewport and bound")
            click(scenario, "Cancel and release this run")
            awaitText(scenario, "Run cancelled; no client leases retained.")
            scenario.onActivity { a -> assertNull(views(a).filterIsInstance<ManagedSvgaImageView>().single().drawable) }
            click(scenario, "Cold / warm · 6 requests")
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            awaitText(scenario, "Screen stopped; requests and binding released.")
            click(scenario, "Clear lab memory cache")
            awaitText(scenario, "Cache entries=0; estimated cache=0 B; live entities=0")
        }
    }

    @Test fun dynamicTemplateEditsAndTwoViewIsolation() {
        ActivityScenario.launch(DynamicDemoActivity::class.java).use { scenario ->
            awaitText(scenario, "Loaded · tap hotspots")
            scenario.onActivity { a ->
                views(a).filterIsInstance<Spinner>().single().setSelection(1) // bundled gift template
            }
            await(scenario, "gift loaded") { a -> has(a, "Loaded · tap hotspots") && has(a, "Asset: GIFT_LOCAL") }
            scenario.onActivity { a ->
                views(a).filterIsInstance<EditText>().first().setText("A very long nickname العربية 🐱 1234567890")
                val layer = views(a).filterIsInstance<CheckBox>().first { it.text.toString().startsWith("Hide gift icon") }
                layer.isChecked = true
                assertTrue(layer.isChecked)
                assertTrue(has(a, "Scale:"))
            }
            click(scenario, "Compare two independent views")
            awaitText(scenario, "Both views loaded")
            scenario.onActivity { a ->
                val shown = views(a).filterIsInstance<ManagedSvgaImageView>().filter { it.isShown }
                    .map { it.drawable as SVGADrawable }.toList()
                assertEquals(2, shown.size)
                assertSame(shown[0].videoItem, shown[1].videoItem)
                assertNotSame(shown[0].dynamicItem, shown[1].dynamicItem)
            }
            click(scenario, "Back to single-view editing")
            awaitText(scenario, "Loaded · tap hotspots")
            scenario.onActivity { a ->
                val players = views(a).filterIsInstance<ManagedSvgaImageView>().toList()
                assertEquals(1, players.count { it.isShown && it.drawable != null })
                assertTrue(players.filterNot { it.isShown }.all { it.drawable == null })
            }
            scenario.recreate()
            awaitText(scenario, "Loaded · tap hotspots")
        }
    }

    @Test fun compatSafeClearAndFrameExtraction() {
        ActivityScenario.launch(CompatDemoActivity::class.java).use { scenario ->
            awaitText(scenario, "Both views share one SVGAVideoEntity")
            lateinit var entity: dev.svganext.player.SVGAVideoEntity
            scenario.onActivity { a ->
                val drawables = views(a).filterIsInstance<android.widget.ImageView>()
                    .mapNotNull { it.drawable as? SVGADrawable }.toList()
                assertEquals(2, drawables.size)
                assertSame(drawables[0].videoItem, drawables[1].videoItem)
                entity = drawables[0].videoItem
            }
            click(scenario, "📸 Extract Single Frame to ImageView (drawFrame)")
            awaitText(scenario, "Rendered frame #10 offscreen")
            click(scenario, "⚠️ Simulate Legacy videoItem.clear()")
            awaitText(scenario, "Protected by SafeClear (boundToView=true)")
            click(scenario, "Stop & Unbind First View")
            awaitText(scenario, "View 2 still active (boundToView=true)")
            click(scenario, "Stop All Views & Evict Current Cache")
            awaitText(scenario, "current cache evicted; resources released (isReleased=true)")
            assertTrue(entity.isReleased)
            click(scenario, "Load & Play Heartbeat (heartbeat.svga)")
            awaitText(scenario, "Both views share one SVGAVideoEntity")
            scenario.onActivity { a ->
                val drawable = views(a).filterIsInstance<android.widget.ImageView>()
                    .mapNotNull { it.drawable as? SVGADrawable }.first()
                assertNotSame(entity, drawable.videoItem)
                assertFalse(drawable.videoItem.isReleased)
            }
        }
    }

    @Test fun profilerNormalFullscreenAndDownsample() {
        ActivityScenario.launch(NormalPerformanceActivity::class.java).use { s ->
            awaitText(s, "SVGA-Next playing")
            click(s, "Pause / Play")
            awaitText(s, "SVGA-Next paused")
            click(s, "Pause / Play")
            awaitText(s, "SVGA-Next playing")
            click(s, "Official SVGAPlayer")
            awaitText(s, "Official player playing")
            click(s, "Release")
            awaitText(s, "Animation released")
            click(s, "Reload")
            awaitText(s, "Official player playing")
        }
        ActivityScenario.launch(FullscreenPerformanceActivity::class.java).use { s ->
            awaitText(s, "SVGA-Next fullscreen")
            click(s, "Official")
            awaitText(s, "Official fullscreen")
        }
        ActivityScenario.launch(DownsamplePerformanceActivity::class.java).use { s ->
            await(s, "Both sampled and original ready") {
                has(it, "Bitmap and encoded estimate:") && has(it, "Original bitmap and encoded estimate:")
            }
            click(s, "2. Reload both")
            await(s, "Reloaded both") {
                has(it, "Bitmap and encoded estimate:") && has(it, "Original bitmap and encoded estimate:")
            }
        }
    }

    @Test fun threeEngineListStress() {
        ActivityScenario.launch(ListPerformanceActivity::class.java).use { s ->
            for ((label, id) in listOf("SVGA-Next" to "next", "Official" to "official", "Official + cache" to "official-cache")) {
                click(s, label)
                click(s, "Start 30s mixed-asset test")
                awaitText(s, "Stop stress test")
                awaitText(s, "Start 30s mixed-asset test", 60_000)
                val log = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
                    "logcat -d -t 1500 -s SVGA_PROFILER:I"
                )).bufferedReader().use { it.readText() }
                val result = Regex("STRESS_END engine=$id ready=(\\d+) failed=(\\d+)").findAll(log).lastOrNull()
                    ?: throw AssertionError("No completed stress observation for $id")
                assertTrue("No successful loads for $id: ${result.value}", result.groupValues[1].toInt() > 0)
                assertEquals("Load failures for $id: ${result.value}", 0, result.groupValues[2].toInt())
                if (id != "next") {
                    val admission = Regex("STRESS_END engine=$id ready=\\d+ failed=\\d+ active=(\\d+) queued=(\\d+) highWater=(\\d+)")
                        .findAll(log).lastOrNull() ?: throw AssertionError("Missing actual official admission counters")
                    assertTrue(admission.groupValues[1].toInt() <= 2)
                    assertTrue(admission.groupValues[2].toInt() <= 32)
                    assertTrue(admission.groupValues[3].toInt() in 1..2)
                }
                s.onActivity { a ->
                    assertEquals(30, views(a).filterIsInstance<RecyclerView>().single().adapter?.itemCount)
                }
            }
        }
        // Recycled/finished rows must cancel their queued work. Running raw
        // parses keep their slots until the callback and then close their entity.
        val deadline = SystemClock.elapsedRealtime() + 30_000
        var state = ""
        do {
            instrumentation.runOnMainSync { state = dev.svganext.sample.performance.OfficialBenchmarkEngine.scrollAdmissionState() }
            if (state.startsWith("active=0 queued=0 ")) return
            SystemClock.sleep(150)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("Official list admission did not drain after Activity finish: $state")
    }

    @Test fun threeEngineBenchmarkProducesFreshReport() {
        val file = File(context.filesDir, "benchmarks/latest.json")
        if (file.exists()) assertTrue(file.delete())
        val intent = Intent(context, PerformanceActivity::class.java)
            .putExtra("benchmark_auto", true).putExtra("benchmark_samples", 3)
            .putExtra("benchmark_asset", "heartbeat.svga").putExtra("benchmark_scenario", "NORMAL")
        ActivityScenario.launch<PerformanceActivity>(intent).use { s ->
            await(s, "Fresh benchmark terminal result", 180_000) {
                has(it, "Benchmark complete ·") || has(it, "Benchmark finished (with failures)") || has(it, "Incomplete:")
            }
            s.onActivity { a -> assertTrue("Benchmark failed: ${texts(a)}", has(a, "Benchmark complete ·")) }
            assertTrue(file.isFile)
            val data = JSONObject(file.readText())
            assertEquals("ORIGINAL", data.getString("repeat_decode_policy"))
            assertEquals(3, data.getInt("samples"))
            val engines = data.getJSONArray("engines")
            val ids = mutableSetOf<String>()
            for (i in 0 until engines.length()) {
                val engine = engines.getJSONObject(i)
                assertEquals("complete", engine.getString("status"))
                ids.add(engine.getString("id"))
            }
            assertEquals(setOf("svga-next", "official", "official-cache"), ids)
            s.onActivity { a ->
                assertTrue(views(a).filterIsInstance<Button>().single { it.text.toString() == "Export JSON" }.isEnabled)
            }
        }
    }
}
