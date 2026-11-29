package io.github.sim7b.tele.data.vod

import io.github.sim7b.tele.data.optStringOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.text.Collator
import io.github.sim7b.tele.data.search.Fuzzy
import java.text.Normalizer
import java.util.Locale

enum class VodSort { POPULARITY, TITLE, YEAR, RATING, ADDED }

/**
 * Filters of the Movies and Series tabs; null or empty fields do not filter. A title matches one of the
 * [countries]; [audio] and [subtitles] are languages ("fr") estimated from the playlist.
 */
data class VodFilter(
    val countries: Set<String> = emptySet(),
    val studio: Studio? = null,
    val genre: String? = null,
    val decade: Int? = null,
    val audio: String? = null,
    val subtitles: String? = null,
    // Lowest rating out of 10 (TMDB, see VodBrowse.rating)
    val minRating: Int? = null,
    val sort: VodSort = VodSort.POPULARITY
) {
    val active: Boolean
        get() = countries.isNotEmpty() || studio != null || genre != null || decade != null || audio != null || subtitles != null ||
            minRating != null
}

/** Values of each filter among the titles of a tab, with their number of titles, most frequent first. */
data class VodFilterOptions(
    val countries: List<Pair<String, Int>> = emptyList(),
    val studios: List<Pair<Studio, Int>> = emptyList(),
    val genres: List<Pair<String, Int>> = emptyList(),
    val decades: List<Pair<Int, Int>> = emptyList(),
    // Lowest ratings offered, with the number of titles rated at least as much
    val ratings: List<Pair<Int, Int>> = emptyList(),
    val audio: List<Pair<String, Int>> = emptyList(),
    val subtitles: List<Pair<String, Int>> = emptyList()
)

/**
 * Browsing of the library: filters (countries and studios come from the TMDB index), sorting and the
 * search by title. Pure functions, run off the main thread on tens of thousands of titles.
 */
object VodBrowse {

    private const val MAX_STUDIOS = 80
    private val MIN_RATINGS = listOf(8, 7, 6, 5)

    fun filter(titles: List<VodTitle>, kind: VodKind, filter: VodFilter, facts: Map<String, TmdbFacts>, locale: Locale = Locale.getDefault()): List<VodTitle> {
        val kept = titles.filter { title ->
            if (title.kind != kind) return@filter false
            val known = facts[title.key]
            (filter.countries.isEmpty() || known?.countries?.any { it in filter.countries } == true) &&
                (filter.audio == null || filter.audio in title.languages.audio) &&
                (filter.subtitles == null || filter.subtitles in title.languages.subtitles) &&
                (filter.studio == null || known?.studios?.any { it.id == filter.studio.id } == true) &&
                (filter.genre == null || filter.genre in title.genres) &&
                (filter.decade == null || title.year?.let { it / 10 * 10 } == filter.decade) &&
                (filter.minRating == null || (rating(title, known) ?: 0.0) >= filter.minRating)
        }
        return sort(kept, filter.sort, facts, locale)
    }

    /**
     * Rating shown for a title, out of 10: the TMDB vote with enough votes to mean something ([VodRating]), else
     * the one of the title (from TMDB too); null when unknown. The providers' ratings are never used.
     */
    fun rating(title: VodTitle, facts: TmdbFacts?): Double? =
        (facts?.let { VodRating.trusted(it.vote, it.votes) } ?: title.rating?.takeIf { it > 0 })?.takeIf { it.isFinite() }?.coerceAtMost(MAX_RATING)

