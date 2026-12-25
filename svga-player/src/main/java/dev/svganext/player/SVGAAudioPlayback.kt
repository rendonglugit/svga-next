package dev.svganext.player

import android.util.Log
import dev.svganext.player.entities.SVGAAudioEntity

/** Per-drawable stream ownership. The cached entity owns only reusable sound samples. */
internal class SVGAAudioPlayback(
    val videoItem: SVGAVideoEntity,
    player: StreamPlayer? = null
) {
    private val player: StreamPlayer = player ?: EntityStreamPlayer(videoItem, this)
    private var appliedVolumeVersion = Long.MIN_VALUE
    // Accessed only under the playback monitor. A manager release can remove
    // this entry first; the old generation cannot be registered into a new pool.
    private var registeredWithSharedPool = false
    internal interface StreamPlayer {
        fun play(sampleId: Int): Int
        fun stop(streamId: Int)
        fun pause(streamId: Int)
        fun resume(streamId: Int)
        fun setVolume(streamId: Int, volume: Float)
    }

    private fun trace(action: String, streamId: Int) {
        if (Log.isLoggable("SvgaStreamTrace", Log.DEBUG)) {
            Log.d("SvgaStreamTrace", "owner=${System.identityHashCode(this)} $action stream=$streamId")
        }
    }

    private fun stopStream(streamId: Int) {
        player.stop(streamId)
        trace("stop", streamId)
    }

    private val streams = mutableMapOf<SVGAAudioEntity, Int>()
    private var lastFrame = -1
    private var paused = false
    private var reverse = false
    private var traversalStart = 0

    /**
     * Start a new traversal. Only cues starting within this range are eligible.
     * SoundPool cannot seek or play samples backwards; reverse playback is silent.
     */
    @Synchronized
    fun begin(startFrame: Int, reverse: Boolean = false) {
        stop()
        traversalStart = startFrame.coerceAtLeast(0)
        lastFrame = traversalStart - 1
        this.reverse = reverse
    }

    @Synchronized
    fun onFrame(frameIndex: Int) {
        if (paused || reverse || frameIndex < traversalStart || frameIndex == lastFrame) return
        // Standalone drawables may loop by moving back to an earlier frame.
        // Views explicitly begin each iteration using their configured start frame.
        if (frameIndex < lastFrame) begin(traversalStart)
        val previousFrame = lastFrame
        lastFrame = frameIndex
        videoItem.audioList.forEach { audio ->
            if (audio.endFrame <= frameIndex) {
                streams.remove(audio)?.let(::stopStream)
            } else if (audio.startFrame > previousFrame && audio.startFrame <= frameIndex &&
                audio.endFrame > audio.startFrame
            ) {
                // Detect crossed cues after a delayed frame. Do not replay cues
                // whose entire interval has already elapsed.
                streams.remove(audio)?.let(::stopStream)
                audio.soundID?.let { sampleId ->
                    val streamId = player.play(sampleId)
                    if (streamId > 0) {
                        streams[audio] = streamId
                        if (videoItem.usesSharedSoundPool && !registeredWithSharedPool) {
                            // Native play already registers atomically; the explicit
                            // transition also supports an injected StreamPlayer.
                            registeredWithSharedPool = true
                            SVGASoundManager.registerPlayback(this)
                        }
                        trace("play", streamId)
                    }
                }
            }
        }
        if (streams.isEmpty()) unregisterIfRegistered()
    }

    private fun unregisterIfRegistered() {
        if (registeredWithSharedPool) {
            SVGASoundManager.unregisterPlayback(this)
            registeredWithSharedPool = false
        }
    }

    @Synchronized
    fun pause() {
        paused = true
        streams.values.forEach(player::pause)
    }

    @Synchronized
    fun resume() {
        paused = false
        streams.values.forEach(player::resume)
    }

    @Synchronized
    fun stop() {
        streams.values.forEach(::stopStream)
        streams.clear()
        lastFrame = -1
        paused = false
        reverse = false
        traversalStart = 0
        unregisterIfRegistered()
    }

    @Synchronized
    fun setVolume(volume: Float) = streams.values.forEach { player.setVolume(it, volume) }

    @Synchronized
    fun setVolume(volume: Float, version: Long) {
        if (version <= appliedVolumeVersion) return
        appliedVolumeVersion = version
        setVolume(volume)
    }

    private class EntityStreamPlayer(
        private val videoItem: SVGAVideoEntity,
        private val playback: SVGAAudioPlayback,
    ) : StreamPlayer {
        override fun play(sampleId: Int): Int = if (videoItem.usesSharedSoundPool) {
            SVGASoundManager.play(sampleId, videoItem.soundPoolGeneration, playback)
        } else {
            videoItem.soundPool?.play(sampleId, 1f, 1f, 1, 0, 1f) ?: 0
        }

        override fun stop(streamId: Int) {
            if (videoItem.usesSharedSoundPool) {
                SVGASoundManager.stop(streamId, videoItem.soundPoolGeneration)
            } else videoItem.soundPool?.stop(streamId)
        }

        override fun pause(streamId: Int) {
            if (videoItem.usesSharedSoundPool) {
                SVGASoundManager.pause(streamId, videoItem.soundPoolGeneration)
            } else videoItem.soundPool?.pause(streamId)
        }

        override fun resume(streamId: Int) {
            if (videoItem.usesSharedSoundPool) {
                SVGASoundManager.resume(streamId, videoItem.soundPoolGeneration)
            } else videoItem.soundPool?.resume(streamId)
        }

        override fun setVolume(streamId: Int, volume: Float) {
            if (videoItem.usesSharedSoundPool) {
                SVGASoundManager.setStreamVolume(streamId, volume, videoItem.soundPoolGeneration)
            } else videoItem.soundPool?.setVolume(streamId, volume, volume)
        }
    }
}
