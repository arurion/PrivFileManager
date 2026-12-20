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
        // タイトル・ボタン・カスタム内容の短いラベル・選択肢に
        // ハローを付ける。本文(message)と入力欄には付けない。
        // 選択肢のViewは表示後に作られるためpostでも拾う(5.5.23)
        if (decor != null) {
            applyOnGlassText(decor)
            decor.post { applyOnGlassText(decor) }
        }
    }

    /**
     * ガラス上の短い文字のハロー(SKILL 4-6)。
     *
     * SKILLの規定は「グローは文字の輪郭の外側に広がる」ことで、
     * 例は2層のtext-shadow(0 0 10px rgb(255 255 255/.90),
     * 0 1px 2px rgb(255 255 255/.65))。AndroidのsetShadowLayerは
     * 1層しか持てないため、半径を抑えた1層で近似する。
     *
     * 5.5.20までは半径8dp(300%で24dp)+alpha約85%で、隣の文字同士の
     * 影が融合し、さらにTextViewの境界でクリップされて要素の矩形に
     * 沿う帯状の光になっていた(実機拡大で指摘)。文字周辺だけが
     * 光るよう、(1)半径の伸びを平方根で抑え、(2)祖先のクリップを
     * 限定的に外して影がView境界で切れないようにする。
     *
     * 色は白いグローで統一する。深いネイビーの文字には
     * 可読性のための白い光、白い文字(ダーク)にも白い光を
     * 敷き、文字周辺だけ不透明度が上がったように見せる
     * (5.5.22、ダークも白グローがよいという評価を受けて。
     * SKILL 4-6のダーク例外=暗色シャドウ反転は採らない)。
     * 白文字では輪郭が膨らみやすいため、明色文字側のalphaは
     * 暗色文字側より一段抑える。
     *
     * 5.5.22では半径5dp・alpha.92としたが、広く薄い光が
     * モヤモヤして文字際の不透明度が足りないと評価された。
     * CSSの2層は、10px/.92の広い層に2px/.68の濃い芯が重なり、
     * 文字際ではほぼ不透明になる。1層近似では半径を絞る代わり
     * alphaを上限まで上げ、芯の濃さを確保する(5.5.23)。
     * 半径を絞る分、帯化も遠ざかる。
     *
     * 5.5.23はライト/ダーク共通の半径3.2dp・alphaほぼ上限で、
     * 「ダークはモヤモヤしすぎ、ライトは薄すぎ」と評価された。
     * 白文字+白グロー(ダーク)は同じ色同士で輪郭が膨らんで
     * 滲むため半径とalphaを絞り、濃色文字+白グロー(ライト)は
     * 淡い面に溶けるためalpha上限のまま半径を広げて白い芯の
     * 面積を確保する。文字色で別々のパラメータを持つ(5.5.24)。
     *
     * 線引きは、見出しだけでなくガラス上の短い文字全般(ドロワーの
     * 操作ラベル・セクション見出し・メタ表示、パネルのラジオ/
     * スイッチのラベル、シートの操作項目、ダイアログのボタン)に
     * 付ける。長文の本文と一覧のデータ行には付けない。
     */
    fun applyCaptionGlow(vararg views: TextView) {
        // ハローの強さは高度なガラスのパラメータ(5.5.16)。既定100%
        val haloScale = AppPreferences.glassParams.haloScale
        for (view in views) {
            if (haloScale <= 0f) {
                view.setShadowLayer(0f, 0f, 0f, 0)
                view.invalidate()
                continue
            }
            val density = view.resources.displayMetrics.density
            val lightText = isLightTextColor(view.currentTextColor)
            view.setShadowLayer(
                captionGlowRadiusDp(lightText, haloScale) * density, 0f,
                // SKILL例の第2層(0 1px 2px)に寄せ、僅かに下へずらす。
                // 明色文字(ダーク)は下への滲みがモヤつきになるため0
                if (lightText) 0f else 0.5f * density,
                captionGlowArgb(lightText, haloScale)
            )
            unclipGlowAncestors(view)
            view.invalidate()
        }
    }

    /**
     * 影がTextViewの境界で切れて矩形の帯にならないよう、祖先の
     * クリップを外す。ただしスクロール・リスト・ドロワーのような
     * 「中身を切り取ること自体が役割」のコンテナでは止める
     * (スクロール中の項目がビューポート外へ描かれるのを防ぐ)。
     * 外すのは最大3階層までで、グローのはみ出し分だけに効かせる。
     */
    private fun unclipGlowAncestors(view: View) {
        var parent = view.parent
        var levels = 0
        while (parent is ViewGroup && levels < 3) {
            if (parent is android.widget.AbsListView ||
                parent is android.widget.ScrollView ||
                parent is android.widget.HorizontalScrollView ||
                parent is androidx.recyclerview.widget.RecyclerView ||
                parent is androidx.core.widget.NestedScrollView ||
                parent is androidx.drawerlayout.widget.DrawerLayout
            ) break
            parent.clipChildren = false
            parent.clipToPadding = false
            parent = parent.parent
            levels++
        }
    }

    /**
     * ハローの半径(dp)。文字色で別々に持つ(5.5.24)。
     * 明色文字(ダーク)は白文字+白グローで輪郭が膨らむため、
     * 既定100%で1.7dp・上限300%でも3.0dpに絞って滲みを抑える。
     * 暗色文字(ライト)は淡い面に白い芯が溶けて薄く見えるため、
     * 既定100%で5.2dp・上限8.5dpまで広げ、不透明な芯の面積で
     * 読ませる。伸びはどちらも平方根で抑える。
     */
    internal fun captionGlowRadiusDp(lightText: Boolean, haloScale: Float): Float {
        val base = if (lightText) 1.7f else 5.2f
        val cap = if (lightText) 3.0f else 8.5f
        return (base * kotlin.math.sqrt(haloScale.coerceAtLeast(0f))).coerceAtMost(cap)
    }

    /** 文字色が明色(白系)かどうか。知覚輝度で判定する */
    internal fun isLightTextColor(argb: Int): Boolean {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return (0.299f * r + 0.587f * g + 0.114f * b) / 255f > 0.55f
    }

    /**
     * ハローの色(ARGB)。文字色によらず白いグローだが、
     * alphaは文字色で別々に持つ(5.5.24)。
     * 暗色文字(ライト)はCSS 2層の文字際の不透明度を確保する
     * ため既定100%で1.00のまま、半径の広さで濃く見せる。
     * 明色文字(ダーク)は白同士で輪郭が膨らんでモヤつくため、
     * 既定100%で.55・上限.80まで下げ、半径の絞りと合わせて
     * 文字の形を保つ(5.5.23の.95+半径3.2dpはモヤモヤしすぎ、
     * 共通半径3.2dpのライトは薄すぎと評価された)。
     * 強さは平方根で伸ばし、上限で頭打ちにする。
     */
    internal fun captionGlowArgb(lightText: Boolean, haloScale: Float): Int {
        val base = if (lightText) 0x8C else 0xFF
        val cap = if (lightText) 0xCC else 0xFF
        val alpha = (base * kotlin.math.sqrt(haloScale.coerceAtLeast(0f)))
            .toInt().coerceIn(0, cap)
        return (alpha shl 24) or 0xFFFFFF
    }

    /**
     * [root]配下のTextView全てへハローを付ける(高度ガラスのときだけ)。
     * ドロワーメニューのように動的に組み直される短いラベル群向け。
     * 入力欄(EditText)とダイアログ本文(message)、tag="no_glow"の
     * 長文注記には付けない(5.5.23)。
     */
    fun applyOnGlassText(root: View) {
        if (AppPreferences.glassMode != GlassMode.ADVANCED) return
        if (root is TextView && root !is android.widget.EditText &&
            root.id != android.R.id.message && root.tag != "no_glow"
        ) {
            applyCaptionGlow(root)
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) applyOnGlassText(root.getChildAt(i))
        }
    }

    fun applyToView(view: View, mode: GlassMode) =
        applyToView(view, mode, inChrome = false, inGlow = false)

    private fun applyToView(
        view: View, mode: GlassMode, inChrome: Boolean, inGlow: Boolean
    ) {
        val chrome = inChrome || view.tag == "glass_chrome" || view.tag == "glass_drawer"
        // glass_glow: 背景は変えず、配下の短い文字にだけハローを付ける
        // (読み込み表示・空状態・前へ/次へ等。5.5.23)
        val glow = inGlow || view.tag == "glass_glow"
        if ((chrome || glow) && view is TextView &&
            view !is android.widget.EditText && view.tag != "no_glow"
        ) {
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
                applyToView(view.getChildAt(i), mode, chrome, glow)
            }
        }
    }
}
