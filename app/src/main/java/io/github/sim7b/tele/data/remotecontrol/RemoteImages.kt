package io.github.sim7b.tele.data.remotecontrol

import java.net.URLEncoder

/**
 * The pictures the phone shows, fetched by the TV: a poster of a Plex server wants its token (which never leaves
 * the TV), a Dispatcharr one may only be reachable from the TV. Only the addresses the TV itself gave the phone are
 * fetched (no other host can be reached through it), at most [MAX] of them remembered.
 */
object RemoteImages {

    private const val MAX = 5_000
    const val PATH = "/api/image"

    private val given = object : LinkedHashMap<String, Unit>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > MAX
    }

    /** The address the phone asks for [url] (an http(s) picture), null for none. */
    fun of(url: String?): String? {
        if (url.isNullOrBlank() || url.length > MAX_URL || !(url.startsWith("https://") || url.startsWith("http://"))) return null
        synchronized(given) { given[url] = Unit }
        return PATH + "?u=" + URLEncoder.encode(url, "UTF-8")
    }

    /** Whether the TV gave [url] to the phone. */
    fun allowed(url: String): Boolean = synchronized(given) { given.containsKey(url) }

    internal fun clear() = synchronized(given) { given.clear() }

    private const val MAX_URL = 2_000
}
