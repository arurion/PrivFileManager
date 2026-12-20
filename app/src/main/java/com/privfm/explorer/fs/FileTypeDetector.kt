// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.fs

import java.util.Locale

/**
 * 拡張子やバイト列の内容から、そのファイルをテキストエディタで安全に開いてよいかを判定する。
 * ファイルマネージャーとして、バイナリ(実行ファイル・画像・DBファイル等)をそのままテキスト扱いで
 * 開いて文字化け・破損保存させないためのガード。
 */
object FileTypeDetector {

    private val KNOWN_TEXT_EXTENSIONS = setOf(
        "txt", "md", "markdown", "json", "xml", "yml", "yaml", "properties",
        "gradle", "kts", "kt", "java", "py", "sh", "bash", "conf", "cfg",
        "ini", "log", "csv", "tsv", "html", "htm", "css", "js", "ts",
        "c", "h", "cpp", "hpp", "rs", "go", "rb", "php", "sql", "gitignore",
        "toml", "env", "smali"
    )

    private val KNOWN_BINARY_EXTENSIONS = setOf(
        "apk", "so", "dex", "jar", "zip", "gz", "tar", "7z", "rar",
        "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico",
        "db", "sqlite", "sqlite3", "realm",
        "mp3", "mp4", "wav", "ogg", "webm", "mov", "avi",
        "ttf", "otf", "woff", "woff2",
        "pdf", "exe", "bin", "dat"
    )

    enum class Kind { TEXT, BINARY, UNKNOWN }

    /**
     * 一覧表示でのアイコン用の大まかな種別。
     * AOSP DocumentsUI(IconUtils/FileTypeMap)と同様、拡張子からファイル種別を分類して
     * カテゴリごとのアイコンを出し分ける方式(1ファイルごとに何百種類ものアイコンは用意せず、
     * 代表的なカテゴリだけをベクターアイコンとして持つ)。
     */
    enum class IconCategory { IMAGE, VIDEO, AUDIO, ARCHIVE, PDF, APK, CODE, DOCUMENT, GENERIC }

