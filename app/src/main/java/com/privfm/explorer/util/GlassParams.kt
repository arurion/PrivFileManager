// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.util

/**
 * 高度なガラスの調整パラメータ(5.5.16)。
 *
 * 既定値はすべて5.5.15の固定値そのままで、未変更なら見た目は変わらない。
 * 保存は整数(%または0.1dp単位)にして、設定バックアップ(JSON)の
 * 型チェック(Boolean/Int/Long/String)へそのまま乗せる。
 * 軽量ガラス・ガラスなしには一切効かない。
 */
data class GlassParams(
    /** ティントalphaの倍率(%)。面ごとの既定alphaへ掛ける */
    val alphaPercent: Int = DEFAULT_ALPHA_PERCENT,
    /** 背後像のぼかし半径(0.1dp単位) */
    val blurDeciDp: Int = DEFAULT_BLUR_DECI_DP,
    /** 背後像の彩度(%)。100で等倍 */
    val saturationPercent: Int = DEFAULT_SATURATION_PERCENT,
    /** 縁屈折のずれ量の倍率(%) */
    val refractionPercent: Int = DEFAULT_REFRACTION_PERCENT,
    /** 面取り(ベベル)の幅(0.1dp単位) */
    val bevelDeciDp: Int = DEFAULT_BEVEL_DECI_DP,
    /** 色収差の広がりの倍率(%) */
    val chromaticPercent: Int = DEFAULT_CHROMATIC_PERCENT,
    /** フレネル(縁の白み)の倍率(%) */
    val fresnelPercent: Int = DEFAULT_FRESNEL_PERCENT,
    /** Beer-Lambert吸収(ティント色への寄り)の倍率(%) */
    val absorptionPercent: Int = DEFAULT_ABSORPTION_PERCENT,
    /** 縦光沢(上端の艶)の倍率(%) */
    val sheenPercent: Int = DEFAULT_SHEEN_PERCENT,
    /** ガラス上の短い文字のハロー(グロー)の倍率(%) */
    val haloPercent: Int = DEFAULT_HALO_PERCENT
) {
    val alphaScale: Float get() = alphaPercent / 100f
    val blurDp: Float get() = blurDeciDp / 10f
    val saturation: Float get() = saturationPercent / 100f
    val refractionScale: Float get() = refractionPercent / 100f
    val bevelDp: Float get() = bevelDeciDp / 10f
    /** 色収差の片側のずれ率。既定は0.85/1.15倍サンプリング */
    val chromaticSpread: Float get() = 0.15f * chromaticPercent / 100f
    val fresnelScale: Float get() = fresnelPercent / 100f
    val absorptionScale: Float get() = absorptionPercent / 100f
    val sheenScale: Float get() = sheenPercent / 100f
    val haloScale: Float get() = haloPercent / 100f

    /** 範囲外の保存値(復元した古い/壊れた設定)を安全な範囲へ丸める */
    fun clamped(): GlassParams = GlassParams(
        alphaPercent = alphaPercent.coerceIn(0, 250),
        blurDeciDp = blurDeciDp.coerceIn(0, 200),
        saturationPercent = saturationPercent.coerceIn(0, 300),
        refractionPercent = refractionPercent.coerceIn(0, 400),
        bevelDeciDp = bevelDeciDp.coerceIn(0, 400),
        chromaticPercent = chromaticPercent.coerceIn(0, 400),
        fresnelPercent = fresnelPercent.coerceIn(0, 400),
        absorptionPercent = absorptionPercent.coerceIn(0, 400),
        sheenPercent = sheenPercent.coerceIn(0, 400),
        haloPercent = haloPercent.coerceIn(0, 400)
    )

    companion object {
        const val DEFAULT_ALPHA_PERCENT = 100
        const val DEFAULT_BLUR_DECI_DP = 40
        const val DEFAULT_SATURATION_PERCENT = 135
        const val DEFAULT_REFRACTION_PERCENT = 100
        const val DEFAULT_BEVEL_DECI_DP = 120
        const val DEFAULT_CHROMATIC_PERCENT = 100
        const val DEFAULT_FRESNEL_PERCENT = 100
        const val DEFAULT_ABSORPTION_PERCENT = 100
        const val DEFAULT_SHEEN_PERCENT = 100
        const val DEFAULT_HALO_PERCENT = 100

        val DEFAULT = GlassParams()

        /** 現在の設定値。描画のたびに読むのではなく面の生成時に固定する */
        fun current(): GlassParams = AppPreferences.glassParams
    }
}
