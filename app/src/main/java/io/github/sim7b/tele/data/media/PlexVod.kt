package io.github.sim7b.tele.data.media

import io.github.sim7b.tele.BuildConfig
import io.github.sim7b.tele.data.media.MediaServer.objects
import io.github.sim7b.tele.data.media.MediaServer.text
import io.github.sim7b.tele.data.model.SourceConfig
import io.github.sim7b.tele.data.remote.ApiKeyAuth
import io.github.sim7b.tele.data.vod.VodAudio
import io.github.sim7b.tele.data.vod.VodCategory
import io.github.sim7b.tele.data.vod.VodDetailsPart
import io.github.sim7b.tele.data.vod.VodEntry
import io.github.sim7b.tele.data.vod.VodEpisode
import io.github.sim7b.tele.data.vod.VodKind
import io.github.sim7b.tele.data.vod.VodLibrary
import io.github.sim7b.tele.data.vod.VodSelection
import io.github.sim7b.tele.data.vod.VodVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** The code to type on plex.tv/link, and the pin it belongs to (polled until linked or expired). */
data class PlexPin(val id: Long, val code: String, val expiresAt: Long)

/**
 * Movies and series of a Plex Media Server: the account linked by a code typed on plex.tv/link (its token kept
 * encrypted as the key of the source), its libraries as the categories, its files played directly, and the
 * position told back to the server (watched once at the end).
 */
object PlexVod {

    const val HEADER = "X-Plex-Token"
    const val LINK_URL = "https://plex.tv/link"
    private const val PLEX_TV = "https://plex.tv/api/v2"
    private const val MAX_RESOLVED = 20

    /** The token in its header, for the player and the images of this server only. */
    fun auth(config: SourceConfig): ApiKeyAuth? = MediaServer.auth(config, config.apiKey, HEADER, plexDirect = true)

    private fun Request.Builder.plex(token: String?): Request.Builder = apply {
        header("Accept", "application/json")
        header("X-Plex-Product", "Tele")
        header("X-Plex-Version", BuildConfig.VERSION_NAME)
        header("X-Plex-Client-Identifier", "tele-${MediaServer.deviceId}")
        header("X-Plex-Device", "Android TV")
        token?.let { header(HEADER, it) }
    }

    // ---------------------------------------------------------------- Linking

    suspend fun pin(now: Long = System.currentTimeMillis()): PlexPin = withContext(Dispatchers.IO) {
        val answer = MediaServer.json(Request.Builder().url("$PLEX_TV/pins").post(ByteArray(0).toRequestBody()).plex(null).build())
        parsePin(answer, now)
    }

    internal fun parsePin(answer: JSONObject, now: Long): PlexPin = PlexPin(
        id = answer.optLong("id").takeIf { it > 0 } ?: throw IOException("Plex pin"),
        code = answer.text("code", 16)?.takeIf { code -> code.all { it.isLetterOrDigit() } } ?: throw IOException("Plex code"),
        expiresAt = now + answer.optLong("expiresIn", 900).coerceIn(60, 3_600) * 1000
    )

    /**
     * The external address of the Plex server of the account [token] (what plex.tv lists for internet access), to
     * fill the address with once linked; null when plex.tv lists none or cannot be reached.
     */
    suspend fun externalAddress(token: String): String? = withContext(Dispatchers.IO) {
        val url = "$PLEX_TV/resources".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("includeHttps", "1").addQueryParameter("includeRelay", "0").addQueryParameter("includeIPv6", "0").build()
        val servers = try {
            MediaServer.json(Request.Builder().url(url).plex(token).build()).optJSONArray("Items")
        } catch (e: IOException) {
            null
        }
        PlexDirect.external(servers)
    }

    /** The token once the code is typed on plex.tv/link, else null (still waiting). */
    suspend fun poll(pin: PlexPin): String? = withContext(Dispatchers.IO) {
        MediaServer.json(Request.Builder().url("$PLEX_TV/pins/${pin.id}").plex(null).build()).text("authToken", 200)
    }

