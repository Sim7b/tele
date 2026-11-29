package io.github.sim7b.tele.data.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class VodSharedTest {

    @Test
    fun `equal texts and lists give one instance`() {
        val text = VodShared.text(String(charArrayOf('D', 'r', 'a', 'm', 'e')))
        assertSame(text, VodShared.text(String(charArrayOf('D', 'r', 'a', 'm', 'e'))))
        val list = VodShared.list(listOf("Drame", "Guerre"))
        assertSame(list, VodShared.list(mutableListOf("Drame", "Guerre")))
        assertEquals(emptyList<String>(), VodShared.list(emptyList()))
        assertEquals(null, VodShared.text(null))
    }

    @Test
    fun `a title is known to TMDB by its id or by the search of the TV`() {
        fun title(tmdbId: String?) = VodTitle(
            key = "movie:x", kind = VodKind.MOVIE, title = "X", year = null, posterUrl = null, backdropUrl = null, plot = null,
            genres = emptyList(), rating = null, tmdbId = tmdbId, imdbId = null, addedAt = null, entries = emptyList()
        )
        assertTrue(VodDisplay.isKnownToTmdb(title("42")) { null })
        assertFalse(VodDisplay.isKnownToTmdb(title(null)) { null })
        assertFalse(VodDisplay.isKnownToTmdb(title(" ")) { TmdbFacts(tmdbId = null) })
        assertTrue(VodDisplay.isKnownToTmdb(title(null)) { TmdbFacts(tmdbId = "42") })
    }

    @Test
    fun `the TMDB filter is on by default and kept`() {
        assertTrue(VodDisplay().tmdbOnly)
        assertTrue(VodDisplay.fromJson(org.json.JSONObject()).tmdbOnly)
        assertFalse(VodDisplay.fromJson(VodDisplay(tmdbOnly = false).toJson()).tmdbOnly)
    }
}

class VodShareEntriesTest {
    @Test
    fun `the catalogs take the entries of the library read from the device`() {
        fun entry(id: String) = VodEntry(sourceId = "a", kind = VodKind.MOVIE, providerId = id, name = "Film $id", title = "Film $id", year = 2020)
        val inLibrary = entry("1")
        val title = VodTitle(
            key = "movie:film 1:2020", kind = VodKind.MOVIE, title = "Film 1", year = 2020, posterUrl = null, backdropUrl = null, plot = null,
            genres = emptyList(), rating = null, tmdbId = null, imdbId = null, addedAt = null, entries = listOf(inLibrary)
        )
        val catalogCopy = entry("1")
        val other = entry("2")
        val shared = VodLibrary.shareEntries(listOf(title), listOf(listOf(catalogCopy, other)))
        assertSame(inLibrary, shared.single()[0])
        assertSame(other, shared.single()[1])
    }
}
