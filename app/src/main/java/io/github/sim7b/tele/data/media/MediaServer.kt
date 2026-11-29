package io.github.sim7b.tele.data.media

import io.github.sim7b.tele.data.model.SourceConfig
import io.github.sim7b.tele.data.storage.VodProgress
import io.github.sim7b.tele.data.vod.VodRows
import io.github.sim7b.tele.data.remote.ApiKeyAuth
import io.github.sim7b.tele.data.remote.DeviceUserAgent
import io.github.sim7b.tele.data.remote.HttpClients
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * What Jellyfin and Plex share: their token sent in a header to their own address only ([ApiKeyAuth]), the files
 * played that report their progress to the server ([played]), and small JSON answers read within limits.
 */
object MediaServer {

    /**
     * A movie or an episode started on the server (in any of its apps): the movie or series it belongs to
     * ([providerId], as in the catalog), the episode ("season:number"), where it stopped and when.
     */
    data class Resume(val providerId: String, val episodeKey: String?, val positionMs: Long, val durationMs: Long, val viewedAt: Long)

    /**
     * The positions to keep from [resumes] of the source [sourceId]: a title of the catalog ([titleKeyOf] its
     * provider id), not known on the TV or left later in another app of the server, at another position.
     */
    fun progressFrom(
        sourceId: String,
        resumes: List<Resume>,
        titleKeyOf: (String) -> String?,
        local: Map<String, VodProgress>,
        now: Long
    ): List<VodProgress> = resumes.mapNotNull { resume ->
        val titleKey = titleKeyOf("$sourceId|${resume.providerId}") ?: return@mapNotNull null
        val key = VodRows.progressKey(titleKey, resume.episodeKey)
        val at = resume.viewedAt.takeIf { it in 1..now } ?: now
        val known = local[key]
        val newer = known == null || (known.updatedAt < at && kotlin.math.abs(known.positionMs - resume.positionMs) > SAME_POSITION_MS)
        if (newer) VodProgress(key, titleKey, resume.positionMs, resume.durationMs, at) else null
    }

    private const val SAME_POSITION_MS = 5_000L

    /** A file of a Jellyfin or Plex server being played: its server and item, to tell the server where it is. */
    data class Item(val configId: String, val itemId: String, val durationMs: Long = 0)

    // Stream address -> item, filled when the sheets are built (the player only knows the address)
    private val items = ConcurrentHashMap<String, Item>()
    private const val MAX_ITEMS = 2_000

    fun remember(url: String, item: Item) {
        if (items.size > MAX_ITEMS) items.clear()
        items[url] = item
    }

    fun played(url: String?): Item? = url?.let { items[it] }

    /** The tokens of the media servers signed in, for the images (Plex resizes its own, with its token). */
    @Volatile
    var imageAuths: List<ApiKeyAuth> = emptyList()

    /** The tokens of the media servers of [configs] now (Jellyfin once signed in), for the player and the images. */
    fun auths(configs: List<SourceConfig>): List<ApiKeyAuth> = configs.mapNotNull { config ->
        when (config.type) {
            io.github.sim7b.tele.data.model.SourceType.JELLYFIN -> JellyfinVod.auth(config)
            io.github.sim7b.tele.data.model.SourceType.PLEX -> PlexVod.auth(config)
            else -> null
        }
    }.also { imageAuths = it }

    /** The token of [config] in its header, for its own address only (player, images). */
    fun auth(config: SourceConfig, token: String, header: String, plexDirect: Boolean = false): ApiKeyAuth? {
        val origin = config.normalizedUrl.toHttpUrlOrNull() ?: return null
        return token.takeIf { it.isNotBlank() }?.let { ApiKeyAuth(origin, it, header, plexDirect) }
    }

    /** An id of a server's answer used in an address: letters, digits and dashes only (no path of another kind). */
    fun safeId(id: String): Boolean = id.length in 1..64 && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }

    /** Client name and install id, as the servers list their devices. */
    val deviceId: String get() = DeviceUserAgent.installId ?: "tele"

    internal fun json(request: Request, maxBytes: Long = MAX_ANSWER): JSONObject =
        HttpClients.base.newCall(request).execute().use { response ->
            if (response.code == 401 || response.code == 403) throw MediaServerAuthException()
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val text = HttpClients.jsonString(response.body, maxBytes).trim()
            when {
                text.isEmpty() -> JSONObject()
                text.startsWith("[") -> JSONObject().put("Items", JSONArray(text))
                else -> JSONObject(text)
            }
        }

    internal fun send(request: Request) {
        HttpClients.base.newCall(request).execute().use { response ->
            if (response.code == 401 || response.code == 403) throw MediaServerAuthException()
        }
    }

    /** Up to 32 MB per page of the catalog (tens of thousands of titles come by pages). */
    const val MAX_ANSWER = 32L * 1024 * 1024
    const val PAGE = 500
    const val MAX_TITLES = 100_000
    const val MAX_RESUME = 100

    internal fun objects(array: JSONArray?, limit: Int = 10_000): List<JSONObject> =
        if (array == null) emptyList() else (0 until minOf(array.length(), limit)).mapNotNull { array.optJSONObject(it) }

    internal fun JSONObject.text(name: String, max: Int = 500): String? =
        optString(name).takeIf { it.isNotBlank() && it != "null" }?.take(max)
}

/** The server refused the token or the account: shown as such, the user signs in again. */
class MediaServerAuthException : IOException("Media server refused the credentials")
