package io.github.sim7b.tele.data.vod

/**
 * The library: entries of every source grouped into titles, whatever the playlist categories.
 * Two entries are the same title when they share a TMDB id, or a title and a year; an entry without
 * a TMDB id joins the title that has one for the same title and year.
 */
object VodLibrary {

    /**
     * Titles of [entries]. [measured]: languages measured on the server for the categories of a source (by
     * source id, then [DispatcharrVod.measuredKey]): they replace what the category name tells, the tags of
     * each name still count.
     */
    fun build(
        source: List<VodEntry>,
        measured: Map<String, Map<String, VodLanguages>> = emptyMap(),
        // TMDB ids found by the Télé API plugin, by source id then [DispatcharrVod.tmdbKey]: the same title listed
        // under different names by the providers groups as one
        tmdbIds: Map<String, Map<String, String>> = emptyMap()
    ): List<VodTitle> {
        val entries = if (tmdbIds.isEmpty()) source else source.map { entry ->
            if (!entry.tmdbId.isNullOrBlank() && entry.tmdbId != "0") return@map entry
            tmdbIds[entry.sourceId]?.get(DispatcharrVod.tmdbKey(entry))?.let { entry.copy(tmdbId = it) } ?: entry
        }
        // Normalized titles, computed once (the costliest part of the grouping), shared by identical titles
        val titleKeys = HashMap<String, String>()
        fun titleKey(entry: VodEntry) = titleKeys.getOrPut(entry.title) { VodNames.key(entry.title) }

        // Title and year -> TMDB group key, from the entries that know their TMDB id
        val tmdbByTitle = HashMap<String, String>()
        entries.forEach { entry ->
            val tmdb = entry.tmdbId?.takeIf { it.isNotBlank() && it != "0" } ?: return@forEach
            tmdbByTitle.putIfAbsent(
                VodNames.groupKeyOf(entry.kind, { titleKey(entry) }, entry.year, null),
                VodNames.groupKeyOf(entry.kind, { titleKey(entry) }, entry.year, tmdb)
            )
        }

        val groups = LinkedHashMap<String, MutableList<VodEntry>>()
        entries.forEach { entry ->
            val own = VodNames.groupKeyOf(entry.kind, { titleKey(entry) }, entry.year, entry.tmdbId)
            val key = if (entry.tmdbId.isNullOrBlank() || entry.tmdbId == "0") {
                tmdbByTitle[own] ?: own
            } else {
                own
            }
            groups.getOrPut(key) { ArrayList(1) }.add(entry)
        }
        // A movie without a year joins the only movie of the same title that has one
        val byTitle = HashMap<String, MutableList<String>>()
        groups.forEach { (key, group) ->
            val first = group.first()
            if (first.kind == VodKind.MOVIE && group.any { it.year != null }) {
                byTitle.getOrPut(titleKey(first)) { ArrayList(1) }.add(key)
            }
        }
        groups.keys.toList().forEach { key ->
            val group = groups[key] ?: return@forEach
            val first = group.first()
            if (first.kind != VodKind.MOVIE || group.any { it.year != null }) return@forEach
            val target = byTitle[titleKey(first)]?.singleOrNull() ?: return@forEach
            groups.remove(key)
            groups[target]?.addAll(group)
        }
        // Same languages for most titles: one shared instance of each
        val languages = HashMap<VodLanguages, VodLanguages>()
        val estimator = VodLanguageGuess.Estimator()
        return groups.map { (key, group) -> merge(key, group, estimator, languages, measured) }
    }

    private fun merge(
        key: String,
        group: List<VodEntry>,
        estimator: VodLanguageGuess.Estimator,
        shared: MutableMap<VodLanguages, VodLanguages>,
        measured: Map<String, Map<String, VodLanguages>>
    ): VodTitle {
        val first = group.first()
        // The most complete entry gives the texts; images from the first entry that has them
        val best = group.maxBy { score(it) }
        return VodTitle(
            key = key,
            kind = first.kind,
            title = best.title,
            year = group.firstNotNullOfOrNull { it.year },
            posterUrl = best.posterUrl ?: group.firstNotNullOfOrNull { it.posterUrl },
            backdropUrl = best.backdropUrl ?: group.firstNotNullOfOrNull { it.backdropUrl },
            plot = best.plot ?: group.firstNotNullOfOrNull { it.plot },
            genres = best.genres.ifEmpty { group.firstOrNull { it.genres.isNotEmpty() }?.genres.orEmpty() },
            // TMDB ratings only, with their votes: the providers' ones (often 10.0) are left out
            rating = null,
            tmdbId = group.firstNotNullOfOrNull { it.tmdbId?.takeIf { id -> id.isNotBlank() && id != "0" } },
            imdbId = group.firstNotNullOfOrNull { it.imdbId?.takeIf { id -> id.isNotBlank() } },
            addedAt = group.mapNotNull { it.addedAt }.maxOrNull(),
            entries = group,
            languages = group.fold(VodLanguages()) { all, entry -> all + languagesOf(entry, estimator, measured) }
                .let { shared.getOrPut(it) { it } }
        )
    }

