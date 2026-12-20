// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer

import com.privfm.explorer.util.GlassTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 文字グロー(5.5.21)。色はテーマではなく文字色で決めること
 * (暗色文字には白いグロー、明色文字には暗色シャドウ)、
 * 半径は文字の輪郭に沿う範囲に抑え、強くしても帯状に
 * 融合しないこと。
 */
class GlassGlowTest {

    private fun alpha(argb: Int) = argb ushr 24
    private fun rgb(argb: Int) = argb and 0xFFFFFF

    @Test fun darkTextGetsWhiteGlow() {
        val argb = GlassTheme.captionGlowArgb(lightText = false, haloScale = 1f)
        assertEquals(0xFFFFFF, rgb(argb))
        assertEquals(0xBF, alpha(argb))
    }

    @Test fun lightTextGetsDarkShadow() {
        val argb = GlassTheme.captionGlowArgb(lightText = true, haloScale = 1f)
        assertEquals(0x050B16, rgb(argb))
        assertEquals(0xCC, alpha(argb))
    }

    @Test fun alphaCapsAtMax() {
        assertEquals(0xEB, alpha(GlassTheme.captionGlowArgb(false, 3f)))
        assertEquals(0xEB, alpha(GlassTheme.captionGlowArgb(true, 3f)))
    }

    @Test fun radiusStaysAroundGlyphs() {
        assertEquals(3.5f, GlassTheme.captionGlowRadiusDp(1f), 0.0001f)
        // 上限300%でも約6dp。以前の24dpでは影同士が融合して帯になった
        assertTrue(GlassTheme.captionGlowRadiusDp(3f) < 6.5f)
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
