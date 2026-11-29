package io.github.sim7b.tele.data.storage

import io.github.sim7b.tele.data.vod.VodEntry
import io.github.sim7b.tele.data.vod.VodKind
import io.github.sim7b.tele.data.vod.VodTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

class VodBinarySharingTest {

    private fun entry(id: String) = VodEntry(
        sourceId = "src", kind = VodKind.MOVIE, providerId = id, name = "FR| Dune $id", title = "Dune $id", year = 2021,
        posterUrl = "https://img/$id.jpg", plot = "Plot $id", genres = listOf("Science-fiction", "Aventure"), category = "Films FR",
        qualityTags = listOf("4K"), languageTags = listOf("FR"), containerExtension = "mkv"
    )

    private fun <T> roundTrip(write: (DataOutputStream) -> Unit, read: (DataInputStream) -> T): T {
        val bytes = ByteArrayOutputStream().also { out -> DataOutputStream(out).use(write) }.toByteArray()
        return DataInputStream(ByteArrayInputStream(bytes)).use(read)
    }

    @Test
    fun `entries read back share their repeated texts`() {
        val (first, second) = roundTrip(
            { out -> VodBinary.writeEntry(out, entry("1")); VodBinary.writeEntry(out, entry("2")) },
            { data -> VodBinary.readEntry(data)!! to VodBinary.readEntry(data)!! }
        )
        assertEquals(entry("1"), first)
        assertSame(first.genres, second.genres)
        assertSame(first.category, second.category)
        assertSame(first.sourceId, second.sourceId)
        assertSame(first.qualityTags, second.qualityTags)
        assertSame(first.containerExtension, second.containerExtension)
    }

    @Test
    fun `a title read back uses the texts of its entry`() {
        val entry = entry("1")
        val title = VodTitle(
            key = "movie:dune:2021", kind = VodKind.MOVIE, title = entry.title, year = 2021, posterUrl = entry.posterUrl,
            backdropUrl = null, plot = entry.plot, genres = entry.genres, rating = null, tmdbId = null, imdbId = null,
            addedAt = null, entries = listOf(entry)
        )
        val read = roundTrip({ VodBinary.writeTitle(it, title) }, { VodBinary.readTitle(it)!! })
        assertEquals(title, read)
        assertSame(read.entries.single().plot, read.plot)
        assertSame(read.entries.single().posterUrl, read.posterUrl)
        assertSame(read.entries.single().title, read.title)
    }
}
