package io.github.sim7b.tele.data.vod

/**
 * The film and series studios offered as a row of logos on the Movies and Series tabs (like the streaming
 * services): the titles of the library they made, from the studios TMDB gives (the index of the TV or the facts
 * of the plugin). [companyId]: their TMDB company, for the logo; [names]: as TMDB names them.
 */
enum class FilmStudio(val companyId: Int, val label: String, val names: List<String>) {
    MARVEL(420, "Marvel Studios", listOf("Marvel Studios")),
    PIXAR(3, "Pixar", listOf("Pixar", "Pixar Animation Studios")),
    DISNEY(2, "Disney", listOf("Walt Disney Pictures", "Walt Disney Animation Studios", "Walt Disney Productions")),
    LUCASFILM(1, "Lucasfilm", listOf("Lucasfilm Ltd.", "Lucasfilm")),
    WARNER(174, "Warner Bros.", listOf("Warner Bros. Pictures", "Warner Bros.", "Warner Bros. Television", "Warner Bros. Animation")),
    UNIVERSAL(33, "Universal", listOf("Universal Pictures", "Universal Television")),
    PARAMOUNT(4, "Paramount", listOf("Paramount Pictures", "Paramount", "Paramount Television Studios")),
    COLUMBIA(5, "Columbia", listOf("Columbia Pictures", "Sony Pictures")),
    TWENTIETH_CENTURY(25, "20th Century", listOf("20th Century Studios", "20th Century Fox", "Twentieth Century Fox")),
    LIONSGATE(1632, "Lionsgate", listOf("Lionsgate", "Lions Gate Films")),
    A24(41077, "A24", listOf("A24")),
    DREAMWORKS(521, "DreamWorks", listOf("DreamWorks Animation", "DreamWorks Pictures")),
    ILLUMINATION(6704, "Illumination", listOf("Illumination", "Illumination Entertainment")),
    GHIBLI(10342, "Studio Ghibli", listOf("Studio Ghibli")),
    BLUMHOUSE(3172, "Blumhouse", listOf("Blumhouse Productions")),
    LEGENDARY(923, "Legendary", listOf("Legendary Pictures", "Legendary Entertainment")),
    GAUMONT(9, "Gaumont", listOf("Gaumont")),
    STUDIOCANAL(694, "StudioCanal", listOf("StudioCanal", "Studiocanal"));

    /** Whether a title made by [studios] is one of this studio's. */
    fun made(studios: List<Studio>): Boolean = studios.any { studio -> names.any { it.equals(studio.name.trim(), ignoreCase = true) } }

    companion object {
        /** A studio is offered from this many titles of a kind in the library. */
        const val MIN_TITLES = 3

        /** The studios with titles of [kind] in [titles], in their order, and their titles by popularity. */
        fun inLibrary(titles: List<VodTitle>, kind: VodKind, facts: Map<String, TmdbFacts>): Map<FilmStudio, List<VodTitle>> {
            if (facts.isEmpty()) return emptyMap()
            val found = LinkedHashMap<FilmStudio, MutableList<Pair<VodTitle, Double>>>()
            titles.forEach { title ->
                if (title.kind != kind) return@forEach
                val known = facts[title.key] ?: return@forEach
                if (known.studios.isEmpty()) return@forEach
                entries.forEach { studio -> if (studio.made(known.studios)) found.getOrPut(studio) { ArrayList() }.add(title to known.popularity) }
            }
            return entries.mapNotNull { studio ->
                found[studio]?.takeIf { it.size >= MIN_TITLES }?.let { list -> studio to list.sortedByDescending { it.second }.map { it.first } }
            }.toMap()
        }
    }
}
