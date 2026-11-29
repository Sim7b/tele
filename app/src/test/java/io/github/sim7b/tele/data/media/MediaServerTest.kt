package io.github.sim7b.tele.data.media

import io.github.sim7b.tele.data.model.SourceConfig
import io.github.sim7b.tele.data.model.SourceType
import io.github.sim7b.tele.data.vod.VodCategory
import io.github.sim7b.tele.data.vod.VodKind
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaServerTest {

    private val jellyfin = SourceConfig(id = "j", name = "Maison", serverUrl = "http://192.168.1.10:8096", type = SourceType.JELLYFIN, username = "sam", password = "pw")
    private val plex = SourceConfig(id = "p", name = "Plex", serverUrl = "http://192.168.1.11:32400", type = SourceType.PLEX, apiKey = "plex-token")

    @Test
    fun `a Jellyfin movie becomes an entry with its ids and images`() {
        val item = JSONObject(
            """{"Id":"a1b2c3","Name":"Dune","ProductionYear":2021,"Overview":"Paul.","Genres":["Science Fiction","Adventure"],
            "ProviderIds":{"Tmdb":"438631","Imdb":"tt1160419"},"DateCreated":"2024-01-02T10:00:00.0000000Z"}"""
        )
        val entry = JellyfinVod.entry(jellyfin, VodCategory(VodKind.MOVIE, "lib", "Films"), item)!!
        assertEquals("438631", entry.tmdbId)
        assertEquals("tt1160419", entry.imdbId)
        assertEquals(2021, entry.year)
        assertEquals("http://192.168.1.10:8096/Items/a1b2c3/Images/Primary?fillWidth=342&quality=85", entry.posterUrl)
        assertEquals("Films", entry.category)
        // An id that is not one (a path) is refused
        assertNull(JellyfinVod.entry(jellyfin, VodCategory(VodKind.MOVIE, "lib", "Films"), JSONObject("""{"Id":"../Users","Name":"x"}""")))
    }

    @Test
    fun `a Plex movie becomes an entry, its images resized by the server`() {
        val item = JSONObject(
            """{"ratingKey":"123","title":"Dune","year":2021,"thumb":"/library/metadata/123/thumb/1","addedAt":1700000000,
            "Guid":[{"id":"imdb://tt1160419"},{"id":"tmdb://438631"}],"Genre":[{"tag":"Science Fiction"}]}"""
        )
        val entry = PlexVod.entry(plex, VodCategory(VodKind.MOVIE, "1", "Films"), item)!!
        assertEquals("438631", entry.tmdbId)
        assertEquals(1_700_000_000_000L, entry.addedAt)
        val poster = entry.posterUrl!!.toHttpUrl()
        assertEquals("/library/metadata/123/thumb/1", poster.queryParameter("url"))
        // The token never goes in an address
        assertFalse(entry.posterUrl!!.contains("plex-token"))
    }

    @Test
    fun `the token goes to the server only, never to VLC`() {
        val auth = PlexVod.auth(plex)!!
        assertTrue(auth.appliesTo("http://192.168.1.11:32400/library/parts/1/file.mkv".toHttpUrl()))
        assertFalse(auth.appliesTo("http://other.example/x".toHttpUrl()))
        assertEquals(PlexVod.HEADER, auth.header)
        assertFalse(io.github.sim7b.tele.playback.Vlc.canOpen(SourceType.PLEX, "http://192.168.1.11:32400/library/parts/1/file.mkv"))
        assertFalse(io.github.sim7b.tele.playback.Vlc.canOpen(SourceType.JELLYFIN, "http://192.168.1.10:8096/Videos/a/stream"))
    }

    @Test
    fun `the plex pin is read`() {
        val pin = PlexVod.parsePin(JSONObject("""{"id":42,"code":"AB12","expiresIn":900}"""), now = 0)
        assertEquals(42L, pin.id)
        assertEquals("AB12", pin.code)
        assertTrue(MediaServer.safeId("a1-B2"))
        assertFalse(MediaServer.safeId("a/b"))
    }
}
