package com.indi3d.tvremote.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TextDiffTest {
    @Test fun appending_insertsOnlyNewText() = assertEquals(TextEdit(0, "lo"), textEdit("hel", "hello"))
    @Test fun deletingAtEnd_sendsBackspaces() = assertEquals(TextEdit(2, ""), textEdit("hello", "hel"))
    @Test fun replacingTail_deletesThenInserts() = assertEquals(TextEdit(3, "p me"), textEdit("helloo", "help me"))
    @Test fun clearing_deletesEverything() = assertEquals(TextEdit(5, ""), textEdit("hello", ""))
    @Test fun unchanged_isNoEdit() = assertEquals(TextEdit(0, ""), textEdit("same", "same"))
    @Test fun emoji_isNotSplitMidCharacter() = assertEquals(TextEdit(1, "😀"), textEdit("a😁", "a😀"))
}
