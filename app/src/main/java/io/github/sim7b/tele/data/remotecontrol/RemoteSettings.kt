package io.github.sim7b.tele.data.remotecontrol

import androidx.annotation.StringRes
import io.github.sim7b.tele.R
import io.github.sim7b.tele.data.bouquet.BouquetPreference
import io.github.sim7b.tele.data.model.BufferSize
import io.github.sim7b.tele.data.model.CategoryMode
import io.github.sim7b.tele.data.model.HomeStyle
import io.github.sim7b.tele.data.model.PreviewDelay
import io.github.sim7b.tele.data.model.QualityPreference
import io.github.sim7b.tele.data.model.StartScreen
import io.github.sim7b.tele.data.model.UltraLightMode
import io.github.sim7b.tele.data.remote.DnsChoice
import io.github.sim7b.tele.data.storage.AppAccentColor
import io.github.sim7b.tele.data.storage.AppThemeBackground
import io.github.sim7b.tele.data.storage.SettingsRepository
import io.github.sim7b.tele.data.storage.UiDensity
import io.github.sim7b.tele.data.vod.AudioPreference
import io.github.sim7b.tele.data.vod.PosterSize
import io.github.sim7b.tele.data.vod.VersionOrder
import io.github.sim7b.tele.playback.AudioLeveling
import io.github.sim7b.tele.playback.PictureFormat
import org.json.JSONArray
import org.json.JSONObject

/**
 * The settings a paired phone may read and change: every setting of the TV except the credentials (sources are
 * apart, their secrets never sent back) and the parental control (its code is asked on the TV only).
 */
