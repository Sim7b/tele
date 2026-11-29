package io.github.sim7b.tele.data.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StorageUsageTest {
    @get:Rule val folder = TemporaryFolder()

    private fun write(dir: File, name: String, bytes: Int) = File(dir, name).apply { parentFile?.mkdirs(); writeBytes(ByteArray(bytes)) }

    @Test
    fun `sizes by kind, and only what is downloaded again is emptied`() {
        val cache = folder.newFolder("cache")
        val data = folder.newFolder("data")
        write(cache, "images/a.bin", 100)
        write(data, "guide_cache_x.jsonl", 10)
        write(data, "vod_catalog_x.jsonl", 20)
        write(data, "vod_snapshots/library.bin", 30)
        write(data, "vod_state.json", 5)
        write(data, "vod_tmdb_index.jsonl", 7)
        val usage = StorageUsage(cache, data, null)
        val sizes = usage.sizes()
        assertEquals(100L, sizes[StorageUsage.Kind.IMAGES])
        assertEquals(10L, sizes[StorageUsage.Kind.GUIDES])
        assertEquals(50L, sizes[StorageUsage.Kind.VOD])

        assertTrue(usage.clear(StorageUsage.Kind.VOD))
        assertEquals(0L, usage.sizes()[StorageUsage.Kind.VOD])
        // The state of the user and the TMDB index stay
        assertTrue(File(data, "vod_state.json").exists())
        assertTrue(File(data, "vod_tmdb_index.jsonl").exists())
        assertFalse(usage.clear(StorageUsage.Kind.RECORDINGS))
    }
}
