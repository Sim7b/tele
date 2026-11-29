package io.github.sim7b.tele.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BufferSizeTest {

    @Test
    fun `sizes grow and stay consistent`() {
        BufferSize.entries.forEach { size ->
            assertTrue(size.startMs <= size.afterStallMs)
            assertTrue(size.afterStallMs <= size.minMs)
            assertTrue(size.minMs <= size.maxMs)
        }
        // The fixed sizes (Automatic is one of them, chosen for the device)
        BufferSize.entries.filter { it != BufferSize.AUTO }.zipWithNext().forEach { (smaller, larger) -> assertTrue(smaller.maxMs < larger.maxMs) }
        // The large ones are capped in size too (a 4K stream must not fill the memory)
        assertTrue(!BufferSize.LARGE.timeOverSize && !BufferSize.MAXIMUM.timeOverSize)
    }

    @Test
    fun `the setting goes through them and is read back`() {
        assertEquals(BufferSize.LARGE, BufferSize.NORMAL.next())
        assertEquals(BufferSize.AUTO, BufferSize.MAXIMUM.next())
        assertEquals(BufferSize.SMALL, BufferSize.AUTO.next())
        assertEquals(BufferSize.MAXIMUM, BufferSize.of("MAXIMUM"))
        // Nothing chosen (or unknown): from the device
        assertEquals(BufferSize.AUTO, BufferSize.of("unknown"))
        assertEquals(BufferSize.AUTO, BufferSize.of(null))
    }
}
