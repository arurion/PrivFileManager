// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.fs

import com.github.junrar.Archive
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipParameters
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * ファイルの圧縮・展開。
 *
 * Shizuku/Root/run-as配下のファイルはネイティブの `zip`/`tar`/`unrar` バイナリが常に
 * 存在するとは限らないため、PrivilegedFileSystemのread/write経由でバイト列を
 * やり取りし、すべて純Javaのライブラリでアーカイブを組み立てる/読み取る方式を採る。
 * そのためアーカイブ全体が一度メモリに載る。暴走を防ぐため、圧縮元・展開先の
 * 合計サイズとアーカイブ自体のサイズに上限を設け、超えたら失敗として返す
 * (黙って欠落させたり、OOMで落ちたりしない)。
 *
 * 対応フォーマットと組み込みライブラリ:
 *  - ZIP           : java.util.zip (JDK標準)
 *  - TAR / TAR.GZ / TAR.BZ2 / TAR.XZ : Apache Commons Compress (Apache License 2.0)
 *  - 7Z            : Apache Commons Compress (Apache License 2.0) ※暗号化は未対応
 *  - ZIP暗号化     : zip4j (Apache License 2.0) AES-256 / ZipCrypto
 *  - RAR           : junrar (UnRARライセンス) ※展開のみ。
 *    UnRARライセンス条項により、RAR互換の圧縮アーカイバを作る目的での利用は禁止されている。
 *    本アプリはその条項に従い、RARは「読み取り(展開)専用」として扱い、RAR形式での圧縮は行わない。
 *    詳細は NOTICE.md を参照。
 *
 * 失敗の扱い: 読めないファイルや書けないエントリを黙って飛ばして「成功」とは
 * 報告しない。圧縮は1件でも失敗すれば全体を失敗とし、展開は可能な分を展開した
 * うえで失敗件数を含むメッセージで失敗として返す。
 */
object ArchiveUtil {

    enum class Format { ZIP, TAR, TAR_GZ, TAR_BZ2, TAR_XZ, SEVEN_Z, RAR }

    enum class Encryption { NONE, AES256, ZIP_CRYPTO }

    class CancelledException : IOException("キャンセルされました")

    data class CompressOptions(
        val level: Int = -1,
        val password: String? = null,
        val encryption: Encryption = Encryption.NONE,
        /** 0なら分割しない。正なら destPath.001, .002 … へ分割する */
        val splitBytes: Long = 0L,
        /** 7zの圧縮方式名(LZMA2/LZMA/COPY)。レベル0では常にCOPY */
        val sevenZMethod: String = "LZMA2",
        /** アーカイブ内ファイル名の文字コード(ZIP/TAR作成時) */
        val charsetName: String = "UTF-8",
        val isCancelled: () -> Boolean = { false }
    )

    internal fun splitPartName(destPath: String, index: Int): String =
        destPath + "." + index.toString().padStart(3, '0')

    internal fun isSplitFirstPart(path: String): Boolean =
        path.lowercase(Locale.ROOT).endsWith(".001")

    /** メモリ上で扱うアーカイブ自体の上限 */
    private const val MAX_ARCHIVE_BYTES = 128L * 1024 * 1024

    /** 圧縮元・展開結果の合計上限(zip bomb対策) */
    private const val MAX_TOTAL_BYTES = 512L * 1024 * 1024

    /** 進捗通知。done/totalは処理済み/総件数(total不明なら0)、labelは対象名 */
    fun interface Progress {
        fun onProgress(done: Int, total: Int, label: String)
    }

    /** 拡張子からフォーマットを推定する(圧縮先の選択・展開元の判定に使用) */
    fun detectFormat(fileName: String): Format? {
        val lower = fileName.lowercase(Locale.ROOT)
        return when {
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> Format.TAR_GZ
            lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") -> Format.TAR_BZ2
            lower.endsWith(".tar.xz") || lower.endsWith(".txz") -> Format.TAR_XZ
            lower.endsWith(".tar") -> Format.TAR
            lower.endsWith(".zip") -> Format.ZIP
            lower.endsWith(".7z") -> Format.SEVEN_Z
            lower.endsWith(".rar") -> Format.RAR
            else -> null
        }
    }

