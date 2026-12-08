package com.indi3d.tvremote.ui

/** How to turn the TV's text into the new text, typing at the end: [deleteCount] backspaces, then [insert]. */
data class TextEdit(val deleteCount: Int, val insert: String)

/**
 * Compares by Unicode code points so an emoji (a surrogate pair) is deleted or kept whole.
 * Assumes the TV's cursor sits at the end of its text, as it does while typing.
 */
fun textEdit(old: String, new: String): TextEdit {
    val a = old.codePoints().toArray()
    val b = new.codePoints().toArray()
    var common = 0
    while (common < a.size && common < b.size && a[common] == b[common]) common++
    return TextEdit(
        deleteCount = a.size - common,
        insert = String(b, common, b.size - common),
    )
}
