// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.Spinner
import android.widget.TextView
import dev.svganext.player.SVGAParser
import dev.svganext.sample.performance.BenchmarkScenario
import dev.svganext.sample.performance.BenchmarkSource
import dev.svganext.sample.performance.localizedEngineLabel
import dev.svganext.upstream.SVGAParser as UpstreamParser
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import java.net.URL
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [DemoLocalizationTest.ParserNoIO::class, DemoLocalizationTest.UpstreamParserNoIO::class])
@LooperMode(LooperMode.Mode.PAUSED)
class DemoLocalizationTest {
    private fun assertEnglish(value: CharSequence?, place: String) {
        val text = value?.toString().orEmpty()
        // The explicit Chinese-language selector is intentionally bilingual.
        if (text == "中文" || text == "🌐 中文") return
        assertFalse("$place has untranslated text: $text", text.any { it in '\u3400'..'\u9fff' })
    }

    private fun scan(view: View, place: String) {
        if (view.visibility == View.GONE) return
        assertEnglish(view.contentDescription, place)
        if (view is TextView) {
            assertEnglish(view.text, place)
            assertEnglish(view.hint, place)
        }
        if (view is Spinner) {
            for (position in 0 until (view.adapter?.count ?: 0)) {
                scan(view.adapter.getView(position, null, view), "$place spinner #$position")
            }
        }
        if (view is ViewGroup) for (index in 0 until view.childCount) scan(view.getChildAt(index), place)
    }

    @Test fun languagePreferencePersistsAndLabelsFollowLocaleRatherThanInitializationOrder() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("svga_sample_prefs", Activity.MODE_PRIVATE)
        val original = Locale.getDefault()
        try {
            prefs.edit().clear().commit()
            Locale.setDefault(Locale.ENGLISH)
            SampleI18n.init(context)
            assertFalse(SampleI18n.isZh)
            assertEnglish(BenchmarkScenario.NORMAL.label, "scenario")
            SampleI18n.setChinese(context, true)
            SampleI18n.init(context)
            assertTrue(SampleI18n.isZh)
            assertEquals("普通页面", BenchmarkScenario.NORMAL.label)
            assertTrue(BenchmarkSource.DEFAULT_SOURCES.filterIsInstance<BenchmarkSource.Network>().first().displayName.contains("官方"))
            SampleI18n.setChinese(context, false)
            SampleI18n.init(context)
            assertEquals("Single view", BenchmarkScenario.NORMAL.label)
            BenchmarkSource.DEFAULT_SOURCES.forEach { assertEnglish(it.displayName, it.key) }
            ListPerformanceActivity.ALL_ITEMS.forEach {
                assertEnglish(it.name, "list item")
                assertEnglish(it.desc, "list item")
            }
            ListPerformanceActivity.AlternateMode.entries.forEach {
                assertEnglish(it.label, "list mode")
                assertEnglish(it.shortDesc, "list mode")
            }
            assertEquals("Official + entity cache", localizedEngineLabel("official-cache"))
            assertEquals("See the original error in the exported report", SampleI18n.details("解析失败"))
        } finally {
            prefs.edit().clear().commit()
            Locale.setDefault(original)
            SampleI18n.init(context)
        }
    }

    @Test fun allExistingSetupScreensExposeEnglishControlsAndChoices() {
        val context = RuntimeEnvironment.getApplication()
        SampleI18n.setChinese(context, false)
        val activities = listOf(
            MainActivity::class.java,
            CompatDemoActivity::class.java,
            DynamicDemoActivity::class.java,
            NormalPerformanceActivity::class.java,
            FullscreenPerformanceActivity::class.java,
            ListPerformanceActivity::class.java,
            DownsamplePerformanceActivity::class.java,
            PerformanceActivity::class.java,
            RuntimeLabActivity::class.java
        )
        try {
            activities.forEach { activity ->
                // Creation-only: queued playback and network are not run.
                val controller = Robolectric.buildActivity(activity).create()
                try {
                    scan(controller.get().window.decorView, activity.simpleName)
                } finally {
                    controller.destroy()
                }
            }
        } finally {
            context.getSharedPreferences("svga_sample_prefs", Activity.MODE_PRIVATE).edit().clear().commit()
            SampleI18n.init(context)
        }
    }

    // Prevent actual network/media IO in the setup screen test. Return no decode;
    // playback correctness is tested by the independent player/runtime suites.
    @Implements(SVGAParser::class)
    class ParserNoIO {
        @Implementation
        protected fun decodeFromURL(url: URL, callback: SVGAParser.ParseCompletion?, playCallback: SVGAParser.PlayCallback?): (() -> Unit)? = null
        @Implementation
        protected fun decodeFromAssets(name: String, callback: SVGAParser.ParseCompletion?, playCallback: SVGAParser.PlayCallback?) = Unit
        @Implementation
        protected fun decodeFromAssetsCancellable(name: String, callback: SVGAParser.ParseCompletion?, playCallback: SVGAParser.PlayCallback?): () -> Unit = {}
    }

    @Implements(UpstreamParser::class)
    class UpstreamParserNoIO {
        @Implementation
        protected fun decodeFromURL(url: URL, callback: UpstreamParser.ParseCompletion?, playCallback: UpstreamParser.PlayCallback?): (() -> Unit)? = null
        @Implementation
        protected fun decodeFromAssets(name: String, callback: UpstreamParser.ParseCompletion?, playCallback: UpstreamParser.PlayCallback?) = Unit
    }
}