    private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "heic", "heif")
    private val VIDEO_EXTENSIONS = setOf("mp4", "webm", "mov", "avi", "mkv", "3gp", "m4v")
    private val AUDIO_EXTENSIONS = setOf("mp3", "wav", "ogg", "flac", "m4a", "aac", "opus")
    private val ARCHIVE_EXTENSIONS = setOf("zip", "tar", "gz", "tgz", "bz2", "tbz2", "xz", "txz", "7z", "rar")
    private val CODE_EXTENSIONS = setOf(
        "kt", "java", "py", "js", "ts", "c", "h", "cpp", "hpp", "rs", "go",
        "rb", "php", "sh", "bash", "sql", "json", "xml", "yml", "yaml", "gradle", "kts", "html", "css"
    )
    private val DOCUMENT_EXTENSIONS = setOf("doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "csv")

    /** 拡張子からアイコン表示用のカテゴリを求める */
    fun iconCategory(fileName: String): IconCategory {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            ext.isEmpty() -> IconCategory.GENERIC
            ext == "pdf" -> IconCategory.PDF
            ext == "apk" -> IconCategory.APK
            ext in IMAGE_EXTENSIONS -> IconCategory.IMAGE
            ext in VIDEO_EXTENSIONS -> IconCategory.VIDEO
            ext in AUDIO_EXTENSIONS -> IconCategory.AUDIO
            ext in ARCHIVE_EXTENSIONS -> IconCategory.ARCHIVE
            ext in CODE_EXTENSIONS -> IconCategory.CODE
            ext in DOCUMENT_EXTENSIONS -> IconCategory.DOCUMENT
            else -> IconCategory.GENERIC
        }
    }

    fun kindByExtension(fileName: String): Kind {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            ext.isEmpty() -> Kind.UNKNOWN
            ext in KNOWN_TEXT_EXTENSIONS -> Kind.TEXT
            ext in KNOWN_BINARY_EXTENSIONS -> Kind.BINARY
            else -> Kind.UNKNOWN
        }
    }

    /**
     * バイト列を検査してバイナリらしいかどうかを判定する。
     * NULLバイトの存在、または制御文字(改行・タブ以外)の比率が高い場合にバイナリと判定する。
     */
    fun looksLikeBinary(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        if (bytes.contains(0)) return true

        var suspicious = 0
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            val isPrintable = v in 0x20..0x7E || v == 0x09 || v == 0x0A || v == 0x0D
            val isLikelyUtf8Continuation = v >= 0x80
            if (!isPrintable && !isLikelyUtf8Continuation) {
                suspicious++
            }
        }
        return suspicious.toDouble() / bytes.size > 0.10
    }

    /**
     * 先頭バイトを検査し、テキストとして安全に開けるかを総合判定する。
     * 既知のテキスト拡張子でも、中身がバイナリなら破損保存を防ぐため開かない。
     * UTF-16(BOM付き)はエディタ側で文字コードを保持して開けるため許可する。
     */
    fun shouldOpenAsText(fileName: String, headBytes: ByteArray): Boolean {
        if (isUtf16WithBom(headBytes)) return kindByExtension(fileName) != Kind.BINARY
        return when (kindByExtension(fileName)) {
            Kind.TEXT -> !looksLikeBinary(headBytes)
            Kind.BINARY -> false
            Kind.UNKNOWN -> !looksLikeBinary(headBytes)
        }
    }

    fun isUtf16WithBom(bytes: ByteArray): Boolean =
        bytes.size >= 2 &&
            ((bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) ||
                (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()))


    /** マジックナンバーによる実フォーマット判定 */
    enum class Detected {
        ZIP, SEVEN_Z, RAR, GZIP, BZIP2, XZ, TAR, PDF, PNG, JPEG, GIF, WEBP,
        MP4, MP3, OGG, ELF, SQLITE, TEXT, BINARY, UNKNOWN
    }

    fun detectByMagic(head: ByteArray): Detected {
        fun starts(vararg bytes: Int): Boolean =
            head.size >= bytes.size && bytes.indices.all { (head[it].toInt() and 0xFF) == bytes[it] }
        fun ascii(offset: Int, text: String): Boolean =
            head.size >= offset + text.length &&
                text.indices.all { head[offset + it] == text[it].code.toByte() }
        return when {
            starts(0x50, 0x4B, 0x03, 0x04) || starts(0x50, 0x4B, 0x05, 0x06) ||
                starts(0x50, 0x4B, 0x07, 0x08) -> Detected.ZIP
            starts(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> Detected.SEVEN_Z
            ascii(0, "Rar!") -> Detected.RAR
            starts(0x1F, 0x8B) -> Detected.GZIP
            ascii(0, "BZh") -> Detected.BZIP2
            starts(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00) -> Detected.XZ
            ascii(257, "ustar") -> Detected.TAR
            ascii(0, "%PDF") -> Detected.PDF
            starts(0x89, 0x50, 0x4E, 0x47) -> Detected.PNG
            starts(0xFF, 0xD8, 0xFF) -> Detected.JPEG
            ascii(0, "GIF8") -> Detected.GIF
            ascii(0, "RIFF") && ascii(8, "WEBP") -> Detected.WEBP
            ascii(4, "ftyp") -> Detected.MP4
            ascii(0, "ID3") || starts(0xFF, 0xFB) -> Detected.MP3
            ascii(0, "OggS") -> Detected.OGG
            starts(0x7F, 0x45, 0x4C, 0x46) -> Detected.ELF
            ascii(0, "SQLite format 3") -> Detected.SQLITE
            head.isEmpty() -> Detected.TEXT
            looksLikeBinary(head) -> Detected.BINARY
            else -> Detected.TEXT
        }
    }

    fun archiveFormatFor(detected: Detected, fileName: String): ArchiveUtil.Format? =
        when (detected) {
            Detected.ZIP -> ArchiveUtil.Format.ZIP
            Detected.SEVEN_Z -> ArchiveUtil.Format.SEVEN_Z
            Detected.RAR -> ArchiveUtil.Format.RAR
            Detected.TAR -> ArchiveUtil.Format.TAR
            Detected.GZIP -> ArchiveUtil.Format.TAR_GZ
            Detected.BZIP2 -> ArchiveUtil.Format.TAR_BZ2
            Detected.XZ -> ArchiveUtil.Format.TAR_XZ
            else -> ArchiveUtil.detectFormat(fileName)
        }

    /** 古典的な hexdump -C 風の整形 (16byte/行、アドレス + hex + ASCII) */
    fun hexDump(bytes: ByteArray, bytesPerLine: Int = 16, baseOffset: Long = 0L): String {
        require(bytesPerLine > 0) { "bytesPerLine must be positive" }
        val sb = StringBuilder()
        var offset = 0
        while (offset < bytes.size) {
            val end = minOf(offset + bytesPerLine, bytes.size)
            sb.append(String.format(Locale.ROOT, "%08X  ", baseOffset + offset))
            for (i in offset until offset + bytesPerLine) {
                if (i < end) {
                    sb.append(String.format(Locale.ROOT, "%02X ", bytes[i]))
                } else {
                    sb.append("   ")
                }
                if (i - offset == 7) sb.append(" ")
            }
            sb.append(" |")
            for (i in offset until end) {
                val v = bytes[i].toInt() and 0xFF
                sb.append(if (v in 0x20..0x7E) v.toChar() else '.')
            }
            sb.append("|\n")
            offset += bytesPerLine
        }
        return sb.toString()
    }
}
