// SPDX-License-Identifier: Apache-2.0
package dev.svganext.runtime

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.util.Log
import android.view.View
import dev.svganext.core.GenerationGate
import dev.svganext.core.ResourceLease
import dev.svganext.player.SVGADynamicEntity
import dev.svganext.player.R
import dev.svganext.player.SVGAImageView
import dev.svganext.player.SVGAVideoEntity

/**
 * Displays a leased animation only while attached and visible.
 *
 * A binding is remembered across detach/reattach. Call [clearRequest] when the
 * binding itself should end, for example when recycling a list item. The caller
 * owns the loader and may share it across views. Use [bind], rather than the
 * inherited XML `source` attribute, for managed loading. This view deliberately
 * ignores that attribute so every decoded entity has lease ownership.
 */
class ManagedSvgaImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : SVGAImageView(context, attrs, defStyleAttr) {
    var autoPlay: Boolean = true

    /**
     * Optional host-supplied viewport eligibility (e.g. a clipped, still-attached
     * list item). Default true preserves ordinary View visibility behavior.
     * False cancels pending loads and releases playback after the same one-turn
     * grace period as detach; returning true reuses the cache when available.
     * This is not timeline-preserving pause and does not do per-frame polling.
     */
    var viewportVisible: Boolean = true
        set(value) {
            checkMainThread()
            if (field == value) return
            field = value
            updateVisibility()
        }
    var onLoaded: ((SvgaRequest) -> Unit)? = null
    var onLoadError: ((Throwable) -> Unit)? = null
    /** Optional request-to-first eligible onDraw CPU completion, not GPU presentation.
     * Install before bind. Called once per newly displayed entity, including a static frame. */
    var onFirstFrameDrawn: ((SvgaRequest, Double) -> Unit)? = null
    private class FirstDraw(val request: SvgaRequest, val startedNanos: Long, val drawable: Drawable)
    private var firstDraw: FirstDraw? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val deferredRelease = Runnable { if (!isEligible()) releaseDisplay() }

    private fun scheduleRelease() {
        mainHandler.removeCallbacks(deferredRelease)
        if (displayed == null) releaseDisplay()
        else if (!mainHandler.post(deferredRelease)) releaseDisplay()
    }

    private val generations = GenerationGate()
    private var binding: Binding? = null
    private var pending: CancelHandle? = null
    private var displayed: ResourceLease<SVGAVideoEntity>? = null
    private var temporarilyDetached = false
    private var changingManagedDrawable = false

    init {
        clearsAfterStop = false
        clearsAfterDetached = false
        attrs?.let {
            val styled = context.theme.obtainStyledAttributes(it, R.styleable.SVGAImageView, 0, 0)
            try {
                autoPlay = styled.getBoolean(R.styleable.SVGAImageView_autoPlay, true)
            } finally {
                styled.recycle()
            }
        }
    }

    override fun shouldLoadSourceFromAttributes(): Boolean = false

    override fun hasPendingManagedImageBinding(): Boolean = binding != null

    fun bind(loader: SvgaLoader, request: SvgaRequest, dynamic: SVGADynamicEntity = SVGADynamicEntity()) {
        checkMainThread()
        releaseDisplay()
        binding = Binding(loader, request, dynamic)
        updateVisibility()
    }

    fun clearRequest() {
        checkMainThread()
        binding = null
        releaseDisplay()
    }

    /** Inherited clear() must relinquish the binding, not only the Drawable. */
    override fun clear() = clearRequest()

    /** A host that replaces the image directly must not leave a hidden lease/request. */
    override fun setImageDrawable(drawable: Drawable?) {
        if (!changingManagedDrawable && binding != null && (drawable == null || this.drawable !== drawable)) {
            clearRequest()
        }
        super.setImageDrawable(drawable)
    }

    private fun updateVisibility() {
        if (binding == null) return
        if (!isEligible()) {
            scheduleRelease()
            return
        }
        mainHandler.removeCallbacks(deferredRelease)
        if (pending != null || displayed != null) return
        val selected = binding ?: return
        val generation = generations.begin()
        val startedNanos = if (onFirstFrameDrawn != null) SystemClock.elapsedRealtimeNanos() else null
        pending = selected.loader.load(selected.request) { result ->
            if (!generations.isCurrent(generation) || binding !== selected) {
                result.getOrNull()?.close()
                return@load
            }
            pending = null
            if (!isEligible()) {
                result.getOrNull()?.close()
                return@load
            }
            result.fold(
                onSuccess = { lease ->
                    displayed = lease
                    try {
                        changingManagedDrawable = true
                        try { setVideoItem(lease.value, selected.dynamic) }
                        finally { changingManagedDrawable = false }
                        if (startedNanos != null) drawable?.let { firstDraw = FirstDraw(selected.request, startedNanos, it) }
                        if (autoPlay) startAnimation() else showFrameWithoutAnimation(0)
                        if (generations.isCurrent(generation) && binding === selected) {
                            onLoaded?.invoke(selected.request)
                        }
                    } catch (error: Exception) {
                        // A host callback can replace this binding before throwing.
                        // Never tear down the new binding for an obsolete callback.
                        if (generations.isCurrent(generation) && binding === selected) {
                            releaseDisplay()
                            reportError(error)
                        } else {
                            Log.w("ManagedSvgaImageView", "Obsolete SVGA callback failed", error)
                        }
                    }
                },
                onFailure = ::reportError,
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        val candidate = firstDraw
        super.onDraw(canvas)
        // A custom draw callback can rebind. Only report this exact eligible drawable once.
        if (candidate != null && firstDraw === candidate && drawable === candidate.drawable &&
            width > 0 && height > 0 && isEligible()) {
            firstDraw = null
            val elapsedMs = (SystemClock.elapsedRealtimeNanos() - candidate.startedNanos).coerceAtLeast(0L) / 1_000_000.0
            try { onFirstFrameDrawn?.invoke(candidate.request, elapsedMs) }
            catch (error: Exception) { Log.w("ManagedSvgaImageView", "First-frame observer failed", error) }
        }
    }

    private fun isEligible(): Boolean = viewportVisible && !temporarilyDetached && isAttachedToWindow &&
        isShown && windowVisibility == View.VISIBLE

    private fun releaseDisplay() {
        mainHandler.removeCallbacks(deferredRelease)
        generations.invalidate()
        firstDraw = null
        pending?.cancel()
        pending = null
        val closing = displayed
        displayed = null
        changingManagedDrawable = true
        try {
            super.clear()
        } finally {
            changingManagedDrawable = false
            closing?.close()
        }
    }

    private fun reportError(error: Throwable) {
        val listener = onLoadError
        if (listener != null) listener(error)
        else Log.w("ManagedSvgaImageView", "SVGA loading failed (${error.javaClass.simpleName})")
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateVisibility()
    }

    override fun handlesDetachPlayback(): Boolean = true

    override fun onDetachedFromWindow() {
        scheduleRelease()
        clearsAfterDetached = false
        super.onDetachedFromWindow()
    }

    override fun onStartTemporaryDetach() {
        temporarilyDetached = true
        scheduleRelease()
        super.onStartTemporaryDetach()
    }

    override fun onFinishTemporaryDetach() {
        super.onFinishTemporaryDetach()
        temporarilyDetached = false
        updateVisibility()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateVisibility()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateVisibility()
    }

    private fun checkMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) { "View binding must occur on the main thread" }
    }

    private class Binding(val loader: SvgaLoader, val request: SvgaRequest, val dynamic: SVGADynamicEntity)
}
