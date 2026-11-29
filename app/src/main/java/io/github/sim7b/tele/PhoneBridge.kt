package io.github.sim7b.tele

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import io.github.sim7b.tele.data.model.Channel
import io.github.sim7b.tele.data.remotecontrol.RemoteBridge
import io.github.sim7b.tele.data.remotecontrol.RemoteKey
import io.github.sim7b.tele.data.search.AppRequest
import io.github.sim7b.tele.data.search.ChannelSearch
import io.github.sim7b.tele.data.vod.VodBrowse
import io.github.sim7b.tele.data.vod.VodKind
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
    private val open: (AppRequest) -> Unit
) : RemoteBridge {

    /** What the screen shows, set by the composition. */
    class Shown(
        val channel: Channel? = null,
        val vodTitle: String? = null,
        val vodSubtitle: String? = null,
        val vodImage: String? = null,
        val channels: List<Channel> = emptyList(),
        val titles: List<VodTitle> = emptyList(),
        val categories: List<String> = emptyList()
    )

    @Volatile
    var shown = Shown()

    // Search index of the titles, built once per library
    private var indexed: Pair<List<VodTitle>, List<Pair<String, VodTitle>>>? = null

    private val visible: Boolean get() = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    override suspend fun state(): JSONObject = withContext(Dispatchers.Main) {
        if (!visible) return@withContext JSONObject().put("app", false)
        val now = shown
        val playing = when {
            now.channel != null -> JSONObject()
                .put("title", now.channel.name)
                .put("subtitle", now.channel.currentProgram?.title.orEmpty())
                .put("image", now.channel.logoUrl.orEmpty())
                .put("live", true)
            now.vodTitle != null -> {
                val (position, duration) = player.positionAndDuration()
                JSONObject().put("title", now.vodTitle).put("subtitle", now.vodSubtitle.orEmpty()).put("image", now.vodImage.orEmpty())
                    .put("live", false).put("positionMs", position).put("durationMs", duration)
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
            val index = indexed?.takeIf { it.first === now.titles }?.second
                ?: VodBrowse.index(now.titles).also { indexed = now.titles to it }
            val titles = if (now.titles.isEmpty()) emptyList() else VodBrowse.search(index, query, emptyMap(), MAX_RESULTS)
            JSONObject()
                .put("channels", JSONArray().apply {
                    channels.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("detail", it.currentProgram?.title.orEmpty()).put("image", it.logoUrl.orEmpty())) }
                })
                .put("titles", JSONArray().apply {
                    titles.forEach { title ->
                        val detail = listOfNotNull(title.year?.toString(), if (title.kind == VodKind.SERIES) "▤" else null).joinToString(" ")
                        put(JSONObject().put("id", title.key).put("name", title.title).put("detail", detail).put("image", title.posterUrl.orEmpty()))
                    }
                })
        }
    }

    override suspend fun play(kind: String, id: String): Boolean = withContext(Dispatchers.Main) {
        if (!visible) return@withContext false
        when (kind) {
            "channel" -> if (shown.channels.any { id in it.allIds }) open(AppRequest.OpenChannel(id)) else return@withContext false
            "title" -> if (shown.titles.any { it.key == id }) open(AppRequest.OpenTitle(id)) else return@withContext false
            else -> return@withContext false
        }
        true
    }

    override fun categories(): List<String> = shown.categories

    private companion object {
        const val MAX_RESULTS = 30
        const val MAX_SEEK_MS = 10 * 60_000L
    }
}
