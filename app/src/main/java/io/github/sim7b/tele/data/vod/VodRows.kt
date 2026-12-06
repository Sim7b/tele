package io.github.sim7b.tele.data.vod

import io.github.sim7b.tele.data.remote.TeleApi.NewEpisode
import io.github.sim7b.tele.data.storage.VodCollection
import io.github.sim7b.tele.data.storage.VodProgress

/**
 * A row of the movies and series home: its kind gives the heading, [name] names a genre or a
 * collection row; [ranked] rows show their position (TMDB trends).
 */
data class VodRow(
    val kind: Kind,
    val titles: List<VodTitle>,
    val name: String? = null,
    val ranked: Boolean = false,
    // Collection rows: the collection the titles can be removed from
    val collectionId: String? = null,
    // Platform rows: the streaming service
    val platform: StreamingPlatform? = null
) {
    enum class Kind {
        CONTINUE, TRENDING, MY_LIST, COLLECTION, RECENT_MOVIES, RECENT_SERIES, POPULAR_MOVIES, POPULAR_SERIES,
        NOW_PLAYING, UPCOMING, TOP_MOVIES, TOP_SERIES, ON_THE_AIR, AIRING_TODAY,
        // The titles of a streaming service ([VodRow.name]: its name)
        PLATFORM, GENRE,
        // The titles most watched on the Dispatcharr server (last: the rows kept on the device store the position)
        SERVER_POPULAR,
        // The titles added this week on the Dispatcharr server, the followed series with a new episode
        SERVER_ADDED, NEW_EPISODES,
        // Titles TMDB recommends after the one watched last ([VodRow.name]: its name)
        BECAUSE_WATCHED
    }
}

/** Rows of the movies and series home, from the library, the TMDB rankings and the user's choices. */
object VodRows {

    private const val ROW_SIZE = 40
    private const val TRENDING_SIZE = 20
    private const val GENRE_ROWS = 6

