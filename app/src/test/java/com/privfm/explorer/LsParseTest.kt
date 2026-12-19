// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer

import com.privfm.explorer.fs.PrivilegedFileSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LsParseTest {

    @Test
    fun parsesRegularFileToyboxFormat() {
        val entry = PrivilegedFileSystem.parseLsLine(
            "-rw-rw---- 1 u0_a123 u0_a123 4096 2026-08-15 12:34 memo.txt",
            "/storage/emulated/0"
        )
        assertNotNull(entry)
        assertEquals("memo.txt", entry!!.name)
        assertEquals("/storage/emulated/0/memo.txt", entry.path)
        assertFalse(entry.isDirectory)
        assertEquals(4096L, entry.sizeBytes)
        assertTrue(entry.lastModifiedMillis > 0)
    }

    @Test
    fun parsesDirectoryAndSymlink() {
        val dir = PrivilegedFileSystem.parseLsLine(
            "drwxrwx--- 2 root sdcard_rw 4096 2026-08-15 12:34 Download",
            "/storage/emulated/0"
        )
        assertTrue(dir!!.isDirectory)

        val link = PrivilegedFileSystem.parseLsLine(
            "lrwxrwxrwx 1 root root 21 2026-08-15 12:34 sdcard -> /storage/emulated/0",
            "/"
        )
        assertTrue(link!!.isSymlink)
        assertEquals("sdcard", link.name)
        assertEquals("/storage/emulated/0", link.linkTarget)
    }

    @Test
    fun parsesSpecialFiles() {
        val device = PrivilegedFileSystem.parseLsLine(
            "crw-rw-rw- 1 root root 1, 3 2026-08-15 12:34 null",
            "/dev"
        )
        assertNotNull(device)
        assertTrue(device!!.isSpecialFile)
        assertEquals(0L, device.sizeBytes)

        val fifo = PrivilegedFileSystem.parseLsLine(
            "prw------- 1 root root 0 2026-08-15 12:34 pipe",
            "/dev"
        )
        assertTrue(fifo!!.isSpecialFile)

        val socket = PrivilegedFileSystem.parseLsLine(
            "srw-rw-rw- 1 root root 0 2026-08-15 12:34 sock",
            "/dev"
        )
        assertTrue(socket!!.isSpecialFile)
    }

    @Test
    fun parsesNameWithSpacesAndDollar() {
        val entry = PrivilegedFileSystem.parseLsLine(
            "-rw------- 1 u0_a1 u0_a1 10 2026-08-15 12:34 \$(id) test.txt",
            "/data"
        )
        assertEquals("\$(id) test.txt", entry!!.name)
    }

    @Test
    fun parsesGnuDateWithYear() {
        val millis = PrivilegedFileSystem.parseLsDate("Aug 15 2025")
        assertTrue(millis > 0)
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = millis
        assertEquals(2025, cal.get(java.util.Calendar.YEAR))
        assertEquals(java.util.Calendar.AUGUST, cal.get(java.util.Calendar.MONTH))
        assertEquals(15, cal.get(java.util.Calendar.DAY_OF_MONTH))
    }

    @Test
    fun rejectsTotalAndGarbage() {
        assertNull(PrivilegedFileSystem.parseLsLine("total 128", "/"))
        assertNull(PrivilegedFileSystem.parseLsLine("", "/"))
        assertNull(PrivilegedFileSystem.parseLsLine("not an ls line", "/"))
    }
}
