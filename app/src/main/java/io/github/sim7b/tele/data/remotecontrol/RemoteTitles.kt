package io.github.sim7b.tele.data.remotecontrol

import io.github.sim7b.tele.data.storage.VodProgress
import io.github.sim7b.tele.data.vod.VodDetails
import io.github.sim7b.tele.data.vod.VodEpisode
import io.github.sim7b.tele.data.vod.VodKind
import io.github.sim7b.tele.data.vod.VodRows
import io.github.sim7b.tele.data.vod.VodVersion
import org.json.JSONArray
import org.json.JSONObject

/** The sheet of a title as the phone shows it: its pictures, its files, its seasons and episodes, where it was left. */
object RemoteTitles {

    /**
     * [details] of the title keyed [key], [next] the episode to play (in progress, else the one after the last
     * watched), [versionLabel] the name of a file, [image] the address of a picture for the phone.
     */
    fun sheet(
        key: String,
        details: VodDetails,
        progress: Map<String, VodProgress>,
        next: VodEpisode?,
        versionLabel: (VodVersion) -> String,
        image: (String?) -> String?
    ): JSONObject {
        val title = details.title
        val json = JSONObject()
            .put("id", key)
            .put("series", title.kind == VodKind.SERIES)
            .put("name", title.title)
            .put("year", title.year ?: JSONObject.NULL)
            .put("genres", JSONArray(title.genres.take(4)))
            .put("rating", title.rating?.let { Math.round(it * 10) / 10.0 } ?: JSONObject.NULL)
            .put("plot", title.plot.orEmpty())
            .put("poster", image(title.posterUrl) ?: JSONObject.NULL)
            .put("backdrop", image(title.backdropUrl) ?: JSONObject.NULL)
            .put("minutes", details.durationSecs?.div(60) ?: JSONObject.NULL)
            .put("director", details.director ?: JSONObject.NULL)
            .put("cast", JSONArray(details.cast.take(6)))
            .put("versions", versions(details.versions, versionLabel))
        if (title.kind == VodKind.MOVIE) {
            json.put("progress", progressJson(progress[key]))
        } else {
            json.put("next", next?.key ?: JSONObject.NULL)
            json.put("nextLabel", next?.let { "S${it.season}E${it.number}" } ?: JSONObject.NULL)
            json.put("nextProgress", next?.let { progressJson(progress[VodRows.progressKey(key, it.key)]) } ?: JSONObject.NULL)
            json.put("seasons", JSONArray().apply {
                details.seasons.forEach { season ->
                    put(JSONObject().put("number", season.number).put("episodes", JSONArray().apply {
                        season.episodes.forEach { episode -> put(episodeJson(key, episode, progress, versionLabel, image)) }
                    }))
                }
            })
        }
        return json
    }

    private fun episodeJson(
        key: String,
        episode: VodEpisode,
        progress: Map<String, VodProgress>,
        versionLabel: (VodVersion) -> String,
        image: (String?) -> String?
    ) = JSONObject()
        .put("key", episode.key)
        .put("number", episode.number)
        .put("name", episode.title)
        .put("plot", episode.plot.orEmpty())
        .put("still", image(episode.stillUrl) ?: JSONObject.NULL)
        .put("minutes", episode.durationSecs?.div(60) ?: JSONObject.NULL)
        .put("progress", progressJson(progress[VodRows.progressKey(key, episode.key)]))
        .put("versions", versions(episode.versions, versionLabel))

    private fun versions(list: List<VodVersion>, label: (VodVersion) -> String) =
        JSONArray().apply { list.forEachIndexed { index, version -> put(JSONObject().put("index", index).put("label", label(version))) } }

    /** Part watched (0 to 1), "watched" once finished; null when not started. */
    private fun progressJson(progress: VodProgress?): Any = when {
        progress == null || progress.positionMs <= 0 -> JSONObject.NULL
        progress.finished -> JSONObject().put("watched", true)
        else -> JSONObject().put("fraction", Math.round(progress.fraction * 100) / 100.0).put("positionMs", progress.positionMs)
    }
}
