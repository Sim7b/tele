package io.github.sim7b.tele.playback

import io.github.sim7b.tele.data.model.SourceType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VlcTest {
    @Test
    fun `only the streams without the Dispatcharr key go to VLC`() {
        assertTrue(Vlc.canOpen(SourceType.XTREAM, "http://provider.example/live/u/p/1.ts"))
        assertTrue(Vlc.canOpen(SourceType.M3U, "https://cdn.example/a.m3u8"))
        assertFalse(Vlc.canOpen(SourceType.DISPATCHARR, "https://dispatcharr.example/proxy/ts/stream/1"))
        assertFalse(Vlc.canOpen(null, "http://x/1.ts"))
        assertFalse(Vlc.canOpen(SourceType.M3U, "file:///sdcard/a.ts"))
        assertFalse(Vlc.canOpen(SourceType.M3U, ""))
    }
}
