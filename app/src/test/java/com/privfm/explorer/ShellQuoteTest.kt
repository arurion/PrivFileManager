// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer

import com.privfm.explorer.fs.ShellQuote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellQuoteTest {

    @Test
    fun quoteWrapsInSingleQuotes() {
        assertEquals("'/storage/emulated/0/a b.txt'", ShellQuote.quote("/storage/emulated/0/a b.txt"))
    }

    @Test
    fun quoteNeutralizesCommandSubstitution() {
        // 単一引用符の中では $(...) やバッククォートは展開されない
        assertEquals("'$(id>/tmp/x).txt'", ShellQuote.quote("$(id>/tmp/x).txt"))
        assertEquals("'`id`.txt'", ShellQuote.quote("`id`.txt"))
        assertEquals("'\$HOME.txt'", ShellQuote.quote("\$HOME.txt"))
    }

    @Test
    fun quoteEscapesSingleQuote() {
        assertEquals("'a'\\''b.txt'", ShellQuote.quote("a'b.txt"))
    }

    @Test
    fun packageNameValidation() {
        assertTrue(ShellQuote.isValidPackageName("com.example.app"))
        assertFalse(ShellQuote.isValidPackageName("com.example;id"))
        assertFalse(ShellQuote.isValidPackageName("com.example app"))
        assertFalse(ShellQuote.isValidPackageName("single"))
        assertFalse(ShellQuote.isValidPackageName("$(id).example"))
    }

    @Test
    fun chmodModeValidation() {
        assertTrue(ShellQuote.isValidChmodMode("644"))
        assertTrue(ShellQuote.isValidChmodMode("4755"))
        assertFalse(ShellQuote.isValidChmodMode("888"))
        assertFalse(ShellQuote.isValidChmodMode("644;id"))
        assertFalse(ShellQuote.isValidChmodMode(""))
    }

    @Test
    fun entryNameValidation() {
        assertTrue(ShellQuote.isValidEntryName("foo.bar.zip"))
        assertTrue(ShellQuote.isValidEntryName(".hidden"))
        assertFalse(ShellQuote.isValidEntryName(""))
        assertFalse(ShellQuote.isValidEntryName("."))
        assertFalse(ShellQuote.isValidEntryName(".."))
        assertFalse(ShellQuote.isValidEntryName("a/b"))
        assertFalse(ShellQuote.isValidEntryName("../evil"))
    }

    @Test
    fun destructiveTargetGuard() {
        assertTrue(ShellQuote.isSafeDestructiveTarget("/storage/emulated/0/foo"))
        assertFalse(ShellQuote.isSafeDestructiveTarget("/"))
        assertFalse(ShellQuote.isSafeDestructiveTarget(""))
        assertFalse(ShellQuote.isSafeDestructiveTarget(".."))
    }

    @Test
    fun descendantCheck() {
        assertTrue(ShellQuote.isSameOrDescendant("/a/b", "/a/b"))
        assertTrue(ShellQuote.isSameOrDescendant("/a/b", "/a/b/c"))
        assertTrue(ShellQuote.isSameOrDescendant("/a/b/", "/a/b/c"))
        assertFalse(ShellQuote.isSameOrDescendant("/a/b", "/a/bc"))
        assertFalse(ShellQuote.isSameOrDescendant("/a/b", "/a"))
    }
}
