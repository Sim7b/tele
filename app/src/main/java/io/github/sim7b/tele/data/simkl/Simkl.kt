package io.github.sim7b.tele.data.simkl

import io.github.sim7b.tele.BuildConfig
import io.github.sim7b.tele.data.remote.HttpClients
import io.github.sim7b.tele.data.trakt.Trakt
import io.github.sim7b.tele.data.trakt.TraktItem
import io.github.sim7b.tele.data.trakt.TraktWatched
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * The code to show for linking the Simkl account (device flow, AUTH V2): [verificationUriComplete] opens the
 * approval page with the code filled in (shown as a QR code), [userCode] typed on [verificationUri] otherwise.
 * [deviceCode] is the credential polled with: never shown, never logged.
 */
data class SimklPin(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val verificationUriComplete: String,
    val intervalSeconds: Int,
    val expiresAt: Long
)

/** Access to the account: an access token of 7 days, renewed with the refresh token (180 days, sliding). */
data class SimklSession(val accessToken: String, val refreshToken: String, val expiresAt: Long) {
    fun toJson(): JSONObject = JSONObject().put("access", accessToken).put("refresh", refreshToken).put("expires", expiresAt)

    companion object {
        fun fromJson(json: JSONObject?): SimklSession? {
            json ?: return null
            val access = json.optString("access").takeIf { it.isNotBlank() } ?: return null
            val refresh = json.optString("refresh").takeIf { it.isNotBlank() } ?: return null
            return SimklSession(access, refresh, json.optLong("expires"))
        }
    }
}

/**
 * Simkl API (https://api.simkl.org), AUTH V2: the account linked by the device flow (an app registered as "TV,
 * devices & command line", its client ID only), the "plan to watch" list synced in two phases (a full pull once,
 * then only what changed, gated by /sync/activities: polling /sync/all-items gets the client ID suspended), and the
 * movies and episodes watched to the end added to the history. Every request carries client_id, app-name and
 * app-version, and a User-Agent. Only the ids of the titles are sent.
 */
object Simkl {

    private const val API = "https://api.simkl.com"
    private const val APP_NAME = "tele"
    private const val SCOPE = "media:read media:write"
    private val JSON = "application/json".toMediaType()
    private const val MAX_BODY = 8L * 1024 * 1024
    private const val MAX_ITEMS = 2_000
    // An access token is renewed this long before it ends
    private const val REFRESH_MARGIN_MS = 24 * 60 * 60_000L

    private val userAgent: String get() = "$APP_NAME/${BuildConfig.VERSION_NAME}"

    /** The address of [path] with the three parameters every request needs. */
    internal fun url(clientId: String, path: String, build: HttpUrl.Builder.() -> Unit = {}): HttpUrl =
        "$API$path".toHttpUrl().newBuilder()
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("app-name", APP_NAME)
            .addQueryParameter("app-version", BuildConfig.VERSION_NAME)
            .apply(build)
            .build()

    sealed interface Poll {
        data object Pending : Poll
        // Asked too fast: 5 seconds more between polls
        data object SlowDown : Poll
        data class Linked(val session: SimklSession) : Poll
        data object Expired : Poll
        // Not an AUTH V2 app (or an unknown client ID): polling cannot help
        data object InvalidClient : Poll
    }

    /** A refusal of the client ID: an AUTH V1 app, or one that does not exist. */
    class InvalidClientException : IOException("Simkl client not enabled for OAuth 2.0")

    // ---------------------------------------------------------------- Linking (device flow)

    suspend fun deviceCode(clientId: String, now: Long = System.currentTimeMillis()): SimklPin = withContext(Dispatchers.IO) {
        val body = FormBody.Builder().add("client_id", clientId).add("scope", SCOPE).build()
        val request = Request.Builder().url(url(clientId, "/oauth2/device")).post(body).header("User-Agent", userAgent).build()
        HttpClients.base.newCall(request).execute().use { response ->
            if (response.code == 401) throw InvalidClientException()
            if (!response.isSuccessful) throw IOException("Simkl ${response.code}")
            parseDeviceCode(JSONObject(HttpClients.jsonString(response.body, MAX_BODY)), now)
        }
    }

