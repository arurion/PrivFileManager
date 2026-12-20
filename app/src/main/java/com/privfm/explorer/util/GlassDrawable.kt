// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * 高度なガラスの面(5.5.15)。
 *
 * SKILLの3点セット(alpha付きティント + 小さめのぼかし + saturate)と
 * 屈折を、金属光沢のような自己完結した反射帯ではなく「背後像を
 * サンプリングして縁だけわずかにずらす」形で実装する。
 *
 * AndroidのDrawable単体は背後の描画済みピクセルを読めないため、
 * ドロワー・表示パネル・ダイアログ等の静的オーバーレイには、開く瞬間に
 * キャプチャした背後画像([backdrop]、[backdropScale]倍)を渡す。
 * キャプチャできないオーバーレイは、背後文字をシャープに透かして
 * 可読性を壊すくらいなら不透明等価色へ縮退する(SKILL 4-7)。
 * ヘッダー(CHROME)はスクロール中の毎フレーム屈折を諦め、環境光の上に
 * 純ティントと縦光沢・縁の断面だけを置く。
 *
 * - API 33以降: AGSL。背後像のプリブラー(分離ガウス+適応ダウン
 *   サンプリング、σ/0.65σの2段)をブレンド + saturate(1.35)し、
 *   縁ベベル(12dp)内だけスネルの法則(IOR 1.52)で屈折させる。
 *   色収差は3バンド、フレネルとBeer-Lambert吸収は弱く添える。
 *   中央部は歪ませない。屈折の考え方はGemini作HTMLプロトタイプ
 *   (WebGL 5パス)から選別して取り入れたもので、斜め反射帯・
 *   GGX鏡面・ポインタ映り込みは金属光沢化を避けて採用していない
 * - API 31〜32: プリブラー済み背後像へRenderEffectの彩度(1.35)+
 *   一様オフセット(1.5dp)。縁だけ曲げる非線形屈折はこの経路ではできない
 * - API 31未満: OpenGLオフスクリーン(GlassGlRenderer)でFBOプリブラー
 *   (分離ガウス2段)+彩度+縁屈折し、Bitmap化して貼る
 *
 * ぼかし(5.5.19)は全経路でプリブラー方式に揃えた。背後像を直接
 * 多タップでサンプルすると、ぼかしを大きくしたときにタップ間隔が
 * 広すぎて疎サンプリングのゴースト・滲みが出るため、作業解像度を
 * σで決めて分離ガウスで事前にぼかし、シェーダーは1〜3回サンプル
 * するだけにする(GlassBlur)。
 *
 * シェーダーの種類(5.5.11)は設定で選べる。対応していない種類は
 * 使える最も近い経路へ落とし、描画失敗時も下位経路を順に試す。
 */
