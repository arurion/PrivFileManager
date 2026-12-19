// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer

import com.privfm.explorer.util.GlassParams
import org.junit.Assert.assertEquals
import org.junit.Test

/** 高度なガラスのパラメータ(5.5.16)。既定は5.5.15の固定値と一致すること */
class GlassParamsTest {

    @Test fun defaultsMatch5515Constants() {
        val p = GlassParams.DEFAULT
        assertEquals(1.0f, p.alphaScale, 0.0001f)
        assertEquals(4.0f, p.blurDp, 0.0001f)
        assertEquals(1.35f, p.saturation, 0.0001f)
        assertEquals(1.0f, p.refractionScale, 0.0001f)
        assertEquals(12.0f, p.bevelDp, 0.0001f)
        // 色収差は0.85/1.15倍サンプリング = 片側0.15
        assertEquals(0.15f, p.chromaticSpread, 0.0001f)
        assertEquals(1.0f, p.fresnelScale, 0.0001f)
        assertEquals(1.0f, p.absorptionScale, 0.0001f)
        assertEquals(1.0f, p.sheenScale, 0.0001f)
        assertEquals(1.0f, p.haloScale, 0.0001f)
    }

    @Test fun clampedKeepsSafeRange() {
        val p = GlassParams(
            alphaPercent = 9999, blurDeciDp = -5, saturationPercent = 9999,
            refractionPercent = -1, bevelDeciDp = 9999, chromaticPercent = 9999,
            fresnelPercent = -1, absorptionPercent = 9999, sheenPercent = -1,
            haloPercent = 9999
        ).clamped()
        assertEquals(250, p.alphaPercent)
        assertEquals(0, p.blurDeciDp)
        assertEquals(300, p.saturationPercent)
        assertEquals(0, p.refractionPercent)
        assertEquals(400, p.bevelDeciDp)
        assertEquals(400, p.chromaticPercent)
        assertEquals(0, p.fresnelPercent)
        assertEquals(400, p.absorptionPercent)
        assertEquals(0, p.sheenPercent)
        assertEquals(400, p.haloPercent)
        // 既定値は丸めても変わらない
        assertEquals(GlassParams.DEFAULT, GlassParams.DEFAULT.clamped())
    }
}
