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
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap

/**
 * Movies and series of a Jellyfin server (also Emby): signed in with the user's name and password, the token
 * kept in memory only; its libraries are the categories, its files the versions, and where a file is played or
 * watched to the end is told back to the server.
 */
object JellyfinVod {

    const val HEADER = "X-Emby-Token"
    private val JSON = "application/json".toMediaType()
    private const val TICKS_PER_MS = 10_000L

    data class Session(val token: String, val userId: String)

    private val sessions = ConcurrentHashMap<String, Session>()

    /** The session of [config], signed in once (again after a refusal). */
    suspend fun session(config: SourceConfig, fresh: Boolean = false): Session = withContext(Dispatchers.IO) {
        if (!fresh) sessions[config.id]?.let { return@withContext it }
        val base = base(config)
        val body = JSONObject().put("Username", config.username).put("Pw", config.password).toString().toRequestBody(JSON)
        val answer = MediaServer.json(Request.Builder().url(base.newBuilder().addPathSegments("Users/AuthenticateByName").build()).post(body).header("X-Emby-Authorization", authorization(null)).build())
        val token = answer.text("AccessToken", 200) ?: throw MediaServerAuthException()
        val userId = answer.optJSONObject("User")?.text("Id", 64)?.takeIf { MediaServer.safeId(it) } ?: throw MediaServerAuthException()
        Session(token, userId).also { sessions[config.id] = it }
    }

    fun forget(configId: String) {
        sessions.remove(configId)
    }

    /** The token in its header for the player and the images (once signed in). */
    fun auth(config: SourceConfig): ApiKeyAuth? = sessions[config.id]?.let { MediaServer.auth(config, it.token, HEADER) }

    private fun authorization(token: String?): String =
        "MediaBrowser Client=\"Tele\", Device=\"Android TV\", DeviceId=\"${MediaServer.deviceId}\", Version=\"${BuildConfig.VERSION_NAME}\"" +
            (token?.let { ", Token=\"$it\"" } ?: "")

    private fun base(config: SourceConfig): HttpUrl = config.normalizedUrl.trimEnd('/').toHttpUrlOrNull() ?: throw IOException("Address")

    private suspend fun get(config: SourceConfig, build: HttpUrl.Builder.() -> Unit): JSONObject = withContext(Dispatchers.IO) {
        suspend fun call(session: Session): JSONObject {
            val url = base(config).newBuilder().apply(build).build()
            return MediaServer.json(Request.Builder().url(url).header("X-Emby-Authorization", authorization(session.token)).build())
        }
        try {
            call(session(config))
        } catch (e: MediaServerAuthException) {
            // The token was revoked: signed in again once
            call(session(config, fresh = true))
        }
    }

    /** Its libraries of movies and series, as the categories to load. */
    suspend fun categoriesOf(config: SourceConfig): List<VodCategory> {
        val session = session(config)
        val views = get(config) { addPathSegments("Users/${session.userId}/Views") }
        return objects(views.optJSONArray("Items")).mapNotNull { view ->
            val kind = when (view.optString("CollectionType")) {
                "movies" -> VodKind.MOVIE
                "tvshows" -> VodKind.SERIES
                else -> return@mapNotNull null
            }
            VodCategory(kind, view.text("Id", 64)?.takeIf { MediaServer.safeId(it) } ?: return@mapNotNull null, view.text("Name", 120) ?: "")
        }
    }

    /** The movies and series of the chosen libraries, page by page. */
    suspend fun loadCatalog(config: SourceConfig, selection: VodSelection, onProgress: suspend (List<VodEntry>) -> Unit = {}): List<VodEntry> {
        val session = session(config)
        val entries = ArrayList<VodEntry>()
        for (library in categoriesOf(config).filter { selection.includes(it) }) {
            var start = 0
            while (entries.size < MediaServer.MAX_TITLES) {
                val page = get(config) {
                    addPathSegments("Users/${session.userId}/Items")
                    addQueryParameter("ParentId", library.id)
                    addQueryParameter("IncludeItemTypes", if (library.kind == VodKind.MOVIE) "Movie" else "Series")
                    addQueryParameter("Recursive", "true")
                    addQueryParameter("Fields", "ProviderIds,Overview,Genres,DateCreated,ProductionYear")
                    addQueryParameter("StartIndex", start.toString())
                    addQueryParameter("Limit", MediaServer.PAGE.toString())
                }
                val items = objects(page.optJSONArray("Items"))
                items.mapNotNullTo(entries) { entry(config, library, it) }
                onProgress(entries)
                if (items.size < MediaServer.PAGE) break
                start += items.size
            }
        }
        return entries
    }

