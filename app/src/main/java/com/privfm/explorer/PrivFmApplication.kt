// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer

import android.app.Application
import com.google.android.material.color.DynamicColors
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

        // Dynamic Color(Material You)は設定で有効化した場合のみ適用する。
        // 既定はtinted-glassの固定トークンで、枠・本体・選択色が単一ティントから
        // 派生する。有効化しても変わるのはMaterial部品の色ロールだけであり、
        // ガラスの面は固定トークンのままになる(設定画面にもその旨を表示)。
        if (AppPreferences.dynamicColor) {
            DynamicColors.applyToActivitiesIfAvailable(this)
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
