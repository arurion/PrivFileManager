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
 * 高度なガラス(5.5.7)の面。
 *
 * tinted-glassの3点セット(alpha付きティント + 小さめのぼかし + saturate)に
 * 縁のハイライトを加えた表現を、枠・ドロワー・ポップオーバー・選択行だけに使う。
 * 本体(一覧の背後)には掛けないので、スクロール性能と可読性は落とさない。
 *
 * - API 33以降: AGSL/RuntimeShader。ティントの彩度ブースト、斜めの反射帯、
 *   細かい粒状感、上下の縁ハイライトを1枚のシェーダーで描く
 * - API 31〜32: RenderNodeへ柔らかい光の塊を描き、RenderEffectの
 *   ぼかし(4dp相当)+彩度ブーストを掛けてから合成する
 * - API 31未満: OpenGL(GLSL ES)のオフスクリーン描画をBitmap化して貼る
 *   (GlassGlRenderer)。背後のぼかしだけは無い。失敗したら軽量へ縮退
 *
 * 描画に失敗した環境(LayoutLib等)では、同じ色味のグラデーションへ縮退する。
 */
class GlassDrawable(
    context: Context,
    private val variant: Variant
) : Drawable() {

    enum class Variant(val alpha: Float, val radiusDp: Float) {
        CHROME(0.34f, 0f),
        DRAWER(0.86f, 0f),
        PANEL(0.90f, 8f),
        SELECTED(0.54f, 4f)
    }

    private val density = context.resources.displayMetrics.density
    private val tint = ContextCompat.getColor(context, R.color.glass_tint)
    private val edgeHighlight = ContextCompat.getColor(context, R.color.chrome_edge_highlight)
    private val edge = ContextCompat.getColor(context, R.color.chrome_edge)
    private val night = (context.resources.configuration.uiMode and
        android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES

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
        val drawn = when {
            Build.VERSION.SDK_INT >= 33 -> drawShader(canvas, inset, radius)
            Build.VERSION.SDK_INT >= 31 -> drawBlurredNode(canvas, inset, radius)
            else -> drawGlBitmap(canvas, inset, radius)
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
                val saturation = android.graphics.ColorMatrix().apply { setSaturation(1.35f) }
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
                // 下側の沈み
                p.color = Color.argb(if (night) 36 else 22, 20, 60, 120)
                c.drawRect(0f, h * 0.72f, w.toFloat(), h.toFloat(), p)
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
        canvas.restore()
    }

    /** 縁のハイライト: 上端は光、下端と左右は影側の縁 */
    private fun drawEdges(canvas: Canvas, rect: RectF, radius: Float) {
        val w = (1f * density).coerceAtLeast(1f)
        edgePaint.strokeWidth = w
        edgePaint.color = edgeHighlight
        canvas.drawLine(
            rect.left + radius, rect.top + w / 2,
            rect.right - radius, rect.top + w / 2, edgePaint
        )
        edgePaint.color = edge
        canvas.drawLine(
            rect.left + radius, rect.bottom - w / 2,
            rect.right - radius, rect.bottom - w / 2, edgePaint
        )
        if (variant == Variant.DRAWER) {
            canvas.drawLine(
                rect.left + w / 2, rect.top,
                rect.left + w / 2, rect.bottom, edgePaint
            )
        }
        if (variant == Variant.SELECTED || variant == Variant.PANEL) {
            edgePaint.color = Color.argb(160, Color.red(tint), Color.green(tint), Color.blue(tint))
            val r = RectF(rect.left + w / 2, rect.top + w / 2, rect.right - w / 2, rect.bottom - w / 2)
            canvas.drawRoundRect(r, radius, radius, edgePaint)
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

                // saturate(135%)相当: 輝度から離す
                float lum = dot(tint.rgb, float3(0.299, 0.587, 0.114));
                float3 col = clamp(lum + (tint.rgb - lum) * 1.45, 0.0, 1.0);

                // 上が明るく下が沈む縦グラデーション
                float grad = mix(1.16, 0.80, uv.y);
                col *= grad;

                // 左上から差す柔らかい光
                float glow = exp(-2.6 * length((uv - float2(0.18, -0.25)) * float2(1.0, 1.6)));
                col += glow * mix(0.22, 0.11, dark);

                // 斜めの反射帯。屈折っぽく帯をわずかに歪ませる
                float warp = sin(uv.y * 9.0 + uv.x * 3.0) * 0.012
                           + sin(uv.x * 14.0) * 0.006;
                float bandPos = uv.x * 0.72 + uv.y * 0.28 + warp;
                float band = exp(-90.0 * pow(bandPos - 0.34, 2.0));
                col += band * mix(0.15, 0.08, dark);
                float band2 = exp(-160.0 * pow(bandPos - 0.78, 2.0));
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

                float a = tint.a * mask;
                // 上端のハイライトで縁を立てる
                float topEdge = 1.0 - smoothstep(0.0, 2.0, coord.y);
                col = mix(col, float3(1.0), topEdge * mix(0.35, 0.18, dark));
                a = max(a, topEdge * 0.55 * mask);

                return half4(half3(col * a), half(a));
            }
        """
    }
}
