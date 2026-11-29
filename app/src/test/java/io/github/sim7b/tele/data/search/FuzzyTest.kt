package io.github.sim7b.tele.data.search

import io.github.sim7b.tele.data.model.Channel
import io.github.sim7b.tele.data.vod.VodBrowse
import io.github.sim7b.tele.data.vod.VodKind
import io.github.sim7b.tele.data.vod.VodTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FuzzyTest {

    @Test
    fun `typing mistakes are forgiven within a few edits`() {
        assertEquals(0, Fuzzy.distance("break", "breaking"))
        assertEquals(1, Fuzzy.distance("brekin", "breaking"))
        assertEquals(1, Fuzzy.distance("braeking", "breaking"))
        assertEquals(2, Fuzzy.distance("braekng", "breaking"))
        assertNull(Fuzzy.distance("bad", "bed"))
        assertNull(Fuzzy.distance("matrix", "avatar"))
    }

    private fun title(name: String) = VodTitle(
        key = "movie:$name", kind = VodKind.SERIES, title = name, year = null, posterUrl = null, backdropUrl = null, plot = null,
        genres = emptyList(), rating = null, tmdbId = null, imdbId = null, addedAt = null, entries = emptyList()
    )

    @Test
    fun `a title is found despite typing mistakes, after the exact ones`() {
        val index = VodBrowse.index(listOf(title("Breaking Bad"), title("Bad Boys"), title("The Office")))
        assertEquals(listOf("Breaking Bad"), VodBrowse.search(index, "brekin bad", emptyMap()).map { it.title })
        val bad = VodBrowse.search(index, "bad", emptyMap()).map { it.title }
        assertEquals(listOf("Bad Boys", "Breaking Bad"), bad)
        assertTrue(VodBrowse.search(index, "offise", emptyMap()).any { it.title == "The Office" })
    }

    @Test
    fun `a channel is found despite typing mistakes`() {
        val channels = listOf(Channel(id = "1", name = "Eurosport 1", group = "", streamUrl = "u"), Channel(id = "2", name = "TF1", group = "", streamUrl = "u"))
        assertEquals(listOf("Eurosport 1"), ChannelSearch.search(channels, "eurospot").map { it.name })
    }
}
