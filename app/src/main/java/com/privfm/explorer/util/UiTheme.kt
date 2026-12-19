// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.util

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.util.TypedValue
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import com.privfm.explorer.R

/**
 * テーマ適用の入口。
 *
 * 既定の見た目を固定パレットで強制せず、ユーザーが選んだ
 * ライト/ダーク/システムと、テーマカラー(システムDynamic Color /
 * 固定色プリセット / カスタム色)を反映する。
 *
 * プリセット・カスタム色はDynamic Colorの種色としてMaterial3の
 * 色ロール一式を生成する。Dynamic Colorが使えない端末では
 * プリセット用テーマオーバーレイへ縮退する。
 */
object UiTheme {

    /** setContentViewより前に呼ぶこと */
    fun apply(activity: Activity) {
        AppCompatDelegate.setDefaultNightMode(
            when (AppPreferences.themeMode) {
                ThemeMode.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                ThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                ThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
            }
        )
        when (AppPreferences.colorSource) {
            ColorSource.SYSTEM_DYNAMIC ->
                DynamicColors.applyToActivityIfAvailable(activity)
            ColorSource.PRESET, ColorSource.CUSTOM -> {
                if (DynamicColors.isDynamicColorAvailable()) {
                    DynamicColors.applyToActivityIfAvailable(
                        activity,
                        DynamicColorsOptions.Builder()
                            .setContentBasedSource(AppPreferences.accentColor)
                            .build()
                    )
                } else {
                    activity.theme.applyStyle(overlayFor(AppPreferences.accentPreset), true)
                }
            }
        }
    }

    private fun overlayFor(preset: AccentPreset): Int = when (preset) {
        AccentPreset.BLUE -> R.style.ThemeOverlay_PrivFm_Blue
        AccentPreset.TEAL -> R.style.ThemeOverlay_PrivFm_Teal
        AccentPreset.GREEN -> R.style.ThemeOverlay_PrivFm_Green
        AccentPreset.ORANGE -> R.style.ThemeOverlay_PrivFm_Orange
        AccentPreset.RED -> R.style.ThemeOverlay_PrivFm_Red
        AccentPreset.PURPLE -> R.style.ThemeOverlay_PrivFm_Purple
        AccentPreset.PINK -> R.style.ThemeOverlay_PrivFm_Pink
        AccentPreset.GRAY -> R.style.ThemeOverlay_PrivFm_Gray
    }

    fun isNight(activity: Activity): Boolean =
        (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    /** テーマ属性の色を解決する */
    fun themeColor(activity: android.content.Context, attr: Int): Int {
        val value = TypedValue()
        return if (activity.theme.resolveAttribute(attr, value, true)) {
            if (value.resourceId != 0) activity.getColor(value.resourceId) else value.data
        } else {
            Color.TRANSPARENT
        }
    }
}