    internal fun parseDeviceCode(json: JSONObject, now: Long): SimklPin {
        val uri = json.optString("verification_uri").takeIf { it.startsWith("https://") } ?: "https://simkl.com/pin"
        return SimklPin(
            deviceCode = json.optString("device_code").takeIf { it.isNotBlank() && it.length <= 512 } ?: throw IOException("Simkl device code"),
            userCode = json.optString("user_code").takeIf { USER_CODE.matches(it) } ?: throw IOException("Simkl user code"),
            verificationUri = uri,
            verificationUriComplete = json.optString("verification_uri_complete").takeIf { it.startsWith("https://") } ?: uri,
            intervalSeconds = json.optInt("interval", 5).coerceIn(1, 60),
            expiresAt = now + json.optLong("expires_in", 900).coerceIn(60, 3_600) * 1000
        )
    }

    /** One poll of [pin] (every [SimklPin.intervalSeconds], 5 more after [Poll.SlowDown]). */
    suspend fun poll(clientId: String, pin: SimklPin, now: Long = System.currentTimeMillis()): Poll = withContext(Dispatchers.IO) {
        if (now > pin.expiresAt) return@withContext Poll.Expired
        val body = FormBody.Builder()
            .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
            .add("client_id", clientId)
            .add("device_code", pin.deviceCode)
            .build()
        tokenCall(clientId, body) { code, json ->
            when {
                code == 401 -> Poll.InvalidClient
                code in 200..299 -> parseSession(json, now)?.let { Poll.Linked(it) } ?: throw IOException("Simkl token")
                else -> parsePollError(json)
            }
        }
    }

    internal fun parsePollError(json: JSONObject): Poll = when (json.optString("error")) {
        "authorization_pending" -> Poll.Pending
        "slow_down" -> Poll.SlowDown
        "expired_token" -> Poll.Expired
        "invalid_client" -> Poll.InvalidClient
        else -> throw IOException("Simkl ${json.optString("error").take(40)}")
    }

    internal fun parseSession(json: JSONObject, now: Long): SimklSession? {
        val access = json.optString("access_token").takeIf { it.isNotBlank() && it.length <= 512 } ?: return null
        val refresh = json.optString("refresh_token").takeIf { it.isNotBlank() && it.length <= 512 } ?: return null
        return SimklSession(access, refresh, now + json.optLong("expires_in", 604_800).coerceIn(60, 31_536_000) * 1000)
    }

    /** [session] still valid, else renewed (null: no longer linked, the user links again). */
    suspend fun fresh(clientId: String, session: SimklSession, now: Long = System.currentTimeMillis()): SimklSession? {
        if (session.expiresAt - REFRESH_MARGIN_MS > now) return session
        return withContext(Dispatchers.IO) {
            val body = FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("client_id", clientId)
                .add("refresh_token", session.refreshToken)
                .build()
            tokenCall(clientId, body) { code, json ->
                when {
                    code in 200..299 -> parseSession(json, now)
                    code == 400 || code == 401 -> null
                    else -> throw IOException("Simkl $code")
                }
            }
        }
    }

    /** Ends the access of this TV (the account unlinked): revoking one token revokes both. */
    suspend fun revoke(clientId: String, session: SimklSession) = withContext(Dispatchers.IO) {
        val body = FormBody.Builder().add("client_id", clientId).add("token", session.refreshToken).build()
        val request = Request.Builder().url(url(clientId, "/oauth2/revoke")).post(body).header("User-Agent", userAgent).build()
        HttpClients.base.newCall(request).execute().close()
    }

