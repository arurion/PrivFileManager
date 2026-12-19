// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.util

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import com.privfm.explorer.R

/**
 * ガラス効果のオン/オフ適用。
 *
 * レイアウト側で `android:tag="glass_chrome"` / `"glass_content"` を付けた面を、
 * 設定に応じて半透明のガラス背景と不透明等価色の背景へ切り替える。
 * 縮退時に消すのは「透け」だけで、光の線と見た目の色は変えない。
 */
object GlassTheme {

    fun apply(activity: Activity) {
        // ナビゲーションバーのアイコン明暗はAPI 27未満でテーマ属性が使えないため
        // ここで設定する(ライトでは濃色アイコン、ダークでは明色アイコン)
        val night = (activity.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        // システムバー調光(5.8.0): 自動はテーマ明暗で判定し、手動上書きも可能
        val lightBars = when (AppPreferences.systemBarMode) {
            SystemBarMode.AUTO -> !night
            SystemBarMode.DARK_ICONS -> true
            SystemBarMode.LIGHT_ICONS -> false
        }
        val controller = androidx.core.view.WindowCompat.getInsetsController(
            activity.window, activity.window.decorView
        )
        controller.isAppearanceLightStatusBars = lightBars
        controller.isAppearanceLightNavigationBars = lightBars
        val root = activity.findViewById<View>(android.R.id.content) ?: return
        applyTo(root, AppPreferences.glassEffect)
    }

    private fun applyTo(view: View, glass: Boolean) {
        when (view.tag as? String) {
            "glass_chrome" -> view.setBackgroundResource(
                if (glass) R.drawable.bg_chrome_glass else R.drawable.bg_chrome_opaque
            )
            "glass_content" -> view.setBackgroundResource(
                if (glass) R.drawable.bg_content else R.drawable.bg_content_opaque
            )
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyTo(view.getChildAt(i), glass)
            }
        }
    }
}
