package io.github.sim7b.tele.data.model

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What an Xtream provider tells of the subscription: its end and the connections in use (nothing secret). */
data class Subscription(val expiresAtMillis: Long?, val maxConnections: Int?, val activeConnections: Int?) {

    /** Days left before the end, null without an end date; 0 on its last day or once over. */
    fun daysLeft(now: Long = System.currentTimeMillis()): Int? =
        expiresAtMillis?.let { ((it - now).coerceAtLeast(0) / DAY_MS).toInt() }

    /** The end is near: shown in the settings as a warning. */
    fun endsSoon(now: Long = System.currentTimeMillis()): Boolean = daysLeft(now)?.let { it <= SOON_DAYS } == true

    companion object {
        private const val DAY_MS = 24 * 60 * 60 * 1000L
        const val SOON_DAYS = 7
    }
}

/** The subscriptions of the sources loaded this session, by source id. */
object Subscriptions {
    private val _bySource = MutableStateFlow<Map<String, Subscription>>(emptyMap())
    val bySource: StateFlow<Map<String, Subscription>> = _bySource.asStateFlow()

    fun set(sourceId: String, subscription: Subscription?) = _bySource.update { current ->
        if (subscription == null) current - sourceId else current + (sourceId to subscription)
    }
}
