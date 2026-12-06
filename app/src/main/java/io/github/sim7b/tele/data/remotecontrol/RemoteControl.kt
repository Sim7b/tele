package io.github.sim7b.tele.data.remotecontrol

import android.content.Context
import android.util.Log
import io.github.sim7b.tele.R
import io.github.sim7b.tele.data.storage.SettingsRepository
import io.github.sim7b.tele.data.transfer.ConfigTransfer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * The remote and settings of the TV on a phone (see [RemoteControlServer]): served while the app runs, as soon
 * as a phone is paired or the QR code is shown. The screen of the app answers through [bridge].
 */
object RemoteControl {
    private const val TAG = "RemoteControl"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: RemoteControlServer? = null
    private lateinit var settings: SettingsRepository
    private lateinit var appContext: Context
    private lateinit var pairing: RemotePairing

    /** The app on screen; null in the background (the phone shows that the app is closed). */
    @Volatile
    var bridge: RemoteBridge? = null

    private val _phones = MutableStateFlow<List<PairedPhone>>(emptyList())
    val phones: StateFlow<List<PairedPhone>> = _phones.asStateFlow()

    /** Reads the paired phones and serves them (at the start of the app). */
    @Synchronized
    fun init(context: Context, repository: SettingsRepository) {
        if (::pairing.isInitialized) return
        appContext = context.applicationContext
        settings = repository
        pairing = RemotePairing(RemotePairing.fromJson(repository.remotePhones()), { phones ->
            repository.saveRemotePhones(RemotePairing.toJson(phones))
            _phones.value = phones
        })
        _phones.value = pairing.phones
        if (pairing.phones.isNotEmpty()) ensureStarted()
    }

    /** The address to pair a phone with (the content of the QR code), valid a few minutes; null off the network. */
    @Synchronized
    fun pairingUrl(): String? {
        val running = ensureStarted() ?: return null
        val host = ConfigTransfer.localAddresses().firstOrNull() ?: return null
        return "http://$host:${running.port}/pair?c=${pairing.newCode()}"
    }

    /** The QR code is closed on the TV: its code stops working; the server stays for the paired phones only. */
    @Synchronized
    fun closePairing() {
        if (!::pairing.isInitialized) return
        pairing.closeCode()
        if (pairing.phones.isEmpty()) stop()
    }

    @Synchronized
    fun revoke(id: String) {
        pairing.revoke(id)
        if (pairing.phones.isEmpty()) stop()
    }

    /** The address of the remote for the phones already paired, null when not served. */
    fun address(): String? = server?.let { running -> ConfigTransfer.localAddresses().firstOrNull()?.let { "http://$it:${running.port}/" } }

    @Synchronized
    private fun ensureStarted(): RemoteControlServer? {
        server?.let { return it }
        return try {
            val port = settings.remotePort().takeIf { it in 1024..65535 } ?: RemoteControlServer.DEFAULT_PORT
            RemoteControlServer(pairing, api, ::page, ::pairPage, port).also { started ->
                started.start(scope)
                settings.saveRemotePort(started.port)
                server = started
            }
        } catch (e: IOException) {
            Log.w(TAG, "Remote control not served: ${e.javaClass.simpleName}")
            null
        }
    }

    @Synchronized
    private fun stop() {
        server?.stop()
        server = null
    }

    private val remoteSettings by lazy {
        RemoteSettings(
            settings,
            text = { appContext.getString(it) },
            textWith = { res, value -> appContext.getString(res, value) },
            categories = { bridge?.categories().orEmpty() }
        )
    }

    private val api = object : RemoteControlServer.Api {
        override suspend fun state(): JSONObject? = bridge?.state()

        override suspend fun key(key: RemoteKey): Boolean = bridge?.let { it.key(key); true } ?: false

        override suspend fun command(name: String, value: Int): Boolean = bridge?.command(name, value) ?: false

        override suspend fun search(query: String): JSONObject? = bridge?.search(query)

        override suspend fun play(kind: String, id: String): Boolean = bridge?.play(kind, id) ?: false

        override suspend fun browse(id: String?): JSONObject? = bridge?.browse(id)

        override suspend fun title(id: String): JSONObject? = bridge?.title(id)

        override suspend fun playTitle(id: String, episode: String?, version: Int, fromStart: Boolean): Boolean =
            bridge?.playTitle(id, episode, version, fromStart) ?: false

        override suspend fun image(url: String): io.github.sim7b.tele.data.transfer.MiniHttp.Response? =
            if (RemoteImages.allowed(url)) RemoteImageFetch.fetch(url) else null

        override fun settings(): JSONObject = remoteSettings.toJson()

        override fun setSetting(id: String, value: String): Boolean = remoteSettings.set(id, value)

        override fun sources(): JSONArray = RemoteSources.toJson(settings.configs.value)

        override fun saveSource(json: JSONObject): Boolean {
            val id = json.optString("id").takeIf { it.isNotBlank() }
            val existing = id?.let { wanted -> settings.configs.value.firstOrNull { it.id == wanted } }
            if (id != null && existing == null) return false
            val config = RemoteSources.fromPhone(json, existing) ?: return false
            settings.saveOrUpdateConfig(config)
            return true
        }

        override fun setSourceEnabled(id: String, enabled: Boolean): Boolean {
            if (settings.configs.value.none { it.id == id }) return false
            settings.setSourceEnabled(id, enabled)
            return true
        }
    }

