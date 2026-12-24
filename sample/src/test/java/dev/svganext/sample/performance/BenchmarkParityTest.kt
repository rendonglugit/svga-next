// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample.performance

import android.os.Looper
import dev.svganext.player.SVGAParser
import dev.svganext.player.SVGAVideoEntity
import dev.svganext.upstream.SVGAParser as OfficialParser
import dev.svganext.upstream.SVGAVideoEntity as OfficialVideo
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [BenchmarkParityTest.NextParser::class, BenchmarkParityTest.UpstreamParser::class])
@LooperMode(LooperMode.Mode.PAUSED)
class BenchmarkParityTest {
    companion object {
        private val nextSizes = mutableListOf<Pair<Int, Int>>()
        private val officialSizes = mutableListOf<Pair<Int, Int>>()
        private fun emptyMovie() = JSONObject().put("movie", JSONObject()
            .put("viewBox", JSONObject().put("width", 512).put("height", 512))
            .put("fps", 20).put("frames", 2)).put("images", JSONObject())
    }

    @Implements(SVGAParser::class)
    class NextParser {
        private var size = 0 to 0
        @Implementation protected fun setFrameSize(width: Int, height: Int) { size = width to height }
        @Implementation protected fun decodeFromAssetsCancellable(name: String, callback: SVGAParser.ParseCompletion?, playCallback: SVGAParser.PlayCallback?): () -> Unit {
            nextSizes += size
            callback?.onComplete(SVGAVideoEntity(emptyMovie(), RuntimeEnvironment.getApplication().cacheDir))
            return {}
        }
    }

    @Implements(OfficialParser::class)
    class UpstreamParser {
        private var size = 0 to 0
        @Implementation protected fun setFrameSize(width: Int, height: Int) { size = width to height }
        @Implementation protected fun decodeFromAssets(name: String, callback: OfficialParser.ParseCompletion?, playCallback: OfficialParser.PlayCallback?) {
            officialSizes += size
            callback?.onComplete(OfficialVideo(emptyMovie(), RuntimeEnvironment.getApplication().cacheDir))
        }
    }

    @Test fun actualParserCallsUseTargetForKernelAndOriginalForAllRepeatArms() {
        nextSizes.clear()
        officialSizes.clear()
        val context = RuntimeEnvironment.getApplication()
        val config = BenchmarkConfig(BenchmarkSource.Asset("Castle.svga"), BenchmarkScenario.DOWNSAMPLE_WIDGET,
            width = 64, height = 64)
        val next = SvgaNextBenchmarkEngine(context)
        val official = OfficialBenchmarkEngine(context)
        val cached = OfficialBenchmarkEngine(context, cacheRepeats = true)
        fun load(engine: BenchmarkEngine, repeat: Boolean) {
            var deliveries = 0
            val callback: (Result<LoadedBenchmarkAnimation>) -> Unit = {
                it.getOrThrow().close()
                deliveries++
            }
            if (repeat) engine.repeatedLoad(config, callback) else engine.kernelLoad(config, callback)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, deliveries)
        }
        try {
            for (engine in listOf(next, official, cached)) {
                load(engine, repeat = false)
                val before = checkNotNull(engine.repeatCounters())
                load(engine, repeat = true)
                load(engine, repeat = true)
                assertEquals(2L, checkNotNull(engine.repeatCounters()).since(before).requests)
            }
            assertEquals(listOf(64 to 64, 0 to 0), nextSizes)
            assertEquals(listOf(64 to 64, 0 to 0, 0 to 0, 64 to 64, 0 to 0), officialSizes)
            assertEquals(1L, next.repeatCounters().cacheHits)
            assertEquals(0L, official.repeatCounters().cacheHits)
            assertEquals(1L, cached.repeatCounters().cacheHits)
        } finally {
            next.close(); official.close(); cached.close()
        }
    }

    @Test fun cancelledGcNeverRunsQueuedTaskOrDeliversPostedCallback() {
        val tasks = mutableListOf<Runnable>()
        val executor = Executor { tasks += it }
        var callbacks = 0
        val queued = BenchmarkGcHelper.forceGcAndStabilize(executor) { callbacks++ }
        queued.cancel()
        tasks.removeAt(0).run()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, callbacks)

        val posted = BenchmarkGcHelper.forceGcAndStabilize(executor) { callbacks++ }
        tasks.removeAt(0).run()
        posted.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, callbacks)
    }
}
