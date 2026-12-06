package io.github.sim7b.tele.data.remotecontrol

import io.github.sim7b.tele.data.model.SourceConfig
import io.github.sim7b.tele.data.model.SourceType
import org.json.JSONArray
import org.json.JSONObject

/**
 * The sources as a paired phone sees them: names, kinds and addresses without credentials ([SourceConfig.displayUrl]).
 * A phone may add one or change one; a secret it leaves empty is kept as it is on the TV, never sent back. The
 * playlist link of an M3U source is a secret too (it often holds a token).
 */
object RemoteSources {

    private const val MAX_FIELD = 2_000

    fun toJson(configs: List<SourceConfig>): JSONArray = JSONArray().apply {
        configs.forEach { config ->
            put(
                JSONObject()
                    .put("id", config.id)
                    .put("name", config.name)
                    .put("type", config.type.name)
                    .put("address", config.displayUrl)
                    .put("enabled", config.isActive)
                    // Whether a secret is kept (the field shows "unchanged"), never the secret itself
                    .put("hasPassword", config.password.isNotEmpty())
                    .put("hasApiKey", config.apiKey.isNotEmpty())
                    .put("epgUrl", config.epgUrl.orEmpty().takeIf { config.type != SourceType.M3U || !looksSecret(it) }.orEmpty())
                    .put("userAgent", config.customUserAgent.orEmpty())
            )
        }
    }

    /**
     * The source sent by a phone, merged with [existing] (same id): empty secret fields keep the TV's values. Null
     * when the fields are invalid (no name, no address for a new source, unknown type, too long).
     */
    fun fromPhone(json: JSONObject, existing: SourceConfig?): SourceConfig? {
        fun field(name: String): String? = json.optString(name, "").trim().takeIf { it.length <= MAX_FIELD }
        val type = SourceType.entries.firstOrNull { it.name == json.optString("type") } ?: existing?.type ?: return null
        // A Plex account is linked on the TV (plex.tv code): only changed from the phone once there
        if (type == SourceType.PLEX && existing?.type != SourceType.PLEX) return null
        val name = field("name")?.takeIf { it.isNotEmpty() } ?: existing?.name ?: return null
        // The address of an existing source is only replaced when one is typed (the phone shows it without credentials)
        val url = field("serverUrl")?.takeIf { it.isNotEmpty() } ?: existing?.serverUrl ?: return null
        val username = field("username") ?: return null
        val password = field("password") ?: return null
        val apiKey = field("apiKey") ?: return null
        val epg = field("epgUrl") ?: return null
        val agent = field("userAgent") ?: return null
        if (url.isBlank() || !(url.startsWith("http://") || url.startsWith("https://") || !url.contains("://"))) return null
        val base = existing ?: SourceConfig(name = name, serverUrl = url, type = type)
        return base.copy(
            name = name,
            serverUrl = url,
            type = type,
            username = username.ifEmpty { existing?.username.orEmpty() },
            password = password.ifEmpty { existing?.password.orEmpty() },
            apiKey = apiKey.ifEmpty { existing?.apiKey.orEmpty() },
            epgUrl = epg.ifEmpty { existing?.epgUrl }?.takeIf { it.isNotBlank() },
            customUserAgent = agent.ifEmpty { null }
        )
    }

    // A link with query parameters may hold a token
    private fun looksSecret(url: String) = url.contains('?')
}
