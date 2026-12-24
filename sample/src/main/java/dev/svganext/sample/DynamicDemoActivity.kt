// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.Layout
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import dev.svganext.player.SVGAClickAreaListener
import dev.svganext.player.SVGADrawable
import dev.svganext.player.SVGADynamicEntity
import dev.svganext.runtime.ManagedSvgaImageView
import dev.svganext.runtime.SvgaLoader
import dev.svganext.runtime.SvgaRequest
import dev.svganext.runtime.SvgaSource

/**
 * 动态元素替换交互演示
 *
 * 核心演示功能：
 * 1. 动态头像替换 (setDynamicImage)：支持圆形裁剪头像、网络图片、重置
 * 2. 动态昵称图片承载与自适应缩小 (SVGADynamicNickname)：
 *    - 解决长昵称溢出截断痛点：无论昵称多长，自动计算缩放比等比缩小，永不溢出
 *    - 解决 SVIP 概率不显示痛点：将 SVIP / VIP 徽章与昵称一体化合成为位图，100% 稳定高保真
 * 3. 动态文本模式对比 (setDynamicText vs StaticLayout vs 图片承载)
 * 4. 针对不同 SVGA 素材精准定制交互面板（国王盛装 vs 现代礼物横幅 vs 动感心跳）
 * 5. 精确图层显隐（解决官方 kingset 皇冠与王座羽翼真实 Key 绑定）
 * 6. 副文案对齐方式控制（居中对齐 vs 靠左对齐，解决副文案偏离起点问题）
 * 7. 双 View 独立独占实例隔离验证
 */
class DynamicDemoActivity : Activity() {

    private lateinit var loader: SvgaLoader
    private lateinit var singleView: ManagedSvgaImageView
    private lateinit var dualView1: ManagedSvgaImageView
    private lateinit var dualView2: ManagedSvgaImageView
    private lateinit var dualContainer: LinearLayout
    private lateinit var singleContainer: FrameLayout
    private lateinit var hudStatus: TextView
    private lateinit var hudScale: TextView
    private lateinit var assetTip: TextView

    // 分区容器（根据所选素材动态显示/隐藏对应控件）
    private lateinit var sectionNickname: LinearLayout
    private lateinit var sectionAvatar: LinearLayout
    private lateinit var sectionMessage: LinearLayout
    private lateinit var sectionLayers: LinearLayout
    private lateinit var sectionHeartbeat: LinearLayout

    private lateinit var editNickname: EditText
    private lateinit var editMessage: EditText

    // 4 路显隐控制复选框（精准映射各素材核心图层）
    private lateinit var checkLayer1: CheckBox
    private lateinit var checkLayer2: CheckBox
    private lateinit var checkLayer3: CheckBox
    private lateinit var checkLayer4: CheckBox

    private var currentSource = SourceItem.KINGSET_LOCAL
    private val dynamicEntity = SVGADynamicEntity()

    // 昵称承载模式
    enum class NicknameMode(val zhLabel: String, val enLabel: String) {
        IMAGE_AUTO_SHRINK(
            "🖼️ 图片承载自适应缩小 (推荐 · SVIP永不丢失)",
            "🖼️ Image Auto-Shrink (Recommended · Crisp SVIP)"
        ),
        TEXT_PLAIN(
            "✏️ 原生单行文本 (setDynamicText · 固定字号)",
            "✏️ Native Single-Line (setDynamicText · Fixed)"
        ),
        TEXT_STATIC_LAYOUT(
            "🌈 原生 StaticLayout (富文本多样式)",
            "🌈 Native StaticLayout (Rich Text)"
        );

        val label: String get() = SampleI18n.t(zhLabel, enLabel)
    }

    private var currentNicknameMode = NicknameMode.IMAGE_AUTO_SHRINK

    // SVIP 徽章等级
    enum class SvipOption(
        val zhName: String,
        val enName: String,
        val badgeConfig: SVGADynamicNickname.BadgeConfig?
    ) {
        SVIP_9("👑 SVIP 9", "👑 SVIP 9", SVGADynamicNickname.BadgeConfig("SVIP 9", bgGradientStart = Color.rgb(255, 30, 80), bgGradientEnd = Color.rgb(255, 140, 0), strokeColor = Color.rgb(255, 220, 120))),
        SVIP_5("💎 SVIP 5", "💎 SVIP 5", SVGADynamicNickname.BadgeConfig("SVIP 5", bgGradientStart = Color.rgb(0, 140, 255), bgGradientEnd = Color.rgb(140, 40, 255), strokeColor = Color.rgb(180, 220, 255))),
        VIP_1("🌟 VIP 1", "🌟 VIP 1", SVGADynamicNickname.BadgeConfig("VIP 1", bgGradientStart = Color.rgb(255, 180, 0), bgGradientEnd = Color.rgb(255, 220, 50), strokeColor = Color.WHITE, textColor = Color.rgb(100, 60, 0))),
        NONE("🚫 无徽章", "🚫 None", null);

        val displayName: String get() = SampleI18n.t(zhName, enName)
    }

    private var currentSvipOption = SvipOption.SVIP_9

    // 头像预设
    private var currentAvatarLabel = SampleI18n.t("萌妹小红", "Alice")
    private var currentAvatarBitmap: Bitmap? = null
    private var avatarGirlBitmap: Bitmap? = null
    private var avatarBoyBitmap: Bitmap? = null
    private var avatarPetBitmap: Bitmap? = null
    private var avatarVipBitmap: Bitmap? = null

    // 心跳图层替换预设
    private var heartThumbBitmap: Bitmap? = null
    private var heartCoinBitmap: Bitmap? = null
    private var heartFireBitmap: Bitmap? = null

    // 文本配色预设
    private var isDualMode = false
    private lateinit var loadStatus: TextView
    private var currentTextColor = Color.rgb(255, 215, 0) // 奢华金
    private var currentScaleRatio = 1.0f
    private var currentGeneratedNicknameBitmap: Bitmap? = null

    // 副文案对齐方式（默认居中对齐）
    private var isMessageCentered = true

