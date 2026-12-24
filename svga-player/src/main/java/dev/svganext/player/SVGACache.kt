package dev.svganext.player

import android.content.Context
import dev.svganext.player.utils.log.LogUtils
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * SVGA 缓存管理
 */
object SVGACache {
    enum class Type {
        DEFAULT,
        FILE
    }

    const val DEFAULT_MAX_DISK_CACHE_BYTES: Long = 128L * 1024 * 1024
    private const val AUDIO_EVICTION_GRACE_MILLIS: Long = 60_000L

    private const val TAG = "SVGACache"
    private var type: Type = Type.DEFAULT
    private val audioFileLock = Any()
    private val diskThreadNum = AtomicInteger(0)
    private val diskExecutor = ThreadPoolExecutor(
        0,
        1,
        10L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue()
    ) { r ->
        Thread(r, "SVGACache-Disk-${diskThreadNum.getAndIncrement()}").apply { isDaemon = true }
    }
    private val trimScheduled = AtomicBoolean(false)

    @Volatile
    private var maxDiskCacheBytes: Long = DEFAULT_MAX_DISK_CACHE_BYTES

    private var cacheDir: String = "/"
        get() {
            if (field != "/") {
                val dir = File(field)
                if (!dir.exists()) {
                    dir.mkdirs()
                }
            }
            return field
        }


    fun onCreate(context: Context?) {
        onCreate(context, Type.DEFAULT)
    }

    fun onCreate(context: Context?, type: Type) {
        if (isInitialized()) return
        context ?: return
        cacheDir = "${context.cacheDir.absolutePath}/svga-next/"
        File(cacheDir).takeIf { !it.exists() }?.mkdirs()
        this.type = type
    }

    fun setMaxDiskCacheBytes(maxBytes: Long) {
        require(maxBytes >= 0L) { "Max disk cache bytes cannot be negative" }
        maxDiskCacheBytes = maxBytes
    }

    fun getMaxDiskCacheBytes(): Long = maxDiskCacheBytes

    internal fun touch(file: File) {
        try {
            if (file.exists()) {
                file.setLastModified(System.currentTimeMillis())
            }
        } catch (_: Exception) {
        }
    }

    internal fun writeAudioFileIfMissing(file: File, bytes: ByteArray) {
        synchronized(audioFileLock) {
            if (!file.isFile || file.length() != bytes.size.toLong()) {
                FileOutputStream(file).use { it.write(bytes) }
            }
            touch(file)
        }
    }

    internal fun scheduleTrimIfNeeded() {
        if (!isInitialized()) return
        if (trimScheduled.compareAndSet(false, true)) {
            try {
                diskExecutor.execute {
                    try {
                        trimCache(maxDiskCacheBytes)
                    } finally {
                        trimScheduled.set(false)
                    }
                }
            } catch (_: Exception) {
                trimScheduled.set(false)
            }
        }
    }

    /** Evicts least-recently-used idle disk cache entries until usage fits within [targetBytes]. */
    fun trimCache(targetBytes: Long = maxDiskCacheBytes) {
        require(targetBytes >= 0L) { "Target disk cache bytes cannot be negative" }
        if (!isInitialized()) return
        val root = File(cacheDir)
        val children = root.listFiles() ?: return
        data class DiskEntry(val file: File, val key: String?, val bytes: Long, val lastModified: Long, val isAudio: Boolean)

        val animationEntries = ArrayList<DiskEntry>()
        val audioEntries = ArrayList<DiskEntry>()
        var totalBytes = 0L
        for (child in children) {
            val name = child.name
            if (name.startsWith(".") || name.endsWith(".pending")) continue
            val bytes = entrySizeBytes(child)
            val mtime = child.lastModified()
            when {
                child.isDirectory -> {
                    totalBytes += bytes
                    animationEntries.add(DiskEntry(child, name, bytes, mtime, isAudio = false))
                }
                name.endsWith(".svga") -> {
                    totalBytes += bytes
                    animationEntries.add(DiskEntry(child, name.removeSuffix(".svga"), bytes, mtime, isAudio = false))
                }
                name.endsWith(".mp3") -> {
                    totalBytes += bytes
                    audioEntries.add(DiskEntry(child, null, bytes, mtime, isAudio = true))
                }
            }
        }
        if (totalBytes <= targetBytes) return

        val comparator = compareBy<DiskEntry>({ it.lastModified }, { it.file.name })
        animationEntries.sortWith(comparator)
        for (entry in animationEntries) {
            if (totalBytes <= targetBytes) break
            val key = entry.key ?: continue
            var removed = false
            fileLocks.tryWithLockIfIdle(key) {
                if (entry.file.exists()) {
                    if (entry.file.isDirectory) {
                        clearDir(entry.file.absolutePath)
                    }
                    removed = entry.file.delete() || !entry.file.exists()
                }
            }
            if (removed) {
                totalBytes -= entry.bytes
            }
        }
        if (totalBytes <= targetBytes) return

        audioEntries.sortWith(comparator)
        for (entry in audioEntries) {
            if (totalBytes <= targetBytes) break
            val removed = synchronized(audioFileLock) {
                if (!entry.file.exists()) {
                    false
                } else if (targetBytes > 0L && System.currentTimeMillis() - entry.file.lastModified() < AUDIO_EVICTION_GRACE_MILLIS) {
                    false
                } else {
                    entry.file.delete()
                }
            }
            if (removed) {
                totalBytes -= entry.bytes
            }
        }
    }

