// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.StringRes
import java.util.Locale

/**
 * Lightweight bilingual (Chinese / English) helper backed by
 * standard `res/values/strings.xml` and `res/values-zh/strings.xml`.
 * Defaults to the device locale and supports instant in-app switching.
 */
object SampleI18n {
    private const val PREFS = "svga_sample_prefs"
    private const val KEY_LANG = "lang"

    @Volatile
    var isZh: Boolean = Locale.getDefault().language.equals("zh", ignoreCase = true)
        private set

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_LANG, null)
        isZh = when (saved) {
            "zh" -> true
            "en" -> false
            else -> Locale.getDefault().language.equals("zh", ignoreCase = true)
        }
    }

    fun toggle(context: Context): Boolean {
        val next = !isZh
        setChinese(context, next)
        return next
    }

    fun setChinese(context: Context, zh: Boolean) {
        isZh = zh
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LANG, if (zh) "zh" else "en")
            .apply()
    }

    fun localizedContext(context: Context): Context {
        val locale = if (isZh) Locale.SIMPLIFIED_CHINESE else Locale.ENGLISH
        val config = Configuration(context.resources.configuration).apply {
            setLocale(locale)
        }
        return context.createConfigurationContext(config)
    }

    fun str(context: Context, @StringRes resId: Int): String =
        localizedContext(context).getString(resId)

    fun t(zh: String, en: String): String = if (isZh) zh else en

    /** Stored/raw exception details may have been generated in another locale.
     * Preserve the original in benchmark JSON and give the English UI an explicit fallback. */
    fun details(message: String): String = if (!isZh && message.any { it in '\u3400'..'\u9fff' })
        "See the original error in the exported report"
    else message.ifBlank { t("未知错误", "Unknown error") }
}
