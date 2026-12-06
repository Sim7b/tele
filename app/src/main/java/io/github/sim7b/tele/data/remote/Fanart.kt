package io.github.sim7b.tele.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** Which provider gives the logos and backdrops of the titles first; the other one when it has none. */
enum class ArtworkPriority { TMDB_FIRST, FANART_FIRST }

/** A logo and a backdrop of a movie or a series (null: none). */
data class TitleArtwork(val logo: String?, val backdrop: String?)

/**
 * Logos and HD backdrops of Fanart.tv: from the Télé API plugin (its key stays on the server) or with the key of
 * the TV. Series are found by their TVDB id, given by TMDB. Answers are kept for the session; only https images of
 * fanart.tv are used.
 */
object Fanart {

    /** The key of the TV (settings), null: none. */
    @Volatile
    var personalKey: String? = null

    /** Asks a Dispatcharr server with the plugin (kind "movie" / "series", TMDB id, language); null without one. */
    @Volatile
    var server: (suspend (String, String, String) -> TitleArtwork?)? = null

    @Volatile
    var priority: ArtworkPriority = ArtworkPriority.TMDB_FIRST

    private const val API = "https://webservice.fanart.tv/v3"
    private val IMAGE_HOSTS = setOf("assets.fanart.tv", "images.fanart.tv")
    private val cache = object : LinkedHashMap<String, TitleArtwork>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TitleArtwork>?) = size > MAX_CACHE
    }
    private const val MAX_CACHE = 300

    val available: Boolean get() = server != null || !personalKey.isNullOrBlank()

    /** The artwork of the TMDB title [tmdbId] (a movie when [movie]); [tvdbOf] gives the TVDB id of a series. */
    suspend fun artwork(tmdbId: String, movie: Boolean, language: String, tvdbOf: suspend (String) -> String?): TitleArtwork? {
        if (!tmdbId.all { it.isDigit() } || tmdbId.isEmpty()) return null
        val cacheKey = "${if (movie) "m" else "s"}:$tmdbId:$language"
        synchronized(cache) { cache[cacheKey] }?.let { return it }
        val kind = if (movie) "movie" else "series"
        val found = server?.invoke(kind, tmdbId, language)
            ?: personalKey?.takeIf { it.isNotBlank() }?.let { key -> direct(key, tmdbId, movie, language, tvdbOf) }
            ?: return null
        synchronized(cache) { cache[cacheKey] = found }
        return found
    }

    private suspend fun direct(key: String, tmdbId: String, movie: Boolean, language: String, tvdbOf: suspend (String) -> String?): TitleArtwork? =
        withContext(Dispatchers.IO) {
            val target = if (movie) "movies/$tmdbId" else "tv/${tvdbOf(tmdbId) ?: return@withContext null}"
            val url = "$API/$target".toHttpUrl().newBuilder().addQueryParameter("api_key", key).build()
            try {
                HttpClients.base.newCall(Request.Builder().url(url).header("User-Agent", HttpClients.DEFAULT_USER_AGENT).build()).execute().use { response ->
                    when {
                        response.code == 404 -> TitleArtwork(null, null)
                        response.isSuccessful -> pick(JSONObject(HttpClients.jsonString(response.body, MAX_BODY)), movie, language)
                        else -> null
                    }
                }
            } catch (e: Exception) {
                null
            }
        }

    /** The logo and backdrop of a Fanart.tv answer: the language of the TV, else English, else without text, the most liked. */
    internal fun pick(answer: JSONObject, movie: Boolean, language: String): TitleArtwork =
        if (movie) {
            TitleArtwork(best(answer.optJSONArray("hdmovielogo"), language) ?: best(answer.optJSONArray("movielogo"), language), best(answer.optJSONArray("moviebackground"), "00"))
        } else {
            TitleArtwork(best(answer.optJSONArray("hdtvlogo"), language) ?: best(answer.optJSONArray("clearlogo"), language), best(answer.optJSONArray("showbackground"), "00"))
        }

    private fun best(images: JSONArray?, language: String): String? {
        images ?: return null
        val rank = mapOf(language to 0, "en" to 1, "00" to 2, "" to 2)
        return (0 until minOf(images.length(), MAX_IMAGES)).mapNotNull { index ->
            val image = images.optJSONObject(index) ?: return@mapNotNull null
            val url = image.optString("url").takeIf { isFanartImage(it) } ?: return@mapNotNull null
            Triple(rank[image.optString("lang").lowercase()] ?: 3, -(image.optString("likes").toIntOrNull() ?: 0), url)
        }.minWithOrNull(compareBy<Triple<Int, Int, String>> { it.first }.thenBy { it.second })?.third
    }

    internal fun isFanartImage(url: String): Boolean {
        if (!url.startsWith("https://") || url.length > MAX_URL) return false
        val host = url.removePrefix("https://").substringBefore('/').substringBefore(':')
        return host in IMAGE_HOSTS
    }

    /** The plugin's answer {"logo", "backdrop"}, its images checked as the TV's own. */
    fun parseServer(answer: JSONObject?): TitleArtwork? {
        answer ?: return null
        return TitleArtwork(
            answer.optString("logo").takeIf { isFanartImage(it) },
            answer.optString("backdrop").takeIf { isFanartImage(it) }
        )
    }

    private const val MAX_IMAGES = 200
    private const val MAX_URL = 400
    private const val MAX_BODY = 2L * 1024 * 1024
}