    // ---------------------------------------------------------------- Library

    private fun address(config: SourceConfig): HttpUrl = config.normalizedUrl.trimEnd('/').toHttpUrlOrNull() ?: throw IOException("Address")

    // Address typed -> address used: its plex.direct name for a server set by its IP in https (see PlexDirect)
    private val resolved = ConcurrentHashMap<String, HttpUrl>()

    private fun base(config: SourceConfig): HttpUrl = resolved[config.normalizedUrl] ?: address(config)

    /** The address to reach the server at, asked once to plex.tv for a server set by its IP (blocking). */
    private fun resolve(config: SourceConfig): HttpUrl {
        resolved[config.normalizedUrl]?.let { return it }
        val address = address(config)
        if (address.scheme != "https" || !PlexDirect.isIpv4(address.host) || config.apiKey.isBlank()) return address
        val servers = try {
            val url = "$PLEX_TV/resources".toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("includeHttps", "1").addQueryParameter("includeRelay", "0").addQueryParameter("includeIPv6", "0").build()
            MediaServer.json(Request.Builder().url(url).plex(config.apiKey).build()).optJSONArray("Items")
        } catch (e: IOException) {
            return address // plex.tv out of reach: tried again next time
        }
        val chosen = PlexDirect.pick(servers, address)?.newBuilder()?.encodedPath(address.encodedPath)?.build() ?: address
        if (resolved.size > MAX_RESOLVED) resolved.clear()
        resolved[config.normalizedUrl] = chosen
        return chosen
    }

    private suspend fun get(config: SourceConfig, build: HttpUrl.Builder.() -> Unit): JSONObject = withContext(Dispatchers.IO) {
        if (config.apiKey.isBlank()) throw MediaServerAuthException()
        val url = resolve(config).newBuilder().apply(build).build()
        MediaServer.json(Request.Builder().url(url).plex(config.apiKey).build()).optJSONObject("MediaContainer") ?: JSONObject()
    }

    suspend fun categoriesOf(config: SourceConfig): List<VodCategory> =
        objects(get(config) { addPathSegments("library/sections") }.optJSONArray("Directory")).mapNotNull { section ->
            val kind = when (section.optString("type")) {
                "movie" -> VodKind.MOVIE
                "show" -> VodKind.SERIES
                else -> return@mapNotNull null
            }
            VodCategory(kind, section.text("key", 20)?.takeIf { MediaServer.safeId(it) } ?: return@mapNotNull null, section.text("title", 120) ?: "")
        }

    suspend fun loadCatalog(config: SourceConfig, selection: VodSelection, onProgress: suspend (List<VodEntry>) -> Unit = {}): List<VodEntry> {
        val entries = ArrayList<VodEntry>()
        for (library in categoriesOf(config).filter { selection.includes(it) }) {
            var start = 0
            while (entries.size < MediaServer.MAX_TITLES) {
                val page = get(config) {
                    addPathSegments("library/sections/${library.id}/all")
                    addQueryParameter("includeGuids", "1")
                    addQueryParameter("X-Plex-Container-Start", start.toString())
                    addQueryParameter("X-Plex-Container-Size", MediaServer.PAGE.toString())
                }
                val items = objects(page.optJSONArray("Metadata"))
                items.mapNotNullTo(entries) { entry(config, library, it) }
                onProgress(entries)
                if (items.size < MediaServer.PAGE) break
                start += items.size
            }
        }
        return entries
    }

    /** An image of the server, resized by it ([path]: its thumb or art). */
    private fun image(config: SourceConfig, path: String?, width: Int, height: Int): String? {
        if (path == null || !path.startsWith("/library/")) return null
        return base(config).newBuilder().addPathSegments("photo/:/transcode")
            .addQueryParameter("width", width.toString()).addQueryParameter("height", height.toString())
            .addQueryParameter("minSize", "1").addQueryParameter("url", path).build().toString()
    }

