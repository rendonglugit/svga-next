package dev.svganext.player

import android.animation.Animator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Looper
import android.os.Build
import android.provider.Settings
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import dev.svganext.player.utils.SVGARange
import dev.svganext.player.utils.log.LogUtils
import java.lang.ref.WeakReference
import java.net.URL

/**
 * Created by PonyCui on 2017/3/29.
 */
open class SVGAImageView @JvmOverloads constructor(
        context: Context,
        attrs: AttributeSet? = null,
        defStyleAttr: Int = 0
) : ImageView(context, attrs, defStyleAttr) {

    private val TAG = "SVGAImageView"

    enum class FillMode {
        Backward,
        Forward,
        Clear,
    }

    var isAnimating = false
        private set

    var loops = 0

    @Deprecated(
            "It is recommended to use clearAfterDetached, or manually call to SVGAVideoEntity#clear." +
                    "If you just consider cleaning up the canvas after playing, you can use FillMode#Clear.",
            level = DeprecationLevel.WARNING
    )
    var clearsAfterStop = false
    var clearsAfterDetached = false
    var fillMode: FillMode = FillMode.Forward
    var callback: SVGACallback? = null

    private var mAnimator: ValueAnimator? = null
    private var mItemClickAreaListener: SVGAClickAreaListener? = null
    private var mAntiAlias = true
    private var mAutoPlay = true
    private val mAnimatorListener = AnimatorListener(this)
    private val mAnimatorUpdateListener = AnimatorUpdateListener(this)
    private var mStartFrame = 0
    private var mEndFrame = 0
    private var mReverse = false
    private var playbackGeneration = 0L
    private var audioVisible = false
    private var audioTemporarilyDetached = false
    // Attribute decoding owns its result until installed, then the View retains
    // ownership until that exact item is removed. Manually supplied entities
    // remain the caller's responsibility.
    // Explicit replacement/clear must invalidate pending asynchronous decode.
    private var xmlSourceGeneration = 0L
    private var xmlSourceCancel: (() -> Unit)? = null
    private var pendingXmlVideo: SVGAVideoEntity? = null
    private var installedXmlVideo: SVGAVideoEntity? = null
    // ImageView can call virtual setters from its constructor before our state
    // (or any runtime/compat subclass binding) is initialized.
    private var replacementHooksReady = false

    init {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.JELLY_BEAN_MR2) {
            this.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        }
        replacementHooksReady = true
        attrs?.let { loadAttrs(it) }
    }

    private fun loadAttrs(attrs: AttributeSet) {
        val typedArray = context.theme.obtainStyledAttributes(attrs, R.styleable.SVGAImageView, 0, 0)
        loops = typedArray.getInt(R.styleable.SVGAImageView_loopCount, 0)
        clearsAfterStop = typedArray.getBoolean(R.styleable.SVGAImageView_clearsAfterStop, false)
        clearsAfterDetached = typedArray.getBoolean(R.styleable.SVGAImageView_clearsAfterDetached, false)
        mAntiAlias = typedArray.getBoolean(R.styleable.SVGAImageView_antiAlias, true)
        mAutoPlay = typedArray.getBoolean(R.styleable.SVGAImageView_autoPlay, true)
        typedArray.getString(R.styleable.SVGAImageView_fillMode)?.let {
            when (it) {
                "0" -> {
                    fillMode = FillMode.Backward
                }
                "1" -> {
                    fillMode = FillMode.Forward
                }
                "2" -> {
                    fillMode = FillMode.Clear
                }
            }
        }
        if (shouldLoadSourceFromAttributes()) {
            typedArray.getString(R.styleable.SVGAImageView_source)?.let {
                parserSource(it)
            }
        }
        typedArray.recycle()
    }

    /** Managed views can route all source loading through their resource owner. */
    protected open fun shouldLoadSourceFromAttributes(): Boolean = true

    private fun parserSource(source: String) {
        cancelXmlSource()
        val generation = xmlSourceGeneration
        val ref = WeakReference(this)
        val parser = SVGAParser(context)
        val completion = object : SVGAParser.ParseCompletion {
            override fun onComplete(videoItem: SVGAVideoEntity) {
                // Parser callbacks arrive on the main looper, including cache hits.
                val view = ref.get()
                if (view == null || view.xmlSourceGeneration != generation) {
                    videoItem.clear()
                    return
                }
                view.xmlSourceCancel = null
                view.pendingXmlVideo = videoItem
                view.installXmlVideoIfAttached()
            }

            override fun onError() {
                val view = ref.get() ?: return
                if (view.xmlSourceGeneration == generation) view.xmlSourceCancel = null
            }
        }
        xmlSourceCancel = if (source.startsWith("http://") || source.startsWith("https://")) {
            try { parser.decodeFromURL(URL(source), completion) }
            catch (error: Exception) {
                LogUtils.error(TAG, error)
                null
            }
        } else {
            parser.decodeFromAssetsCancellable(source, completion)
        }
    }

    private fun cancelXmlSource() {
        xmlSourceGeneration++
        val cancel = xmlSourceCancel
        xmlSourceCancel = null
        val pending = pendingXmlVideo
        pendingXmlVideo = null
        try {
            cancel?.invoke()
        } finally {
            // A decoded but never installed item has no external owner.
            pending?.clear()
        }
    }

    /**
     * A specialized View may transfer ownership of its privately decoded XML
     * entity to an adapter/wrapper. The returned object now owns the playback
     * resources; never independently clear the original after a shallow transfer.
     */
    protected open fun adoptXmlVideoItem(videoItem: SVGAVideoEntity): SVGAVideoEntity = videoItem

    private fun installXmlVideoIfAttached() {
        if (!isAttachedToWindow) return
        val pending = pendingXmlVideo ?: return
        pendingXmlVideo = null
        var adopted = pending
        try {
            adopted = adoptXmlVideoItem(pending)
            setVideoItem(adopted)
            val installed = getSVGADrawable()
            if (installed == null || installed.videoItem !== adopted) {
                // A subclass may decline installation or replace the item.
                adopted.clear()
                return
            }
            installedXmlVideo = adopted
            installed.scaleType = scaleType
            if (mAutoPlay) startAnimation() else showFrameWithoutAnimation(0)
        } catch (error: Throwable) {
            // If installation failed before publication, release the private
            // decoded item. If it was published, detach it before releasing.
            // Never touch a replacement installed reentrantly by the host.
            try {
                if (getSVGADrawable()?.videoItem === adopted) {
                    installedXmlVideo = adopted
                    setImageDrawable(null)
                } else if (!adopted.isReleased) adopted.clear()
            } catch (cleanup: Throwable) {
                if (cleanup !== error) error.addSuppressed(cleanup)
            }
            if (error !is Exception) throw error
            LogUtils.error(TAG, error)
        }
    }

    /** Runtime subclasses may have in-flight bindings without a Drawable yet. */
    protected open fun hasPendingManagedImageBinding(): Boolean = false

    private fun beforeOrdinaryImageReplacement() {
        if (!replacementHooksReady) return
        if (xmlSourceCancel != null || pendingXmlVideo != null || installedXmlVideo != null ||
            drawable is SVGADrawable || mAnimator != null || hasPendingManagedImageBinding()) {
            // Use virtual dispatch while the old Drawable is still discoverable,
            // so managed/compat ownership transitions also run.
            setImageDrawable(null)
        }
    }

    // Android's resource/URI setters bypass setImageDrawable; setImageBitmap
    // drops its previous mDrawable before calling the virtual setter.
    override fun setImageResource(resId: Int) {
        beforeOrdinaryImageReplacement()
        super.setImageResource(resId)
    }

    override fun setImageURI(uri: Uri?) {
        beforeOrdinaryImageReplacement()
        super.setImageURI(uri)
    }

    override fun setImageBitmap(bitmap: Bitmap?) {
        beforeOrdinaryImageReplacement()
        super.setImageBitmap(bitmap)
    }

    fun startAnimation() {
        startAnimation(null, false)
    }

    fun startAnimation(range: SVGARange?, reverse: Boolean = false) {
        stopAnimation(false)
        play(range, reverse)
    }

    @JvmOverloads
    fun startAnimation(startFrame: Int, endFrame: Int, reverse: Boolean = false) {
        val range = SVGARange(startFrame, (endFrame - startFrame + 1).coerceAtLeast(0))
        startAnimation(range, reverse)
    }

    private fun play(range: SVGARange?, reverse: Boolean, initialFrame: Int? = null) {
        val drawable = getSVGADrawable() ?: return
        val videoItem = drawable.videoItem
        if (videoItem.FPS <= 0 || videoItem.frames <= 0 || (range != null && range.length <= 0)) {
            LogUtils.error(TAG, "Cannot animate an empty frame range or invalid fps")
            return
        }
        mStartFrame = (range?.location ?: 0).coerceIn(0, videoItem.frames - 1)
        val requestedLength = range?.length?.toLong() ?: videoItem.frames.toLong()
        mEndFrame = minOf(videoItem.frames - 1L, mStartFrame.toLong() + requestedLength - 1).toInt()
        mReverse = reverse
        val generation = playbackGeneration
        val start = initialFrame?.coerceIn(mStartFrame, mEndFrame)
            ?: if (reverse) mEndFrame else mStartFrame
        setupDrawable()
        drawable.currentFrame = start
        val scale = generateScale()
        if (scale == 0.0) {
            // Honor disabled system animations without changing the host's global setting.
            // Show the terminal frame and deliver completion once; no animator or audio loop runs.
            drawable.currentFrame = if (reverse) mStartFrame else mEndFrame
            val callback = callback
            callback?.onStep(drawable.currentFrame, (drawable.currentFrame + 1.0) / videoItem.frames)
            if (playbackGeneration == generation && getSVGADrawable() === drawable) callback?.onFinished()
            return
        }
        val frameCount = (mEndFrame.toLong() - mStartFrame + 1L).coerceAtLeast(1L)
        // Drive normalized progress [0, 1] across all frameCount slots so every frame gets an
        // equal 1/FPS slice without compressing N frames into N-1 intervals or skipping the end frame.
        val animator = ValueAnimator.ofFloat(0f, 1f)
        animator.interpolator = LinearInterpolator()
        animator.duration = (1000.0 * frameCount / videoItem.FPS / scale).toLong().coerceAtLeast(1)
        animator.repeatCount = if (loops <= 0) 99999 else loops - 1
        animator.addUpdateListener(mAnimatorUpdateListener)
        animator.addListener(mAnimatorListener)
        mAnimator = animator
        audioVisible = canPlayViewAudio()
        drawable.beginViewPlayback(start, reverse)
        if (initialFrame != null) {
            val offset = (start.toLong() - mStartFrame).coerceIn(0L, frameCount - 1L)
            val fraction = offset.toDouble() / frameCount.toDouble()
            // Set the initial playhead BEFORE start: no frame-zero audio on seeks.
            animator.currentPlayTime = kotlin.math.ceil(fraction * animator.duration).toLong().coerceIn(0L, animator.duration)
            if (mAnimator !== animator) return // onStep may synchronously replace this playback.
        }
        if (reverse) animator.reverse() else animator.start()
    }

    private fun setupDrawable() {
        val drawable = getSVGADrawable() ?: return
        drawable.cleared = false
        drawable.scaleType = scaleType
    }

    /** Displays a static frame without ticking the animator or starting audio. */
    protected fun showFrameWithoutAnimation(frame: Int) {
        checkPlaybackThread()
        val drawable = getSVGADrawable() ?: return
        if (drawable.videoItem.frames <= 0) return
        drawable.stop()
        setupDrawable()
        drawable.currentFrame = frame.coerceIn(0, drawable.videoItem.frames - 1)
    }

    private fun getSVGADrawable(): SVGADrawable? {
        return drawable as? SVGADrawable
    }

    private fun generateScale(): Double {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ValueAnimator.getDurationScale().toDouble()
        } else {
            try {
                (ValueAnimator::class.java.getDeclaredMethod("getDurationScale").invoke(null) as Float).toDouble()
            } catch (e: ReflectiveOperationException) {
                // The getter became public in API 33. Older devices may block reflection.
                Settings.Global.getFloat(context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE, 1f).toDouble()
            }
        }
    }

    private fun onAnimatorUpdate(animator: ValueAnimator?) {
        if (animator == null || mAnimator !== animator) return
        val drawable = getSVGADrawable() ?: return
        val progress = (animator.animatedValue as? Float)?.toDouble()?.coerceIn(0.0, 1.0) ?: return
        val frameCount = (mEndFrame.toLong() - mStartFrame + 1L).coerceAtLeast(1L)
        val frame = minOf(mEndFrame.toLong(), mStartFrame.toLong() + (progress * frameCount).toLong()).toInt()
        drawable.currentFrame = frame
        if (canPlayViewAudio()) {
            if (!audioVisible) {
                // Visibility resumed mid-traversal: do not play cues from the
                // interval where this View could not be seen.
                drawable.beginViewPlayback(frame, mReverse)
                audioVisible = true
            }
            drawable.advanceViewPlayback(frame)
        } else {
            suspendViewAudio()
        }
        val percentage = (drawable.currentFrame + 1).toDouble() / drawable.videoItem.frames.toDouble()
        callback?.onStep(drawable.currentFrame, percentage)
    }

    private fun onAnimationRepeat(animation: Animator) {
        if (mAnimator !== animation) return
        getSVGADrawable()?.beginViewPlayback(if (mReverse) mEndFrame else mStartFrame, mReverse)
        audioVisible = canPlayViewAudio()
        callback?.onRepeat()
    }

    private fun onAnimationEnd(animation: Animator?) {
        if (mAnimator !== animation) return
        isAnimating = false
        stopAnimation()
        val drawable = getSVGADrawable()
        if (drawable != null) {
            when (fillMode) {
                FillMode.Backward -> {
                    drawable.currentFrame = mStartFrame
                }
                FillMode.Forward -> {
                    drawable.currentFrame = mEndFrame
                }
                FillMode.Clear -> {
                    drawable.cleared = true
                }
            }
        }
        callback?.onFinished()
    }

    open fun clear() {
        cancelXmlSource()
        stopAnimation(true)
        getSVGADrawable()?.cleared = true
        getSVGADrawable()?.clear()
        // 清除对 drawable 的引用
        setImageDrawable(null)
    }

    fun pauseAnimation() {
        stopAnimation(false)
        callback?.onPause()
    }

    fun stopAnimation() {
        stopAnimation(clear = clearsAfterStop)
    }

    fun stopAnimation(clear: Boolean) {
        checkPlaybackThread()
        playbackGeneration++
        audioVisible = false
        val animator = mAnimator
        mAnimator = null
        animator?.removeAllListeners()
        animator?.removeAllUpdateListeners()
        animator?.cancel()
        isAnimating = false
        getSVGADrawable()?.stop()
        getSVGADrawable()?.cleared = clear
    }

    override fun setImageDrawable(drawable: Drawable?) {
        // ImageView callers can replace an active Drawable directly. End the old
        // traversal before dropping it; its streams must never follow the new image.
        val previous = this.drawable
        if (drawable == null || previous !== drawable) cancelXmlSource()
        if (previous !== drawable && (previous is SVGADrawable || mAnimator != null)) {
            stopAnimation(false)
            (previous as? SVGADrawable)?.clear()
        }
        try {
            super.setImageDrawable(drawable)
        } finally {
            // Only the privately decoded XML item is ours to release. A host
            // may also replace the Drawable with another wrapping that same
            // item; keep ownership while it is still installed.
            val owned = installedXmlVideo
            if (owned != null && getSVGADrawable()?.videoItem !== owned) {
                installedXmlVideo = null
                owned.clear()
            }
        }
    }

    open fun setVideoItem(videoItem: SVGAVideoEntity?) {
        setVideoItem(videoItem, SVGADynamicEntity())
    }

    open fun setVideoItem(videoItem: SVGAVideoEntity?, dynamicItem: SVGADynamicEntity?) {
        stopAnimation(false)
        if (videoItem == null) {
            setImageDrawable(null)
        } else {
            val drawable = SVGADrawable(videoItem, dynamicItem ?: SVGADynamicEntity())
            drawable.antiAlias = mAntiAlias
            drawable.cleared = true
            drawable.stop() // A newly installed item is not yet playing.
            setImageDrawable(drawable)
        }
    }

    fun stepToFrame(frame: Int, andPlay: Boolean) {
        checkPlaybackThread()
        val original = getSVGADrawable()
        stopAnimation(false)
        val generation = playbackGeneration
        callback?.onPause()
        // A host callback can replace or clear the View synchronously.
        if (original == null || getSVGADrawable() !== original || playbackGeneration != generation) return
        if (original.videoItem.frames <= 0) return
        val target = frame.coerceIn(0, original.videoItem.frames - 1)
        if (andPlay) play(null, false, target) else showFrameWithoutAnimation(target)
    }

    fun stepToPercentage(percentage: Double, andPlay: Boolean) {
        val drawable = drawable as? SVGADrawable ?: return
        var frame = (drawable.videoItem.frames * percentage).toInt()
        if (frame >= drawable.videoItem.frames && frame > 0) {
            frame = drawable.videoItem.frames - 1
        }
        stepToFrame(frame, andPlay)
    }

    fun setOnAnimKeyClickListener(clickListener : SVGAClickAreaListener){
        mItemClickAreaListener = clickListener
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent?): Boolean {
        if (event?.action != MotionEvent.ACTION_DOWN) {
            return super.onTouchEvent(event)
        }
        val drawable = getSVGADrawable() ?: return super.onTouchEvent(event)
        val inverse = Matrix()
        if (imageMatrix.invert(inverse)) {
            val point = floatArrayOf(event.x - paddingLeft, event.y - paddingTop)
            inverse.mapPoints(point)
            drawable.hitTest(point[0], point[1])?.let { key ->
                mItemClickAreaListener?.let {
                    it.onClick(key)
                    return true
                }
            }
        }

        return super.onTouchEvent(event)
    }

    private fun checkPlaybackThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) { "View playback must occur on the main thread" }
    }

    private fun canPlayViewAudio() = !audioTemporarilyDetached && isAttachedToWindow &&
        isShown && windowVisibility == View.VISIBLE

    private fun suspendViewAudio() {
        if (!audioVisible) return
        audioVisible = false
        getSVGADrawable()?.stop()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!canPlayViewAudio()) suspendViewAudio()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (!canPlayViewAudio()) suspendViewAudio()
    }

    override fun onStartTemporaryDetach() {
        audioTemporarilyDetached = true
        suspendViewAudio()
        super.onStartTemporaryDetach()
    }

    override fun onFinishTemporaryDetach() {
        super.onFinishTemporaryDetach()
        audioTemporarilyDetached = false
    }

    protected open fun handlesDetachPlayback(): Boolean = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        installXmlVideoIfAttached()
    }

    override fun onDetachedFromWindow() {
        suspendViewAudio()
        super.onDetachedFromWindow()
        if (handlesDetachPlayback()) return
        stopAnimation(clearsAfterDetached)
        if (clearsAfterDetached) {
            clear()
        }
    }

    private class AnimatorListener(view: SVGAImageView) : Animator.AnimatorListener {
        private val weakReference = WeakReference<SVGAImageView>(view)

        override fun onAnimationRepeat(animation: Animator) {
            weakReference.get()?.onAnimationRepeat(animation)
        }

        override fun onAnimationEnd(animation: Animator) {
            weakReference.get()?.onAnimationEnd(animation)
        }

        override fun onAnimationCancel(animation: Animator) {
            weakReference.get()?.let { if (it.mAnimator === animation) it.isAnimating = false }
        }

        override fun onAnimationStart(animation: Animator) {
            weakReference.get()?.let { if (it.mAnimator === animation) it.isAnimating = true }
        }
    } // end of AnimatorListener


    private class AnimatorUpdateListener(view: SVGAImageView) : ValueAnimator.AnimatorUpdateListener {
        private val weakReference = WeakReference<SVGAImageView>(view)

        override fun onAnimationUpdate(animation: ValueAnimator) {
            weakReference.get()?.onAnimatorUpdate(animation)
        }
    } // end of AnimatorUpdateListener
}
