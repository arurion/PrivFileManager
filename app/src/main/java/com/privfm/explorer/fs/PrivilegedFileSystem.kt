// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.fs

import android.util.Base64
import com.privfm.explorer.shell.ShellExecutor
import com.privfm.explorer.shell.ShellResult
import java.nio.charset.Charset
import java.security.SecureRandom

/**
 * ShellExecutor(Shizuku / Root / ADB / 通常)を介して任意パスのファイル操作を行うクラス。
 *
 * runAsPackage を指定すると、対象パッケージが android:debuggable="true" である場合に限り
 * `run-as <package> <cmd>` を経由して実行される。これはAndroid自身が提供する開発者機能であり、
 * デバッグ可能アプリのみに対して許可される標準的な仕組み(Android Studioのデバッグ機能と同じ経路)。
 *
 * パス等の外部入力は必ず [ShellQuote.quote] で単一引用符化してから埋め込む。
 * 二重引用符では `$(...)` 等が特権シェルで展開されてしまうため使わない。
 */
class PrivilegedFileSystem(
    private val shell: ShellExecutor,
    private val runAsPackage: String? = null
) {

    private fun q(value: String): String = ShellQuote.quote(value)

    private fun wrap(cmd: String): String {
        return if (runAsPackage != null) {
            "run-as $runAsPackage sh -c ${q(cmd)}"
        } else {
            cmd
        }
    }

    /** 全操作の入口。run-asパッケージ名が不正なら何も実行しない */
    private fun exec(cmd: String, stdinBase64: String? = null): ShellResult {
        if (runAsPackage != null && !ShellQuote.isValidPackageName(runAsPackage)) {
            return ShellResult(-1, "", "不正なパッケージ名です: $runAsPackage")
        }
        return shell.exec(wrap(cmd), stdinBase64)
    }

    private fun failure(result: ShellResult, fallback: String): Result<Unit> =
        Result.failure(IllegalStateException(result.stderr.ifBlank { fallback }))

    private fun unit(result: ShellResult, fallback: String): Result<Unit> =
        if (result.isSuccess) Result.success(Unit) else failure(result, fallback)

    /** 対象パッケージが debuggable かどうか(run-asが通るか)を確認する */
    fun isTargetDebuggable(): Boolean {
        if (runAsPackage == null) return true
        if (!ShellQuote.isValidPackageName(runAsPackage)) return false
        return shell.exec("run-as $runAsPackage id").isSuccess
    }

    fun listDirectory(path: String): Result<List<FileEntry>> {
        // -- で始まる名前のディレクトリをオプションと誤解釈しないよう -- を付ける
        val result = exec("ls -la -- ${q(path)}")
        if (!result.isSuccess) {
            return Result.failure(
                IllegalStateException(result.stderr.ifBlank { "一覧取得に失敗しました (exit=${result.exitCode})" })
            )
        }
        val entries = result.stdout.lineSequence()
            .mapNotNull { parseLsLine(it, path) }
            .filter { it.name != "." && it.name != ".." }
            .sortedWith(compareByDescending<FileEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
            .toList()
        return Result.success(entries)
    }

    /** ファイルサイズをバイト単位で取得する(大容量ファイルを丸ごとメモリに載せる前の事前チェック用) */
    fun fileSize(path: String): Result<Long> {
        val result = exec("wc -c < ${q(path)}")
        if (!result.isSuccess) {
            return Result.failure(IllegalStateException(result.stderr.ifBlank { "サイズ取得に失敗しました" }))
        }
        val size = result.stdout.trim().toLongOrNull()
            ?: return Result.failure(IllegalStateException("サイズを解釈できませんでした"))
        return Result.success(size)
    }

    private fun decodeBase64(result: ShellResult): Result<ByteArray> {
        if (!result.isSuccess) {
            return Result.failure(IllegalStateException(result.stderr.ifBlank { "読み込みに失敗しました" }))
        }
        return try {
            // ADB経路ではstderrがstdoutへ混ざることがあるため、base64文字以外を除いてから解釈する
            val cleaned = result.stdout.filter { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
            Result.success(Base64.decode(cleaned, Base64.DEFAULT))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** ファイル種別判定などのため、先頭バイトのみを効率的に読み取る */
    fun peekFile(path: String, maxBytes: Int = 4096): Result<ByteArray> {
        val limit = maxBytes.coerceIn(0, 1024 * 1024)
        // pipefailが使えるシェルではheadの失敗を検出する(使えない場合は従来通り)
        return decodeBase64(exec("set -o pipefail 2>/dev/null; head -c $limit -- ${q(path)} | base64"))
    }

    /**
     * ファイルの任意の範囲だけをバイト単位で読み取る(Hexビューアのページング用)。
     * ファイル全体をメモリに載せずに、指定範囲のみをシェル側で切り出してから転送する。
     */
    fun readRange(path: String, offset: Long, length: Int): Result<ByteArray> {
        val safeOffset = offset.coerceAtLeast(0L)
        val safeLength = length.coerceIn(0, 1024 * 1024)
        val cmd = "set -o pipefail 2>/dev/null; tail -c +${safeOffset + 1} -- ${q(path)} | head -c $safeLength | base64"
        return decodeBase64(exec(cmd))
    }

    /** テキスト/バイナリ問わずファイル内容を読み込む(Base64経由で安全に転送) */
    fun readFile(path: String): Result<ByteArray> =
        decodeBase64(exec("base64 -- ${q(path)}"))

    fun readTextFile(path: String, charset: Charset = Charsets.UTF_8): Result<String> =
        readFile(path).map { String(it, charset) }

    /**
     * ファイルへ書き込む(上書き)。Base64エンコードして標準入力経由で転送する。
     *
     * 転送が途中で失敗しても元ファイルが壊れないよう、まず同一ディレクトリの
     * 一時ファイルへ完全に書き切ってから宛先へ流し込む。宛先のinode・権限・
     * 所有者と、宛先がシンボリックリンクの場合のリンク先はそのまま保たれる。
     */
    fun writeFile(path: String, content: ByteArray): Result<Unit> {
        if (path.isBlank()) return Result.failure(IllegalArgumentException("書き込み先が空です"))
        val b64 = Base64.encodeToString(content, Base64.NO_WRAP)
        val tmp = path + ".privfm-tmp-" + randomSuffix()
        val cmd = "base64 -d > ${q(tmp)} && cat -- ${q(tmp)} > ${q(path)}; " +
            "rc=\$?; rm -f -- ${q(tmp)}; exit \$rc"
        return unit(exec(cmd, stdinBase64 = b64), "書き込みに失敗しました")
    }

    fun writeTextFile(path: String, text: String, charset: Charset = Charsets.UTF_8): Result<Unit> =
        writeFile(path, text.toByteArray(charset))

    fun delete(path: String, recursive: Boolean = false): Result<Unit> {
        if (!ShellQuote.isSafeDestructiveTarget(path)) {
            return Result.failure(IllegalArgumentException("削除対象として許可できないパスです: $path"))
        }
        val flag = if (recursive) "-rf" else "-f"
        return unit(exec("rm $flag -- ${q(path)}"), "削除に失敗しました")
    }

    /** ディレクトリを1つ作る。既に存在する場合は失敗する(既存フォルダへの「作成成功」を防ぐ) */
    fun mkdir(path: String): Result<Unit> =
        unit(exec("mkdir -- ${q(path)}"), "ディレクトリ作成に失敗しました")

    /** 空ディレクトリだけを消す(ロールバック用。中身があれば失敗する) */
    fun rmdir(path: String): Result<Unit> {
        if (!ShellQuote.isSafeDestructiveTarget(path)) {
            return Result.failure(IllegalArgumentException("削除対象として許可できないパスです: $path"))
        }
        return unit(exec("rmdir -- ${q(path)}"), "ディレクトリ削除に失敗しました")
    }

    /** 親ディレクトリごと作る(アーカイブ展開先など)。既存でも成功扱い */
    fun mkdirs(path: String): Result<Unit> =
        unit(exec("mkdir -p -- ${q(path)}"), "ディレクトリ作成に失敗しました")

    /**
     * 指定パスにファイル/ディレクトリが既に存在するかどうか(貼り付け時の名前衝突判定などに使用)。
     * 壊れたシンボリックリンクも「存在する」と判定する(-L)。
     */
    fun exists(path: String): Boolean {
        val result = exec("[ -e ${q(path)} ] || [ -L ${q(path)} ]")
        return result.isSuccess
    }

    /** パス自体がシンボリックリンクかどうか(展開時のリンク経由脱出防止に使用) */
    fun isSymlink(path: String): Boolean = exec("[ -L ${q(path)} ]").isSuccess

    /** パスがディレクトリとして辿れるかどうか(リンク先がディレクトリの場合も真) */
    fun isDirectory(path: String): Boolean = exec("[ -d ${q(path)} ]").isSuccess

    /** 空ファイルを新規作成する。既存ファイルは切り詰めず失敗する */
    fun createEmptyFile(path: String): Result<Unit> =
        unit(exec("(set -C; : > ${q(path)})"), "ファイル作成に失敗しました")

    /**
     * リネーム/移動。宛先が既に存在する場合は無言上書きせず失敗する。
     * 上書きしたい場合は呼び出し側で確認のうえ先に宛先を削除すること。
     */
    fun rename(oldPath: String, newPath: String): Result<Unit> {
        if (ShellQuote.normalizePath(oldPath) == ShellQuote.normalizePath(newPath)) {
            return Result.success(Unit)
        }
        if (exists(newPath)) {
            return Result.failure(IllegalStateException("移動先に同名の項目が既に存在します"))
        }
        return unit(exec("mv -- ${q(oldPath)} ${q(newPath)}"), "リネームに失敗しました")
    }

    /** コピー。宛先が既に存在する場合や、フォルダを自身の子孫へ入れる場合は失敗する */
    fun copy(srcPath: String, dstPath: String): Result<Unit> {
        if (ShellQuote.isSameOrDescendant(srcPath, dstPath)) {
            return Result.failure(IllegalArgumentException("フォルダを自身の中へコピーできません"))
        }
        if (exists(dstPath)) {
            return Result.failure(IllegalStateException("コピー先に同名の項目が既に存在します"))
        }
        return unit(exec("cp -r -- ${q(srcPath)} ${q(dstPath)}"), "コピーに失敗しました")
    }

    fun chmod(path: String, mode: String): Result<Unit> {
        if (!ShellQuote.isValidChmodMode(mode)) {
            return Result.failure(IllegalArgumentException("不正な権限モードです: $mode"))
        }
        return unit(exec("chmod $mode -- ${q(path)}"), "権限変更に失敗しました")
    }

    companion object {
        private val random = SecureRandom()

        private fun randomSuffix(): String {
            val bytes = ByteArray(6)
            random.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        /**
         * `ls -la` の1行を解釈する。
         * 型文字は通常ファイル/ディレクトリ/リンクだけでなく、デバイス(b/c)・
         * FIFO(p)・ソケット(s)も拾う。デバイス行のサイズ欄は `major, minor`
         * 形式になるため、その場合はサイズ0として扱う。
         * 名前に改行を含むファイルは行単位のパースでは正しく扱えない(既知の制約)。
         */
        internal fun parseLsLine(line: String, basePath: String): FileEntry? {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("total")) return null
            val m = lsRegex.find(trimmed) ?: return null
            val g = m.groupValues
            val type = g[1]
            val perms = g[2]
            val owner = g[3]
            val group = g[4]
            val size = g[5]
            val dateLabel = g[6]
            val rawName = g[7]
            val isDir = type == "d"
            val isLink = type == "l"
            // 名前自体に " -> " を含むリンクでは最後の区切りを採用する
            val linkSep = if (isLink) rawName.lastIndexOf(" -> ") else -1
            val name = if (linkSep >= 0) rawName.substring(0, linkSep) else rawName
            val linkTarget = if (linkSep >= 0) rawName.substring(linkSep + 4) else null
            if (name.isEmpty()) return null
            val base = if (basePath.endsWith("/")) basePath else "$basePath/"
            return FileEntry(
                name = name,
                path = base + name,
                isDirectory = isDir,
                isSymlink = isLink,
                sizeBytes = size.toLongOrNull() ?: 0L,
                permissions = type + perms,
                owner = owner,
                group = group,
                lastModifiedMillis = parseLsDate(dateLabel),
                linkTarget = linkTarget
            )
        }

        // 権限文字列の末尾にACL表示(+/@)が付く形式も許容する
        private val lsRegex = Regex(
            "^([dlbcps\\-])([rwxsStT\\-]{9})[+@]?\\s+\\d+\\s+(\\S+)\\s+(\\S+)\\s+" +
                "(\\d+|\\d+,\\s*\\d+)\\s+(\\S+\\s+\\S+)\\s+(.+)$"
        )

        /**
         * `ls -la`の日時欄をベストエフォートでエポックミリ秒に変換する。
         *  - "yyyy-MM-dd HH:mm" : Android実機のtoybox/busybox形式
         *  - "MMM d HH:mm" / "MMM d yyyy" : GNU coreutils形式
         * 年形式を時刻形式より先に厳密判定し、"Aug 15 2025" を時刻と誤読しない。
         */
        internal fun parseLsDate(label: String): Long {
            val normalized = label.trim().replace(Regex("\\s+"), " ")
            val patterns = listOf(
                "yyyy-MM-dd HH:mm" to true,
                "yyyy-MM-dd" to true,
                "MMM d yyyy" to true,
                "MMM d HH:mm" to false
            )
            for ((pattern, hasYear) in patterns) {
                try {
                    val sdf = java.text.SimpleDateFormat(pattern, java.util.Locale.ENGLISH)
                    sdf.isLenient = false
                    val parsed = sdf.parse(normalized) ?: continue
                    // 部分一致で通ってしまう書式違いを弾く
                    if (sdf.format(parsed) != normalized) continue
                    val cal = java.util.Calendar.getInstance()
                    cal.time = parsed
                    if (!hasYear) {
                        val nowYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
                        cal.set(java.util.Calendar.YEAR, nowYear)
                    }
                    return cal.timeInMillis
                } catch (e: Exception) {
                    continue
                }
            }
            return 0L
        }
    }
}
