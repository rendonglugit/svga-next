// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.opensource.svgaplayer.SVGAImageView
import com.opensource.svgaplayer.SVGAParser
import com.opensource.svgaplayer.SVGAVideoEntity
import com.opensource.svgaplayer.SVGADynamicEntity
import com.opensource.svgaplayer.SVGAActivitiesCache
import com.opensource.svgaplayer.SVGACache

/**
 * Demonstrates 100% zero-code-change compatibility with com.opensource.svgaplayer.
 *
 * Uses the exact legacy imports and APIs:
 * - com.opensource.svgaplayer.SVGAImageView
 * - com.opensource.svgaplayer.SVGAParser.shareParser()
 * - com.opensource.svgaplayer.SVGAVideoEntity
 * - SafeClear protection when calling entity.clear() while active views are playing
 */
class CompatDemoActivity : Activity() {
    private lateinit var firstView: SVGAImageView
    private lateinit var secondView: SVGAImageView
    private lateinit var statusText: TextView
    private var currentEntity: SVGAVideoEntity? = null
    private var currentAsset: String? = null
    private var loadGeneration = 0L
    private val entityActions = mutableListOf<Button>()

    private var wasChinese = false

    override fun onResume() {
        super.onResume()
        SampleI18n.init(this)
        if (wasChinese != SampleI18n.isZh) recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SampleI18n.init(this)
        wasChinese = SampleI18n.isZh

        val scroll = ScrollView(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(DemoUi.surface)
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        scroll.addView(column)

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        headerRow.addView(TextView(this).apply {
            text = SampleI18n.t("svga-compat 兼容模式演示", "svga-compat Legacy Demo")
            textSize = 22f
            setTextColor(Color.DKGRAY)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        headerRow.addView(Button(this).apply {
            text = SampleI18n.t("🌐 EN", "🌐 中文")
            textSize = 11f
            setOnClickListener {
                SampleI18n.toggle(this@CompatDemoActivity)
                recreate()
            }
        })
        column.addView(DemoUi.back(this), LinearLayout.LayoutParams(-2, -2))
        column.addView(headerRow)
        column.addView(TextView(this).apply {
            text = SampleI18n.t(
                "使用原始 com.opensource.svgaplayer 包名、旧版 SVGAParser 与 SVGAImageView。展示 Safe-Clear 在手动调用 clear() 时的防崩溃保护。",
                "Uses legacy com.opensource.svgaplayer imports, SVGAParser & SVGAImageView. Demonstrates Safe-Clear protection when calling clear()."
            )
            textSize = 13f
            setPadding(0, dp(6), 0, dp(14))
        })

        firstView = SVGAImageView(this).apply {
            loops = 0
            clearsAfterStop = false
        }
        secondView = SVGAImageView(this).apply {
            loops = 0
            clearsAfterStop = false
        }

        val viewsLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            fun pane(label: String, preview: SVGAImageView) = LinearLayout(this@CompatDemoActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = DemoUi.card(this@CompatDemoActivity)
                addView(TextView(this@CompatDemoActivity).apply {
                    text = label; gravity = android.view.Gravity.CENTER; textSize = 13f
                    setPadding(0, dp(8), 0, 0)
                })
                addView(preview, LinearLayout.LayoutParams(-1, dp(180)))
            }
            addView(pane("View 1", firstView), LinearLayout.LayoutParams(0, -2, 1f))
            addView(pane("View 2", secondView), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        }
        column.addView(viewsLayout)

        val previewImageView = android.widget.ImageView(this).apply {
            visibility = android.view.View.GONE
            setPadding(0, dp(10), 0, dp(10))
        }
        column.addView(previewImageView, LinearLayout.LayoutParams(dp(120), dp(120)).apply {
            gravity = android.view.Gravity.CENTER_HORIZONTAL
        })

        statusText = TextView(this).apply {
            text = SampleI18n.t("状态：就绪", "Status: Ready")
            textSize = 13f
            setPadding(0, dp(10), 0, dp(10))
        }
        DemoUi.status(statusText)
        column.addView(statusText)
        column.addView(DemoUi.heading(this, SampleI18n.t("1. 选择素材", "1. Select an asset")))

        fun action(label: String, needsEntity: Boolean = true, run: () -> Unit) {
            column.addView(Button(this).apply {
                text = label
                isEnabled = !needsEntity
                if (needsEntity) entityActions.add(this)
                setOnClickListener { run() }
            })
        }

        action(SampleI18n.t("加载并播放心跳 (heartbeat.svga)", "Load & Play Heartbeat (heartbeat.svga)"), needsEntity = false) {
            loadAsset("heartbeat.svga")
        }

        action(SampleI18n.t("加载并播放音频 (jojo_audio.svga)", "Load & Play Audio (jojo_audio.svga)"), needsEntity = false) {
            loadAsset("jojo_audio.svga")
        }

        action(SampleI18n.t("动态替换头像与昵称 (kingset.svga 官方)", "Dynamic Avatar & Nickname (kingset.svga)"), needsEntity = false) {
            loadDynamicAsset("kingset.svga")
        }

        column.addView(DemoUi.heading(this, SampleI18n.t("2. 验证兼容 API", "2. Exercise compatibility API")))
        action(SampleI18n.t("📸 抽帧单帧到普通 ImageView (drawFrame)", "📸 Extract Single Frame to ImageView (drawFrame)")) {
            val entity = currentEntity
            if (entity != null) {
                val bmp = android.graphics.Bitmap.createBitmap(dp(120), dp(120), android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bmp)
                val drawer = com.opensource.svgaplayer.drawer.SVGACanvasDrawer(entity)
                drawer.drawFrame(canvas, 10.coerceAtMost((entity.frames - 1).coerceAtLeast(0)))
                previewImageView.setImageBitmap(bmp)
                previewImageView.visibility = android.view.View.VISIBLE
                statusText.text = SampleI18n.t(
                    "状态：已使用 SVGACanvasDrawer.drawFrame 离屏渲染第 10 帧到下方原生 ImageView！",
                    "Status: Rendered frame #10 offscreen via SVGACanvasDrawer.drawFrame!"
                )
                Toast.makeText(this, SampleI18n.t("抽帧渲染完成", "Frame extracted"), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, SampleI18n.t("请先加载动画", "Load an animation first"), Toast.LENGTH_SHORT).show()
            }
        }

        action(SampleI18n.t("⏩ 指定帧区间播放 10~30 帧 (startAnimation)", "⏩ Play Frame Range 10..30 (startAnimation)")) {
            firstView.startAnimation(10, 30)
            secondView.startAnimation(10, 30)
            statusText.text = SampleI18n.t(
                "状态：View 1 & 2 正在循环播放 10~30 帧区间！",
                "Status: View 1 & 2 looping frames 10..30!"
            )
        }

        action(SampleI18n.t("🔍 纹理只读自省 (entity.bitmaps)", "🔍 Inspect Read-only Bitmaps (entity.bitmaps)")) {
            val entity = currentEntity
            if (entity != null) {
                statusText.text = SampleI18n.t(
                    "状态：bitmaps 包含 ${entity.bitmaps.size} 张纹理: ${entity.bitmaps.keys}",
                    "Status: bitmaps has ${entity.bitmaps.size} textures: ${entity.bitmaps.keys}"
                )
            } else {
                Toast.makeText(this, SampleI18n.t("请先加载动画", "Load an animation first"), Toast.LENGTH_SHORT).show()
            }
        }

        column.addView(DemoUi.heading(this, SampleI18n.t("3. 验证所有权与释放", "3. Exercise ownership and release")))
        action(SampleI18n.t("⚠️ 模拟旧业务调用 videoItem.clear()", "⚠️ Simulate Legacy videoItem.clear()")) {
            val entity = currentEntity
            if (entity != null) {
                entity.clear()
                val bound = entity.isBoundToActiveView
                statusText.text = SampleI18n.t(
                    "状态：已调用 videoItem.clear()！\nSafeClear 拦截保护中 (boundToView=$bound)\n两个 View 依然正常播放，未黑屏！",
                    "Status: videoItem.clear() called!\nProtected by SafeClear (boundToView=$bound)\nBoth Views still play cleanly!"
                )
                Toast.makeText(this, SampleI18n.t("SafeClear 成功拦截！播放未受影响", "SafeClear blocked premature release!"), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, SampleI18n.t("请先加载动画", "Load an animation first"), Toast.LENGTH_SHORT).show()
            }
        }

        action(SampleI18n.t("停止并移除第一个 View", "Stop & Unbind First View")) {
            firstView.stopAnimation()
            firstView.setVideoItem(null)
            val bound = currentEntity?.isBoundToActiveView ?: false
            statusText.text = SampleI18n.t(
                "状态：View 1 已解绑，View 2 仍处于在播状态 (boundToView=$bound)",
                "Status: View 1 unbound; View 2 still active (boundToView=$bound)"
            )
        }

        action(SampleI18n.t("停止全部 View 并移除当前缓存", "Stop All Views & Evict Current Cache")) {
            firstView.stopAnimation()
            firstView.setVideoItem(null)
            secondView.stopAnimation()
            secondView.setVideoItem(null)
            val entity = currentEntity
            // Cache ownership is independent of both Views. Evict this source
            // only (including sampled variants), not the whole shared cache.
            currentAsset?.let { SVGAActivitiesCache.instance.remove(SVGACache.buildCacheKey("assets://$it")) }
            entity?.clear()
            val released = entity?.isReleased ?: false
            previewImageView.setImageDrawable(null)
            previewImageView.visibility = android.view.View.GONE
            statusText.text = if (released) SampleI18n.t(
                "状态：全部 View 已解绑，当前缓存已移除，资源已释放 (isReleased=true)",
                "Status: All Views unbound; current cache evicted; resources released (isReleased=true)"
            ) else SampleI18n.t(
                "状态：全部 View 已解绑，当前缓存已移除；仍有其他所有者 (isReleased=false)",
                "Status: All Views unbound; current cache evicted; another owner remains (isReleased=false)"
            )
            currentAsset = null
            currentEntity = null
            entityActions.forEach { it.isEnabled = false }
            Toast.makeText(this, SampleI18n.t("释放操作完成", "Release operation complete"), Toast.LENGTH_SHORT).show()
        }

        DemoUi.polish(column)
        setContentView(scroll)

        // 默认自动起播
        firstView.post { loadAsset("heartbeat.svga") }
    }

    private fun loadAsset(assetName: String) {
        val generation = ++loadGeneration
        entityActions.forEach { it.isEnabled = false }
        statusText.text = SampleI18n.t("正在通过 SVGAParser.shareParser() 解析: $assetName...", "Parsing via SVGAParser.shareParser(): $assetName…")
        SVGAParser.shareParser().decodeFromAssets(assetName, object : SVGAParser.ParseCompletion {
            override fun onComplete(videoItem: SVGAVideoEntity) {
                if (generation != loadGeneration || isDestroyed) { videoItem.clear(); return }
                currentEntity = videoItem
                currentAsset = assetName
                entityActions.forEach { it.isEnabled = true }
                firstView.setVideoItem(videoItem)
                firstView.startAnimation()

                secondView.setVideoItem(videoItem)
                secondView.startAnimation()

                statusText.text = SampleI18n.t("状态：$assetName 已交付，两个 View 共享同一 SVGAVideoEntity 播放中", "$assetName loaded · Both views share one SVGAVideoEntity")
            }

            override fun onError() {
                if (generation != loadGeneration || isDestroyed) return
                entityActions.forEach { it.isEnabled = currentEntity?.isReleased == false }
                statusText.text = SampleI18n.t("状态：解析失败 $assetName", "Failed to parse $assetName")
            }
        })
    }

    private fun loadDynamicAsset(assetName: String) {
        val generation = ++loadGeneration
        entityActions.forEach { it.isEnabled = false }
        statusText.text = SampleI18n.t("正在加载动态内容动画: $assetName...", "Loading dynamic animation: $assetName…")
        SVGAParser.shareParser().decodeFromAssets(assetName, object : SVGAParser.ParseCompletion {
            override fun onComplete(videoItem: SVGAVideoEntity) {
                if (generation != loadGeneration || isDestroyed) { videoItem.clear(); return }
                currentEntity = videoItem
                currentAsset = assetName
                entityActions.forEach { it.isEnabled = true }

                val avatar1 = createAvatar(SampleI18n.t("红", "A"), Color.rgb(255, 105, 180), dp(70))
                val avatar2 = createAvatar(SampleI18n.t("张", "B"), Color.rgb(30, 144, 255), dp(70))

                val isKingset = assetName.contains("kingset")
                val avatarKey = if (isKingset) "99" else "avatar"
                val nickKey = if (isKingset) "banner" else "nickname"

                val dynamic1 = SVGADynamicEntity().apply {
                    setDynamicImage(avatar1, avatarKey)
                    setDynamicText(SampleI18n.t("仙女小红", "Alice"), android.text.TextPaint().apply {
                        color = Color.rgb(255, 215, 0)
                        textSize = dp(16).toFloat()
                        isFakeBoldText = true
                    }, nickKey)
                    if (!isKingset) {
                        setDynamicText(SampleI18n.t("送出 浪漫跑车 🏎️", "Sent a sports car 🏎️"), android.text.TextPaint().apply {
                            color = Color.WHITE
                            textSize = dp(11).toFloat()
                        }, "message")
                    }
                }

                val dynamic2 = SVGADynamicEntity().apply {
                    setDynamicImage(avatar2, avatarKey)
                    setDynamicText(SampleI18n.t("极客老张", "Alex"), android.text.TextPaint().apply {
                        color = Color.rgb(0, 220, 255)
                        textSize = dp(16).toFloat()
                        isFakeBoldText = true
                    }, nickKey)
                    if (!isKingset) {
                        setDynamicText(SampleI18n.t("送出 超级火箭 🚀", "Sent a rocket 🚀"), android.text.TextPaint().apply {
                            color = Color.WHITE
                            textSize = dp(11).toFloat()
                        }, "message")
                    }
                }

                firstView.setVideoItem(videoItem, dynamic1)
                firstView.startAnimation()

                secondView.setVideoItem(videoItem, dynamic2)
                secondView.startAnimation()

                statusText.text = SampleI18n.t("状态：已使用 SVGADynamicEntity 成功替换两个 View 各自独立的头像 ($avatarKey) 与昵称 ($nickKey)！", "Replaced independent avatars ($avatarKey) and nicknames ($nickKey) in both views via SVGADynamicEntity.")
            }

            override fun onError() {
                if (generation != loadGeneration || isDestroyed) return
                entityActions.forEach { it.isEnabled = currentEntity?.isReleased == false }
                statusText.text = SampleI18n.t("状态：动态解析失败", "Failed to parse dynamic animation")
            }
        })
    }

    private fun createAvatar(text: String, bgFill: Int, size: Int): android.graphics.Bitmap {
        val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val radius = size / 2f
        paint.color = bgFill
        canvas.drawCircle(radius, radius, radius, paint)
        paint.color = Color.WHITE
        paint.textSize = size * 0.5f
        paint.textAlign = android.graphics.Paint.Align.CENTER
        paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
        val fontMetrics = paint.fontMetrics
        val baseline = radius - (fontMetrics.top + fontMetrics.bottom) / 2f
        canvas.drawText(text, radius, baseline, paint)
        return bmp
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        loadGeneration++
        firstView.stopAnimation()
        firstView.setVideoItem(null)
        secondView.stopAnimation()
        secondView.setVideoItem(null)
        currentEntity?.clear()
        super.onDestroy()
    }
}