    fun build(
        titles: List<VodTitle>,
        progress: Map<String, VodProgress>,
        myList: List<String>,
        collections: List<VodCollection> = emptyList(),
        rankings: Map<Ranking, List<RankedItem>> = emptyMap(),
        matcher: VodRankings.Matcher? = null,
        hidden: Set<VodRow.Kind> = emptySet(),
        // Keys of the titles most watched on the Dispatcharr server, most watched first
        serverPopular: List<String> = emptyList(),
        // Keys of the titles added this week on the server, newest first
        serverAdded: List<String> = emptyList(),
        // The latest episode found of the followed series, by title key, and the time now
        newEpisodes: Map<String, NewEpisode> = emptyMap(),
        // The title watched last and the keys of the titles TMDB recommends after it
        becauseWatched: Pair<String, List<String>>? = null,
        // TMDB facts of the titles: the original productions of the streaming services
        facts: Map<String, TmdbFacts> = emptyMap(),
        now: Long = System.currentTimeMillis()
    ): List<VodRow> {
        if (titles.isEmpty()) return emptyList()
        val byKey = titles.associateBy { it.key }
        val movies = titles.filter { it.kind == VodKind.MOVIE }
        val series = titles.filter { it.kind == VodKind.SERIES }
        fun ranked(ranking: Ranking, size: Int = ROW_SIZE): List<VodTitle> =
            if (matcher == null) emptyList()
            else rankings[ranking].orEmpty().mapNotNull { matcher.match(it) }.distinctBy { it.key }.take(size)
        val rows = ArrayList<VodRow>()

        rows += VodRow(VodRow.Kind.CONTINUE, continuing(byKey, progress).map { it.first })
        rows += VodRow(VodRow.Kind.NEW_EPISODES, withNewEpisode(byKey, progress, newEpisodes, now))
        becauseWatched?.let { (watchedKey, keys) ->
            byKey[watchedKey]?.let { watched ->
                rows += VodRow(VodRow.Kind.BECAUSE_WATCHED, keys.mapNotNull { byKey[it] }.filter { it.key != watchedKey }.distinctBy { it.key }.take(ROW_SIZE), watched.title)
            }
        }
        rows += VodRow(VodRow.Kind.TRENDING, ranked(Ranking.TRENDING, TRENDING_SIZE), ranked = true)
        rows += VodRow(VodRow.Kind.SERVER_POPULAR, serverPopular.mapNotNull { byKey[it] }.distinctBy { it.key }.take(TRENDING_SIZE), ranked = true)
        rows += VodRow(VodRow.Kind.SERVER_ADDED, serverAdded.mapNotNull { byKey[it] }.distinctBy { it.key }.take(ROW_SIZE))
        rows += VodRow(VodRow.Kind.MY_LIST, myList.mapNotNull { byKey[it] }.take(ROW_SIZE))
        collections.forEach { collection ->
            rows += VodRow(VodRow.Kind.COLLECTION, collection.titleKeys.mapNotNull { byKey[it] }.take(ROW_SIZE), collection.name, collectionId = collection.id)
        }
        rows += VodRow(VodRow.Kind.RECENT_MOVIES, recent(movies))
        rows += VodRow(VodRow.Kind.RECENT_SERIES, recent(series))
        rows += VodRow(VodRow.Kind.POPULAR_MOVIES, ranked(Ranking.POPULAR_MOVIES))
        rows += VodRow(VodRow.Kind.POPULAR_SERIES, ranked(Ranking.POPULAR_SERIES))
        rows += VodRow(VodRow.Kind.NOW_PLAYING, ranked(Ranking.NOW_PLAYING))
        rows += VodRow(VodRow.Kind.UPCOMING, ranked(Ranking.UPCOMING))
        // TMDB best rated when available, else the providers' ratings
        rows += VodRow(VodRow.Kind.TOP_MOVIES, ranked(Ranking.TOP_MOVIES).ifEmpty { best(movies.filter { it.rating != null }) })
        rows += VodRow(VodRow.Kind.TOP_SERIES, ranked(Ranking.TOP_SERIES).ifEmpty { best(series.filter { it.rating != null }) })
        rows += VodRow(VodRow.Kind.ON_THE_AIR, ranked(Ranking.ON_THE_AIR))
        rows += VodRow(VodRow.Kind.AIRING_TODAY, ranked(Ranking.AIRING_TODAY))
        // A row per streaming service and kind (the movies and series screens each show theirs)
        // (its titles by TMDB, then its own productions in the library: these need no TMDB key)
        Ranking.entries.filter { it.platform != null }.forEach { ranking ->
            val platform = ranking.platform!!
            val originals = if (facts.isEmpty()) emptyList() else VodBrowse.originalsOf(titles, platform, ranking.kind ?: VodKind.MOVIE, facts, ROW_SIZE)
            val shown = (ranked(ranking) + originals).distinctBy { it.key }.take(ROW_SIZE)
            rows += VodRow(VodRow.Kind.PLATFORM, shown, name = platform.label, platform = platform)
        }
        VodLibrary.topGenres(titles, GENRE_ROWS).forEach { genre ->
            rows += VodRow(VodRow.Kind.GENRE, best(titles.filter { genre in it.genres }), genre)
        }
        return rows.filter { it.titles.isNotEmpty() && it.kind !in hidden }
    }