    enum class SourceItem(
        val zhDisplayName: String,
        val enDisplayName: String,
        val assetName: String,
        val avatarKey: String,
        val nickKey: String,
        val msgKey: String?,
        val slotW: Int,
        val slotH: Int,
        val isNetwork: Boolean,
        val zhTip: String,
        val enTip: String,
        val url: String = ""
    ) {
        KINGSET_LOCAL(
            zhDisplayName = "👑 官方经典 · 国王盛装 (kingset.svga · 头像:99 昵称:banner)",
            enDisplayName = "👑 Classic · Kingset (kingset.svga · Avatar:99 Nick:banner)",
            assetName = "kingset.svga",
            avatarKey = "99",
            nickKey = "banner",
            msgKey = null,
            slotW = 494,
            slotH = 109,
            isNetwork = false,
            zhTip = "📌 国王盛装：包含【99】圆形国王头像框与【banner】金色飘带。包含【01】王冠、【02】王座金翼、【flash】闪烁星光与【06】金环。",
            enTip = "📌 Kingset: Includes [99] avatar frame, [banner] ribbon, [01] crown, [02] golden wings, [flash] sparkles, and [06] halo."
        ),
        GIFT_LOCAL(
            zhDisplayName = "🎁 现代卡片 · 礼物横幅 (dynamic_gift.svga · 头像:avatar 昵称:nickname)",
            enDisplayName = "🎁 Modern Card · Gift Banner (dynamic_gift.svga · avatar / nickname)",
            assetName = "dynamic_gift.svga",
            avatarKey = "avatar",
            nickKey = "nickname",
            msgKey = "message",
            slotW = 320,
            slotH = 48,
            isNetwork = false,
            zhTip = "📌 现代礼物卡片：包含【avatar】头像、【nickname】第一行昵称与【message】第二行礼物副文案。副文案支持居中/靠左对齐。",
            enTip = "📌 Modern Gift Card: Includes [avatar], [nickname], and [message] subtitle supporting Center / Left alignment."
        ),
        HEARTBEAT(
            zhDisplayName = "❤️ 动感心跳 · 爱心图层替换 (heartbeat.svga · Key:heart)",
            enDisplayName = "❤️ Heartbeat · Layer Swap (heartbeat.svga · Key:heart)",
            assetName = "heartbeat.svga",
            avatarKey = "heart",
            nickKey = "heart",
            msgKey = null,
            slotW = 124,
            slotH = 124,
            isNetwork = false,
            zhTip = "📌 动感心跳：极简纯图形素材，包含跳动中心【heart】图层。演示将爱心图层即时替换为点赞、金币、火焰等任意图片。",
            enTip = "📌 Heartbeat: Pure vector animation with [heart] layer. Swap the beating heart to Like, Coin, or Fire in real time."
        );

        val displayName: String get() = SampleI18n.t(zhDisplayName, enDisplayName)
        val tip: String get() = SampleI18n.t(zhTip, enTip)
    }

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
        currentAvatarLabel = SampleI18n.t("萌妹小红", "Alice")
        loader = SvgaLoader(this)

        initAvatarBitmaps()
        initHeartBitmaps()