    /**
     * アーカイブ内エントリ名を展開先配下の相対パスとして安全な形へ正規化する。
     * 絶対パス、`..`、空セグメントだけの名前は null(展開拒否)を返す。
     */
    internal fun safeEntryPath(rawName: String): String? {
        val normalized = rawName.replace('\\', '/').trim()
        if (normalized.isEmpty()) return null
        val segments = normalized.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.isEmpty() || segments.any { it == ".." }) return null
        return segments.joinToString("/")
    }

    /**
     * 複数のファイル/フォルダをまとめて1つのアーカイブへ圧縮する。
     * RARはライセンス上圧縮先として選べない。暗号化はZIP(zip4j)と7z(Commons Compress)。
     * キャンセル時は出力先へ何も書かない(全体をメモリ上で組み立ててから書くため)。
     * 分割時は destPath.001, .002 … を書き、途中で失敗/キャンセルしたら
     * 書きかけの分割片を削除する(ロールバック)。
     */
    fun compress(
        fs: PrivilegedFileSystem,
        entries: List<FileEntry>,
        destPath: String,
        format: Format,
        progress: Progress? = null,
        level: Int = -1
    ): Result<Unit> = compress(fs, entries, destPath, format, progress, CompressOptions(level = level))

    fun compress(
        fs: PrivilegedFileSystem,
        entries: List<FileEntry>,
        destPath: String,
        format: Format,
        progress: Progress?,
        options: CompressOptions
    ): Result<Unit> {
        if (format == Format.RAR) {
            return Result.failure(UnsupportedOperationException("RAR形式での圧縮はライセンス上サポートしていません(展開専用)"))
        }
        if (options.encryption == Encryption.ZIP_CRYPTO && format != Format.ZIP) {
            return Result.failure(UnsupportedOperationException("ZipCryptoはZIP形式のみ対応しています"))
        }
        if (options.encryption == Encryption.AES256 && format != Format.ZIP && format != Format.SEVEN_Z) {
            return Result.failure(UnsupportedOperationException("AES暗号化はZIP/7z形式のみ対応しています"))
        }
        if (options.encryption != Encryption.NONE && options.password.isNullOrEmpty()) {
            return Result.failure(IllegalArgumentException("暗号化にはパスワードが必要です"))
        }
        if (entries.isEmpty()) {
            return Result.failure(IllegalArgumentException("圧縮対象がありません"))
        }
        if (destPath.isBlank()) {
            return Result.failure(IllegalArgumentException("圧縮先が指定されていません"))
        }
        return try {
            val state = CompressState(progress, entries.size, options.isCancelled)
            val bytes: ByteArray = when (format) {
                Format.ZIP -> {
                    val buffer = ByteArrayOutputStream()
                    if (options.encryption == Encryption.NONE) {
                        ZipOutputStream(
                            buffer,
                            runCatching { java.nio.charset.Charset.forName(options.charsetName) }
                                .getOrDefault(java.nio.charset.StandardCharsets.UTF_8)
                        ).apply {
                            if (options.level in 0..9) setLevel(options.level)
                        }.use { zos ->
                            for (entry in entries) {
                                addToZip(fs, zos, entry, entry.name, state)
                                state.topLevelDone++
                            }
                        }
                    } else {
                        addToEncryptedZip(fs, buffer, entries, state, options)
                    }
                    buffer.toByteArray()
                }
                Format.SEVEN_Z -> {
                    val channel = SeekableInMemoryByteChannel()
                    val sevenOut = if (options.encryption == Encryption.AES256) {
                        SevenZOutputFile(channel, options.password!!.toCharArray())
                    } else {
                        SevenZOutputFile(channel)
                    }
                    sevenOut.use { seven ->
                        seven.setContentMethods(
                            listOf(
                                SevenZMethodConfiguration(
                                    when {
                                        options.level == 0 -> SevenZMethod.COPY
                                        options.sevenZMethod == "LZMA" -> SevenZMethod.LZMA
                                        options.sevenZMethod == "COPY" -> SevenZMethod.COPY
                                        else -> SevenZMethod.LZMA2
                                    }
                                )
                            )
                        )
                        for (entry in entries) {
                            addToSevenZ(fs, seven, entry, entry.name, state)
                            state.topLevelDone++
                        }
                        seven.finish()
                    }
                    channel.array()
                }
                Format.TAR, Format.TAR_GZ, Format.TAR_BZ2, Format.TAR_XZ -> {
                    val buffer = ByteArrayOutputStream()
                    val level = options.level
                    val out = when (format) {
                        Format.TAR_GZ -> GzipCompressorOutputStream(buffer, GzipParameters().apply {
                            if (level in 0..9) compressionLevel = level
                        })
                        Format.TAR_BZ2 -> BZip2CompressorOutputStream(
                            buffer, level.coerceIn(1, 9).takeIf { level > 0 } ?: 9
                        )
                        Format.TAR_XZ -> XZCompressorOutputStream(
                            buffer, level.coerceIn(0, 9).takeIf { level >= 0 } ?: 6
                        )
                        else -> buffer
                    }
                    TarArchiveOutputStream(out, options.charsetName).use { tos ->
                        for (entry in entries) {
                            addToTar(fs, tos, entry, entry.name, state)
                            state.topLevelDone++
                        }
                    }
                    buffer.toByteArray()
                }
                Format.RAR -> throw UnsupportedOperationException("RAR形式での圧縮はできません")
            }
            if (bytes.size > MAX_ARCHIVE_BYTES) {
                return Result.failure(
                    IllegalStateException("アーカイブが大きすぎます(${bytes.size / 1024 / 1024}MB)。上限は${MAX_ARCHIVE_BYTES / 1024 / 1024}MBです")
                )
            }
            state.checkCancelled()
            writeArchiveBytes(fs, destPath, bytes, options)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** 分割指定があれば .001 形式で書き、失敗時は書きかけの片を消す */
    private fun writeArchiveBytes(
        fs: PrivilegedFileSystem,
        destPath: String,
        bytes: ByteArray,
        options: CompressOptions
    ): Result<Unit> {
        if (options.splitBytes <= 0L || bytes.size <= options.splitBytes) {
            return fs.writeFile(destPath, bytes)
        }
        val written = mutableListOf<String>()
        var offset = 0
        var index = 1
        while (offset < bytes.size) {
            if (options.isCancelled()) {
                written.forEach { fs.delete(it) }
                return Result.failure(CancelledException())
            }
            val end = minOf(bytes.size.toLong(), offset + options.splitBytes).toInt()
            val partPath = splitPartName(destPath, index)
            val result = fs.writeFile(partPath, bytes.copyOfRange(offset, end))
            if (result.isFailure) {
                written.forEach { fs.delete(it) }
                return result
            }
            written += partPath
            offset = end
            index++
        }
        return Result.success(Unit)
    }

    private fun addToEncryptedZip(
        fs: PrivilegedFileSystem,
        buffer: ByteArrayOutputStream,
        entries: List<FileEntry>,
        state: CompressState,
        options: CompressOptions
    ) {
        val password = options.password!!.toCharArray()
        try {
            net.lingala.zip4j.io.outputstream.ZipOutputStream(buffer, password).use { zos ->
                fun params(name: String) = net.lingala.zip4j.model.ZipParameters().apply {
                    fileNameInZip = name
                    isEncryptFiles = true
                    encryptionMethod = if (options.encryption == Encryption.AES256) {
                        net.lingala.zip4j.model.enums.EncryptionMethod.AES
                    } else {
                        net.lingala.zip4j.model.enums.EncryptionMethod.ZIP_STANDARD
                    }
                    aesKeyStrength = net.lingala.zip4j.model.enums.AesKeyStrength.KEY_STRENGTH_256
                    compressionMethod = if (options.level == 0) {
                        net.lingala.zip4j.model.enums.CompressionMethod.STORE
                    } else {
                        net.lingala.zip4j.model.enums.CompressionMethod.DEFLATE
                    }
                    compressionLevel = when {
                        options.level <= 0 -> net.lingala.zip4j.model.enums.CompressionLevel.NO_COMPRESSION
                        options.level == 1 -> net.lingala.zip4j.model.enums.CompressionLevel.FASTEST
                        options.level in 2..3 -> net.lingala.zip4j.model.enums.CompressionLevel.FAST
                        options.level in 7..8 -> net.lingala.zip4j.model.enums.CompressionLevel.MAXIMUM
                        options.level >= 9 -> net.lingala.zip4j.model.enums.CompressionLevel.ULTRA
                        else -> net.lingala.zip4j.model.enums.CompressionLevel.NORMAL
                    }
                }
                fun add(entry: FileEntry, relativePath: String) {
                    state.checkCancelled()
                    if (entry.isDirectory) {
                        state.checkDuplicate("$relativePath/")
                        zos.putNextEntry(params("$relativePath/"))
                        zos.closeEntry()
                        val children = fs.listDirectory(entry.path)
                            .getOrElse { throw IOException("フォルダを読み取れませんでした: ${entry.path} (${it.message})") }
                        for (child in children) add(child, "$relativePath/${child.name}")
                    } else if (entry.isSpecialFile) {
                        throw IOException("特殊ファイルは圧縮できません: ${entry.path}")
                    } else {
                        state.checkDuplicate(relativePath)
                        val data = fs.readFile(entry.path)
                            .getOrElse { throw IOException("ファイルを読み取れませんでした: ${entry.path} (${it.message})") }
                        state.addBytes(data.size, entry.name)
                        zos.putNextEntry(params(relativePath))
                        zos.write(data)
                        zos.closeEntry()
                    }
                }
                for (entry in entries) {
                    add(entry, entry.name)
                    state.topLevelDone++
                }
            }
        } finally {
            password.fill('\u0000')
        }
    }

    private fun addToSevenZ(
        fs: PrivilegedFileSystem,
        seven: SevenZOutputFile,
        entry: FileEntry,
        relativePath: String,
        state: CompressState
    ) {
        state.checkCancelled()
        if (entry.isDirectory) {
            state.checkDuplicate("$relativePath/")
            val dirEntry = SevenZArchiveEntry()
            dirEntry.name = "$relativePath/"
            dirEntry.isDirectory = true
            seven.putArchiveEntry(dirEntry)
            seven.closeArchiveEntry()
            val children = fs.listDirectory(entry.path)
                .getOrElse { throw IOException("フォルダを読み取れませんでした: ${entry.path} (${it.message})") }
            for (child in children) addToSevenZ(fs, seven, child, "$relativePath/${child.name}", state)
        } else if (entry.isSpecialFile) {
            throw IOException("特殊ファイルは圧縮できません: ${entry.path}")
        } else {
            state.checkDuplicate(relativePath)
            val data = fs.readFile(entry.path)
                .getOrElse { throw IOException("ファイルを読み取れませんでした: ${entry.path} (${it.message})") }
            state.addBytes(data.size, entry.name)
            val fileEntry = SevenZArchiveEntry()
            fileEntry.name = relativePath
            fileEntry.size = data.size.toLong()
            seven.putArchiveEntry(fileEntry)
            seven.write(data)
            seven.closeArchiveEntry()
        }
    }

    private class CompressState(
        val progress: Progress?,
        val topLevelTotal: Int,
        val isCancelled: () -> Boolean = { false }
    ) {
        fun checkCancelled() {
            if (isCancelled()) throw CancelledException()
        }
        var topLevelDone: Int = 0
        var totalBytes: Long = 0L
        val seenNames = mutableSetOf<String>()

        fun addBytes(count: Int, label: String) {
            checkCancelled()
            totalBytes += count
            if (totalBytes > MAX_TOTAL_BYTES) {
                throw IOException("圧縮対象の合計サイズが上限(${MAX_TOTAL_BYTES / 1024 / 1024}MB)を超えました")
            }
            progress?.onProgress(topLevelDone, topLevelTotal, label)
        }

        fun checkDuplicate(relativePath: String) {
            if (!seenNames.add(relativePath)) {
                throw IOException("同名の項目が重複しています: $relativePath")
            }
        }
    }

    private fun addToZip(
        fs: PrivilegedFileSystem,
        zos: ZipOutputStream,
        entry: FileEntry,
        relativePath: String,
        state: CompressState
    ) {
        state.checkCancelled()
        if (entry.isDirectory) {
            state.checkDuplicate("$relativePath/")
            zos.putNextEntry(ZipEntry("$relativePath/"))
            zos.closeEntry()
            val children = fs.listDirectory(entry.path)
                .getOrElse { throw IOException("フォルダを読み取れませんでした: ${entry.path} (${it.message})") }
            for (child in children) addToZip(fs, zos, child, "$relativePath/${child.name}", state)
        } else if (entry.isSpecialFile) {
            throw IOException("特殊ファイルは圧縮できません: ${entry.path}")
        } else {
            state.checkDuplicate(relativePath)
            val bytes = fs.readFile(entry.path)
                .getOrElse { throw IOException("ファイルを読み取れませんでした: ${entry.path} (${it.message})") }
            state.addBytes(bytes.size, entry.name)
            zos.putNextEntry(ZipEntry(relativePath))
            zos.write(bytes)
            zos.closeEntry()
        }
    }

    private fun addToTar(
        fs: PrivilegedFileSystem,
        tos: TarArchiveOutputStream,
        entry: FileEntry,
        relativePath: String,
        state: CompressState
    ) {
        state.checkCancelled()
        if (entry.isDirectory) {
            state.checkDuplicate("$relativePath/")
            tos.putArchiveEntry(TarArchiveEntry("$relativePath/"))
            tos.closeArchiveEntry()
            val children = fs.listDirectory(entry.path)
                .getOrElse { throw IOException("フォルダを読み取れませんでした: ${entry.path} (${it.message})") }
            for (child in children) addToTar(fs, tos, child, "$relativePath/${child.name}", state)
        } else if (entry.isSpecialFile) {
            throw IOException("特殊ファイルは圧縮できません: ${entry.path}")
        } else {
            state.checkDuplicate(relativePath)
            val bytes = fs.readFile(entry.path)
                .getOrElse { throw IOException("ファイルを読み取れませんでした: ${entry.path} (${it.message})") }
            state.addBytes(bytes.size, entry.name)
            val tarEntry = TarArchiveEntry(relativePath)
            tarEntry.size = bytes.size.toLong()
            tos.putArchiveEntry(tarEntry)
            tos.write(bytes)
            tos.closeArchiveEntry()
        }
    }


    data class ArchiveEntryInfo(val name: String, val isDirectory: Boolean, val sizeBytes: Long)

    /** 分割片(.001)なら後続片を連結して読む。通常ファイルはそのまま読む */
    private fun readArchiveBytes(fs: PrivilegedFileSystem, archivePath: String): Result<ByteArray> {
        if (!isSplitFirstPart(archivePath)) {
            val size = fs.fileSize(archivePath).getOrNull()
            if (size != null && size > MAX_ARCHIVE_BYTES) {
                return Result.failure(IllegalStateException("アーカイブが大きすぎます"))
            }
            return fs.readFile(archivePath)
        }
        val base = archivePath.dropLast(4)
        val out = ByteArrayOutputStream()
        var index = 1
        while (true) {
            val part = splitPartName(base, index)
            if (index > 1 && !fs.exists(part)) break
            val data = fs.readFile(part).getOrElse { return Result.failure(it) }
            out.write(data)
            if (out.size() > MAX_ARCHIVE_BYTES) {
                return Result.failure(IllegalStateException("アーカイブが大きすぎます"))
            }
            index++
            if (index > 999) return Result.failure(IllegalStateException("分割片が多すぎます"))
        }
        return Result.success(out.toByteArray())
    }

    private fun resolveFormat(archivePath: String, format: Format?): Format? =
        format ?: detectFormat(if (isSplitFirstPart(archivePath)) archivePath.dropLast(4) else archivePath)

    private fun zipInput(bytes: ByteArray, password: String?) =
        if (password.isNullOrEmpty()) {
            net.lingala.zip4j.io.inputstream.ZipInputStream(bytes.inputStream())
        } else {
            net.lingala.zip4j.io.inputstream.ZipInputStream(bytes.inputStream(), password.toCharArray())
        }

    private fun sevenZInput(bytes: ByteArray, password: String?) =
        if (password.isNullOrEmpty()) {
            SevenZFile(SeekableInMemoryByteChannel(bytes))
        } else {
            SevenZFile(SeekableInMemoryByteChannel(bytes), password.toCharArray())
        }


    /** アーカイブ内エントリ一覧(VFS閲覧・テスト用)。展開はしない */
    fun listEntries(
        fs: PrivilegedFileSystem, archivePath: String, format: Format? = null,
        password: String? = null
    ): Result<List<ArchiveEntryInfo>> {
        return try {
            val resolved = resolveFormat(archivePath, format)
                ?: return Result.failure(IllegalArgumentException("未対応の拡張子です: $archivePath"))
            val bytes = readArchiveBytes(fs, archivePath).getOrElse { return Result.failure(it) }
            val entries = mutableListOf<ArchiveEntryInfo>()
            when (resolved) {
                Format.ZIP -> zipInput(bytes, password).use { zis ->
                    var e = zis.nextEntry
                    while (e != null) {
                        entries += ArchiveEntryInfo(e.fileName, e.isDirectory, e.uncompressedSize)
                        e = zis.nextEntry
                    }
                }
                Format.TAR, Format.TAR_GZ, Format.TAR_BZ2, Format.TAR_XZ -> {
                    val input = when (resolved) {
                        Format.TAR_GZ -> GzipCompressorInputStream(bytes.inputStream())
                        Format.TAR_BZ2 -> BZip2CompressorInputStream(bytes.inputStream())
                        Format.TAR_XZ -> XZCompressorInputStream(bytes.inputStream())
                        else -> bytes.inputStream()
                    }
                    TarArchiveInputStream(input).use { tis ->
                        var e = tis.nextTarEntry
                        while (e != null) {
                            entries += ArchiveEntryInfo(e.name, e.isDirectory, e.size)
                            e = tis.nextTarEntry
                        }
                    }
                }
                Format.SEVEN_Z -> sevenZInput(bytes, password).use { seven ->
                    var e = seven.nextEntry
                    while (e != null) {
                        entries += ArchiveEntryInfo(e.name, e.isDirectory, e.size)
                        e = seven.nextEntry
                    }
                }
                Format.RAR -> Archive(ByteArrayInputStream(bytes)).use { archive ->
                    var h = archive.nextFileHeader()
                    while (h != null) {
                        entries += ArchiveEntryInfo(
                            h.fileNameString.replace('\\', '/'), h.isDirectory, h.fullUnpackSize
                        )
                        h = archive.nextFileHeader()
                    }
                }
            }
            Result.success(entries)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** 全エントリを読み切って破損を検出する。ZIPはCRCも照合する */
    fun testArchive(
        fs: PrivilegedFileSystem, archivePath: String, format: Format? = null,
        password: String? = null
    ): Result<Int> {
        return try {
            val resolved = resolveFormat(archivePath, format)
                ?: return Result.failure(IllegalArgumentException("未対応の拡張子です: $archivePath"))
            val bytes = readArchiveBytes(fs, archivePath).getOrElse { return Result.failure(it) }
            var count = 0
            var total = 0L
            fun consume(data: ByteArray) {
                total += data.size
                if (total > MAX_TOTAL_BYTES) throw IOException("展開結果が上限を超えます")
            }
            when (resolved) {
                Format.ZIP -> zipInput(bytes, password).use { zis ->
                    var e = zis.nextEntry
                    while (e != null) {
                        val data = zis.readBytes(); consume(data)
                        if (!e.isDirectory && e.crc != -1L) {
                            val crc = java.util.zip.CRC32().apply { update(data) }.value
                            if (crc != e.crc) throw IOException("CRC不一致: ${e.fileName}")
                        }
                        count++; e = zis.nextEntry
                    }
                }
                Format.TAR, Format.TAR_GZ, Format.TAR_BZ2, Format.TAR_XZ -> {
                    val input = when (resolved) {
                        Format.TAR_GZ -> GzipCompressorInputStream(bytes.inputStream())
                        Format.TAR_BZ2 -> BZip2CompressorInputStream(bytes.inputStream())
                        Format.TAR_XZ -> XZCompressorInputStream(bytes.inputStream())
                        else -> bytes.inputStream()
                    }
                    TarArchiveInputStream(input).use { tis ->
                        var e = tis.nextTarEntry
                        while (e != null) {
                            if (e.isFile) consume(tis.readBytes())
                            count++; e = tis.nextTarEntry
                        }
                    }
                }
                Format.SEVEN_Z -> sevenZInput(bytes, password).use { seven ->
                    var e = seven.nextEntry
                    while (e != null) {
                        if (!e.isDirectory) consume(seven.getInputStream(e).readBytes())
                        count++; e = seven.nextEntry
                    }
                }
                Format.RAR -> Archive(ByteArrayInputStream(bytes)).use { archive ->
                    var h = archive.nextFileHeader()
                    while (h != null) {
                        if (!h.isDirectory) {
                            val out = ByteArrayOutputStream()
                            archive.extractFile(h, out); consume(out.toByteArray())
                        }
                        count++; h = archive.nextFileHeader()
                    }
                }
            }
            Result.success(count)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * アーカイブファイルを指定ディレクトリへ展開する。
     * @param archivePath 展開元のアーカイブファイルパス(.001分割片も可)
     * @param destDir 展開先のディレクトリ(存在しなければ作成)
     * @param format 明示指定しない場合は archivePath の拡張子から自動判定する
     * @param onlyEntry 指定時はそのエントリ(フォルダなら配下すべて)だけを展開する
     * キャンセル時は、今回作ったファイル/フォルダを削除し、上書きした既存
     * ファイル(退避できた分)は元に戻す(ロールバック)。
     */
    fun extract(
        fs: PrivilegedFileSystem,
        archivePath: String,
        destDir: String,
        format: Format? = null,
        progress: Progress? = null,
        password: String? = null,
        isCancelled: () -> Boolean = { false },
        onlyEntry: String? = null
    ): Result<Unit> {
        if (archivePath.isBlank() || destDir.isBlank() || destDir == "/") {
            return Result.failure(IllegalArgumentException("展開元・展開先が正しく指定されていません"))
        }
        val state = ExtractState(progress, isCancelled)
        return try {
            val resolvedFormat = resolveFormat(archivePath, format)
                ?: return Result.failure(IllegalArgumentException("未対応の拡張子です: $archivePath"))
            val bytes = readArchiveBytes(fs, archivePath).getOrElse { return Result.failure(it) }
            if (!fs.exists(destDir)) state.createdDirs += destDir
            fs.mkdirs(destDir).getOrElse { return Result.failure(it) }
            state.onlyEntry = onlyEntry?.let { safeEntryPath(it) }
            if (onlyEntry != null && state.onlyEntry == null) {
                return Result.failure(IllegalArgumentException("エントリ名が不正です: $onlyEntry"))
            }
            when (resolvedFormat) {
                Format.ZIP -> extractZip(fs, bytes, destDir, state, password)
                Format.TAR -> extractTar(fs, TarArchiveInputStream(bytes.inputStream()), destDir, state)
                Format.TAR_GZ -> extractTar(fs, TarArchiveInputStream(GzipCompressorInputStream(bytes.inputStream())), destDir, state)
                Format.TAR_BZ2 -> extractTar(fs, TarArchiveInputStream(BZip2CompressorInputStream(bytes.inputStream())), destDir, state)
                Format.TAR_XZ -> extractTar(fs, TarArchiveInputStream(XZCompressorInputStream(bytes.inputStream())), destDir, state)
                Format.SEVEN_Z -> extractSevenZ(fs, bytes, destDir, state, password)
                Format.RAR -> extractRar(fs, bytes, destDir, state)
            }
            if (onlyEntry != null && state.done == 0 && state.failures.isEmpty()) {
                Result.failure(IllegalArgumentException("エントリが見つかりません: $onlyEntry"))
            } else if (state.failures.isEmpty()) {
                Result.success(Unit)
            } else {
                Result.failure(
                    IOException(
                        "${state.failures.size}件の展開に失敗しました(成功 ${state.done}件): " +
                            state.failures.take(3).joinToString(" / ")
                    )
                )
            }
        } catch (e: CancelledException) {
            rollback(fs, state)
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** キャンセル時に今回の展開で作ったものを消し、上書き分を戻す */
    private fun rollback(fs: PrivilegedFileSystem, state: ExtractState) {
        for (path in state.createdFiles.asReversed()) fs.delete(path)
        for ((path, data) in state.backups) fs.writeFile(path, data)
        for (dir in state.createdDirs.sortedByDescending { it.count { c -> c == '/' } }) {
            fs.rmdir(dir)
        }
    }

    /** アーカイブ内の1ファイルをバイト列で取り出す(VFS個別オープン用) */
    fun readEntry(
        fs: PrivilegedFileSystem,
        archivePath: String,
        entryName: String,
        format: Format? = null,
        password: String? = null
    ): Result<ByteArray> {
        val target = safeEntryPath(entryName)
            ?: return Result.failure(IllegalArgumentException("エントリ名が不正です: $entryName"))
        return try {
            val resolved = resolveFormat(archivePath, format)
                ?: return Result.failure(IllegalArgumentException("未対応の拡張子です: $archivePath"))
            val bytes = readArchiveBytes(fs, archivePath).getOrElse { return Result.failure(it) }
            var found: ByteArray? = null
            fun consider(name: String, isDir: Boolean, read: () -> ByteArray) {
                if (found == null && !isDir && safeEntryPath(name) == target) {
                    val data = read()
                    if (data.size > MAX_TOTAL_BYTES) throw IOException("ファイルが大きすぎます")
                    found = data
                }
            }
            when (resolved) {
                Format.ZIP -> zipInput(bytes, password).use { zis ->
                    var e = zis.nextEntry
                    while (e != null && found == null) {
                        consider(e.fileName, e.isDirectory) { zis.readBytes() }
                        e = zis.nextEntry
                    }
                }
                Format.TAR, Format.TAR_GZ, Format.TAR_BZ2, Format.TAR_XZ -> {
                    val input = when (resolved) {
                        Format.TAR_GZ -> GzipCompressorInputStream(bytes.inputStream())
                        Format.TAR_BZ2 -> BZip2CompressorInputStream(bytes.inputStream())
                        Format.TAR_XZ -> XZCompressorInputStream(bytes.inputStream())
                        else -> bytes.inputStream()
                    }
                    TarArchiveInputStream(input).use { tis ->
                        var e = tis.nextTarEntry
                        while (e != null && found == null) {
                            consider(e.name, e.isDirectory) { tis.readBytes() }
                            e = tis.nextTarEntry
                        }
                    }
                }
                Format.SEVEN_Z -> sevenZInput(bytes, password).use { seven ->
                    var e = seven.nextEntry
                    while (e != null && found == null) {
                        consider(e.name, e.isDirectory) { seven.getInputStream(e).readBytes() }
                        e = seven.nextEntry
                    }
                }
                Format.RAR -> Archive(ByteArrayInputStream(bytes)).use { archive ->
                    var h = archive.nextFileHeader()
                    while (h != null && found == null) {
                        consider(h.fileNameString.replace('\\', '/'), h.isDirectory) {
                            val out = ByteArrayOutputStream()
                            archive.extractFile(h, out)
                            out.toByteArray()
                        }
                        h = archive.nextFileHeader()
                    }
                }
            }
            found?.let { Result.success(it) }
                ?: Result.failure(IllegalArgumentException("エントリが見つかりません: $entryName"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private class ExtractState(
        val progress: Progress?,
        val isCancelled: () -> Boolean = { false }
    ) {
        var done: Int = 0
        var totalBytes: Long = 0L
        val failures = mutableListOf<String>()
        var onlyEntry: String? = null
        val createdFiles = mutableListOf<String>()
        val createdDirs = mutableListOf<String>()
        val backups = mutableMapOf<String, ByteArray>()

        fun checkCancelled() {
            if (isCancelled()) throw CancelledException()
        }

        fun wants(relative: String): Boolean {
            val only = onlyEntry ?: return true
            return relative == only || relative.startsWith("$only/")
        }

        fun report(label: String) {
            progress?.onProgress(done, 0, label)
        }
    }

    private fun extractZip(
        fs: PrivilegedFileSystem, bytes: ByteArray, destDir: String,
        state: ExtractState, password: String?
    ) {
        zipInput(bytes, password).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                state.checkCancelled()
                writeExtractedEntry(fs, destDir, entry.fileName, entry.isDirectory, state) { zis.readBytes() }
                entry = zis.nextEntry
            }
        }
    }

    private fun extractTar(
        fs: PrivilegedFileSystem,
        tis: TarArchiveInputStream,
        destDir: String,
        state: ExtractState
    ) {
        tis.use { stream ->
            var entry: TarArchiveEntry? = stream.nextTarEntry
            while (entry != null) {
                val e = entry
                state.checkCancelled()
                if (e.isSymbolicLink || e.isLink || (!e.isDirectory && !e.isFile)) {
                    // リンクや特殊ファイルを通常ファイル化すると、リンク経由の
                    // 展開先脱出や意味の取り違えにつながるため展開せず失敗として数える
                    state.failures += "${e.name}: リンク/特殊エントリは展開しません"
                    state.report(e.name)
                } else {
                    writeExtractedEntry(fs, destDir, e.name, e.isDirectory, state) { stream.readBytes() }
                }
                entry = stream.nextTarEntry
            }
        }
    }

    /** 7Zはランダムアクセスが必要なためSeekableByteChannel経由で読む(ストリーミング展開不可な形式) */
    private fun extractSevenZ(fs: PrivilegedFileSystem, bytes: ByteArray, destDir: String, state: ExtractState, password: String? = null) {
        sevenZInput(bytes, password).use { sevenZFile ->
            var entry: SevenZArchiveEntry? = sevenZFile.nextEntry
            while (entry != null) {
                val e = entry
                state.checkCancelled()
                writeExtractedEntry(fs, destDir, e.name, e.isDirectory, state) {
                    sevenZFile.getInputStream(e).readBytes()
                }
                entry = sevenZFile.nextEntry
            }
        }
    }

    /**
     * RAR展開(junrar)。UnRARライセンスに基づき「読み取り専用」。
     * ここで生成したデータをRAR形式へ再圧縮する処理は本アプリに実装しない。
     */
    private fun extractRar(fs: PrivilegedFileSystem, bytes: ByteArray, destDir: String, state: ExtractState) {
        Archive(ByteArrayInputStream(bytes)).use { archive ->
            var header = archive.nextFileHeader()
            while (header != null) {
                state.checkCancelled()
                val name = header.fileNameString.replace('\\', '/')
                if (header.isDirectory) {
                    writeExtractedEntry(fs, destDir, name, true, state) { ByteArray(0) }
                } else {
                    val out = ByteArrayOutputStream()
                    archive.extractFile(header, out)
                    writeExtractedEntry(fs, destDir, name, false, state) { out.toByteArray() }
                }
                header = archive.nextFileHeader()
            }
        }
    }

    private inline fun writeExtractedEntry(
        fs: PrivilegedFileSystem,
        destDir: String,
        rawName: String,
        isDirectory: Boolean,
        state: ExtractState,
        readBytes: () -> ByteArray
    ) {
        val relative = safeEntryPath(rawName)
        if (relative == null) {
            state.failures += "$rawName: 安全でないパスのため展開しません"
            state.report(rawName)
            return
        }
        if (!state.wants(relative)) return
        val dest = destDir.trimEnd('/')
        val outPath = "$dest/$relative"

        // 展開先配下に事前に置かれたシンボリックリンクを辿って外へ書かないよう、
        // 中間ディレクトリと宛先自体がリンクでないことを確認する
        val segments = relative.split('/')
        var current = dest
        for (segment in segments.dropLast(1)) {
            current = "$current/$segment"
            if (fs.isSymlink(current)) {
                state.failures += "$relative: 展開先にシンボリックリンクがあるため展開しません"
                state.report(relative)
                return
            }
        }
        if (fs.isSymlink(outPath)) {
            state.failures += "$relative: 展開先がシンボリックリンクのため上書きしません"
            state.report(relative)
            return
        }

        // ロールバック用に、今回作るフォルダと上書き前の内容を記録する
        run {
            var current = dest
            for (segment in segments) {
                current = "$current/$segment"
                if (!fs.exists(current) && current !in state.createdDirs) {
                    state.createdDirs += current
                }
            }
        }
        val existedBefore = fs.exists(outPath)
        if (!isDirectory && existedBefore && outPath !in state.backups) {
            val size = fs.fileSize(outPath).getOrNull() ?: Long.MAX_VALUE
            if (size <= 32L * 1024 * 1024) {
                fs.readFile(outPath).getOrNull()?.let { state.backups[outPath] = it }
            }
        }
        val result: Result<Unit> = if (isDirectory) {
            fs.mkdirs(outPath)
        } else {
            val parent = outPath.substringBeforeLast('/', "")
            val parentResult = if (parent.isNotEmpty()) fs.mkdirs(parent) else Result.success(Unit)
            parentResult.fold(
                onSuccess = {
                    val bytes = readBytes()
                    state.totalBytes += bytes.size
                    if (state.totalBytes > MAX_TOTAL_BYTES) {
                        Result.failure(
                            IOException("展開結果の合計サイズが上限(${MAX_TOTAL_BYTES / 1024 / 1024}MB)を超えました")
                        )
                    } else {
                        fs.writeFile(outPath, bytes)
                    }
                },
                onFailure = { Result.failure(it) }
            )
        }
        result.fold(
            onSuccess = {
                state.done++
                if (!isDirectory && !existedBefore) state.createdFiles += outPath
            },
            onFailure = { state.failures += "$relative: ${it.message}" }
        )
        state.report(relative)
    }
}
