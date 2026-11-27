// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint

/**
 * 示例演示：动态昵称图片承载与自适应缩放工具 (纯 Sample 层工具，不修改 SDK 内核)
 *
 * 演示通过标准 `dynamicEntity.setDynamicImage(bitmap, key)` API 解决两大业务场景：
 * 1. 【动态缩放（Auto-Shrink）】：普通 setDynamicText 遇到超长昵称会截断或折行。
 *    通过业务层生成图片并计算自适应缩放比 (availableWidth / totalContentWidth)，长昵称自动等比缩小。
 * 2. 【SVIP 徽章高保真与防丢失】：将 SVIP / VIP 胶囊徽章与昵称合成为一体化位图。
 */
object SVGADynamicNickname {

    /**
     * SVIP / VIP 徽章样式配置
     */
    data class BadgeConfig(
        val text: String = "SVIP 9",
        val textColor: Int = Color.WHITE,
        val bgGradientStart: Int = Color.rgb(255, 45, 85),
        val bgGradientEnd: Int = Color.rgb(255, 140, 0),
        val strokeColor: Int = Color.rgb(255, 220, 120),
        val icon: Bitmap? = null,
        val cornerRadius: Float = -1f // -1f 表示全圆角半圆胶囊
    )

    /**
     * 昵称绘制配置
     */
    data class Config(
        val baseTextSize: Float = 32f,
        val minScale: Float = 0.30f,
        val textColor: Int = Color.WHITE,
        val textGradientStart: Int? = null,
        val textGradientEnd: Int? = null,
        val isBold: Boolean = true,
        val shadowColor: Int = Color.argb(160, 0, 0, 0),
        val shadowRadius: Float = 4f,
        val shadowDy: Float = 2f,
        val paddingHorizontal: Float = 28f,
        val badgeSpacing: Float = 10f,
        val badge: BadgeConfig? = null,
        val baseBackground: Bitmap? = null
    )

    /**
     * 测量结果
     */
    data class MeasureResult(
        val totalWidth: Float,
        val availableWidth: Float,
        val scale: Float,
        val badgeWidth: Float,
        val textWidth: Float
    )

    /**
     * 测量给定昵称与配置在目标宽度下的缩放比与各组件宽度
     */
    fun measure(
        nickname: String,
        targetWidth: Int,
        config: Config = Config()
    ): MeasureResult {
        val width = maxOf(1, targetWidth)
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = config.baseTextSize
            if (config.isBold) typeface = Typeface.DEFAULT_BOLD
        }
        val textWidth = textPaint.measureText(nickname)
        val fontMetrics = textPaint.fontMetrics
        val textHeight = fontMetrics.descent - fontMetrics.ascent

