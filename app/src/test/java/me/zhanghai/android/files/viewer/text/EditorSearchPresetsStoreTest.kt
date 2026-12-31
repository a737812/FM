/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import me.zhanghai.android.files.viewer.text.EditorSearchPresetsStore.Favorite
import me.zhanghai.android.files.viewer.text.EditorSearchPresetsStore.Recent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Issue #39: favorites and history of the editor's search bar. */
class EditorSearchPresetsStoreTest {
    private class Memory(var json: String? = null) : EditorSearchPresetsStore.Storage {
        var writes = 0

        override fun read(): String? = json

        override fun write(json: String) {
            this.json = json
            writes++
        }
    }

    private val memory = Memory()
    private val store = EditorSearchPresetsStore(memory)

    /** As after closing the app. */
    private fun reopened() = EditorSearchPresetsStore(Memory(memory.json))

    @Test
    fun favoritesAreKept() {
        store.addFavorite(Favorite("foo"))
        store.addFavorite(Favorite("^\\s+\"(.*)\"$", " Strings ", isRegex = true))
        assertEquals(
            listOf(Favorite("^\\s+\"(.*)\"$", "Strings", isRegex = true), Favorite("foo")), reopened().favorites
        )
        assertTrue(reopened().isFavorite("foo", isRegex = false))
        // The same text as an expression is another favorite.
        assertFalse(reopened().isFavorite("foo", isRegex = true))
    }

    @Test
    fun savingAFavoriteAgainOnlyRenamesIt() {
        store.addFavorite(Favorite("a"))
        store.addFavorite(Favorite("b"))
        store.addFavorite(Favorite("a", "First"))
        assertEquals(listOf(Favorite("b"), Favorite("a", "First")), store.favorites)
        store.addFavorite(Favorite(""))
        assertEquals(2, store.favorites.size)
    }

    @Test
    fun aFavoriteIsRemovedAlone() {
        store.addFavorite(Favorite("a"))
        store.addFavorite(Favorite("a", isRegex = true))
        store.recordSearch("a", isRegex = false)
        store.removeFavorite("a", isRegex = true)
        assertEquals(listOf(Favorite("a")), reopened().favorites)
        assertEquals(listOf(Recent("a")), reopened().searches)
    }

    @Test
    fun theHistoryHasTheLastOnesFirstAndEachOnce() {
        for (text in listOf("a", "b", "c", "a")) store.recordSearch(text, isRegex = false)
        assertEquals(listOf("a", "c", "b"), reopened().searches.map { it.text })
        // Searched for again as an expression: the same line, as it was used last.
        store.recordSearch("b", isRegex = true)
        assertEquals(listOf(Recent("b", isRegex = true), Recent("a"), Recent("c")), store.searches)

        for (text in listOf("x", "y", "x")) store.recordReplacement(text)
        assertEquals(listOf("x", "y"), reopened().replacements)
    }

    @Test
    fun theHistoryHasALimit() {
        for (i in 1..50) {
            store.recordSearch("s$i", isRegex = false)
            store.recordReplacement("r$i")
        }
        assertEquals(30, EditorSearchPresetsStore.MAX_HISTORY)
        assertEquals((50 downTo 21).map { "s$it" }, reopened().searches.map { it.text })
        assertEquals((50 downTo 21).map { "r$it" }, reopened().replacements)
    }

    @Test
    fun goingToTheNextMatchDoesNotWriteAgain() {
        repeat(5) {
            store.recordSearch("foo", isRegex = false)
            store.recordReplacement("bar")
        }
        assertEquals(2, memory.writes)
        store.recordSearch("", isRegex = false)
        store.recordReplacement("")
        store.recordSearch("x".repeat(EditorSearchPresetsStore.MAX_HISTORY_CHARS + 1), isRegex = false)
        assertEquals(2, memory.writes)
    }

    @Test
    fun eachHistoryIsClearedAloneAndTheFavoritesStay() {
        store.addFavorite(Favorite("a"))
        store.recordSearch("s", isRegex = false)
        store.recordReplacement("r")
        store.clearSearches()
        assertEquals(emptyList<Recent>(), reopened().searches)
        assertEquals(listOf("r"), reopened().replacements)
        store.clearReplacements()
        assertEquals(emptyList<String>(), reopened().replacements)
        assertEquals(listOf(Favorite("a")), reopened().favorites)
    }

    @Test
    fun spacesAndLineBreaksAreKeptInTheText() {
        store.addFavorite(Favorite("  \t"))
        store.recordReplacement(" → 漢字 🙂 ")
        assertEquals("  \t", reopened().favorites.single().text)
        assertEquals(" → 漢字 🙂 ", reopened().replacements.single())
    }

    @Test
    fun somethingUnreadableIsAsNothingSaved() {
        for (json in listOf("", "{", "[]", "{\"favorites\":3,\"searches\":[1,null,{}],\"replacements\":[null,{},\"ok\"]}")) {
            val broken = EditorSearchPresetsStore(Memory(json))
            assertEquals(json, emptyList<Favorite>(), broken.favorites)
            assertEquals(json, emptyList<Recent>(), broken.searches)
            broken.addFavorite(Favorite("a"))
            assertEquals(json, listOf(Favorite("a")), broken.favorites)
        }
    }
}
