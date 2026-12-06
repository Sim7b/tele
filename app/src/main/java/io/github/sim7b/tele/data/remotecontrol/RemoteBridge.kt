package io.github.sim7b.tele.data.remotecontrol

import org.json.JSONObject

/** Keys of the remote of the phone, as the TV remote sends them (android.view.KeyEvent codes). */
enum class RemoteKey(val code: Int) {
    UP(19), DOWN(20), LEFT(21), RIGHT(22), OK(23), BACK(4), HOME(3), MENU(82),
    PLAY_PAUSE(85), CHANNEL_UP(166), CHANNEL_DOWN(167), INFO(165)
}

/** What the phone asks of the app on screen; null answers when the app is not shown (closed or in the background). */
interface RemoteBridge {
    /** What plays (title, program, position, tracks) and the screen shown. */
    suspend fun state(): JSONObject

    suspend fun key(key: RemoteKey)

    /** A player command: "seek" with [value] ms (negative: back), "volume" (+1 / -1 / 0 mute), "audio" or "subtitles" with a track index (-1: off). */
    suspend fun command(name: String, value: Int): Boolean

    /** Channels and movies and series named like [query]. */
    suspend fun search(query: String): JSONObject

    /** The movies and series to browse: the menu (no [id]), or the titles of the menu [id] (null: unknown). */
    suspend fun browse(id: String?): JSONObject?

    /** The sheet of the title [id] (its files, seasons and episodes); null when unknown. */
    suspend fun title(id: String): JSONObject?

    /**
     * Plays the title [id] on the TV: its [episode] (series; null: the one to play next), its file [version]
     * (-1: the first), from where it was left unless [fromStart].
     */
    suspend fun playTitle(id: String, episode: String?, version: Int, fromStart: Boolean): Boolean

    /** Plays the channel [id] ("channel") or opens the movie or series [id] ("title"). */
    suspend fun play(kind: String, id: String): Boolean

    /** The categories of channels shown on the TV, for the settings of the phone. */
    fun categories(): List<String>
}