    internal fun entry(config: SourceConfig, library: VodCategory, item: JSONObject): VodEntry? {
        val key = item.text("ratingKey", 20)?.takeIf { MediaServer.safeId(it) } ?: return null
        val name = item.text("title", 300) ?: return null
        val guids = objects(item.optJSONArray("Guid"), 10).mapNotNull { it.text("id", 80) }
        return VodEntry(
            sourceId = config.id,
            kind = library.kind,
            providerId = key,
            name = name,
            title = name,
            year = item.optInt("year", 0).takeIf { it > 0 },
            posterUrl = image(config, item.text("thumb", 300), 342, 513),
            backdropUrl = image(config, item.text("art", 300), 1280, 720),
            plot = VodLibrary.shortPlot(item.text("summary", 4_000)),
            genres = VodLibrary.splitGenres(objects(item.optJSONArray("Genre"), 10).mapNotNull { it.text("tag", 40) }.joinToString(",")),
            tmdbId = guids.firstOrNull { it.startsWith("tmdb://") }?.removePrefix("tmdb://")?.takeIf { it.all(Char::isDigit) },
            imdbId = guids.firstOrNull { it.startsWith("imdb://") }?.removePrefix("imdb://")?.takeIf { it.startsWith("tt") },
            addedAt = item.optLong("addedAt").takeIf { it > 0 }?.times(1000),
            category = library.name
        )
    }

    suspend fun movieDetails(config: SourceConfig, entry: VodEntry): VodDetailsPart {
        if (!MediaServer.safeId(entry.providerId)) return VodDetailsPart()
        val item = objects(get(config) { addPathSegments("library/metadata/${entry.providerId}") }.optJSONArray("Metadata"), 1).firstOrNull()
            ?: return VodDetailsPart()
        return VodDetailsPart(
            plot = item.text("summary", 4_000),
            cast = objects(item.optJSONArray("Role"), 20).mapNotNull { it.text("tag", 80) }.take(12),
            director = objects(item.optJSONArray("Director"), 5).firstOrNull()?.text("tag", 80),
            durationSecs = (item.optLong("duration") / 1000).toInt().takeIf { it > 0 },
            versions = versions(config, entry.providerId, item)
        )
    }

    suspend fun seriesDetails(config: SourceConfig, entry: VodEntry): VodDetailsPart {
        if (!MediaServer.safeId(entry.providerId)) return VodDetailsPart()
        val answer = get(config) { addPathSegments("library/metadata/${entry.providerId}/allLeaves") }
        val episodes = objects(answer.optJSONArray("Metadata")).mapNotNull { item ->
            val key = item.text("ratingKey", 20)?.takeIf { MediaServer.safeId(it) } ?: return@mapNotNull null
            val season = item.optInt("parentIndex", -1).takeIf { it >= 0 } ?: return@mapNotNull null
            val number = item.optInt("index", -1).takeIf { it > 0 } ?: return@mapNotNull null
            VodEpisode(
                key = "$season:$number",
                season = season,
                number = number,
                title = item.text("title", 200).orEmpty(),
                plot = item.text("summary", 2_000),
                durationSecs = (item.optLong("duration") / 1000).toInt().takeIf { it > 0 },
                stillUrl = image(config, item.text("thumb", 300), 400, 225),
                airDate = item.text("originallyAvailableAt", 10),
                versions = versions(config, key, item)
            )
        }
        return VodDetailsPart(episodes = episodes)
    }

