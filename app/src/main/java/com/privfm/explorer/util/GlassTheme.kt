// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.privfm.explorer.R

/**
 * ガラス表現の適用(5.5.7で3択化、5.5.15でSKILL準拠へ調整)。
 *
 * レイアウト側で `android:tag="glass_chrome"` / `"glass_content"` /
 * `"glass_drawer"` を付けた面を、設定に応じて切り替える。
 * - ガラスなし: 不透明等価色。消すのは「透け」だけで色と光の線は変えない
 * - 軽量なガラス: 半透明+グラデーション+ハイライト(全API水準、既定)
 * - 高度なガラス: 枠は純ティント+縦光沢、ドロワー/パネル/ダイアログは
 *   開く瞬間の背後キャプチャをぼかし+彩度+縁屈折する。本体(一覧)は
 *   静かな半透明のままにして可読性とスクロール性能を守る
 */
object GlassTheme {

    fun apply(activity: Activity) {
        val night = (activity.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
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
        if (AppPreferences.glassMode == GlassMode.ADVANCED) {
            // ステータスバーとヘッダーの合成色を連続させ、別色の帯を出さない。
            // 高度ガラスのときだけ変え、軽量/なしの見た目は変えない
            activity.window.statusBarColor =
                if (night) 0xFF152E52.toInt() else 0xFFDCEEFF.toInt()
        }
        val root = activity.findViewById<View>(android.R.id.content) ?: return
        applyToView(root, AppPreferences.glassMode)
    }

    val advancedSupported: Boolean
        get() = true

    /**
     * 背後キャプチャ。オーバーレイ自身([exclude])を隠して[content]を
     * 半分の解像度で描く。ぼかし前提なので解像度は落としてよい。
     * 失敗したらnullを返し、面は不透明等価色へ縮退する。
     */
    fun captureBackdrop(content: View, exclude: View? = null): Bitmap? {
        if (content.width <= 0 || content.height <= 0) return null
        return try {
            val scale = GlassDrawable.BACKDROP_SCALE
            val bitmap = Bitmap.createBitmap(
                (content.width * scale).toInt().coerceAtLeast(1),
                (content.height * scale).toInt().coerceAtLeast(1),
                Bitmap.Config.ARGB_8888
            )
            val canvas = Canvas(bitmap)
            canvas.scale(scale, scale)
            val previousVisibility = exclude?.visibility
            if (exclude != null) exclude.visibility = View.INVISIBLE
            try {
                content.draw(canvas)
            } finally {
                if (exclude != null && previousVisibility != null) {
                    exclude.visibility = previousVisibility
                }
            }
            bitmap
        } catch (e: Exception) {
            null
        }
    }

    private fun activityOf(context: Context): Activity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return current as? Activity
    }

    private fun contentOf(context: Context): View? =
        activityOf(context)?.findViewById(android.R.id.content)

    /** 面の左上の、背後コンテンツ内座標(px)を求める */
    private fun originInContent(surface: View, content: View): Pair<Float, Float> {
        val surfaceLocation = IntArray(2)
        val contentLocation = IntArray(2)
        // ダイアログ/ボトムシートはActivityとは別ウィンドウなので、
        // getLocationInWindowでは原点が(0,0)付近になり背後像がずれる。
        // 画面座標同士の差で求める(5.5.17)
        surface.getLocationOnScreen(surfaceLocation)
        content.getLocationOnScreen(contentLocation)
        return (surfaceLocation[0] - contentLocation[0]).toFloat() to
            (surfaceLocation[1] - contentLocation[1]).toFloat()
    }

    /** ボトムシートの面へ高度ガラスを掛ける(静的な面だけ) */
    fun applyToDialogSurface(view: View) {
        if (AppPreferences.glassMode != GlassMode.ADVANCED) return
        val content = contentOf(view.context)
        val backdrop = content?.let { captureBackdrop(it) }
        val drawable = GlassDrawable(
            view.context, GlassDrawable.Variant.PANEL, backdrop = backdrop
        )
        view.background = drawable
        if (content != null && backdrop != null) {
            view.post {
                val (x, y) = originInContent(view, content)
                drawable.setBackdropOrigin(x, y)
            }
        }
        // 見出しと操作項目の短いラベルにハローを付ける
        applyOnGlassText(view)
    }

    /** ダイアログの面へ高度ガラスを掛ける */
    fun applyToDialog(dialog: android.app.Dialog) {
        if (AppPreferences.glassMode != GlassMode.ADVANCED) return
        val content = contentOf(dialog.context)
        val backdrop = content?.let { captureBackdrop(it) }
        val drawable = GlassDrawable(
            dialog.context, GlassDrawable.Variant.DIALOG, backdrop = backdrop
        )
        dialog.window?.setBackgroundDrawable(drawable)
        val decor = dialog.window?.decorView
        if (content != null && backdrop != null && decor != null) {
            decor.post {
                val (x, y) = originInContent(decor, content)
                drawable.setBackdropOrigin(x, y)
            }
        }
        // タイトルとボタン(短いラベル)にハローを付ける。本文には付けない
        decor?.findViewById<TextView>(android.R.id.title)?.let { applyCaptionGlow(it) }
        val alert = dialog as? android.app.AlertDialog
        if (alert != null) {
            for (which in intArrayOf(
                android.app.AlertDialog.BUTTON_POSITIVE,
                android.app.AlertDialog.BUTTON_NEGATIVE,
                android.app.AlertDialog.BUTTON_NEUTRAL
            )) {
                alert.getButton(which)?.let { applyCaptionGlow(it) }
            }
        }
    }

