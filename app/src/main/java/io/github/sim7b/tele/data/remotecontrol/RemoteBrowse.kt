package io.github.sim7b.tele.data.remotecontrol

import io.github.sim7b.tele.data.model.SourceType
import io.github.sim7b.tele.data.storage.VodCollection
import io.github.sim7b.tele.data.storage.VodProgress
import io.github.sim7b.tele.data.vod.VodRows
import io.github.sim7b.tele.data.vod.VodKind
import io.github.sim7b.tele.data.vod.VodTitle
import org.json.JSONArray
import org.json.JSONObject

/**
 * The movies and series as the phone browses them, organized as on the TV: the VOD (its movies, series and
 * selections), then each Jellyfin or Plex server with its libraries. A title picked there opens on the TV.
 */
class RemoteBrowse(
    // The titles of the VOD (Dispatcharr, Xtream, M3U), and those of the Jellyfin and Plex servers
    private val titles: List<VodTitle>,
    private val mine: List<VodTitle>,
    // Source id -> type, for the Jellyfin and Plex sources
    private val servers: Map<String, SourceType>,
    private val collections: List<VodCollection>,
    private val label: (Label) -> String,
    // Where each movie or episode was left, and the address of a picture for the phone
    private val progress: Map<String, VodProgress> = emptyMap(),
    private val image: (String?) -> String? = { it }
) {
    enum class Label { VOD, MOVIES, SERIES, SELECTIONS, PLEX, JELLYFIN, CONTINUE }

    private fun continuing(list: List<VodTitle>): List<VodTitle> =
        if (progress.isEmpty()) emptyList() else VodRows.continuing(list.associateBy { it.key }, progress, limit = MAX_CONTINUE).map { it.first }

    private fun serverOf(title: VodTitle): SourceType? = servers[title.entries.firstOrNull()?.sourceId]

    private fun libraryOf(title: VodTitle): String = title.entries.firstOrNull()?.category.orEmpty()

    /** The sections and their menus: {"sections":[{"label","items":[{"id","label"}]}]}. */
    fun menu(): JSONObject {
        val sections = JSONArray()
        if (titles.isNotEmpty()) {
            val items = JSONArray()
            if (continuing(titles).isNotEmpty()) items.put(item("cont:VOD", label(Label.CONTINUE)))
            items
                .put(item("vod:MOVIE", label(Label.MOVIES)))
                .put(item("vod:SERIES", label(Label.SERIES)))
            collections.filter { it.titleKeys.isNotEmpty() }.forEach { items.put(item("sel:${it.id}", "${label(Label.SELECTIONS)} · ${it.name}")) }
            sections.put(JSONObject().put("label", label(Label.VOD)).put("items", items))
        }
        SERVER_ORDER.forEach { type ->
            val onServer = mine.filter { serverOf(it) == type }
            val libraries = onServer.map(::libraryOf).filter { it.isNotBlank() }.distinct()
            if (libraries.isEmpty()) return@forEach
            val items = JSONArray()
            if (continuing(onServer).isNotEmpty()) items.put(item("cont:${type.name}", label(Label.CONTINUE)))
            libraries.forEach { items.put(item("lib:${type.name}:$it", it)) }
            sections.put(JSONObject().put("label", label(if (type == SourceType.PLEX) Label.PLEX else Label.JELLYFIN)).put("items", items))
        }
        return JSONObject().put("sections", sections)
    }

    /** The titles of the menu [id], the latest added first (a selection: in its order); null for an unknown id. */
    fun titlesOf(id: String): JSONObject? {
        val list: List<VodTitle> = when {
            id == "cont:VOD" -> continuing(titles)
            id.startsWith("cont:") -> {
                val type = SERVER_ORDER.firstOrNull { id == "cont:${it.name}" } ?: return null
                continuing(mine.filter { serverOf(it) == type })
            }
            id == "vod:MOVIE" -> latest(titles.filter { it.kind == VodKind.MOVIE })
            id == "vod:SERIES" -> latest(titles.filter { it.kind == VodKind.SERIES })
            id.startsWith("sel:") -> {
                val collection = collections.firstOrNull { it.id == id.removePrefix("sel:") } ?: return null
                val byKey = (titles + mine).associateBy { it.key }
                collection.titleKeys.mapNotNull { byKey[it] }.take(MAX_TITLES)
            }
            id.startsWith("lib:") -> {
                val type = SERVER_ORDER.firstOrNull { id.startsWith("lib:${it.name}:") } ?: return null
                val library = id.removePrefix("lib:${type.name}:")
                latest(mine.filter { serverOf(it) == type && libraryOf(it) == library })
            }
            else -> return null
        }
        return JSONObject().put("titles", JSONArray().apply { list.forEach { put(titleJson(it)) } })
    }

    /** A title as the phone lists it: its key, name, year (and ▤ for a series, the server it is on) and poster. */
    fun titleJson(title: VodTitle): JSONObject {
        val server = serverOf(title)?.let { label(if (it == SourceType.PLEX) Label.PLEX else Label.JELLYFIN) }
        val detail = listOfNotNull(title.year?.toString(), if (title.kind == VodKind.SERIES) "▤" else null, server).joinToString(" · ")
        val json = JSONObject().put("id", title.key).put("name", title.title).put("detail", detail).put("image", image(title.posterUrl).orEmpty())
        // Under way: how far (a movie, or the episode of a series left last)
        val left = progress.values.filter { it.titleKey == title.key && !it.finished && it.positionMs > 0 }.maxByOrNull { it.updatedAt }
        if (left != null) json.put("fraction", Math.round(left.fraction * 100) / 100.0)
        return json
    }

    private fun latest(list: List<VodTitle>) = list.sortedByDescending { it.addedAt ?: 0L }.take(MAX_TITLES)

    private fun item(id: String, text: String) = JSONObject().put("id", id).put("label", text)

    companion object {
        const val MAX_TITLES = 300
        private const val MAX_CONTINUE = 30
        private val SERVER_ORDER = listOf(SourceType.PLEX, SourceType.JELLYFIN)
    }
}
