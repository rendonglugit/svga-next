// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import kotlin.math.roundToInt

/** Shared, restrained light workbench styling. Preview surfaces remain independent. */
internal object DemoUi {
    val surface = Color.rgb(246, 248, 250)
    val ink = Color.rgb(30, 41, 54)
    val secondary = Color.rgb(72, 87, 103)
    val accent = Color.rgb(0, 99, 92)
    val outline = Color.rgb(205, 215, 223)
    val selected = Color.rgb(0, 99, 92)
    val officialSelected = Color.rgb(31, 91, 143)

    fun isHttpUrl(value: String): Boolean = runCatching {
        val uri = java.net.URI(value)
        uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank()
    }.getOrDefault(false)

    fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density).roundToInt()

    fun card(context: Context, fill: Int = Color.WHITE, stroke: Int = outline, radius: Int = 12) =
        GradientDrawable().apply {
            setColor(fill)
            setStroke(dp(context, 1), stroke)
            cornerRadius = dp(context, radius).toFloat()
        }

    fun styleButton(button: Button, active: Boolean = false, fill: Int = selected) {
        val color = if (active) fill else Color.WHITE
        val textColor = if (active) Color.WHITE else ink
        button.backgroundTintList = null
        button.background = RippleDrawable(
            ColorStateList.valueOf(Color.argb(36, 0, 99, 92)),
            card(button.context, color, if (active) color else outline, 8), null
        )
        button.setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(Color.rgb(116, 128, 141), textColor)
        ))
        button.isAllCaps = false
        button.minHeight = dp(button.context, 48)
        button.minimumHeight = dp(button.context, 48)
        button.minWidth = 0
        button.minimumWidth = 0
        button.setPadding(dp(button.context, 10), dp(button.context, 8), dp(button.context, 10), dp(button.context, 8))
        button.textSize = maxOf(13f, button.textSize / button.resources.displayMetrics.scaledDensity)
        button.isSelected = active
    }

    /** Standardize controls without touching demo animation sizing or Profiler measurement code. */
    fun polish(root: View, dark: Boolean = false) {
        if (root is Button && root !is CheckBox) {
            styleButton(root)
            // Fullscreen overlays sit on an intentionally dark artboard.
            if (dark) styleButton(root, active = true, fill = Color.rgb(54, 66, 79))
        } else if (root is CheckBox || root is Spinner || root is EditText) {
            root.minimumHeight = dp(root.context, 48)
        }
        if (root is TextView && root !is Button && root !is EditText) {
            val sp = root.textSize / root.resources.displayMetrics.scaledDensity
            if (sp < 13f) root.textSize = 13f
            if (sp >= 20f) root.setTypeface(root.typeface, Typeface.BOLD)
        }
        if (root is LinearLayout) {
            val controls = (0 until root.childCount).map(root::getChildAt)
            controls.forEachIndexed { index, child ->
                val params = child.layoutParams as? LinearLayout.LayoutParams
                if (params != null && (child is Button || child is Spinner || child is CheckBox || child is EditText)) {
                    params.height = if (params.height > 0) ViewGroup.LayoutParams.WRAP_CONTENT else params.height
                    if (root.orientation == LinearLayout.HORIZONTAL && index > 0) params.marginStart = dp(root.context, 6)
                    if (root.orientation == LinearLayout.VERTICAL) params.bottomMargin = maxOf(params.bottomMargin, dp(root.context, 6))
                    child.layoutParams = params
                }
            }
        }
        if (root is ViewGroup) for (index in 0 until root.childCount) polish(root.getChildAt(index), dark)
    }

    fun language(activity: Activity) = Button(activity).apply {
        text = SampleI18n.t("EN", "中文")
        contentDescription = SampleI18n.t("切换到英语", "Switch to Chinese")
        setOnClickListener {
            SampleI18n.toggle(activity)
            activity.recreate()
        }
    }

    fun navigation(activity: Activity) = LinearLayout(activity).apply {
        gravity = android.view.Gravity.CENTER_VERTICAL
        addView(back(activity), LinearLayout.LayoutParams(0, -2, 1f))
        addView(language(activity), LinearLayout.LayoutParams(-2, -2))
    }

    fun back(activity: Activity) = Button(activity).apply {
        text = SampleI18n.t("‹ 工作台", "‹ Workbench")
        contentDescription = SampleI18n.t("返回工作台", "Back to workbench")
        setOnClickListener { activity.finish() }
    }

    fun heading(context: Context, title: String) = TextView(context).apply {
        text = title
        textSize = 16f
        setTextColor(accent)
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(context, 16), 0, dp(context, 8))
    }

    fun status(text: TextView) {
        text.setTextColor(secondary)
        text.textSize = 14f
        text.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        text.background = card(text.context, Color.rgb(234, 243, 242), radius = 8)
        text.setPadding(dp(text.context, 12), dp(text.context, 10), dp(text.context, 12), dp(text.context, 10))
    }
}