class GlassDrawable(
    context: Context,
    private val variant: Variant,
    private val shaderType: GlassShaderType = AppPreferences.glassShaderType,
    backdrop: Bitmap? = null,
    backdropOriginX: Float = 0f,
    backdropOriginY: Float = 0f,
    backdropScale: Float = BACKDROP_SCALE,
    // 高度なガラスのパラメータ(5.5.16)。生成時に固定し、設定変更は
    // 面の作り直し(画面再描画・オーバーレイ再表示)で反映する
    private val params: GlassParams = GlassParams.current()
) : Drawable() {

    /** パラメータ反映後のティントalpha */
    private val effectiveAlpha: Float =
        (variant.alpha * params.alphaScale).coerceIn(0f, 0.98f)

    enum class Variant(val alpha: Float, val radiusDp: Float, val needsBackdrop: Boolean) {
        // SKILL 4-2の役割別レンジ: 標準枠0.28〜0.38、前面層0.48〜0.60。
        // 標準と前面のalpha差は0.20以上開ける
        CHROME(0.32f, 0f, false),
        DRAWER(0.52f, 0f, true),
        PANEL(0.54f, 6f, true),
        DIALOG(0.56f, 6f, true)
    }

    private val density = context.resources.displayMetrics.density
    private val night = (context.resources.configuration.uiMode and
        android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES

    /**
     * 純ティント。白や濃紺を事前に大量混合すると鈍い金属・プラスチック板に
     * 見えるため、色とalphaを分けて持つ(SKILL 4-2)。ダーク用ティントは
     * 高度ガラス専用の値で、軽量/なしの色トークンは変えない。
     */
    // テーマカラーから派生したパレット(5.5.26)。既定の青では従来値そのまま
    private val palette: AccentPalette = AccentPalette.current(context)
    private val tint: Int = palette.tint

    /** 背後キャプチャが無いオーバーレイの不透明等価色(SKILL 4-7) */
    private val opaqueEquivalent: Int = when {
        palette.isDefault && !night && variant == Variant.CHROME -> 0xFFCCE5FF.toInt()
        palette.isDefault && !night && variant == Variant.DRAWER -> 0xFFA9D4FF.toInt()
        palette.isDefault && !night -> 0xFFA4D1FF.toInt()
        variant == Variant.CHROME -> palette.chromeOpaque
        variant == Variant.DRAWER -> palette.panelOpaque
        else -> palette.panelOpaque
    }

    private var backdrop: Bitmap? = backdrop
    private var backdropOriginX: Float = backdropOriginX
    private var backdropOriginY: Float = backdropOriginY
    private var backdropScale: Float = backdropScale

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var shader: RuntimeShader? = null
    private var glBitmap: Bitmap? = null
    private var glW = 0
    private var glH = 0
    private var glBackdrop: Bitmap? = null
    private var glRenderedOriginX = 0f
    private var glRenderedOriginY = 0f

    // OpenGL経路でBitmapを描くときの原点。ドロワーは最終位置で1回だけ
    // 描き、スライド中は差分だけずらして貼る。スライド開始時の現在位置で
    // 描いてしまうと、最終位置で面がずれて左側が素通しになる
    private var glRenderOriginX: Float = backdropOriginX
    private var glRenderOriginY: Float = backdropOriginY
    private var node: RenderNode? = null
    private var nodeKey: String? = null
    // プリブラー(CPU版)のキャッシュ。背後像とパラメータが同じ間は使い回す
    private var preblur: GlassPreblur.Result? = null
    private var preblurBackdrop: Bitmap? = null

    /** 開く瞬間の背後キャプチャを差し替える。originは面の左上の背後座標(px) */
    fun setBackdrop(bitmap: Bitmap?, originX: Float, originY: Float, scale: Float = BACKDROP_SCALE) {
        backdrop = bitmap
        backdropOriginX = originX
        backdropOriginY = originY
        glRenderOriginX = originX
        glRenderOriginY = originY
        backdropScale = scale
        glBitmap = null
        glBackdrop = null
        node = null
        nodeKey = null
        preblur = null
        preblurBackdrop = null
        invalidateSelf()
    }

    /**
     * ドロワーのスライドに合わせて面の現在位置だけを更新する。
     * OpenGL経路は最終位置で1回描いたBitmapをずらして貼るので、
     * スライド中に再描画(EGL生成)を繰り返さない。
     */
    fun setBackdropOrigin(originX: Float, originY: Float) {
        if (backdropOriginX == originX && backdropOriginY == originY) return
        backdropOriginX = originX
        backdropOriginY = originY
        if (variant != Variant.DRAWER) {
            // パネル/ダイアログは表示後に確定した位置で描き直す
            glRenderOriginX = originX
            glRenderOriginY = originY
            glBitmap = null
            glBackdrop = null
            node = null
            nodeKey = null
        }
        invalidateSelf()
    }

    val hasBackdrop: Boolean get() = backdrop != null

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val rect = RectF(b)
        val radius = variant.radiusDp * density
        if (variant.needsBackdrop && backdrop == null) {
            drawOpaqueFallback(canvas, rect, radius)
            drawEdges(canvas, rect, radius)
            return
        }
        val sdk = Build.VERSION.SDK_INT
        val routes = listOf(
            GlassShaderType.AGSL, GlassShaderType.RENDER_EFFECT, GlassShaderType.OPENGL
        ).dropWhile { it != shaderType.effective(sdk) }
        var drawn = false
        for (route in routes) {
            drawn = when (route) {
                GlassShaderType.AGSL ->
                    Build.VERSION.SDK_INT >= 33 && drawShader(canvas, rect, radius)
                GlassShaderType.RENDER_EFFECT ->
                    Build.VERSION.SDK_INT >= 31 && drawBlurredNode(canvas, rect, radius)
                else -> drawGlBitmap(canvas, rect, radius)
            }
            if (drawn) break
        }
        if (!drawn) {
            if (variant.needsBackdrop) drawOpaqueFallback(canvas, rect, radius)
            else drawChromeFallback(canvas, rect, radius)
        }
        drawEdges(canvas, rect, radius)
    }

    /** 背後像のプリブラー2段。同じ背後像の間はキャッシュを使い回す */
    private fun preblurOf(bmp: Bitmap): GlassPreblur.Result {
        val cached = preblur?.takeIf { preblurBackdrop === bmp }
        if (cached != null) return cached
        val created = GlassPreblur.create(bmp, params.blurDp, density, backdropScale)
        preblur = created
        preblurBackdrop = bmp
        return created
    }

    /** API 33+: AGSLで背後像のプリブラー+彩度+縁屈折、または枠のティント+縦光沢 */
    @RequiresApi(33)
    private fun drawShader(canvas: Canvas, rect: RectF, radius: Float): Boolean {
        return try {
            val s = shader ?: RuntimeShader(AGSL).also { shader = it }
            val bmp = backdrop
            if (bmp != null) {
                // プリブラー2段(σ / 0.65σ)を入力シェーダーとして渡し、
                // AGSL側はベベルゾーンでブレンドするだけにする(5.5.19)
                val pre = preblurOf(bmp)
                fun bitmapShaderOf(b: Bitmap): BitmapShader {
                    val shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                    // BitmapShaderのlocalMatrixはBitmap座標→描画面座標の変換で、
                    // サンプリング時は逆変換が掛かる。面ローカル座標cの背後は
                    // Bitmap座標 (c + origin) * scale なので、localMatrixには
                    // その逆写像 q -> q / scale - origin を渡す(5.5.17)。
                    // scaleはプリブラーの作業スケール(画面px→テクセル)
                    val matrix = Matrix().apply {
                        setScale(1f / pre.scale, 1f / pre.scale)
                        postTranslate(-backdropOriginX, -backdropOriginY)
                    }
                    shader.setLocalMatrix(matrix)
                    return shader
                }
                s.setInputShader("backdropBlur", bitmapShaderOf(pre.blur))
                s.setInputShader("backdropSharp", bitmapShaderOf(pre.sharp))
            }
            s.setFloatUniform("size", rect.width(), rect.height())
            s.setFloatUniform(
                "tint",
                Color.red(tint) / 255f, Color.green(tint) / 255f,
                Color.blue(tint) / 255f, effectiveAlpha
            )
            s.setFloatUniform("radius", radius)
            s.setFloatUniform("dark", if (night) 1f else 0f)
            s.setFloatUniform("hasBackdrop", if (bmp != null) 1f else 0f)
            s.setFloatUniform("density", density)
            s.setFloatUniform("saturation", params.saturation)
            s.setFloatUniform("refractScale", params.refractionScale)
            s.setFloatUniform("bevelDp", params.bevelDp)
            s.setFloatUniform("chromaSpread", params.chromaticSpread)
            s.setFloatUniform("fresnelScale", params.fresnelScale)
            s.setFloatUniform("absorbScale", params.absorptionScale)
            s.setFloatUniform("sheenScale", params.sheenScale)
            paint.shader = s
            canvas.save()
            canvas.translate(rect.left, rect.top)
            canvas.drawRect(0f, 0f, rect.width(), rect.height(), paint)
            canvas.restore()
            paint.shader = null
            true
        } catch (e: Exception) {
            paint.shader = null
            false
        }
    }

    /**
     * API 31〜32: プリブラー済み背後像をRenderNodeへ描き、彩度+
     * 一様オフセット(屈折の代替)を掛けてからティントと縦光沢を重ねる。
     * ぼかし自体は他経路と同じプリブラー(分離ガウス)で済ませるので、
     * Skiaのぼかし半径とσの換算ずれは起きない(5.5.19)。
     */
    @RequiresApi(31)
    private fun drawBlurredNode(canvas: Canvas, rect: RectF, radius: Float): Boolean {
        if (!canvas.isHardwareAccelerated) return false
        val bmp = backdrop ?: return false
        return try {
            val w = rect.width().toInt().coerceAtLeast(1)
            val h = rect.height().toInt().coerceAtLeast(1)
            val key = "${System.identityHashCode(bmp)}:$w:$h:" +
                "${backdropOriginX.toInt()}:${backdropOriginY.toInt()}:$params"
            val n = node?.takeIf { nodeKey == key } ?: RenderNode("glass").also {
                node = it
                nodeKey = key
                it.setPosition(0, 0, w, h)
                val saturation = android.graphics.ColorMatrix().apply {
                    setSaturation(params.saturation)
                }
                val offset = 1.5f * density * params.refractionScale
                val inner = RenderEffect.createColorFilterEffect(
                    android.graphics.ColorMatrixColorFilter(saturation)
                )
                it.setRenderEffect(
                    if (offset != 0f) {
                        RenderEffect.createChainEffect(
                            RenderEffect.createOffsetEffect(offset, offset), inner
                        )
                    } else {
                        inner
                    }
                )
                val c = it.beginRecording(w, h)
                val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                // プリブラー済み背後像を、オフセットで縁が欠けないよう
                // 少し広げて描く。座標はプリブラーの作業スケールで換算し、
                // 画像の外へ出る分はsrc/dstを比例して切り詰める
                val pre = preblurOf(bmp)
                val expand = 4f * density
                var srcL = (backdropOriginX - expand) * pre.scale
                var srcT = (backdropOriginY - expand) * pre.scale
                var srcR = (backdropOriginX + w + expand) * pre.scale
                var srcB = (backdropOriginY + h + expand) * pre.scale
                var dstL = -expand
                var dstT = -expand
                var dstR = w + expand
                var dstB = h + expand
                if (srcL < 0f) { dstL -= srcL / pre.scale; srcL = 0f }
                if (srcT < 0f) { dstT -= srcT / pre.scale; srcT = 0f }
                if (srcR > pre.blur.width) {
                    dstR -= (srcR - pre.blur.width) / pre.scale; srcR = pre.blur.width.toFloat()
                }
                if (srcB > pre.blur.height) {
                    dstB -= (srcB - pre.blur.height) / pre.scale; srcB = pre.blur.height.toFloat()
                }
                val src = Rect(srcL.toInt(), srcT.toInt(), srcR.toInt(), srcB.toInt())
                val dst = RectF(dstL, dstT, dstR, dstB)
                if (!src.isEmpty) c.drawBitmap(pre.blur, src, dst, p)
                it.endRecording()
            }
            canvas.save()
            if (radius > 0f) {
                val clip = android.graphics.Path().apply {
                    addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW)
                }
                canvas.clipPath(clip)
            }
            canvas.translate(rect.left, rect.top)
            canvas.drawRenderNode(n)
            canvas.translate(-rect.left, -rect.top)
            drawTintAndSheen(canvas, rect, radius)
            canvas.restore()
            true
        } catch (e: Exception) {
            false
        }
    }

    /** API 31未満: OpenGLオフスクリーン描画のBitmapを貼る(静的な面だけ) */
    private fun drawGlBitmap(canvas: Canvas, rect: RectF, radius: Float): Boolean {
        val w = rect.width().toInt().coerceAtLeast(1)
        val h = rect.height().toInt().coerceAtLeast(1)
        val cached = glBitmap?.takeIf {
            glW == w && glH == h && glBackdrop === backdrop
        }
        val bmp = cached ?: GlassGlRenderer.render(
            w, h,
            Color.red(tint) / 255f, Color.green(tint) / 255f,
            Color.blue(tint) / 255f, effectiveAlpha,
            radius, night, density,
            backdrop, glRenderOriginX, glRenderOriginY, backdropScale,
            params = params
        )?.also {
            glBitmap = it; glW = w; glH = h; glBackdrop = backdrop
            glRenderedOriginX = glRenderOriginX
            glRenderedOriginY = glRenderOriginY
        } ?: return false
        // ドロワーのスライド中は、最終位置で描いた面を現在位置との差分だけ
        // ずらして貼り、背後像が画面に対して静止して見えるようにする
        val dx = glRenderedOriginX - backdropOriginX
        val dy = glRenderedOriginY - backdropOriginY
        canvas.save()
        if (radius > 0f || dx != 0f || dy != 0f) {
            val clip = android.graphics.Path().apply {
                addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW)
            }
            canvas.clipPath(clip)
        }
        val dst = RectF(rect.left + dx, rect.top + dy, rect.right + dx, rect.bottom + dy)
        canvas.drawBitmap(bmp, null, dst, paint)
        canvas.restore()
        return true
    }

    /** ティント面と上端から中ほどへ抜ける縦光沢(SKILLの--glass-sheen) */
    private fun drawTintAndSheen(canvas: Canvas, rect: RectF, radius: Float) {
        paint.shader = null
        paint.color = Color.argb(
            (effectiveAlpha * 255).toInt(),
            Color.red(tint), Color.green(tint), Color.blue(tint)
        )
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = LinearGradient(
            rect.left, rect.top, rect.left, rect.top + rect.height() * 0.48f,
            Color.argb(((if (night) 31 else 56) * params.sheenScale).toInt().coerceIn(0, 255), 255, 255, 255),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = null
    }

    /** ヘッダーの縮退: 環境光の上に純ティントと縦光沢だけを置く */
    private fun drawChromeFallback(canvas: Canvas, rect: RectF, radius: Float) {
        drawTintAndSheen(canvas, rect, radius)
    }

    /** 背後キャプチャが無いオーバーレイの縮退: 不透明等価色+縦光沢 */
    private fun drawOpaqueFallback(canvas: Canvas, rect: RectF, radius: Float) {
        paint.shader = null
        paint.color = opaqueEquivalent
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = LinearGradient(
            rect.left, rect.top, rect.left, rect.top + rect.height() * 0.48f,
            Color.argb(((if (night) 31 else 56) * params.sheenScale).toInt().coerceIn(0, 255), 255, 255, 255),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = null
    }

    /**
     * ガラス板の断面。外縁は暗く引き締め、光側(上・左)の内側にだけ
     * 1dpのハイライト、影側(下・右)の内側にごく淡い沈みを置く。
     * 全周を白く光らせると金属フレームに見えるため、光は片側だけにする。
     */
    private fun drawEdges(canvas: Canvas, rect: RectF, radius: Float) {
        val w = (1f * density).coerceAtLeast(1f)
        edgePaint.strokeWidth = w
        // 外縁(引き締め色)
        edgePaint.color = if (palette.isDefault) (if (night) 0x7306101E else 0x661E3A64) else palette.edge
        if (variant == Variant.PANEL || variant == Variant.DIALOG) {
            val outer = RectF(
                rect.left + w / 2, rect.top + w / 2,
                rect.right - w / 2, rect.bottom - w / 2
            )
            canvas.drawRoundRect(outer, radius, radius, edgePaint)
        } else {
            canvas.drawLine(rect.left, rect.top + w / 2, rect.right, rect.top + w / 2, edgePaint)
            canvas.drawLine(
                rect.left, rect.bottom - w / 2, rect.right, rect.bottom - w / 2, edgePaint
            )
            if (variant == Variant.DRAWER) {
                // 右ドロワーの露出縁(左縁)は光側。外線で引き締める
                canvas.drawLine(
                    rect.left + w / 2, rect.top, rect.left + w / 2, rect.bottom, edgePaint
                )
            }
        }
        // 光側の内側ハイライト(上端、ヘッダー以外は左端も)
        edgePaint.color = if (palette.isDefault) (if (night) 0x5998D0FF else 0xB8FFFFFF.toInt()) else AccentPalette.withAlpha(palette.tint, if (night) 0x59 else 0xB8)
        canvas.drawLine(
            rect.left + radius, rect.top + w * 1.5f,
            rect.right - radius, rect.top + w * 1.5f, edgePaint
        )
        if (variant != Variant.CHROME) {
            canvas.drawLine(
                rect.left + w * 1.5f, rect.top + radius,
                rect.left + w * 1.5f, rect.bottom - radius, edgePaint
            )
        }
        // 影側の内側の沈み(下端、パネル/ダイアログは右端も)。ごく淡く
        edgePaint.color = if (palette.isDefault) (if (night) 0x4D040A14 else 0x1F1E3A64) else AccentPalette.withAlpha(palette.edge, 0x4D)
        canvas.drawLine(
            rect.left + radius, rect.bottom - w * 1.5f,
            rect.right - radius, rect.bottom - w * 1.5f, edgePaint
        )
        if (variant == Variant.PANEL || variant == Variant.DIALOG) {
            canvas.drawLine(
                rect.right - w * 1.5f, rect.top + radius,
                rect.right - w * 1.5f, rect.bottom - radius, edgePaint
            )
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun onBoundsChange(bounds: Rect) {
        node = null
        nodeKey = null
        glBitmap = null
        glBackdrop = null
    }

    companion object {
        /** 背後キャプチャの縮小率。ぼかし前提なので半分で足りる */
        const val BACKDROP_SCALE = 0.5f

        /**
         * 背後像がある面: プリブラー2段のブレンド + saturate(1.35) + 縁ベベル屈折。
         * 背後像が無い枠: 純ティント + 縦光沢。斜め反射帯は描かない。
         */
        private const val AGSL = """
            uniform float2 size;
            uniform float4 tint;
            uniform float radius;
            uniform float dark;
            uniform float hasBackdrop;
            uniform float density;
            uniform float saturation;
            uniform float refractScale;
            uniform float bevelDp;
            uniform float chromaSpread;
            uniform float fresnelScale;
            uniform float absorbScale;
            uniform float sheenScale;
            uniform shader backdropBlur;
            uniform shader backdropSharp;

            // Interleaved Gradient Noise(霜の粒状感)
            float ign(float2 p) {
                return fract(52.9829189 * fract(dot(p, float2(0.06711056, 0.00583715))));
            }

            float roundedBox(float2 p, float2 b, float r) {
                float2 q = abs(p) - b + r;
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
            }

            // 面取りの傾き: 縁で急、内側へ円弧状に寝ていくプロファイル
            float bevelSlope(float distInside, float bevelW) {
                if (distInside >= bevelW) return 0.0;
                float t = clamp(distInside / bevelW, 0.0, 1.0);
                float u = 1.0 - t;
                float circ = u / sqrt(max(1.0 - u * u, 0.045));
                float smoothSlope = 2.0 * u * u * t * 3.2;
                return clamp(circ * 0.72 + smoothSlope * 0.28, 0.0, 3.6);
            }

            // プリブラー2段のブレンド(5.5.19)。ぼかし本体は分離ガウス+
            // 適応ダウンサンプリングで事前に作ってあり(GlassBlur)、
            // ここでは中央部のσとベベル部の0.65σを混ぜるだけ。
            // 背後像を直接多タップで読むと、ぼかしを大きくしたときに
            // タップ間隔が広すぎて疎サンプリングのゴースト・滲みが出る
            float3 samplePreblurred(float2 c, float bevelZone) {
                return mix(
                    backdropBlur.eval(c).rgb,
                    backdropSharp.eval(c).rgb,
                    bevelZone
                );
            }

            half4 main(float2 coord) {
                float2 uv = coord / size;
                float d = roundedBox(coord - size * 0.5, size * 0.5, radius);
                float mask = 1.0 - smoothstep(-0.75, 0.75, d);
                if (mask <= 0.0) return half4(0.0);

                // 上端から中ほどへ抜ける縦光沢(--glass-sheen)
                float sheen = pow(max(0.0, 1.0 - uv.y / 0.48), 1.6)
                    * mix(0.22, 0.12, dark) * sheenScale;
                float grain = (ign(coord) - 0.5) * 0.006;

                if (hasBackdrop < 0.5) {
                    // 枠: 環境光の上に純ティントと縦光沢だけを置く
                    float a = sheen + tint.a * (1.0 - sheen);
                    float3 col = (float3(1.0) * sheen
                        + tint.rgb * tint.a * (1.0 - sheen)) / max(a, 0.001);
                    col = clamp(col + grain, 0.0, 1.0);
                    return half4(half3(col * a * mask), half(a * mask));
                }

                // 面取り屈折: 縁から12dp以内だけ、スネルの法則(IOR 1.52)で
                // 背後像を内側へずらす。中央部は歪ませず、文字の背後を
                // 乱さない(SKILL 4-8)。ベベル内ではぼかしを弱め、屈折した
                // 縁の像を少しシャープに残す
                float distInside = max(-d, 0.0);
                float bevelW = max(bevelDp, 0.01) * density;
                float bevelZone = 1.0 - smoothstep(0.0, bevelW * 1.15, distInside);
                float slope = bevelSlope(distInside, bevelW);
                float2 nearest = clamp(coord, float2(radius), size - float2(radius));
                float2 outward = coord - nearest;
                float2 dir = length(outward) > 0.001
                    ? normalize(outward)
                    : normalize(coord - size * 0.5 + float2(0.0001));
                float3 n = normalize(float3(-dir * slope * 0.85, 1.0));
                float3 r = refract(float3(0.0, 0.0, -1.0), n, 1.0 / 1.52);
                float2 refractOffset = r.xy * 14.0 * density * refractScale;

                // 色収差(3バンド): 波長で屈折率が違う分だけずらし量を変える。
                // ベベル外では屈折ずれが0で3回とも同じ結果になるため、
                // 中央部は1回だけサンプリングする
                float3 bg = samplePreblurred(coord + refractOffset, bevelZone);
                if (bevelZone > 0.001 && chromaSpread > 0.0001) {
                    bg.r = samplePreblurred(
                        coord + refractOffset * (1.0 - chromaSpread), bevelZone).r;
                    bg.b = samplePreblurred(
                        coord + refractOffset * (1.0 + chromaSpread), bevelZone).b;
                }

                // saturate(1.35): 背後像の彩度をブーストしてカラーガラスにする
                float lum = dot(bg, float3(0.299, 0.587, 0.114));
                bg = clamp(lum + (bg - lum) * saturation, 0.0, 1.0);

                // Beer-Lambert吸収: 光路が長いベベルほどティント色に寄る
                float opticalLen = 1.0 + bevelZone * 0.5;
                bg *= exp(-((float3(1.0) - tint.rgb) * 0.18 * absorbScale * opticalLen));

                float3 col = mix(bg, tint.rgb, tint.a);
                col = mix(col, float3(1.0), sheen);

                // Schlickフレネル: 斜めに見る縁だけ淡く白む
                float ndv = max(n.z, 0.0);
                float fresnel = 0.04 + 0.96 * pow(max(1.0 - ndv, 0.0001), 5.0);
                col = mix(col, float3(1.0), clamp(fresnel * 0.30 * fresnelScale, 0.0, 1.0) * bevelZone);

                col = clamp(col + grain, 0.0, 1.0);
                return half4(half3(col * mask), half(mask));
            }
        """
    }
}
