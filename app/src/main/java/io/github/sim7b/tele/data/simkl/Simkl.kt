package io.github.sim7b.tele.data.simkl

import io.github.sim7b.tele.data.remote.HttpClients
import io.github.sim7b.tele.data.trakt.Trakt
import io.github.sim7b.tele.data.trakt.TraktItem
import io.github.sim7b.tele.data.trakt.TraktWatched
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

/** The code to type on [verificationUrl] to link the Simkl account, polled every [intervalSeconds] until [expiresAt]. */
data class SimklPin(val userCode: String, val verificationUrl: String, val intervalSeconds: Int, val expiresAt: Long)

/**
 * Simkl API (https://simkl.docs.apiary.io): linking by a PIN typed on another device, the "plan to watch" list,
 * and the movies and episodes watched to the end added to the history. Its application is the user's own (client
 * ID created on simkl.com); its access token does not expire. Only the ids of the titles are sent.
 */
object Simkl {

    private const val API = "https://api.simkl.com"
    private val JSON = "application/json".toMediaType()
    private const val MAX_BODY = 2L * 1024 * 1024
    private const val MAX_ITEMS = 500

    sealed interface Poll {
        data object Pending : Poll
        data class Linked(val token: String) : Poll
        data object Expired : Poll
    }

    suspend fun pin(clientId: String, now: Long = System.currentTimeMillis()): SimklPin = withContext(Dispatchers.IO) {
        val url = "$API/oauth/pin".toHttpUrl().newBuilder().addQueryParameter("client_id", clientId).build()
        parsePin(get(Request.Builder().url(url), clientId, null), now)
    }

    internal fun parsePin(json: JSONObject, now: Long): SimklPin = SimklPin(
        userCode = json.getString("user_code").takeIf { USER_CODE.matches(it) } ?: throw IOException("Simkl code"),
        verificationUrl = json.optString("verification_url").takeIf { it.startsWith("https://") } ?: "https://simkl.com/pin/",
        intervalSeconds = json.optInt("interval", 5).coerceIn(1, 60),
        expiresAt = now + json.optLong("expires_in", 900).coerceIn(60, 3_600) * 1000
    )

    /** One poll of [pin]: pending until it is typed on simkl.com. */
    suspend fun poll(clientId: String, pin: SimklPin, now: Long = System.currentTimeMillis()): Poll = withContext(Dispatchers.IO) {
        if (now > pin.expiresAt) return@withContext Poll.Expired
        val url = "$API/oauth/pin".toHttpUrl().newBuilder().addPathSegment(pin.userCode).addQueryParameter("client_id", clientId).build()
        parsePoll(get(Request.Builder().url(url), clientId, null))
    }

    internal fun parsePoll(json: JSONObject): Poll {
        val token = json.optString("access_token").takeIf { it.isNotBlank() }
        return if (json.optString("result") == "OK" && token != null) Poll.Linked(token) else Poll.Pending
    }

    /** The movies then the series the user plans to watch. */
    suspend fun watchlist(clientId: String, token: String): List<TraktItem> = withContext(Dispatchers.IO) {
        listOf("movies" to "movie", "shows" to "show").flatMap { (type, key) ->
            val json = get(Request.Builder().url("$API/sync/all-items/$type/plantowatch"), clientId, token)
            parseWatchlist(json, type, key)
        }
    }

    internal fun parseWatchlist(json: JSONObject, type: String, key: String): List<TraktItem> {
        val array = json.optJSONArray(type) ?: return emptyList()
        return (0 until minOf(array.length(), MAX_ITEMS)).mapNotNull { index ->
            val item = array.optJSONObject(index)?.optJSONObject(key) ?: return@mapNotNull null
            val ids = item.optJSONObject("ids")
            TraktItem(
                movie = key == "movie",
                title = item.optString("title"),
                tmdbId = ids?.optString("tmdb")?.takeIf { id -> id.isNotBlank() && id.all { it.isDigit() } },
                imdbId = ids?.optString("imdb")?.takeIf { it.startsWith("tt") }
            )
        }
    }

    /** Adds [watched] to the history of the account (the same body as Trakt). */
    suspend fun addToHistory(clientId: String, token: String, watched: TraktWatched) = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("$API/sync/history").post(Trakt.historyBody(watched).toString().toRequestBody(JSON))
        get(request, clientId, token)
    }

    private fun get(builder: Request.Builder, clientId: String, token: String?): JSONObject {
        val request = builder
            .header("Content-Type", "application/json")
            .header("simkl-api-key", clientId)
            .apply { token?.let { header("Authorization", "Bearer $it") } }
            .build()
        return HttpClients.base.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Simkl ${response.code}")
            val text = HttpClients.jsonString(response.body, MAX_BODY).trim()
            when {
                text.isEmpty() || text == "null" -> JSONObject()
                text.startsWith("[") -> JSONObject().put("items", org.json.JSONArray(text))
                else -> JSONObject(text)
            }
        }
    }

    private val USER_CODE = Regex("""[A-Za-z0-9]{3,16}""")
}
