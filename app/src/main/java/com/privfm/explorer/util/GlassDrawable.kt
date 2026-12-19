// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.util

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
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
import androidx.core.content.ContextCompat
import com.privfm.explorer.R

/**
 * 高度なガラス(5.5.7、5.5.10でAero Glassの原理を追加)の面。
 *
 * tinted-glassの3点セット(alpha付きティント + 小さめのぼかし + saturate)に
 * 縁のハイライトを加えた表現を、枠・ドロワー・ポップオーバー・選択行だけに使う。
 * 本体(一覧の背後)には掛けないので、スクロール性能と可読性は落とさない。
 *
 * - API 33以降: AGSL/RuntimeShader。ティントの彩度ブースト、斜めの反射帯
 *   ペア(広い帯+細い筋)、ティントの重ね、内側の影と面取り、細かい
 *   粒状感を1枚のシェーダーで描く。背後のぼかし自体は面の描画では
 *   できないため、ぼかしはAPI 31〜32のRenderEffect経路の光の塊に任せ、
 *   他経路では反射帯の柔らかさで散乱の気配を出す
 * - API 31〜32: RenderNodeへ柔らかい光の塊を描き、RenderEffectの
 *   ぼかし(4dp相当)+彩度ブーストを掛けてから合成する
 * - API 31未満: OpenGL(GLSL ES)のオフスクリーン描画をBitmap化して貼る
 *   (GlassGlRenderer)。背後のぼかしだけは無い。失敗したら軽量へ縮退
 *
 * シェーダーの種類(5.5.11)は設定で選べる。既定の自動は上のAPI水準順そのまま。
 * 対応していない種類を選んだ端末では、使える最も近い経路へ落とす。
 * 選んだ経路の描画に失敗したら、下位の経路を順に試してから縮退する。
 *
 * 描画に失敗した環境(LayoutLib等)では、同じ色味のグラデーションへ縮退する。
 */
