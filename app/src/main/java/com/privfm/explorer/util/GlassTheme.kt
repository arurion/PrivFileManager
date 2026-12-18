// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.util

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import com.google.android.material.R as MaterialR
import com.privfm.explorer.R

/**
 * 枠(クローム)と本体の面の適用。
 *
 * 既定は実用寄りの不透明なMaterial面で、色はテーマ(システムDynamic Color /
 * プリセット / カスタム)から取る。ガラス効果は任意の見た目として残し、
 * オン時のみ半透明面へ切り替えてアクセント色で薄く染める。
 */
object GlassTheme {

    fun apply(activity: Activity) {
        // システムバー調光: 自動は背景輝度(テーマ明暗)で判定し、手動上書きも可能
        val lightBars = when (AppPreferences.systemBarMode) {
            SystemBarMode.AUTO -> !UiTheme.isNight(activity)
            SystemBarMode.DARK_ICONS -> true
            SystemBarMode.LIGHT_ICONS -> false
        }
        val controller = androidx.core.view.WindowCompat.getInsetsController(
            activity.window, activity.window.decorView
        )
        controller.isAppearanceLightStatusBars = lightBars
        controller.isAppearanceLightNavigationBars = lightBars
        val root = activity.findViewById<View>(android.R.id.content) ?: return
        applyTo(activity, root, AppPreferences.glassEffect)
    }

    private fun applyTo(activity: Activity, view: View, glass: Boolean) {
        when (view.tag as? String) {
            "glass_chrome" -> {
                if (glass) {
                    view.setBackgroundResource(R.drawable.bg_chrome_glass)
                    view.backgroundTintList = ColorStateList.valueOf(
                        withAlpha(
                            UiTheme.themeColor(activity, androidx.appcompat.R.attr.colorPrimary),
                            0x66
                        )
                    )
                } else {
                    view.backgroundTintList = null
                    view.setBackgroundColor(
                        UiTheme.themeColor(activity, MaterialR.attr.colorSurfaceContainer)
                    )
                }
            }
            "glass_content" -> {
                if (glass) {
                    view.setBackgroundResource(R.drawable.bg_content)
                    view.backgroundTintList = null
                } else {
                    view.backgroundTintList = null
                    view.setBackgroundColor(
                        UiTheme.themeColor(activity, MaterialR.attr.colorSurface)
                    )
                }
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyTo(activity, view.getChildAt(i), glass)
            }
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
}
