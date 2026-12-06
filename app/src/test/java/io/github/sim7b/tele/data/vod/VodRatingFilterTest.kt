package io.github.sim7b.tele.data.vod

import org.junit.Assert.assertEquals
import org.junit.Test

class VodRatingFilterTest {
    private fun title(key: String) = VodTitle(
        key = key, kind = VodKind.MOVIE, title = key, year = 2020, posterUrl = null, backdropUrl = null, plot = null,
        genres = emptyList(), rating = null, tmdbId = key, imdbId = null, addedAt = null, entries = emptyList()
    )

    private val titles = listOf(title("a"), title("b"), title("c"))
    private val facts = mapOf(
        "a" to TmdbFacts(tmdbId = "a", vote = 8.4, votes = 900),
        "b" to TmdbFacts(tmdbId = "b", vote = 6.2, votes = 900),
        // Too few votes: no rating
        "c" to TmdbFacts(tmdbId = "c", vote = 9.5, votes = 3)
    )

    @Test
    fun `only the titles rated at least the minimum are kept`() {
        val kept = VodBrowse.filter(titles, VodKind.MOVIE, VodFilter(minRating = 7), facts).map { it.key }
        assertEquals(listOf("a"), kept)
    }

    @Test
    fun `the ratings offered count the titles rated at least as much`() {
        assertEquals(listOf(8 to 1, 7 to 1, 6 to 2, 5 to 2), VodBrowse.options(titles, VodKind.MOVIE, facts).ratings)
    }
}

class VodBecauseWatchedTest {
    private fun title(key: String) = VodTitle(
        key = key, kind = VodKind.MOVIE, title = "T $key", year = 2020, posterUrl = null, backdropUrl = null, plot = null,
        genres = emptyList(), rating = null, tmdbId = key, imdbId = null, addedAt = null, entries = emptyList()
    )

    @Test
    fun `a row of the titles recommended after the one watched last`() {
        val progress = mapOf(
            "a" to io.github.sim7b.tele.data.storage.VodProgress("a", "a", 100, 1000, updatedAt = 1),
            "b" to io.github.sim7b.tele.data.storage.VodProgress("b", "b", 900, 1000, updatedAt = 5)
        )
        assertEquals("b", VodRows.lastWatched(progress))
        val rows = VodRows.build(listOf(title("a"), title("b"), title("c")), progress, emptyList(), becauseWatched = "b" to listOf("c", "b", "zz"))
        val row = rows.first { it.kind == VodRow.Kind.BECAUSE_WATCHED }
        assertEquals("T b", row.name)
        assertEquals(listOf("c"), row.titles.map { it.key })
    }
}
