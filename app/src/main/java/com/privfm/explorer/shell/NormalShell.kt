// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.shell

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * 非特権(アプリ自身のUID)でのシェル実行。
 * 自アプリのサンドボックス内、または一般に読み取り可能な領域のみアクセス可能。
 */
object NormalShell : ShellExecutor {

    override fun isAvailable(): Boolean = true

    override fun label(): String = "通常権限"

    override fun exec(command: String, stdinBase64: String?): ShellResult {
        return runProcess(arrayOf("sh", "-c", command), stdinBase64)
    }

    internal fun runProcess(
        cmd: Array<String>,
        stdinBase64: String?,
        timeoutMs: Long = 0L
    ): ShellResult {
        return try {
            val process = ProcessBuilder(*cmd)
                .redirectErrorStream(false)
                .start()
            runProcess(process, stdinBase64, timeoutMs)
        } catch (e: Exception) {
            ShellResult(-1, "", e.message ?: "unknown error")
        }
    }

    /**
     * stdin書き込み・stdout読み取り・stderr読み取りを並行して行う。
     * 逐次処理だと、stderrがパイプバッファを超えたコマンドで
     * 「stdout待ち」と「stderr書き込み待ち」が噛み合って固まる。
     */
    internal fun runProcess(
        process: Process,
        stdinBase64: String?,
        timeoutMs: Long = 0L
    ): ShellResult {
        val stdoutBytes = ByteArrayOutputStream()
        val stderrBytes = ByteArrayOutputStream()
        val stdoutThread = Thread { copyQuietly(process.inputStream, stdoutBytes) }
        val stderrThread = Thread { copyQuietly(process.errorStream, stderrBytes) }
        val stdinThread = Thread {
            try {
                process.outputStream.use { out ->
                    if (stdinBase64 != null) {
                        out.write(stdinBase64.toByteArray(Charsets.US_ASCII))
                    }
                }
            } catch (e: Exception) {
                // プロセス側が先に終了した場合など。結果は終了コードで判定する
            }
        }
        stdoutThread.start()
        stderrThread.start()
        stdinThread.start()
        return try {
            val finished = if (timeoutMs > 0) {
                process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            } else {
                process.waitFor()
                true
            }
            if (!finished) {
                process.destroyForcibly()
                process.waitFor(2, TimeUnit.SECONDS)
                stdoutThread.join(1000)
                stderrThread.join(1000)
                ShellResult(
                    -1,
                    stdoutBytes.toString(Charsets.UTF_8.name()),
                    "コマンドがタイムアウトしました"
                )
            } else {
                stdoutThread.join()
                stderrThread.join()
                stdinThread.join(1000)
                ShellResult(
                    process.exitValue(),
                    stdoutBytes.toString(Charsets.UTF_8.name()),
                    stderrBytes.toString(Charsets.UTF_8.name())
                )
            }
        } catch (e: Exception) {
            try {
                process.destroyForcibly()
            } catch (ignored: Exception) {
            }
            ShellResult(-1, "", e.message ?: "unknown error")
        }
    }

    private fun copyQuietly(input: InputStream, output: ByteArrayOutputStream) {
        try {
            input.use { stream ->
                val buffer = ByteArray(8192)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    synchronized(output) { output.write(buffer, 0, read) }
                }
            }
        } catch (e: Exception) {
            // 読み取り側の失敗は終了コード・stderrで判定する
        }
    }
}
