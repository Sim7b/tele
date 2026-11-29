package io.github.sim7b.tele.data.vod

import java.util.concurrent.ConcurrentHashMap

/**
 * One instance of the texts that tens of thousands of entries repeat (genres, categories, tags, sources, file
 * extensions): read or parsed apart, each entry had its own copy. Bounded: past [MAX] values (a server giving only
 * distinct ones), the new ones are kept apart as before.
 */
object VodShared {
    const val MAX = 20_000

    private val texts = ConcurrentHashMap<String, String>()
    private val lists = ConcurrentHashMap<List<String>, List<String>>()

    fun text(value: String?): String? {
        if (value == null) return null
        texts[value]?.let { return it }
        if (texts.size >= MAX) return value
        return texts.putIfAbsent(value, value) ?: value
    }

    fun list(values: List<String>): List<String> {
        if (values.isEmpty()) return emptyList()
        lists[values]?.let { return it }
        if (lists.size >= MAX) return values
        val shared = values.map { text(it) ?: it }
        return lists.putIfAbsent(shared, shared) ?: shared
    }

    /** Forgets the values kept (the library released). */
    fun clear() {
        texts.clear()
        lists.clear()
    }
}