    /**
     * Rows of the Movies or Series tab, from its titles (already filtered): the latest releases, the best
     * rated, then the main genres (at least [MIN_GENRE_TITLES] titles), each by rating. Empty rows are left out.
     */
    fun shelves(titles: List<VodTitle>, facts: Map<String, TmdbFacts>): List<VodShelf> {
        if (titles.isEmpty()) return emptyList()
        // Two sorts for every row (tens of thousands of titles on a TV): the ratings read once, then each row
        // takes the first titles of its kind in the order by rating
        val rated = titles.map { title -> Rated(title, rating(title, facts[title.key])) }
            .sortedWith(compareByDescending<Rated> { it.rating ?: 0.0 }.thenByDescending { it.title.year ?: 0 })
        val shelves = ArrayList<VodShelf>()
        shelves += VodShelf(
            VodShelf.Kind.LATEST,
            titles.filter { it.year != null }
                .sortedWith(compareByDescending<VodTitle> { it.year }.thenByDescending { it.addedAt ?: 0L })
                .take(SHELF_SIZE)
        )
        shelves += VodShelf(VodShelf.Kind.TOP_RATED, rated.asSequence().filter { it.rating != null }.take(SHELF_SIZE).map { it.title }.toList())
        val genres = titles.asSequence().flatMap { it.genres.asSequence() }
            .groupingBy { it }.eachCount()
            .filterValues { it >= MIN_GENRE_TITLES }
            .entries.sortedByDescending { it.value }
            .take(MAX_GENRE_SHELVES)
            .map { it.key }
        val byGenre = genres.associateWithTo(LinkedHashMap()) { ArrayList<VodTitle>(SHELF_SIZE) }
        var open = byGenre.size
        for (item in rated) {
            if (open == 0) break
            for (genre in item.title.genres) {
                val shelf = byGenre[genre] ?: continue
                if (shelf.size < SHELF_SIZE && (shelf.isEmpty() || shelf.last() !== item.title)) {
                    shelf += item.title
                    if (shelf.size == SHELF_SIZE) open--
                }
            }
        }
        byGenre.forEach { (genre, list) -> shelves += VodShelf(VodShelf.Kind.GENRE, list, genre) }
        return shelves.filter { it.titles.isNotEmpty() }
    }

    private class Rated(val title: VodTitle, val rating: Double?)

    /**
     * Rows of the screen of a streaming service, from its titles in the library by popularity ([popular]): its own
     * productions first ([originals], apart from the titles it only shows), the most popular, then the latest
     * releases, the best rated and the main genres, like a tab.
     */
    fun platformShelves(popular: List<VodTitle>, facts: Map<String, TmdbFacts>, originals: List<VodTitle> = emptyList()): List<VodShelf> {
        val shelves = ArrayList<VodShelf>()
        if (originals.isNotEmpty()) shelves += VodShelf(VodShelf.Kind.ORIGINALS, originals.take(SHELF_SIZE))
        if (popular.isNotEmpty()) {
            shelves += VodShelf(VodShelf.Kind.POPULAR, popular.take(SHELF_SIZE))
            shelves += shelves(popular, facts)
        }
        return shelves
    }

    /**
     * Rows of the screen of a genre, from its TMDB lists matched in the library: the best of the last years, the
     * best of all time, the most popular, then the latest releases among them.
     */
    fun genreShelves(popular: List<VodTitle>, recentBest: List<VodTitle>, allTimeBest: List<VodTitle>): List<VodShelf> {
        val all = (popular + recentBest + allTimeBest).distinctBy { it.key }
        val latest = all.filter { it.year != null }
            .sortedWith(compareByDescending<VodTitle> { it.year }.thenByDescending { it.addedAt ?: 0L })
        return listOf(
            VodShelf(VodShelf.Kind.RECENT_BEST, recentBest.take(SHELF_SIZE)),
            VodShelf(VodShelf.Kind.ALL_TIME_BEST, allTimeBest.take(SHELF_SIZE)),
            VodShelf(VodShelf.Kind.POPULAR, popular.take(SHELF_SIZE)),
            VodShelf(VodShelf.Kind.LATEST, latest.take(SHELF_SIZE))
        ).filter { it.titles.isNotEmpty() }
    }

    /**
     * Rows of the screen of a genre of the provider (without TMDB): its [titles] by popularity, the latest releases
     * and the best rated, without the genre rows of a tab.
     */
    fun libraryGenreShelves(titles: List<VodTitle>, facts: Map<String, TmdbFacts>): List<VodShelf> {
        if (titles.isEmpty()) return emptyList()
        val popular = sort(titles, VodSort.POPULARITY, facts).take(SHELF_SIZE)
        return listOf(VodShelf(VodShelf.Kind.POPULAR, popular)) + shelves(titles, facts).filter { it.kind != VodShelf.Kind.GENRE }
    }

