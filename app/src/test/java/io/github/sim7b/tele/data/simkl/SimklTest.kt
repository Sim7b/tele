package io.github.sim7b.tele.data.simkl

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SimklTest {

    @Test
    fun `every request carries the client id, the app name and its version`() {
        val url = Simkl.url("abc", "/sync/activities")
        assertEquals("abc", url.queryParameter("client_id"))
        assertEquals("tele", url.queryParameter("app-name"))
        assertTrue(!url.queryParameter("app-version").isNullOrBlank())
        assertEquals("api.simkl.com", url.host)
    }

    @Test
    fun `the device code is read, the complete address preferred`() {
        val pin = Simkl.parseDeviceCode(
            JSONObject(
                """{"device_code":"dc","user_code":"BDWP-HQPK","verification_uri":"https://simkl.com/pin",
                "verification_uri_complete":"https://simkl.com/pin?user_code=BDWP-HQPK","expires_in":900,"interval":5}"""
            ),
            now = 0
        )
        assertEquals("BDWP-HQPK", pin.userCode)
        assertEquals("https://simkl.com/pin?user_code=BDWP-HQPK", pin.verificationUriComplete)
        assertEquals(900_000L, pin.expiresAt)
        assertEquals(5, pin.intervalSeconds)
    }

    @Test
    fun `the poll answers are told apart`() {
        assertEquals(Simkl.Poll.Pending, Simkl.parsePollError(JSONObject("""{"error":"authorization_pending"}""")))
        assertEquals(Simkl.Poll.SlowDown, Simkl.parsePollError(JSONObject("""{"error":"slow_down"}""")))
        assertEquals(Simkl.Poll.Expired, Simkl.parsePollError(JSONObject("""{"error":"expired_token"}""")))
        assertEquals(Simkl.Poll.InvalidClient, Simkl.parsePollError(JSONObject("""{"error":"invalid_client"}""")))
        val session = Simkl.parseSession(
            JSONObject("""{"access_token":"simkl_at_x","token_type":"Bearer","expires_in":604800,"refresh_token":"simkl_rt_y","scope":"media:read media:write"}"""),
            now = 1_000
        )!!
        assertEquals("simkl_rt_y", session.refreshToken)
        assertEquals(1_000 + 604_800_000L, session.expiresAt)
        assertNull(Simkl.parseSession(JSONObject("""{"access_token":"x"}"""), now = 0))
    }

    @Test
    fun `only the buckets that moved are fetched again`() {
        val saved = JSONObject("""{"all":"a","movies":{"plantowatch":"1","removed_from_list":"1"},"tv_shows":{"plantowatch":"1"}}""")
        val now = JSONObject("""{"all":"b","movies":{"plantowatch":"2","removed_from_list":"1"},"tv_shows":{"plantowatch":"1"}}""")
        assertTrue(Simkl.moved(now, saved, listOf("plantowatch")))
        assertFalse(Simkl.moved(now, saved, listOf("removed_from_list")))
    }

    @Test
    fun `the watchlist merges the changes and keeps the plan to watch titles`() {
        val items = LinkedHashMap<String, SimklItem>()
        Simkl.merge(
            items,
            JSONObject(
                """{"movies":[{"status":"plantowatch","movie":{"title":"Dune","year":2021,"ids":{"simkl":1,"tmdb":"438631","imdb":"tt1160419"}}}],
                "shows":[{"status":"watching","show":{"title":"Silo","ids":{"simkl":2,"tmdb":"125988"}}}]}"""
            )
        )
        val list = SimklWatchlist("{}", items.values.toList())
        assertEquals(listOf("438631"), list.planned.map { it.tmdbId })
        // Moved out of the plan to watch list: no longer in the row
        Simkl.merge(items, JSONObject("""{"movies":[{"status":"completed","movie":{"title":"Dune","ids":{"simkl":1,"tmdb":"438631"}}}]}"""))
        assertTrue(SimklWatchlist("{}", items.values.toList()).planned.isEmpty())
        // Kept on the TV and read back
        val restored = SimklWatchlist.fromJson(SimklWatchlist("""{"all":"a"}""", items.values.toList()).toJson())!!
        assertEquals(2, restored.items.size)
        assertEquals(setOf("1", "2"), Simkl.ids(JSONObject("""{"movies":[{"movie":{"ids":{"simkl":1}}}],"shows":[{"show":{"ids":{"simkl":2}}}]}""")))
    }
}