        var badgeWidth = 0f
        val badge = config.badge
        if (badge != null && badge.text.isNotEmpty()) {
            val badgeHeight = textHeight * 0.9f
            val badgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = badgeHeight * 0.65f
                typeface = Typeface.DEFAULT_BOLD
            }
            val badgeTextW = badgePaint.measureText(badge.text)
            val iconW = badge.icon?.let { if (!it.isRecycled) badgeHeight * 0.8f else 0f } ?: 0f
            val iconMargin = if (iconW > 0) 6f else 0f
            val hPad = badgeHeight * 0.45f
            badgeWidth = hPad * 2 + iconW + iconMargin + badgeTextW
        }

        val spacing = if (badge != null && badgeWidth > 0) config.badgeSpacing else 0f
        val totalContentWidth = badgeWidth + spacing + textWidth
        val availableWidth = maxOf(10f, width - config.paddingHorizontal * 2)

        val rawScale = if (totalContentWidth > availableWidth) availableWidth / totalContentWidth else 1.0f
        val scale = rawScale.coerceIn(config.minScale, 1.0f)

        return MeasureResult(totalContentWidth, availableWidth, scale, badgeWidth, textWidth)
    }

    /**
     * 生成自适应缩放的动态昵称位图
     */
    fun createBitmap(
        nickname: String,
        targetWidth: Int,
        targetHeight: Int,
        config: Config = Config()
    ): Bitmap {
        val width = maxOf(1, targetWidth)
        val height = maxOf(1, targetHeight)
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)

        // 1. 底图绘制（如果传入原始飘带底图）
        config.baseBackground?.let { bg ->
            if (!bg.isRecycled) {
                val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                val srcRect = Rect(0, 0, bg.width, bg.height)
                val dstRect = Rect(0, 0, width, height)
                canvas.drawBitmap(bg, srcRect, dstRect, bgPaint)
            }
        }

        // 2. 测量尺寸与缩放比
        val measured = measure(nickname, width, config)
        val scale = measured.scale
        val totalContentWidth = measured.totalWidth
        val badgeWidth = measured.badgeWidth
        val textWidth = measured.textWidth

        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = config.baseTextSize
            if (config.isBold) typeface = Typeface.DEFAULT_BOLD
            color = config.textColor
            if (config.shadowRadius > 0) {
                setShadowLayer(config.shadowRadius, 0f, config.shadowDy, config.shadowColor)
            }
        }
        val fontMetrics = textPaint.fontMetrics
        val textHeight = fontMetrics.descent - fontMetrics.ascent

        // 3. 应用自适应缩放（以画布中心为基准）
        canvas.save()
        val centerX = width / 2f
        val centerY = height / 2f
        canvas.scale(scale, scale, centerX, centerY)

        val startX = centerX - totalContentWidth / 2f
        var currentX = startX

        // 4. 绘制 SVIP / VIP 徽章
        val badge = config.badge
        if (badge != null && badgeWidth > 0) {
            val badgeHeight = textHeight * 0.9f
            val badgeTop = centerY - badgeHeight / 2f
            val badgeBottom = centerY + badgeHeight / 2f
            val badgeRect = RectF(currentX, badgeTop, currentX + badgeWidth, badgeBottom)
            val radius = if (badge.cornerRadius >= 0f) badge.cornerRadius else badgeHeight / 2f

            // 徽章背景渐变
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                shader = LinearGradient(
                    badgeRect.left, badgeRect.top, badgeRect.right, badgeRect.bottom,
                    badge.bgGradientStart, badge.bgGradientEnd, Shader.TileMode.CLAMP
                )
            }
            canvas.drawRoundRect(badgeRect, radius, radius, bgPaint)

            // 徽章边框
            if (badge.strokeColor != Color.TRANSPARENT) {
                val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 2f
                    color = badge.strokeColor
                }
                canvas.drawRoundRect(badgeRect, radius, radius, strokePaint)
            }

            // 徽章文字与图标
            val badgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = badgeHeight * 0.65f
                typeface = Typeface.DEFAULT_BOLD
                color = badge.textColor
            }
            var badgeDrawX = badgeRect.left + (badgeHeight * 0.45f)
            badge.icon?.let { icon ->
                if (!icon.isRecycled) {
                    val iconSize = badgeHeight * 0.8f
                    val iconDst = RectF(
                        badgeDrawX,
                        centerY - iconSize / 2f,
                        badgeDrawX + iconSize,
                        centerY + iconSize / 2f
                    )
                    canvas.drawBitmap(icon, null, iconDst, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    badgeDrawX += iconSize + 6f
                }
            }
            val badgeMetrics = badgePaint.fontMetrics
            val badgeBaseY = centerY - (badgeMetrics.ascent + badgeMetrics.descent) / 2f
            canvas.drawText(badge.text, badgeDrawX, badgeBaseY, badgePaint)

            currentX += badgeWidth + config.badgeSpacing
        }

        // 5. 绘制昵称文本
        if (config.textGradientStart != null && config.textGradientEnd != null) {
            textPaint.shader = LinearGradient(
                currentX, centerY - textHeight / 2f,
                currentX + textWidth, centerY + textHeight / 2f,
                config.textGradientStart, config.textGradientEnd,
                Shader.TileMode.CLAMP
            )
        }
        val baselineY = centerY - (fontMetrics.ascent + fontMetrics.descent) / 2f
        canvas.drawText(nickname, currentX, baselineY, textPaint)

        canvas.restore()
        return output
    }
}
