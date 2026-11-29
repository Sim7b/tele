package io.github.sim7b.tele.data.remotecontrol

import io.github.sim7b.tele.data.storage.VodProgress
import io.github.sim7b.tele.data.vod.VodDetails
import io.github.sim7b.tele.data.vod.VodEpisode
import io.github.sim7b.tele.data.vod.VodKind
import io.github.sim7b.tele.data.vod.VodSeason
import io.github.sim7b.tele.data.vod.VodTitle
import io.github.sim7b.tele.data.vod.VodVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteTitlesTest {

    private fun title(kind: VodKind) = VodTitle(
        key = "k", kind = kind, title = "Silo", year = 2023, posterUrl = "https://img/p.jpg", backdropUrl = null, plot = "A silo.",
        genres = listOf("Drame"), rating = 8.06, tmdbId = null, imdbId = null, addedAt = null, entries = emptyList()
    )

    private val file = VodVersion(sourceId = "s", sourceName = "Plex", url = "https://srv/f.mkv", name = "f.mkv")

    @Test
    fun `a series sheet has its seasons, episodes, files and the episode to play`() {
        val e1 = VodEpisode("1:1", 1, 1, "Liberté", stillUrl = "https://img/e1.jpg", versions = listOf(file, file))
        val e2 = VodEpisode("1:2", 1, 2, "Pionniers", versions = listOf(file))
        val progress = mapOf(
            "k#1:1" to VodProgress("k#1:1", "k", 3_000_000, 3_000_000, 1),
            "k#1:2" to VodProgress("k#1:2", "k", 600_000, 3_000_000, 2)
        )
        val sheet = RemoteTitles.sheet(
            "k", VodDetails(title(VodKind.SERIES), seasons = listOf(VodSeason(1, listOf(e1, e2)))), progress, e2,
            versionLabel = { it.sourceName }, image = { url -> url?.let { "/api/image?u=$it" } }
        )
        assertTrue(sheet.getBoolean("series"))
        assertEquals("1:2", sheet.getString("next"))
        assertEquals(0.2, sheet.getJSONObject("nextProgress").getDouble("fraction"), 0.001)
        val episodes = sheet.getJSONArray("seasons").getJSONObject(0).getJSONArray("episodes")
        assertTrue(episodes.getJSONObject(0).getJSONObject("progress").getBoolean("watched"))
        assertEquals(2, episodes.getJSONObject(0).getJSONArray("versions").length())
        assertEquals("/api/image?u=https://img/e1.jpg", episodes.getJSONObject(0).getString("still"))
        assertTrue(episodes.getJSONObject(1).isNull("still"))
        assertEquals(8.1, sheet.getDouble("rating"), 0.001)
    }

    @Test
    fun `a movie sheet is not started yet`() {
        val sheet = RemoteTitles.sheet("k", VodDetails(title(VodKind.MOVIE), versions = listOf(file)), emptyMap(), null, { "x" }, { it })
        assertFalse(sheet.getBoolean("series"))
        assertTrue(sheet.isNull("progress"))
        assertFalse(sheet.has("seasons"))
    }

    @Test
    fun `only the pictures given to the phone are fetched by the TV`() {
        RemoteImages.clear()
        val address = RemoteImages.of("https://plex.local/photo?x=1&y=2")!!
        assertTrue(address.startsWith(RemoteImages.PATH + "?u=https%3A%2F%2F"))
        assertTrue(RemoteImages.allowed("https://plex.local/photo?x=1&y=2"))
        assertFalse(RemoteImages.allowed("http://192.168.1.1/admin"))
        assertNull(RemoteImages.of("file:///data/x"))
        assertNull(RemoteImages.of(null))
    }
}
