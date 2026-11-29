package io.github.sim7b.tele.data.storage

import java.io.File

/**
 * What the app keeps on the device, by kind, and what can be emptied: images, guides, channel lists and the movies
 * and series catalogs are downloaded again; the state of the user (progress, lists, settings), the TMDB index and
 * the recordings are never deleted from here.
 */
class StorageUsage(private val cacheDir: File, private val dataDir: File, private val recordingsDir: File?) {

    enum class Kind(val clearable: Boolean) { IMAGES(true), GUIDES(true), CHANNELS(true), VOD(true), TIMESHIFT(true), RECORDINGS(false) }

    /** Bytes used by each kind. */
    fun sizes(): Map<Kind, Long> = Kind.entries.associateWith { kind -> files(kind).sumOf { size(it) } }

    /** Deletes what [kind] keeps when it can be downloaded again; false when it cannot be emptied. */
    fun clear(kind: Kind): Boolean {
        if (!kind.clearable) return false
        files(kind).forEach { it.deleteRecursively() }
        return true
    }

    private fun files(kind: Kind): List<File> = when (kind) {
        Kind.IMAGES -> listOf(File(cacheDir, "images"))
        Kind.GUIDES -> dataFiles { it.startsWith("guide_cache_") }
        Kind.CHANNELS -> dataFiles { it.startsWith("channel_cache") }
        Kind.VOD -> dataFiles { it.startsWith("vod_catalog_") || it == "vod_snapshots" || it == "tmdb_lists" }
        Kind.TIMESHIFT -> listOf(File(dataDir, "timeshift"))
        Kind.RECORDINGS -> listOfNotNull(recordingsDir)
    }.filter { it.exists() }

    private fun dataFiles(keep: (String) -> Boolean): List<File> = dataDir.listFiles()?.filter { keep(it.name) }.orEmpty()

    private fun size(file: File): Long = if (file.isFile) file.length() else file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}
