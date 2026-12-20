// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer

import android.app.Application
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import androidx.appcompat.app.AppCompatDelegate
import com.privfm.explorer.util.AppPreferences
import com.privfm.explorer.util.ThemeMode
import com.privfm.explorer.shell.ShellManager
import rikka.shizuku.Shizuku

class PrivFmApplication : Application() {

    override fun onCreate() {
        super.onCreate()

        AppPreferences.init(this)
        ShellManager.init(this)
        AppCompatDelegate.setDefaultNightMode(
            when (AppPreferences.themeMode) {
                ThemeMode.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                ThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                ThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
            }
        )

        // Material部品の色ロールもテーマカラーへ追従させる(5.5.26)。
        // Dynamic Color設定がオンなら壁紙色を優先し、オフでテーマカラーが
        // 既定以外なら、その色を種にしたcontent-based Dynamic Colorを使う
        // (API 31未満では効かないため、部品はGlassTheme側で直接塗る)。
        // ガラス面・背景・選択状態はAccentPaletteで全API水準に反映する。
        when {
            AppPreferences.dynamicColor ->
                DynamicColors.applyToActivitiesIfAvailable(this)
            !AppPreferences.isDefaultAccent ->
                DynamicColors.applyToActivitiesIfAvailable(
                    this,
                    DynamicColorsOptions.Builder()
                        .setContentBasedSource(AppPreferences.accentColor)
                        .build()
                )
        }

        // Shizukuのバインダーが (再)接続された際のログ用リスナー。
        // 実際の権限リクエスト結果は各Activity側のリスナーで処理する。
        Shizuku.addBinderReceivedListenerSticky {
            // no-op: バインダー生存確認のみ。UI側は isAvailable() で都度判定する。
        }
        Shizuku.addBinderDeadListener {
            // Shizukuサービスが停止した場合の後始末が必要であればここに実装する。
        }
    }
}
