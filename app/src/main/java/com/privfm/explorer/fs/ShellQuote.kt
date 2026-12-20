// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.fs

/**
 * シェルコマンドへ埋め込む値の検証と引用を一箇所に集約する。
 *
 * パスやファイル名は外部入力(他アプリが作ったファイル名、アーカイブ内
 * エントリ名、SAFブックマーク等)であり、二重引用符で囲むだけでは
 * `$(...)` やバッククォートが特権シェルで展開・実行されてしまう。
 * POSIXシェルの単一引用符は内部で一切展開が起きないため、値中の
 * 単一引用符だけを `'\''` へ置換すれば安全に埋め込める。
 */
object ShellQuote {

    /** 値を単一引用符で囲み、シェル引数として安全な文字列にする */
    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private val packageRegex = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    /** Androidパッケージ名として妥当か(run-as引数への注入防止) */
    fun isValidPackageName(name: String): Boolean = packageRegex.matches(name)

    private val chmodRegex = Regex("^[0-7]{3,4}$")

    /** chmodの数値モードとして妥当か */
    fun isValidChmodMode(mode: String): Boolean = chmodRegex.matches(mode)

    /**
     * 新規作成・リネーム・圧縮名など「単一の名前」として妥当か。
     * パス区切りや `.` / `..` を含む名前は、意図しない場所への
     * 作成・移動につながるため受け付けない。
     */
    fun isValidEntryName(name: String): Boolean {
        if (name.isEmpty() || name == "." || name == "..") return false
        return name.none { it == '/' || it == '\u0000' }
    }

    /**
     * 削除など破壊的操作の対象として最低限のガードを通るか。
     * 特権ファイルマネージャとしてシステム領域の操作自体は妨げないが、
     * 空文字やルートそのものへの再帰削除だけは常に拒否する。
     */
    fun isSafeDestructiveTarget(path: String): Boolean {
        val p = path.trim()
        return p.isNotEmpty() && p != "/" && p != "." && p != ".."
    }

    /** パスを正規化する(末尾スラッシュ除去、ルートは "/" のまま) */
    fun normalizePath(path: String): String {
        var p = path.trim()
        if (p.isEmpty()) return p
        while (p.length > 1 && p.endsWith("/")) p = p.dropLast(1)
        return p
    }

    /** [child] が [parent] 自身またはその子孫かどうか(自己コピー防止) */
    fun isSameOrDescendant(parent: String, child: String): Boolean {
        val p = normalizePath(parent)
        val c = normalizePath(child)
        if (p.isEmpty() || c.isEmpty()) return false
        return c == p || c.startsWith("$p/")
    }
}
