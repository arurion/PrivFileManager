// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer

import com.privfm.explorer.fs.ArchiveUtil
import com.privfm.explorer.fs.FileEntry
import com.privfm.explorer.fs.FileTypeDetector
import com.privfm.explorer.fs.NaturalOrderComparator
import com.privfm.explorer.fs.SortMode
import com.privfm.explorer.fs.sortEntries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveAndSortTest {

    @Test
    fun safeEntryPathRejectsTraversal() {
        assertEquals("a/b.txt", ArchiveUtil.safeEntryPath("a/b.txt"))
        assertEquals("a/b.txt", ArchiveUtil.safeEntryPath("/a/b.txt"))
        assertEquals("a/b.txt", ArchiveUtil.safeEntryPath("a\\b.txt"))
        assertNull(ArchiveUtil.safeEntryPath("../evil.txt"))
        assertNull(ArchiveUtil.safeEntryPath("a/../../evil.txt"))
        assertNull(ArchiveUtil.safeEntryPath(""))
        assertNull(ArchiveUtil.safeEntryPath("/"))
    }

    @Test
    fun detectFormat() {
        assertEquals(ArchiveUtil.Format.TAR_GZ, ArchiveUtil.detectFormat("a.tar.gz"))
        assertEquals(ArchiveUtil.Format.ZIP, ArchiveUtil.detectFormat("a.ZIP"))
        assertEquals(ArchiveUtil.Format.RAR, ArchiveUtil.detectFormat("a.rar"))
        assertNull(ArchiveUtil.detectFormat("a.txt"))
    }

    private fun entry(name: String, isDir: Boolean = false, size: Long = 0) = FileEntry(
        name = name,
        path = "/$name",
        isDirectory = isDir,
        isSymlink = false,
        sizeBytes = size,
        permissions = if (isDir) "drwxr-xr-x" else "-rw-r--r--",
        owner = "root",
        group = "root"
    )

    @Test
    fun naturalOrder() {
        assertTrue(NaturalOrderComparator.compare("file2", "file10") < 0)
        assertTrue(NaturalOrderComparator.compare("file10", "file2") > 0)
        assertEquals(0, NaturalOrderComparator.compare("file", "file"))
    }

    @Test
    fun sortKeepsDirectoriesFirstWithSecondaryKey() {
        val entries = listOf(
            entry("b.txt", size = 100),
            entry("a.txt", size = 100),
            entry("folder", isDir = true, size = 9999)
        )
        val sorted = sortEntries(entries, SortMode.SIZE, ascending = true)
        assertEquals(listOf("folder", "a.txt", "b.txt"), sorted.map { it.name })
    }

    @Test
    fun binaryDetection() {
        assertFalse(FileTypeDetector.shouldOpenAsText("a.txt", byteArrayOf(0, 1, 2)))
        assertTrue(FileTypeDetector.shouldOpenAsText("a.txt", "hello".toByteArray()))
        assertFalse(FileTypeDetector.shouldOpenAsText("a.apk", "hello".toByteArray()))
        // UTF-16 BOM付きはテキストとして開ける
        assertTrue(
            FileTypeDetector.shouldOpenAsText(
                "a.txt",
                byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x61, 0)
            )
        )
    }

    @Test
    fun splitPartNaming() {
        assertEquals("/a/b.zip.001", ArchiveUtil.splitPartName("/a/b.zip", 1))
        assertEquals("/a/b.zip.012", ArchiveUtil.splitPartName("/a/b.zip", 12))
        assertTrue(ArchiveUtil.isSplitFirstPart("/a/b.zip.001"))
        assertFalse(ArchiveUtil.isSplitFirstPart("/a/b.zip.002"))
        assertFalse(ArchiveUtil.isSplitFirstPart("/a/b.zip"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun hexDumpRejectsNonPositiveLineWidth() {
        FileTypeDetector.hexDump(byteArrayOf(1, 2, 3), bytesPerLine = 0)
    }
}
