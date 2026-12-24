package dev.svganext.player

/**
 * @author Devin
 *
 * Created on 2/24/21.
 */
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import dev.svganext.player.utils.log.LogUtils
import java.io.FileDescriptor
import java.util.WeakHashMap

/**
 * Author : llk
 * Time : 2020/10/24
 * Description : svga 音频加载管理类
 * 将 SoundPool 抽取到单例里边，规避 load 资源之后不回调 onLoadComplete 的问题。
 *
 * 需要对 SVGASoundManager 进行初始化
 *
 * 相关文章：Android SoundPool 崩溃问题研究
 * https://zhuanlan.zhihu.com/p/29985198
 */
object SVGASoundManager {

    private val TAG = SVGASoundManager::class.java.simpleName

    @Volatile
    private var soundPool: SoundPool? = null

    private val lock = Any()
    private val poolGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    private val soundCallBackMap: MutableMap<Int, SVGASoundCallBack> = mutableMapOf()
    private val playbacks = WeakHashMap<SVGAAudioPlayback, Boolean>()

    /**
     * 音量设置，范围在 [0, 1] 之间
     */
    @Volatile
    private var volume: Float = 1f
    private var volumeUpdateVersion = 0L

    /**
     * 音频回调
     */
    internal interface SVGASoundCallBack {

        // Every load reaches a terminal state, including native load failures.
        fun onComplete(status: Int)
    }

    fun init() {
        init(20)
    }

    fun init(maxStreams: Int) {
        synchronized(lock) {
            if (soundPool != null) return
            val created = getSoundPool(maxStreams)
            try {
                created.setOnLoadCompleteListener { pool, soundId, status ->
                    val callback = synchronized(lock) {
                        if (pool === soundPool) soundCallBackMap.remove(soundId) else null
                    }
                    callback?.onComplete(status)
                }
                soundPool = created
            } catch (error: Throwable) {
                try { created.release() } catch (cleanupError: Throwable) {
                    if (cleanupError !== error) error.addSuppressed(cleanupError)
                }
                throw error
            }
        }
    }

    /** Releases the pool and terminates pending loads; increments pool generation for cached entities. */
    fun release() {
        val (pool, callbacks) = synchronized(lock) {
            poolGeneration.incrementAndGet()
            val pool = soundPool
            soundPool = null
            val callbacks = soundCallBackMap.values.toList()
            soundCallBackMap.clear()
            playbacks.clear()
            pool to callbacks
        }
        var failure: Throwable? = null
        fun cleanup(action: () -> Unit) {
            try { action() } catch (error: Throwable) {
                val previous = failure
                if (previous == null) failure = error
                else if (previous !== error) previous.addSuppressed(error)
            }
        }
        cleanup { pool?.setOnLoadCompleteListener(null) }
        cleanup { pool?.release() }
        callbacks.forEach { callback -> cleanup { callback.onComplete(-1) } }
        failure?.let { throw it }
    }

    /**
     * 根据当前播放实体，设置音量
     *
     * @param volume 范围在 [0, 1]
     * @param entity 根据需要控制对应 entity 音量大小，若为空则控制所有正在播放的音频音量
     */
    fun setVolume(volume: Float, entity: SVGAVideoEntity? = null) {
        if (!volume.isFinite() || volume < 0f || volume > 1f) {
            LogUtils.error(TAG, "The volume level is in the range of 0 to 1 ")
            return
        }

        val (version, active) = synchronized(lock) {
            if (soundPool == null) return
            if (entity == null) this.volume = volume
            ++volumeUpdateVersion to playbacks.keys.filter { entity == null || it.videoItem === entity }
        }
        // Never call a playback while holding the pool lock: rendering takes
        // its own playback monitor before invoking the manager. Stamp updates
        // so two concurrent calls cannot apply older volume after newer volume.
        active.forEach { it.setVolume(volume, version) }
    }

    internal fun registerPlayback(playback: SVGAAudioPlayback) {
        synchronized(lock) {
            if (activePool(playback.videoItem.soundPoolGeneration) != null) playbacks[playback] = true
        }
    }

    internal fun unregisterPlayback(playback: SVGAAudioPlayback) {
        synchronized(lock) { playbacks.remove(playback) }
    }

    internal fun setStreamVolume(streamId: Int, value: Float) = setStreamVolumeForGeneration(streamId, value, null)

    internal fun setStreamVolume(streamId: Int, value: Float, expectedGeneration: Long) =
        setStreamVolumeForGeneration(streamId, value, expectedGeneration)

    private fun setStreamVolumeForGeneration(streamId: Int, value: Float, expectedGeneration: Long?) {
        synchronized(lock) { activePool(expectedGeneration)?.setVolume(streamId, value, value) }
    }

