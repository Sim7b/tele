package io.github.sim7b.tele

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import io.github.sim7b.tele.data.model.Channel
import io.github.sim7b.tele.data.model.SourceType
import io.github.sim7b.tele.data.remotecontrol.RemoteBridge
import io.github.sim7b.tele.data.remotecontrol.RemoteBrowse
import io.github.sim7b.tele.data.remotecontrol.RemoteImages
import io.github.sim7b.tele.data.remotecontrol.RemoteTitles
import io.github.sim7b.tele.data.storage.VodProgress
import io.github.sim7b.tele.data.vod.VodDetails
import io.github.sim7b.tele.data.vod.VodKind
import io.github.sim7b.tele.data.vod.VodRows
import io.github.sim7b.tele.data.vod.VodVersion
import io.github.sim7b.tele.ui.vod.VodPlayRequest
import io.github.sim7b.tele.ui.vod.nextEpisode
import io.github.sim7b.tele.ui.vod.playRequest
import io.github.sim7b.tele.data.storage.VodCollection
import io.github.sim7b.tele.data.remotecontrol.RemoteKey
import io.github.sim7b.tele.data.search.AppRequest
import io.github.sim7b.tele.data.search.ChannelSearch
import io.github.sim7b.tele.data.vod.VodBrowse
import io.github.sim7b.tele.data.vod.VodTitle
import io.github.sim7b.tele.playback.TrackChoice
import io.github.sim7b.tele.playback.TvPlayerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * The app as a paired phone sees it (see RemoteControl): what plays, the keys of the remote sent to the screen,
 * the player commands, the search and the launch of a channel or a title. The screen keeps [shown] up to date.
 */
