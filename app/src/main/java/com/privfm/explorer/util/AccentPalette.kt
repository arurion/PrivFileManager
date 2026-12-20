// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.util

import android.content.Context
import android.content.res.Configuration

/**
 * テーマカラー(固定色/カスタム)から画面全体の色トークンを派生させる(5.5.26)。
 *
 * 5.5.25まではテーマカラーがFABとフォルダアイコン程度にしか効かず、
 * ガラス面・背景・選択状態・コントロールは青の固定パレットのままだった
 * (「テーマカラーを変えても一部しか変わってない」)。
 * ここで単一のアクセント色からティント・面・背景・選択・文字補助色までを
 * 一括で派生させ、各描画箇所はこのパレットを参照する。
 *
 * 既定の青では従来の固定トークン値をそのまま返し、既定の見た目を変えない。
 * 色計算はandroid.graphics.Colorに依存しない純関数で、単体テストできる。
 */
data class AccentPalette(
    val night: Boolean,
    val isDefault: Boolean,
    /** アクセントそのもの(実行ボタン・強調) */
    val chrome: Int,
    val onChrome: Int,
    /** ガラスの純ティント(alphaは面側で掛ける) */
    val tint: Int,
    val glassInactive: Int,
    val glassWide: Int,
    val glassStandard: Int,
    val glassActive: Int,
    val chromeOpaque: Int,
    val drawerOpaque: Int,
    val panelOpaque: Int,
    val navHeaderOpaque: Int,
    val bgStart: Int,
    val bgMid: Int,
    val bgEnd: Int,
    val advancedBgStart: Int,
    val advancedBgMid: Int,
    val advancedBgEnd: Int,
    val glowTopLeft: Int,
    val glowTopRight: Int,
    val glowBottomRight: Int,
    val contentSurface: Int,
    val advancedContentSurface: Int,
    val contentOpaque: Int,
    val surfaceVariant: Int,
    val outline: Int,
    val textSecondary: Int,
    val edge: Int,
    val scrim: Int,
    val statusBar: Int,
    val selectedTop: Int,
    val selectedBottom: Int,
    val selectedEdge: Int,
    val pressed: Int,
    val inversePrimary: Int,
    val iconGeneric: Int,
    val iconDocument: Int
) {
    companion object {
        fun current(context: Context): AccentPalette {
            val night = (context.resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            return of(AppPreferences.accentColor, night, AppPreferences.isDefaultAccent)
        }

        fun of(accent: Int, night: Boolean, isDefault: Boolean): AccentPalette =
            if (isDefault) defaultPalette(night) else derive(accent or 0xFF000000.toInt(), night)

        /** 既定の青: 従来のcolors.xml / GlassDrawableの固定値そのまま */
        private fun defaultPalette(night: Boolean): AccentPalette = if (!night) {
            AccentPalette(
                night = false, isDefault = true,
                chrome = 0xFF1F6FEB.toInt(), onChrome = 0xFFFFFFFF.toInt(),
                tint = 0xFF68B4FF.toInt(),
                glassInactive = 0x2468B4FF, glassWide = 0x3368B4FF,
                glassStandard = 0x5768B4FF, glassActive = 0x8A68B4FF.toInt(),
                chromeOpaque = 0xFFBEDFFF.toInt(), drawerOpaque = 0xFFD0E8FF.toInt(),
                panelOpaque = 0xFFA4D1FF.toInt(), navHeaderOpaque = 0xFFA4D2FF.toInt(),
                bgStart = 0xFFF6FAFF.toInt(), bgMid = 0xFFE6F2FF.toInt(),
                bgEnd = 0xFFECEFFF.toInt(),
                advancedBgStart = 0xFFF5FAFF.toInt(), advancedBgMid = 0xFFE6F2FF.toInt(),
                advancedBgEnd = 0xFFECEFFF.toInt(),
                glowTopLeft = 0xD9FFFFFF.toInt(), glowTopRight = 0x5998CEFF,
                glowBottomRight = 0x4DC4C9FF,
                contentSurface = 0xA3FFFFFF.toInt(),
                advancedContentSurface = 0xA8FFFFFF.toInt(),
                contentOpaque = 0xFFF7FBFF.toInt(), surfaceVariant = 0xFFDCEBF8.toInt(),
                outline = 0xFF8AA9C4.toInt(), textSecondary = 0xFF3D5A78.toInt(),
                edge = 0x701E3A64, scrim = 0x331E3A64,
                statusBar = 0xFFDCEEFF.toInt(),
                selectedTop = 0xCCE8FAFF.toInt(), selectedBottom = 0xA8CBEBFF.toInt(),
                selectedEdge = 0xFF5CA4F4.toInt(), pressed = 0x3368B4FF,
                inversePrimary = 0xFF8FC2FF.toInt(),
                iconGeneric = 0xFF5B7A99.toInt(), iconDocument = 0xFF47617E.toInt()
            )
        } else {
            AccentPalette(
                night = true, isDefault = true,
                chrome = 0xFF7DB8FF.toInt(), onChrome = 0xFF0B1F3A.toInt(),
                tint = 0xFF3884E8.toInt(),
                glassInactive = 0x245EA8FF, glassWide = 0x335EA8FF,
                glassStandard = 0x575EA8FF, glassActive = 0x8A5EA8FF.toInt(),
                chromeOpaque = 0xFF1B3B68.toInt(), drawerOpaque = 0xFF255392.toInt(),
                panelOpaque = 0xFF27589A.toInt(), navHeaderOpaque = 0xFF38659B.toInt(),
                bgStart = 0xFF0D1B30.toInt(), bgMid = 0xFF0B1626.toInt(),
                bgEnd = 0xFF141B33.toInt(),
                advancedBgStart = 0xFF081221.toInt(), advancedBgMid = 0xFF0C1C33.toInt(),
                advancedBgEnd = 0xFF131A36.toInt(),
                glowTopLeft = 0x3328568C, glowTopRight = 0x4D20569C,
                glowBottomRight = 0x401A3B70,
                contentSurface = 0xD916263D.toInt(),
                advancedContentSurface = 0x9E0F1D32.toInt(),
                contentOpaque = 0xFF16263D.toInt(), surfaceVariant = 0xFF1E324E.toInt(),
                outline = 0xFF3D5A78.toInt(), textSecondary = 0xFFA9C3DE.toInt(),
                edge = 0x52FFFFFF, scrim = 0x66050B16,
                statusBar = 0xFF152E52.toInt(),
                selectedTop = 0x663884E8, selectedBottom = 0x4D245EB3,
                selectedEdge = 0xFF68B4FF.toInt(), pressed = 0x335EA8FF,
                inversePrimary = 0xFF1F6FEB.toInt(),
                iconGeneric = 0xFF8FA9C4.toInt(), iconDocument = 0xFF9FB8D4.toInt()
            )
        }

        private fun derive(accent: Int, night: Boolean): AccentPalette {
            val white = 0xFFFFFFFF.toInt()
            val black = 0xFF000000.toInt()
            return if (!night) {
                val tint = blend(accent, white, 0.45f)
                // 白文字が読める濃さまで寄せる(明るいカスタム色対策)
                val chrome = if (luminance(accent) > 0.42f) blend(accent, black, 0.35f) else accent
                AccentPalette(
                    night = false, isDefault = false,
                    chrome = chrome, onChrome = white,
                    tint = tint,
                    glassInactive = withAlpha(tint, 0x24), glassWide = withAlpha(tint, 0x33),
                    glassStandard = withAlpha(tint, 0x57), glassActive = withAlpha(tint, 0x8A),
                    chromeOpaque = blend(tint, white, 0.55f),
                    drawerOpaque = blend(tint, white, 0.68f),
                    panelOpaque = blend(tint, white, 0.42f),
                    navHeaderOpaque = blend(tint, white, 0.38f),
                    bgStart = blend(accent, white, 0.95f),
                    bgMid = blend(accent, white, 0.90f),
                    bgEnd = blend(accent, white, 0.87f),
                    advancedBgStart = blend(accent, white, 0.96f),
                    advancedBgMid = blend(accent, white, 0.90f),
                    advancedBgEnd = blend(accent, white, 0.87f),
                    glowTopLeft = 0xD9FFFFFF.toInt(),
                    glowTopRight = withAlpha(blend(tint, white, 0.25f), 0x59),
                    glowBottomRight = withAlpha(blend(tint, white, 0.45f), 0x4D),
                    contentSurface = withAlpha(blend(accent, white, 0.94f), 0xA3),
                    advancedContentSurface = withAlpha(blend(accent, white, 0.94f), 0xA8),
                    contentOpaque = blend(accent, white, 0.97f),
                    surfaceVariant = blend(accent, white, 0.84f),
                    outline = blend(accent, 0xFF8A939C.toInt(), 0.45f),
                    textSecondary = blend(accent, black, 0.38f),
                    edge = withAlpha(blend(accent, black, 0.55f), 0x70),
                    scrim = withAlpha(blend(accent, black, 0.60f), 0x33),
                    statusBar = blend(tint, white, 0.62f),
                    selectedTop = withAlpha(blend(tint, white, 0.68f), 0xCC),
                    selectedBottom = withAlpha(blend(tint, white, 0.45f), 0xA8),
                    selectedEdge = blend(accent, white, 0.12f),
                    pressed = withAlpha(tint, 0x33),
                    inversePrimary = blend(accent, white, 0.55f),
                    iconGeneric = blend(accent, 0xFF5B7A99.toInt(), 0.45f),
                    iconDocument = blend(accent, 0xFF47617E.toInt(), 0.45f)
                )
            } else {
                val tint = blend(accent, white, 0.30f)
                AccentPalette(
                    night = true, isDefault = false,
                    chrome = blend(accent, white, 0.45f),
                    onChrome = blend(accent, black, 0.78f),
                    tint = tint,
                    glassInactive = withAlpha(tint, 0x24), glassWide = withAlpha(tint, 0x33),
                    glassStandard = withAlpha(tint, 0x57), glassActive = withAlpha(tint, 0x8A),
                    chromeOpaque = blend(accent, black, 0.62f),
                    drawerOpaque = blend(accent, black, 0.52f),
                    panelOpaque = blend(accent, black, 0.48f),
                    navHeaderOpaque = blend(accent, black, 0.38f),
                    bgStart = blend(accent, black, 0.86f),
                    bgMid = blend(accent, black, 0.90f),
                    bgEnd = blend(accent, black, 0.82f),
                    advancedBgStart = blend(accent, black, 0.90f),
                    advancedBgMid = blend(accent, black, 0.86f),
                    advancedBgEnd = blend(accent, black, 0.84f),
                    glowTopLeft = withAlpha(blend(accent, black, 0.45f), 0x33),
                    glowTopRight = withAlpha(blend(accent, black, 0.35f), 0x4D),
                    glowBottomRight = withAlpha(blend(accent, black, 0.50f), 0x40),
                    contentSurface = withAlpha(blend(accent, black, 0.80f), 0xD9),
                    advancedContentSurface = withAlpha(blend(accent, black, 0.84f), 0x9E),
                    contentOpaque = blend(accent, black, 0.80f),
                    surfaceVariant = blend(accent, black, 0.72f),
                    outline = blend(accent, black, 0.35f),
                    textSecondary = blend(accent, white, 0.62f),
                    edge = 0x52FFFFFF,
                    scrim = withAlpha(blend(accent, black, 0.85f), 0x66),
                    statusBar = blend(accent, black, 0.66f),
                    selectedTop = withAlpha(blend(accent, black, 0.15f), 0x66),
                    selectedBottom = withAlpha(blend(accent, black, 0.35f), 0x4D),
                    selectedEdge = tint,
                    pressed = withAlpha(tint, 0x33),
                    inversePrimary = accent,
                    iconGeneric = blend(accent, 0xFF8FA9C4.toInt(), 0.45f),
                    iconDocument = blend(accent, 0xFF9FB8D4.toInt(), 0.46f)
                )
            }
        }

        /** [from]から[to]へ[ratio](0..1)だけ寄せる。alphaは不透明にする */
        internal fun blend(from: Int, to: Int, ratio: Float): Int {
            val r = ratio.coerceIn(0f, 1f)
            fun ch(a: Int, b: Int) = (a + (b - a) * r).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or
                (ch((from shr 16) and 0xFF, (to shr 16) and 0xFF) shl 16) or
                (ch((from shr 8) and 0xFF, (to shr 8) and 0xFF) shl 8) or
                ch(from and 0xFF, to and 0xFF)
        }

        internal fun withAlpha(color: Int, alpha: Int): Int =
            (alpha.coerceIn(0, 255) shl 24) or (color and 0x00FFFFFF)

        internal fun luminance(color: Int): Float =
            (0.299f * ((color shr 16) and 0xFF) +
                0.587f * ((color shr 8) and 0xFF) +
                0.114f * (color and 0xFF)) / 255f
    }
}