    private fun <T> tokenCall(clientId: String, body: FormBody, read: (Int, JSONObject) -> T): T {
        val request = Request.Builder().url(url(clientId, "/oauth2/token")).post(body).header("User-Agent", userAgent).build()
        return HttpClients.base.newCall(request).execute().use { response ->
            val text = HttpClients.jsonString(response.body, MAX_BODY).trim()
            read(response.code, if (text.startsWith("{")) JSONObject(text) else JSONObject())
        }
    }

    // ---------------------------------------------------------------- Plan to watch (two-phase sync)

    /**
     * The "plan to watch" list brought up to date from [state]: none yet, a full pull of the movies then the shows
     * (the activities read first); after that, /sync/activities alone when nothing moved, the changes since the last
     * snapshot when a list moved, and the ids still there when something was removed. A failed fetch keeps the old
     * state (its snapshot is saved only after every fetch succeeded).
     */
    suspend fun syncWatchlist(clientId: String, session: SimklSession, state: SimklWatchlist?): SimklWatchlist = withContext(Dispatchers.IO) {
        val activities = get(clientId, session, "/sync/activities")
        if (state == null) {
            val items = LinkedHashMap<String, SimklItem>()
            listOf("movies", "shows").forEach { type -> merge(items, get(clientId, session, "/sync/all-items/$type")) }
            return@withContext SimklWatchlist(activities.toString(), items.values.toList())
        }
        val saved = JSONObject(state.snapshot)
        if (activities.optString("all") == saved.optString("all")) return@withContext state
        val items = LinkedHashMap<String, SimklItem>().apply { state.items.forEach { put(it.simklId, it) } }
        if (moved(activities, saved, WATCHLIST_BUCKETS)) {
            merge(items, get(clientId, session, "/sync/all-items") { addQueryParameter("date_from", saved.optString("all")) })
        }
        if (moved(activities, saved, listOf("removed_from_list"))) {
            val still = ids(get(clientId, session, "/sync/all-items") { addQueryParameter("extended", "simkl_ids_only") })
            items.keys.retainAll(still)
        }
        SimklWatchlist(activities.toString(), items.values.toList())
    }

    private val WATCHLIST_BUCKETS = listOf("watching", "plantowatch", "hold", "completed", "dropped")

    /** Whether one of [buckets] of the movies or the shows changed since [saved]. */
    internal fun moved(now: JSONObject, saved: JSONObject, buckets: List<String>): Boolean =
        listOf("movies", "tv_shows").any { type ->
            val current = now.optJSONObject(type) ?: return@any false
            val before = saved.optJSONObject(type)
            buckets.any { current.optString(it) != before?.optString(it) }
        }

    /** [answer] of /sync/all-items merged into [items]: each title with its current status. */
    internal fun merge(items: MutableMap<String, SimklItem>, answer: JSONObject) {
        listOf("movies" to "movie", "shows" to "show").forEach { (type, key) ->
            val array = answer.optJSONArray(type) ?: return@forEach
            for (index in 0 until minOf(array.length(), MAX_ITEMS * 10)) {
                val row = array.optJSONObject(index) ?: continue
                val media = row.optJSONObject(key) ?: continue
                val ids = media.optJSONObject("ids") ?: continue
                val simklId = ids.optString("simkl").takeIf { id -> id.isNotBlank() && id.all { it.isDigit() } } ?: continue
                items[simklId] = SimklItem(
                    simklId = simklId,
                    movie = key == "movie",
                    title = media.optString("title").take(200),
                    tmdbId = ids.optString("tmdb").takeIf { id -> id.isNotBlank() && id.all { it.isDigit() } },
                    imdbId = ids.optString("imdb").takeIf { it.startsWith("tt") && it.length <= 20 },
                    status = row.optString("status").take(20)
                )
            }
        }
    }