        val root = ScrollView(this).apply {
            isFillViewport = true
            fitsSystemWindows = true
            setBackgroundColor(DemoUi.surface)
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        root.addView(content)

        // 标题区
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(this).apply {
            text = SampleI18n.t("动态元素替换演示", "Dynamic Element Replacement Demo")
            textSize = 22f
            setTextColor(Color.rgb(24, 34, 52))
            setTypeface(typeface, Typeface.BOLD)
        })
        titleCol.addView(TextView(this).apply {
            text = SampleI18n.t(
                "精准素材定制 · 动态缩放图片承载 · 精确图层显隐 · 热区交互",
                "Auto-Shrink Nickname Image · Layer Visibility · Hit-Testing"
            )
            textSize = 12f
            setTextColor(DemoUi.secondary)
            setPadding(0, dp(4), 0, dp(12))
        })
        headerRow.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))
        headerRow.addView(Button(this).apply {
            text = SampleI18n.t("🌐 EN", "🌐 中文")
            textSize = 11f
            setOnClickListener {
                SampleI18n.toggle(this@DynamicDemoActivity)
                recreate()
            }
        })
        content.addView(DemoUi.back(this), LinearLayout.LayoutParams(-2, -2))
        content.addView(headerRow)

        // ================= 1. 播放展示与交互区域 =================
        val playerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = makeCardBackground()
        }

        // 单 View 容器
        singleContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(260))
        }
        singleView = ManagedSvgaImageView(this).apply {
            autoPlay = true
            loops = 0
            clearsAfterStop = false
            layoutParams = FrameLayout.LayoutParams(-1, -1, Gravity.CENTER)
            onLoaded = {
                loadStatus.text = SampleI18n.t("加载成功 · 可点击素材中的热区", "Loaded · tap hotspots in the animation")
                applyTextUpdate(invalidate = true)
            }
            onLoadError = { error ->
                loadStatus.text = SampleI18n.t("加载失败：", "Load failed: ") + (error.message ?: error.javaClass.simpleName)
            }
            setOnAnimKeyClickListener(object : SVGAClickAreaListener {
                override fun onClick(key: String) {
                    onKeyClicked(key)
                }
            })
        }
        singleContainer.addView(singleView)
        playerCard.addView(singleContainer)

        // 双 View 容器（默认隐藏）
        dualContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(6), 0, dp(6))
        }
        dualView1 = ManagedSvgaImageView(this).apply {
            autoPlay = true; loops = 0; clearsAfterStop = false
            layoutParams = LinearLayout.LayoutParams(-1, dp(150)).apply { bottomMargin = dp(8) }
        }
        dualView2 = ManagedSvgaImageView(this).apply {
            autoPlay = true; loops = 0; clearsAfterStop = false
            layoutParams = LinearLayout.LayoutParams(-1, dp(150))
        }
        dualContainer.addView(dualView1)
        dualContainer.addView(dualView2)
        playerCard.addView(dualContainer)

        loadStatus = TextView(this).apply { text = SampleI18n.t("等待加载素材", "Waiting for asset") }
        DemoUi.status(loadStatus)
        playerCard.addView(loadStatus)

        // HUD 信息状态栏
        hudStatus = TextView(this).apply {
            text = SampleI18n.t("状态：准备就绪 | 点击动画中头像或昵称可响应交互", "Ready · Tap an avatar or nickname in the animation")
            textSize = 11f
            setTextColor(Color.rgb(65, 80, 105))
            setPadding(dp(8), dp(6), dp(8), dp(2))
            setBackgroundColor(Color.rgb(238, 243, 252))
        }
        playerCard.addView(hudStatus)

        hudScale = TextView(this).apply {
            text = SampleI18n.t("缩放指标：自适应缩放比 1.00x | SVIP 徽章正常", "Scale: 1.00× · SVIP badge")
            textSize = 11f
            setTextColor(Color.rgb(180, 50, 80))
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(8), dp(2), dp(8), dp(6))
            setBackgroundColor(Color.rgb(238, 243, 252))
        }
        playerCard.addView(hudScale)
        content.addView(playerCard)

        // ================= 2. 素材模板选择 =================
        content.addView(makeSectionTitle(SampleI18n.t("📦 1. 素材模板选择", "📦 1. Template Selection")))
        val sourceSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@DynamicDemoActivity, android.R.layout.simple_spinner_dropdown_item, SourceItem.values().map { it.displayName })
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    currentSource = SourceItem.values()[position]
                    updateControlsVisibilityForSource(currentSource)
                    if (isDualMode) startDualModePlayback() else applyDynamicConfiguration()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        content.addView(sourceSpinner, LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(4) })

        assetTip = TextView(this).apply {
            text = currentSource.tip
            textSize = 11f
            setTextColor(DemoUi.accent)
            setPadding(dp(4), 0, dp(4), dp(8))
        }
        content.addView(assetTip)

        // ================= 3. 动态昵称机制核心（仅在支持昵称的素材下展示） =================
        sectionNickname = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        sectionNickname.addView(makeSectionTitle(SampleI18n.t("🚀 2. 动态昵称：图片承载 vs 原生文本", "🚀 2. Nickname: Image Auto-Shrink vs Native Text")))
        sectionNickname.addView(TextView(this).apply {
            text = SampleI18n.t(
                "对比：图片承载模式下，超长昵称自动等比缩小，SVIP徽章一体化合成绝对不丢失；原生文本模式固定字号易溢出",
                "Image mode scales down long nicknames proportionally with crisp SVIP badges; native text uses a fixed size"
            )
            textSize = 11f
            setTextColor(DemoUi.secondary)
            setPadding(0, 0, 0, dp(6))
        })

        // 模式切换按钮
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun makeModeBtn(mode: NicknameMode) = Button(this).apply {
            text = mode.label
            textSize = 11f
            setOnClickListener {
                currentNicknameMode = mode
                reapplyDynamicState()
                singleView.invalidate()
                updateHud()
                Toast.makeText(this@DynamicDemoActivity, SampleI18n.t("已切换为：${mode.label}", "Mode: ${mode.label}"), Toast.LENGTH_SHORT).show()
            }
        }
        modeRow.addView(makeModeBtn(NicknameMode.IMAGE_AUTO_SHRINK), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })

        val subModeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        subModeRow.addView(makeModeBtn(NicknameMode.TEXT_PLAIN), LinearLayout.LayoutParams(0, -2, 1f))
        subModeRow.addView(makeModeBtn(NicknameMode.TEXT_STATIC_LAYOUT), LinearLayout.LayoutParams(0, -2, 1f))
        modeRow.addView(subModeRow)
        sectionNickname.addView(modeRow)

        // SVIP 徽章等级选择
        sectionNickname.addView(TextView(this).apply {
            text = SampleI18n.t(
                "SVIP 徽章等级切换（图片承载模式一体化渲染）：",
                "SVIP Badge Level (Composite Image Mode):"
            )
            textSize = 12f
            setTextColor(Color.rgb(50, 60, 75))
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(4))
        })
        val svipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun makeSvipBtn(opt: SvipOption) = Button(this).apply {
            text = opt.displayName
            textSize = 10f
            setOnClickListener {
                currentSvipOption = opt
                applyTextUpdate()
                updateHud()
                Toast.makeText(this@DynamicDemoActivity, SampleI18n.t("切换徽章：${opt.displayName}", "Badge: ${opt.displayName}"), Toast.LENGTH_SHORT).show()
            }
        }
        for (opt in SvipOption.values()) {
            svipRow.addView(makeSvipBtn(opt), LinearLayout.LayoutParams(0, -2, 1f))
        }
        sectionNickname.addView(svipRow)

        // 快捷长度测试 Chip
        sectionNickname.addView(TextView(this).apply {
            text = SampleI18n.t(
                "快速验证不同长度文本下的自适应缩小效果：",
                "Quick Length Presets (Auto-Shrink Test):"
            )
            textSize = 12f
            setTextColor(Color.rgb(50, 60, 75))
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(4))
        })
        val lengthRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val lengthRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun makeChipBtn(label: String, sampleText: String) = Button(this).apply {
            text = label
            textSize = 10f
            setOnClickListener {
                editNickname.setText(sampleText)
            }
        }
        lengthRow.addView(makeChipBtn(SampleI18n.t("🐣 短: 小明", "Short: Alex"), SampleI18n.t("小明", "Alex")), LinearLayout.LayoutParams(0, -2, 1f))
        lengthRow.addView(makeChipBtn(SampleI18n.t("🚀 准: 爱吃汉堡的小明", "Normal: Burger lover"), SampleI18n.t("爱吃汉堡的小明", "Alex the Burger Lover")), LinearLayout.LayoutParams(0, -2, 1f))
        lengthRow2.addView(makeChipBtn(SampleI18n.t("👑 尊: 尊贵国王小明 🚀", "Long: King Alex 🚀"), SampleI18n.t("👑 尊贵国王小明 🚀", "👑 King Alex the Great 🚀")), LinearLayout.LayoutParams(0, -2, 1f))
        lengthRow2.addView(makeChipBtn(SampleI18n.t("🌟 极: 超级至尊汉堡王 🍔", "Very long: Burger king 🍔"), SampleI18n.t("全宇宙超级无敌至尊黑金大帝爱吃大汉堡 🍔✨", "The legendary champion of the universe who loves enormous burgers 🍔✨")), LinearLayout.LayoutParams(0, -2, 1.2f))
        sectionNickname.addView(lengthRow)
        sectionNickname.addView(lengthRow2)

        // 实时输入框
        editNickname = EditText(this).apply {
            hint = SampleI18n.t("实时输入自定义用户昵称", "Enter custom nickname")
            setText(SampleI18n.t("爱吃汉堡的小明", "Alex the Burger Lover"))
            textSize = 13f
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = makeInputBackground()
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    applyTextUpdate()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        sectionNickname.addView(editNickname, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(6) })

        // 文本配色
        val styleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun makeColorBtn(label: String, color: Int) = Button(this).apply {
            text = label
            textSize = 11f
            setOnClickListener {
                this@DynamicDemoActivity.currentTextColor = color
                applyTextUpdate()
                Toast.makeText(this@DynamicDemoActivity, SampleI18n.t("已应用颜色：$label", "Color: $label"), Toast.LENGTH_SHORT).show()
            }
        }
        styleRow.addView(makeColorBtn(SampleI18n.t("👑 尊贵黄金", "Gold"), Color.rgb(255, 215, 0)), LinearLayout.LayoutParams(0, -2, 1f))
        styleRow.addView(makeColorBtn(SampleI18n.t("💎 极光天蓝", "Cyan"), Color.rgb(0, 225, 255)), LinearLayout.LayoutParams(0, -2, 1f))
        styleRow.addView(makeColorBtn(SampleI18n.t("🌸 梦幻樱粉", "Pink"), Color.rgb(255, 110, 180)), LinearLayout.LayoutParams(0, -2, 1f))
        styleRow.addView(makeColorBtn(SampleI18n.t("⚪ 纯净纯白", "White"), Color.WHITE), LinearLayout.LayoutParams(0, -2, 1f))
        sectionNickname.addView(styleRow)
        content.addView(sectionNickname)

        // ================= 4. 礼物副文案专属分区（支持对齐控制） =================
        sectionMessage = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        sectionMessage.addView(makeSectionTitle(SampleI18n.t("💬 3. 第二行礼物文案与对齐 (message)", "💬 3. Subtitle Message & Alignment")))
        sectionMessage.addView(TextView(this).apply {
            text = SampleI18n.t(
                "解决起点偏移：支持在卡槽内居中对齐或靠左紧贴头像对齐：",
                "Supports Center or Left alignment inside the subtitle slot:"
            )
            textSize = 11f
            setTextColor(DemoUi.secondary)
            setPadding(0, 0, 0, dp(4))
        })

        val alignRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun makeAlignBtn(label: String, center: Boolean) = Button(this).apply {
            text = label
            textSize = 10f
            setOnClickListener {
                isMessageCentered = center
                reapplyDynamicState()
                singleView.invalidate()
                Toast.makeText(this@DynamicDemoActivity, SampleI18n.t("副文案已切换：$label", "Subtitle alignment: $label"), Toast.LENGTH_SHORT).show()
            }
        }
        alignRow.addView(makeAlignBtn(SampleI18n.t("🎯 居中对齐 (CENTER)", "🎯 Center (CENTER)"), true), LinearLayout.LayoutParams(0, -2, 1f))
        alignRow.addView(makeAlignBtn(SampleI18n.t("⬅️ 靠左紧贴头像 (LEFT)", "⬅️ Align Left (LEFT)"), false), LinearLayout.LayoutParams(0, -2, 1f))
        sectionMessage.addView(alignRow)

        editMessage = EditText(this).apply {
            hint = SampleI18n.t("输入第二行自定义礼物消息 (如: 送出 超级跑车 🚀)", "Enter a custom gift message, e.g. Sent a sports car 🚀")
            setText(SampleI18n.t("送出 超级跑车 🚀", "Sent a sports car 🚀"))
            textSize = 13f
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = makeInputBackground()
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    applyTextUpdate()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        sectionMessage.addView(editMessage, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(8) })
        content.addView(sectionMessage)

        // ================= 5. 动态头像替换控制（在包含头像卡槽的素材下展示） =================
        sectionAvatar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        sectionAvatar.addView(makeSectionTitle(SampleI18n.t("🖼️ 4. 动态头像替换 (setDynamicImage)", "🖼️ 4. Dynamic Avatar (setDynamicImage)")))
        sectionAvatar.addView(TextView(this).apply {
            text = SampleI18n.t(
                "通过 setDynamicImage(bitmap, forKey) 替换指定图层位图，支持运行时即时替换",
                "Replaces target layer bitmap at runtime via setDynamicImage(bitmap, forKey)"
            )
            textSize = 11f
            setTextColor(DemoUi.secondary)
            setPadding(0, 0, 0, dp(6))
        })

        val avatarScroll = HorizontalScrollView(this).apply { isFillViewport = true }
        val avatarRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun makeAvatarBtn(label: String, bmp: Bitmap?, name: String) = Button(this).apply {
            text = label
            textSize = 11f
            setOnClickListener {
                currentAvatarBitmap = bmp
                currentAvatarLabel = name
                reapplyDynamicState()
                singleView.invalidate()
                updateHud()
                Toast.makeText(this@DynamicDemoActivity, SampleI18n.t("已切换头像：$name", "Avatar: $name"), Toast.LENGTH_SHORT).show()
            }
        }

        avatarRow.addView(makeAvatarBtn(SampleI18n.t("👧 萌妹头像", "Alice avatar"), avatarGirlBitmap, SampleI18n.t("萌妹小红", "Alice")))
        avatarRow.addView(makeAvatarBtn(SampleI18n.t("🧑 极客头像", "Alex avatar"), avatarBoyBitmap, SampleI18n.t("极客老张", "Alex")))
        avatarRow.addView(makeAvatarBtn(SampleI18n.t("🐱 萌宠头像", "Pet avatar"), avatarPetBitmap, SampleI18n.t("萌宠布丁", "Pudding")))
        avatarRow.addView(makeAvatarBtn(SampleI18n.t("👑 榜一尊贵", "VIP avatar"), avatarVipBitmap, SampleI18n.t("榜一大哥", "VIP")))
        avatarRow.addView(makeAvatarBtn(SampleI18n.t("🔄 恢复默认", "Restore default"), null, SampleI18n.t("默认素材头像", "Original avatar")))
        avatarScroll.addView(avatarRow)
        sectionAvatar.addView(avatarScroll, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })

        val netAvatarRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        netAvatarRow.addView(Button(this).apply {
            text = SampleI18n.t("🌐 异步加载网络头像 (setDynamicImage via URL)", "Load network avatar asynchronously (setDynamicImage URL)")
            textSize = 11f
            setOnClickListener {
                val url = "https://cdn.jsdelivr.net/gh/yyued/SVGA-Samples@master/posche.png"
                dynamicEntity.setDynamicImage(url, currentSource.avatarKey)
                currentAvatarLabel = SampleI18n.t("网络异步图片", "Network image")
                updateHud()
                Toast.makeText(this@DynamicDemoActivity, SampleI18n.t("已发起网络头像异步请求", "Network avatar request started"), Toast.LENGTH_SHORT).show()
            }
        }, LinearLayout.LayoutParams(-1, -2))
        sectionAvatar.addView(netAvatarRow)
        content.addView(sectionAvatar)

        // ================= 6. 动感心跳专属图层替换分区（仅在 heartbeat 下展示） =================
        sectionHeartbeat = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        sectionHeartbeat.addView(makeSectionTitle(SampleI18n.t("🎨 2. 心跳图层自定义替换 (Key: heart)", "2. Replace heart layer (key: heart)")))
        sectionHeartbeat.addView(TextView(this).apply {
            text = SampleI18n.t("点击下方预设图标，将跳动中心图层无闪烁替换为其他业务图标：", "Choose an icon to replace the beating heart layer:")
            textSize = 11f
            setTextColor(DemoUi.secondary)
            setPadding(0, 0, 0, dp(6))
        })
        val heartRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun makeHeartBtn(label: String, bmp: Bitmap?) = Button(this).apply {
            text = label
            textSize = 11f
            setOnClickListener {
                if (bmp != null) {
                    dynamicEntity.setDynamicImage(bmp, "heart")
                } else {
                    dynamicEntity.clearDynamicObjects()
                    dynamicEntity.setClickArea("heart")
                }
                singleView.invalidate()
                Toast.makeText(this@DynamicDemoActivity, SampleI18n.t("已应用心跳图层：$label", "Heart layer: $label"), Toast.LENGTH_SHORT).show()
            }
        }
        heartRow.addView(makeHeartBtn(SampleI18n.t("👍 点赞", "👍 Like"), heartThumbBitmap), LinearLayout.LayoutParams(0, -2, 1f))
        heartRow.addView(makeHeartBtn(SampleI18n.t("💰 金币", "💰 Coin"), heartCoinBitmap), LinearLayout.LayoutParams(0, -2, 1f))
        heartRow.addView(makeHeartBtn(SampleI18n.t("🔥 火焰", "🔥 Fire"), heartFireBitmap), LinearLayout.LayoutParams(0, -2, 1f))
        heartRow.addView(makeHeartBtn(SampleI18n.t("❤️ 默认", "❤️ Default"), null), LinearLayout.LayoutParams(0, -2, 1f))
        sectionHeartbeat.addView(heartRow)
        content.addView(sectionHeartbeat)

        // ================= 7. 精确图层显隐控制（4 路精准 Key 绑定） =================
        sectionLayers = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        sectionLayers.addView(makeSectionTitle(SampleI18n.t("🎛️ 5. 精确图层显隐控制 (setHidden)", "🎛️ 5. Layer Visibility (setHidden)")))
        sectionLayers.addView(TextView(this).apply {
            text = SampleI18n.t(
                "针对素材实际 Sprite 结构精准绑定 Key，勾选即刻消失：",
                "Toggle visibility of specific sprite keys in real time:"
            )
            textSize = 11f
            setTextColor(DemoUi.secondary)
            setPadding(0, 0, 0, dp(4))
        })

        val switchRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        checkLayer1 = CheckBox(this).apply {
            textSize = 11f
            setOnCheckedChangeListener { _, _ -> applyLayerHiddenState() }
        }
        checkLayer2 = CheckBox(this).apply {
            textSize = 11f
            setOnCheckedChangeListener { _, _ -> applyLayerHiddenState() }
        }
        switchRow1.addView(checkLayer1, LinearLayout.LayoutParams(0, -2, 1f))
        switchRow1.addView(checkLayer2, LinearLayout.LayoutParams(0, -2, 1f))
        sectionLayers.addView(switchRow1)

        val switchRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        checkLayer3 = CheckBox(this).apply {
            textSize = 11f
            setOnCheckedChangeListener { _, _ -> applyLayerHiddenState() }
        }
        checkLayer4 = CheckBox(this).apply {
            textSize = 11f
            setOnCheckedChangeListener { _, _ -> applyLayerHiddenState() }
        }
        switchRow2.addView(checkLayer3, LinearLayout.LayoutParams(0, -2, 1f))
        switchRow2.addView(checkLayer4, LinearLayout.LayoutParams(0, -2, 1f))
        sectionLayers.addView(switchRow2)
        content.addView(sectionLayers)

        // ================= 8. 双 View 独立独占实例演示 =================


        val btnToggleDual = Button(this).apply {
            text = SampleI18n.t("双 View 隔离对比", "Compare two independent views")
            setOnClickListener {
                isDualMode = !isDualMode
                if (isDualMode) {
                    text = SampleI18n.t("返回单 View 编辑", "Back to single-view editing")
                    singleContainer.visibility = View.GONE
                    dualContainer.visibility = View.VISIBLE
                    updateControlsVisibilityForSource(currentSource)
                    startDualModePlayback()
                } else {
                    text = SampleI18n.t("双 View 隔离对比", "Compare two independent views")
                    dualContainer.visibility = View.GONE
                    singleContainer.visibility = View.VISIBLE
                    dualView1.clearRequest()
                    dualView2.clearRequest()
                    updateControlsVisibilityForSource(currentSource)
                    applyDynamicConfiguration()
                }
            }
        }
        content.addView(btnToggleDual, content.indexOfChild(assetTip) + 1)

        DemoUi.polish(content)
        setContentView(root)

        // 初始化控件可见性与文字标签
        updateControlsVisibilityForSource(currentSource)

        // 默认起播
        singleView.post {
            applyDynamicConfiguration()
        }
    }

    private fun updateControlsVisibilityForSource(src: SourceItem) {
        assetTip.text = src.tip
        if (isDualMode) {
            listOf(sectionNickname, sectionAvatar, sectionMessage, sectionLayers, sectionHeartbeat).forEach { it.visibility = View.GONE }
            return
        }
        if (::checkLayer1.isInitialized) {
            checkLayer1.isChecked = false
            checkLayer2.isChecked = false
            checkLayer3.isChecked = false
            checkLayer4.isChecked = false
        }
        when (src) {
            SourceItem.KINGSET_LOCAL -> {
                sectionNickname.visibility = View.VISIBLE
                sectionAvatar.visibility = View.VISIBLE
                sectionMessage.visibility = View.GONE // 国王盛装无第二行消息槽位
                sectionLayers.visibility = View.VISIBLE
                sectionHeartbeat.visibility = View.GONE

                checkLayer1.text = SampleI18n.t("隐藏王座皇冠 (01/qz)", "Hide crown (01/qz)")
                checkLayer2.text = SampleI18n.t("隐藏金色王座羽翼 (02/07)", "Hide golden wings (02/07)")
                checkLayer3.text = SampleI18n.t("隐藏闪烁星光 (flash)", "Hide sparkles (flash)")
                checkLayer4.text = SampleI18n.t("隐藏头像金环 (06)", "Hide avatar halo (06)")
            }
            SourceItem.GIFT_LOCAL -> {
                sectionNickname.visibility = View.VISIBLE
                sectionAvatar.visibility = View.VISIBLE
                sectionMessage.visibility = View.VISIBLE // 现代礼物卡片支持第二行消息
                sectionLayers.visibility = View.VISIBLE
                sectionHeartbeat.visibility = View.GONE

                checkLayer1.text = SampleI18n.t("隐藏礼物角标 (gift_icon)", "Hide gift icon (gift_icon)")
                checkLayer2.text = SampleI18n.t("隐藏卡片背景 (banner_bg)", "Hide card background (banner_bg)")
                checkLayer3.text = SampleI18n.t("隐藏左侧头像 (avatar)", "Hide avatar (avatar)")
                checkLayer4.text = SampleI18n.t("隐藏送礼文案 (message)", "Hide gift message (message)")
            }
            SourceItem.HEARTBEAT -> {
                sectionNickname.visibility = View.GONE
                sectionAvatar.visibility = View.GONE
                sectionMessage.visibility = View.GONE
                sectionLayers.visibility = View.GONE
                sectionHeartbeat.visibility = View.VISIBLE
            }
        }
    }

    private fun applyLayerHiddenState() {
        val src = currentSource
        if (src == SourceItem.KINGSET_LOCAL) {
            dynamicEntity.setHidden(checkLayer1.isChecked, "01")
            dynamicEntity.setHidden(checkLayer1.isChecked, "qz")
            dynamicEntity.setHidden(checkLayer2.isChecked, "02")
            dynamicEntity.setHidden(checkLayer2.isChecked, "07")
            dynamicEntity.setHidden(checkLayer2.isChecked, "04")
            dynamicEntity.setHidden(checkLayer3.isChecked, "flash")
            dynamicEntity.setHidden(checkLayer4.isChecked, "06")
        } else if (src == SourceItem.GIFT_LOCAL) {
            dynamicEntity.setHidden(checkLayer1.isChecked, "gift_icon")
            dynamicEntity.setHidden(checkLayer2.isChecked, "banner_bg")
            dynamicEntity.setHidden(checkLayer3.isChecked, "avatar")
            dynamicEntity.setHidden(checkLayer4.isChecked, "message")
        }
        singleView.invalidate()
        updateHud()
    }

    private fun reapplyDynamicState() {
        val src = currentSource
        dynamicEntity.clearDynamicObjects()

        if (src == SourceItem.HEARTBEAT) {
            dynamicEntity.setClickArea("heart")
            return
        }

        // 1. 设置头像
        currentAvatarBitmap?.let {
            dynamicEntity.setDynamicImage(it, src.avatarKey)
        }

        // 2. 设置文本
        applyTextUpdate(invalidate = false)

        // 3. 注册热区点击
        dynamicEntity.setClickArea(listOf("avatar", "nickname", "message", "gift_icon", "heart", "banner", "99", "01", "02", "qz", "flash"))

        // 4. 图层显隐恢复
        if (::checkLayer1.isInitialized) {
            applyLayerHiddenState()
        }
    }

    private fun applyDynamicConfiguration() {
        val src = currentSource
        reapplyDynamicState()

        val request = if (src.isNetwork) {
            SvgaRequest(SvgaSource.Url(src.url))
        } else {
            SvgaRequest(SvgaSource.Asset(src.assetName))
        }

        loadStatus.text = SampleI18n.t("正在加载素材：", "Loading: ") + src.displayName
        singleView.bind(loader, request, dynamicEntity)
        updateHud()
    }

    private fun applyTextUpdate(invalidate: Boolean = true) {
        val src = currentSource
        if (src == SourceItem.HEARTBEAT) {
            updateHud()
            return
        }

        val nickText = editNickname.text.toString().ifEmpty { SampleI18n.t("默认昵称", "Default nickname") }
        val msgText = editMessage.text.toString().ifEmpty { SampleI18n.t("送出超级礼物", "Sent a special gift") }

        when (currentNicknameMode) {
            NicknameMode.IMAGE_AUTO_SHRINK -> {
                // 模式 1: 图片承载自适应缩小（核心推荐机制）
                val videoItem = (singleView.drawable as? SVGADrawable)?.videoItem
                val baseRibbon = if (src == SourceItem.KINGSET_LOCAL) {
                    videoItem?.bitmaps?.get("banner")
                } else null

                val config = SVGADynamicNickname.Config(
                    baseTextSize = if (src == SourceItem.KINGSET_LOCAL) 32f else 24f,
                    textColor = currentTextColor,
                    isBold = true,
                    badge = currentSvipOption.badgeConfig,
                    baseBackground = baseRibbon,
                    paddingHorizontal = if (src == SourceItem.KINGSET_LOCAL) 36f else 12f
                )

                val measured = SVGADynamicNickname.measure(nickText, src.slotW, config)
                currentScaleRatio = measured.scale

                // 创建自适应缩放位图并通过标准 setDynamicImage 绑定
                val bmp = SVGADynamicNickname.createBitmap(nickText, src.slotW, src.slotH, config)
                dynamicEntity.setDynamicImage(bmp, src.nickKey)
                currentGeneratedNicknameBitmap = bmp
            }

            NicknameMode.TEXT_PLAIN -> {
                // 模式 2: 原生单行文本
                currentGeneratedNicknameBitmap = null
                currentScaleRatio = 1.0f

                val nickPaint = TextPaint().apply {
                    color = currentTextColor
                    textSize = dp(16).toFloat()
                    isAntiAlias = true
                    typeface = Typeface.DEFAULT_BOLD
                    textAlign = Paint.Align.CENTER
                    setShadowLayer(dp(2).toFloat(), 0f, dp(1).toFloat(), Color.argb(180, 0, 0, 0))
                }
                dynamicEntity.setDynamicText(nickText, nickPaint, src.nickKey)
            }

            NicknameMode.TEXT_STATIC_LAYOUT -> {
                // 模式 3: 原生 StaticLayout 富文本
                currentGeneratedNicknameBitmap = null
                currentScaleRatio = 1.0f

                val badgeText = currentSvipOption.badgeConfig?.text ?: ""
                val fullText = if (badgeText.isNotEmpty()) "[$badgeText] $nickText" else nickText
                val span = SpannableStringBuilder(fullText)
                if (badgeText.isNotEmpty()) {
                    val badgeEnd = badgeText.length + 2
                    val badgeColor = currentSvipOption.badgeConfig?.bgGradientStart ?: Color.rgb(255, 60, 120)
                    span.setSpan(ForegroundColorSpan(badgeColor), 0, badgeEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    span.setSpan(StyleSpan(Typeface.BOLD), 0, badgeEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    span.setSpan(ForegroundColorSpan(currentTextColor), badgeEnd, span.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                } else {
                    span.setSpan(ForegroundColorSpan(currentTextColor), 0, span.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                }

                val paint = TextPaint().apply {
                    textSize = dp(15).toFloat()
                    isAntiAlias = true
                    typeface = Typeface.DEFAULT_BOLD
                }
                val layout = StaticLayout(span, paint, src.slotW, Layout.Alignment.ALIGN_CENTER, 1.0f, 0.0f, false)
                dynamicEntity.setDynamicText(layout, src.nickKey)
            }
        }

        // 附带副文本（如 dynamic_gift.svga 的 message 槽位，使用 StaticLayout 支持居中 vs 靠左对齐）
        src.msgKey?.let { msgKey ->
            val msgPaint = TextPaint().apply {
                color = Color.rgb(230, 240, 255)
                textSize = dp(12).toFloat()
                isAntiAlias = true
                typeface = Typeface.DEFAULT_BOLD
            }
            val align = if (isMessageCentered) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL
            val layout = StaticLayout(msgText, msgPaint, src.slotW, align, 1.0f, 0.0f, false)
            dynamicEntity.setDynamicText(layout, msgKey)
        }

        if (invalidate && ::singleView.isInitialized) {
            singleView.invalidate()
            updateHud()
        }
    }

    private fun startDualModePlayback() {
        val src = currentSource
        val request = if (src.isNetwork) SvgaRequest(SvgaSource.Url(src.url)) else SvgaRequest(SvgaSource.Asset(src.assetName))

        // View 1 独占动态实体（仙女小红，SVIP 9 自适应缩小）
        val dynamic1 = SVGADynamicEntity().apply {
            avatarGirlBitmap?.let { setDynamicImage(it, src.avatarKey) }
            val cfg1 = SVGADynamicNickname.Config(
                baseTextSize = 28f,
                textColor = Color.rgb(255, 220, 240),
                badge = SVGADynamicNickname.BadgeConfig("SVIP 9", bgGradientStart = Color.rgb(255, 30, 80), bgGradientEnd = Color.rgb(255, 140, 0))
            )
            val bmp1 = SVGADynamicNickname.createBitmap(SampleI18n.t("仙女小红 🌸", "Alice 🌸"), src.slotW, src.slotH, cfg1)
            setDynamicImage(bmp1, src.nickKey)
            src.msgKey?.let {
                setDynamicText(SampleI18n.t("送出 浪漫跑车 🏎️", "Sent a sports car 🏎️"), TextPaint().apply {
                    color = Color.WHITE
                    textSize = dp(12).toFloat()
                    isAntiAlias = true
                    textAlign = Paint.Align.CENTER
                }, it)
            }
        }

        // View 2 独占动态实体（极客老张，SVIP 5 自适应缩小，超长昵称）
        val dynamic2 = SVGADynamicEntity().apply {
            avatarBoyBitmap?.let { setDynamicImage(it, src.avatarKey) }
            val cfg2 = SVGADynamicNickname.Config(
                baseTextSize = 28f,
                textColor = Color.rgb(0, 240, 255),
                badge = SVGADynamicNickname.BadgeConfig("SVIP 5", bgGradientStart = Color.rgb(0, 140, 255), bgGradientEnd = Color.rgb(140, 40, 255))
            )
            val bmp2 = SVGADynamicNickname.createBitmap(SampleI18n.t("全网极客老张超级长长长长昵称 🚀", "Alex the Developer With an Extraordinarily Long Nickname 🚀"), src.slotW, src.slotH, cfg2)
            setDynamicImage(bmp2, src.nickKey)
            src.msgKey?.let {
                setDynamicText(SampleI18n.t("送出 超级火箭 🚀", "Sent a rocket 🚀"), TextPaint().apply {
                    color = Color.WHITE
                    textSize = dp(12).toFloat()
                    isAntiAlias = true
                    textAlign = Paint.Align.CENTER
                }, it)
            }
        }

        if (src == SourceItem.HEARTBEAT) {
            // No nickname slots in this template. Compare independent heart replacements.
            dynamic1.clearDynamicObjects()
            dynamic2.clearDynamicObjects()
            heartThumbBitmap?.let { dynamic1.setDynamicImage(it, "heart") }
            heartFireBitmap?.let { dynamic2.setDynamicImage(it, "heart") }
        }
        var loaded = 0
        loadStatus.text = SampleI18n.t("正在加载双 View…", "Loading both views…")
        val onLoaded: (SvgaRequest) -> Unit = {
            loaded++
            if (loaded == 2) loadStatus.text = SampleI18n.t("两个 View 已加载", "Both views loaded")
        }
        val onError: (Throwable) -> Unit = { error ->
            loadStatus.text = SampleI18n.t("双 View 加载失败：", "Dual-view load failed: ") + (error.message ?: error.javaClass.simpleName)
        }
        dualView1.onLoaded = onLoaded
        dualView2.onLoaded = onLoaded
        dualView1.onLoadError = onError
        dualView2.onLoadError = onError
        dualView1.bind(loader, request, dynamic1)
        dualView2.bind(loader, request, dynamic2)
        hudStatus.text = SampleI18n.t("状态：双 View 正在播放 ${src.name}，各自持有独立动态实体", "Both views playing ${src.name} with independent dynamic entities")
        hudScale.text = if (src == SourceItem.HEARTBEAT)
            SampleI18n.t("View 1：点赞 · View 2：火焰", "View 1: Like · View 2: Fire")
        else SampleI18n.t("View 1：短昵称 · View 2：超长昵称", "View 1: Short nickname · View 2: Long nickname")
    }

    private fun onKeyClicked(key: String) {
        val msg = when (key) {
            "avatar", "99" -> SampleI18n.t("🎯 点击了动态头像！(key: $key)", "Avatar tapped (key: $key)")
            "nickname", "banner" -> SampleI18n.t("🎯 点击了动态昵称！(key: $key)", "Nickname tapped (key: $key)")
            "message" -> SampleI18n.t("🎯 点击了动态消息！(key: message)", "Gift message tapped (key: message)")
            "gift_icon", "qz", "01" -> SampleI18n.t("🎯 点击了礼物/皇冠！(key: $key)", "Gift or crown tapped (key: $key)")
            "flash" -> SampleI18n.t("🎯 点击了星光闪烁！(key: flash)", "Sparkles tapped (key: flash)")
            "heart" -> SampleI18n.t("🎯 点击了心跳图层！(key: heart)", "Heart tapped (key: heart)")
            else -> SampleI18n.t("🎯 点击了元素: $key", "Layer tapped: $key")
        }
        hudStatus.text = SampleI18n.t("交互响应: $msg", "Interaction: $msg")
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun updateHud() {
        if (currentSource == SourceItem.HEARTBEAT) {
            hudStatus.text = SampleI18n.t("素材: ${currentSource.name} | 模式: 纯图形心跳图层替换", "Asset: ${currentSource.name} | Mode: Heart layer replacement")
            hudScale.text = SampleI18n.t("点击中心心跳图层或上方按钮可实时替换为 👍 点赞、💰 金币、🔥 火焰", "Tap the heart or use the buttons to replace it with a like, coin or flame")
            return
        }

        val modeStr = when (currentNicknameMode) {
            NicknameMode.IMAGE_AUTO_SHRINK -> SampleI18n.t("图片承载自适应", "Auto-scaling image")
            NicknameMode.TEXT_PLAIN -> SampleI18n.t("原生单行文本", "Native single-line text")
            NicknameMode.TEXT_STATIC_LAYOUT -> SampleI18n.t("原生 StaticLayout", "Native StaticLayout")
        }
        hudStatus.text = SampleI18n.t("素材: ${currentSource.name} | 模式: $modeStr | 头像: $currentAvatarLabel", "Asset: ${currentSource.name} | Mode: $modeStr | Avatar: $currentAvatarLabel")

        val scalePct = (currentScaleRatio * 100).toInt()
        val scaleDesc = if (currentScaleRatio < 0.98f) SampleI18n.t("自适应缩小中 ($scalePct%) 🚀", "Auto-scaled ($scalePct%)") else SampleI18n.t("正常比例 ($scalePct%) ✨", "Normal scale ($scalePct%)")
        val alignStr = if (currentSource.msgKey != null) (if (isMessageCentered) SampleI18n.t(" | 副文案: 居中", " | Subtitle: Center") else SampleI18n.t(" | 副文案: 靠左", " | Subtitle: Left")) else ""
        hudScale.text = SampleI18n.t("缩放指标：$scaleDesc | 徽章: ${currentSvipOption.displayName}$alignStr", "Scale: $scaleDesc | Badge: ${currentSvipOption.displayName}$alignStr")
    }

    private fun initAvatarBitmaps() {
        val size = dp(110)
        avatarGirlBitmap = createCircularAvatar(SampleI18n.t("红", "A"), Color.rgb(255, 105, 180), Color.rgb(255, 220, 235), size)
        avatarBoyBitmap = createCircularAvatar(SampleI18n.t("张", "B"), Color.rgb(30, 144, 255), Color.rgb(220, 240, 255), size)
        avatarPetBitmap = createCircularAvatar("🐾", Color.rgb(255, 165, 0), Color.rgb(255, 245, 220), size)
        avatarVipBitmap = createCircularAvatar("👑", Color.rgb(138, 43, 226), Color.rgb(255, 215, 0), size)
        currentAvatarBitmap = avatarGirlBitmap
    }

    private fun initHeartBitmaps() {
        heartThumbBitmap = createEmojiBadge("👍", Color.rgb(30, 144, 255))
        heartCoinBitmap = createEmojiBadge("💰", Color.rgb(255, 193, 7))
        heartFireBitmap = createEmojiBadge("🔥", Color.rgb(255, 87, 34))
    }

    private fun createEmojiBadge(emoji: String, bgColor: Int): Bitmap {
        val size = dp(90)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        paint.color = bgColor
        canvas.drawCircle(size / 2f, size / 2f, size / 2f - dp(2), paint)

        paint.color = Color.WHITE
        paint.textSize = size * 0.52f
        paint.textAlign = Paint.Align.CENTER
        val fontMetrics = paint.fontMetrics
        val baseline = size / 2f - (fontMetrics.ascent + fontMetrics.descent) / 2f
        canvas.drawText(emoji, size / 2f, baseline, paint)

        return bmp
    }

    private fun createCircularAvatar(text: String, bgFill: Int, ringColor: Int, size: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        val radius = size / 2f
        // 外金环
        paint.color = ringColor
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(3).toFloat()
        canvas.drawCircle(radius, radius, radius - dp(2), paint)

        // 底色填充
        paint.style = Paint.Style.FILL
        paint.color = bgFill
        canvas.drawCircle(radius, radius, radius - dp(4), paint)

        // 文字/符号
        paint.color = Color.WHITE
        paint.textSize = size * 0.45f
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.DEFAULT_BOLD
        val fontMetrics = paint.fontMetrics
        val baseline = radius - (fontMetrics.top + fontMetrics.bottom) / 2f
        canvas.drawText(text, radius, baseline, paint)

        return bmp
    }

    private fun makeSectionTitle(title: String) = TextView(this).apply {
        text = title
        textSize = 14f
        setTextColor(DemoUi.accent)
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(12), 0, dp(6))
    }

    private fun makeCardBackground() = GradientDrawable().apply {
        setColor(Color.WHITE)
        setStroke(dp(1), Color.rgb(220, 228, 240))
        cornerRadius = dp(12).toFloat()
    }

    private fun makeInputBackground() = GradientDrawable().apply {
        setColor(Color.WHITE)
        setStroke(dp(1), Color.rgb(210, 220, 235))
        cornerRadius = dp(8).toFloat()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        singleView.clearRequest()
        dualView1.clearRequest()
        dualView2.clearRequest()
        loader.close()
        currentGeneratedNicknameBitmap?.recycle()
        currentGeneratedNicknameBitmap = null
        avatarGirlBitmap?.recycle()
        avatarBoyBitmap?.recycle()
        avatarPetBitmap?.recycle()
        avatarVipBitmap?.recycle()
        heartThumbBitmap?.recycle()
        heartCoinBitmap?.recycle()
        heartFireBitmap?.recycle()
        super.onDestroy()
    }
}
