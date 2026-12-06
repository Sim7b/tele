package io.github.sim7b.tele.data.remote

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FanartTest {
    @Test
    fun `the logo of the language of the TV, else English, the most liked`() {
        val answer = JSONObject(
            """{"hdmovielogo":[{"url":"https://assets.fanart.tv/a.png","lang":"en","likes":"9"},{"url":"https://assets.fanart.tv/b.png","lang":"fr","likes":"1"},
            {"url":"https://assets.fanart.tv/c.png","lang":"fr","likes":"4"}],"moviebackground":[{"url":"https://assets.fanart.tv/bg.jpg","lang":"","likes":"1"}]}"""
        )
        assertEquals(TitleArtwork("https://assets.fanart.tv/c.png", "https://assets.fanart.tv/bg.jpg"), Fanart.pick(answer, movie = true, language = "fr"))
        assertEquals("https://assets.fanart.tv/a.png", Fanart.pick(answer, movie = true, language = "de").logo)
    }

    @Test
    fun `only https images of fanart are used, from the plugin too`() {
        assertTrue(Fanart.isFanartImage("https://images.fanart.tv/x.png"))
        assertFalse(Fanart.isFanartImage("http://assets.fanart.tv/x.png"))
        assertFalse(Fanart.isFanartImage("https://evil.example/x.png"))
        assertFalse(Fanart.isFanartImage("https://assets.fanart.tv.evil.example/x.png"))
        val server = Fanart.parseServer(JSONObject("""{"logo":"https://evil.example/l.png","backdrop":"https://assets.fanart.tv/b.jpg"}"""))
        assertNull(server?.logo)
        assertEquals("https://assets.fanart.tv/b.jpg", server?.backdrop)
    }
}
