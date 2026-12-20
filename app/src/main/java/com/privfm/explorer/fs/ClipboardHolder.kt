// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.fs

/**
 * 複数選択したファイル/フォルダの「コピー」「切り取り」→「貼り付け」を実現するための
 * アプリ内クリップボード。プロセス生存中のみ有効な単純なシングルトン保持で十分。
 *
 * パスだけでは実行文脈が分からないため、コピー元がどの run-as パッケージの
 * 名前空間だったかも保持する。これがないと、通常領域とdebuggableアプリの
 * データ領域の間で貼り付けたときに、同じ文字列パスを別文脈で解釈してしまう。
 */
object ClipboardHolder {
    enum class Mode { COPY, CUT }

    data class Entry(val path: String, val name: String, val isDirectory: Boolean)

    var mode: Mode = Mode.COPY
        private set

    var items: List<Entry> = emptyList()
        private set

    /** コピー元の run-as パッケージ(nullは通常の名前空間) */
    var sourceRunAsPackage: String? = null
        private set

    fun set(entries: List<Entry>, mode: Mode, sourceRunAsPackage: String? = null) {
        this.items = entries
        this.mode = mode
        this.sourceRunAsPackage = sourceRunAsPackage
    }

    /** 一部だけ成功した切り取りで、失敗分を再試行できるよう残す */
    fun retainOnly(remaining: List<Entry>) {
        items = remaining
        if (remaining.isEmpty()) sourceRunAsPackage = null
    }

    fun clear() {
        items = emptyList()
        sourceRunAsPackage = null
    }

    fun isEmpty(): Boolean = items.isEmpty()

    /**
     * ArchiveServiceへ圧縮対象を橋渡しするための一時保持。
     * サービス側は開始直後に [takeArchiveTargets] で取り出して空にすること
     * (複数ジョブで対象が差し替わる競合と、残留による誤圧縮を防ぐ)。
     */
    private val archiveTargetQueue = ArrayDeque<List<FileEntry>>()

    @Synchronized
    fun enqueueArchiveTargets(targets: List<FileEntry>) {
        archiveTargetQueue.addLast(targets)
    }

    @Synchronized
    fun takeArchiveTargets(): List<FileEntry> =
        if (archiveTargetQueue.isEmpty()) emptyList() else archiveTargetQueue.removeFirst()
}
