package io.github.sim7b.tele.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionTest {
    private val day = 24 * 60 * 60 * 1000L

    @Test
    fun `days left and a near end`() {
        val now = 1_000_000_000_000L
        assertEquals(30, Subscription(now + 30 * day + 5, 2, 1).daysLeft(now))
        assertFalse(Subscription(now + 30 * day, 2, 1).endsSoon(now))
        assertTrue(Subscription(now + 3 * day, 2, 1).endsSoon(now))
        assertEquals(0, Subscription(now - day, 2, 1).daysLeft(now))
        assertNull(Subscription(null, 2, 1).daysLeft(now))
        assertFalse(Subscription(null, 2, 1).endsSoon(now))
    }
}
