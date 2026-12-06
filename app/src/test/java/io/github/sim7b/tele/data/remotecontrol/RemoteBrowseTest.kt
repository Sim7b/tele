package io.github.sim7b.tele.data.remotecontrol

import io.github.sim7b.tele.data.model.SourceType
import io.github.sim7b.tele.data.storage.VodCollection
import io.github.sim7b.tele.data.vod.VodEntry
import io.github.sim7b.tele.data.vod.VodKind
import io.github.sim7b.tele.data.vod.VodTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteBrowseTest {

    private fun title(key: String, kind: VodKind, source: String, library: String = "", added: Long = 0) = VodTitle(
        key = key, kind = kind, title = key, year = 2024, posterUrl = null, backdropUrl = null, plot = null, genres = emptyList(),
        rating = null, tmdbId = null, imdbId = null, addedAt = added,
        entries = listOf(VodEntry(sourceId = source, kind = kind, providerId = key, name = key, title = key, year = null, category = library))
    )

    private val browse = RemoteBrowse(
        titles = listOf(title("m1", VodKind.MOVIE, "x", added = 1), title("m2", VodKind.MOVIE, "x", added = 2), title("s1", VodKind.SERIES, "x")),
        mine = listOf(title("mine:p1", VodKind.MOVIE, "plex", "Films 4K"), title("mine:p2", VodKind.SERIES, "plex", "Séries"), title("mine:j1", VodKind.MOVIE, "jf", "Movies")),
        servers = mapOf("plex" to SourceType.PLEX, "jf" to SourceType.JELLYFIN),
        collections = listOf(VodCollection("c1", "Noël", listOf("m2", "mine:p1")), VodCollection("c2", "Vide", emptyList())),
        label = { it.name }
    )

    @Test
    fun `the phone menu is organized as on the TV`() {
        val sections = browse.menu().getJSONArray("sections")
        val labels = (0 until sections.length()).map { sections.getJSONObject(it).getString("label") }
        assertEquals(listOf("VOD", "PLEX", "JELLYFIN"), labels)
        val vod = sections.getJSONObject(0).getJSONArray("items")
        assertEquals(listOf("vod:MOVIE", "vod:SERIES", "sel:c1"), (0 until vod.length()).map { vod.getJSONObject(it).getString("id") })
        val plex = sections.getJSONObject(1).getJSONArray("items")
        assertEquals(listOf("Films 4K", "Séries"), (0 until plex.length()).map { plex.getJSONObject(it).getString("label") })
    }

    @Test
    fun `each menu lists its titles, the latest first`() {
        fun ids(id: String) = browse.titlesOf(id)!!.getJSONArray("titles").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("id") } }
        assertEquals(listOf("m2", "m1"), ids("vod:MOVIE"))
        assertEquals(listOf("mine:p1"), ids("lib:PLEX:Films 4K"))
        assertEquals(listOf("m2", "mine:p1"), ids("sel:c1"))
        assertEquals("2024 · ▤ · PLEX", browse.titlesOf("lib:PLEX:Séries")!!.getJSONArray("titles").getJSONObject(0).getString("detail"))
        assertNull(browse.titlesOf("lib:DISPATCHARR:x"))
        assertNull(browse.titlesOf("../etc"))
    }
}
