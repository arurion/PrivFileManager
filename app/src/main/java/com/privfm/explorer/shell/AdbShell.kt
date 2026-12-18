// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.shell

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.privfm.explorer.util.AppPreferences
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.Certificate
import java.util.Date
import javax.security.auth.x500.X500Principal

/**
 * ShizukuアプリをインストールせずにADB(shell)権限を得るための実行エンジン。
 *
 * App Manager(MuntashirAkon, GPL-3.0-or-later)が使っている
 * [libadb-android](https://github.com/MuntashirAkon/libadb-android)
 * (同じくMuntashirAkon作、GPL-3.0-or-later / Apache-2.0のデュアルライセンス、
 * 本プロジェクトはGPL-3.0-or-laterとして利用する)を採用した。
 *
 * dadb(mobile-dev-inc)も検討したが、Android 11+のワイヤレスデバッグにおける
 * 「ペアリングコード」でのTLSペアリングをdadbは実装していない
 * (dadb本体のIssue #25で議論中・未解決)。libadb-androidは実際に
 * `AbsAdbConnectionManager#pair(host, port, pairingCode)` でこのペアリングを
 * 実装しており、App Manager自体もこれを使って「PC不要でのワイヤレスデバッグ
 * 有効化」を実現している。本実装もApp Managerの`AdbConnectionManager`の
 * 構成(自己署名証明書つきRSA鍵ペアを1つ生成し使い回す)に倣った。
 *
 * 証明書生成には、App Manager自身が使っている`sun.security.x509`ベースの
 * 自作ユーティリティ(Android非標準API)や、BouncyCastleではなく、
 * Android標準の`AndroidKeyStore`プロバイダを使っている。
 * `KeyGenParameterSpec`に証明書のsubject等を指定するだけで、鍵ペア生成と
 * 同時に自己署名証明書が自動的に発行されるため、追加のライブラリが不要になる。
 */
class AdbConnectionManager private constructor(context: Context) : AbsAdbConnectionManager() {

    companion object {
        private const val KEYSTORE_ALIAS = "privfm_adb_key"

        @Volatile
        private var instance: AdbConnectionManager? = null

        fun getInstance(context: Context): AdbConnectionManager {
            return instance ?: synchronized(this) {
                instance ?: AdbConnectionManager(context.applicationContext).also {
                    instance = it
                    it.setApi(android.os.Build.VERSION.SDK_INT)
                }
            }
        }
    }

    private val keyStore: KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    init {
        // 鍵が無い、または証明書が期限切れ(間近)の場合は作り直す。
        // 期限切れのまま使い回すと再ペアリングの手段がなくなるため。
        // 作り直した場合は端末側で再度ペアリングが必要になる。
        val cert = try {
            keyStore.getCertificate(KEYSTORE_ALIAS) as? java.security.cert.X509Certificate
        } catch (e: Exception) {
            null
        }
        val expiringSoon = cert == null ||
            cert.notAfter.time < System.currentTimeMillis() + 30L * 24 * 60 * 60 * 1000
        if (!keyStore.containsAlias(KEYSTORE_ALIAS) || expiringSoon) {
            try {
                if (keyStore.containsAlias(KEYSTORE_ALIAS)) keyStore.deleteEntry(KEYSTORE_ALIAS)
            } catch (e: Exception) {
                // 削除できなくても生成側で上書きされる
            }
            generateKeyPair()
        }
    }

    private fun generateKeyPair() {
        val notBefore = Date()
        val notAfter = Date(notBefore.time + 10L * 365 * 24 * 60 * 60 * 1000) // 10年
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setKeySize(2048)
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
            .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
            .setCertificateSubject(X500Principal("CN=PrivFileManager"))
            .setCertificateSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
            .setCertificateNotBefore(notBefore)
            .setCertificateNotAfter(notAfter)
            .build()
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
        generator.initialize(spec)
        generator.generateKeyPair()
    }

    override fun getPrivateKey(): PrivateKey {
        return keyStore.getKey(KEYSTORE_ALIAS, null) as? PrivateKey
            ?: throw IllegalStateException("ADB用の秘密鍵が見つかりません。再ペアリングしてください")
    }

    override fun getCertificate(): Certificate {
        return keyStore.getCertificate(KEYSTORE_ALIAS)
            ?: throw IllegalStateException("ADB用の証明書が見つかりません。再ペアリングしてください")
    }

    override fun getDeviceName(): String = "PrivFileManager"
}

object AdbShell : ShellExecutor {

    /** shell:サービスは終了コードを返さないため、出力末尾にこの目印を仕込んで判定する */
    private const val EXIT_MARKER = "___PRIVFM_ADB_EXIT___"

    override fun label(): String = "ADB (Wireless debugging)"

    /** 接続先が保存されているか(接続できているとは限らない) */
    fun isConfigured(): Boolean =
        AppPreferences.adbHost.isNotBlank() && AppPreferences.adbPort in 1..65535

    /** 実際に接続が生きているか */
    fun isConnected(): Boolean {
        val appContext = ShellManager.applicationContext ?: return false
        return try {
            AdbConnectionManager.getInstance(appContext).isConnected
        } catch (e: Exception) {
            false
        }
    }

    override fun isAvailable(): Boolean = isConnected()