internal class PhoneBridge(
    private val activity: ComponentActivity,
    private val player: TvPlayerManager,
    private val open: (AppRequest) -> Unit,
    // The sheet of a title (files, seasons, episodes), where each movie or episode was left, and a play on the TV
    private val details: suspend (VodTitle) -> VodDetails,
    private val progress: () -> Map<String, VodProgress>,
    private val playVod: (VodPlayRequest) -> Unit
) : RemoteBridge {

    /** What the screen shows, set by the composition. */
    class Shown(
        val channel: Channel? = null,
        val vodTitle: String? = null,
        val vodSubtitle: String? = null,
        val vodImage: String? = null,
        // The still of the episode, else the backdrop of the title (behind the now playing card)
        val vodBackdrop: String? = null,
        val channels: List<Channel> = emptyList(),
        val titles: List<VodTitle> = emptyList(),
        val categories: List<String> = emptyList(),
        // The titles of the Jellyfin and Plex servers (source id -> type), and the selections of the VOD
        val mine: List<VodTitle> = emptyList(),
        val servers: Map<String, SourceType> = emptyMap(),
        val collections: List<VodCollection> = emptyList()
    )

    private fun browseOf(now: Shown) = RemoteBrowse(now.titles, now.mine, now.servers, now.collections, progress = progress(), image = RemoteImages::of, label = { label ->
        activity.getString(
            when (label) {
                RemoteBrowse.Label.VOD -> R.string.nav_vod
                RemoteBrowse.Label.MOVIES -> R.string.vod_tab_movies
                RemoteBrowse.Label.SERIES -> R.string.vod_tab_series
                RemoteBrowse.Label.SELECTIONS -> R.string.vod_tab_collections
                RemoteBrowse.Label.PLEX -> R.string.source_type_plex
                RemoteBrowse.Label.JELLYFIN -> R.string.source_type_jellyfin
                RemoteBrowse.Label.CONTINUE -> R.string.vod_row_continue
            }
        )
    })

    private fun find(now: Shown, id: String): VodTitle? = now.titles.firstOrNull { it.key == id } ?: now.mine.firstOrNull { it.key == id }

    private fun versionLabel(version: VodVersion): String =
        listOfNotNull(version.qualityLabel ?: activity.getString(R.string.vod_quality_unknown), version.sourceName.ifBlank { null }).joinToString(" · ")

    @Volatile
    var shown = Shown()

    // Search index of the titles (VOD and media servers), built once per library
    private var indexed: Pair<Pair<List<VodTitle>, List<VodTitle>>, List<Pair<String, VodTitle>>>? = null

    private val visible: Boolean get() = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    override suspend fun state(): JSONObject = withContext(Dispatchers.Main) {
        if (!visible) return@withContext JSONObject().put("app", false)
        val now = shown
        val playing = when {
            now.channel != null -> JSONObject()
                .put("title", now.channel.name)
                .put("subtitle", now.channel.currentProgram?.title.orEmpty())
                .put("image", RemoteImages.of(now.channel.logoUrl).orEmpty())
                .put("live", true)
                .put("playing", player.controlPlayer().isPlaying)
            now.vodTitle != null -> {
                val (position, duration) = player.positionAndDuration()
                // The pictures through the TV: a server may want its token for them
                JSONObject().put("title", now.vodTitle).put("subtitle", now.vodSubtitle.orEmpty()).put("image", RemoteImages.of(now.vodImage).orEmpty())
                    .put("backdrop", RemoteImages.of(now.vodBackdrop).orEmpty())
                    .put("live", false).put("positionMs", position).put("durationMs", duration).put("playing", player.controlPlayer().isPlaying)
            }
            else -> null
        }
        JSONObject().put("app", true).put("playing", playing ?: JSONObject.NULL).apply {
            if (playing != null) {
                val tracks = player.tracks.value
                put("tracks", JSONObject().put("audio", tracksJson(tracks.audio)).put("subtitles", tracksJson(tracks.subtitles)))
            }
        }
    }

    private fun tracksJson(list: List<TrackChoice>) = JSONArray().apply {
        list.forEachIndexed { index, track ->
            val label = listOfNotNull(track.label, track.language?.let { java.util.Locale.forLanguageTag(it).displayLanguage.ifBlank { it } })
                .distinct().joinToString(" · ").ifBlank { "#${index + 1}" }
            put(JSONObject().put("index", index).put("label", label).put("selected", track.selected))
        }
    }

    override suspend fun key(key: RemoteKey) = withContext(Dispatchers.Main) {
        if (!visible) return@withContext
        val time = SystemClock.uptimeMillis()
        activity.window.decorView.dispatchKeyEvent(KeyEvent(time, time, KeyEvent.ACTION_DOWN, key.code, 0))
        activity.window.decorView.dispatchKeyEvent(KeyEvent(time, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, key.code, 0))
    }

    override suspend fun command(name: String, value: Int): Boolean = withContext(Dispatchers.Main) {
        if (!visible) return@withContext false
        when (name) {
            "seek" -> {
                val delta = value.toLong().coerceIn(-MAX_SEEK_MS, MAX_SEEK_MS)
                if (shown.channel != null) {
                    player.timeshiftSeekBy(delta)
                } else {
                    val control = player.controlPlayer()
                    val duration = control.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                    control.seekTo((control.currentPosition + delta).coerceIn(0, duration))
                }
                true
            }
            "volume" -> {
                val audio = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val direction = when {
                    value > 0 -> AudioManager.ADJUST_RAISE
                    value < 0 -> AudioManager.ADJUST_LOWER
                    else -> AudioManager.ADJUST_TOGGLE_MUTE
                }
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
                true
            }
            "audio" -> player.tracks.value.audio.getOrNull(value)?.let { player.selectAudio(it); true } ?: false
            "subtitles" -> {
                if (value < 0) player.selectSubtitles(null) else player.tracks.value.subtitles.getOrNull(value)?.let(player::selectSubtitles) ?: return@withContext false
                true
            }
            else -> false
        }
    }

    override suspend fun search(query: String): JSONObject {
        val now = shown
        return withContext(Dispatchers.Default) {
            val channels = ChannelSearch.search(now.channels, query, MAX_RESULTS)
            val index = indexed?.takeIf { it.first.first === now.titles && it.first.second === now.mine }?.second
                ?: VodBrowse.index(now.titles + now.mine).also { indexed = (now.titles to now.mine) to it }
            val titles = if (now.titles.isEmpty() && now.mine.isEmpty()) emptyList() else VodBrowse.search(index, query, emptyMap(), MAX_RESULTS)
            val browse = browseOf(now)
            JSONObject()
                .put("channels", JSONArray().apply {
                    channels.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("detail", it.currentProgram?.title.orEmpty()).put("image", it.logoUrl.orEmpty())) }
                })
                .put("titles", JSONArray().apply {
                    titles.forEach { title -> put(browse.titleJson(title)) }
                })
        }
    }

    override suspend fun play(kind: String, id: String): Boolean = withContext(Dispatchers.Main) {
        if (!visible) return@withContext false
        when (kind) {
            "channel" -> if (shown.channels.any { id in it.allIds }) open(AppRequest.OpenChannel(id)) else return@withContext false
            "title" -> if (shown.titles.any { it.key == id } || shown.mine.any { it.key == id }) open(AppRequest.OpenTitle(id)) else return@withContext false
            else -> return@withContext false
        }
        true
    }

    override suspend fun browse(id: String?): JSONObject? {
        val now = shown
        return withContext(Dispatchers.Default) { if (id == null) browseOf(now).menu() else browseOf(now).titlesOf(id) }
    }

    override suspend fun title(id: String): JSONObject? {
        val title = find(shown, id) ?: return null
        val sheet = try {
            details(title)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            return null
        }
        val positions = progress()
        return withContext(Dispatchers.Default) {
            val next = nextEpisode(id, sheet.seasons.flatMap { it.episodes }, positions)
            RemoteTitles.sheet(id, sheet, positions, next, ::versionLabel, RemoteImages::of)
        }
    }

    override suspend fun playTitle(id: String, episode: String?, version: Int, fromStart: Boolean): Boolean {
        val title = find(shown, id) ?: return false
        val sheet = try {
            details(title)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            return false
        }
        val positions = progress()
        val chosenEpisode = if (title.kind == VodKind.SERIES) {
            val episodes = sheet.seasons.flatMap { it.episodes }
            (if (episode != null) episodes.firstOrNull { it.key == episode } else nextEpisode(id, episodes, positions)) ?: return false
        } else null
        val files = chosenEpisode?.versions ?: sheet.versions
        val start = if (fromStart) 0L else positions[VodRows.progressKey(id, chosenEpisode?.key)]?.takeIf { !it.finished }?.positionMs ?: 0L
        val request = playRequest(sheet.title, id, chosenEpisode, files, files.getOrNull(version), start) ?: return false
        return withContext(Dispatchers.Main) {
            if (!visible) return@withContext false
            playVod(request)
            true
        }
    }

    override fun categories(): List<String> = shown.categories

    private companion object {
        const val MAX_RESULTS = 30
        const val MAX_SEEK_MS = 10 * 60_000L
    }
}
