package io.github.sim7b.tele.data.model

/** The screen the app opens on, after its welcome. */
enum class StartScreen {
    HOME,
    LAST_CHANNEL,
    GUIDE,
    MOVIES,
    SERIES,
    // The section left last time: home, guide, movies or series (a channel is not played again)
    LAST_SECTION;

    companion object {
        fun fromName(name: String?): StartScreen? = entries.firstOrNull { it.name == name }

        /** Where to open for [choice], [last] being the section left last time (never itself LAST_SECTION). */
        fun resolve(choice: StartScreen, last: StartScreen?): StartScreen =
            if (choice == LAST_SECTION) last?.takeIf { it != LAST_SECTION && it != LAST_CHANNEL } ?: HOME else choice
    }
}
