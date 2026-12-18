// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer

import com.privfm.explorer.fs.ArchiveUtil
import com.privfm.explorer.fs.FileTypeDetector
import org.junit.Assert.assertEquals
import org.junit.Test

class MagicDetectTest {
    @Test fun zipMagicWinsOverExtension() {
        val head = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0, 0)
        assertEquals(FileTypeDetector.Detected.ZIP, FileTypeDetector.detectByMagic(head))
        assertEquals(
            ArchiveUtil.Format.ZIP,
            FileTypeDetector.archiveFormatFor(FileTypeDetector.Detected.ZIP, "data.bin")
        )
    }

    @Test fun pngAndPdfAndText() {
        assertEquals(
            FileTypeDetector.Detected.PNG,
            FileTypeDetector.detectByMagic(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
        )
        assertEquals(
            FileTypeDetector.Detected.PDF,
            FileTypeDetector.detectByMagic("%PDF-1.7".toByteArray())
        )
        assertEquals(
            FileTypeDetector.Detected.TEXT,
            FileTypeDetector.detectByMagic("hello\n".toByteArray())
        )
    }

    @Test fun tarUstarAt257() {
        val head = ByteArray(512)
        "ustar".toByteArray().copyInto(head, 257)
        assertEquals(FileTypeDetector.Detected.TAR, FileTypeDetector.detectByMagic(head))
    }
}