    private const val MAX_RATING = 10.0
    private const val SHELF_SIZE = 40
    private const val MIN_GENRE_TITLES = 4
    private const val MAX_GENRE_SHELVES = 15
    fun sort(titles: List<VodTitle>, sort: VodSort, facts: Map<String, TmdbFacts>, locale: Locale = Locale.getDefault()): List<VodTitle> = when (sort) {
        VodSort.TITLE -> {
            val collator = Collator.getInstance(locale)
            titles.map { collator.getCollationKey(it.title) to it }.sortedBy { it.first }.map { it.second }
        }
        // Without TMDB facts (no key, not indexed yet), the provider rating. The values read once, not at each
        // comparison
        VodSort.POPULARITY -> titles.map { Rated(it, facts[it.key]?.popularity ?: 0.0) }
            .sortedWith(compareByDescending<Rated> { it.rating }.thenByDescending { it.title.rating ?: 0.0 })
            .map { it.title }
        VodSort.YEAR -> titles.sortedByDescending { it.year ?: 0 }
        VodSort.RATING -> titles.map { Rated(it, rating(it, facts[it.key]) ?: 0.0) }.sortedByDescending { it.rating }.map { it.title }
        VodSort.ADDED -> titles.sortedByDescending { it.addedAt ?: 0L }
    }

