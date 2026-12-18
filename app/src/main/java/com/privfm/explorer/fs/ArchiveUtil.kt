// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.fs

import com.github.junrar.Archive
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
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
import java.util.zip.ZipInputStream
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
 *  - 7Z            : Apache Commons Compress (Apache License 2.0) ※展開のみ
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
     * RAR/7Zは圧縮先として選べない(ライセンス上/未対応のため展開専用)。
     */
    fun compress(
        fs: PrivilegedFileSystem,
        entries: List<FileEntry>,
        destPath: String,
        format: Format,
        progress: Progress? = null,
        level: Int = -1
    ): Result<Unit> {
        if (format == Format.RAR) {
            return Result.failure(UnsupportedOperationException("RAR形式での圧縮はライセンス上サポートしていません(展開専用)"))
        }
        if (format == Format.SEVEN_Z) {
            return Result.failure(UnsupportedOperationException("7Z形式での圧縮は未対応です(展開のみ対応)"))
        }
        if (entries.isEmpty()) {
            return Result.failure(IllegalArgumentException("圧縮対象がありません"))
        }
        if (destPath.isBlank()) {
            return Result.failure(IllegalArgumentException("圧縮先が指定されていません"))
        }
        return try {
            val state = CompressState(progress, entries.size)
            val buffer = ByteArrayOutputStream()
            when (format) {
                Format.ZIP -> ZipOutputStream(buffer).apply {
                    if (level in 0..9) setLevel(level)
                }.use { zos ->
                    for (entry in entries) {
                        addToZip(fs, zos, entry, entry.name, state)
                        state.topLevelDone++
                    }
                }
                Format.TAR -> TarArchiveOutputStream(buffer).use { tos ->
                    for (entry in entries) {
                        addToTar(fs, tos, entry, entry.name, state)
                        state.topLevelDone++
                    }
                }
                Format.TAR_GZ -> TarArchiveOutputStream(
                    GzipCompressorOutputStream(buffer, GzipParameters().apply {
                        if (level in 0..9) compressionLevel = level
                    })
                ).use { tos ->
                    for (entry in entries) {
                        addToTar(fs, tos, entry, entry.name, state)
                        state.topLevelDone++
                    }
                }
                Format.TAR_BZ2 -> TarArchiveOutputStream(
                    BZip2CompressorOutputStream(buffer, (level.coerceIn(1, 9)).takeIf { level > 0 } ?: 9)
                ).use { tos ->
                    for (entry in entries) {
                        addToTar(fs, tos, entry, entry.name, state)
                        state.topLevelDone++
                    }
                }
                Format.TAR_XZ -> TarArchiveOutputStream(
                    XZCompressorOutputStream(buffer, level.coerceIn(0, 9).takeIf { level >= 0 } ?: 6)
                ).use { tos ->
                    for (entry in entries) {
                        addToTar(fs, tos, entry, entry.name, state)
                        state.topLevelDone++
                    }
                }
                else -> Unit
            }
            val bytes = buffer.toByteArray()
            if (bytes.size > MAX_ARCHIVE_BYTES) {
                return Result.failure(
                    IllegalStateException("アーカイブが大きすぎます(${bytes.size / 1024 / 1024}MB)。上限は${MAX_ARCHIVE_BYTES / 1024 / 1024}MBです")
                )
            }
            fs.writeFile(destPath, bytes)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private class CompressState(val progress: Progress?, val topLevelTotal: Int) {
        var topLevelDone: Int = 0
        var totalBytes: Long = 0L
        val seenNames = mutableSetOf<String>()

        fun addBytes(count: Int, label: String) {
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

    /** アーカイブ内エントリ一覧(VFS閲覧・テスト用)。展開はしない */
    fun listEntries(
        fs: PrivilegedFileSystem, archivePath: String, format: Format? = null
    ): Result<List<ArchiveEntryInfo>> {
        return try {
            val resolved = format ?: detectFormat(archivePath)
                ?: return Result.failure(IllegalArgumentException("未対応の拡張子です: $archivePath"))
            val size = fs.fileSize(archivePath).getOrNull()
            if (size != null && size > MAX_ARCHIVE_BYTES) {
                return Result.failure(IllegalStateException("アーカイブが大きすぎます"))
            }
            val bytes = fs.readFile(archivePath).getOrElse { return Result.failure(it) }
            val entries = mutableListOf<ArchiveEntryInfo>()
            when (resolved) {
                Format.ZIP -> ZipInputStream(bytes.inputStream()).use { zis ->
                    var e = zis.nextEntry
                    while (e != null) {
                        entries += ArchiveEntryInfo(e.name, e.isDirectory, e.size)
                        zis.closeEntry(); e = zis.nextEntry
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
                Format.SEVEN_Z -> SevenZFile(SeekableInMemoryByteChannel(bytes)).use { seven ->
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
        fs: PrivilegedFileSystem, archivePath: String, format: Format? = null
    ): Result<Int> {
        return try {
            val resolved = format ?: detectFormat(archivePath)
                ?: return Result.failure(IllegalArgumentException("未対応の拡張子です: $archivePath"))
            val bytes = fs.readFile(archivePath).getOrElse { return Result.failure(it) }
            var count = 0
            var total = 0L
            fun consume(data: ByteArray) {
                total += data.size
                if (total > MAX_TOTAL_BYTES) throw IOException("展開結果が上限を超えます")
            }
            when (resolved) {
                Format.ZIP -> ZipInputStream(bytes.inputStream()).use { zis ->
                    var e = zis.nextEntry
                    while (e != null) {
                        val data = zis.readBytes(); consume(data)
                        if (!e.isDirectory && e.crc != -1L) {
                            val crc = java.util.zip.CRC32().apply { update(data) }.value
                            if (crc != e.crc) throw IOException("CRC不一致: ${e.name}")
                        }
                        count++; zis.closeEntry(); e = zis.nextEntry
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
                Format.SEVEN_Z -> SevenZFile(SeekableInMemoryByteChannel(bytes)).use { seven ->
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
     * @param archivePath 展開元のアーカイブファイルパス
     * @param destDir 展開先のディレクトリ(存在しなければ作成)
     * @param format 明示指定しない場合は archivePath の拡張子から自動判定する
     */
    fun extract(
        fs: PrivilegedFileSystem,
        archivePath: String,
        destDir: String,
        format: Format? = null,
        progress: Progress? = null
    ): Result<Unit> {
        if (archivePath.isBlank() || destDir.isBlank() || destDir == "/") {
            return Result.failure(IllegalArgumentException("展開元・展開先が正しく指定されていません"))
        }
        return try {
            val resolvedFormat = format ?: detectFormat(archivePath)
                ?: return Result.failure(IllegalArgumentException("未対応の拡張子です: $archivePath"))
            val size = fs.fileSize(archivePath).getOrNull()
            if (size != null && size > MAX_ARCHIVE_BYTES) {
                return Result.failure(
                    IllegalStateException("アーカイブが大きすぎます(${size / 1024 / 1024}MB)。上限は${MAX_ARCHIVE_BYTES / 1024 / 1024}MBです")
                )
            }
            val bytes = fs.readFile(archivePath).getOrElse { return Result.failure(it) }
            fs.mkdirs(destDir).getOrElse { return Result.failure(it) }
            val state = ExtractState(progress)
            when (resolvedFormat) {
                Format.ZIP -> extractZip(fs, bytes, destDir, state)
                Format.TAR -> extractTar(fs, TarArchiveInputStream(bytes.inputStream()), destDir, state)
                Format.TAR_GZ -> extractTar(fs, TarArchiveInputStream(GzipCompressorInputStream(bytes.inputStream())), destDir, state)
                Format.TAR_BZ2 -> extractTar(fs, TarArchiveInputStream(BZip2CompressorInputStream(bytes.inputStream())), destDir, state)
                Format.TAR_XZ -> extractTar(fs, TarArchiveInputStream(XZCompressorInputStream(bytes.inputStream())), destDir, state)
                Format.SEVEN_Z -> extractSevenZ(fs, bytes, destDir, state)
                Format.RAR -> extractRar(fs, bytes, destDir, state)
            }
            if (state.failures.isEmpty()) {
                Result.success(Unit)
            } else {
                Result.failure(
                    IOException(
                        "${state.failures.size}件の展開に失敗しました(成功 ${state.done}件): " +
                            state.failures.take(3).joinToString(" / ")
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private class ExtractState(val progress: Progress?) {
        var done: Int = 0
        var totalBytes: Long = 0L
        val failures = mutableListOf<String>()

        fun report(label: String) {
            progress?.onProgress(done, 0, label)
        }
    }

    private fun extractZip(fs: PrivilegedFileSystem, bytes: ByteArray, destDir: String, state: ExtractState) {
        ZipInputStream(bytes.inputStream()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                writeExtractedEntry(fs, destDir, entry.name, entry.isDirectory, state) { zis.readBytes() }
                zis.closeEntry()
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
    private fun extractSevenZ(fs: PrivilegedFileSystem, bytes: ByteArray, destDir: String, state: ExtractState) {
        SevenZFile(SeekableInMemoryByteChannel(bytes)).use { sevenZFile ->
            var entry: SevenZArchiveEntry? = sevenZFile.nextEntry
            while (entry != null) {
                val e = entry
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
            onSuccess = { state.done++ },
            onFailure = { state.failures += "$relative: ${it.message}" }
        )
        state.report(relative)
    }
}
