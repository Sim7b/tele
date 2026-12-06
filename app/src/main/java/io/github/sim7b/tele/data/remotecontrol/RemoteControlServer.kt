package io.github.sim7b.tele.data.remotecontrol

import android.util.Log
import io.github.sim7b.tele.data.transfer.MiniHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.IOException
import java.net.BindException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException

/**
 * The page of the TV for a phone of the same network: its remote (what plays, the controls, the arrows, launching
 * a channel or a title) and its settings. Only a phone paired by the code of the QR code of the TV gets an answer
 * (its secret in a cookie); requests that change something also need a header a page of another site cannot send,
 * and an address the TV answers at (no DNS rebinding). Requests are small, read with a timeout, a few at a time.
 */
class RemoteControlServer(
    private val pairing: RemotePairing,
    private val api: Api,
    private val page: () -> String,
    private val pairedPage: (ok: Boolean) -> String,
    preferredPort: Int
) {
    /** The answers of the app, apart from the HTTP side (tested on the JVM). */
    interface Api {
        suspend fun state(): JSONObject?
        suspend fun key(key: RemoteKey): Boolean
        suspend fun command(name: String, value: Int): Boolean
        suspend fun search(query: String): JSONObject?
        suspend fun play(kind: String, id: String): Boolean
        suspend fun browse(id: String?): JSONObject?
        suspend fun title(id: String): JSONObject?
        suspend fun playTitle(id: String, episode: String?, version: Int, fromStart: Boolean): Boolean
        suspend fun image(url: String): MiniHttp.Response?
        fun settings(): JSONObject
        fun setSetting(id: String, value: String): Boolean
        fun sources(): org.json.JSONArray
        fun saveSource(json: JSONObject): Boolean
        fun setSourceEnabled(id: String, enabled: Boolean): Boolean
    }

    private val server: ServerSocket = try {
        ServerSocket(preferredPort)
    } catch (e: BindException) {
        // Taken (another app): any free port, the phones pair again with the new address
        ServerSocket(0)
    }
    private var job: Job? = null
    private val permits = Semaphore(MAX_CONNECTIONS)

    val port: Int get() = server.localPort

    fun start(scope: CoroutineScope) {
        job = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val socket = try {
                    server.accept()
                } catch (e: SocketException) {
                    break
                }
                // Busy: dropped rather than queued
                if (!permits.tryAcquire()) {
                    socket.close()
                    continue
                }
                launch {
                    try {
                        socket.use { serve(it) }
                    } finally {
                        permits.release()
                    }
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        try {
            server.close()
        } catch (e: IOException) {
            Log.w(TAG, "Remote control server not closed: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun serve(socket: Socket) {
        try {
            socket.soTimeout = READ_TIMEOUT_MS
            val request = MiniHttp.read(BufferedInputStream(socket.getInputStream()), MAX_HEAD_BYTES, MAX_BODY_BYTES) ?: return
            MiniHttp.write(socket.getOutputStream(), handle(request))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "Remote control request dropped: ${e.javaClass.simpleName}")
        }
    }

    /** The answer to [request]. */
    internal suspend fun handle(request: MiniHttp.Request, now: Long = System.currentTimeMillis()): MiniHttp.Response {
        // DNS rebinding: only addresses, never a name another site could point here
        if (!hostAllowed(request.header("host"))) return MiniHttp.Response.status(403)
        if (request.method == "GET" && request.path == "/pair") {
            val code = request.query["c"].orEmpty().take(RemotePairing.CODE_LENGTH * 2)
            val token = pairing.pair(code, phoneName(request.header("user-agent")), now)
                ?: return MiniHttp.Response.html(pairedPage(false), 403)
            return MiniHttp.Response.redirect(
                "/",
                mapOf("Set-Cookie" to "$COOKIE=$token; Max-Age=$COOKIE_AGE_S; Path=/; HttpOnly; SameSite=Strict")
            )
        }
        val phone = pairing.phoneOf(request.cookie(COOKIE), now)
        if (request.method == "GET" && request.path == "/") {
            return MiniHttp.Response.html(if (phone == null) pairedPage(false) else page())
        }
        if (phone == null) return MiniHttp.Response.status(403)
        if (!request.path.startsWith("/api/")) return MiniHttp.Response.status(404)
        // Changes only from the page of the TV: a header other sites cannot add without asking (and they are not let)
        if (request.method == "POST" && (request.header(CSRF_HEADER) != "1" || !originAllowed(request.header("origin"), request.header("host")))) {
            return MiniHttp.Response.status(403)
        }
        val body = if (request.method == "POST") parse(request.body) ?: return MiniHttp.Response.status(400) else JSONObject()
        return when ("${request.method} ${request.path}") {
            "GET /api/state" -> json(api.state() ?: JSONObject().put("app", false))
            "POST /api/key" -> ok(RemoteKey.entries.firstOrNull { it.name == body.optString("key") }?.let { api.key(it) } == true)
            "POST /api/command" -> ok(api.command(body.optString("name").take(MAX_NAME), body.optInt("value")))
            "GET /api/search" -> {
                val query = request.query["q"].orEmpty().trim().take(MAX_QUERY)
                json(if (query.isEmpty()) JSONObject() else api.search(query) ?: JSONObject())
            }
            "GET /api/browse" -> {
                val id = request.query["id"]?.trim()?.take(MAX_ID)?.takeIf { it.isNotEmpty() }
                api.browse(id)?.let { json(it) } ?: if (id == null) json(JSONObject().put("sections", org.json.JSONArray())) else MiniHttp.Response.status(404)
            }
            "GET /api/title" -> request.query["id"]?.take(MAX_ID)?.let { api.title(it) }?.let { json(it) } ?: MiniHttp.Response.status(404)
            "GET ${RemoteImages.PATH}" -> request.query["u"]?.takeIf { it.length <= MAX_ID * 2 }?.let { api.image(it) } ?: MiniHttp.Response.status(404)
            "POST /api/play/title" -> ok(
                api.playTitle(
                    body.optString("id").take(MAX_ID),
                    body.optString("episode").take(MAX_NAME).takeIf { it.isNotEmpty() },
                    body.optInt("version", -1),
                    body.optBoolean("fromStart")
                )
            )
            "POST /api/play" -> ok(api.play(body.optString("kind").take(MAX_NAME), body.optString("id").take(MAX_ID)))
            "GET /api/settings" -> json(api.settings())
            "POST /api/settings" -> ok(api.setSetting(body.optString("id").take(MAX_ID), body.optString("value").take(MAX_ID)))
            "GET /api/sources" -> MiniHttp.Response.json(api.sources().toString())
            "POST /api/sources" -> ok(api.saveSource(body))
            "POST /api/sources/enabled" -> ok(api.setSourceEnabled(body.optString("id").take(MAX_ID), body.optBoolean("enabled")))
            else -> MiniHttp.Response.status(404)
        }
    }

    private fun json(value: JSONObject) = MiniHttp.Response.json(value.toString())

    private fun ok(done: Boolean) = if (done) MiniHttp.Response.json("{\"ok\":true}") else MiniHttp.Response.json("{\"ok\":false}", 400)

    private fun parse(body: String): JSONObject? = try {
        if (body.isBlank()) JSONObject() else JSONObject(body)
    } catch (e: JSONException) {
        null
    }

    companion object {
        private const val TAG = "RemoteControl"
        const val DEFAULT_PORT = 8642
        const val COOKIE = "tele_phone"
        const val CSRF_HEADER = "x-tele"
        private const val COOKIE_AGE_S = 2 * 365 * 24 * 3600
        private const val MAX_CONNECTIONS = 8
        private const val READ_TIMEOUT_MS = 10_000
        private const val MAX_HEAD_BYTES = 8 * 1024
        private const val MAX_BODY_BYTES = 16 * 1024
        private const val MAX_NAME = 40
        private const val MAX_ID = 1_000
        private const val MAX_QUERY = 100
        private val IPV4_HOST = Regex("""\d{1,3}(\.\d{1,3}){3}(:\d{1,5})?""")

        internal fun hostAllowed(host: String?): Boolean = host != null && IPV4_HOST.matches(host)

        internal fun originAllowed(origin: String?, host: String?): Boolean = origin == null || origin == "http://$host"

        /** A short name for the phone, from its browser ("Android", "iPhone"...), shown on the TV to revoke it. */
        internal fun phoneName(userAgent: String?): String {
            val agent = userAgent.orEmpty()
            return when {
                "iPhone" in agent -> "iPhone"
                "iPad" in agent -> "iPad"
                "Android" in agent -> Regex("""Android [\d.]+; ([^;)]+)""").find(agent)?.groupValues?.get(1)?.trim()?.take(PairedPhone.MAX_NAME) ?: "Android"
                "Mac OS" in agent -> "Mac"
                "Windows" in agent -> "Windows"
                else -> "Phone"
            }
        }
    }
}
