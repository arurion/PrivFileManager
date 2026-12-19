// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.shell

/**
 * root権限(su)経由のシェル実行。
 * デバイスがroot化されておりsuバイナリからのアクセス許可が得られている場合のみ利用可能。
 *
 * 可用性判定は `su -c id` の同期実行を伴うため、必ずバックグラウンド
 * スレッドから呼ぶこと(UIスレッドで呼ぶとsu許可待ちで画面が固まる)。
 */
object RootShell : ShellExecutor {

    @Volatile
    private var availabilityChecked = false

    @Volatile
    private var available = false

    override fun label(): String = "Root"

    override fun isAvailable(): Boolean {
        if (!availabilityChecked) {
            synchronized(this) {
                if (!availabilityChecked) {
                    val result = NormalShell.runProcess(
                        arrayOf("su", "-c", "id"),
                        null,
                        timeoutMs = 15_000L
                    )
                    available = result.isSuccess && result.stdout.contains("uid=0")
                    availabilityChecked = true
                }
            }
        }
        return available
    }

    /** 判定済みキャッシュだけを見る(UIスレッドから安全に呼べる) */
    fun isAvailableCached(): Boolean = availabilityChecked && available

    /** su可用性判定のキャッシュを破棄し、再チェックさせる */
    fun invalidate() {
        synchronized(this) {
            availabilityChecked = false
            available = false
        }
    }

    override fun exec(command: String, stdinBase64: String?): ShellResult {
        return NormalShell.runProcess(arrayOf("su", "-c", command), stdinBase64)
    }
}