    /**
     * Started and not finished, the latest first; a series once, from its latest episode, with the
     * progress of that episode.
     */
    /**
     * Rows of a library of a Jellyfin or Plex server: continue watching, the latest added, every title from A to Z
     * (named after the library), then its main genres.
     */
    fun mine(titles: List<VodTitle>, progress: Map<String, VodProgress>): List<VodRow> {
        if (titles.isEmpty()) return emptyList()
        val byKey = titles.associateBy { it.key }
        val latest = titles.sortedByDescending { it.addedAt ?: 0L }
        val rows = ArrayList<VodRow>()
        rows += VodRow(VodRow.Kind.CONTINUE, continuing(byKey, progress).map { it.first })
        rows += VodRow(VodRow.Kind.RECENT_MOVIES, latest.filter { it.kind == VodKind.MOVIE }.take(ROW_SIZE))
        rows += VodRow(VodRow.Kind.RECENT_SERIES, latest.filter { it.kind == VodKind.SERIES }.take(ROW_SIZE))
        titles.groupBy { it.entries.firstOrNull()?.category.orEmpty() }
            .filterKeys { it.isNotBlank() }
            .entries.sortedBy { it.key }
            .forEach { (library, inIt) -> rows += VodRow(VodRow.Kind.GENRE, inIt.sortedBy { it.title }.take(ROW_SIZE * 5), library) }
        // Its main genres, the largest first
        val byGenre = LinkedHashMap<String, MutableList<VodTitle>>()
        titles.forEach { title -> title.genres.forEach { genre -> byGenre.getOrPut(genre) { ArrayList() } += title } }
        byGenre.entries.filter { it.value.size >= MIN_GENRE_TITLES }.sortedByDescending { it.value.size }.take(MAX_GENRE_ROWS)
            .forEach { (genre, inIt) -> rows += VodRow(VodRow.Kind.GENRE, inIt.sortedByDescending { it.addedAt ?: 0L }.take(ROW_SIZE), genre) }
        return rows.filter { it.titles.isNotEmpty() }.distinctBy { it.kind to it.name }
    }

    private const val MIN_GENRE_TITLES = 3
    private const val MAX_GENRE_ROWS = 12

    /** The title watched last (finished or under way), the one its recommendations follow. */
    fun lastWatched(progress: Map<String, VodProgress>): String? =
        progress.values.filter { it.positionMs > 0 }.maxByOrNull { it.updatedAt }?.titleKey

    fun continuing(byKey: Map<String, VodTitle>, progress: Map<String, VodProgress>, limit: Int = ROW_SIZE): List<Pair<VodTitle, VodProgress>> =
        progress.values
            .filter { !it.finished && it.positionMs > 0 }
            .sortedByDescending { it.updatedAt }
            .mapNotNull { state -> byKey[state.titleKey]?.let { it to state } }
            .distinctBy { it.first.key }
            .take(limit)

    /** Latest additions; without dates (M3U), the order of the playlist. */
    /**
     * The followed series whose latest episode came after the last time they were watched (within [NEW_FOR_MS] for a
     * series never watched), that episode not watched yet; latest first.
     */
    fun withNewEpisode(
        byKey: Map<String, VodTitle>,
        progress: Map<String, VodProgress>,
        newEpisodes: Map<String, NewEpisode>,
        now: Long
    ): List<VodTitle> {
        if (newEpisodes.isEmpty()) return emptyList()
        val lastWatched = HashMap<String, Long>()
        progress.values.forEach { p -> lastWatched[p.titleKey] = maxOf(lastWatched[p.titleKey] ?: 0L, p.updatedAt) }
        return newEpisodes.entries
            .filter { (key, episode) ->
                val seen = lastWatched[key]
                val episodeKey = if (episode.season != null && episode.episode != null) "$key#S${episode.season}E${episode.episode}" else null
                episode.atMs <= now && (episodeKey == null || episodeKey !in progress) &&
                    (if (seen != null) episode.atMs > seen else now - episode.atMs < NEW_FOR_MS)
            }
            .sortedByDescending { it.value.atMs }
            .mapNotNull { byKey[it.key] }
            .take(ROW_SIZE)
    }

    private const val NEW_FOR_MS = 7 * 24 * 3_600_000L

    private fun recent(titles: List<VodTitle>): List<VodTitle> =
        titles.sortedByDescending { it.addedAt ?: 0L }.take(ROW_SIZE)

    private fun best(titles: List<VodTitle>): List<VodTitle> =
        titles.sortedWith(compareByDescending<VodTitle> { it.rating ?: 0.0 }.thenByDescending { it.year ?: 0 }).take(ROW_SIZE)

    /** Title shown at the top of the home: the latest movie or series with a wide image. */
    fun featured(titles: List<VodTitle>): VodTitle? =
        titles.filter { it.backdropUrl != null }.maxByOrNull { it.addedAt ?: 0L }
            ?: titles.maxByOrNull { it.addedAt ?: 0L }

    /** Key of the playback position of a movie, or of an episode of a series. */
    fun progressKey(titleKey: String, episodeKey: String?): String =
        if (episodeKey == null) titleKey else "$titleKey#$episodeKey"
}