    fun options(titles: List<VodTitle>, kind: VodKind, facts: Map<String, TmdbFacts>): VodFilterOptions {
        val ofKind = titles.filter { it.kind == kind }
        fun <T> counted(values: Sequence<T>) = values.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key to it.value }
        return VodFilterOptions(
            countries = counted(ofKind.asSequence().flatMap { facts[it.key]?.countries.orEmpty() }),
            studios = counted(ofKind.asSequence().flatMap { facts[it.key]?.studios.orEmpty() }).take(MAX_STUDIOS),
            genres = counted(ofKind.asSequence().flatMap { it.genres }),
            decades = counted(ofKind.asSequence().mapNotNull { title -> title.year?.let { it / 10 * 10 } }).sortedByDescending { it.first },
            ratings = ofKind.mapNotNull { rating(it, facts[it.key]) }.let { rated ->
                MIN_RATINGS.map { min -> min to rated.count { it >= min } }.filter { it.second > 0 }
            },
            audio = counted(ofKind.asSequence().flatMap { it.languages.audio }),
            subtitles = counted(ofKind.asSequence().flatMap { it.languages.subtitles })
        )
    }

    /** Lowercase words without accents ("Le Comte de Monte-Cristo" -> le comte de monte cristo). */
    fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(DIACRITICS, "")
            .lowercase(Locale.ROOT)
            .replace(NON_WORD, " ")
            .trim()

    private val DIACRITICS = Regex("""\p{Mn}+""")
    private val NON_WORD = Regex("""[^\p{L}\p{N}]+""")

    /** Search index: the normalized title of each title (built once per library). */
    fun index(titles: List<VodTitle>): List<Pair<String, VodTitle>> = titles.map { " " + normalize(it.title) to it }

    /**
     * Titles containing every word of [query] (a word may be the start of a title word): titles starting
     * with the query first, then by popularity.
     */
    fun search(index: List<Pair<String, VodTitle>>, query: String, facts: Map<String, TmdbFacts>, limit: Int = 200): List<VodTitle> {
        val words = normalize(query).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val start = " " + words.joinToString(" ")
        val exact = index.asSequence()
            .filter { (text, _) -> words.all { text.contains(" $it") } }
            .map { (text, title) -> Triple(title, text.startsWith(start), facts[title.key]?.popularity ?: title.rating ?: 0.0) }
            .sortedWith(compareByDescending<Triple<VodTitle, Boolean, Double>> { it.second }.thenByDescending { it.third })
            .take(limit)
            .map { it.first }
            .toList()
        if (exact.size >= FUZZY_BELOW || words.none { Fuzzy.allowed(it.length) > 0 }) return exact
        // Few or no titles: the ones within a few typing mistakes, after them (fewest mistakes first)
        val found = exact.mapTo(HashSet()) { it.key }
        val close = index.asSequence()
            .filter { (_, title) -> title.key !in found }
            .mapNotNull { (text, title) ->
                Fuzzy.match(words, text.trim().split(' '))?.let { Triple(title, it, facts[title.key]?.popularity ?: title.rating ?: 0.0) }
            }
            .sortedWith(compareBy<Triple<VodTitle, Int, Double>> { it.second }.thenByDescending { it.third })
            .take(limit - exact.size)
            .map { it.first }
            .toList()
        return exact + close
    }

    // Fewer titles than this for the exact words: the ones within a few typing mistakes are added
    private const val FUZZY_BELOW = 5

    /**
     * The original productions of [platform] in the library ([kind]), from what TMDB tells of their network or
     * studio (the index of the TV or the facts of the plugin), the most popular first: no TMDB key needed.
     */
    fun originalsOf(titles: List<VodTitle>, platform: StreamingPlatform, kind: VodKind, facts: Map<String, TmdbFacts>, limit: Int = 200): List<VodTitle> =
        titles.asSequence()
            .filter { it.kind == kind }
            .mapNotNull { title -> facts[title.key]?.takeIf { platform.madeBy(kind, it.studios) }?.let { title to it.popularity } }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
            .toList()

    /** A person found on TMDB and the titles of the library they took part in. */
    data class PersonCredits(val name: String, val photoUrl: String?, val titles: List<VodTitle>)

    /**
     * People named like [query] (actors, directors) and their movies and series that the library has:
     * TMDB person search, then their combined credits matched with [matcher].
     */
    suspend fun people(query: String, key: String, matcher: VodRankings.Matcher, locale: Locale = Locale.getDefault()): List<PersonCredits> =
        withContext(Dispatchers.IO) {
            val language = locale.toLanguageTag()
            try {
                val results = VodMetadata.tmdbGet("search/person", key, language) { addQueryParameter("query", query) }
                    ?.optJSONArray("results")
                val persons = VodMetadata.objects(results).take(MAX_PEOPLE)
                coroutineScope {
                    persons.map { person ->
                        async {
                            val id = person.optStringOrNull("id") ?: return@async null
                            val credits = VodMetadata.tmdbGet("person/$id/combined_credits", key, language) {} ?: return@async null
                            val titles = (VodMetadata.objects(credits.optJSONArray("cast")) + VodMetadata.objects(credits.optJSONArray("crew")))
                                .mapNotNull { credit ->
                                    val kind = when (credit.optString("media_type")) {
                                        "movie" -> VodKind.MOVIE
                                        "tv" -> VodKind.SERIES
                                        else -> return@mapNotNull null
                                    }
                                    credit.optStringOrNull("id")?.let { matcher.byTmdbId(kind, it) }
                                }
                                .distinctBy { it.key }
                            if (titles.isEmpty()) null
                            else PersonCredits(
                                name = person.optString("name"),
                                photoUrl = person.optStringOrNull("profile_path")?.let { "${VodMetadata.TMDB_IMAGES}w185$it" },
                                titles = titles
                            )
                        }
                    }.awaitAll().filterNotNull()
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                emptyList()
            }
        }

    private const val MAX_PEOPLE = 3
}

/** A Movies or Series tab: its titles filtered and sorted, its rows, and the values of its filters. */
data class VodBrowseView(
    val listed: List<VodTitle> = emptyList(),
    val shelves: List<VodShelf> = emptyList(),
    val options: VodFilterOptions = VodFilterOptions()
)

/** A row of the Movies or Series tab. */
data class VodShelf(val kind: Kind, val titles: List<VodTitle>, val genre: String? = null) {
    enum class Kind { ORIGINALS, RECENT_BEST, ALL_TIME_BEST, POPULAR, LATEST, TOP_RATED, GENRE }
}
