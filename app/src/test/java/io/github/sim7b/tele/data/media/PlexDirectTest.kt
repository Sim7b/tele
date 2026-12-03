package io.github.sim7b.tele.data.media

import io.github.sim7b.tele.data.model.SourceConfig
import io.github.sim7b.tele.data.model.SourceType
import io.github.sim7b.tele.data.remote.AppDns
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlexDirectTest {

    private val hash = "ced14d0f0f8b407b9807becedbafcc78"
    private val name = "192-168-0-10.$hash.plex.direct"

    @Test
    fun `a plex direct name carries its address, read without any DNS`() {
        assertEquals("192.168.0.10", PlexDirect.addressOf(name)?.hostAddress)
        assertEquals("192.168.0.10", AppDns.lookup(name).single().hostAddress)
        assertNull(PlexDirect.addressOf("192-168-0-300.$hash.plex.direct"))
        assertNull(PlexDirect.addressOf("192-168-0-10.$hash.plex.direct.evil.com"))
        assertNull(PlexDirect.addressOf("plex.direct"))
        assertTrue(PlexDirect.isNameOf(name, "192.168.0.10"))
        assertFalse(PlexDirect.isNameOf(name, "192.168.0.11"))
        assertTrue(PlexDirect.isIpv4("192.168.0.10"))
        assertFalse(PlexDirect.isIpv4("plex.home"))
    }

    @Test
    fun `the server set by its IP is found in the plex tv list`() {
        val resources = JSONArray(
            """[{"name":"Player","provides":"client,player","connections":[{"address":"192.168.0.10","port":32400,"uri":"https://$name:32400"}]},
            {"name":"Home","provides":"server","connections":[
              {"protocol":"https","address":"82.1.2.3","port":32400,"uri":"https://82-1-2-3.$hash.plex.direct:32400"},
              {"protocol":"https","address":"192.168.0.10","port":32400,"uri":"https://$name:32400"}]}]"""
        )
        assertEquals("https://$name:32400/", PlexDirect.pick(resources, "https://192.168.0.10:32400".toHttpUrl()).toString())
        assertNull(PlexDirect.pick(resources, "https://192.168.0.10:32401".toHttpUrl()))
        // A listed address that does not carry the IP is never used
        val forged = JSONArray("""[{"provides":"server","connections":[{"address":"192.168.0.10","port":32400,"uri":"https://evil.example:32400"}]}]""")
        assertNull(PlexDirect.pick(forged, "https://192.168.0.10:32400".toHttpUrl()))
        assertNull(PlexDirect.pick(null, "https://192.168.0.10:32400".toHttpUrl()))
    }

    @Test
    fun `the external address of the server is the one listed for internet access`() {
        val resources = JSONArray(
            """[{"name":"Home","provides":"server","connections":[
              {"local":true,"protocol":"https","address":"192.168.0.10","port":32400,"uri":"https://$name:32400"},
              {"local":false,"protocol":"http","address":"82.1.2.3","port":32400,"uri":"http://82.1.2.3:32400"},
              {"local":false,"protocol":"https","address":"82.1.2.3","port":32400,"uri":"https://82-1-2-3.$hash.plex.direct:32400"}]}]"""
        )
        assertEquals("https://82-1-2-3.$hash.plex.direct:32400", PlexDirect.external(resources))
        // Only local connections: nothing to fill in
        val local = JSONArray("""[{"provides":"server","connections":[{"local":true,"protocol":"https","uri":"https://$name:32400"}]}]""")
        assertNull(PlexDirect.external(local))
        assertNull(PlexDirect.external(null))
    }

    @Test
    fun `the token follows the server to its plex direct name only`() {
        val config = SourceConfig(id = "p", name = "Plex", serverUrl = "192.168.0.10:32400", type = SourceType.PLEX, apiKey = "t")
        val auth = PlexVod.auth(config)!!
        assertTrue(auth.appliesTo("https://192.168.0.10:32400/library/sections".toHttpUrl()))
        assertTrue(auth.appliesTo("https://$name:32400/library/parts/1/file.mkv".toHttpUrl()))
        assertFalse(auth.appliesTo("http://$name:32400/".toHttpUrl()))
        assertFalse(auth.appliesTo("https://$name:443/".toHttpUrl()))
        assertFalse(auth.appliesTo("https://192-168-0-11.$hash.plex.direct:32400/".toHttpUrl()))
        // Other sources keep their exact origin
        val dispatcharr = io.github.sim7b.tele.data.remote.ApiKeyAuth("https://192.168.0.10:32400".toHttpUrl(), "k")
        assertFalse(dispatcharr.appliesTo("https://$name:32400/".toHttpUrl()))
    }
}
