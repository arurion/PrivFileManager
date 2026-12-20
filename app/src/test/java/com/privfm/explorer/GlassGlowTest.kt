// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer

import com.privfm.explorer.util.GlassTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 文字グローの色(5.5.20)。ダークは暗い影ではなく淡い光であること、
 * ライトは従来どおり白であること、強くしても盛りすぎないこと。
 */
class GlassGlowTest {

    private fun alpha(argb: Int) = argb ushr 24
    private fun rgb(argb: Int) = argb and 0xFFFFFF

    @Test fun darkGlowIsPaleLightNotDarkShadow() {
        val argb = GlassTheme.captionGlowArgb(night = true, haloScale = 1f)
        assertEquals(0xCDE9FF, rgb(argb))
        // 既定100%は控えめ(alpha約45%)だが、暗い面で見える濃さ
        assertEquals(0x73, alpha(argb))
    }

    @Test fun darkGlowCapsAtMax() {
        val argb = GlassTheme.captionGlowArgb(night = true, haloScale = 3f)
        assertEquals(0xD9, alpha(argb))
        assertEquals(0xCDE9FF, rgb(argb))
    }

    @Test fun lightGlowUnchanged() {
        val argb = GlassTheme.captionGlowArgb(night = false, haloScale = 1f)
        assertEquals(0xD9, alpha(argb))
        assertEquals(0xFFFFFF, rgb(argb))
    }

    @Test fun radiusScalesWithParameter() {
        assertEquals(8f, GlassTheme.captionGlowRadiusDp(1f), 0.0001f)
        assertEquals(24f, GlassTheme.captionGlowRadiusDp(3f), 0.0001f)
        assertTrue(GlassTheme.captionGlowRadiusDp(0.5f) < GlassTheme.captionGlowRadiusDp(1f))
    }
}
