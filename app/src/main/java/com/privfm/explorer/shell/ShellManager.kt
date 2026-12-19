// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.shell

import android.content.Context
import com.privfm.explorer.util.AppPreferences

enum class ShellMode { AUTO, SHIZUKU, ROOT, ADB, NORMAL }

/**
 * アプリ全体で使うシェルエンジンの選択ロジック。
 * AUTOの場合、Shizuku > Root > ADB(ワイヤレスデバッグ) > 通常 の優先順で
 * 利用可能なものを選択する。選択したモードは[AppPreferences]経由でアプリ再起動後も維持される。
 *
 * [current] と [hasPrivilegedAccess] はRoot判定(`su`実行)やADB再接続を
 * 伴うことがあるため、必ずバックグラウンドスレッドから呼ぶこと。
 * UI表示だけが目的なら [currentLabelCached] を使う。
 */
object ShellManager {

    /**
     * [AdbShell]がADB接続(libadb-androidの`AdbConnectionManager`)を初期化するために
     * Contextを必要とするため、アプリ起動時に[com.privfm.explorer.PrivFmApplication]から
     * アプリケーションContextを設定してもらう。
     */
    @Volatile
    var applicationContext: Context? = null
        private set

    fun init(context: Context) {
        applicationContext = context.applicationContext
    }

    var preferredMode: ShellMode
        get() = AppPreferences.shellMode
        set(value) { AppPreferences.shellMode = value }

    fun current(): ShellExecutor {
        return when (preferredMode) {
            ShellMode.SHIZUKU -> ShizukuShell
            ShellMode.ROOT -> RootShell
            ShellMode.ADB -> AdbShell
            ShellMode.NORMAL -> NormalShell
            ShellMode.AUTO -> when {
                ShizukuShell.isAvailable() -> ShizukuShell
                RootShell.isAvailable() -> RootShell
                // 保存済み設定で自動再接続を試み、つながった場合のみADBを選ぶ。
                // 未接続のままADBを選ぶと全操作が失敗して通常権限へ戻れない。
                AdbShell.ensureConnected() -> AdbShell
                else -> NormalShell
            }
        }
    }

    /**
     * プロセス実行やネットワーク接続を伴わない範囲で現在のエンジン名を推定する。
     * 状態表示の初期描画用で、正確な判定は [current] をバックグラウンドで呼ぶ。
     */
    fun currentLabelCached(): String {
        return when (preferredMode) {
            ShellMode.SHIZUKU -> ShizukuShell.label()
            ShellMode.ROOT -> RootShell.label()
            ShellMode.ADB -> AdbShell.label()
            ShellMode.NORMAL -> NormalShell.label()
            ShellMode.AUTO -> when {
                ShizukuShell.isAvailable() -> ShizukuShell.label()
                RootShell.isAvailableCached() -> RootShell.label()
                AdbShell.isConnected() -> AdbShell.label()
                else -> NormalShell.label()
            }
        }
    }

    fun hasPrivilegedAccess(): Boolean =
        ShizukuShell.isAvailable() || RootShell.isAvailable() || AdbShell.isConnected()
}
