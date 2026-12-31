/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Issue #43: `^` and `$` in the editor's search. The time limits are for the endless loops. */
class EditorRegexSearchTest {
    private fun find(query: String, text: String, isCaseSensitive: Boolean = true): List<Pair<Int, Int>> {
        val matches = EditorRegexSearch.findAll(EditorRegexSearch.compile(query, isCaseSensitive), text)
        return (0 until matches.size).map { matches.start(it) to matches.end(it) }
    }

    private fun matches(query: String, text: String) =
        EditorRegexSearch.findAll(EditorRegexSearch.compile(query, true), text)

    private fun replaceAll(query: String, text: String, replacement: String): String {
        val result = EditorRegexSearch.replaceAll(EditorRegexSearch.compile(query, true), text, replacement)
            ?: return text
        return text.replaceRange(result.start, result.end, result.text)
    }

    @Test(timeout = 10_000)
    fun startOfLineIsThatOfEveryLine() {
        assertEquals(listOf(0 to 3, 8 to 11), find("^foo", "foo\nbar\nfoo foo\n"))
        assertEquals(listOf(0 to 3, 10 to 13), find("^foo", "foo\r\nbar\r\nfoo foo\r\n"))
    }

    @Test(timeout = 10_000)
    fun endOfLineIsThatOfEveryLine() {
        assertEquals(listOf(0 to 3, 8 to 11), find("bar$", "bar\nbar bar\nbarn"))
        // Before the "\r\n", not between its two characters.
        assertEquals(listOf(0 to 3, 9 to 12), find("bar$", "bar\r\nbar bar\r\nbarn"))
    }

    @Test(timeout = 10_000)
    fun emptyLinesAreFound() {
        assertEquals(listOf(2 to 2, 3 to 3), find("^$", "a\n\n\nb\n"))
        assertEquals(listOf(3 to 3), find("^$", "a\r\n\r\nb\r\n"))
        assertEquals(emptyList<Pair<Int, Int>>(), find("^$", "a\nb"))
    }

    @Test(timeout = 10_000)
    fun anExpressionWithoutCharactersFindsEveryLine() {
        assertEquals(listOf(0 to 0, 2 to 2, 4 to 4), find("^", "a\nb\nc"))
        assertEquals(listOf(1 to 1, 3 to 3, 5 to 5), find("$", "a\nb\nc"))
        assertEquals(listOf(1 to 1, 4 to 4, 7 to 7), find("$", "a\r\nb\r\nc"))
        // What comes after the last line break is not a line: neither one matches there.
        assertEquals(listOf(0 to 0, 2 to 2), find("^", "a\nb\n"))
        assertEquals(listOf(1 to 1, 3 to 3), find("$", "a\nb\n"))
    }

    @Test(timeout = 10_000)
    fun aWholeLineIsFoundOnce() {
        assertEquals(listOf(0 to 3, 4 to 4, 5 to 8), find("^.*$", "foo\n\nbar"))
        // Not "foo" and then its end.
        assertEquals(listOf(0 to 3, 4 to 7), find(".*", "foo\nbar"))
        assertEquals(listOf(0 to 3, 5 to 8), find("^.*$", "foo\r\nbar\r\n"))
    }

    @Test(timeout = 10_000)
    fun textIsAddedAtTheStartOfEveryLine() {
        assertEquals("// a\n// \n// b", replaceAll("^", "a\n\nb", "// "))
        assertEquals("// a\r\n// \r\n// b\r\n", replaceAll("^", "a\r\n\r\nb\r\n", "// "))
    }

    @Test(timeout = 10_000)
    fun textIsAddedAtTheEndOfEveryLine() {
        assertEquals("a;\n;\nb;", replaceAll("$", "a\n\nb", ";"))
        assertEquals("a;\r\nb;\r\n", replaceAll("$", "a\r\nb\r\n", ";"))
        assertEquals("[foo]\n[]\n[bar]", replaceAll("^.*$", "foo\n\nbar", "[$0]"))
    }

    @Test(timeout = 10_000)
    fun replacingAllReplacesLinesAndNothingElse() {
        assertEquals("x bar\nbar foo\nx", replaceAll("^foo", "foo bar\nbar foo\nfoo", "x"))
        assertEquals("foo x\r\nbar foo\r\nx", replaceAll("bar$", "foo bar\r\nbar foo\r\nbar", "x"))
        assertEquals("a\n-\nb", replaceAll("^$", "a\n\nb", "-"))
        // Empty lines removed.
        assertEquals("a\nb\n", replaceAll("^\\n", "a\n\n\nb\n", ""))
        // The replacement holds what is searched for: it is not looked at again.
        assertEquals("foofoo\nfoofoo", replaceAll("^foo", "foo\nfoo", "foofoo"))
    }

    @Test(timeout = 20_000)
    fun aLongTextEnds() {
        val lines = 200_000
        val text = "line\n".repeat(lines)
        val result = EditorRegexSearch.replaceAll(EditorRegexSearch.compile("^", true), text, "> ")!!
        assertEquals(lines, result.count)
        assertEquals("> line\n".repeat(lines), text.replaceRange(result.start, result.end, result.text))
        assertEquals(lines, matches("$", text).size)
        assertEquals(lines, matches("x*$", text).size)
    }

