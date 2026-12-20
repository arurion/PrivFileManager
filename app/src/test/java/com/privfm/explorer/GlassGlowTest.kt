// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer

import com.privfm.explorer.util.GlassTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 文字グロー(5.5.25)。文字色によらず白いグローだが、
 * パラメータは文字色で別々に持つ。明色文字(ダーク)は
 * 白同士で輪郭が膨らまないよう半径とalphaを絞った1層の影。
 * 暗色文字(ライト)は1層の影では淡い面に溶けて見えないため、
 * 字形をぼかした白を重ね描きするハローで、半径と重ね回数の
 * 両方が強さで増えること。
 */
class GlassGlowTest {

    private fun alpha(argb: Int) = argb ushr 24
    private fun rgb(argb: Int) = argb and 0xFFFFFF

    @Test fun darkTextGetsWhiteGlow() {
        val argb = GlassTheme.captionGlowArgb(lightText = false, haloScale = 1f)
        assertEquals(0xFFFFFF, rgb(argb))
        assertEquals(0xFF, alpha(argb))
    }

    @Test fun lightTextAlsoGetsWhiteGlow() {
        val argb = GlassTheme.captionGlowArgb(lightText = true, haloScale = 1f)
        assertEquals(0xFFFFFF, rgb(argb))
        // ダークは白同士の膨らみを抑えるためalphaを絞る
        assertEquals(0x8C, alpha(argb))
    }

    @Test fun alphaCapsAtMax() {
        assertEquals(0xFF, alpha(GlassTheme.captionGlowArgb(false, 3f)))
        assertEquals(0xCC, alpha(GlassTheme.captionGlowArgb(true, 3f)))
        // 弱める方向でも効く(25%で約半分の濃さ)
        assertTrue(alpha(GlassTheme.captionGlowArgb(false, 0.25f)) < 0x80)
        assertTrue(alpha(GlassTheme.captionGlowArgb(true, 0.25f)) < 0x50)
    }

    @Test fun radiusDiffersByTextColor() {
        // ダーク(明色文字)は半径を絞ってモヤつきを抑える
        assertEquals(1.7f, GlassTheme.captionGlowRadiusDp(true, 1f), 0.0001f)
        assertTrue(GlassTheme.captionGlowRadiusDp(true, 3f) <= 3.0f)
        // ライト(暗色文字)は重ね描きハローのぼかし半径
        assertEquals(3.0f, GlassTheme.captionGlowRadiusDp(false, 1f), 0.0001f)
        // 300%は3.0×√3≒5.196で、上限5.2dpの手前
        assertEquals(5.196f, GlassTheme.captionGlowRadiusDp(false, 3f), 0.001f)
        assertTrue(
            GlassTheme.captionGlowRadiusDp(false, 0.5f) <
                GlassTheme.captionGlowRadiusDp(false, 1f)
        )
        assertEquals(0f, GlassTheme.captionGlowRadiusDp(true, 0f), 0.0001f)
        assertEquals(0f, GlassTheme.captionGlowRadiusDp(false, 0f), 0.0001f)
    }

    @Test fun haloPassesGrowWithScale() {
        assertEquals(0, GlassTheme.captionGlowPasses(0f))
        assertEquals(2, GlassTheme.captionGlowPasses(0.25f))
        assertEquals(4, GlassTheme.captionGlowPasses(1f))
        // 300%でも頭打ちで、帯状に融合するほど重ねない
        assertEquals(6, GlassTheme.captionGlowPasses(3f))
        assertTrue(GlassTheme.HALO_PASS_ALPHA >= 0xE0)
    }

    @Test fun lightTextDetectionByColor() {
        // 深いネイビーと副次テキスト(ライト)は暗色文字
        assertFalse(GlassTheme.isLightTextColor(0xFF0F172A.toInt()))
        assertFalse(GlassTheme.isLightTextColor(0xFF3D5A78.toInt()))
        // ダークの本文・副次テキストは明色文字
        assertTrue(GlassTheme.isLightTextColor(0xFFEAF5FF.toInt()))
        assertTrue(GlassTheme.isLightTextColor(0xFFA9C3DE.toInt()))
        assertTrue(GlassTheme.isLightTextColor(0xFFFFFFFF.toInt()))
    }
}