    @Volatile
    private var lastConnectAttemptMillis: Long = 0L

    /**
     * 保存済み設定で自動再接続を試みる(アプリ再起動後の復帰用)。
     * 失敗が続く場合に毎操作で接続待ちにならないよう、再試行は30秒に1回まで。
     * 呼び出し元は必ずバックグラウンドスレッドから呼ぶこと。
     */
    @Synchronized
    fun ensureConnected(): Boolean {
        if (isConnected()) return true
        if (!isConfigured()) return false
        val now = System.currentTimeMillis()
        if (now - lastConnectAttemptMillis < 30_000L) return false
        lastConnectAttemptMillis = now
        val appContext = ShellManager.applicationContext ?: return false
        return connect(appContext).isSuccess && isConnected()
    }

    /**
     * ワイヤレスデバッグの「ペアリングコード」でペアリングする。
     * (端末の「開発者向けオプション > ワイヤレスデバッグ > ペア設定コードによるデバイスの
     * ペア設定」画面に表示されるIP・ポート・6桁のコードを入力してもらう)
     * 呼び出し元は必ずバックグラウンドスレッドから呼ぶこと。
     */
    fun pair(context: Context, host: String, port: Int, pairingCode: String): Result<Unit> {
        return try {
            val manager = AdbConnectionManager.getInstance(context)
            val paired = manager.pair(host, port, pairingCode)
            if (paired) Result.success(Unit) else Result.failure(IllegalStateException("ペアリングに失敗しました(コードやポートをご確認ください)"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * 接続を試みる。ペアリング済みの状態で、「ワイヤレスデバッグ」画面の主接続用
     * IPアドレス・ポート(ペアリング用とは別のポート番号)を指定する。
     * 呼び出し元は必ずバックグラウンドスレッドから呼ぶこと。
     */
    fun connect(context: Context, host: String, port: Int): Result<Unit> {
        return try {
            val manager = AdbConnectionManager.getInstance(context)
            val connected = manager.connect(host, port)
            if (connected) Result.success(Unit) else Result.failure(IllegalStateException("接続できませんでした"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** 保存済みのホスト/ポート設定を使って接続する(設定画面の「接続テスト」用) */
    fun connect(context: Context): Result<Unit> {
        val host = AppPreferences.adbHost
        val port = AppPreferences.adbPort
        if (host.isBlank() || port <= 0) {
            return Result.failure(IllegalStateException("接続先(ホスト/ポート)が設定されていません"))
        }
        return connect(context, host, port)
    }

    fun disconnect(context: Context) {
        try {
            if (isConnected()) {
                AdbConnectionManager.getInstance(context).disconnect()
            }
        } catch (e: Exception) {
            // 切断失敗は無視してよい
        }
    }

    /**
     * [context]は`ShellExecutor`インターフェースの共通シグネチャには含められないため、
     * 事前に[connect]済みの接続を[com.privfm.explorer.shell.ShellManager]経由で
     * 使い回す設計にしている。接続していない状態でexecが呼ばれた場合はエラーを返す。
     */
    override fun exec(command: String, stdinBase64: String?): ShellResult {
        val appContext = ShellManager.applicationContext
            ?: return ShellResult(-1, "", "ADB接続の初期化に失敗しました(Context未設定)")
        if (!ensureConnected()) {
            return ShellResult(-1, "", "ADB未接続です。設定画面から接続してください")
        }
        val manager = AdbConnectionManager.getInstance(appContext)
        return try {
            // stdinの契約は他エンジンと揃える: base64文字列そのものを標準入力へ渡し、
            // デコードはコマンド側(writeFileの `base64 -d`)が行う。
            // 以前はここでもデコードしていたためADB経由の書き込みが二重デコードで壊れていた。
            // base64は [A-Za-z0-9+/=] のみなので単一引用符で安全に埋め込める。
            // ただしコマンドライン長に載るため、大きな書き込みには上限がある(既知の制約)。
            val body = if (stdinBase64 != null) {
                "printf %s '$stdinBase64' | ($command)"
            } else {
                "($command)"
            }
            val fullCommand = "$body; rc=\$?; printf '\\n$EXIT_MARKER%s\\n' \"\$rc\""
            val stream = manager.openStream("shell:$fullCommand")
            val output = ByteArrayOutputStream()
            try {
                val input = stream.openInputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                }
            } finally {
                try {
                    stream.close()
                } catch (e: Exception) {
                    // クローズ失敗は無視してよい
                }
            }
            val rawOutput = output.toString("UTF-8")
            // 目印は行頭にあるものだけを採用する(ファイル内容中の同文字列と区別する)
            val markerIndex = rawOutput.lastIndexOf("\n$EXIT_MARKER")
            if (markerIndex < 0) {
                ShellResult(-1, rawOutput, "終了コードを取得できませんでした")
            } else {
                val stdout = rawOutput.substring(0, markerIndex)
                val exitCode = rawOutput
                    .substring(markerIndex + 1 + EXIT_MARKER.length)
                    .trim().toIntOrNull() ?: -1
                ShellResult(exitCode, stdout, "")
            }
        } catch (e: Exception) {
            ShellResult(-1, "", e.message ?: "ADB通信エラー")
        }
    }
}
