package io.github.sim7b.tele.data.simkl

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SimklTest {
    @Test
    fun `the PIN and its poll are read`() {
        val pin = Simkl.parsePin(JSONObject("""{"result":"OK","user_code":"AB12C","verification_url":"https://simkl.com/pin/","expires_in":900,"interval":5}"""), now = 0)
        assertEquals("AB12C", pin.userCode)
        assertEquals(900_000L, pin.expiresAt)
        assertEquals(Simkl.Poll.Pending, Simkl.parsePoll(JSONObject("""{"result":"KO","message":"Authorization pending"}""")))
        assertEquals(Simkl.Poll.Linked("tok"), Simkl.parsePoll(JSONObject("""{"result":"OK","access_token":"tok"}""")))
    }

    @Test
    fun `the plan to watch list gives the ids of the titles`() {
        val json = JSONObject("""{"movies":[{"movie":{"title":"Dune","ids":{"tmdb":"438631","imdb":"tt1160419"}}},{"movie":{"title":"Bad","ids":{"tmdb":"x1"}}}]}""")
        val items = Simkl.parseWatchlist(json, "movies", "movie")
        assertEquals("438631", items[0].tmdbId)
        assertEquals("tt1160419", items[0].imdbId)
        assertTrue(items[1].tmdbId == null)
        assertTrue(Simkl.parseWatchlist(JSONObject(), "shows", "show").isEmpty())
    }
}
