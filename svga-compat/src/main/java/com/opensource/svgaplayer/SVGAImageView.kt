// SPDX-License-Identifier: Apache-2.0
package com.opensource.svgaplayer

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import dev.svganext.player.SVGAImageView as CoreSVGAImageView
import dev.svganext.player.SVGAVideoEntity as CoreEntity
import dev.svganext.player.SVGADrawable as CoreDrawable
import dev.svganext.player.SVGADynamicEntity as CoreDynamicEntity

/**
 * Drop-in replacement for com.opensource.svgaplayer.SVGAImageView.
 *
 * Supports common legacy XML declarations (app:source, autoPlay, loopCount,
 * fillMode) and Java/Kotlin source migration, with reusable Canvas scratch
 * storage and reference-counted resource ownership. Validate actual assets and
 * integration behavior; complete ABI or pixel-equivalence is not guaranteed.
 */
open class SVGAImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : CoreSVGAImageView(context, attrs, defStyleAttr) {

    private var currentEntity: SVGAVideoEntity? = null

    var startAfterAttached: Boolean = false

    override fun adoptXmlVideoItem(videoItem: CoreEntity): CoreEntity =
        if (videoItem is SVGAVideoEntity) videoItem else SVGAVideoEntity(videoItem)

    override fun setVideoItem(videoItem: CoreEntity?) {
        setVideoItem(videoItem, CoreDynamicEntity())
    }

    override fun setVideoItem(videoItem: CoreEntity?, dynamicItem: CoreDynamicEntity?) {
        val entity = when (videoItem) {
            null -> null
            is SVGAVideoEntity -> videoItem
            else -> SVGAVideoEntity(videoItem)
        }
        super.setVideoItem(entity, dynamicItem)
    }

    override fun setImageDrawable(drawable: Drawable?) {
        val next = (drawable as? CoreDrawable)?.videoItem as? SVGAVideoEntity
        val previous = currentEntity
        if (next === previous) {
            super.setImageDrawable(drawable)
            return
        }
        next?.attachView(this)
        try {
            stopAnimation(false)
            super.setImageDrawable(drawable)
            currentEntity = next
        } catch (error: Throwable) {
            next?.detachView(this)
            throw error
        }
        // Stop/remove the previous drawable before releasing its ownership.
        previous?.detachView(this)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        currentEntity?.attachView(this)
        if (startAfterAttached && drawable != null && !isAnimating) {
            startAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        // Base clear() removes the drawable and releases the view claim.
    }

    fun startAnimationFromAppointFrame(videoItem: CoreEntity?, frame: Int) {
        setVideoItem(videoItem)
        val total = videoItem?.frames ?: 0
        if (total > 0) {
            startAnimation(frame, (total - 1).coerceAtLeast(frame), false)
        } else {
            startAnimation()
        }
    }

    @JvmOverloads
    fun startAnimationFromAppointFrame(frame: Int, reverse: Boolean = false) {
        val total = (drawable as? CoreDrawable)?.videoItem?.frames ?: 0
        if (total > 0) {
            startAnimation(frame, (total - 1).coerceAtLeast(frame), reverse)
        } else {
            startAnimation()
        }
    }
}
