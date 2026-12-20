// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer

import com.privfm.explorer.util.GlassTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 文字グロー(5.5.23)。文字色によらず白いグローで、
 * CSS 2層の文字際の不透明度を1層で確保すること、
 * 半径は文字の輪郭に沿う範囲に抑え、強くしても帯状に
 * 融合しないこと。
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
        assertEquals(0xF2, alpha(argb))
    }

    @Test fun alphaCapsAtMax() {
        assertEquals(0xFF, alpha(GlassTheme.captionGlowArgb(false, 3f)))
        assertEquals(0xFA, alpha(GlassTheme.captionGlowArgb(true, 3f)))
        // 弱める方向でも効く(25%で約半分の濃さ)
        assertTrue(alpha(GlassTheme.captionGlowArgb(false, 0.25f)) < 0x80)
    }

    @Test fun radiusStaysAroundGlyphs() {
        // 半径を絞って芯を濃くする(CSS 2層の2px/.68の芯に寄せる)
        assertEquals(3.2f, GlassTheme.captionGlowRadiusDp(1f), 0.0001f)
        // 上限300%でも5.5dp。広く薄いモヤモヤにしない
        assertEquals(5.5f, GlassTheme.captionGlowRadiusDp(3f), 0.0001f)
        assertTrue(GlassTheme.captionGlowRadiusDp(0.5f) < GlassTheme.captionGlowRadiusDp(1f))
        assertEquals(0f, GlassTheme.captionGlowRadiusDp(0f), 0.0001f)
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
