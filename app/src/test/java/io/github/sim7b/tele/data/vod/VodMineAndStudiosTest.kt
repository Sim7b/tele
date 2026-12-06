package io.github.sim7b.tele.data.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VodMineAndStudiosTest {
    private fun entry(id: String, kind: VodKind, category: String, added: Long) = VodEntry(
        sourceId = "plex", kind = kind, providerId = id, name = "Title $id", title = "Title $id", year = 2020, category = category, addedAt = added, tmdbId = id
    )

    @Test
    fun `my collection keeps the media server titles apart, with their own keys`() {
        val mine = VodLibrary.mine(listOf(entry("1", VodKind.MOVIE, "Films", 5), entry("2", VodKind.SERIES, "Séries", 9)))
        assertTrue(mine.all { it.key.startsWith(VodLibrary.MINE_PREFIX) })
        val rows = VodRows.mine(mine, emptyMap())
        assertEquals(listOf(VodRow.Kind.RECENT_MOVIES, VodRow.Kind.RECENT_SERIES, VodRow.Kind.GENRE, VodRow.Kind.GENRE), rows.map { it.kind })
        assertEquals(listOf("Films", "Séries"), rows.filter { it.kind == VodRow.Kind.GENRE }.map { it.name })
        assertTrue(VodLibrary.mine(emptyList()).isEmpty())
    }

    private fun title(key: String) = VodTitle(
        key = key, kind = VodKind.MOVIE, title = key, year = 2020, posterUrl = null, backdropUrl = null, plot = null,
        genres = emptyList(), rating = null, tmdbId = key, imdbId = null, addedAt = null, entries = emptyList()
    )

    @Test
    fun `a studio is offered from a few titles of the library, most popular first`() {
        val titles = listOf(title("a"), title("b"), title("c"), title("d"))
        val facts = mapOf(
            "a" to TmdbFacts(tmdbId = "a", studios = listOf(Studio("3", "Pixar")), popularity = 10.0),
            "b" to TmdbFacts(tmdbId = "b", studios = listOf(Studio("3", "Pixar Animation Studios")), popularity = 30.0),
            "c" to TmdbFacts(tmdbId = "c", studios = listOf(Studio("2", "Walt Disney Pictures"), Studio("3", "Pixar")), popularity = 20.0),
            "d" to TmdbFacts(tmdbId = "d", studios = listOf(Studio("41077", "A24")), popularity = 5.0)
        )
        val found = FilmStudio.inLibrary(titles, VodKind.MOVIE, facts)
        assertEquals(listOf("b", "c", "a"), found[FilmStudio.PIXAR]?.map { it.key })
        // Fewer than three titles: not offered
        assertTrue(FilmStudio.A24 !in found && FilmStudio.DISNEY !in found)
    }
}