    /**
     * ガラス上の短い文字のハロー(SKILL 4-6、Gemini作HTMLプロトタイプの
     * --halo: 0 0 10px rgb(255 255 255/.92), 0 1px 2px rgb(255 255 255/.68)
     * をAndroidの1層シャドウで近似)。
     *
     * 線引きはプロトタイプの .on-glass-text と同じで、見出しだけでなく
     * ガラス上の短い文字全般(ドロワーの操作ラベル・セクション見出し・
     * メタ表示、パネルのラジオ/スイッチのラベル、シートの操作項目、
     * ダイアログのボタン)に付ける。長文の本文と一覧のデータ行には
     * 付けない。文字色は純黒を使わない深いネイビー(#0F172A)で、
     * ハローと合わせて背後像が透けてもコントラストを確保する。
     *
     * ダークは当初、暗色の影へ反転していたが、暗いガラス面では影が
     * 溶けて上限300%でも見えなかった(実機評価、5.5.20)。明色文字の
     * 周りに淡い氷青の光を敷く形へ改める。純白を強く敷くと文字の
     * 輪郭が膨らんで読めなくなるため、既定100%ではalpha約45%に
     * 留める控えめな光にし、強さはパラメータで変えられるままにする。
     */
    fun applyCaptionGlow(vararg views: TextView) {
        // ハローの強さは高度なガラスのパラメータ(5.5.16)。既定100%
        val haloScale = AppPreferences.glassParams.haloScale
        for (view in views) {
            if (haloScale <= 0f) {
                view.setShadowLayer(0f, 0f, 0f, 0)
                continue
            }
            val night = (view.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            val density = view.resources.displayMetrics.density
            view.setShadowLayer(
                captionGlowRadiusDp(haloScale) * density, 0f,
                // ライトは従来どおり僅かに下へ。ダークの光は文字中心に敷く
                if (night) 0f else 0.5f * density,
                captionGlowArgb(night, haloScale)
            )
        }
    }

    /** ハローの半径(dp)。ライト/ダーク共通で、既定100%で8dp */
    internal fun captionGlowRadiusDp(haloScale: Float): Float = 8f * haloScale

    /**
     * ハローの色(ARGB)。ライトは従来どおり白(alpha約85%)。
     * ダークは淡い氷青で、既定100%ではalpha約45%、300%でも
     * 約85%で頭打ちにして盛りすぎない。
     */
    internal fun captionGlowArgb(night: Boolean, haloScale: Float): Int {
        return if (night) {
            val alpha = (0x73 * haloScale).toInt().coerceIn(0, 0xD9)
            (alpha shl 24) or 0xCDE9FF
        } else {
            val alpha = (0xD9 * haloScale).toInt().coerceIn(0, 255)
            (alpha shl 24) or 0xFFFFFF
        }
    }

    /**
     * [root]配下のTextView全てへハローを付ける(高度ガラスのときだけ)。
     * ドロワーメニューのように動的に組み直される短いラベル群向け。
     * 長文本文を含む面には使わない。
     */
    fun applyOnGlassText(root: View) {
        if (AppPreferences.glassMode != GlassMode.ADVANCED) return
        if (root is TextView) applyCaptionGlow(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) applyOnGlassText(root.getChildAt(i))
        }
    }

    fun applyToView(view: View, mode: GlassMode) = applyToView(view, mode, inChrome = false)

    private fun applyToView(view: View, mode: GlassMode, inChrome: Boolean) {
        val chrome = inChrome || view.tag == "glass_chrome" || view.tag == "glass_drawer"
        if (chrome && view is TextView) {
            // 枠・ドロワー上の文字は短いラベル全般にハローを付ける
            // (タイトル、親パス、パンくず、モード表示、操作ラベル等)。
            // 一覧のデータ行はchrome配下ではないので付かない
            if (mode == GlassMode.ADVANCED) {
                applyCaptionGlow(view)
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
                when (mode) {
                    GlassMode.NONE -> R.drawable.bg_content_opaque
                    // 高度ガラスだけ本体を静かな半透明へ。軽量の見た目は変えない
                    GlassMode.ADVANCED -> R.drawable.bg_content_advanced
                    GlassMode.LIGHT -> R.drawable.bg_content
                }
            )
            // ドロワーヘッダーは親ドロワーのガラス面をそのまま使う。
            // 重ねて貼ると入れ子ガラスで濃度の継ぎ目ができる(SKILL 4-2)
            "glass_nav_header" -> if (mode == GlassMode.ADVANCED) {
                view.background = null
            } else {
                view.setBackgroundResource(R.drawable.bg_nav_header)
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
