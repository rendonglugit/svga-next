// SPDX-License-Identifier: Apache-2.0
package dev.svganext.player

import android.media.SoundPool
import dev.svganext.player.entities.SVGAAudioEntity
import dev.svganext.player.proto.AudioEntity
import dev.svganext.player.proto.MovieEntity
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSoundPool
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [SoundPoolGenerationTest.RecordingPool::class])
class SoundPoolGenerationTest {
    @Implements(SoundPool::class)
    class RecordingPool : ShadowSoundPool() {
        val actions = CopyOnWriteArrayList<String>()
        var enterStop: CountDownLatch? = null
        var exitStop: CountDownLatch? = null

        @Implementation
        protected fun play(soundID: Int, leftVolume: Float, rightVolume: Float, priority: Int, loop: Int, rate: Float): Int {
            actions += "play:$soundID"
            return 42 // Deliberately reused stream id in every generation.
        }

        @Implementation
        protected fun pause(streamID: Int) { actions += "pause:$streamID" }
        @Implementation
        protected fun resume(streamID: Int) { actions += "resume:$streamID" }
        @Implementation
        protected fun stop(streamID: Int) {
            actions += "stop:$streamID"
            enterStop?.countDown()
            check(exitStop?.await(5, TimeUnit.SECONDS) != false)
        }
        @Implementation
        protected fun setVolume(streamID: Int, leftVolume: Float, rightVolume: Float) {
            actions += "volume:$streamID:$leftVolume"
        }
        @Implementation
        protected fun unload(soundID: Int): Boolean {
            actions += "unload:$soundID"
            return true
        }
        @Implementation
        protected fun release() { actions += "release" }
    }

    @After fun cleanup() {
        SVGASoundManager.setVolume(1f)
        SVGASoundManager.release()
    }

    private fun pool(): RecordingPool {
        val field = SVGASoundManager::class.java.getDeclaredField("soundPool").apply { isAccessible = true }
        return Shadow.extract(field.get(SVGASoundManager) as SoundPool)
    }

    private fun video(generation: Long): SVGAVideoEntity =
        SVGAVideoEntity(MovieEntity.Builder().build(), RuntimeEnvironment.getApplication().cacheDir).apply {
            usesSharedSoundPool = true
            soundPoolGeneration = generation
            audioList = listOf(SVGAAudioEntity(AudioEntity.Builder().audioKey("fake-cue")
                .startFrame(0).endFrame(5).build()).apply { soundID = 7 })
        }

    @Test fun stalePlaybackAndEntityCleanupNeverTouchReusedIdsInNewPool() {
        SVGASoundManager.init()
        val generation = checkNotNull(SVGASoundManager.captureActivePoolGeneration())
        val old = video(generation)
        val oldPlayback = SVGAAudioPlayback(old)
        val oldPool = pool()
        oldPlayback.onFrame(0)
        assertEquals(listOf("play:7"), oldPool.actions.toList())
        SVGASoundManager.release()
        SVGASoundManager.init()
        val replacementPool = pool()
        val replacement = video(checkNotNull(SVGASoundManager.captureActivePoolGeneration()))
        val replacementPlayback = SVGAAudioPlayback(replacement)
        replacementPlayback.onFrame(0)
        oldPlayback.pause()
        oldPlayback.resume()
        oldPlayback.setVolume(0.2f)
        oldPlayback.stop()
        oldPlayback.onFrame(0)
        old.clearAudioList()
        old.clear()
        // Same ids are valid in the replacement pool, but only its own
        // generation can issue playback/unload operations.
        assertEquals(listOf("play:7"), replacementPool.actions.toList())
        SVGASoundManager.setVolume(0.4f)
        replacementPlayback.pause()
        replacementPlayback.resume()
        replacementPlayback.stop()
        replacement.clear()
        assertEquals(listOf("play:7", "volume:42:0.4", "pause:42", "resume:42", "stop:42", "unload:7"),
            replacementPool.actions.toList())
    }

    @Test fun silentPlaybackNeverTakesGlobalSoundPoolLock() {
        val video = SVGAVideoEntity(MovieEntity.Builder().build(), RuntimeEnvironment.getApplication().cacheDir)
        val playback = SVGAAudioPlayback(video)
        try {
            whileManagerLockHeld {
                playback.begin(0)
                repeat(60) { playback.onFrame(it) }
                playback.stop()
            }
        } finally { video.clear() }
    }

    @Test fun sharedPlaybackRegistersOnlyAtStreamTransitionsAndStillReceivesVolume() {
        SVGASoundManager.init()
        val video = video(checkNotNull(SVGASoundManager.captureActivePoolGeneration()))
        val playback = SVGAAudioPlayback(video)
        val recording = pool()
        try {
            playback.onFrame(0)
            whileManagerLockHeld {
                playback.onFrame(1)
                playback.onFrame(2)
            }
            SVGASoundManager.setVolume(0.3f)
            playback.onFrame(5)
            // No per-frame unregister after the last sound ends.
            whileManagerLockHeld {
                playback.onFrame(6)
                playback.stop()
            }
            SVGASoundManager.setVolume(0.4f)
            assertEquals(listOf("play:7", "volume:42:0.3", "stop:42"), recording.actions.toList())
            // Replaying the same drawable must subscribe again.
            playback.begin(0)
            playback.onFrame(0)
            SVGASoundManager.setVolume(0.5f)
            playback.stop()
            assertEquals(listOf("play:7", "volume:42:0.3", "stop:42",
                "play:7", "volume:42:0.5", "stop:42"), recording.actions.toList())
        } finally { playback.stop(); video.clear() }
    }

    private fun whileManagerLockHeld(action: () -> Unit) {
        val lock = SVGASoundManager::class.java.getDeclaredField("lock").apply { isAccessible = true }
            .get(SVGASoundManager)
        val worker = Executors.newSingleThreadExecutor()
        try {
            synchronized(lock) {
                worker.submit { action() }.get(5, TimeUnit.SECONDS)
            }
        } finally {
            worker.shutdown()
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test fun releaseCannotReplacePoolWhileGenerationBoundNativeOperationRuns() {
        SVGASoundManager.init()
        val generation = checkNotNull(SVGASoundManager.captureActivePoolGeneration())
        val oldPool = pool()
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val replacementStarted = CountDownLatch(1)
        oldPool.enterStop = entered
        oldPool.exitStop = unblock
        val workers = Executors.newFixedThreadPool(2)
        try {
            val stopping = workers.submit { SVGASoundManager.stop(42, generation) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val replacing = workers.submit {
                replacementStarted.countDown()
                SVGASoundManager.release()
                SVGASoundManager.init()
            }
            assertTrue(replacementStarted.await(5, TimeUnit.SECONDS))
            try {
                replacing.get(150, TimeUnit.MILLISECONDS)
                fail("Pool replacement overtook in-progress native operation")
            } catch (_: TimeoutException) {
                assertEquals(generation, SVGASoundManager.currentGeneration())
            }
            unblock.countDown()
            stopping.get(5, TimeUnit.SECONDS)
            replacing.get(5, TimeUnit.SECONDS)
            assertNotEquals(generation, SVGASoundManager.currentGeneration())
            assertEquals(listOf("stop:42", "release"), oldPool.actions.toList())
            val current = pool()
            SVGASoundManager.stop(42, generation)
            SVGASoundManager.unload(7, generation)
            assertTrue(current.actions.isEmpty())
        } finally {
            unblock.countDown()
            workers.shutdownNow()
        }
    }
}