    /** The Simkl ids of an extended=simkl_ids_only answer. */
    internal fun ids(answer: JSONObject): Set<String> = buildSet {
        listOf("movies" to "movie", "shows" to "show", "anime" to "show").forEach { (type, key) ->
            val array = answer.optJSONArray(type) ?: return@forEach
            for (index in 0 until array.length()) {
                array.optJSONObject(index)?.optJSONObject(key)?.optJSONObject("ids")?.optString("simkl")?.takeIf { it.isNotBlank() }?.let(::add)
            }
        }
    }

    /** Adds [watched] to the history of the account (by its TMDB / IMDb ids). */
    suspend fun addToHistory(clientId: String, session: SimklSession, watched: TraktWatched) = withContext(Dispatchers.IO) {
        val body = Trakt.historyBody(watched).also(::idsAsText).toString().toRequestBody(JSON)
        val request = Request.Builder().url(url(clientId, "/sync/history")).post(body).headers(session).build()
        HttpClients.base.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Simkl ${response.code}")
        }
    }

    /** Simkl ids are sent as texts, as its examples write them. */
    private fun idsAsText(body: JSONObject) {
        listOf("movies", "shows").forEach { type ->
            val array = body.optJSONArray(type) ?: return@forEach
            for (index in 0 until array.length()) {
                val ids = array.optJSONObject(index)?.optJSONObject("ids") ?: continue
                if (ids.has("tmdb")) ids.put("tmdb", ids.get("tmdb").toString())
            }
        }
    }

    private fun get(clientId: String, session: SimklSession, path: String, build: HttpUrl.Builder.() -> Unit = {}): JSONObject {
        val request = Request.Builder().url(url(clientId, path, build)).get().headers(session).build()
        return HttpClients.base.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Simkl ${response.code}")
            val text = HttpClients.jsonString(response.body, MAX_BODY).trim()
            if (text.startsWith("{")) JSONObject(text) else JSONObject()
        }
    }

    private fun Request.Builder.headers(session: SimklSession): Request.Builder = apply {
        header("User-Agent", userAgent)
        header("Content-Type", "application/json")
        header("Authorization", "Bearer ${session.accessToken}")
    }

    // "BDWP-HQPK": 8 characters, shown as returned
    private val USER_CODE = Regex("""[A-Za-z0-9]{3,12}(-[A-Za-z0-9]{3,12})?""")
}

/** A title of the Simkl watchlist, its status there. */
data class SimklItem(val simklId: String, val movie: Boolean, val title: String, val tmdbId: String?, val imdbId: String?, val status: String) {
    fun toJson(): JSONObject = JSONObject().put("s", simklId).put("m", movie).put("t", title).put("tmdb", tmdbId ?: "").put("imdb", imdbId ?: "").put("st", status)

    companion object {
        fun fromJson(json: JSONObject?): SimklItem? {
            json ?: return null
            val id = json.optString("s").takeIf { it.isNotBlank() } ?: return null
            return SimklItem(id, json.optBoolean("m"), json.optString("t"), json.optString("tmdb").ifBlank { null }, json.optString("imdb").ifBlank { null }, json.optString("st"))
        }
    }
}

/** The watchlist kept on the TV and the /sync/activities snapshot it is up to date with. */
data class SimklWatchlist(val snapshot: String, val items: List<SimklItem>) {
    /** The titles planned to watch, for the watchlist row of the home. */
    val planned: List<TraktItem>
        get() = items.filter { it.status == "plantowatch" }.map { TraktItem(it.movie, it.title, it.tmdbId, it.imdbId) }

    fun toJson(): String = JSONObject().put("snapshot", snapshot).put("items", JSONArray().apply { items.forEach { put(it.toJson()) } }).toString()

    companion object {
        fun fromJson(text: String?): SimklWatchlist? = try {
            val json = JSONObject(text ?: return null)
            val array = json.optJSONArray("items") ?: JSONArray()
            SimklWatchlist(json.optString("snapshot").ifBlank { return null }, (0 until array.length()).mapNotNull { SimklItem.fromJson(array.optJSONObject(it)) })
        } catch (e: org.json.JSONException) {
            null
        }
    }
}
