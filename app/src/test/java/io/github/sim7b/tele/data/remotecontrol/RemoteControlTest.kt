package io.github.sim7b.tele.data.remotecontrol

import io.github.sim7b.tele.data.model.SourceConfig
import io.github.sim7b.tele.data.model.SourceType
import io.github.sim7b.tele.data.transfer.MiniHttp
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class RemotePairingTest {

    @Test
    fun `a code pairs one phone, only once and only while valid`() {
        var saved: List<PairedPhone> = emptyList()
        val pairing = RemotePairing(emptyList(), { saved = it })
        val code = pairing.newCode(now = 0)
        assertNull(pairing.pair("WRONG123", "Pixel", now = 1))
        val token = pairing.pair(code.lowercase(), "Pixel", now = 2)
        assertNotNull(token)
        // Used: refused for a second phone
        assertNull(pairing.pair(code, "Other", now = 3))
        assertEquals(1, saved.size)
        // Only the hash is kept
        assertFalse(saved.single().tokenHash.contains(token!!))
        assertEquals("Pixel", pairing.phoneOf(token, now = 4)?.name)
        assertNull(pairing.phoneOf("not-the-token", now = 4))
    }

    @Test
    fun `a code expires and stops after a few wrong tries`() {
        val pairing = RemotePairing(emptyList(), {})
        val code = pairing.newCode(now = 0)
        assertNull(pairing.pair(code, "Late", now = RemotePairing.CODE_MS + 1))
        val again = pairing.newCode(now = 0)
        repeat(RemotePairing.MAX_WRONG_TRIES) { pairing.pair("XXXXXXXX", "Guess", now = 1) }
        assertNull(pairing.pair(again, "Right but too late", now = 2))
    }

    @Test
    fun `a revoked phone is refused and the list survives a round trip`() {
        var saved: List<PairedPhone> = emptyList()
        val pairing = RemotePairing(emptyList(), { saved = it })
        val token = pairing.pair(pairing.newCode(0), "Pixel", 1)!!
        val restored = RemotePairing(RemotePairing.fromJson(RemotePairing.toJson(saved)), {})
        assertNotNull(restored.phoneOf(token, 2))
        restored.revoke(restored.phones.single().id)
        assertNull(restored.phoneOf(token, 3))
        assertEquals(emptyList<PairedPhone>(), RemotePairing.fromJson("not json"))
    }
}

class RemoteControlServerTest {

    private class FakeApi : RemoteControlServer.Api {
        val keys = mutableListOf<RemoteKey>()
        val settings = mutableMapOf<String, String>()
        override suspend fun state() = JSONObject().put("app", true)
        override suspend fun key(key: RemoteKey): Boolean = keys.add(key)
        override suspend fun command(name: String, value: Int) = name == "seek"
        override suspend fun search(query: String) = JSONObject().put("q", query)
        override suspend fun play(kind: String, id: String) = kind == "channel"
        override suspend fun browse(id: String?): JSONObject? = if (id == null) JSONObject().put("sections", JSONArray()) else null
        override suspend fun title(id: String): JSONObject? = null
        override suspend fun playTitle(id: String, episode: String?, version: Int, fromStart: Boolean) = id == "t"
        override suspend fun image(url: String): io.github.sim7b.tele.data.transfer.MiniHttp.Response? = null
        override fun settings() = JSONObject()
        override fun setSetting(id: String, value: String): Boolean { settings[id] = value; return true }
        override fun sources() = JSONArray()
        override fun saveSource(json: JSONObject) = true
        override fun setSourceEnabled(id: String, enabled: Boolean) = true
    }

    private val api = FakeApi()
    private val pairing = RemotePairing(emptyList(), {})
    private val server = RemoteControlServer(pairing, api, { "PAGE" }, { "PAIR" }, 0)

    private fun request(method: String, target: String, headers: Map<String, String> = emptyMap(), body: String = ""): MiniHttp.Request {
        val all = mapOf("Host" to "192.168.1.20:8642") + headers
        val text = "$method $target HTTP/1.1\r\n" + all.entries.joinToString("") { "${it.key}: ${it.value}\r\n" } +
            "Content-Length: ${body.toByteArray().size}\r\n\r\n" + body
        return MiniHttp.read(ByteArrayInputStream(text.toByteArray()), maxBody = 16 * 1024)!!
    }

    private fun paired(): String {
        val code = pairing.newCode()
        val answer = runBlocking { server.handle(request("GET", "/pair?c=$code")) }
        assertEquals(303, answer.status)
        val cookie = answer.headers.getValue("Set-Cookie")
        assertTrue(cookie.contains("HttpOnly") && cookie.contains("SameSite=Strict"))
        return cookie.substringBefore(';')
    }

