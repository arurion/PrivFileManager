// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.util

import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 高度ガラスのぼかしの数学(5.5.19)。
 *
 * 5.5.18までは背後キャプチャ(0.5倍)を21タップで直接サンプルしていたが、
 * ぼかしを大きくするとタップ間隔がテクセルに対して広すぎて、タップ間の
 * 画素を読まない疎サンプリングになり、文字やアイコンの高周波成分が
 * 折り返してゴースト・円盤状の滲みになっていた。
 *
 * 5.5.19では背後像を事前にぼかした画像(プリブラー)を作り、ガラス
 * シェーダーはそれを1〜3回サンプルするだけにする。ぼかし本体は
 * 分離ガウス(横→縦2パス、バイリニア併合タップ)+σに応じた適応
 * ダウンサンプリング。原則は「ぼかしの作業解像度はσで決める。
 * 合成(屈折・縁)の解像度は密度で決める。分離する」。
 *
 * 平均はsRGB値のまま行う。リニア化すると明点のエネルギーが保存されて
 * ハローが明るく広くなり、「遠くの電灯」方向へ強まるため採用しない。
 */
object GlassBlur {

    /**
     * ぼかし半径(dp)からσ(画面px)への換算。5.5.18の21タップは
     * 刻みd=0.62*blurPxの二項ガウスでσ=dだったため、同じ係数を保つと
     * 既定4.0dpの見た目がほぼ不変になる(支持範囲が2σ→3σになる分だけ
     * 裾がわずかに広がる)。
     */
    const val SIGMA_FACTOR = 0.62f

    /** ベベル部ではぼかしをこの倍率まで弱める(従来の1.0-0.35*bevelZone) */
    const val BEVEL_BLUR_FACTOR = 0.65f

    /** 作業解像度でのσの目標上限(テクセル)。タップ間隔を密に保つ */
    const val TARGET_SIGMA_WORK = 2.0f

    fun sigmaScreen(blurDp: Float, density: Float): Float =
        SIGMA_FACTOR * blurDp * density

    /**
     * プリブラーの作業スケール(画面px→作業テクセル)。
     * σ_work = σ_screen * scale が約[TARGET_SIGMA_WORK]以下に収まるよう
     * 下げるが、背後キャプチャ倍率([backdropScale])よりは上げない。
     * 高密度端末でもσが比例して大きいため作業サイズはほぼ増えない。
     */
    fun workScale(blurDp: Float, density: Float, backdropScale: Float): Float {
        val sigma = sigmaScreen(blurDp, density)
        if (sigma <= 0f) return backdropScale
        return min(backdropScale, TARGET_SIGMA_WORK / sigma).coerceAtLeast(0.01f)
    }

    /**
     * ダウンサンプリング(箱型平均)が既に加えたぼかしのσ(作業テクセル)。
     * 箱の幅は作業テクセルで1なのでσ=1/sqrt(12)≈0.29。分離ガウス側は
     * 二乗差で差し引いて、合計のσが目標と合うようにする。
     * 縮小していない(作業解像度=キャプチャ解像度)場合は0。
     */
    fun downsampleSigmaWork(downsampled: Boolean): Float =
        if (downsampled) 0.29f else 0f

    /** 目標σから既存のぼかし分を差し引いた、分離ガウスで加えるσ */
    fun gaussianSigma(sigmaWork: Float, alreadySigma: Float): Float {
        val rest = sigmaWork * sigmaWork - alreadySigma * alreadySigma
        return if (rest <= 0f) 0f else sqrt(rest)
    }

    /**
     * 分離ガウスのバイリニア併合タップ。中心からの距離(テクセル)と
     * 重みの組を距離0から順に返す。±3σまでを離散ガウスで重み付けし、
     * 隣り合うタップ同士をバイリニア補間の位置へ併合するので、
     * フェッチ数は素朴な畳み込みの約半分になる。重みの合計は1。
     */
    fun mergedTaps(sigma: Float): List<Pair<Float, Float>> {
        if (sigma <= 0f) return listOf(0f to 1f)
        val radius = max(1, ceil(3f * sigma).toInt())
        val weights = FloatArray(radius + 1) { i ->
            exp(-(i * i).toFloat() / (2f * sigma * sigma))
        }
        var total = weights[0]
        for (i in 1..radius) total += 2f * weights[i]
        val taps = mutableListOf(0f to weights[0] / total)
        var i = 1
        while (i <= radius) {
            if (i == radius) {
                taps += i.toFloat() to weights[i] / total
            } else {
                val w = weights[i] + weights[i + 1]
                val offset = (weights[i] * i + weights[i + 1] * (i + 1)) / w
                taps += offset to w / total
            }
            i += 2
        }
        return taps
    }

