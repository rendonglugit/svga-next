package dev.svganext.player.bitmap

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.svganext.player.DecodeBudget
import dev.svganext.player.DecodeLimitException

/**
 * Bitmap 解码器
 *
 * <T> 需要加载的数据类型
 *
 * Create by im_dsd 2020/7/7 17:39
 */
internal abstract class SVGABitmapDecoder<T> {

    fun decodeBitmapFrom(data: T, reqWidth: Int, reqHeight: Int): Bitmap? =
        DecodeBudget.open().use { decodeBitmapFrom(data, reqWidth, reqHeight, it) }

    fun decodeBitmapFrom(data: T, reqWidth: Int, reqHeight: Int, budget: DecodeBudget.Scope,
        preferredConfig: Bitmap.Config = Bitmap.Config.RGB_565): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            inPreferredConfig = preferredConfig
        }
        onDecode(data, options)
        val width = options.outWidth
        val height = options.outHeight
        if (width <= 0 || height <= 0) return null
        val pixels = width.toLong() * height
        if (pixels > budget.limits.maxBitmapPixels) {
            throw DecodeLimitException("SVGA bitmap pixel limit exceeded ($width x $height)")
        }
        options.inSampleSize = BitmapSampleSizeCalculator.calculate(options, reqWidth, reqHeight)
        val sample = options.inSampleSize.toLong().coerceAtLeast(1L)
        val decodedPixels = ((width.toLong() + sample - 1) / sample) *
            ((height.toLong() + sample - 1) / sample)
        // Reserve before native allocation, allowing ARGB (including transparent PNGs).
        if (decodedPixels > Long.MAX_VALUE / 4) throw DecodeLimitException("SVGA bitmap size overflow")
        val estimated = decodedPixels * 4
        budget.reserveBitmap(estimated)
        options.inJustDecodeBounds = false
        val bitmap = onDecode(data, options) ?: return null
        val extra = bitmap.allocationByteCount.toLong() - estimated
        if (extra > 0) {
            try { budget.reserveBitmap(extra) }
            catch (error: Exception) { bitmap.recycle(); throw error }
        }
        return bitmap
    }

    abstract fun onDecode(data: T, ops: BitmapFactory.Options): Bitmap?
}