    private fun languagesOf(
        entry: VodEntry,
        estimator: VodLanguageGuess.Estimator,
        measured: Map<String, Map<String, VodLanguages>>
    ): VodLanguages {
        val known = if (measured.isEmpty()) null else DispatcharrVod.measuredKey(entry)?.let { measured[entry.sourceId]?.get(it) }
        return if (known == null) {
            estimator.estimate(entry.name, entry.languageTags, entry.category)
        } else {
            known + estimator.estimate(entry.name, entry.languageTags, null)
        }
    }

    private fun score(entry: VodEntry): Int =
        (if (entry.posterUrl != null) 4 else 0) + (if (entry.plot != null) 2 else 0) + (if (entry.genres.isNotEmpty()) 1 else 0)

    /**
     * [sources] (catalogs) with the very entries of [titles] where they are equal: a library read from the device
     * and the catalogs read apart otherwise keep two copies of every entry.
     */
    fun shareEntries(titles: List<VodTitle>, sources: List<List<VodEntry>>): List<List<VodEntry>> {
        val same = HashMap<VodEntry, VodEntry>(titles.sumOf { it.entries.size } * 4 / 3 + 1)
        titles.forEach { title -> title.entries.forEach { same.putIfAbsent(it, it) } }
        return sources.map { source -> source.map { same[it] ?: it } }
    }

    /** Keys of the titles of My collection start with it: never the same as a title of the other sources. */
    const val MINE_PREFIX = "mine:"

    /** The titles of the user's own media servers (Jellyfin, Plex), grouped as the others but kept apart. */
    fun mine(entries: List<VodEntry>): List<VodTitle> =
        if (entries.isEmpty()) emptyList() else build(entries).map { it.copy(key = MINE_PREFIX + it.key) }

    /** Genres of the library, most frequent first. */
    fun topGenres(titles: List<VodTitle>, limit: Int): List<String> =
        titles.flatMap { it.genres }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key }

    private const val MAX_LIST_PLOT = 320

    /**
     * Summary kept in a catalog (the hero of the home shows 3 lines): the full one comes with the sheet.
     * Catalogs hold tens of thousands of titles.
     */
    fun shortPlot(plot: String?): String? {
        val text = plot?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (text.length <= MAX_LIST_PLOT) text else text.take(MAX_LIST_PLOT).substringBeforeLast(' ') + "…"
    }

    /** Genres of a provider field: "Action, Drame / Thriller" -> [Action, Drame, Thriller]. */
    fun splitGenres(value: String?): List<String> =
        value?.split(',', '/', '|', ';')
            ?.map { it.trim().replaceFirstChar { c -> c.titlecase() } }
            ?.filter { it.isNotEmpty() && it.length <= 40 }
            ?.distinct()
            ?.let(VodShared::list)
            .orEmpty()

    /** Titles of [kind] whose TMDB id is in [ids], in the order of [ids], [exclude] (a title key) left out. */
    fun byTmdbIds(titles: List<VodTitle>, kind: VodKind, ids: List<String>, exclude: String? = null): List<VodTitle> {
        val rank = ids.withIndex().associate { it.value to it.index }
        return titles.asSequence()
            .filter { it.kind == kind && it.key != exclude && it.tmdbId != null && it.tmdbId in rank }
            .sortedBy { rank.getValue(it.tmdbId!!) }
            .distinctBy { it.tmdbId }
            .toList()
    }

    /** Rating on 10 from a provider value ("7.4", "74%", "3.7" on 5 when [fiveBased]). */
    fun rating(value: String?, fiveBased: Boolean = false): Double? {
        val number = value?.trim()?.removeSuffix("%")?.replace(',', '.')?.toDoubleOrNull() ?: return null
        val onTen = when {
            fiveBased -> number * 2
            number > 10 -> number / 10
            else -> number
        }
        return onTen.takeIf { it > 0 && it <= 10 }
    }
}
