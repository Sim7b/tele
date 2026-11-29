package io.github.sim7b.tele.data.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VodOriginalsTest {
    private fun title(key: String, kind: VodKind) = VodTitle(
        key = key, kind = kind, title = key, year = 2020, posterUrl = null, backdropUrl = null, plot = null,
        genres = emptyList(), rating = null, tmdbId = key, imdbId = null, addedAt = null, entries = emptyList()
    )

    private val titles = listOf(
        title("ted-lasso", VodKind.SERIES), title("silo", VodKind.SERIES), title("bureau", VodKind.SERIES),
        title("french-film", VodKind.MOVIE), title("napoleon", VodKind.MOVIE)
    )
    private val facts = mapOf(
        "ted-lasso" to TmdbFacts(tmdbId = "1", studios = listOf(Studio("2552", "Apple TV+")), popularity = 50.0),
        "silo" to TmdbFacts(tmdbId = "2", studios = listOf(Studio("2552", "Apple TV"), Studio("9", "AMC Studios")), popularity = 80.0),
        "bureau" to TmdbFacts(tmdbId = "3", studios = listOf(Studio("285", "Canal+")), popularity = 20.0),
        // Canal+ co-finances most French films: not one of its originals
        "french-film" to TmdbFacts(tmdbId = "4", studios = listOf(Studio("104", "Canal+")), popularity = 10.0),
        "napoleon" to TmdbFacts(tmdbId = "5", studios = listOf(Studio("194232", "Apple Studios")), popularity = 30.0)
    )

    @Test
    fun `the originals of a service come from the network or studio TMDB gives`() {
        assertEquals(listOf("silo", "ted-lasso"), VodBrowse.originalsOf(titles, StreamingPlatform.APPLE_TV_PLUS, VodKind.SERIES, facts).map { it.key })
        assertEquals(listOf("napoleon"), VodBrowse.originalsOf(titles, StreamingPlatform.APPLE_TV_PLUS, VodKind.MOVIE, facts).map { it.key })
        assertEquals(listOf("bureau"), VodBrowse.originalsOf(titles, StreamingPlatform.CANAL_PLUS, VodKind.SERIES, facts).map { it.key })
        assertTrue(VodBrowse.originalsOf(titles, StreamingPlatform.CANAL_PLUS, VodKind.MOVIE, facts).isEmpty())
    }

    @Test
    fun `the row of a service shows its originals without a TMDB key`() {
        val rows = VodRows.build(titles, emptyMap(), emptyList(), facts = facts)
        val apple = rows.first { it.kind == VodRow.Kind.PLATFORM && it.platform == StreamingPlatform.APPLE_TV_PLUS && it.titles.any { t -> t.kind == VodKind.SERIES } }
        assertEquals(listOf("silo", "ted-lasso"), apple.titles.map { it.key })
    }
}
