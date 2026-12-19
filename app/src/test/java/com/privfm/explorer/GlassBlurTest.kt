// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer

import com.privfm.explorer.util.GlassBlur
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

/** 高度ガラスのプリブラー(5.5.19)。σ換算と作業解像度、カーネルの性質 */
class GlassBlurTest {

    // 実機TAB-A05-BA1はdensity 1.5(240dpi)、背後キャプチャ0.5倍
    private val density = 1.5f
    private val backdropScale = 0.5f

    @Test fun sigmaMatchesPreviousKernel() {
        // 5.5.18の21タップは刻み0.62*blurPxの二項ガウスでσ=刻みだった
        assertEquals(0.62f * 4f * density, GlassBlur.sigmaScreen(4f, density), 0.0001f)
        assertEquals(0f, GlassBlur.sigmaScreen(0f, density), 0.0001f)
    }

    @Test fun workScaleKeepsSigmaWorkDense() {
        // 既定4dpではキャプチャ倍率が上限で、作業解像度は落とさない
        assertEquals(0.5f, GlassBlur.workScale(4f, density, backdropScale), 0.0001f)
        // 大きいぼかしではσ_workが目標以下に収まるよう作業解像度を下げる
        for (blur in floatArrayOf(8f, 12f, 20f)) {
            val scale = GlassBlur.workScale(blur, density, backdropScale)
            val sigmaWork = GlassBlur.sigmaScreen(blur, density) * scale
            assertTrue("blur=$blur sigmaWork=$sigmaWork", sigmaWork <= 2.0f + 0.0001f)
            assertTrue(scale < backdropScale)
        }
        // 高密度でも作業サイズ(画面比)はほぼ増えない
        val scaleHigh = GlassBlur.workScale(12f, 3.0f, backdropScale)
        assertTrue(scaleHigh < GlassBlur.workScale(12f, density, backdropScale))
        // ぼかし0では縮小しない
        assertEquals(backdropScale, GlassBlur.workScale(0f, density, backdropScale), 0.0001f)
    }

    @Test fun mergedTapsAreGaussian() {
        for (sigma in floatArrayOf(0.5f, 1.3f, 1.86f, 2.0f)) {
            val taps = GlassBlur.mergedTaps(sigma)
            // 重みの合計(中心+両側)は1
            var total = taps[0].second
            for (i in 1 until taps.size) total += 2f * taps[i].second
            assertEquals("sigma=$sigma", 1f, total, 0.0001f)
            // 距離は単調増加。重みは片側タップ同士では単調減少(輪状に
            // ならない)。併合タップは2タップ分なので中心より重いことがある
            for (i in 1 until taps.size) {
                assertTrue(taps[i].first > taps[i - 1].first)
                if (i >= 2) assertTrue(taps[i].second < taps[i - 1].second)
            }
            // 支持範囲は約3σまで
            assertTrue(taps.last().first <= 3f * sigma + 1f)
            // 分散はσ^2に近い(バイリニア併合の分だけ少しずれる)
            var variance = 0f
            for (i in 1 until taps.size) {
                variance += 2f * taps[i].second * taps[i].first * taps[i].first
            }
            assertEquals("sigma=$sigma", sigma, sqrt(variance), sigma * 0.15f)
        }
        assertEquals(listOf(0f to 1f), GlassBlur.mergedTaps(0f))
    }

    @Test fun gaussianSigmaSubtractsDownsample() {
        assertEquals(2f, GlassBlur.gaussianSigma(2f, 0f), 0.0001f)
        val rest = GlassBlur.gaussianSigma(2f, GlassBlur.downsampleSigmaWork(true))
        assertTrue(rest < 2f && rest > 1.9f)
        assertEquals(0f, GlassBlur.gaussianSigma(0.2f, 0.29f), 0.0001f)
    }

    @Test fun downsampleBoxAveragesArea() {
        // 4x4の市松を2x2へ縮小すると全て中間灰色になる(折り返さない)
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()
        val src = IntArray(16) { i -> if ((i % 4 + i / 4) % 2 == 0) black else white }
        val dst = GlassBlur.downsampleBox(src, 4, 4, 2, 2)
        for (p in dst) {
            val r = (p ushr 16) and 0xFF
            assertTrue("r=$r", r in 126..129)
        }
    }

    @Test fun gaussianSeparableSpreadsPoint() {
        // 中央の明点が単調に減る滲みになる(二重輪郭にならない)
        val w = 31; val h = 31
        val src = IntArray(w * h) { 0xFF000000.toInt() }
        src[15 * w + 15] = 0xFFFFFFFF.toInt()
        val dst = GlassBlur.gaussianSeparable(src, w, h, 2f)
        fun red(x: Int, y: Int) = (dst[y * w + x] ushr 16) and 0xFF
        var prev = red(15, 15)
        assertTrue(prev > 0)
        for (x in 16..24) {
            val v = red(x, 15)
            assertTrue("x=$x v=$v prev=$prev", v <= prev)
            prev = v
        }
        // エネルギーはほぼ保存される(端から遠いので漏れは小さい)
        var sum = 0
        for (p in dst) sum += (p ushr 16) and 0xFF
        assertTrue("sum=$sum", sum in 230..280)
    }
}