    @Test(timeout = 10_000)
    fun emptyMatchesDoNotCutAnEmoji() {
        assertEquals("-a-🙂-b-", replaceAll("x*", "a🙂b", "-"))
    }

    @Test
    fun groupsGoInTheReplacementAndOtherDollarsStay() {
        assertEquals("b=a\nd=c", replaceAll("^(\\w)=(\\w)$", "a=b\nc=d", "$2=$1"))
        assertEquals("cost $5", replaceAll("price", "cost price", "$5"))
        assertEquals("[$1]", replaceAll("(a)", "a", "[\\$1]"))
        // The first digit only, when there is no group 10.
        assertEquals("a0", replaceAll("(a)", "a", "$10"))
        assertEquals("C:\\dir\\new$", replaceAll("x", "x", "C:\\dir\\new$"))
        // An alternative that was not used.
        assertEquals("-", replaceAll("(a)|b", "b", "$1-"))
    }

    @Test
    fun oneMatchIsReplacedWhereItIs() {
        val pattern = EditorRegexSearch.compile("^(foo)", true)
        assertEquals("<foo>", EditorRegexSearch.replacementAt(pattern, "a\nfoo", 2, 5, "<$1>"))
        // Not a match any more: nothing is written.
        assertNull(EditorRegexSearch.replacementAt(pattern, "a foo", 2, 5, "x"))
        assertNull(EditorRegexSearch.replacementAt(pattern, "a", 2, 5, "x"))
        assertEquals(";", EditorRegexSearch.replacementAt(EditorRegexSearch.compile("$", true), "a\nb", 1, 1, ";"))
        assertNull(EditorRegexSearch.replaceAll(pattern, "bar", "x"))
    }

    @Test
    fun nextAndPreviousMoveOnFromAnEmptyMatch() {
        val starts = matches("^", "a\nb\nc")
        assertTrue(starts.hasEmpty)
        // With the cursor on one of them, the next is another one, and it goes round.
        assertEquals(1, starts.next(0, 0))
        assertEquals(2, starts.next(2, 2))
        assertEquals(0, starts.next(4, 4))
        assertEquals(2, starts.previous(0, 0))
        assertEquals(0, starts.previous(2, 2))
        // From the middle of a line.
        assertEquals(2, starts.next(3, 3))
        assertEquals(1, starts.previous(3, 3))
        assertEquals(1, starts.indexOf(2, 2))
        assertEquals(-1, starts.indexOf(2, 3))
    }

    @Test
    fun nextAndPreviousGoThroughTheMatches() {
        val found = matches("^foo", "foo\nbar\nfoo")
        assertFalse(found.hasEmpty)
        assertEquals(0, found.next(0, 0))
        assertEquals(1, found.next(0, 3))
        assertEquals(0, found.next(8, 11))
        assertEquals(1, found.previous(0, 3))
        assertEquals(0, found.previous(8, 11))
        assertEquals(-1, matches("^x", "foo").next(0, 0))
        assertEquals(-1, matches("^x", "foo").previous(0, 0))
    }

    /** What tapping Replace again and again does: each line gets the text once, then it stops. */
    @Test(timeout = 10_000)
    fun replacingOneByOneDoesNotStayInTheSameLine() {
        for ((query, replacement, expected) in listOf(
            Triple("$", ";", "a;\nb;\nc;"), Triple("^", "- ", "- a\n- b\n- c"), Triple("^.*$", "x", "x\nx\nx")
        )) {
            val pattern = EditorRegexSearch.compile(query, true)
            var text = "a\nb\nc"
            var index = 0
            var replaced = 0
            while (index >= 0) {
                val found = EditorRegexSearch.findAll(pattern, text)
                val start = found.start(index)
                val end = found.end(index)
                val new = EditorRegexSearch.replacementAt(pattern, text, start, end, replacement)!!
                text = text.replaceRange(start, end, new)
                index = EditorRegexSearch.findAll(pattern, text).nextAfterReplacing(start + new.length)
                assertTrue(query, ++replaced <= 3)
            }
            assertEquals(expected, text)
        }
    }

    @Test
    fun theCaseCountsOnlyWhenAsked() {
        assertEquals(1, find("^foo", "foo\nFOO", isCaseSensitive = true).size)
        assertEquals(2, find("^foo", "foo\nFOO", isCaseSensitive = false).size)
        assertEquals(2, find("^ñ", "ñu\nÑu", isCaseSensitive = false).size)
    }

    @Test
    fun aSearchHasALimitAndCanBeGivenUp() {
        val pattern = EditorRegexSearch.compile("a", true)
        val some = EditorRegexSearch.findAll(pattern, "aaaaa", maxMatches = 3)
        assertEquals(3, some.size)
        assertTrue(some.isTruncated)
        assertFalse(EditorRegexSearch.findAll(pattern, "aaa", maxMatches = 3).isTruncated)
        try {
            EditorRegexSearch.findAll(pattern, "aaa") { throw InterruptedException() }
            fail("it went on")
        } catch (_: InterruptedException) {
        }
    }
}