class RemoteSettings(
    private val settings: SettingsRepository,
    private val text: (Int) -> String,
    // A text with a number in it ("%1$d s")
    private val textWith: (Int, Int) -> String,
    // The categories of the channels shown on the TV (to hide or show some)
    private val categories: () -> List<String> = { emptyList() }
) {
    enum class Section(@param:StringRes val labelRes: Int) {
        PLAYBACK(R.string.settings_nav_playback),
        APPEARANCE(R.string.settings_nav_appearance),
        CHANNELS(R.string.settings_nav_channels),
        VOD(R.string.settings_nav_vod),
        SYSTEM(R.string.settings_nav_system)
    }

    /** A setting: its current value (an option value, "true" / "false" for a toggle) and how to change it. */
    class Item(
        val id: String,
        val section: Section,
        @param:StringRes val labelRes: Int,
        val options: List<Pair<String, () -> String>>?,
        val get: () -> String,
        // A typed text (options null), not a toggle
        val text: Boolean = false,
        val set: (String) -> Unit
    )

    private fun <T : Enum<T>> choice(
        id: String,
        section: Section,
        @StringRes label: Int,
        values: List<T>,
        labelOf: (T) -> Int,
        get: () -> T,
        set: (T) -> Unit
    ) = Item(id, section, label, values.map { value -> value.name to { text(labelOf(value)) } }, { get().name }) { name ->
        values.firstOrNull { it.name == name }?.let(set)
    }

    private fun toggle(id: String, section: Section, @StringRes label: Int, get: () -> Boolean, set: (Boolean) -> Unit) =
        Item(id, section, label, null, { get().toString() }) { value -> set(value == "true") }

    val items: List<Item>
        get() = fixed

    private val fixed: List<Item> = with(settings) {
        listOf(
            choice("quality", Section.PLAYBACK, R.string.settings_quality_title, QualityPreference.entries, { it.labelRes }, { qualityPreference.value }, ::setQualityPreference),
            choice("buffer", Section.PLAYBACK, R.string.settings_buffer, BufferSize.entries, ::bufferLabel, { bufferSize.value }, ::setBufferSize),
            choice("audioLeveling", Section.PLAYBACK, R.string.settings_audio_leveling, AudioLeveling.entries, { it.labelRes }, { audioLeveling.value }, ::setAudioLeveling),
            choice("pictureFormat", Section.PLAYBACK, R.string.remote_picture_format, PictureFormat.entries, { it.labelRes }, { pictureFormat.value }, ::setPictureFormat),
            toggle("timeshift", Section.PLAYBACK, R.string.settings_timeshift, { timeshift.value }, ::setTimeshift),
            toggle("vlcFallback", Section.PLAYBACK, R.string.settings_vlc_fallback, { vlcFallback.value }, ::setVlcFallback),
            toggle("audioPassthrough", Section.PLAYBACK, R.string.settings_audio_passthrough, { audioPassthrough.value }, ::setAudioPassthrough),
            toggle("matchFrameRate", Section.PLAYBACK, R.string.settings_match_frame_rate, { matchFrameRate.value }, ::setMatchFrameRate),
            choice("homeStyle", Section.APPEARANCE, R.string.settings_home_style, HomeStyle.entries, ::styleLabel, { homeLayout.value.style }) { setHomeLayout(homeLayout.value.copy(style = it)) },
            choice("startScreen", Section.APPEARANCE, R.string.settings_start_screen_title, StartScreen.entries, ::startLabel, { startScreen.value }, ::setStartScreen),
            Item(
                "preview", Section.APPEARANCE, R.string.settings_preview_title,
                PreviewDelay.entries.map { delay -> delay.name to { previewLabel(delay) } },
                { previewDelay.value.name }
            ) { name -> PreviewDelay.fromName(name)?.let(::setPreviewDelay) },
            toggle("previewSound", Section.APPEARANCE, R.string.settings_preview_sound, { previewSound.value }, ::setPreviewSound),
            choice("theme", Section.APPEARANCE, R.string.settings_background, AppThemeBackground.entries, { it.labelRes }, { themeBackground.value }, ::setThemeBackground),
            choice("accent", Section.APPEARANCE, R.string.settings_accent_color, AppAccentColor.entries, { it.labelRes }, { accentColor.value }, ::setAccentColor),
            choice("density", Section.APPEARANCE, R.string.settings_density_title, UiDensity.entries, { it.labelRes }, { uiDensity.value }, ::setUiDensity),
            choice("bouquet", Section.CHANNELS, R.string.settings_bouquet_title, BouquetPreference.entries, { it.labelRes }, { bouquet.value }, ::setBouquet),
            choice("categoryMode", Section.CHANNELS, R.string.settings_category_mode, CategoryMode.entries, { it.labelRes }, { categoryMode.value }, ::setCategoryMode),
            toggle("sportAlerts", Section.CHANNELS, R.string.settings_sport_alerts, { sportAlerts.value }, ::setSportAlerts),
            toggle("vodEnabled", Section.VOD, R.string.settings_vod_title, { vodEnabled.value }, ::setVodEnabled),
            choice("artworkPriority", Section.VOD, R.string.settings_artwork_priority, io.github.sim7b.tele.data.remote.ArtworkPriority.entries, {
                if (it == io.github.sim7b.tele.data.remote.ArtworkPriority.FANART_FIRST) R.string.settings_artwork_fanart_first else R.string.settings_artwork_tmdb_first
            }, { artworkPriority.value }, ::setArtworkPriority),
            toggle("tmdbOnly", Section.VOD, R.string.settings_vod_tmdb_only_title, { vodDisplay.value.tmdbOnly }) { setVodDisplay(vodDisplay.value.copy(tmdbOnly = it)) },
            toggle("theater", Section.VOD, R.string.settings_vod_theater_title, { !vodDisplay.value.hideTheater }) { setVodDisplay(vodDisplay.value.copy(hideTheater = !it)) },
            choice("posterSize", Section.VOD, R.string.settings_vod_poster_title, PosterSize.entries, ::posterLabel, { vodDisplay.value.posterSize }) { setVodDisplay(vodDisplay.value.copy(posterSize = it)) },
            choice("versionOrder", Section.VOD, R.string.settings_vod_version_order_title, VersionOrder.entries, ::orderLabel, { vodDisplay.value.versionOrder }) {
                setVodDisplay(vodDisplay.value.copy(versionOrder = it))
            },
            choice("audioPreference", Section.VOD, R.string.settings_vod_audio_preference_title, AudioPreference.entries, ::audioPreferenceLabel, { vodDisplay.value.audioPreference }) {
                setVodDisplay(vodDisplay.value.copy(audioPreference = it))
            },
            choice("ultraLight", Section.SYSTEM, R.string.settings_ultra_light, UltraLightMode.entries, ::ultraLabel, { ultraLight.value }, ::setUltraLight),
            choice("dns", Section.SYSTEM, R.string.settings_dns_title, DnsChoice.entries, ::dnsLabel, { dnsChoice.value }) { setDns(it) },
            Item("dnsUrl", Section.SYSTEM, R.string.settings_dns_custom_url, null, { dnsCustomUrl.value }, text = true) { setDns(DnsChoice.CUSTOM, it) }
        )
    }

    private fun previewLabel(delay: PreviewDelay): String = when (delay) {
        PreviewDelay.OFF -> text(R.string.preview_delay_off)
        PreviewDelay.IMMEDIATE -> text(R.string.preview_delay_immediate)
        else -> textWith(R.string.preview_delay_seconds, delay.seconds)
    }

    /** Every setting with its section, label, value and options, in the language of the TV. */
    fun toJson(): JSONObject {
        val shown = categories()
        val hidden = settings.hiddenGroups.value
        return JSONObject()
            .put("sections", JSONArray().apply {
                Section.entries.forEach { section ->
                    val sectionItems = items.filter { it.section == section }
                    put(JSONObject().put("id", section.name).put("label", text(section.labelRes)).put("items", JSONArray().apply {
                        sectionItems.forEach { item ->
                            put(JSONObject().put("id", item.id).put("label", text(item.labelRes)).put("value", item.get()).apply {
                                if (item.text) put("type", "text") else if (item.options == null) put("type", "toggle") else {
                                    put("type", "choice")
                                    put("options", JSONArray().apply { item.options.forEach { (value, label) -> put(JSONObject().put("value", value).put("label", label())) } })
                                }
                            })
                        }
                    }))
                }
            })
            // Categories of the channels: shown (true) or hidden
            .put("categories", JSONArray().apply {
                shown.take(MAX_CATEGORIES).forEach { put(JSONObject().put("name", it).put("shown", it !in hidden)) }
            })
    }

    /** Applies [value] to the setting [id]; false when there is no such setting. */
    fun set(id: String, value: String): Boolean {
        if (id.startsWith(CATEGORY_PREFIX)) {
            val name = id.removePrefix(CATEGORY_PREFIX)
            if (name !in categories()) return false
            settings.setGroupHidden(name, value != "true")
            return true
        }
        val item = items.firstOrNull { it.id == id } ?: return false
        if (item.options != null && item.options.none { it.first == value }) return false
        if (item.text) {
            if (value.length > MAX_TEXT) return false
        } else if (item.options == null && value != "true" && value != "false") {
            return false
        }
        item.set(value)
        return true
    }

    companion object {
        const val CATEGORY_PREFIX = "category:"
        private const val MAX_TEXT = 300

        fun dnsLabel(choice: DnsChoice) = when (choice) {
            DnsChoice.SYSTEM -> R.string.settings_dns_system
            DnsChoice.CLOUDFLARE -> R.string.settings_dns_cloudflare
            DnsChoice.GOOGLE -> R.string.settings_dns_google
            DnsChoice.QUAD9 -> R.string.settings_dns_quad9
            DnsChoice.CUSTOM -> R.string.settings_dns_custom
        }
        private const val MAX_CATEGORIES = 1000

        private fun bufferLabel(size: BufferSize) = when (size) {
            BufferSize.AUTO -> R.string.settings_buffer_auto
            BufferSize.SMALL -> R.string.settings_buffer_small
            BufferSize.NORMAL -> R.string.settings_buffer_normal
            BufferSize.LARGE -> R.string.settings_buffer_large
            BufferSize.MAXIMUM -> R.string.settings_buffer_maximum
        }

        private fun styleLabel(style: HomeStyle) = if (style == HomeStyle.CLASSIC) R.string.home_style_classic else R.string.home_style_immersive

        private fun startLabel(screen: StartScreen) = when (screen) {
            StartScreen.HOME -> R.string.settings_start_home
            StartScreen.LAST_CHANNEL -> R.string.settings_start_last_channel
            StartScreen.GUIDE -> R.string.settings_start_guide
            StartScreen.MOVIES -> R.string.settings_start_movies
            StartScreen.SERIES -> R.string.settings_start_series
            StartScreen.LAST_SECTION -> R.string.settings_start_last_section
        }

        private fun posterLabel(size: PosterSize) = when (size) {
            PosterSize.SMALL -> R.string.settings_vod_poster_small
            PosterSize.NORMAL -> R.string.settings_vod_poster_normal
            PosterSize.LARGE -> R.string.settings_vod_poster_large
        }

        private fun orderLabel(order: VersionOrder) = when (order) {
            VersionOrder.LANGUAGE_FIRST -> R.string.settings_vod_version_order_language
            VersionOrder.QUALITY_FIRST -> R.string.settings_vod_version_order_quality
            VersionOrder.AS_LISTED -> R.string.settings_vod_version_order_listed
        }

        private fun audioPreferenceLabel(preference: AudioPreference) =
            if (preference == AudioPreference.ORIGINAL) R.string.settings_vod_audio_preference_original else R.string.settings_vod_audio_preference_dubbed

        private fun ultraLabel(mode: UltraLightMode) = when (mode) {
            UltraLightMode.AUTO -> R.string.settings_ultra_light_auto
            UltraLightMode.ON -> R.string.settings_ultra_light_on
            UltraLightMode.OFF -> R.string.settings_ultra_light_off
        }
    }
}
