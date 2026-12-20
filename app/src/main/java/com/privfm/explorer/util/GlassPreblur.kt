// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.util

import android.graphics.Bitmap
import kotlin.math.roundToInt

/**
 * 背後像のプリブラー(CPU版、5.5.19)。AGSL(API 33+)と
 * RenderEffect(API 31〜32)経路用。OpenGL経路はFBOで同じ計算をする
 * (GlassGlRenderer)。
 *
 * σとベベル用の0.65σの2段を作り、シェーダーはベベルゾーンで
 * ブレンドするだけにする。作業解像度はσで決め(GlassBlur.workScale)、
 * 縮小は箱型平均でアンチエイリアスしてから分離ガウスを掛ける。
 */
object GlassPreblur {

    class Result(
        /** σのプリブラー(中央部用) */
        val blur: Bitmap,
        /** 0.65σのプリブラー(ベベル部用) */
        val sharp: Bitmap,
        /** 画面px→プリブラーテクセルの倍率 */
        val scale: Float
    )

    fun create(
        backdrop: Bitmap,
        blurDp: Float,
        density: Float,
        backdropScale: Float
    ): Result {
        if (blurDp <= 0f) return Result(backdrop, backdrop, backdropScale)
        val scale = GlassBlur.workScale(blurDp, density, backdropScale)
        val ratio = scale / backdropScale
        val workW = (backdrop.width * ratio).roundToInt().coerceAtLeast(1)
        val workH = (backdrop.height * ratio).roundToInt().coerceAtLeast(1)
        val downsampled = workW < backdrop.width || workH < backdrop.height

        val src = IntArray(backdrop.width * backdrop.height)
        backdrop.getPixels(src, 0, backdrop.width, 0, 0, backdrop.width, backdrop.height)
        val base = if (downsampled) {
            GlassBlur.downsampleBox(src, backdrop.width, backdrop.height, workW, workH)
        } else {
            src
        }
        val sigmaWork = GlassBlur.sigmaScreen(blurDp, density) * scale
        val already = GlassBlur.downsampleSigmaWork(downsampled)
        val blurPixels = GlassBlur.gaussianSeparable(
            base, workW, workH, GlassBlur.gaussianSigma(sigmaWork, already)
        )
        val sharpPixels = GlassBlur.gaussianSeparable(
            base, workW, workH,
            GlassBlur.gaussianSigma(sigmaWork * GlassBlur.BEVEL_BLUR_FACTOR, already)
        )
        return Result(
            bitmapOf(blurPixels, workW, workH),
            bitmapOf(sharpPixels, workW, workH),
            scale
        )
    }

    private fun bitmapOf(pixels: IntArray, w: Int, h: Int): Bitmap =
        Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
}
