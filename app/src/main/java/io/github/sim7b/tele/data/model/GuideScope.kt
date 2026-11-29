package io.github.sim7b.tele.data.model

/**
 * The channels whose guide is loaded: not the ones of the hidden categories (the guide is the largest part of
 * the live TV in memory), unless they are also shown elsewhere (another category, the favorites).
 */
object GuideScope {

    fun visible(raw: List<Channel>, display: List<Channel>, hiddenGroups: Set<String>, favoriteIds: Collection<String>): List<Channel> {
        if (hiddenGroups.isEmpty() || display.isEmpty()) return raw
        val hidden = HashSet<String>()
        val shown = HashSet<String>(favoriteIds)
        display.forEach { channel -> (if (channel.group in hiddenGroups) hidden else shown).addAll(channel.allIds) }
        hidden.removeAll(shown)
        if (hidden.isEmpty()) return raw
        return raw.filter { it.id !in hidden }
    }
}
