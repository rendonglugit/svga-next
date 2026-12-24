package dev.svganext.player.drawer

import android.graphics.Canvas
import android.widget.ImageView
import dev.svganext.player.SVGAVideoEntity
import dev.svganext.player.entities.SVGAVideoSpriteEntity
import dev.svganext.player.entities.SVGAVideoSpriteFrameEntity
import dev.svganext.player.utils.SVGAScaleInfo
import java.lang.ref.WeakReference

/**
 * Created by cuiminghui on 2017/3/29.
 */

open internal class SGVADrawer(val videoItem: SVGAVideoEntity) {
    val scaleInfo = SVGAScaleInfo()

    // Only one slot per sprite, not one plan per frame. Keep the source list
    // weakly so clearing the entity does not pin all its frame data here.
    private var plannedSource: WeakReference<List<SVGAVideoSpriteEntity>>? = null
    private var slots = emptyArray<SVGADrawerSprite?>()
    private val visible = ArrayList<SVGADrawerSprite>()
    private var matteSlots = emptyArray<SVGADrawerSprite?>()

    internal class SVGADrawerSprite(
        val imageKey: String,
        val matteKey: String?,
        val isMatte: Boolean,
        val bitmapKey: String,
        val maskSlot: Int,
        val matteSlot: Int,
    ) {
        var frame: SVGAVideoSpriteFrameEntity? = null
        val frameEntity get() = checkNotNull(frame)
    }

    private fun prepare(source: List<SVGAVideoSpriteEntity>) {
        if (plannedSource?.get() === source) return
        clearSpritePlan()
        val masks = HashMap<String, Int>()
        source.forEach { sprite ->
            val key = sprite.imageKey
            if (key != null && key.endsWith(".matte") && !masks.containsKey(key)) {
                masks[key] = masks.size
            }
        }
        matteSlots = arrayOfNulls(masks.size)
        slots = Array(source.size) { index ->
            val sprite = source[index]
            val imageKey = sprite.imageKey ?: return@Array null
            val matte = imageKey.endsWith(".matte")
            SVGADrawerSprite(imageKey, sprite.matteKey, matte,
                if (matte) imageKey.removeSuffix(".matte") else imageKey,
                masks[imageKey] ?: -1, sprite.matteKey?.let { masks[it] } ?: -1)
        }
        plannedSource = WeakReference(source)
    }

    /** Scratch list valid until releaseFrameSprites; drawer is single-threaded. */
    internal fun requestFrameSprites(frameIndex: Int): List<SVGADrawerSprite> {
        val source = videoItem.spriteList
        prepare(source)
        visible.clear()
        matteSlots.fill(null)
        for (index in source.indices) {
            val slot = slots[index] ?: continue
            val frames = source[index].frames
            if (frameIndex !in frames.indices) continue
            val frame = frames[frameIndex]
            if (!slot.isMatte && frame.alpha <= 0.0) continue
            slot.frame = frame
            visible.add(slot)
        }
        return visible
    }

    internal fun rememberMatte(sprite: SVGADrawerSprite) {
        if (sprite.maskSlot >= 0) matteSlots[sprite.maskSlot] = sprite
    }

    internal fun findMatte(sprite: SVGADrawerSprite): SVGADrawerSprite? =
        if (sprite.matteSlot >= 0) matteSlots[sprite.matteSlot] else null

    internal fun releaseFrameSprites(sprites: List<SVGADrawerSprite>) {
        for (index in sprites.indices) sprites[index].frame = null
        visible.clear()
        matteSlots.fill(null)
    }

    internal fun clearSpritePlan() {
        releaseFrameSprites(visible)
        slots = emptyArray()
        matteSlots = emptyArray()
        plannedSource = null
    }

    open fun drawFrame(canvas: Canvas, frameIndex: Int, scaleType: ImageView.ScaleType) {
        scaleInfo.performScaleType(canvas.width.toFloat(), canvas.height.toFloat(),
            videoItem.videoSize.width.toFloat(), videoItem.videoSize.height.toFloat(), scaleType)
    }
}