    private fun entrySizeBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        var sum = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(file)
        while (stack.isNotEmpty()) {
            val dir = stack.removeLast()
            val nested = dir.listFiles() ?: continue
            for (item in nested) {
                if (item.isDirectory) stack.addLast(item) else sum += item.length()
            }
        }
        return sum
    }

    /**
     * 清理缓存
     */
    fun clearCache() {
        if (!isInitialized()) {
            LogUtils.error(TAG, "SVGACache is not init!")
            return
        }
        diskExecutor.execute {
            trimCache(0L)
            LogUtils.info(TAG, "Clear svga cache done!")
        }
    }

    // 清除目录下的所有文件
    internal fun clearDir(path: String) {
        try {
            val dir = File(path)
            dir.takeIf { it.exists() }?.let { parentDir ->
                parentDir.listFiles()?.forEach { file ->
                    if (!file.exists()) {
                        return@forEach
                    }
                    if (file.isDirectory && file.canonicalFile.parentFile == parentDir.canonicalFile &&
                        file.canonicalFile.name == file.name) {
                        clearDir(file.absolutePath)
                    }
                    file.delete()
                }
            }
        } catch (e: Exception) {
            LogUtils.error(TAG, "Clear svga cache path: $path fail", e)
        }
    }

    fun isInitialized(): Boolean {
        return "/" != cacheDir && File(cacheDir).exists()
    }

    fun isDefaultCache(): Boolean = type == Type.DEFAULT

    fun isCached(cacheKey: String): Boolean {
        if (!isInitialized()) return false
        return if (isDefaultCache()) {
            buildCacheDir(cacheKey)
        } else {
            buildSvgaFile(
                    cacheKey
            )
        }.exists()
    }

    fun buildCacheKey(str: String): String {
        val messageDigest = MessageDigest.getInstance("MD5")
        messageDigest.update(str.toByteArray(charset("UTF-8")))
        val digest = messageDigest.digest()
        var sb = ""
        for (b in digest) {
            sb += String.format("%02x", b)
        }
        return sb
    }

    fun buildCacheKey(url: URL): String = buildCacheKey(url.toString())

    private fun cacheArtifact(key: String, suffix: String): File {
        require(key.isNotBlank() && !File(key).isAbsolute && !key.contains('\\') &&
            key.split('/').none { it.isEmpty() || it == "." || it == ".." }) {
            "SVGA cache key must be a relative path inside the cache directory"
        }
        check(isInitialized()) { "SVGACache is not initialized" }
        val root = File(cacheDir).canonicalFile
        val file = File(root, key + suffix)
        require(file.canonicalPath.startsWith(root.path + File.separator)) {
            "SVGA cache key escapes the cache directory"
        }
        return file
    }

    fun buildCacheDir(cacheKey: String): File = cacheArtifact(cacheKey, "")

    fun buildSvgaFile(cacheKey: String): File = cacheArtifact(cacheKey, ".svga")

    fun buildAudioFile(audio: String): File = cacheArtifact(audio, ".mp3")

}