    @Test
    fun `an unpaired phone only gets the pairing page`() = runBlocking {
        assertEquals("PAIR", String(server.handle(request("GET", "/")).body))
        assertEquals(403, server.handle(request("GET", "/api/state")).status)
        assertEquals(403, server.handle(request("GET", "/pair?c=BADCODE1")).status)
    }

    @Test
    fun `a paired phone reads the state and sends keys with the header of the page`() = runBlocking {
        val cookie = paired()
        assertEquals("PAGE", String(server.handle(request("GET", "/", mapOf("Cookie" to cookie))).body))
        assertEquals(200, server.handle(request("GET", "/api/state", mapOf("Cookie" to cookie))).status)
        val key = server.handle(request("POST", "/api/key", mapOf("Cookie" to cookie, "X-Tele" to "1"), "{\"key\":\"OK\"}"))
        assertEquals(200, key.status)
        assertEquals(listOf(RemoteKey.OK), api.keys)
    }

    @Test
    fun `a title is played from the phone, a picture never given is not fetched`() = runBlocking {
        val cookie = paired()
        val headers = mapOf("Cookie" to cookie, "X-Tele" to "1")
        assertEquals(200, server.handle(request("POST", "/api/play/title", headers, "{\"id\":\"t\",\"episode\":\"1:2\"}")).status)
        assertEquals(400, server.handle(request("POST", "/api/play/title", headers, "{\"id\":\"other\"}")).status)
        assertEquals(403, server.handle(request("POST", "/api/play/title", mapOf("Cookie" to cookie), "{\"id\":\"t\"}")).status)
        assertEquals(404, server.handle(request("GET", "/api/image?u=http%3A%2F%2F192.168.1.1%2F", mapOf("Cookie" to cookie))).status)
        assertEquals(404, server.handle(request("GET", "/api/title?id=nope", mapOf("Cookie" to cookie))).status)
    }

    @Test
    fun `changes without the header, from another site or by a host name are refused`() = runBlocking {
        val cookie = paired()
        assertEquals(403, server.handle(request("POST", "/api/key", mapOf("Cookie" to cookie), "{\"key\":\"OK\"}")).status)
        assertEquals(
            403,
            server.handle(request("POST", "/api/key", mapOf("Cookie" to cookie, "X-Tele" to "1", "Origin" to "http://evil.example"), "{\"key\":\"OK\"}")).status
        )
        assertEquals(403, server.handle(request("GET", "/api/state", mapOf("Cookie" to cookie, "Host" to "evil.example:8642"))).status)
        assertEquals(400, server.handle(request("POST", "/api/settings", mapOf("Cookie" to cookie, "X-Tele" to "1"), "{not json")).status)
        assertTrue(api.keys.isEmpty())
    }

    @Test
    fun `the name of the phone comes from its browser`() {
        assertEquals("Pixel 8", RemoteControlServer.phoneName("Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit"))
        assertEquals("iPhone", RemoteControlServer.phoneName("Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X)"))
        assertEquals("Phone", RemoteControlServer.phoneName(null))
    }
}

class RemoteSourcesTest {

    private val xtream = SourceConfig(
        id = "x", name = "Provider", serverUrl = "http://provider.example:8080", type = SourceType.XTREAM, username = "user", password = "secret-password"
    )
    private val m3u = SourceConfig(id = "m", name = "List", serverUrl = "https://list.example/get.php?token=abcdef", type = SourceType.M3U)

    @Test
    fun `secrets are never sent to the phone`() {
        val text = RemoteSources.toJson(listOf(xtream, m3u)).toString()
        assertFalse(text.contains("secret-password"))
        assertFalse(text.contains("abcdef"))
        assertTrue(text.contains("\"hasPassword\":true"))
    }

    @Test
    fun `empty secret fields keep the values of the TV`() {
        val changed = RemoteSources.fromPhone(
            JSONObject().put("name", "Renamed").put("serverUrl", "").put("username", "").put("password", "").put("apiKey", "").put("epgUrl", "").put("userAgent", ""),
            xtream
        )!!
        assertEquals("Renamed", changed.name)
        assertEquals("secret-password", changed.password)
        assertEquals("http://provider.example:8080", changed.serverUrl)
        assertEquals("user", changed.username)
    }

    @Test
    fun `a new source needs a name and an address`() {
        val fields = JSONObject().put("type", "M3U").put("username", "").put("password", "").put("apiKey", "").put("epgUrl", "").put("userAgent", "")
        assertNull(RemoteSources.fromPhone(JSONObject(fields.toString()).put("name", "A"), null))
        assertNull(RemoteSources.fromPhone(JSONObject(fields.toString()).put("name", "A").put("serverUrl", "ftp://x"), null))
        assertEquals(SourceType.M3U, RemoteSources.fromPhone(JSONObject(fields.toString()).put("name", "A").put("serverUrl", "https://l.example/a.m3u"), null)?.type)
    }
}
