package dev.svganext.player.drawer

import android.graphics.*
import android.os.Build
import android.text.StaticLayout
import android.text.TextUtils
import android.widget.ImageView
import dev.svganext.player.SVGADynamicEntity
import dev.svganext.player.SVGAAudioPlayback
import dev.svganext.player.SVGAVideoEntity

/**
 * Created by cuiminghui on 2017/3/29.
 */

internal class SVGACanvasDrawer(
    videoItem: SVGAVideoEntity,
    val dynamicItem: SVGADynamicEntity,
    private val audioPlayback: SVGAAudioPlayback
) : SGVADrawer(videoItem) {

    var antiAlias: Boolean = videoItem.antiAlias

    private val sharedValues = ShareValues()
    private val drawTextCache: HashMap<String, Bitmap> = hashMapOf()
    private val textShaderCache: HashMap<String, Pair<Bitmap, BitmapShader>> = hashMapOf()
    private var lastTextVersion: Long = -1L
    private val dashEffects = DashEffectCache()
    // Scratch storage belongs to one drawable. Reentrant draws on a custom
    // callback must not overwrite an outer traversal or its matrices/caches.
    private var drawing = false
    private var clearRequested = false

    private class HitArea {
        var key: String = ""
        val inverse = Matrix()
        var width = 0f
        var height = 0f
    }
    private val hitAreas = ArrayList<HitArea>()
    private var hitAreaCount = 0
    private var hitVersion = -1L
    private val clickRect = RectF()
    private val clickPoint = FloatArray(2)
    private val clickKeysThisFrame = ArrayList<String>()
    private fun finishClickBounds() {
        // Keep arrays for keys that remain visible; retire absent keys so old
        // hit regions cannot survive empty frames. This avoids allocating
        // one new IntArray for every registered layer on every animation frame.
        dynamicItem.mClickMap.keys.retainAll(clickKeysThisFrame)
    }

    /** Exact transformed image rectangle hit, in this drawable's canvas coordinates.
     * Does not promise pixel-accurate matte/clip-path/transparent-image hit testing. */
    internal fun hitTest(x: Float, y: Float): String? {
        if (drawing || hitVersion != dynamicItem.clickVersion || !x.isFinite() || !y.isFinite()) return null
        for (index in hitAreaCount - 1 downTo 0) {
            val area = hitAreas[index]
            if (dynamicItem.dynamicHidden[area.key] == true ||
                !dynamicItem.dynamicIClickArea.containsKey(area.key)) continue
            clickPoint[0] = x
            clickPoint[1] = y
            area.inverse.mapPoints(clickPoint)
            if (clickPoint[0] >= 0f && clickPoint[0] <= area.width &&
                clickPoint[1] >= 0f && clickPoint[1] <= area.height) return area.key
        }
        return null
    }

    override fun drawFrame(canvas: Canvas, frameIndex: Int, scaleType: ImageView.ScaleType) {
        drawFrame(canvas, frameIndex, scaleType, playAudio = true)
    }

    fun clearTransientCaches() {
        if (drawing) {
            clearRequested = true
            hitAreaCount = 0
            hitVersion = -1
            return
        }
        disposeTransientCaches()
    }

    private fun disposeTransientCaches() {
        drawTextCache.clear()
        textShaderCache.clear()
        lastTextVersion = -1L
        sharedValues.resetMatteBuffer()
        dashEffects.clear()
        clearSpritePlan()
        hitAreaCount = 0
        hitAreas.clear()
        hitVersion = -1
        dynamicItem.mClickMap.clear()
    }

    fun drawFrame(canvas: Canvas, frameIndex: Int, scaleType: ImageView.ScaleType, playAudio: Boolean,
                  recordHitAreas: Boolean = true) {
        // A callback may try to inspect this same Drawable recursively. Skip
        // nested draws rather than mutate the active frame's scratch storage.
        if (drawing) return
        drawing = true
        val entrySaveCount = canvas.saveCount
        var complete = false
        try {
            clickKeysThisFrame.clear()
            if (recordHitAreas) {
                hitAreaCount = 0
                hitVersion = dynamicItem.clickVersion
            }
            super.drawFrame(canvas, frameIndex, scaleType)
            if (playAudio) audioPlayback.onFrame(frameIndex)
            if (clearRequested || canvas.width <= 0 || canvas.height <= 0) return
            val sprites = requestFrameSprites(frameIndex)
            if (sprites.isEmpty()) {
                complete = true
                return
            }
            var saveID = -1
            val hasMatteLayer = sprites[0].isMatte && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP
            try {
                for (index in sprites.indices) {
                    if (clearRequested) break
                    val sprite = sprites[index]
                    if (!hasMatteLayer) {
                        drawSprite(sprite, canvas, frameIndex, recordHitAreas)
                        continue
                    }
                    if (sprite.isMatte) {
                        rememberMatte(sprite)
                        continue
                    }
                    val matteKey = sprite.matteKey
                    val previous = sprites.getOrNull(index - 1)
                    val next = sprites.getOrNull(index + 1)
                    if (!matteKey.isNullOrEmpty() && previous?.takeUnless { it.isMatte }?.matteKey != matteKey) {
                        saveID = canvas.saveLayer(0f, 0f, canvas.width.toFloat(), canvas.height.toFloat(), null)
                    }
                    drawSprite(sprite, canvas, frameIndex, recordHitAreas)
                    if (clearRequested) break
                    if (!matteKey.isNullOrEmpty() && next?.takeUnless { it.isMatte }?.matteKey != matteKey && saveID != -1) {
                        try {
                            findMatte(sprite)?.let { mask ->
                                drawSprite(mask, sharedValues.shareMatteCanvas(canvas.width, canvas.height), frameIndex,
                                    recordHitAreas = false)
                                if (!clearRequested) {
                                    canvas.drawBitmap(sharedValues.sharedMatteBitmap(), 0f, 0f, sharedValues.shareMattePaint())
                                }
                            }
                        } finally {
                            canvas.restoreToCount(saveID)
                            saveID = -1
                        }
                    }
                }
            } finally {
                if (saveID != -1) canvas.restoreToCount(saveID)
                releaseFrameSprites(sprites)
            }
            complete = !clearRequested
        } finally {
            // Restore every outstanding save, including one left by a throwing
            // custom drawer. Never publish hit geometry from an aborted frame.
            try {
                canvas.restoreToCount(entrySaveCount)
            } finally {
                try {
                    if (clearRequested) {
                        disposeTransientCaches()
                    } else if (complete) {
                        finishClickBounds()
                    } else {
                        if (recordHitAreas) {
                            hitAreaCount = 0
                            hitVersion = -1
                        }
                        dynamicItem.mClickMap.clear()
                    }
                } finally {
                    clearRequested = false
                    drawing = false
                }
            }
        }
    }

    private fun shareFrameMatrix(transform: Matrix): Matrix {
        val matrix = this.sharedValues.sharedMatrix()
        matrix.postScale(scaleInfo.scaleFx, scaleInfo.scaleFy)
        matrix.postTranslate(scaleInfo.tranFx, scaleInfo.tranFy)
        matrix.preConcat(transform)
        return matrix
    }

    private fun shareFrameMatrix(frameData: FloatArray): Matrix {
        val transform = this.sharedValues.populateFrameTransform(frameData)
        val matrix = this.sharedValues.sharedMatrix()
        matrix.postScale(scaleInfo.scaleFx, scaleInfo.scaleFy)
        matrix.postTranslate(scaleInfo.tranFx, scaleInfo.tranFy)
        matrix.preConcat(transform)
        return matrix
    }

    private fun drawSprite(sprite: SVGADrawerSprite, canvas: Canvas, frameIndex: Int, recordHitAreas: Boolean) {
        val imageKey = sprite.imageKey ?: return
        if (dynamicItem.dynamicHidden[imageKey] == true) return
        drawImage(sprite, canvas, recordHitAreas)
        if (clearRequested) return
        drawShape(sprite, canvas)
        if (clearRequested) return
        drawDynamic(sprite, canvas, frameIndex)
    }

    private fun drawImage(sprite: SVGADrawerSprite, canvas: Canvas, recordHitAreas: Boolean) {
        val imageKey = sprite.imageKey ?: return
        val isHidden = dynamicItem.dynamicHidden[imageKey] == true
        if (isHidden) {
            return
        }
        val bitmapKey = sprite.bitmapKey
        val drawingBitmap = (dynamicItem.dynamicImage[bitmapKey] ?: videoItem.imageMap[bitmapKey])
                ?: return
        if (drawingBitmap.isRecycled) return
        val frameMatrix = shareFrameMatrix(sprite.frameEntity.frameData)
        val paint = this.sharedValues.sharedPaint()
        paint.isAntiAlias = antiAlias
        paint.isFilterBitmap = antiAlias
        paint.alpha = (sprite.frameEntity.alpha * 255).toInt()
        val layoutW = sprite.frameEntity.layoutWidth
        val layoutH = sprite.frameEntity.layoutHeight
        if (sprite.frameEntity.maskPath != null) {
            val maskPath = sprite.frameEntity.maskPath ?: return
            canvas.save()
            val path = this.sharedValues.sharedPath()
            maskPath.buildPath(path)
            path.transform(frameMatrix)
            canvas.clipPath(path)
            frameMatrix.preScale(layoutW / drawingBitmap.width, layoutH / drawingBitmap.height)
            if (!drawingBitmap.isRecycled) {
                canvas.drawBitmap(drawingBitmap, frameMatrix, paint)
            }
            canvas.restore()
        } else {
            frameMatrix.preScale(layoutW / drawingBitmap.width, layoutH / drawingBitmap.height)
            if (!drawingBitmap.isRecycled) {
                canvas.drawBitmap(drawingBitmap, frameMatrix, paint)
            }
        }
        // Matrix.mapRect includes all four transformed corners (unlike
        // multiplying only diagonal values, which fails under rotation/mirror).
        // Inverse testing avoids treating the rectangle's bounding box as a hit.
        if (!sprite.isMatte && layoutW > 0 && layoutH > 0 &&
            layoutW.isFinite() && layoutH.isFinite()) {
            dynamicItem.dynamicIClickArea[imageKey]?.let { listener ->
                clickRect.set(0f, 0f, drawingBitmap.width.toFloat(), drawingBitmap.height.toFloat())
                frameMatrix.mapRect(clickRect)
                if (clickRect.left.isFinite() && clickRect.top.isFinite() &&
                    clickRect.right.isFinite() && clickRect.bottom.isFinite()) {
                    clickKeysThisFrame.add(imageKey)
                    listener.onResponseArea(imageKey,
                        kotlin.math.floor(clickRect.left).toInt(), kotlin.math.floor(clickRect.top).toInt(),
                        kotlin.math.ceil(clickRect.right).toInt(), kotlin.math.ceil(clickRect.bottom).toInt())
                    if (recordHitAreas) {
                        val area = hitAreas.getOrNull(hitAreaCount) ?: HitArea().also { hitAreas.add(it) }
                        if (frameMatrix.invert(area.inverse)) {
                            area.key = imageKey
                            area.width = drawingBitmap.width.toFloat()
                            area.height = drawingBitmap.height.toFloat()
                            hitAreaCount++
                        }
                    }
                }
            }
        }
        drawTextOnBitmap(canvas, drawingBitmap, sprite, frameMatrix)
    }

    private fun drawTextOnBitmap(canvas: Canvas, drawingBitmap: Bitmap, sprite: SVGADrawerSprite, frameMatrix: Matrix) {
        val currentTextVersion = dynamicItem.textVersion.get()
        if (lastTextVersion != currentTextVersion || dynamicItem.isTextDirty) {
            this.drawTextCache.clear()
            this.textShaderCache.clear()
            dynamicItem.isTextDirty = false
            lastTextVersion = currentTextVersion
        }
        if (drawingBitmap.width <= 0 || drawingBitmap.height <= 0) return
        val imageKey = sprite.imageKey ?: return
        val existingCached = drawTextCache[imageKey]?.takeIf {
            !it.isRecycled && it.width == drawingBitmap.width && it.height == drawingBitmap.height
        }
        var textBitmap: Bitmap? = null
        dynamicItem.dynamicText[imageKey]?.let { drawingText ->
            dynamicItem.dynamicTextPaint[imageKey]?.let { drawingTextPaint ->
                existingCached?.let {
                    textBitmap = it
                } ?: kotlin.run {
                    val createdBitmap = Bitmap.createBitmap(drawingBitmap.width, drawingBitmap.height, Bitmap.Config.ARGB_8888)
                    textBitmap = createdBitmap
                    val drawRect = Rect(0, 0, drawingBitmap.width, drawingBitmap.height)
                    val textCanvas = Canvas(createdBitmap)
                    drawingTextPaint.isAntiAlias = true
                    val fontMetrics = drawingTextPaint.getFontMetrics();
                    val top = fontMetrics.top
                    val bottom = fontMetrics.bottom
                    val baseLineY = drawRect.centerY() - top / 2 - bottom / 2
                    textCanvas.drawText(drawingText, drawRect.centerX().toFloat(), baseLineY, drawingTextPaint);
                    drawTextCache.put(imageKey, createdBitmap)
                }
            }
        }

        dynamicItem.dynamicBoringLayoutText[imageKey]?.let {
            (textBitmap ?: existingCached)?.let {
                textBitmap = it
            } ?: kotlin.run {
                it.paint.isAntiAlias = true

                val createdBitmap = Bitmap.createBitmap(drawingBitmap.width, drawingBitmap.height, Bitmap.Config.ARGB_8888)
                    textBitmap = createdBitmap
                val textCanvas = Canvas(createdBitmap)
                textCanvas.translate(0f, ((drawingBitmap.height - it.height) / 2).toFloat())
                it.draw(textCanvas)
                drawTextCache.put(imageKey, createdBitmap)
            }
        }

        dynamicItem.dynamicStaticLayoutText[imageKey]?.let {
            (textBitmap ?: existingCached)?.let {
                textBitmap = it
            } ?: kotlin.run {
                it.paint.isAntiAlias = true
                var layout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    var lineMax = try {
                        val field = StaticLayout::class.java.getDeclaredField("mMaximumVisibleLineCount")
                        field.isAccessible = true
                        field.getInt(it)
                    } catch (e: Exception) {
                        Int.MAX_VALUE
                    }
                    StaticLayout.Builder
                            .obtain(it.text, 0, it.text.length, it.paint, drawingBitmap.width)
                            .setAlignment(it.alignment)
                            .setMaxLines(lineMax)
                            .setEllipsize(TextUtils.TruncateAt.END)
                            .build()
                } else {
                    StaticLayout(it.text, 0, it.text.length, it.paint, drawingBitmap.width, it.alignment, it.spacingMultiplier, it.spacingAdd, false)
                }
                val createdBitmap = Bitmap.createBitmap(drawingBitmap.width, drawingBitmap.height, Bitmap.Config.ARGB_8888)
                    textBitmap = createdBitmap
                val textCanvas = Canvas(createdBitmap)
                textCanvas.translate(0f, ((drawingBitmap.height - layout.height) / 2).toFloat())
                layout.draw(textCanvas)
                drawTextCache.put(imageKey, createdBitmap)
            }
        }
        textBitmap?.let { textBitmap ->
            val paint = this.sharedValues.sharedPaint()
            paint.isAntiAlias = antiAlias
            paint.alpha = (sprite.frameEntity.alpha * 255).toInt()
            if (sprite.frameEntity.maskPath != null) {
                val maskPath = sprite.frameEntity.maskPath ?: return@let
                canvas.save()
                canvas.concat(frameMatrix)
                canvas.clipRect(0, 0, drawingBitmap.width, drawingBitmap.height)
                val cachedShader = textShaderCache[imageKey]
                val bitmapShader = if (cachedShader != null && cachedShader.first === textBitmap) {
                    cachedShader.second
                } else {
                    BitmapShader(textBitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).also {
                        textShaderCache[imageKey] = textBitmap to it
                    }
                }
                paint.shader = bitmapShader
                val path = this.sharedValues.sharedPath()
                maskPath.buildPath(path)
                canvas.drawPath(path, paint)
                canvas.restore()
            } else {
                paint.isFilterBitmap = antiAlias
                canvas.drawBitmap(textBitmap, frameMatrix, paint)
            }
        }
    }

    private fun drawShape(sprite: SVGADrawerSprite, canvas: Canvas) {
        if (sprite.frameEntity.shapes.isEmpty()) return
        val frameMatrix = shareFrameMatrix(sprite.frameEntity.frameData)
        var strokeScale = 0f
        var hasStrokeScale = false
        val clip = sprite.frameEntity.maskPath?.let { maskPath ->
            this.sharedValues.sharedPath2().also { path ->
                maskPath.buildPath(path)
                path.transform(frameMatrix)
            }
        }
        sprite.frameEntity.shapes.forEach { shape ->
            shape.buildPath()
            shape.shapePath?.let {
                val paint = this.sharedValues.sharedPaint()
                paint.reset()
                paint.isAntiAlias = antiAlias
                paint.alpha = (sprite.frameEntity.alpha * 255).toInt()
                val path = this.sharedValues.sharedPath()
                path.reset()
                path.addPath(it)
                val shapeMatrix = this.sharedValues.sharedMatrix2()
                shapeMatrix.reset()
                shape.transform?.let {
                    shapeMatrix.postConcat(it)
                }
                shapeMatrix.postConcat(frameMatrix)
                path.transform(shapeMatrix)
                shape.styles?.fill?.let {
                    if (it != 0x00000000) {
                        paint.style = Paint.Style.FILL
                        paint.color = it
                        val alpha = Math.min(255, Math.max(0, (sprite.frameEntity.alpha * 255).toInt()))
                        if (alpha != 255) {
                            paint.alpha = alpha
                        }
                        if (clip != null) {
                            canvas.save()
                            canvas.clipPath(clip)
                        }
                        canvas.drawPath(path, paint)
                        if (clip != null) canvas.restore()
                    }
                }
                shape.styles?.strokeWidth?.let {
                    if (it > 0) {
                        paint.alpha = (sprite.frameEntity.alpha * 255).toInt()
                        paint.style = Paint.Style.STROKE
                        shape.styles?.stroke?.let {
                            paint.color = it
                            val alpha = Math.min(255, Math.max(0, (sprite.frameEntity.alpha * 255).toInt()))
                            if (alpha != 255) {
                                paint.alpha = alpha
                            }
                        }
                        if (!hasStrokeScale) {
                            strokeScale = matrixScale(frameMatrix)
                            hasStrokeScale = true
                        }
                        val scale = strokeScale
                        shape.styles?.strokeWidth?.let {
                            paint.strokeWidth = it * scale
                        }
                        shape.styles?.lineCap?.let {
                            when {
                                it.equals("butt", true) -> paint.strokeCap = Paint.Cap.BUTT
                                it.equals("round", true) -> paint.strokeCap = Paint.Cap.ROUND
                                it.equals("square", true) -> paint.strokeCap = Paint.Cap.SQUARE
                            }
                        }
                        shape.styles?.lineJoin?.let {
                            when {
                                it.equals("miter", true) -> paint.strokeJoin = Paint.Join.MITER
                                it.equals("round", true) -> paint.strokeJoin = Paint.Join.ROUND
                                it.equals("bevel", true) -> paint.strokeJoin = Paint.Join.BEVEL
                            }
                        }
                        shape.styles?.miterLimit?.let {
                            paint.strokeMiter = it.toFloat() * scale
                        }
                        shape.styles?.lineDash?.let {
                            if (it.size == 3 && (it[0] > 0 || it[1] > 0)) {
                                paint.pathEffect = dashEffects.get(
                                    (if (it[0] < 1.0f) 1.0f else it[0]) * scale,
                                    (if (it[1] < 0.1f) 0.1f else it[1]) * scale,
                                    it[2] * scale)

                            }
                        }
                        if (clip != null) {
                            canvas.save()
                            canvas.clipPath(clip)
                        }
                        canvas.drawPath(path, paint)
                        if (clip != null) canvas.restore()
                    }
                }
            }

        }
    }

    private val matrixScaleTempValues = FloatArray(16)

    private fun matrixScale(matrix: Matrix): Float {
        matrix.getValues(matrixScaleTempValues)
        if (matrixScaleTempValues[0] == 0f) {
            return 0f
        }
        var A = matrixScaleTempValues[0].toDouble()
        var B = matrixScaleTempValues[3].toDouble()
        var C = matrixScaleTempValues[1].toDouble()
        var D = matrixScaleTempValues[4].toDouble()
        if (A * D == B * C) return 0f
        var scaleX = Math.sqrt(A * A + B * B)
        A /= scaleX
        B /= scaleX
        var skew = A * C + B * D
        C -= A * skew
        D -= B * skew
        var scaleY = Math.sqrt(C * C + D * D)
        C /= scaleY
        D /= scaleY
        skew /= scaleY
        if (A * D < B * C) {
            scaleX = -scaleX
        }
        return if (scaleInfo.ratioX) Math.abs(scaleX.toFloat()) else Math.abs(scaleY.toFloat())
    }

    private fun drawDynamic(sprite: SVGADrawerSprite, canvas: Canvas, frameIndex: Int) {
        val imageKey = sprite.imageKey
        dynamicItem.dynamicDrawer[imageKey]?.let {
            val frameMatrix = shareFrameMatrix(sprite.frameEntity.frameData)
            val saveCount = canvas.save()
            try {
                canvas.concat(frameMatrix)
                it.invoke(canvas, frameIndex)
            } finally {
                canvas.restoreToCount(saveCount)
            }
        }
        if (clearRequested) return
        dynamicItem.dynamicDrawerSized[imageKey]?.let {
            val frameMatrix = shareFrameMatrix(sprite.frameEntity.frameData)
            val saveCount = canvas.save()
            try {
                canvas.concat(frameMatrix)
                it.invoke(canvas, frameIndex, sprite.frameEntity.layoutWidth.toInt(), sprite.frameEntity.layoutHeight.toInt())
            } finally {
                canvas.restoreToCount(saveCount)
            }
        }
    }

    class ShareValues {

        private val sharedPaint = Paint()
        private val sharedPath = Path()
        private val sharedPath2 = Path()
        private val sharedMatrix = Matrix()
        private val sharedMatrix2 = Matrix()
        private val sharedFrameTransform = Matrix()
        private val sharedMatrixValues = FloatArray(9).apply {
            this[6] = 0f
            this[7] = 0f
            this[8] = 1f
        }

        private val shareMattePaint = Paint().apply {
            setXfermode(PorterDuffXfermode(PorterDuff.Mode.DST_IN))
        }
        private var shareMatteCanvas: Canvas? = null
        private var sharedMatteBitmap: Bitmap? = null

        fun sharedPaint(): Paint {
            sharedPaint.reset()
            return sharedPaint
        }

        fun sharedPath(): Path {
            sharedPath.reset()
            return sharedPath
        }

        fun sharedPath2(): Path {
            sharedPath2.reset()
            return sharedPath2
        }

        fun sharedMatrix(): Matrix {
            sharedMatrix.reset()
            return sharedMatrix
        }

        fun sharedMatrix2(): Matrix {
            sharedMatrix2.reset()
            return sharedMatrix2
        }

        fun populateFrameTransform(frameData: FloatArray): Matrix {
            sharedMatrixValues[0] = frameData[dev.svganext.player.entities.SVGAVideoSpriteFrameEntity.INDEX_A]
            sharedMatrixValues[1] = frameData[dev.svganext.player.entities.SVGAVideoSpriteFrameEntity.INDEX_C]
            sharedMatrixValues[2] = frameData[dev.svganext.player.entities.SVGAVideoSpriteFrameEntity.INDEX_TX]
            sharedMatrixValues[3] = frameData[dev.svganext.player.entities.SVGAVideoSpriteFrameEntity.INDEX_B]
            sharedMatrixValues[4] = frameData[dev.svganext.player.entities.SVGAVideoSpriteFrameEntity.INDEX_D]
            sharedMatrixValues[5] = frameData[dev.svganext.player.entities.SVGAVideoSpriteFrameEntity.INDEX_TY]
            sharedFrameTransform.setValues(sharedMatrixValues)
            return sharedFrameTransform
        }

        fun shareMattePaint(): Paint = shareMattePaint

        fun sharedMatteBitmap(): Bitmap {
            return sharedMatteBitmap as Bitmap
        }

        fun shareMatteCanvas(width: Int, height: Int): Canvas {
            val current = sharedMatteBitmap
            if (current == null || current.width != width || current.height != height) {
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                sharedMatteBitmap = bitmap
                shareMatteCanvas = Canvas(bitmap)
            }
            return requireNotNull(shareMatteCanvas).also {
                it.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            }
        }

        fun resetMatteBuffer() {
            shareMatteCanvas = null
            sharedMatteBitmap = null
        }
    }

    /** Fixed-size exact-value cache; no quantization of animated dash lengths. */
    internal class DashEffectCache {
        private class Entry(val on: Float, val off: Float, val phase: Float, val effect: DashPathEffect)
        private val entries = arrayOfNulls<Entry>(16)
        private var next = 0
        fun get(on: Float, off: Float, phase: Float): DashPathEffect {
            for (index in entries.indices) {
                val entry = entries[index] ?: continue
                if (entry.on == on && entry.off == off && entry.phase == phase) return entry.effect
            }
            val effect = DashPathEffect(floatArrayOf(on, off), phase)
            entries[next] = Entry(on, off, phase, effect)
            next = (next + 1) % entries.size
            return effect
        }
        fun clear() { entries.fill(null); next = 0 }
    }
}