    /**
     * 箱型平均による縮小(アンチエイリアス付きダウンサンプリング)。
     * 出力画素ごとに、対応する入力矩形を面積重みで平均する。
     * 単純なバイリニア縮小と違い高周波を折り返さない。
     * 入力はARGBのIntArray、出力も同じ形式。
     */
    fun downsampleBox(
        src: IntArray, srcW: Int, srcH: Int, dstW: Int, dstH: Int
    ): IntArray {
        require(src.size >= srcW * srcH)
        val dst = IntArray(dstW * dstH)
        val scaleX = srcW.toFloat() / dstW
        val scaleY = srcH.toFloat() / dstH
        for (y in 0 until dstH) {
            val y0 = y * scaleY
            val y1 = y0 + scaleY
            val syStart = y0.toInt().coerceIn(0, srcH - 1)
            val syEnd = ceil(y1).toInt().coerceIn(syStart + 1, srcH)
            for (x in 0 until dstW) {
                val x0 = x * scaleX
                val x1 = x0 + scaleX
                val sxStart = x0.toInt().coerceIn(0, srcW - 1)
                val sxEnd = ceil(x1).toInt().coerceIn(sxStart + 1, srcW)
                var r = 0f; var g = 0f; var b = 0f; var a = 0f; var wSum = 0f
                for (sy in syStart until syEnd) {
                    val wy = min(y1, sy + 1f) - max(y0, sy.toFloat())
                    if (wy <= 0f) continue
                    val row = sy * srcW
                    for (sx in sxStart until sxEnd) {
                        val wx = min(x1, sx + 1f) - max(x0, sx.toFloat())
                        if (wx <= 0f) continue
                        val w = wx * wy
                        val p = src[row + sx]
                        a += ((p ushr 24) and 0xFF) * w
                        r += ((p ushr 16) and 0xFF) * w
                        g += ((p ushr 8) and 0xFF) * w
                        b += (p and 0xFF) * w
                        wSum += w
                    }
                }
                val inv = if (wSum > 0f) 1f / wSum else 0f
                dst[y * dstW + x] = argb(a * inv, r * inv, g * inv, b * inv)
            }
        }
        return dst
    }

    /**
     * 分離ガウスぼかし(CPU版。AGSL/RenderEffect経路のプリブラー用)。
     * 横→縦の2パスで、端はCLAMP。入力はARGBのIntArray。
     */
    fun gaussianSeparable(src: IntArray, w: Int, h: Int, sigma: Float): IntArray {
        if (sigma <= 0f || w <= 0 || h <= 0) return src.copyOf(w * h)
        val radius = max(1, ceil(3f * sigma).toInt())
        val kernel = FloatArray(radius + 1) { i ->
            exp(-(i * i).toFloat() / (2f * sigma * sigma))
        }
        var total = kernel[0]
        for (i in 1..radius) total += 2f * kernel[i]
        for (i in kernel.indices) kernel[i] /= total

        // チャンネルをfloatへ展開してから2パス掛ける(sRGB値のまま平均)
        val channels = Array(4) { FloatArray(w * h) }
        for (i in 0 until w * h) {
            val p = src[i]
            channels[0][i] = ((p ushr 24) and 0xFF).toFloat()
            channels[1][i] = ((p ushr 16) and 0xFF).toFloat()
            channels[2][i] = ((p ushr 8) and 0xFF).toFloat()
            channels[3][i] = (p and 0xFF).toFloat()
        }
        val tmp = Array(4) { FloatArray(w * h) }
        // 横パス
        for (c in 0..3) {
            val s = channels[c]; val d = tmp[c]
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    var acc = s[row + x] * kernel[0]
                    for (i in 1..radius) {
                        val xl = max(x - i, 0)
                        val xr = min(x + i, w - 1)
                        acc += (s[row + xl] + s[row + xr]) * kernel[i]
                    }
                    d[row + x] = acc
                }
            }
        }
        // 縦パス
        val out = IntArray(w * h)
        val acc = FloatArray(4)
        for (y in 0 until h) {
            for (x in 0 until w) {
                for (c in 0..3) {
                    val s = tmp[c]
                    var v = s[y * w + x] * kernel[0]
                    for (i in 1..radius) {
                        val yu = max(y - i, 0)
                        val yd = min(y + i, h - 1)
                        v += (s[yu * w + x] + s[yd * w + x]) * kernel[i]
                    }
                    acc[c] = v
                }
                out[y * w + x] = argb(acc[0], acc[1], acc[2], acc[3])
            }
        }
        return out
    }

    private fun argb(a: Float, r: Float, g: Float, b: Float): Int {
        fun ch(v: Float) = v.toInt().coerceIn(0, 255)
        return (ch(a + 0.5f) shl 24) or (ch(r + 0.5f) shl 16) or
            (ch(g + 0.5f) shl 8) or ch(b + 0.5f)
    }
}
