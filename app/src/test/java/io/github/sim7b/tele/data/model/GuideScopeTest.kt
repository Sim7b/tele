package io.github.sim7b.tele.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class GuideScopeTest {

    private fun channel(id: String, group: String, members: List<String> = emptyList()) =
        Channel(id = id, name = id, group = group, streamUrl = "http://s/$id", memberIds = members)

    private val raw = listOf(channel("tf1", "FR"), channel("bein1", "Sport"), channel("bein2", "Sport"), channel("cnn", "News"))

    @Test
    fun `the channels of the hidden categories get no guide`() {
        val display = listOf(channel("tf1", "France"), channel("bein", "Sport", listOf("bein1", "bein2")), channel("cnn", "News"))
        assertEquals(listOf("tf1", "cnn"), GuideScope.visible(raw, display, setOf("Sport"), emptyList()).map { it.id })
    }

    @Test
    fun `a favorite or a channel also shown elsewhere keeps its guide`() {
        val display = listOf(channel("tf1", "France"), channel("bein1", "Sport"), channel("bein2", "Sport"), channel("bein2", "Favoris FR"))
        assertEquals(listOf("tf1", "bein2", "cnn"), GuideScope.visible(raw, display, setOf("Sport"), emptyList()).map { it.id })
        assertEquals(listOf("tf1", "bein1", "bein2", "cnn"), GuideScope.visible(raw, display, setOf("Sport"), listOf("bein1")).map { it.id })
    }

    @Test
    fun `nothing hidden or no display yet keeps every channel`() {
        assertSame(raw, GuideScope.visible(raw, emptyList(), setOf("Sport"), emptyList()))
        assertSame(raw, GuideScope.visible(raw, listOf(channel("tf1", "FR")), emptySet(), emptyList()))
    }
}