    /** One version per media of the item, its first part played directly. */
    private fun versions(config: SourceConfig, ratingKey: String, item: JSONObject): List<VodVersion> =
        objects(item.optJSONArray("Media"), 10).mapNotNull { media ->
            val part = objects(media.optJSONArray("Part"), 5).firstOrNull() ?: return@mapNotNull null
            val path = part.text("key", 400)?.takeIf { it.startsWith("/library/parts/") } ?: return@mapNotNull null
            val url = base(config).toString().trimEnd('/') + path
            val streams = objects(part.optJSONArray("Stream"), 60)
            val durationMs = media.optLong("duration").takeIf { it > 0 } ?: item.optLong("duration")
            MediaServer.remember(url, MediaServer.Item(config.id, ratingKey, durationMs))
            VodVersion(
                sourceId = config.id,
                sourceName = config.name,
                url = url,
                name = part.text("file", 300)?.substringAfterLast('/') ?: item.text("title", 200).orEmpty(),
                resolution = media.optInt("width").takeIf { it > 0 }?.let { "${it}x${media.optInt("height")}" },
                videoCodec = media.text("videoCodec", 20),
                hdr = streams.any { it.optInt("streamType") == 1 && it.optString("colorTrc").let { trc -> trc == "smpte2084" || trc == "arib-std-b67" } },
                bitrateKbps = media.optInt("bitrate").takeIf { it > 0 },
                audio = streams.filter { it.optInt("streamType") == 2 }.map { VodAudio(it.text("languageCode", 10), it.text("codec", 20), it.optInt("channels").takeIf { c -> c > 0 }) },
                subtitles = streams.filter { it.optInt("streamType") == 3 }.mapNotNull { it.text("languageCode", 10) }.distinct(),
                durationSecs = (durationMs / 1000).toInt().takeIf { it > 0 }
            )
        }

    /** The movies and episodes started on the server, in any Plex app (its "Continue watching"). */
    suspend fun resume(config: SourceConfig): List<MediaServer.Resume> =
        parseResume(get(config) { addPathSegments("library/onDeck") })

    internal fun parseResume(container: JSONObject): List<MediaServer.Resume> =
        objects(container.optJSONArray("Metadata"), MediaServer.MAX_RESUME).mapNotNull { item ->
            val position = item.optLong("viewOffset").takeIf { it > 0 } ?: return@mapNotNull null
            val viewedAt = item.optLong("lastViewedAt") * 1000
            when (item.optString("type")) {
                "movie" -> MediaServer.Resume(item.text("ratingKey", 20)?.takeIf { MediaServer.safeId(it) } ?: return@mapNotNull null, null, position, item.optLong("duration"), viewedAt)
                "episode" -> {
                    val show = item.text("grandparentRatingKey", 20)?.takeIf { MediaServer.safeId(it) } ?: return@mapNotNull null
                    val season = item.optInt("parentIndex", -1).takeIf { it >= 0 } ?: return@mapNotNull null
                    val number = item.optInt("index", -1).takeIf { it > 0 } ?: return@mapNotNull null
                    MediaServer.Resume(show, "$season:$number", position, item.optLong("duration"), viewedAt)
                }
                else -> null
            }
        }

    /** Tells the server where [item] is, and marks it watched at the end. */
    suspend fun report(config: SourceConfig, item: MediaServer.Item, positionMs: Long, finished: Boolean) = withContext(Dispatchers.IO) {
        val base = resolve(config)
        val timeline = base.newBuilder().addPathSegments(":/timeline")
            .addQueryParameter("ratingKey", item.itemId)
            .addQueryParameter("key", "/library/metadata/${item.itemId}")
            .addQueryParameter("state", if (finished) "stopped" else "playing")
            .addQueryParameter("time", positionMs.toString())
            .addQueryParameter("duration", item.durationMs.toString())
            .build()
        MediaServer.send(Request.Builder().url(timeline).plex(config.apiKey).build())
        if (finished) {
            val scrobble = base.newBuilder().addPathSegments(":/scrobble")
                .addQueryParameter("key", item.itemId).addQueryParameter("identifier", "com.plexapp.plugins.library").build()
            MediaServer.send(Request.Builder().url(scrobble).plex(config.apiKey).build())
        }
    }

}