    /**
     * 是否初始化
     * 如果没有初始化，就使用原来SvgaPlayer库的音频加载逻辑。
     * @return true 则已初始化， 否则为 false
     */
    fun isInit(): Boolean {
        return soundPool != null
    }

    internal fun currentGeneration(): Long = poolGeneration.get()

    internal fun captureActivePoolGeneration(): Long? = synchronized(lock) {
        if (soundPool != null) poolGeneration.get() else null
    }

    private fun checkInit(): Boolean {
        val isInit = isInit()
        if (!isInit) {
            LogUtils.error(TAG, "soundPool is null, you need call init() !!!")
        }
        return isInit
    }

    private fun getSoundPool(maxStreams: Int) = if (Build.VERSION.SDK_INT >= 21) {
        val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .build()
        SoundPool.Builder().setAudioAttributes(attributes)
                .setMaxStreams(maxStreams)
                .build()
    } else {
        SoundPool(maxStreams, AudioManager.STREAM_MUSIC, 0)
    }

    internal fun load(callBack: SVGASoundCallBack?,
                      fd: FileDescriptor?,
                      offset: Long,
                      length: Long,
                      priority: Int,
                      expectedGeneration: Long? = null): Int {
        // Check active pool & expected generation inside the lock so release()+init() cannot load
        // a sample into a newer pool while the caller still tracks the prior generation.
        var uninitialized = false
        val soundId = synchronized(lock) {
            val pool = soundPool
            if (pool == null) {
                uninitialized = true
                -1
            } else if (expectedGeneration != null && poolGeneration.get() != expectedGeneration) {
                -1
            } else {
                val id = pool.load(fd, offset, length, priority)
                if (callBack != null && id > 0) soundCallBackMap[id] = callBack
                id
            }
        }
        if (uninitialized) {
            LogUtils.error(TAG, "soundPool is null, you need call init() !!!")
            return -1
        }
        LogUtils.debug(TAG, "load soundId=$soundId callBack=$callBack")
        if (soundId <= 0) callBack?.onComplete(-1)
        return soundId
    }

    // Must only be called under lock. Generation validation and the native
    // operation are one critical section; release/init cannot swap IDs between
    // validation and use. Public legacy calls intentionally target current pool.
    private fun activePool(expectedGeneration: Long?): SoundPool? =
        soundPool?.takeIf { expectedGeneration == null || poolGeneration.get() == expectedGeneration }

    fun unload(soundId: Int) = unloadForGeneration(soundId, null)

    internal fun unload(soundId: Int, expectedGeneration: Long) = unloadForGeneration(soundId, expectedGeneration)

    private fun unloadForGeneration(soundId: Int, expectedGeneration: Long?) {
        synchronized(lock) {
            val pool = activePool(expectedGeneration) ?: return
            try { pool.unload(soundId) }
            finally { soundCallBackMap.remove(soundId) }
        }
    }

    internal fun play(soundId: Int): Int = playForGeneration(soundId, null, null)

    internal fun play(soundId: Int, expectedGeneration: Long, playback: SVGAAudioPlayback): Int =
        playForGeneration(soundId, expectedGeneration, playback)

    private fun playForGeneration(soundId: Int, expectedGeneration: Long?, playback: SVGAAudioPlayback?): Int =
        synchronized(lock) {
            val pool = activePool(expectedGeneration) ?: return@synchronized -1
            val streamId = pool.play(soundId, volume, volume, 1, 0, 1.0f)
            // Register at the same linearization point as native play, so a
            // global volume update cannot miss a just-started shared stream.
            if (streamId > 0 && playback != null) playbacks[playback] = true
            streamId
        }

    fun stop(soundId: Int) = stopForGeneration(soundId, null)
    internal fun stop(soundId: Int, expectedGeneration: Long) = stopForGeneration(soundId, expectedGeneration)
    private fun stopForGeneration(soundId: Int, expectedGeneration: Long?) {
        synchronized(lock) { activePool(expectedGeneration)?.stop(soundId) }
    }

    internal fun resume(soundId: Int) = resumeForGeneration(soundId, null)
    internal fun resume(soundId: Int, expectedGeneration: Long) = resumeForGeneration(soundId, expectedGeneration)
    private fun resumeForGeneration(soundId: Int, expectedGeneration: Long?) {
        synchronized(lock) { activePool(expectedGeneration)?.resume(soundId) }
    }

    internal fun pause(soundId: Int) = pauseForGeneration(soundId, null)
    internal fun pause(soundId: Int, expectedGeneration: Long) = pauseForGeneration(soundId, expectedGeneration)
    private fun pauseForGeneration(soundId: Int, expectedGeneration: Long?) {
        synchronized(lock) { activePool(expectedGeneration)?.pause(soundId) }
    }
}