    // ---------------------------------------------------------------- Pages

    /** The page of the remote, its texts in the language of the TV. */
    private fun page(): String {
        val template = appContext.assets.open("remote/index.html").use { it.readBytes().toString(Charsets.UTF_8) }
        val texts = JSONObject().apply { PAGE_TEXTS.forEach { (key, res) -> put(key, appContext.getString(res)) } }
        // In a script: "</" written so that no text closes it
        return template.replace("/*TEXTS*/{}", texts.toString().replace("</", "<\\/"))
            .replace("<!--LANG-->", appContext.getString(R.string.remote_lang))
    }

    private fun pairPage(@Suppress("UNUSED_PARAMETER") ok: Boolean): String {
        val title = io.github.sim7b.tele.data.transfer.MiniHttp.escape(appContext.getString(R.string.remote_title))
        val message = io.github.sim7b.tele.data.transfer.MiniHttp.escape(appContext.getString(R.string.remote_scan_again))
        return """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>$title</title><style>body{font-family:system-ui,sans-serif;background:#080b10;color:#f8fafc;padding:24px}</style>
            </head><body><h1>$title</h1><p>$message</p></body></html>""".trimIndent()
    }

    private val PAGE_TEXTS = listOf(
        "title" to R.string.remote_title,
        "tabRemote" to R.string.remote_tab_remote,
        "tabSearch" to R.string.remote_tab_search,
        "tabSettings" to R.string.remote_tab_settings,
        "tabSources" to R.string.remote_tab_sources,
        "tabBrowse" to R.string.remote_tab_browse,
        "browseEmpty" to R.string.remote_browse_empty,
        "home" to R.string.remote_key_home,
        "menu" to R.string.remote_key_menu,
        "info" to R.string.remote_key_info,
        "volumeShort" to R.string.remote_volume_short,
        "swipeHint" to R.string.remote_swipe_hint,
        "loading" to R.string.remote_loading,
        "back" to R.string.remote_back,
        "play" to R.string.remote_play,
        "resume" to R.string.remote_resume,
        "fromStart" to R.string.remote_from_start,
        "source" to R.string.remote_source,
        "sent" to R.string.remote_sent,
        "episodes" to R.string.remote_episodes,
        "season" to R.string.remote_season,
        "specials" to R.string.remote_specials,
        "watched" to R.string.remote_watched,
        "nothing" to R.string.remote_nothing_playing,
        "appClosed" to R.string.remote_app_closed,
        "searchHint" to R.string.remote_search_hint,
        "channels" to R.string.remote_channels,
        "titles" to R.string.remote_titles,
        "noResult" to R.string.remote_no_result,
        "audio" to R.string.remote_audio,
        "subtitles" to R.string.remote_subtitles,
        "off" to R.string.remote_off,
        "volume" to R.string.remote_volume,
        "mute" to R.string.remote_mute,
        "categories" to R.string.remote_categories,
        "addSource" to R.string.remote_add_source,
        "edit" to R.string.remote_edit,
        "save" to R.string.remote_save,
        "cancel" to R.string.remote_cancel,
        "enabled" to R.string.remote_enabled,
        "name" to R.string.settings_profile_name,
        "type" to R.string.remote_source_type,
        "address" to R.string.remote_source_address,
        "username" to R.string.settings_username,
        "password" to R.string.settings_password,
        "apiKey" to R.string.settings_api_key,
        "epgUrl" to R.string.settings_epg_url,
        "userAgent" to R.string.settings_user_agent,
        "keep" to R.string.remote_keep_secret,
        "saved" to R.string.remote_saved,
        "failed" to R.string.remote_failed,
        "dispatcharr" to R.string.source_type_dispatcharr,
        "xtream" to R.string.source_type_xtream,
        "m3u" to R.string.source_type_m3u,
        "jellyfin" to R.string.source_type_jellyfin,
        "plex" to R.string.source_type_plex,
        "live" to R.string.player_live
    )
}
