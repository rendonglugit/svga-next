package dev.svganext.player

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.widget.ImageView
import dev.svganext.player.drawer.SVGACanvasDrawer

/**
 * Drawables have independent mutable rendering scratch. Use one Drawable,
 * Canvas and DynamicEntity on one rendering thread at a time. Separate
 * Drawables may render a shared prepared entity on independent threads while
 * the entity is retained and its data is not modified. Reentrant drawing of
 * the same Drawable from a custom draw callback is ignored; callbacks may
 * clear/rebind the current Drawable, which aborts the remainder of its frame.
 */
open class SVGADrawable internal constructor(
    val videoItem: SVGAVideoEntity,
    val dynamicItem: SVGADynamicEntity,
    internal val audioPlayback: SVGAAudioPlayback
): Drawable() {

    constructor(videoItem: SVGAVideoEntity, dynamicItem: SVGADynamicEntity) :
            this(videoItem, dynamicItem, SVGAAudioPlayback(videoItem))

    internal constructor(videoItem: SVGAVideoEntity, audioPlayback: SVGAAudioPlayback) :
            this(videoItem, SVGADynamicEntity(), audioPlayback)

    constructor(videoItem: SVGAVideoEntity): this(videoItem, SVGADynamicEntity())

    var cleared = true
        internal set (value) {
            if (field == value) {
                return
            }
            field = value
            invalidateSelf()
        }

    var currentFrame = 0
        internal set (value) {
            if (field == value) {
                return
            }
            field = value
            invalidateSelf()
        }

    var scaleType: ImageView.ScaleType = ImageView.ScaleType.MATRIX

    private var viewDrivenAudio = false
    private var drawAudioEnabled = true

    private val drawer = SVGACanvasDrawer(videoItem, dynamicItem, audioPlayback)

    /** Rendering preference belongs to this drawable, rather than to a cached shared entity. */
    var antiAlias: Boolean
        get() = drawer.antiAlias
        set(value) {
            drawer.antiAlias = value
            invalidateSelf()
        }

    override fun draw(canvas: Canvas) {
        if (cleared) {
            return
        }
        drawer.drawFrame(canvas, currentFrame, scaleType, playAudio = !viewDrivenAudio && drawAudioEnabled, recordHitAreas = true)
    }

    /**
     * Draws a specific frame onto [canvas] with the specified [scaleType].
     * Useful for off-screen rendering, generating thumbnails, or static frame inspection.
     *
     * @param canvas Target canvas to draw onto.
     * @param frameIndex The index of the frame to render (0-based).
     * @param scaleType Scaling behavior, defaults to this drawable's [scaleType].
     * @param playAudio Whether to trigger audio playback for this frame, defaults to false for static frame drawing.
     */
    @JvmOverloads
    fun drawFrame(
        canvas: Canvas,
        frameIndex: Int,
        scaleType: ImageView.ScaleType = this.scaleType,
        playAudio: Boolean = false
    ) {
        drawer.drawFrame(canvas, frameIndex, scaleType, playAudio, recordHitAreas = false)
    }

    internal fun hitTest(x: Float, y: Float): String? = if (cleared) null else drawer.hitTest(x, y)

    /** A View drives audio from its animator, not from arbitrary redraws. */
    internal fun beginViewPlayback(startFrame: Int, reverse: Boolean) {
        viewDrivenAudio = true
        audioPlayback.begin(startFrame, reverse)
    }

    internal fun advanceViewPlayback(frame: Int) {
        audioPlayback.onFrame(frame)
    }

    override fun setAlpha(alpha: Int) {

    }

    override fun getOpacity(): Int {
        return PixelFormat.TRANSPARENT
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {

    }

    fun resume() {
        drawAudioEnabled = true
        audioPlayback.resume()
    }

    fun pause() {
        drawAudioEnabled = false
        audioPlayback.pause()
    }

    fun stop() {
        drawAudioEnabled = false
        audioPlayback.stop()
    }

    /** Clears this playback and transient draw caches. Its owner releases the entity after the final lease closes. */
    fun clear() {
        stop()
        drawer.clearTransientCaches()
        cleared = true
    }
}