    internal fun entry(config: SourceConfig, library: VodCategory, item: JSONObject): VodEntry? {
        val id = item.text("Id", 64)?.takeIf { MediaServer.safeId(it) } ?: return null
        val name = item.text("Name", 300) ?: return null
        val ids = item.optJSONObject("ProviderIds")
        val base = config.normalizedUrl.trimEnd('/')
        return VodEntry(
            sourceId = config.id,
            kind = library.kind,
            providerId = id,
            name = name,
            title = name,
            year = item.optInt("ProductionYear", 0).takeIf { it > 0 },
            posterUrl = "$base/Items/$id/Images/Primary?fillWidth=342&quality=85",
            backdropUrl = "$base/Items/$id/Images/Backdrop?fillWidth=1280&quality=80",
            plot = VodLibrary.shortPlot(item.text("Overview", 4_000)),
            genres = VodLibrary.splitGenres(item.optJSONArray("Genres")?.let { array -> (0 until minOf(array.length(), 10)).joinToString(",") { array.optString(it) } }),
            tmdbId = ids?.text("Tmdb", 20)?.takeIf { it.all(Char::isDigit) },
            imdbId = ids?.text("Imdb", 20)?.takeIf { it.startsWith("tt") },
            addedAt = item.text("DateCreated", 40)?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() },
            category = library.name
        )
    }

    suspend fun movieDetails(config: SourceConfig, entry: VodEntry): VodDetailsPart {
        val session = session(config)
        if (!MediaServer.safeId(entry.providerId)) return VodDetailsPart()
        val item = get(config) { addPathSegments("Users/${session.userId}/Items/${entry.providerId}") }
        return VodDetailsPart(
            plot = item.text("Overview", 4_000),
            cast = objects(item.optJSONArray("People"), 30).filter { it.optString("Type") == "Actor" }.mapNotNull { it.text("Name", 80) }.take(12),
            director = objects(item.optJSONArray("People"), 30).firstOrNull { it.optString("Type") == "Director" }?.text("Name", 80),
            durationSecs = (item.optLong("RunTimeTicks") / TICKS_PER_MS / 1000).toInt().takeIf { it > 0 },
            versions = versions(config, entry.providerId, item)
        )
    }

    suspend fun seriesDetails(config: SourceConfig, entry: VodEntry): VodDetailsPart {
        val session = session(config)
        if (!MediaServer.safeId(entry.providerId)) return VodDetailsPart()
        val answer = get(config) {
            addPathSegments("Shows/${entry.providerId}/Episodes")
            addQueryParameter("UserId", session.userId)
            addQueryParameter("Fields", "Overview,MediaSources")
        }
        val base = config.normalizedUrl.trimEnd('/')
        val episodes = objects(answer.optJSONArray("Items")).mapNotNull { item ->
            val id = item.text("Id", 64)?.takeIf { MediaServer.safeId(it) } ?: return@mapNotNull null
            val season = item.optInt("ParentIndexNumber", -1).takeIf { it >= 0 } ?: return@mapNotNull null
            val number = item.optInt("IndexNumber", -1).takeIf { it > 0 } ?: return@mapNotNull null
            VodEpisode(
                key = "$season:$number",
                season = season,
                number = number,
                title = item.text("Name", 200).orEmpty(),
                plot = item.text("Overview", 2_000),
                durationSecs = (item.optLong("RunTimeTicks") / TICKS_PER_MS / 1000).toInt().takeIf { it > 0 },
                stillUrl = "$base/Items/$id/Images/Primary?fillWidth=400&quality=80",
                airDate = item.text("PremiereDate", 10),
                versions = versions(config, id, item)
            )
        }
        return VodDetailsPart(episodes = episodes)
    }

    /** One version per media source of the item, played directly (no transcoding asked of the server). */
    private fun versions(config: SourceConfig, itemId: String, item: JSONObject): List<VodVersion> {
        val base = config.normalizedUrl.trimEnd('/')
        return objects(item.optJSONArray("MediaSources"), 10).mapNotNull { source ->
            val sourceId = source.text("Id", 64) ?: return@mapNotNull null
            val streams = objects(source.optJSONArray("MediaStreams"), 60)
            val video = streams.firstOrNull { it.optString("Type") == "Video" }
            val url = "$base/Videos/$itemId/stream".toHttpUrl().newBuilder()
                .addQueryParameter("static", "true")
                .addQueryParameter("MediaSourceId", sourceId)
                .build().toString()
            val durationMs = source.optLong("RunTimeTicks") / TICKS_PER_MS
            MediaServer.remember(url, MediaServer.Item(config.id, itemId, durationMs))
            VodVersion(
                sourceId = config.id,
                sourceName = config.name,
                url = url,
                name = source.text("Name", 200) ?: item.text("Name", 200).orEmpty(),
                resolution = video?.let { v -> v.optInt("Width").takeIf { it > 0 }?.let { "${it}x${v.optInt("Height")}" } },
                videoCodec = video?.text("Codec", 20),
                hdr = video?.optString("VideoRange")?.equals("HDR", ignoreCase = true) == true,
                bitrateKbps = source.optInt("Bitrate").takeIf { it > 0 }?.div(1000),
                audio = streams.filter { it.optString("Type") == "Audio" }.map { VodAudio(it.text("Language", 10), it.text("Codec", 20), it.optInt("Channels").takeIf { c -> c > 0 }) },
                subtitles = streams.filter { it.optString("Type") == "Subtitle" }.mapNotNull { it.text("Language", 10) }.distinct(),
                durationSecs = (durationMs / 1000).toInt().takeIf { it > 0 }
            )
        }
    }

    /** The movies and episodes started on the server, in any Jellyfin app. */
    suspend fun resume(config: SourceConfig): List<MediaServer.Resume> {
        val session = session(config)
        return parseResume(
            get(config) {
                addPathSegments("Users/${session.userId}/Items/Resume")
                addQueryParameter("Recursive", "true")
                addQueryParameter("MediaTypes", "Video")
                addQueryParameter("EnableUserData", "true")
                addQueryParameter("Limit", MediaServer.MAX_RESUME.toString())
            }
        )
    }

    internal fun parseResume(answer: JSONObject): List<MediaServer.Resume> =
        objects(answer.optJSONArray("Items"), MediaServer.MAX_RESUME).mapNotNull { item ->
            val data = item.optJSONObject("UserData") ?: return@mapNotNull null
            val position = (data.optLong("PlaybackPositionTicks") / TICKS_PER_MS).takeIf { it > 0 } ?: return@mapNotNull null
            val duration = item.optLong("RunTimeTicks") / TICKS_PER_MS
            val viewedAt = data.text("LastPlayedDate", 40)?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() } ?: 0L
            when (item.optString("Type")) {
                "Movie" -> MediaServer.Resume(item.text("Id", 64)?.takeIf { MediaServer.safeId(it) } ?: return@mapNotNull null, null, position, duration, viewedAt)
                "Episode" -> {
                    val series = item.text("SeriesId", 64)?.takeIf { MediaServer.safeId(it) } ?: return@mapNotNull null
                    val season = item.optInt("ParentIndexNumber", -1).takeIf { it >= 0 } ?: return@mapNotNull null
                    val number = item.optInt("IndexNumber", -1).takeIf { it > 0 } ?: return@mapNotNull null
                    MediaServer.Resume(series, "$season:$number", position, duration, viewedAt)
                }
                else -> null
            }
        }

    /** Tells the server where [item] is ([positionMs]), and marks it played once watched to the end. */
    suspend fun report(config: SourceConfig, item: MediaServer.Item, positionMs: Long, finished: Boolean) = withContext(Dispatchers.IO) {
        val session = session(config)
        val base = base(config)
        val auth = authorization(session.token)
        val progress = JSONObject().put("ItemId", item.itemId).put("PositionTicks", positionMs * TICKS_PER_MS).put("IsPaused", false)
        MediaServer.send(Request.Builder().url(base.newBuilder().addPathSegments("Sessions/Playing/Progress").build()).post(progress.toString().toRequestBody(JSON)).header("X-Emby-Authorization", auth).build())
        if (finished) {
            MediaServer.send(Request.Builder().url(base.newBuilder().addPathSegments("Users/${session.userId}/PlayedItems/${item.itemId}").build()).post(ByteArray(0).toRequestBody()).header("X-Emby-Authorization", auth).build())
        }
    }
}