class GlassDrawable(
    context: Context,
    private val variant: Variant,
    private val shaderType: GlassShaderType = AppPreferences.glassShaderType
) : Drawable() {

    enum class Variant(val alpha: Float, val radiusDp: Float) {
        CHROME(0.34f, 0f),
        // 透け感は残す(5.5.12改)。可読性は不透明度で塞がず、
        // 淡いティントと文字のグローで確保する
        DRAWER(0.78f, 0f),
        PANEL(0.82f, 8f),
        DIALOG(0.84f, 24f),
        SELECTED(0.52f, 4f)
    }

    private val density = context.resources.displayMetrics.density
    private val edgeHighlight = ContextCompat.getColor(context, R.color.chrome_edge_highlight)
    private val edge = ContextCompat.getColor(context, R.color.chrome_edge)
    private val night = (context.resources.configuration.uiMode and
        android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES

    /**
     * 面に実際に使うティント(5.5.12)。
     * glass_tintは明るいシアンで、大きな面に高alphaで塗るとダークでも
     * 明るいまま白文字が読めず、ライトでも彩度が強すぎた。面積の大きい
     * 面ほど、ダークでは深い紺へ、ライトでは淡い色へ寄せて、
     * 文字とのコントラストを確保する(可読性優先)。
     */
    private val tint: Int = run {
        val base = ContextCompat.getColor(context, R.color.glass_tint)
        val target: Int
        val amount: Float
        if (night) {
            target = 0xFF0E2238.toInt()
            amount = when (variant) {
                Variant.DRAWER, Variant.PANEL, Variant.DIALOG -> 0.86f
                Variant.SELECTED -> 0.55f
                Variant.CHROME -> 0.55f
            }
        } else {
            target = 0xFFFFFFFF.toInt()
            amount = when (variant) {
                Variant.DRAWER, Variant.PANEL, Variant.DIALOG -> 0.80f
                Variant.SELECTED -> 0.55f
                Variant.CHROME -> 0.48f
            }
        }
        fun mix(a: Int, b: Int) = (a + (b - a) * amount).toInt()
        Color.rgb(
            mix(Color.red(base), Color.red(target)),
            mix(Color.green(base), Color.green(target)),
            mix(Color.blue(base), Color.blue(target))
        )
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var shader: RuntimeShader? = null
    private var glBitmap: android.graphics.Bitmap? = null
    private var glW = 0
    private var glH = 0
    private var node: RenderNode? = null
    private var nodeW = 0
    private var nodeH = 0

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val inset = if (variant == Variant.SELECTED) {
            RectF(
                b.left + 4f * density, b.top + 2f * density,
                b.right - 4f * density, b.bottom - 2f * density
            )
        } else {
            RectF(b)
        }
        val radius = variant.radiusDp * density
        val sdk = Build.VERSION.SDK_INT
        // 選んだ種類をこの端末で使える最も近い経路へ落とし、失敗したら
        // 下位経路を順に試す。真っ黒にはせず、最後はグラデーションへ縮退
        val routes = listOf(
            GlassShaderType.AGSL, GlassShaderType.RENDER_EFFECT, GlassShaderType.OPENGL
        ).dropWhile { it != shaderType.effective(sdk) }
        var drawn = false
        for (route in routes) {
            drawn = when (route) {
                GlassShaderType.AGSL ->
                    Build.VERSION.SDK_INT >= 33 && drawShader(canvas, inset, radius)
                GlassShaderType.RENDER_EFFECT ->
                    Build.VERSION.SDK_INT >= 31 && drawBlurredNode(canvas, inset, radius)
                else -> drawGlBitmap(canvas, inset, radius)
            }
            if (drawn) break
        }
        if (!drawn) drawFallback(canvas, inset, radius)
        drawEdges(canvas, inset, radius)
    }

    /** API 33+: AGSLでティント+反射帯+粒状感+彩度ブーストを描く */
    @RequiresApi(33)
    private fun drawShader(canvas: Canvas, rect: RectF, radius: Float): Boolean {
        return try {
            val s = shader ?: RuntimeShader(AGSL).also { shader = it }
            s.setFloatUniform("size", rect.width(), rect.height())
            s.setFloatUniform(
                "tint",
                Color.red(tint) / 255f, Color.green(tint) / 255f,
                Color.blue(tint) / 255f, variant.alpha
            )
            s.setFloatUniform("radius", radius)
            s.setFloatUniform("dark", if (night) 1f else 0f)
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

    /** API 31〜32: 光の塊をRenderNodeへ描き、ぼかし+彩度を掛けて合成する */
    @RequiresApi(31)
    private fun drawBlurredNode(canvas: Canvas, rect: RectF, radius: Float): Boolean {
        if (!canvas.isHardwareAccelerated) return false
        return try {
            val w = rect.width().toInt().coerceAtLeast(1)
            val h = rect.height().toInt().coerceAtLeast(1)
            val n = node?.takeIf { nodeW == w && nodeH == h } ?: RenderNode("glass").also {
                node = it; nodeW = w; nodeH = h
                it.setPosition(0, 0, w, h)
                val blur = 4f * density
                val saturation = android.graphics.ColorMatrix().apply { setSaturation(0.72f) }
                it.setRenderEffect(
                    RenderEffect.createChainEffect(
                        RenderEffect.createColorFilterEffect(
                            android.graphics.ColorMatrixColorFilter(saturation)
                        ),
                        RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP)
                    )
                )
                val c = it.beginRecording(w, h)
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                // ティント面
                p.color = Color.argb(
                    (variant.alpha * 255).toInt(),
                    Color.red(tint), Color.green(tint), Color.blue(tint)
                )
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                // 左上から差す光の塊(ぼかしで散らす)
                p.color = Color.argb(if (night) 46 else 92, 255, 255, 255)
                c.drawOval(-w * 0.3f, -h * 0.9f, w * 0.75f, h * 0.55f, p)
                p.color = Color.argb(if (night) 30 else 56, 255, 255, 255)
                c.drawOval(w * 0.45f, -h * 0.7f, w * 1.25f, h * 0.35f, p)
                // 斜めの反射帯(ぼかしで柔らかくする)
                p.color = Color.argb(if (night) 40 else 72, 255, 255, 255)
                val band = android.graphics.Path().apply {
                    moveTo(w * 0.08f, h.toFloat())
                    lineTo(w * 0.42f, 0f)
                    lineTo(w * 0.58f, 0f)
                    lineTo(w * 0.24f, h.toFloat())
                    close()
                }
                c.drawPath(band, p)
                p.color = Color.argb(if (night) 24 else 44, 255, 255, 255)
                val band2 = android.graphics.Path().apply {
                    moveTo(w * 0.62f, h.toFloat())
                    lineTo(w * 0.86f, 0f)
                    lineTo(w * 0.94f, 0f)
                    lineTo(w * 0.70f, h.toFloat())
                    close()
                }
                c.drawPath(band2, p)
                // ティントの重ね: 上は淡く、下は深い色をもう1層
                p.shader = LinearGradient(
                    0f, 0f, 0f, h.toFloat(),
                    Color.argb(if (night) 26 else 44, 255, 255, 255),
                    Color.argb(if (night) 64 else 40, 24, 84, 170),
                    Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                p.shader = null
                // Aero風の斜め反射帯ペア: 広い帯に細い筋を寄り添わせる
                p.color = Color.argb(if (night) 34 else 58, 255, 255, 255)
                val stripe = android.graphics.Path().apply {
                    moveTo(w * 0.02f, h.toFloat())
                    lineTo(w * 0.34f, 0f)
                    lineTo(w * 0.50f, 0f)
                    lineTo(w * 0.18f, h.toFloat())
                    close()
                }
                c.drawPath(stripe, p)
                p.color = Color.argb(if (night) 64 else 110, 255, 255, 255)
                val stripeThin = android.graphics.Path().apply {
                    moveTo(w * 0.20f, h.toFloat())
                    lineTo(w * 0.52f, 0f)
                    lineTo(w * 0.56f, 0f)
                    lineTo(w * 0.24f, h.toFloat())
                    close()
                }
                c.drawPath(stripeThin, p)
                // 内側の影: 下端と右端を沈めて面取りの厚みを出す
                p.shader = LinearGradient(
                    0f, h * 0.55f, 0f, h.toFloat(),
                    Color.TRANSPARENT,
                    Color.argb(if (night) 72 else 52, 16, 44, 96),
                    Shader.TileMode.CLAMP
                )
                c.drawRect(0f, h * 0.55f, w.toFloat(), h.toFloat(), p)
                p.shader = LinearGradient(
                    w * 0.82f, 0f, w.toFloat(), 0f,
                    Color.TRANSPARENT,
                    Color.argb(if (night) 48 else 34, 16, 44, 96),
                    Shader.TileMode.CLAMP
                )
                c.drawRect(w * 0.82f, 0f, w.toFloat(), h.toFloat(), p)
                p.shader = null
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
        val bmp = glBitmap?.takeIf { glW == w && glH == h } ?: GlassGlRenderer.render(
            w, h,
            Color.red(tint) / 255f, Color.green(tint) / 255f,
            Color.blue(tint) / 255f, variant.alpha,
            radius, night
        )?.also { glBitmap = it; glW = w; glH = h } ?: return false
        canvas.drawBitmap(bmp, null, rect, paint)
        return true
    }

    /** 縮退: 同じ色味のグラデーション+反射帯だけを描く */
    private fun drawFallback(canvas: Canvas, rect: RectF, radius: Float) {
        val top = Color.argb(
            (variant.alpha * 255).toInt(),
            Color.red(tint), Color.green(tint), Color.blue(tint)
        )
        val bottom = Color.argb(
            (variant.alpha * 0.72f * 255).toInt(),
            Color.red(tint), Color.green(tint), Color.blue(tint)
        )
        paint.shader = LinearGradient(
            rect.left, rect.top, rect.left, rect.bottom,
            top, bottom, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = null
        // 斜めの反射帯
        paint.color = Color.argb(if (night) 26 else 52, 255, 255, 255)
        val band = android.graphics.Path().apply {
            moveTo(rect.left + rect.width() * 0.08f, rect.bottom)
            lineTo(rect.left + rect.width() * 0.42f, rect.top)
            lineTo(rect.left + rect.width() * 0.58f, rect.top)
            lineTo(rect.left + rect.width() * 0.24f, rect.bottom)
            close()
        }
        canvas.save()
        if (radius > 0f) {
            val clip = android.graphics.Path().apply {
                addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW)
            }
            canvas.clipPath(clip)
        }
        canvas.drawPath(band, paint)
        // 細い筋を寄り添わせたAero風の反射帯ペア
        paint.color = Color.argb(if (night) 58 else 96, 255, 255, 255)
        val thin = android.graphics.Path().apply {
            moveTo(rect.left + rect.width() * 0.26f, rect.bottom)
            lineTo(rect.left + rect.width() * 0.60f, rect.top)
            lineTo(rect.left + rect.width() * 0.64f, rect.top)
            lineTo(rect.left + rect.width() * 0.30f, rect.bottom)
            close()
        }
        canvas.drawPath(thin, paint)
        // 内側の影(下端)
        paint.shader = LinearGradient(
            rect.left, rect.top + rect.height() * 0.55f, rect.left, rect.bottom,
            Color.TRANSPARENT,
            Color.argb(if (night) 64 else 44, 16, 44, 96),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(rect, paint)
        paint.shader = null
        canvas.restore()
    }

    /**
     * 二重の縁取りと面取り(Aeroのウィンドウ枠)。
     * 外側に引き締まった縁、内側に白いハイライトを回し、
     * 光源(左上)側は明るく、影側(右下)は内側の影で沈める。
     */
    private fun drawEdges(canvas: Canvas, rect: RectF, radius: Float) {
        val w = (1f * density).coerceAtLeast(1f)
        edgePaint.strokeWidth = w
        // 外側の縁(全周)。ヘッダーは上下だけが画面端に接するので線で引く
        edgePaint.color = edge
        if (variant == Variant.PANEL || variant == Variant.DIALOG || variant == Variant.SELECTED) {
            val outer = RectF(rect.left + w / 2, rect.top + w / 2, rect.right - w / 2, rect.bottom - w / 2)
            canvas.drawRoundRect(outer, radius, radius, edgePaint)
        } else {
            canvas.drawLine(rect.left, rect.top + w / 2, rect.right, rect.top + w / 2, edgePaint)
            canvas.drawLine(rect.left, rect.bottom - w / 2, rect.right, rect.bottom - w / 2, edgePaint)
            if (variant == Variant.DRAWER) {
                canvas.drawLine(rect.left + w / 2, rect.top, rect.left + w / 2, rect.bottom, edgePaint)
            }
        }
        // 内側のハイライト(上端と左端=光側)
        edgePaint.color = edgeHighlight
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
        // 内側の影(下端と右端=影側)。面取りの厚み
        edgePaint.color = Color.argb(if (night) 110 else 84, 16, 44, 96)
        canvas.drawLine(
            rect.left + radius, rect.bottom - w * 1.5f,
            rect.right - radius, rect.bottom - w * 1.5f, edgePaint
        )
        if (variant == Variant.PANEL || variant == Variant.DIALOG || variant == Variant.SELECTED) {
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
        glBitmap = null
    }

    companion object {
        /**
         * ティント+反射帯+粒状感。白濁させず、透明感と色を残す。
         * saturate相当として、輝度から離れる方向へ色を押し出す。
         */
        private const val AGSL = """
            uniform float2 size;
            uniform float4 tint;
            uniform float radius;
            uniform float dark;

            float hash(float2 p) {
                return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453);
            }

            float roundedBox(float2 p, float2 b, float r) {
                float2 q = abs(p) - b + r;
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
            }

            half4 main(float2 coord) {
                float2 uv = coord / size;
                // 角丸マスク
                float d = roundedBox(coord - size * 0.5, size * 0.5, radius);
                float mask = 1.0 - smoothstep(-0.75, 0.75, d);
                if (mask <= 0.0) return half4(0.0);

                // 彩度を落とす: 輝度へ寄せて淡く澄んだ色にする
                float lum = dot(tint.rgb, float3(0.299, 0.587, 0.114));
                float3 col = clamp(lum + (tint.rgb - lum) * 0.72, 0.0, 1.0);

                // ティントの重ね: 上は淡く白寄り、下は深いティントをもう1層
                col = mix(col, float3(1.0), (1.0 - uv.y) * mix(0.12, 0.05, dark));
                col = mix(col, col * float3(0.72, 0.86, 1.08), uv.y * 0.55);
                // 上が明るく下が沈む縦グラデーション
                float grad = mix(1.16, 0.80, uv.y);
                col *= grad;

                // 左上から差す柔らかい光
                float glow = exp(-2.6 * length((uv - float2(0.18, -0.25)) * float2(1.0, 1.6)));
                col += glow * mix(0.16, 0.07, dark);

                // 斜めの反射帯。屈折っぽく帯をわずかに歪ませる
                float warp = sin(uv.y * 9.0 + uv.x * 3.0) * 0.012
                           + sin(uv.x * 14.0) * 0.006;
                float bandPos = uv.x * 0.72 + uv.y * 0.28 + warp;
                // Aero風の斜め反射帯ペア: 広い帯+寄り添う細い筋。
                // 反射部分は少し白く不透明にする
                float band = exp(-42.0 * pow(bandPos - 0.34, 2.0));
                col += band * mix(0.17, 0.09, dark);
                float stripe = exp(-420.0 * pow(bandPos - 0.455, 2.0));
                col += stripe * mix(0.20, 0.11, dark);
                float band2 = exp(-90.0 * pow(bandPos - 0.80, 2.0));
                col += band2 * mix(0.08, 0.045, dark);

                // コースティクス風の淡い光の溜まり
                float caustic = pow(abs(sin(uv.x * 12.0 + sin(uv.y * 8.0) * 1.6)
                                      * sin(uv.y * 10.0 + sin(uv.x * 6.0) * 1.4)), 3.0);
                col += caustic * mix(0.05, 0.025, dark);

                // 縁のフレネル光と、縁での色収差
                float edgeGlow = smoothstep(14.0, 0.0, -d);
                col += edgeGlow * mix(0.10, 0.06, dark);
                col.r += edgeGlow * 0.03;
                col.b += edgeGlow * 0.05;

                // すりガラスの粒状感(ごく弱く)
                float grain = hash(floor(coord)) - 0.5;
                col += grain * 0.04;

                // 内側の影と面取り: 下端・右端を沈め、上端・左端を光らせる
                float innerBottom = smoothstep(18.0, 0.0, size.y - coord.y);
                float innerRight = smoothstep(14.0, 0.0, size.x - coord.x);
                col *= 1.0 - innerBottom * mix(0.20, 0.26, dark);
                col *= 1.0 - innerRight * mix(0.12, 0.16, dark);
                float innerLeft = smoothstep(10.0, 0.0, coord.x);
                col += innerLeft * mix(0.06, 0.03, dark);

                float a = tint.a * mask;
                a = max(a, (band * 0.30 + stripe * 0.38) * mask);
                // 上端のハイライトで縁を立てる
                float topEdge = 1.0 - smoothstep(0.0, 2.0, coord.y);
                col = mix(col, float3(1.0), topEdge * mix(0.35, 0.18, dark));
                a = max(a, topEdge * 0.55 * mask);

                return half4(half3(col * a), half(a));
            }
        """
    }
}
