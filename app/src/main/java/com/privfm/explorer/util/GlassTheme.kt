// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.util

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.privfm.explorer.R

/**
 * ガラス表現の適用(5.5.7で3択化)。
 *
 * レイアウト側で `android:tag="glass_chrome"` / `"glass_content"` /
 * `"glass_drawer"` を付けた面を、設定に応じて切り替える。
 * - ガラスなし: 不透明等価色。消すのは「透け」だけで色と光の線は変えない
 * - 軽量なガラス: 半透明+グラデーション+ハイライト(全API水準、既定)
 * - 高度なガラス: 枠とドロワーにだけAGSL/RenderEffectの面を使う。
 *   本体(一覧の背後)は軽量のままにして可読性とスクロール性能を守る。
 *   API 31未満ではOpenGLオフスクリーン描画(背後のぼかしなし)を使う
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
        applyToView(root, AppPreferences.glassMode)
    }

    /**
     * 高度なガラスがこの端末で使えるか。
     * API 33+ AGSL、31〜32 RenderEffect、それ未満はOpenGLオフスクリーン。
     * 描画に失敗した面だけ軽量へ縮退するので、常時true。
     */
    val advancedSupported: Boolean
        get() = true

    /** ボトムシートの面へ高度ガラスを掛ける(静的な面だけ) */
    fun applyToDialogSurface(view: View) {
        if (AppPreferences.glassMode == GlassMode.ADVANCED) {
            view.background = GlassDrawable(view.context, GlassDrawable.Variant.PANEL)
            applyTextGlow(view)
        }
    }

    /** ダイアログの面へ高度ガラスを掛ける(5.5.12。素の白いダイアログにしない) */
    fun applyToDialog(dialog: android.app.Dialog) {
        if (AppPreferences.glassMode == GlassMode.ADVANCED) {
            dialog.window?.setBackgroundDrawable(
                GlassDrawable(dialog.context, GlassDrawable.Variant.DIALOG)
            )
            dialog.window?.decorView?.let { applyTextGlow(it) }
        }
    }

    /**
     * ガラスの上の文字へグロー(可読性の死守)。
     * 透け感を残す代わりに、文字の背後に柔らかい光彩を敷く。
     * ライトでは白、ダークでは暗色の影へ反転する。
     */
    fun applyTextGlow(view: View) {
        if (view is TextView) {
            val night = (view.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            val density = view.resources.displayMetrics.density
            view.setShadowLayer(
                8f * density, 0f, 0f,
                if (night) 0xB3000000.toInt() else 0xE6FFFFFF.toInt()
            )
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) applyTextGlow(view.getChildAt(i))
        }
    }

    fun applyToView(view: View, mode: GlassMode) = applyToView(view, mode, inChrome = false)

    private fun applyToView(view: View, mode: GlassMode, inChrome: Boolean) {
        val chrome = inChrome || view.tag == "glass_chrome" || view.tag == "glass_drawer"
        // キャプション文字のグロー(Aeroのタイトル文字): 高度ガラスの
        // 枠の上に直接置く短い文字だけに、柔らかい白い光彩を敷く。
        // ダークでは暗色の影へ反転して輪郭の滲みを防ぐ
        if (chrome && view is TextView) {
            if (mode == GlassMode.ADVANCED) {
                val night = (view.resources.configuration.uiMode and
                    android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                    android.content.res.Configuration.UI_MODE_NIGHT_YES
                val density = view.resources.displayMetrics.density
                view.setShadowLayer(
                    10f * density, 0f, 0f,
                    if (night) 0xCC000000.toInt() else 0xE6FFFFFF.toInt()
                )
            } else {
                view.setShadowLayer(0f, 0f, 0f, 0)
            }
        }
        when (view.tag as? String) {
            "glass_chrome" -> when {
                mode == GlassMode.NONE ->
                    view.setBackgroundResource(R.drawable.bg_chrome_opaque)
                mode == GlassMode.ADVANCED && advancedSupported ->
                    view.background = GlassDrawable(view.context, GlassDrawable.Variant.CHROME)
                else -> view.setBackgroundResource(R.drawable.bg_chrome_glass)
            }
            "glass_content" -> view.setBackgroundResource(
                if (mode == GlassMode.NONE) R.drawable.bg_content_opaque
                else R.drawable.bg_content
            )
            // ドロワーヘッダーは高度ガラスのときだけ面を差し替える
            // (なし/軽量の見た目は変えない)
            "glass_nav_header" -> if (mode == GlassMode.ADVANCED && advancedSupported) {
                view.background = GlassDrawable(view.context, GlassDrawable.Variant.DRAWER)
            }
            "glass_drawer" -> when {
                mode == GlassMode.ADVANCED && advancedSupported ->
                    view.background = GlassDrawable(view.context, GlassDrawable.Variant.DRAWER)
                else -> view.setBackgroundResource(R.drawable.bg_drawer_glass)
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyToView(view.getChildAt(i), mode, chrome)
            }
        }
    }
}
