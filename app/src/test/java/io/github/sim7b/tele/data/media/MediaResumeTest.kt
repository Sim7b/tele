package io.github.sim7b.tele.data.media

import io.github.sim7b.tele.data.storage.VodProgress
import io.github.sim7b.tele.data.vod.VodEntry
import io.github.sim7b.tele.data.vod.VodKind
import io.github.sim7b.tele.data.vod.VodLibrary
import io.github.sim7b.tele.data.vod.VodRow
import io.github.sim7b.tele.data.vod.VodRows
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaResumeTest {

    @Test
    fun `the plex continue watching gives the movie or the series and its episode`() {
        val list = PlexVod.parseResume(
            JSONObject(
                """{"Metadata":[
                {"type":"movie","ratingKey":"10","viewOffset":60000,"duration":7200000,"lastViewedAt":1700000000},
                {"type":"episode","ratingKey":"55","grandparentRatingKey":"20","parentIndex":2,"index":3,"viewOffset":1000,"duration":2400000},
                {"type":"episode","grandparentRatingKey":"21","parentIndex":1,"index":1,"viewOffset":0},
                {"type":"movie","ratingKey":"../x","viewOffset":5}]}"""
            )
        )
        assertEquals(listOf("10" to null, "20" to "2:3"), list.map { it.providerId to it.episodeKey })
        assertEquals(1_700_000_000_000L, list[0].viewedAt)
    }

    @Test
    fun `the jellyfin resume list is read the same way`() {
        val list = JellyfinVod.parseResume(
            JSONObject(
                """{"Items":[
                {"Type":"Movie","Id":"abc","RunTimeTicks":72000000000,"UserData":{"PlaybackPositionTicks":600000000,"LastPlayedDate":"2026-11-20T20:00:00.0000000Z"}},
                {"Type":"Episode","Id":"e1","SeriesId":"s1","ParentIndexNumber":1,"IndexNumber":4,"UserData":{"PlaybackPositionTicks":10000}},
                {"Type":"Episode","Id":"e2","SeriesId":"s2","ParentIndexNumber":1,"IndexNumber":4,"UserData":{"PlaybackPositionTicks":0}}]}"""
            )
        )
        assertEquals(listOf("abc" to null, "s1" to "1:4"), list.map { it.providerId to it.episodeKey })
        assertEquals(60_000L, list[0].positionMs)
    }

    @Test
    fun `a position of the server joins continue watching unless the TV has a later one`() {
        val resumes = listOf(
            MediaServer.Resume("10", null, 60_000, 7_200_000, viewedAt = 5_000),
            MediaServer.Resume("20", "2:3", 1_000, 2_400_000, viewedAt = 5_000),
            MediaServer.Resume("99", null, 1_000, 2_000, viewedAt = 5_000)
        )
        val keys = mapOf("plex|10" to "mine:a", "plex|20" to "mine:b")
        val local = mapOf("mine:b#2:3" to VodProgress("mine:b#2:3", "mine:b", 900_000, 2_400_000, updatedAt = 9_000))
        val found = MediaServer.progressFrom("plex", resumes, keys::get, local, now = 10_000)
        assertEquals(listOf("mine:a"), found.map { it.key })
        assertEquals(5_000L, found.single().updatedAt)
        // Later on the server, at another position: taken
        assertEquals(1, MediaServer.progressFrom("plex", resumes.take(2).map { it.copy(viewedAt = 9_500) }, keys::get, local, now = 10_000).count { it.titleKey == "mine:b" })
    }

    @Test
    fun `a library has its continue row, its latest titles, all of them and its genres`() {
        fun entry(id: String, genres: String) = VodEntry(
            sourceId = "plex", kind = VodKind.MOVIE, providerId = id, name = "T$id", title = "T$id", year = 2020,
            category = "Films", addedAt = id.toLong(), tmdbId = id, genres = VodLibrary.splitGenres(genres)
        )
        val titles = VodLibrary.mine((1..4).map { entry(it.toString(), if (it < 4) "Drame" else "Comédie") })
        val progress = mapOf(titles[0].key to VodProgress(titles[0].key, titles[0].key, 1_000, 100_000, 1))
        val rows = VodRows.mine(titles, progress)
        assertEquals(listOf(VodRow.Kind.CONTINUE, VodRow.Kind.RECENT_MOVIES, VodRow.Kind.GENRE, VodRow.Kind.GENRE), rows.map { it.kind })
        assertEquals(listOf("Films", "Drame"), rows.filter { it.kind == VodRow.Kind.GENRE }.map { it.name })
        assertTrue(rows.none { it.name == "Comédie" })
    }
}
