package io.github.sim7b.tele.data.model

import org.junit.Assert.assertEquals
import org.junit.Test

class StartScreenTest {
    @Test
    fun `the last section opens on the section left, else on the home`() {
        assertEquals(StartScreen.GUIDE, StartScreen.resolve(StartScreen.LAST_SECTION, StartScreen.GUIDE))
        assertEquals(StartScreen.HOME, StartScreen.resolve(StartScreen.LAST_SECTION, null))
        assertEquals(StartScreen.HOME, StartScreen.resolve(StartScreen.LAST_SECTION, StartScreen.LAST_SECTION))
        assertEquals(StartScreen.SERIES, StartScreen.resolve(StartScreen.SERIES, StartScreen.GUIDE))
    }
}
