// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import java.lang.ref.WeakReference
import java.util.WeakHashMap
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
        val palette = AccentPalette.current(activity)
        if (AppPreferences.glassMode == GlassMode.ADVANCED) {
            // ステータスバーとヘッダーの合成色を連続させ、別色の帯を出さない。
            // 高度ガラスのときだけ変え、軽量/なしの見た目は変えない
            activity.window.statusBarColor = palette.statusBar
        } else if (!palette.isDefault) {
            activity.window.statusBarColor = palette.chromeOpaque
        }
        if (!palette.isDefault) {
            activity.window.navigationBarColor = palette.bgMid
            activity.window.setBackgroundDrawable(
                environmentDrawable(activity, AppPreferences.glassMode == GlassMode.ADVANCED)
            )
        }
        val root = activity.findViewById<View>(android.R.id.content) ?: return
        applyToView(root, AppPreferences.glassMode)
        applyAccentToView(root)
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
        applyAccentToView(view)
        // ドラッグハンドルは面の外(親側)にあるので親も走査する
        (view.parent as? View)?.let { applyAccentToView(it) }
        view.post { applyAccentToView(view); (view.parent as? View)?.let { applyAccentToView(it) } }
        if (AppPreferences.glassMode != GlassMode.ADVANCED) {
            val palette = AccentPalette.current(view.context)
            if (!palette.isDefault) view.background = sheetDrawable(view.context)
            return
        }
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

    /** ダイアログ/シートのシステムバー色をテーマカラーへ寄せる */
    fun applyAccentToWindow(dialog: android.app.Dialog) {
        val palette = AccentPalette.current(dialog.context)
        if (palette.isDefault) return
        dialog.window?.statusBarColor = palette.statusBar
        dialog.window?.navigationBarColor = palette.statusBar
    }

    /** ダイアログの面へ高度ガラスを掛ける */
    fun applyToDialog(dialog: android.app.Dialog) {
        applyAccentToWindow(dialog)
        dialog.window?.decorView?.let { decor ->
            applyAccentToView(decor)
            decor.post { applyAccentToView(decor) }
        }
        if (AppPreferences.glassMode != GlassMode.ADVANCED) {
            val palette = AccentPalette.current(dialog.context)
            if (!palette.isDefault) {
                dialog.window?.setBackgroundDrawable(panelDrawable(dialog.context))
            }
            return
        }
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
     * 0 1px 2px rgb(255 255 255/.65))。Gem.txtのHTMLも
     * --halo: 0 0 10px rgb(255 255 255 / 0.92),
     * 0 1px 2px rgb(255 255 255 / 0.68) と濃い。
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
     * 明色文字(ダーク)はsetShadowLayer 1層で足りるが、暗色文字
     * (ライト)は淡い青い面に白い影が溶けて、半径5.2dp・alpha上限
     * でも実機でほぼ見えなかった(5.5.24「ライトのグローが
     * 足りなさすぎます」)。影は字形をぼかしたもので、半径を
     * 広げるほど細い画線のエネルギーが拡散してピークalphaが
     * 下がるため、1層では「広くて濃い」が作れない。CSSの2層が
     * 効くのは重ね描きで文字際の不透明度を積み上げるからで、
     * ライト側も同じく、字形をぼかした白を複数回重ねた
     * ビットマップをオーバーレイに敷く(5.5.25)。字形の内側は
     * DST_OUTで抜くので、文字そのものは白くならない。
     * 背景・リップル・選択状態には触れない。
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
                removeHaloOverlay(view)
                view.invalidate()
                continue
            }
            val density = view.resources.displayMetrics.density
            val lightText = isLightTextColor(view.currentTextColor)
            if (lightText) {
                // ダークは現状維持。白文字+白グローは輪郭が膨らむため
                // 半径とalphaを絞った1層の影で足りる
                removeHaloOverlay(view)
                view.setShadowLayer(
                    captionGlowRadiusDp(lightText, haloScale) * density, 0f, 0f,
                    captionGlowArgb(lightText, haloScale)
                )
            } else {
                // ライトは重ね描きハロー。影は使わない(二重に滲ませない)
                view.setShadowLayer(0f, 0f, 0f, 0)
                installHaloOverlay(view, haloScale)
            }
            unclipGlowAncestors(view)
            view.invalidate()
        }
    }

    /** ライト側ハローのオーバーレイ。Viewごとに1つだけ持つ */
    private val haloOverlays = WeakHashMap<TextView, HaloDrawable>()

    private fun installHaloOverlay(view: TextView, haloScale: Float) {
        val density = view.resources.displayMetrics.density
        val radiusPx = captionGlowRadiusDp(false, haloScale) * density
        val passes = captionGlowPasses(haloScale)
        val existing = haloOverlays[view]
        if (existing != null) {
            existing.update(radiusPx, passes)
            return
        }
        val drawable = HaloDrawable(view, radiusPx, passes)
        // boundsが空だとオーバーレイ描画がクリップされて見えない
        drawable.setBounds(0, 0, view.width, view.height)
        haloOverlays[view] = drawable
        view.overlay.add(drawable)
    }

    private fun removeHaloOverlay(view: TextView) {
        haloOverlays.remove(view)?.let { view.overlay.remove(it) }
    }

    /**
     * 字形をぼかした白を重ね描きしたハロー(ライト側専用、5.5.25)。
     *
     * ビットマップは描画時に、文字・サイズ・文字色・パラメータが
     * 前回と違うときだけ作り直す。タイトルやパス表示のように
     * 文字が差し替わるViewでも、古い字形の光が残らない。
     * 字形の内側はDST_OUTで抜き、光は輪郭の外側だけに残す。
     */
    private class HaloDrawable(
        view: TextView,
        private var radiusPx: Float,
        private var passes: Int
    ) : Drawable() {
        private val viewRef = WeakReference(view)
        private var bitmap: Bitmap? = null
        private var margin = 0
        private var cacheKey: Int = 0
        private var hasCache = false

        fun update(radiusPx: Float, passes: Int) {
            if (this.radiusPx == radiusPx && this.passes == passes) return
            this.radiusPx = radiusPx
            this.passes = passes
            hasCache = false
        }

        override fun draw(canvas: Canvas) {
            val view = viewRef.get() ?: return
            val layout = view.layout ?: return
            if (view.width <= 0 || view.height <= 0 || radiusPx <= 0f) return
            if (bounds.width() != view.width || bounds.height() != view.height) {
                setBounds(0, 0, view.width, view.height)
            }
            val key = cacheKeyOf(view)
            if (!hasCache || key != cacheKey) {
                bitmap?.recycle()
                bitmap = render(view, layout)
                cacheKey = key
                hasCache = true
            }
            bitmap?.let { canvas.drawBitmap(it, -margin.toFloat(), -margin.toFloat(), null) }
        }

        private fun cacheKeyOf(view: TextView): Int {
            var key = view.text?.toString().hashCode()
            key = 31 * key + view.width
            key = 31 * key + view.height
            key = 31 * key + view.currentTextColor
            key = 31 * key + view.totalPaddingLeft
            key = 31 * key + view.totalPaddingTop
            key = 31 * key + radiusPx.toBits()
            key = 31 * key + passes
            return key
        }

        private fun render(view: TextView, layout: android.text.Layout): Bitmap? {
            margin = (radiusPx * 2.5f).toInt() + 2
            val width = view.width + margin * 2
            val height = view.height + margin * 2
            if (width <= 0 || height <= 0) return null
            val bitmap = try {
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            } catch (e: Exception) {
                return null
            }
            val canvas = Canvas(bitmap)
            // TextViewの描画位置に合わせる(複合ドロワブルの分も含む)
            var dy = view.totalPaddingTop
            val vspace = view.height - view.totalPaddingTop - view.totalPaddingBottom
            if (layout.height < vspace) {
                when (view.gravity and Gravity.VERTICAL_GRAVITY_MASK) {
                    Gravity.BOTTOM -> dy += vspace - layout.height
                    Gravity.CENTER_VERTICAL -> dy += (vspace - layout.height) / 2
                }
            }
            canvas.translate(
                (margin + view.totalPaddingLeft).toFloat(),
                (margin + dy).toFloat()
            )
            // 無効項目など文字色のalphaが低いときはハローも薄くする
            val textAlpha = (view.currentTextColor ushr 24) and 0xFF
            val passAlpha = (HALO_PASS_ALPHA * textAlpha / 255f).toInt()
            // Layout.draw(canvas, highlight, paint, offset) の paint は
            // ハイライト用で、字形は Layout が持つ TextPaint
            // (= view.paint) で描かれる。別Paintを渡しても字形には
            // 効かず、暗色文字をそのまま重ねて最後に抜くため
            // ハローが空になる。描画の間だけ view.paint を差し替えて
            // 必ず戻す(UIスレッド上の同期描画なので安全)。
            // ライト側は影を0にしているため影の復元は不要。
            val paint = view.paint
            val savedColor = paint.color
            val savedMask = paint.maskFilter
            val savedXfer = paint.xfermode
            val savedStyle = paint.style
            try {
                paint.color = 0xFFFFFF
                paint.alpha = passAlpha
                paint.style = Paint.Style.FILL
                paint.clearShadowLayer()
                paint.maskFilter =
                    BlurMaskFilter(radiusPx, BlurMaskFilter.Blur.NORMAL)
                paint.xfermode = null
                repeat(passes) { layout.draw(canvas) }
                // 字形の内側を抜く。光は輪郭の外側だけに残る
                paint.color = 0xFF000000.toInt()
                paint.alpha = 255
                paint.maskFilter = null
                paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
                layout.draw(canvas)
            } finally {
                paint.color = savedColor
                paint.maskFilter = savedMask
                paint.xfermode = savedXfer
                paint.style = savedStyle
            }
            return bitmap
        }

        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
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
     * ハローの半径(dp)。文字色で別々に持つ。
     * 明色文字(ダーク)は白文字+白グローで輪郭が膨らむため、
     * 既定100%で1.7dp・上限300%でも3.0dpに絞って滲みを抑える
     * (5.5.24のまま)。
     * 暗色文字(ライト)は重ね描きハローのぼかし半径で、
     * 既定100%で3.0dp・上限300%で5.2dp。1層の影と違い
     * 重ね描きで文字際の不透明度を確保するので、半径を
     * 広げても薄まって消えることはない(5.5.25)。
     * 伸びはどちらも平方根で抑える。
     */
    internal fun captionGlowRadiusDp(lightText: Boolean, haloScale: Float): Float {
        val base = if (lightText) 1.7f else 3.0f
        val cap = if (lightText) 3.0f else 5.2f
        return (base * kotlin.math.sqrt(haloScale.coerceAtLeast(0f))).coerceAtMost(cap)
    }

    /**
     * ライト側ハローの重ね描き回数(5.5.25)。
     * 既定100%で4回、300%で6回(頭打ち)、25%で2回。
     * 1回あたりのalphaは[HALO_PASS_ALPHA]で、重ねるほど
     * 文字際が不透明に近づく。CSSの2層ハローと同じ考え方。
     */
    internal fun captionGlowPasses(haloScale: Float): Int {
        if (haloScale <= 0f) return 0
        val passes = kotlin.math.round(4f * kotlin.math.sqrt(haloScale)).toInt()
        return passes.coerceIn(1, 6)
    }

    /** ライト側ハロー1回分のalpha。Gem.txtの0.92に寄せる */
    internal const val HALO_PASS_ALPHA = 0xEB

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
     * 暗色文字(ライト)は重ね描きハロー側で濃さを出すため、
     * この値は影へ縮退した場合の予備で、既定100%で1.00。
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
                removeHaloOverlay(view)
            }
        }
        // テーマカラーが既定以外なら、面もパレット派生色で貼り替える(5.5.26)。
        // 既定の青では従来のXMLドロワブルのまま
        val palette = AccentPalette.current(view.context)
        when (view.tag as? String) {
            "glass_chrome" -> when {
                mode == GlassMode.ADVANCED && advancedSupported ->
                    view.background = GlassDrawable(view.context, GlassDrawable.Variant.CHROME)
                !palette.isDefault ->
                    view.background = chromeDrawable(view.context, mode == GlassMode.NONE)
                mode == GlassMode.NONE ->
                    view.setBackgroundResource(R.drawable.bg_chrome_opaque)
                else -> view.setBackgroundResource(R.drawable.bg_chrome_glass)
            }
            "glass_content" -> if (!palette.isDefault) {
                view.background = contentDrawable(view.context, mode)
            } else {
                view.setBackgroundResource(
                    when (mode) {
                        GlassMode.NONE -> R.drawable.bg_content_opaque
                        // 高度ガラスだけ本体を静かな半透明へ。軽量の見た目は変えない
                        GlassMode.ADVANCED -> R.drawable.bg_content_advanced
                        GlassMode.LIGHT -> R.drawable.bg_content
                    }
                )
            }
            // ドロワーヘッダーは親ドロワーのガラス面をそのまま使う。
            // 重ねて貼ると入れ子ガラスで濃度の継ぎ目ができる(SKILL 4-2)
            "glass_nav_header" -> when {
                mode == GlassMode.ADVANCED -> view.background = null
                !palette.isDefault -> view.background = navHeaderDrawable(view.context)
                else -> view.setBackgroundResource(R.drawable.bg_nav_header)
            }
            "glass_drawer" -> when {
                mode == GlassMode.ADVANCED && advancedSupported ->
                    view.background = GlassDrawable(view.context, GlassDrawable.Variant.DRAWER)
                !palette.isDefault -> view.background = drawerDrawable(view.context)
                else -> view.setBackgroundResource(R.drawable.bg_drawer_glass)
            }
        }
        // ルートの環境光背景(bg_environment)もテーマカラーへ寄せる。
        // メイン画面はapplyAppearanceExtras側で上書きする
        if (!palette.isDefault && view.parent is ViewGroup &&
            (view.parent as ViewGroup).id == android.R.id.content
        ) {
            view.background = environmentDrawable(view.context, mode == GlassMode.ADVANCED)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyToView(view.getChildAt(i), mode, chrome, glow)
            }
        }
    }

    // ---- テーマカラー派生パレットの適用(5.5.26) ----

    /** 色リソースをテーマカラー派生値へ読み替える。既定の青ではリソースそのまま */
    fun color(context: Context, resId: Int): Int {
        val palette = AccentPalette.current(context)
        if (palette.isDefault) return androidx.core.content.ContextCompat.getColor(context, resId)
        return when (resId) {
            R.color.chrome_tint -> palette.chrome
            R.color.on_accent -> palette.onChrome
            R.color.glass_tint -> palette.tint
            R.color.glass_inactive -> palette.glassInactive
            R.color.glass_wide -> palette.glassWide
            R.color.glass_standard -> palette.glassStandard
            R.color.glass_active -> palette.glassActive
            R.color.glass_standard_opaque -> palette.chromeOpaque
            R.color.glass_wide_opaque -> palette.drawerOpaque
            R.color.glass_active_opaque -> palette.navHeaderOpaque
            R.color.content_surface -> palette.contentSurface
            R.color.advanced_content_surface -> palette.advancedContentSurface
            R.color.content_surface_opaque -> palette.contentOpaque
            R.color.surface_variant -> palette.surfaceVariant
            R.color.color_outline -> palette.outline
            R.color.text_secondary -> palette.textSecondary
            R.color.chrome_edge -> palette.edge
            R.color.scrim -> palette.scrim
            R.color.state_selected -> AccentPalette.withAlpha(palette.tint, 0x4D)
            R.color.state_pressed -> palette.pressed
            R.color.inverse_primary -> palette.inversePrimary
            R.color.icon_folder, R.color.icon_code -> palette.chrome
            R.color.icon_generic -> palette.iconGeneric
            R.color.icon_document -> palette.iconDocument
            R.color.bg_base, R.color.bg_gradient_mid -> palette.bgMid
            R.color.bg_gradient_start -> palette.bgStart
            R.color.bg_gradient_end -> palette.bgEnd
            else -> androidx.core.content.ContextCompat.getColor(context, resId)
        }
    }

    private fun dp(context: Context, v: Float): Int =
        (v * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)

    private fun solid(color: Int, radiusDp: Float = 0f, context: Context? = null) =
        GradientDrawable().apply {
            setColor(color)
            if (radiusDp > 0f && context != null) cornerRadius = dp(context, radiusDp).toFloat()
        }

    private fun sheen(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(0x40FFFFFF, 0x00FFFFFF, 0x00FFFFFF)
    )

    private fun edgeLine(context: Context, color: Int, gravity: Int): LayerDrawable {
        val base = GradientDrawable().apply { setColor(android.graphics.Color.TRANSPARENT) }
        val line = GradientDrawable().apply { setColor(color) }
        return LayerDrawable(arrayOf(base, line)).apply {
            if (gravity == Gravity.BOTTOM || gravity == Gravity.TOP) {
                setLayerHeight(1, dp(context, 1f))
            } else {
                setLayerWidth(1, dp(context, 1f))
            }
            setLayerGravity(1, gravity)
        }
    }

    /** 環境光グラデーション(bg_environment / _advanced のパレット版) */
    fun environmentDrawable(context: Context, advanced: Boolean): Drawable {
        val p = AccentPalette.current(context)
        val base = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            if (advanced) intArrayOf(p.advancedBgStart, p.advancedBgMid, p.advancedBgEnd)
            else intArrayOf(p.bgStart, p.bgMid, p.bgEnd)
        )
        if (!advanced) return base
        fun glow(color: Int, cx: Float, cy: Float, radiusDp: Float) =
            GradientDrawable().apply {
                gradientType = GradientDrawable.RADIAL_GRADIENT
                setGradientCenter(cx, cy)
                gradientRadius = dp(context, radiusDp).toFloat()
                colors = intArrayOf(color, AccentPalette.withAlpha(color, 0))
            }
        return LayerDrawable(
            arrayOf(
                base,
                glow(p.glowTopLeft, 0.12f, 0.04f, 520f),
                glow(p.glowTopRight, 0.92f, 0.18f, 460f),
                glow(p.glowBottomRight, 0.88f, 0.96f, 520f)
            )
        )
    }

    /** ヘッダー等のクローム面(軽量ガラス/ガラスなし) */
    fun chromeDrawable(context: Context, opaque: Boolean): Drawable {
        val p = AccentPalette.current(context)
        val base = solid(if (opaque) p.chromeOpaque else p.glassStandard)
        val top = GradientDrawable().apply { setColor(0xC7FFFFFF.toInt()) }
        val bottom = GradientDrawable().apply { setColor(p.edge) }
        return LayerDrawable(arrayOf(base, sheen(), top, bottom)).apply {
            setLayerHeight(2, dp(context, 1f)); setLayerGravity(2, Gravity.TOP)
            setLayerHeight(3, dp(context, 1f)); setLayerGravity(3, Gravity.BOTTOM)
        }
    }

    fun contentDrawable(context: Context, mode: GlassMode): Drawable {
        val p = AccentPalette.current(context)
        return solid(
            when (mode) {
                GlassMode.NONE -> p.contentOpaque
                GlassMode.ADVANCED -> p.advancedContentSurface
                GlassMode.LIGHT -> p.contentSurface
            }
        )
    }

    fun drawerDrawable(context: Context): Drawable {
        val p = AccentPalette.current(context)
        val left = GradientDrawable().apply { setColor(p.edge) }
        return LayerDrawable(arrayOf(solid(p.drawerOpaque), sheen(), left)).apply {
            setLayerWidth(2, dp(context, 1f)); setLayerGravity(2, Gravity.LEFT)
        }
    }

    fun navHeaderDrawable(context: Context): Drawable {
        val p = AccentPalette.current(context)
        val bottom = GradientDrawable().apply { setColor(p.edge) }
        return LayerDrawable(arrayOf(solid(p.navHeaderOpaque), sheen(), bottom)).apply {
            setLayerHeight(2, dp(context, 1f)); setLayerGravity(2, Gravity.BOTTOM)
        }
    }

    /** 表示パネル/ダイアログ(非高度)の面 */
    fun panelDrawable(context: Context): Drawable {
        val p = AccentPalette.current(context)
        return GradientDrawable().apply {
            cornerRadius = dp(context, 8f).toFloat()
            setColor(p.contentOpaque)
            setStroke(dp(context, 1f), p.edge)
        }
    }

    fun sheetDrawable(context: Context): Drawable {
        val p = AccentPalette.current(context)
        val r = dp(context, 8f).toFloat()
        return GradientDrawable().apply {
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            setColor(p.contentOpaque)
            setStroke(dp(context, 1f), p.edge)
        }
    }

    /** 選択行(ライト/ダーク・高度/軽量共通のパレット版) */
    fun selectedRowDrawable(context: Context): Drawable {
        val p = AccentPalette.current(context)
        val inset = dp(context, 4f)
        val row = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(p.selectedTop, p.selectedBottom)
        ).apply {
            cornerRadius = dp(context, 4f).toFloat()
            setStroke(dp(context, 1f), p.selectedEdge)
        }
        return LayerDrawable(arrayOf(row)).apply {
            setLayerInset(0, inset, dp(context, 2f), inset, dp(context, 2f))
        }
    }

    /**
     * コントロールと補助文字へテーマカラーを当てる。
     * Material部品はcolorPrimary(固定の青)で描かれるため、既定以外の
     * テーマカラーではここで明示的に塗り替える。動的に組み立てた
     * 画面(設定・表示パネル・ダイアログ)でも組み立て後に呼ぶ。
     */
    fun applyAccentToView(root: View) {
        val p = AccentPalette.current(root.context)
        if (p.isDefault) return
        fun checkedList(on: Int, off: Int) = ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf(-android.R.attr.state_enabled),
                intArrayOf()
            ),
            intArrayOf(on, AccentPalette.withAlpha(off, 0x66), off)
        )
        fun walk(view: View, inNav: Boolean = false) {
            when (view) {
                is com.google.android.material.materialswitch.MaterialSwitch -> {
                    view.thumbTintList = checkedList(p.onChrome, p.outline)
                    view.trackTintList = checkedList(
                        p.chrome, AccentPalette.withAlpha(p.surfaceVariant, 0xCC)
                    )
                    view.trackDecorationTintList = checkedList(p.onChrome, p.outline)
                }
                is com.google.android.material.slider.Slider -> {
                    view.thumbTintList = ColorStateList.valueOf(p.chrome)
                    view.trackActiveTintList = ColorStateList.valueOf(p.chrome)
                    view.trackInactiveTintList = ColorStateList.valueOf(p.surfaceVariant)
                    view.haloTintList = ColorStateList.valueOf(p.pressed)
                    view.tickActiveTintList = ColorStateList.valueOf(p.onChrome)
                    view.tickInactiveTintList = ColorStateList.valueOf(p.outline)
                }
                is android.widget.CompoundButton -> {
                    view.buttonTintList = checkedList(p.chrome, p.outline)
                }
                is com.google.android.material.floatingactionbutton.FloatingActionButton -> {
                    view.backgroundTintList = ColorStateList.valueOf(p.chrome)
                    view.imageTintList = ColorStateList.valueOf(p.onChrome)
                }
                is android.widget.ProgressBar -> {
                    view.indeterminateTintList = ColorStateList.valueOf(p.chrome)
                    view.progressTintList = ColorStateList.valueOf(p.chrome)
                }
                is android.widget.EditText -> {
                    view.backgroundTintList = ColorStateList(
                        arrayOf(
                            intArrayOf(android.R.attr.state_focused),
                            intArrayOf()
                        ),
                        intArrayOf(p.chrome, p.outline)
                    )
                    view.highlightColor = p.pressed
                }
                is android.widget.Button -> {
                    // ダイアログの操作ボタン等。危険色のボタンは呼び出し側で
                    // 後から上書きされる前提で、通常ボタンだけ寄せる
                    if (view.currentTextColor != color(view.context, R.color.danger)) {
                        view.setTextColor(p.chrome)
                    }
                }
                is com.google.android.material.navigation.NavigationView -> {
                    val primary = androidx.core.content.ContextCompat.getColor(
                        view.context, R.color.text_primary
                    )
                    view.itemIconTintList = checkedList(p.chrome, p.textSecondary)
                    view.itemTextColor = checkedList(p.chrome, primary)
                    if (view.headerCount > 0) {
                        view.getHeaderView(0).background = navHeaderDrawable(view.context)
                    }
                    // 見出し色は再バインドのたびpresenterが上書きするので、
                    // 公開APIが無い分はpresenterへ直接設定する
                    runCatching {
                        val presenterField = view.javaClass.getDeclaredField("presenter")
                        presenterField.isAccessible = true
                        val presenter = presenterField.get(view)
                        presenter.javaClass
                            .getMethod("setSubheaderColor", ColorStateList::class.java)
                            .invoke(presenter, ColorStateList.valueOf(p.textSecondary))
                        presenter.javaClass
                            .getMethod("updateMenuView", Boolean::class.javaPrimitiveType)
                            .invoke(presenter, false)
                    }
                }
            }
            if (view is TextView && view !is android.widget.Button) {
                val secondary = androidx.core.content.ContextCompat.getColor(
                    view.context, R.color.text_secondary
                )
                if (view.currentTextColor == secondary) view.setTextColor(p.textSecondary)
                // ドロワーの見出しはcolorOnSurfaceVariant(青灰)で描かれる
                if (inNav) {
                    val tv = android.util.TypedValue()
                    if (view.context.theme.resolveAttribute(
                            com.google.android.material.R.attr.colorOnSurfaceVariant, tv, true
                        ) && view.currentTextColor == tv.data
                    ) view.setTextColor(p.textSecondary)
                }
            }
            if (view.javaClass.name.contains("DragHandle") ||
                (view.javaClass == View::class.java && view.width in 40..220 &&
                    view.height in 4..20 && view.background != null)
            ) {
                // ボトムシートのつまみ(36x4dpの単色View)
                view.backgroundTintList = ColorStateList.valueOf(p.outline)
            }
            // ドロワーの区切り線(高さ1dp前後の単色View)
            if (inNav && view.height in 1..4 &&
                view.background is android.graphics.drawable.ColorDrawable
            ) {
                view.setBackgroundColor(p.outline)
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) walk(view.getChildAt(i), inNav || view is com.google.android.material.navigation.NavigationView)
            }
        }
        walk(root)
    }
}
