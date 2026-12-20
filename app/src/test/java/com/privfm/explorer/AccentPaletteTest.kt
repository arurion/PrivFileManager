// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer

import com.privfm.explorer.util.AccentPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccentPaletteTest {

    private fun hueDominant(color: Int): Char {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return when (maxOf(r, g, b)) {
            r -> 'r'
            g -> 'g'
            else -> 'b'
        }
    }

    @Test
    fun defaultBlueKeepsLegacyTokens() {
        val light = AccentPalette.of(0xFF1F6FEB.toInt(), night = false, isDefault = true)
        assertEquals(0xFF68B4FF.toInt(), light.tint)
        assertEquals(0xFF1F6FEB.toInt(), light.chrome)
        val dark = AccentPalette.of(0xFF1F6FEB.toInt(), night = true, isDefault = true)
        assertEquals(0xFF3884E8.toInt(), dark.tint)
    }

    @Test
    fun redAccentDerivesRedSurfaces() {
        for (night in listOf(false, true)) {
            val p = AccentPalette.of(0xFFB4233A.toInt(), night = night, isDefault = false)
            // ガラス・背景・選択・補助文字まで赤系に寄る(青固定の漏れがない)
            for (color in listOf(
                p.tint, p.chromeOpaque, p.drawerOpaque, p.bgMid,
                p.selectedEdge, p.textSecondary, p.surfaceVariant
            )) {
                assertEquals("night=$night color=${Integer.toHexString(color)}", 'r', hueDominant(color))
            }
        }
    }

    @Test
    fun tealAccentDerivesTealSurfaces() {
        val p = AccentPalette.of(0xFF0E7C86.toInt(), night = false, isDefault = false)
        assertTrue(hueDominant(p.tint) != 'r')
        assertTrue(((p.tint shr 8) and 0xFF) > ((p.tint shr 16) and 0xFF))
    }

    @Test
    fun blendAndAlpha() {
        assertEquals(0xFFFFFFFF.toInt(), AccentPalette.blend(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 1f))
        assertEquals(0x80000000.toInt(), AccentPalette.withAlpha(0xFF000000.toInt(), 0x80))
    }
}
