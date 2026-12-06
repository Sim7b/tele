package io.github.sim7b.tele.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryBudgetTest {

    private val mb = 1024L * 1024

    @Test
    fun `the caches follow the heap of the device`() {
        // A Shield without the large heap, a small stick, a device declared low on memory
        assertEquals(MemoryBudget.Tier.LOW, MemoryBudget.of(192 * mb, lowRamDevice = false).tier)
        assertEquals(MemoryBudget.Tier.LOW, MemoryBudget.of(512 * mb, lowRamDevice = true).tier)
        assertEquals(MemoryBudget.Tier.MEDIUM, MemoryBudget.of(256 * mb, lowRamDevice = false).tier)
        // The Shield with the large heap
        val high = MemoryBudget.of(512 * mb, lowRamDevice = false)
        assertEquals(MemoryBudget.Tier.HIGH, high.tier)
        val low = MemoryBudget.of(128 * mb, lowRamDevice = false)
        assertTrue(low.compactImages && low.releaseVodWhenHidden)
        assertTrue(low.imageShare < high.imageShare && low.browseViews < high.browseViews && low.details < high.details)
    }

    @Test
    fun `memory is given back by what can be built again first`() {
        val low = MemoryBudget.of(128 * mb, lowRamDevice = false)
        val high = MemoryBudget.of(512 * mb, lowRamDevice = false)
        // Short of memory while it runs: caches and library (not while the library is shown)
        assertEquals(MemoryTrim(caches = true, library = true), MemoryTrim.of(MemoryTrim.RUNNING_LOW, high, vodShown = false))
        assertEquals(MemoryTrim(caches = true, library = false), MemoryTrim.of(MemoryTrim.RUNNING_CRITICAL, high, vodShown = true))
        // Just left: the images go; the library stays for a quick return, unless the heap is small
        assertEquals(MemoryTrim(caches = true, library = false), MemoryTrim.of(MemoryTrim.UI_HIDDEN, high, vodShown = false))
        assertEquals(MemoryTrim(caches = true, library = true), MemoryTrim.of(MemoryTrim.UI_HIDDEN, low, vodShown = false))
        // Among the background apps: the library goes too
        assertEquals(MemoryTrim(caches = true, library = true), MemoryTrim.of(MemoryTrim.BACKGROUND, high, vodShown = false))
        // A light warning: nothing
        assertEquals(MemoryTrim(caches = false, library = false), MemoryTrim.of(5, high, vodShown = false))
    }
}

class AutoBufferSizeTest {
    @org.junit.Test
    fun `the automatic buffer follows the device, larger after stalls`() {
        org.junit.Assert.assertEquals(BufferSize.SMALL, BufferSize.AUTO.resolve(MemoryBudget.Tier.LOW, 0))
        org.junit.Assert.assertEquals(BufferSize.NORMAL, BufferSize.AUTO.resolve(MemoryBudget.Tier.LOW, 5))
        org.junit.Assert.assertEquals(BufferSize.LARGE, BufferSize.AUTO.resolve(MemoryBudget.Tier.HIGH, 0))
        org.junit.Assert.assertEquals(BufferSize.MAXIMUM, BufferSize.AUTO.resolve(MemoryBudget.Tier.HIGH, 3))
        org.junit.Assert.assertEquals(BufferSize.SMALL, BufferSize.SMALL.resolve(MemoryBudget.Tier.HIGH, 9))
        org.junit.Assert.assertEquals(BufferSize.AUTO, BufferSize.of(null))
    }
}
