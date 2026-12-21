// SPDX-License-Identifier: Apache-2.0
package dev.svganext.runtime

import java.io.File as IoFile
import java.net.URL

/** A local asset, local file, or HTTP(S) animation. */
sealed class SvgaSource {
    data class Asset(val path: String) : SvgaSource() {
        init {
            require(path.isNotBlank() && !path.startsWith("/") && path.split('/').none { it == ".." }) {
                "Asset path must be a non-empty relative path"
            }
        }
    }

    data class File(val file: IoFile) : SvgaSource()

    data class Url(val url: String) : SvgaSource() {
        init {
            val parsed = URL(url)
            require(parsed.protocol == "http" || parsed.protocol == "https") { "Only HTTP(S) URLs are supported" }
            require(parsed.host.isNotEmpty()) { "URL must contain a host" }
        }
    }

    internal fun identity(): String = when (this) {
        is Asset -> "asset:$path"
        is File -> "file:${file.canonicalPath}:${file.length()}:${file.lastModified()}"
        is Url -> "url:$url"
    }
}

/**
 * Optional, deliberately limited bitmap sampling tiers. ORIGINAL is the
 * default for dynamic text, large gifts and exact source quality. The small
 * tiers are explicit opt-ins, not a guarantee that every bitmap is resized
 * to the tier's dimensions (the parser uses power-of-two sampling).
 */
enum class SvgaDecodeTier(val targetPixels: Int) {
    ORIGINAL(0), SMALL(128), MEDIUM(256),
}

/** Request describing an animation source and optional stable sampling tier. */
data class SvgaRequest @JvmOverloads constructor(
    val source: SvgaSource,
    val decodeTier: SvgaDecodeTier = SvgaDecodeTier.ORIGINAL,
) {
    /** File identity uses path, length and mtime; replace a file atomically when updating its content. */
    val cacheKey: String
        get() = if (decodeTier == SvgaDecodeTier.ORIGINAL) source.identity()
                else "tier:${decodeTier.name}:${source.identity()}"
}

data class SvgaConfig(val memoryCacheBytes: Long = 32L * 1024 * 1024) {
    init {
        require(memoryCacheBytes >= 0) { "Cache budget cannot be negative" }
    }
}

/** Cancelling suppresses callbacks and releases any queued result. Delivered leases belong to the caller. */
fun interface CancelHandle : AutoCloseable {
    fun cancel()
    override fun close() = cancel()
}
