package io.github.sim7b.tele.data.vod

import io.github.sim7b.tele.data.optStringOrNull
import org.json.JSONArray
import org.json.JSONObject

enum class PosterSize(val widthDp: Int) { SMALL(96), NORMAL(112), LARGE(140) }

/**
 * How the movies and series module looks: rows of the home, poster size, theater recordings, and the
 * filters the Movies and Series tabs open with.
 */
data class VodDisplay(
    val hiddenRows: Set<VodRow.Kind> = emptySet(),
    val posterSize: PosterSize = PosterSize.NORMAL,
    val hideTheater: Boolean = false,
    // Only the titles TMDB knows (an id from the provider, the Télé API plugin or the search of the TV)
    val tmdbOnly: Boolean = true,
    val defaults: Map<VodKind, VodFilter> = emptyMap(),
    // File played when none is chosen: the language of the TV first by default
    val versionOrder: VersionOrder = VersionOrder.LANGUAGE_FIRST,
    // Titles from another country: dubbed in the language of the TV, or original version with its subtitles
    val audioPreference: AudioPreference = AudioPreference.DUBBED
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("hiddenRows", JSONArray(hiddenRows.map { it.name }))
        put("posterSize", posterSize.name)
        put("hideTheater", hideTheater)
        put("tmdbOnly", tmdbOnly)
        put("versionOrder", versionOrder.name)
        put("audioPreference", audioPreference.name)
        put("defaults", JSONObject().apply {
            defaults.forEach { (kind, filter) ->
                put(
                    kind.name,
                    JSONObject()
                        .put("countries", JSONArray(filter.countries.toList()))
                        .putOpt("audio", filter.audio)
                        .putOpt("subtitles", filter.subtitles)
                        .put("sort", filter.sort.name)
                )
            }
        })
    }

    companion object {
        /** Settings saved by [toJson]; unknown values are ignored. */
        fun fromJson(json: JSONObject?): VodDisplay {
            if (json == null) return VodDisplay()
            val hidden = json.optJSONArray("hiddenRows")?.let { array ->
                (0 until array.length()).mapNotNull { index -> VodRow.Kind.entries.firstOrNull { it.name == array.optString(index) } }
            }.orEmpty().toSet()
            val defaults = json.optJSONObject("defaults")?.let { obj ->
                VodKind.entries.mapNotNull { kind ->
                    val filter = obj.optJSONObject(kind.name) ?: return@mapNotNull null
                    // "country": a single country, before several could be chosen
                    val countries = filter.optJSONArray("countries")?.let { array ->
                        (0 until array.length()).mapNotNull { array.optString(it).takeIf { code -> code.length == 2 } }
                    } ?: listOfNotNull(filter.optStringOrNull("country"))
                    kind to VodFilter(
                        countries = countries.toSet(),
                        audio = filter.optStringOrNull("audio"),
                        subtitles = filter.optStringOrNull("subtitles"),
                        sort = VodSort.entries.firstOrNull { it.name == filter.optString("sort") } ?: VodSort.POPULARITY
                    )
                }.toMap()
            }.orEmpty()
            return VodDisplay(
                hiddenRows = hidden,
                posterSize = PosterSize.entries.firstOrNull { it.name == json.optString("posterSize") } ?: PosterSize.NORMAL,
                hideTheater = json.optBoolean("hideTheater", false),
                tmdbOnly = json.optBoolean("tmdbOnly", true),
                defaults = defaults,
                versionOrder = VersionOrder.entries.firstOrNull { it.name == json.optString("versionOrder") } ?: VersionOrder.LANGUAGE_FIRST,
                audioPreference = AudioPreference.entries.firstOrNull { it.name == json.optString("audioPreference") } ?: AudioPreference.DUBBED
            )
        }

        /** True when TMDB knows [title]: its id, or found by the search of the TV ([facts] of its key). */
        fun isKnownToTmdb(title: VodTitle, facts: (String) -> TmdbFacts?): Boolean =
            !title.tmdbId.isNullOrBlank() || facts(title.key)?.found == true

        /** Quality tags of a recording made in a theater. */
        private val THEATER = setOf("CAM", "TS", "SCR")

        /** True when every file of [title] is a theater recording. */
        fun isTheaterCopy(title: VodTitle): Boolean =
            title.kind == VodKind.MOVIE && title.entries.isNotEmpty() && title.entries.all { entry -> entry.qualityTags.any { it in THEATER } }
    }
}
