package io.github.sim7b.tele.data.storage

import io.github.sim7b.tele.BuildConfig
import androidx.core.content.edit
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import io.github.sim7b.tele.R
import io.github.sim7b.tele.data.remote.CachedGuide
import io.github.sim7b.tele.data.bouquet.BouquetPreference
import io.github.sim7b.tele.data.model.BufferSize
import io.github.sim7b.tele.data.model.SubtitleAppearance
import io.github.sim7b.tele.data.model.HomeStyle
import io.github.sim7b.tele.data.model.CategoryMode
import io.github.sim7b.tele.playback.AudioLeveling
import io.github.sim7b.tele.playback.PictureFormat
import io.github.sim7b.tele.data.model.Channel
import io.github.sim7b.tele.data.model.ChannelList
import io.github.sim7b.tele.data.model.ChannelLists
import io.github.sim7b.tele.data.model.PreviewDelay
import io.github.sim7b.tele.data.model.StartScreen
import io.github.sim7b.tele.data.model.HomeLayout
import io.github.sim7b.tele.data.sport.SportEvents
import io.github.sim7b.tele.data.trakt.TraktApp
import io.github.sim7b.tele.data.trakt.TraktSession
import io.github.sim7b.tele.data.vod.TmdbListsCache
import io.github.sim7b.tele.data.vod.VodCategories
import io.github.sim7b.tele.data.vod.VodDisplay
import io.github.sim7b.tele.data.vod.VodEntry
import io.github.sim7b.tele.data.vod.VodIndex
import io.github.sim7b.tele.data.vod.VodSelection
import io.github.sim7b.tele.data.model.QualityPreference
import io.github.sim7b.tele.data.model.SourceConfig
import io.github.sim7b.tele.data.model.StreamSource
import io.github.sim7b.tele.data.optStringOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** Interface density: factor applied to every dimension (dp/sp). */
enum class UiDensity(@param:StringRes val labelRes: Int, val scaleFactor: Float, @param:StringRes val descriptionRes: Int) {
    COMPACT(R.string.density_compact, 0.85f, R.string.density_compact_description),
    NORMAL(R.string.density_normal, 1.0f, R.string.density_normal_description),
    LARGE(R.string.density_large, 1.15f, R.string.density_large_description)
}

/** App background (background, surface and card colors). */
enum class AppThemeBackground(
    @param:StringRes val labelRes: Int,
    val backgroundColorHex: Long,
    val surfaceColorHex: Long,
    val surfaceCardColorHex: Long,
    val isLight: Boolean = false
) {
    ORIGINAL(R.string.theme_original, 0xFF0B0D12, 0xFF151821, 0xFF1F232D),
    OLED_BLACK(R.string.theme_oled_black, 0xFF000000, 0xFF0B0B0C, 0xFF161618),
    MIDNIGHT_BLUE(R.string.theme_midnight_blue, 0xFF0F172A, 0xFF1E293B, 0xFF334155),
    DARK_PURPLE(R.string.theme_dark_purple, 0xFF130D24, 0xFF1E1538, 0xFF2E2152),
    ANTHRACITE(R.string.theme_anthracite, 0xFF18181B, 0xFF27272A, 0xFF3F3F46),
    LIGHT(R.string.theme_light, 0xFFF8FAFC, 0xFFFFFFFF, 0xFFE2E8F0, isLight = true)
}

/** Accent color, reserved for indicators (progress, selection). */
enum class AppAccentColor(
    @param:StringRes val labelRes: Int,
    val colorHex: Long
) {
    CYAN(R.string.accent_cyan, 0xFF00E5FF),
    NEON_BLUE(R.string.accent_blue, 0xFF3B82F6),
    ELECTRIC_PURPLE(R.string.accent_purple, 0xFFA855F7),
    EMERALD(R.string.accent_emerald, 0xFF10B981),
    ROSE(R.string.accent_rose, 0xFFF43F5E),
    AMBER(R.string.accent_amber, 0xFFF59E0B)
}

/**
 * Persistent settings (SharedPreferences): channel sources, appearance, ordered favorites,
 * hidden channels and categories, streams selected per channel and channel cache of the active source.
 *
 * The keys and the preferences file name are kept as is so that existing installs keep their settings.
 */
class SettingsRepository(context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    // Sources, chosen streams and channel cache hold credentials: encrypted with a Keystore key
    private val secrets = secretsFactory()
    private val cacheDir: File = context.noBackupFilesDir
    // Single cache file of the versions with one active source, read once to start without a spinner
    private val legacyChannelCache = ChannelCache(File(cacheDir, CHANNEL_CACHE_FILE), secrets)

    /** Channel cache of one source (one file per source, several sources can be enabled). */
    private fun channelCache(configId: String) =
        ChannelCache(File(cacheDir, "channel_cache_${configId.filter { it.isLetterOrDigit() || it == '-' }}.jsonl"), secrets)

    private fun guideCache(configId: String) =
        GuideCache(File(cacheDir, "guide_cache_${configId.filter { it.isLetterOrDigit() || it == '-' }}.jsonl"))

    private fun vodCatalogCache(configId: String) =
        VodCatalogCache(File(cacheDir, "vod_catalog_${configId.filter { it.isLetterOrDigit() || it == '-' }}.jsonl"), secrets)

    /** Profiles of the TV: each has its own favorites, positions, my list and collections. */
    val profiles = ProfileStore(prefs)

    /** Movies and series state of a profile: the main one keeps the file of the versions without profiles. */
    private fun vodStateFile(profile: Profile): File =
        if (profile.isMain) File(cacheDir, VOD_STATE_FILE) else File(cacheDir, "vod_state_${profile.id}.json")

    /** Playback positions and "my list" of the movies and series module (load it off the main thread). */
    val vodStore = VodStore(vodStateFile(profiles.current.value))

    /** TMDB facts of the movies and series (countries, studios), indexed in the background. */
    val vodIndex = VodIndex(File(cacheDir, VOD_INDEX_FILE))

    /** TMDB lists (rankings, catalogs of the streaming services and genres) kept between two starts. */
    val tmdbLists = TmdbListsCache(File(cacheDir, "tmdb_lists"))

    /** Library, rows, sheets and posters of the movies and series, kept to show them at once. */
    val vodSnapshots = VodSnapshots(File(cacheDir, "vod_snapshots"), secrets)

    private val _configs = MutableStateFlow<List<SourceConfig>>(emptyList())
    val configs: StateFlow<List<SourceConfig>> = _configs.asStateFlow()

    // Enabled sources, in the order of the list: their channels are shown together
    private val _enabledConfigs = MutableStateFlow<List<SourceConfig>>(emptyList())
    val enabledConfigs: StateFlow<List<SourceConfig>> = _enabledConfigs.asStateFlow()

    // Categories renamed on the device (source group -> displayed name)
    private val _categoryNames = MutableStateFlow<Map<String, String>>(emptyMap())
    val categoryNames: StateFlow<Map<String, String>> = _categoryNames.asStateFlow()

    // Reference bouquet recognizing the channels (names, numbers, categories, grouped versions)
    private val _bouquet = MutableStateFlow(BouquetPreference.FRANCE)
    val bouquet: StateFlow<BouquetPreference> = _bouquet.asStateFlow()

    // Order of the categories chosen by the user (displayed names), the others follow
    private val _categoryOrder = MutableStateFlow<List<String>>(emptyList())
    val categoryOrder: StateFlow<List<String>> = _categoryOrder.asStateFlow()

    // Same category name in several enabled sources: merged or one per source
    private val _categoryMode = MutableStateFlow(CategoryMode.MERGE)
    val categoryMode: StateFlow<CategoryMode> = _categoryMode.asStateFlow()

    private val _uiDensity = MutableStateFlow<UiDensity>(UiDensity.NORMAL)
    val uiDensity: StateFlow<UiDensity> = _uiDensity.asStateFlow()

    private val _themeBackground = MutableStateFlow<AppThemeBackground>(AppThemeBackground.ORIGINAL)
    val themeBackground: StateFlow<AppThemeBackground> = _themeBackground.asStateFlow()

    private val _accentColor = MutableStateFlow<AppAccentColor>(AppAccentColor.CYAN)
    val accentColor: StateFlow<AppAccentColor> = _accentColor.asStateFlow()

    // Favorites in the order chosen by the user (reorderable on the home grid)
    private val _favoriteIds = MutableStateFlow<List<String>>(emptyList())
    val favoriteIds: StateFlow<List<String>> = _favoriteIds.asStateFlow()

    // Lists of channels made by the user, besides the favorites
    private val _channelLists = MutableStateFlow<List<ChannelList>>(emptyList())
    val channelLists: StateFlow<List<ChannelList>> = _channelLists.asStateFlow()

    private val _hiddenIds = MutableStateFlow<Set<String>>(emptySet())
    val hiddenIds: StateFlow<Set<String>> = _hiddenIds.asStateFlow()

    // Categories (source groups) hidden from the home screen, the channel panel and channel switching
    private val _hiddenGroups = MutableStateFlow<Set<String>>(emptySet())

    /** Code, locked categories and movies and series of the parental control. */
    val parental = ParentalControl(prefs).also { it.setForced(profiles.current.value.kids) }
    val hiddenGroups: StateFlow<Set<String>> = _hiddenGroups.asStateFlow()

    // Favorites migrated from the legacy storage (unordered set): to be sorted once by channel order.
    // Declared before init {} so that it is not reset after the preferences are loaded.
    private var legacyFavoritesUnordered = false

    // Qualities favored for the stream chosen automatically (Dispatcharr)
    private val _qualityPreference = MutableStateFlow(QualityPreference.SERVER_ORDER)
    val qualityPreference: StateFlow<QualityPreference> = _qualityPreference.asStateFlow()

    // Muted preview of the channel focused on the home screen, after this delay
    private val _startScreen = MutableStateFlow(StartScreen.HOME)
    val startScreen: StateFlow<StartScreen> = _startScreen.asStateFlow()
    private val _lastSection = MutableStateFlow<StartScreen?>(null)
    val lastSection: StateFlow<StartScreen?> = _lastSection.asStateFlow()

    private val _previewDelay = MutableStateFlow(PreviewDelay.DEFAULT)
    val previewDelay: StateFlow<PreviewDelay> = _previewDelay.asStateFlow()

    // Picture format of the player and audio language chosen in the playback options (kept across channels)
    private val _pictureFormat = MutableStateFlow(PictureFormat.FIT)
    val pictureFormat: StateFlow<PictureFormat> = _pictureFormat.asStateFlow()
    private val _audioLanguage = MutableStateFlow<String?>(null)
    val audioLanguage: StateFlow<String?> = _audioLanguage.asStateFlow()

    // Movies and series module (off by default) and the optional TMDB API key that completes its sheets
    private val _vodEnabled = MutableStateFlow(false)
    val vodEnabled: StateFlow<Boolean> = _vodEnabled.asStateFlow()

    // Screen switched to the frame rate of the video (50 Hz for the European channels, 24 Hz for movies)
    private val _ultraLight = MutableStateFlow(io.github.sim7b.tele.data.model.UltraLightMode.AUTO)
    /** Ultra light mode (see UltraLight): by itself on small devices, always, or never. */
    val ultraLight: StateFlow<io.github.sim7b.tele.data.model.UltraLightMode> = _ultraLight.asStateFlow()

    private val _sportAlerts = MutableStateFlow(true)
    /** The coming matches of the followed teams and competitions get a reminder by themselves. */
    val sportAlerts: StateFlow<Boolean> = _sportAlerts.asStateFlow()

    private val _matchFrameRate = MutableStateFlow(true)
    val matchFrameRate: StateFlow<Boolean> = _matchFrameRate.asStateFlow()
    // Same loudness from one channel to the next, or night mode
    private val _audioLeveling = MutableStateFlow(AudioLeveling.OFF)
    val audioLeveling: StateFlow<AudioLeveling> = _audioLeveling.asStateFlow()
    // Live TV kept on the device to pause it and go back in it
    private val _timeshift = MutableStateFlow(true)
    val timeshift: StateFlow<Boolean> = _timeshift.asStateFlow()
    // A stream the player cannot play opened in VLC by itself (when installed); off: on request only
    // DNS of the requests (see AppDns), and the https address of a custom DNS over HTTPS service
    private val _dnsChoice = MutableStateFlow(io.github.sim7b.tele.data.remote.DnsChoice.SYSTEM)
    val dnsChoice: StateFlow<io.github.sim7b.tele.data.remote.DnsChoice> = _dnsChoice.asStateFlow()
    private val _dnsCustomUrl = MutableStateFlow("")
    val dnsCustomUrl: StateFlow<String> = _dnsCustomUrl.asStateFlow()
    // Fanart.tv: the key of the TV (encrypted), and which provider of logos and backdrops comes first
    private val _fanartKey = MutableStateFlow("")
    val fanartKey: StateFlow<String> = _fanartKey.asStateFlow()
    private val _artworkPriority = MutableStateFlow(io.github.sim7b.tele.data.remote.ArtworkPriority.TMDB_FIRST)
    val artworkPriority: StateFlow<io.github.sim7b.tele.data.remote.ArtworkPriority> = _artworkPriority.asStateFlow()
    private val _previewSound = MutableStateFlow(false)
    val previewSound: StateFlow<Boolean> = _previewSound.asStateFlow()
    private val _vlcFallback = MutableStateFlow(false)
    val vlcFallback: StateFlow<Boolean> = _vlcFallback.asStateFlow()
    // Multichannel sound (Dolby, Atmos) sent as it is to the amplifier, or decoded by the device
    // Look of the subtitles in every player
    private val _subtitleAppearance = MutableStateFlow(SubtitleAppearance())
    val subtitleAppearance: StateFlow<SubtitleAppearance> = _subtitleAppearance.asStateFlow()

    private val _bufferSize = MutableStateFlow(BufferSize.NORMAL)
    val bufferSize: StateFlow<BufferSize> = _bufferSize.asStateFlow()

    private val _audioPassthrough = MutableStateFlow(true)
    val audioPassthrough: StateFlow<Boolean> = _audioPassthrough.asStateFlow()
    // Look of the live TV home (the usual one by default) and the rows of the immersive one
    private val _homeLayout = MutableStateFlow(HomeLayout())
    val homeLayout: StateFlow<HomeLayout> = _homeLayout.asStateFlow()
    // Trakt: the application of the user (client id and secret) and the access to the account, encrypted
    private val _traktApp = MutableStateFlow(TraktApp("", ""))
    val traktApp: StateFlow<TraktApp> = _traktApp.asStateFlow()
    private val _traktSession = MutableStateFlow<TraktSession?>(null)
    val traktSession: StateFlow<TraktSession?> = _traktSession.asStateFlow()
    // Simkl: the client ID of the user's application (simkl.com), then the access to the account (both encrypted)
    // The ID used: the user's own application when entered, else the one of Télé built into the release
    private val _simklClientId = MutableStateFlow(BuildConfig.SIMKL_CLIENT_ID)
    val simklClientId: StateFlow<String> = _simklClientId.asStateFlow()
    // The ID of the user's own application (empty: the built-in one)
    private val _simklOwnClientId = MutableStateFlow("")
    val simklOwnClientId: StateFlow<String> = _simklOwnClientId.asStateFlow()
    private val _simklSession = MutableStateFlow<io.github.sim7b.tele.data.simkl.SimklSession?>(null)
    val simklSession: StateFlow<io.github.sim7b.tele.data.simkl.SimklSession?> = _simklSession.asStateFlow()
    // Teams and competitions followed: their programs in the guide (home row, guide category)
    private val _followedSport = MutableStateFlow<List<String>>(emptyList())
    val followedSport: StateFlow<List<String>> = _followedSport.asStateFlow()
    private val _tmdbKey = MutableStateFlow("")
    val tmdbKey: StateFlow<String> = _tmdbKey.asStateFlow()
    private val _vodDisplay = MutableStateFlow(VodDisplay())
    val vodDisplay: StateFlow<VodDisplay> = _vodDisplay.asStateFlow()

    // Categories of movies and series loaded, by source (none yet: chosen at the first opening)
    private val _vodSelections = MutableStateFlow<Map<String, VodSelection>>(emptyMap())
    val vodSelections: StateFlow<Map<String, VodSelection>> = _vodSelections.asStateFlow()
    // OpenSubtitles API key (subtitles searched on request) and the languages searched, in order
    private val _openSubtitlesKey = MutableStateFlow("")
    val openSubtitlesKey: StateFlow<String> = _openSubtitlesKey.asStateFlow()
    private val _subtitleLanguages = MutableStateFlow(defaultSubtitleLanguages())
    val subtitleLanguages: StateFlow<List<String>> = _subtitleLanguages.asStateFlow()

    // Quick start guide already shown (or skipped): it only opens by itself on the first launch
    // The style of the app (immersive or classic) was chosen at the first launch
    private val _styleChosen = MutableStateFlow(true)
    val styleChosen: StateFlow<Boolean> = _styleChosen.asStateFlow()

    private val _guideSeen = MutableStateFlow(false)
    val guideSeen: StateFlow<Boolean> = _guideSeen.asStateFlow()

    // Stream selected manually per channel (absent = Dispatcharr automatic mode)
    private val _selectedStreams = MutableStateFlow<Map<String, StreamSource>>(emptyMap())
    val selectedStreams: StateFlow<Map<String, StreamSource>> = _selectedStreams.asStateFlow()

    init {
        loadConfigs()
        loadPreferences()
    }

    private fun loadConfigs() {
        val stored = prefs.getString(KEY_CONFIGS, null)
        val rawJson = readSecret(stored)
        val list = mutableListOf<SourceConfig>()

        if (!rawJson.isNullOrBlank()) {
            try {
                val array = JSONArray(rawJson)
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    list.add(SourceConfig.fromJson(obj))
                }
            } catch (e: Exception) {
                Log.w(TAG, "Unable to read the sources: ${e.javaClass.simpleName}")
            }
        }

        _configs.value = list
        _enabledConfigs.value = list.filter { it.isActive }
        // Sources saved in plain text by the previous versions: encrypted from now on
        if (stored != null && !secrets.isEncrypted(stored) && list.isNotEmpty()) persistConfigs(list)
    }

    /** Decrypted value of a secret preference; a plain value of the previous versions is returned as is. */
    private fun readSecret(stored: String?): String? = when {
        stored.isNullOrBlank() -> null
        !secrets.isEncrypted(stored) -> stored
        else -> try {
            secrets.decrypt(stored)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to decrypt a setting: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun loadPreferences() {
        _guideSeen.value = prefs.getBoolean(KEY_GUIDE_SEEN, false)
        // Installs from before this choice keep their style without being asked
        _styleChosen.value = prefs.getBoolean(KEY_STYLE_CHOSEN, prefs.contains(KEY_HOME_LAYOUT) || _guideSeen.value)
        _vodEnabled.value = prefs.getBoolean(KEY_VOD_ENABLED, false)
        _matchFrameRate.value = prefs.getBoolean(KEY_MATCH_FRAME_RATE, true)
        _sportAlerts.value = prefs.getBoolean(KEY_SPORT_ALERTS, true)
        _ultraLight.value = io.github.sim7b.tele.data.model.UltraLightMode.of(prefs.getString(KEY_ULTRA_LIGHT, null))
        _audioLeveling.value = AudioLeveling.entries.firstOrNull { it.name == prefs.getString(KEY_AUDIO_LEVELING, null) } ?: AudioLeveling.OFF
        _timeshift.value = prefs.getBoolean(KEY_TIMESHIFT, true)
        _vlcFallback.value = prefs.getBoolean(KEY_VLC_FALLBACK, false)
        _previewSound.value = prefs.getBoolean(KEY_PREVIEW_SOUND, false)
        _dnsChoice.value = io.github.sim7b.tele.data.remote.DnsChoice.entries.firstOrNull { it.name == prefs.getString(KEY_DNS, null) }
            ?: io.github.sim7b.tele.data.remote.DnsChoice.SYSTEM
        _dnsCustomUrl.value = prefs.getString(KEY_DNS_URL, null).orEmpty()
        io.github.sim7b.tele.data.remote.AppDns.use(_dnsChoice.value, _dnsCustomUrl.value)
        _audioPassthrough.value = prefs.getBoolean(KEY_AUDIO_PASSTHROUGH, true)
        _bufferSize.value = BufferSize.of(prefs.getString(KEY_BUFFER_SIZE, null))
        _subtitleAppearance.value = SubtitleAppearance.fromJson(prefs.getString(KEY_SUBTITLE_APPEARANCE, null))
        _homeLayout.value = prefs.getString(KEY_HOME_LAYOUT, null)?.let { saved ->
            try {
                HomeLayout.fromJson(JSONObject(saved))
            } catch (e: Exception) {
                null
            }
        } ?: HomeLayout()
        _followedSport.value = SportEvents.clean(prefs.getString(KEY_FOLLOWED_SPORT, null).orEmpty())
        readSecretJson(KEY_TRAKT_APP)?.let { _traktApp.value = TraktApp(it.optString("id"), it.optString("secret")) }
        _traktSession.value = readSecretJson(KEY_TRAKT_SESSION)?.let { TraktSession.fromJson(it) }
        readSecretJson(KEY_SIMKL)?.let { simkl ->
            _simklOwnClientId.value = simkl.optString("id")
            _simklClientId.value = _simklOwnClientId.value.ifBlank { BuildConfig.SIMKL_CLIENT_ID }
            // An access of the former PIN flow (AUTH V1) is dropped: the account is linked again with AUTH V2
            _simklSession.value = io.github.sim7b.tele.data.simkl.SimklSession.fromJson(simkl.optJSONObject("session"))
        }
        _vodSelections.value = VodCategories.fromJson(prefs.getString(KEY_VOD_SELECTIONS, null))
        _vodDisplay.value = prefs.getString(KEY_VOD_DISPLAY, null)?.let { saved ->
            try {
                VodDisplay.fromJson(JSONObject(saved))
            } catch (e: Exception) {
                null
            }
        } ?: VodDisplay()
        _tmdbKey.value = prefs.getString(KEY_TMDB_KEY, null)?.let { stored ->
            try {
                secrets.decrypt(stored)
            } catch (e: Exception) {
                Log.w(TAG, "Unable to read the TMDB key: ${e.javaClass.simpleName}")
                null
            }
        }.orEmpty()
        _fanartKey.value = prefs.getString(KEY_FANART_KEY, null)?.let { stored ->
            try {
                secrets.decrypt(stored)
            } catch (e: Exception) {
                Log.w(TAG, "Unable to read the Fanart.tv key: ${e.javaClass.simpleName}")
                null
            }
        }.orEmpty()
        _artworkPriority.value = io.github.sim7b.tele.data.remote.ArtworkPriority.entries.firstOrNull { it.name == prefs.getString(KEY_ARTWORK_PRIORITY, null) }
            ?: io.github.sim7b.tele.data.remote.ArtworkPriority.TMDB_FIRST
        io.github.sim7b.tele.data.remote.Fanart.personalKey = _fanartKey.value.ifBlank { null }
        io.github.sim7b.tele.data.remote.Fanart.priority = _artworkPriority.value
        _openSubtitlesKey.value = prefs.getString(KEY_OPENSUBTITLES_KEY, null)?.let { stored ->
            try {
                secrets.decrypt(stored)
            } catch (e: Exception) {
                Log.w(TAG, "Unable to read the OpenSubtitles key: ${e.javaClass.simpleName}")
                null
            }
        }.orEmpty()
        prefs.getString(KEY_SUBTITLE_LANGUAGES, null)?.let { saved ->
            // Saved empty: every language (the TV language and English only before any choice)
            _subtitleLanguages.value = languageList(saved)
        }
        // Previous versions: preview on (after 2 s) or off
        _startScreen.value = StartScreen.fromName(prefs.getString(KEY_START_SCREEN, null)) ?: StartScreen.HOME
        _lastSection.value = StartScreen.fromName(prefs.getString(KEY_LAST_SECTION, null))
        _previewDelay.value = PreviewDelay.fromName(prefs.getString(KEY_PREVIEW_DELAY, null))
            ?: if (prefs.getBoolean(KEY_CHANNEL_PREVIEW, true)) PreviewDelay.DEFAULT else PreviewDelay.OFF
        _pictureFormat.value = PictureFormat.entries.firstOrNull { it.name == prefs.getString(KEY_PICTURE_FORMAT, null) }
            ?: PictureFormat.FIT
        _audioLanguage.value = prefs.getString(KEY_AUDIO_LANGUAGE, null)
        _categoryNames.value = try {
            prefs.getString(KEY_CATEGORY_NAMES, null)?.let { raw ->
                val json = JSONObject(raw)
                json.keys().asSequence().associateWith { json.optString(it) }.filterValues { it.isNotBlank() }
            }.orEmpty()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read the category names: ${e.javaClass.simpleName}")
            emptyMap()
        }
        _bouquet.value = BouquetPreference.entries.firstOrNull { it.name == prefs.getString(KEY_BOUQUET, null) }
            ?: BouquetPreference.FRANCE
        _categoryOrder.value = try {
            prefs.getString(KEY_CATEGORY_ORDER, null)?.let { raw ->
                val array = JSONArray(raw)
                (0 until array.length()).mapNotNull { array.optString(it).takeIf { name -> name.isNotEmpty() } }
            }.orEmpty()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read the category order: ${e.javaClass.simpleName}")
            emptyList()
        }
        _categoryMode.value = CategoryMode.entries.firstOrNull { it.name == prefs.getString(KEY_CATEGORY_MODE, null) }
            ?: CategoryMode.MERGE
        _qualityPreference.value = prefs.getString(KEY_QUALITY_PREFERENCE, null)
            ?.let { saved -> QualityPreference.entries.firstOrNull { it.name == saved } }
            ?: QualityPreference.SERVER_ORDER
        val savedDensity = prefs.getString(KEY_UI_DENSITY, UiDensity.NORMAL.name)
        _uiDensity.value = try { UiDensity.valueOf(savedDensity ?: UiDensity.NORMAL.name) } catch (e: Exception) { UiDensity.NORMAL }

        val savedTheme = prefs.getString(KEY_THEME_BG, AppThemeBackground.ORIGINAL.name)
        _themeBackground.value = try { AppThemeBackground.valueOf(savedTheme ?: AppThemeBackground.ORIGINAL.name) } catch (e: Exception) { AppThemeBackground.ORIGINAL }

        val savedAccent = prefs.getString(KEY_ACCENT_COLOR, AppAccentColor.CYAN.name)
        _accentColor.value = try { AppAccentColor.valueOf(savedAccent ?: AppAccentColor.CYAN.name) } catch (e: Exception) { AppAccentColor.CYAN }

        _favoriteIds.value = loadFavoriteOrder()
        _channelLists.value = ChannelLists.fromJson(prefs.getString(KEY_CHANNEL_LISTS, null))
        _hiddenIds.value = prefs.getStringSet(KEY_HIDDEN, emptySet()) ?: emptySet()
        _hiddenGroups.value = prefs.getStringSet(KEY_HIDDEN_GROUPS, emptySet()) ?: emptySet()
        _selectedStreams.value = loadSelectedStreams()
        // Chosen streams saved in plain text by the previous versions (Xtream URLs embed the password)
        prefs.getString(KEY_SELECTED_STREAMS, null)
            ?.takeIf { it.isNotBlank() && !secrets.isEncrypted(it) }
            ?.let { prefs.edit().putString(KEY_SELECTED_STREAMS, secrets.encrypt(it)).apply() }
    }

    private fun loadSelectedStreams(): Map<String, StreamSource> {
        val stored = prefs.getString(KEY_SELECTED_STREAMS, null)
        val raw = readSecret(stored) ?: return emptyMap()
        return try {
            val root = JSONObject(raw)
            root.keys().asSequence().mapNotNull { channelId ->
                val obj = root.optJSONObject(channelId) ?: return@mapNotNull null
                val url = obj.optStringOrNull("url") ?: return@mapNotNull null
                channelId to StreamSource(
                    name = obj.optStringOrNull("name") ?: return@mapNotNull null,
                    url = url,
                    id = obj.optStringOrNull("id"),
                    provider = obj.optStringOrNull("provider")
                )
            }.toMap()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read the selected streams: ${e.javaClass.simpleName}")
            emptyMap()
        }
    }

    /** First name shown in the welcome message, saved per server to show it right away at startup. */
    fun getUserDisplayName(configId: String): String? =
        prefs.getString(KEY_USER_NAME_PREFIX + configId, null)?.takeIf { it.isNotBlank() }

    fun saveUserDisplayName(configId: String, name: String) {
        prefs.edit().putString(KEY_USER_NAME_PREFIX + configId, name).apply()
    }

    /** Saves the stream selected for a channel (null [stream] = back to automatic mode). */
    fun setSelectedStream(channelId: String, stream: StreamSource?) {
        val current = _selectedStreams.value.toMutableMap()
        if (stream == null) current.remove(channelId) else current[channelId] = stream

        val root = JSONObject()
        current.forEach { (id, s) ->
            root.put(id, JSONObject().apply {
                put("name", s.name)
                put("url", s.url)
                put("id", s.id)
                put("provider", s.provider)
            })
        }
        prefs.edit().putString(KEY_SELECTED_STREAMS, secrets.encrypt(root.toString())).apply()
        _selectedStreams.value = current
    }

    fun setUiDensity(density: UiDensity) {
        prefs.edit().putString(KEY_UI_DENSITY, density.name).apply()
        _uiDensity.value = density
    }

    fun setThemeBackground(theme: AppThemeBackground) {
        prefs.edit().putString(KEY_THEME_BG, theme.name).apply()
        _themeBackground.value = theme
    }

    fun setAccentColor(accent: AppAccentColor) {
        prefs.edit().putString(KEY_ACCENT_COLOR, accent.name).apply()
        _accentColor.value = accent
    }

    fun setQualityPreference(preference: QualityPreference) {
        prefs.edit().putString(KEY_QUALITY_PREFERENCE, preference.name).apply()
        _qualityPreference.value = preference
    }

    fun setPictureFormat(format: PictureFormat) {
        prefs.edit().putString(KEY_PICTURE_FORMAT, format.name).apply()
        _pictureFormat.value = format
    }

    fun setAudioLanguage(language: String?) {
        prefs.edit().putString(KEY_AUDIO_LANGUAGE, language).apply()
        _audioLanguage.value = language
    }

    /** Phones paired for the remote (hashes of their secrets only, see RemotePairing). */
    fun remotePhones(): String? = prefs.getString(KEY_REMOTE_PHONES, null)

    fun saveRemotePhones(json: String) = prefs.edit().putString(KEY_REMOTE_PHONES, json).apply()

    /** Port the remote of the phones was last served at (kept: the paired phones come back to it). */
    fun remotePort(): Int = prefs.getInt(KEY_REMOTE_PORT, 0)

    fun saveRemotePort(port: Int) = prefs.edit().putInt(KEY_REMOTE_PORT, port).apply()

    fun setStartScreen(screen: StartScreen) {
        prefs.edit().putString(KEY_START_SCREEN, screen.name).apply()
        _startScreen.value = screen
    }

    /** The section shown (home, guide, movies, series), for [StartScreen.LAST_SECTION]. */
    fun setLastSection(section: StartScreen) {
        if (_lastSection.value == section) return
        prefs.edit().putString(KEY_LAST_SECTION, section.name).apply()
        _lastSection.value = section
    }

    fun setPreviewDelay(delay: PreviewDelay) {
        prefs.edit().putString(KEY_PREVIEW_DELAY, delay.name).remove(KEY_CHANNEL_PREVIEW).apply()
        _previewDelay.value = delay
    }

    /** Categories of movies and series to load from source [configId]. */
    /** Time (server clock) to ask the changes of the catalog of the Télé API plugin from; 0 when unknown. */
    fun getVodCatalogUntil(configId: String): Double =
        prefs.getString(KEY_VOD_CATALOG_UNTIL_PREFIX + configId, null)?.toDoubleOrNull() ?: 0.0

    fun setVodCatalogUntil(configId: String, until: Double) {
        prefs.edit().putString(KEY_VOD_CATALOG_UNTIL_PREFIX + configId, until.toString()).apply()
    }

    /** Mark of the VOD groups the Dispatcharr server of [configId] served when its catalog was loaded. */
    fun getVodGroupsStamp(configId: String): String = prefs.getString(KEY_VOD_GROUPS_PREFIX + configId, null) ?: "all"

    fun setVodGroupsStamp(configId: String, stamp: String) {
        prefs.edit().putString(KEY_VOD_GROUPS_PREFIX + configId, stamp).apply()
    }

    fun setVodSelection(configId: String, selection: VodSelection) {
        val updated = _vodSelections.value + (configId to selection)
        prefs.edit().putString(KEY_VOD_SELECTIONS, VodCategories.toJson(updated)).apply()
        _vodSelections.value = updated
    }

    fun setVodDisplay(display: VodDisplay) {
        prefs.edit().putString(KEY_VOD_DISPLAY, display.toJson().toString()).apply()
        _vodDisplay.value = display
    }

    fun setUltraLight(mode: io.github.sim7b.tele.data.model.UltraLightMode) {
        prefs.edit { putString(KEY_ULTRA_LIGHT, mode.name) }
        _ultraLight.value = mode
    }

    fun setSportAlerts(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_SPORT_ALERTS, enabled) }
        _sportAlerts.value = enabled
    }

    fun setMatchFrameRate(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_MATCH_FRAME_RATE, enabled) }
        _matchFrameRate.value = enabled
    }

    fun setAudioLeveling(leveling: AudioLeveling) {
        prefs.edit { putString(KEY_AUDIO_LEVELING, leveling.name) }
        _audioLeveling.value = leveling
    }

    fun setSubtitleAppearance(appearance: SubtitleAppearance) {
        prefs.edit { putString(KEY_SUBTITLE_APPEARANCE, appearance.toJson()) }
        _subtitleAppearance.value = appearance
    }

    fun setBufferSize(size: BufferSize) {
        prefs.edit { putString(KEY_BUFFER_SIZE, size.name) }
        _bufferSize.value = size
    }

    fun setAudioPassthrough(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_AUDIO_PASSTHROUGH, enabled) }
        _audioPassthrough.value = enabled
    }

    fun setDns(choice: io.github.sim7b.tele.data.remote.DnsChoice, customUrl: String = _dnsCustomUrl.value) {
        val url = io.github.sim7b.tele.data.remote.AppDns.validCustomUrl(customUrl).orEmpty()
        // A custom service without a valid address: the system
        val chosen = if (choice == io.github.sim7b.tele.data.remote.DnsChoice.CUSTOM && url.isEmpty()) io.github.sim7b.tele.data.remote.DnsChoice.SYSTEM else choice
        prefs.edit { putString(KEY_DNS, chosen.name).putString(KEY_DNS_URL, url) }
        _dnsChoice.value = chosen
        _dnsCustomUrl.value = url
        io.github.sim7b.tele.data.remote.AppDns.use(chosen, url)
    }

    fun setPreviewSound(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_PREVIEW_SOUND, enabled) }
        _previewSound.value = enabled
    }

    fun setVlcFallback(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_VLC_FALLBACK, enabled) }
        _vlcFallback.value = enabled
    }

    fun setTimeshift(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_TIMESHIFT, enabled) }
        _timeshift.value = enabled
    }

    /**
     * The style chosen at the first launch: immersive, or classic, the light one for small devices (no channel
     * preview while browsing).
     */
    fun chooseStyle(style: HomeStyle) {
        setHomeLayout(_homeLayout.value.copy(style = style))
        if (style == HomeStyle.CLASSIC) setPreviewDelay(PreviewDelay.OFF)
        prefs.edit { putBoolean(KEY_STYLE_CHOSEN, true) }
        _styleChosen.value = true
    }

    fun setHomeLayout(layout: HomeLayout) {
        prefs.edit { putString(KEY_HOME_LAYOUT, layout.toJson().toString()) }
        _homeLayout.value = layout
    }

    /** The client ID of the user's own Simkl app (empty: the one of Télé); another one unlinks the account. */
    fun setSimklClientId(clientId: String) {
        val id = clientId.trim()
        if (id == _simklOwnClientId.value) return
        _simklOwnClientId.value = id
        _simklClientId.value = id.ifBlank { BuildConfig.SIMKL_CLIENT_ID }
        _simklSession.value = null
        saveSimkl()
        setSimklWatchlist(null)
    }

    fun setSimklSession(session: io.github.sim7b.tele.data.simkl.SimklSession?) {
        _simklSession.value = session
        saveSimkl()
        if (session == null) setSimklWatchlist(null)
    }

    private fun saveSimkl() = writeSecretJson(
        KEY_SIMKL,
        JSONObject().put("id", _simklOwnClientId.value).apply { _simklSession.value?.let { put("session", it.toJson()) } }
            .takeIf { _simklClientId.value.isNotEmpty() }
    )

    /** The Simkl watchlist kept on the TV with its activities snapshot (see Simkl.syncWatchlist); null: none yet. */
    fun simklWatchlist(): io.github.sim7b.tele.data.simkl.SimklWatchlist? =
        io.github.sim7b.tele.data.simkl.SimklWatchlist.fromJson(prefs.getString(KEY_SIMKL_WATCHLIST, null))

    fun setSimklWatchlist(watchlist: io.github.sim7b.tele.data.simkl.SimklWatchlist?) =
        prefs.edit { if (watchlist == null) remove(KEY_SIMKL_WATCHLIST) else putString(KEY_SIMKL_WATCHLIST, watchlist.toJson()) }

    /** Trakt client id or secret (null: unchanged); a new application unlinks the account. */
    fun setTraktApp(clientId: String? = null, clientSecret: String? = null) {
        val current = _traktApp.value
        val app = TraktApp(clientId?.trim() ?: current.clientId, clientSecret?.trim() ?: current.clientSecret)
        if (app == current) return
        writeSecretJson(KEY_TRAKT_APP, JSONObject().put("id", app.clientId).put("secret", app.clientSecret).takeIf { app.clientId.isNotEmpty() || app.clientSecret.isNotEmpty() })
        _traktApp.value = app
        setTraktSession(null)
    }

    fun setTraktSession(session: TraktSession?) {
        writeSecretJson(KEY_TRAKT_SESSION, session?.toJson())
        _traktSession.value = session
    }

    private fun readSecretJson(key: String): JSONObject? = prefs.getString(key, null)?.let { stored ->
        try {
            JSONObject(secrets.decrypt(stored))
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read a secret setting: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun writeSecretJson(key: String, value: JSONObject?) {
        prefs.edit { if (value == null) remove(key) else putString(key, secrets.encrypt(value.toString())) }
    }

    /** The followed topics of the catalog ("@id") and words typed. */
    fun setFollowedSport(entries: List<String>) = setFollowedSport(entries.joinToString("\n"))

    /** The followed teams and competitions, as typed (one per line or comma). */
    fun setFollowedSport(typed: String) {
        val cleaned = SportEvents.clean(typed)
        prefs.edit { putString(KEY_FOLLOWED_SPORT, cleaned.joinToString("\n")) }
        _followedSport.value = cleaned
    }

    fun setVodEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VOD_ENABLED, enabled).apply()
        _vodEnabled.value = enabled
    }

    /** TMDB API key, encrypted like the source credentials (blank: removed). */
    fun setTmdbKey(key: String) {
        val trimmed = key.trim()
        prefs.edit().apply {
            if (trimmed.isEmpty()) remove(KEY_TMDB_KEY) else putString(KEY_TMDB_KEY, secrets.encrypt(trimmed))
        }.apply()
        _tmdbKey.value = trimmed
    }

    /** OpenSubtitles API key, encrypted like the TMDB key (blank: removed). */
    fun setFanartKey(key: String) {
        val trimmed = key.trim()
        prefs.edit().apply {
            if (trimmed.isEmpty()) remove(KEY_FANART_KEY) else putString(KEY_FANART_KEY, secrets.encrypt(trimmed))
        }.apply()
        _fanartKey.value = trimmed
        io.github.sim7b.tele.data.remote.Fanart.personalKey = trimmed.ifBlank { null }
    }

    fun setArtworkPriority(priority: io.github.sim7b.tele.data.remote.ArtworkPriority) {
        prefs.edit { putString(KEY_ARTWORK_PRIORITY, priority.name) }
        _artworkPriority.value = priority
        io.github.sim7b.tele.data.remote.Fanart.priority = priority
    }

    fun setOpenSubtitlesKey(key: String) {
        val trimmed = key.trim()
        prefs.edit().apply {
            if (trimmed.isEmpty()) remove(KEY_OPENSUBTITLES_KEY) else putString(KEY_OPENSUBTITLES_KEY, secrets.encrypt(trimmed))
        }.apply()
        _openSubtitlesKey.value = trimmed
    }

    /** Languages searched on OpenSubtitles, in order of preference (ISO 639-1 codes; empty: every language). */
    fun setSubtitleLanguages(languages: List<String>) {
        val kept = languageList(languages.joinToString(","))
        prefs.edit().putString(KEY_SUBTITLE_LANGUAGES, kept.joinToString(",")).apply()
        _subtitleLanguages.value = kept
    }

    private fun languageList(saved: String): List<String> =
        saved.split(',').map { it.trim().lowercase(Locale.ROOT) }.filter { it.length in 2..3 && it.all { c -> c in 'a'..'z' } }.distinct()

    /** The language of the TV, then English. */
    private fun defaultSubtitleLanguages(): List<String> =
        listOf(Locale.getDefault().language.lowercase(Locale.ROOT), "en").filter { it.length in 2..3 }.distinct()

    fun setGuideSeen() {
        prefs.edit().putBoolean(KEY_GUIDE_SEEN, true).apply()
        _guideSeen.value = true
    }

    /** Favorites order; migrates the legacy unordered storage when it does not exist yet. */
    private fun loadFavoriteOrder(): List<String> {
        val raw = prefs.getString(favoriteKey(), null)
        if (raw == null) {
            if (!profiles.current.value.isMain) return emptyList()
            val legacy = prefs.getStringSet(KEY_FAVORITES, emptySet())?.toList() ?: emptyList()
            legacyFavoritesUnordered = legacy.isNotEmpty()
            return legacy
        }
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { array.optString(it).takeIf { id -> id.isNotBlank() } }.distinct()
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun persistFavorites(order: List<String>) {
        prefs.edit()
            .putString(favoriteKey(), JSONArray(order).toString())
            .remove(KEY_FAVORITES)
            .apply()
        _favoriteIds.value = order
    }

    /** Favorites of the profile in use: the main one keeps the key of the versions without profiles. */
    private fun favoriteKey(profile: Profile = profiles.current.value): String =
        if (profile.isMain) KEY_FAVORITE_ORDER else "${KEY_FAVORITE_ORDER}_${profile.id}"

    /**
     * Uses [profile] (its code already checked): its favorites and movies and series state, the parental locks
     * forced for a kids profile. To call off the main thread (the state file is read).
     */
    fun switchProfile(profile: Profile) {
        val selected = profiles.select(profile.id)
        parental.lock()
        parental.setForced(selected.kids)
        legacyFavoritesUnordered = false
        _favoriteIds.value = loadFavoriteOrder()
        vodStore.switchTo(vodStateFile(selected))
    }

    /** Removes a profile and its favorites and movies and series state; the main one is never removed. */
    fun removeProfile(profile: Profile) {
        val wasCurrent = profiles.current.value.id == profile.id
        if (!profiles.remove(profile.id)) return
        prefs.edit().remove(favoriteKey(profile)).apply()
        if (wasCurrent) switchProfile(profiles.current.value)
        vodStore.delete(vodStateFile(profile))
    }

    /** Sorts the migrated favorites once in channel order (as they were displayed before). */
    fun applyLegacyFavoriteOrder(channelOrder: List<String>) {
        if (!legacyFavoritesUnordered) return
        legacyFavoritesUnordered = false
        val rank = channelOrder.withIndex().associate { (index, id) -> id to index }
        persistFavorites(_favoriteIds.value.sortedBy { rank[it] ?: Int.MAX_VALUE })
    }

    private fun persistChannelLists(lists: List<ChannelList>) {
        if (lists == _channelLists.value) return
        prefs.edit().putString(KEY_CHANNEL_LISTS, ChannelLists.toJson(lists).toString()).apply()
        _channelLists.value = lists
    }

    /** New list of channels named [name], holding [channelId] when given. */
    fun createChannelList(name: String, channelId: String? = null) = persistChannelLists(ChannelLists.create(_channelLists.value, name, channelId))

    /** Adds the channel to list [listId], or removes it. */
    fun toggleInChannelList(listId: String, channelId: String) = persistChannelLists(ChannelLists.toggle(_channelLists.value, listId, channelId))

    fun renameChannelList(listId: String, name: String) = persistChannelLists(ChannelLists.rename(_channelLists.value, listId, name))

    fun deleteChannelList(listId: String) = persistChannelLists(ChannelLists.delete(_channelLists.value, listId))

    /** Favorites as synced from the other TVs of the user (Télé API plugin). */
    fun replaceFavorites(order: List<String>) {
        val cleaned = order.filter { it.isNotBlank() }.distinct()
        if (cleaned != _favoriteIds.value) persistFavorites(cleaned)
    }

    /** Appends the channel to the favorites, or removes it. */
    fun toggleFavoriteChannel(channelId: String) {
        val current = _favoriteIds.value
        persistFavorites(if (channelId in current) current - channelId else current + channelId)
    }

    /** Moves a favorite to position [toIndex] (clamped to the favorites list). */
    fun moveFavorite(channelId: String, toIndex: Int) {
        val current = _favoriteIds.value.toMutableList()
        val fromIndex = current.indexOf(channelId)
        if (fromIndex == -1) return
        val target = toIndex.coerceIn(0, current.lastIndex)
        if (target == fromIndex) return
        current.removeAt(fromIndex)
        current.add(target, channelId)
        persistFavorites(current)
    }

    /** Hides (or shows) several categories at once: a single write. */
    fun setGroupsHidden(groups: Collection<String>, hidden: Boolean) {
        val current = if (hidden) _hiddenGroups.value + groups else _hiddenGroups.value - groups.toSet()
        prefs.edit().putStringSet(KEY_HIDDEN_GROUPS, current).apply()
        _hiddenGroups.value = current
    }

    fun setGroupHidden(group: String, hidden: Boolean) {
        val current = if (hidden) _hiddenGroups.value + group else _hiddenGroups.value - group
        prefs.edit().putStringSet(KEY_HIDDEN_GROUPS, current).apply()
        _hiddenGroups.value = current
    }

    fun hideChannel(channelId: String) {
        val current = _hiddenIds.value.toMutableSet()
        current.add(channelId)
        prefs.edit().putStringSet(KEY_HIDDEN, current).apply()
        _hiddenIds.value = current
    }

    fun unhideChannel(channelId: String) {
        val current = _hiddenIds.value.toMutableSet()
        current.remove(channelId)
        prefs.edit().putStringSet(KEY_HIDDEN, current).apply()
        _hiddenIds.value = current
    }

    fun unhideAllChannels() {
        prefs.edit().putStringSet(KEY_HIDDEN, emptySet()).apply()
        _hiddenIds.value = emptySet()
    }

    /** Saves the channels and current programs of source [configId] (to call off the main thread). */
    fun saveCachedChannels(configId: String, channels: List<Channel>) {
        try {
            channelCache(configId).save(configId, channels)
            legacyChannelCache.clear()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to save the channel cache: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Cached channels of source [configId] (also from the single cache file of the previous versions),
     * to call off the main thread. Programs that ended since caching are dropped.
     */
    fun getCachedChannels(configId: String, now: Long = System.currentTimeMillis()): List<Channel> {
        // Cache of the previous versions, kept in the preferences: dropped, the next sync rebuilds it
        if (prefs.contains(KEY_CACHED_CHANNELS)) prefs.edit().remove(KEY_CACHED_CHANNELS).apply()
        return try {
            channelCache(configId).load(configId, now).ifEmpty { legacyChannelCache.load(configId, now) }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read the channel cache: ${e.javaClass.simpleName}")
            emptyList()
        }
    }

    /** Saves the XMLTV guide of source [configId] as matched to its channels (to call off the main thread). */
    fun saveCachedGuide(configId: String, guide: CachedGuide) {
        try {
            guideCache(configId).save(guide)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to save the guide cache: ${e.javaClass.simpleName}")
        }
    }

    /** Cached XMLTV guide of source [configId], without the programs ended before [keepFrom] (off the main thread). */
    fun getCachedGuide(configId: String, keepFrom: Long): CachedGuide? =
        try {
            guideCache(configId).load(keepFrom)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read the guide cache: ${e.javaClass.simpleName}")
            null
        }

    /** Forgets the movies and series catalog of [configId] (its categories changed; off the main thread). */
    fun clearVodCatalog(configId: String) = vodCatalogCache(configId).clear()

    /** Saves the movies and series of source [configId] (to call off the main thread). */
    fun saveVodCatalog(configId: String, savedAt: Long, entries: List<VodEntry>, fullAt: Long = savedAt) {
        try {
            vodCatalogCache(configId).save(configId, savedAt, entries, fullAt)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to save the movies and series catalog: ${e.javaClass.simpleName}")
        }
    }

    /** Movies and series of source [configId] as last loaded (to call off the main thread). */
    /** When the catalog of [configId] kept on the device was saved and fully loaded (its start read only). */
    fun getVodCatalogStamp(configId: String): Pair<Long, Long>? = vodCatalogCache(configId).stamp(configId)

    fun getVodCatalog(configId: String): CachedVodCatalog? =
        try {
            vodCatalogCache(configId).load(configId)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read the movies and series catalog: ${e.javaClass.simpleName}")
            null
        }

    private fun persistConfigs(list: List<SourceConfig>) {
        val array = JSONArray()
        list.forEach { array.put(it.toJson()) }
        prefs.edit().putString(KEY_CONFIGS, secrets.encrypt(array.toString())).apply()

        _configs.value = list
        _enabledConfigs.value = list.filter { it.isActive }
    }

    /** Adds a source (enabled, next to the others) or updates an existing one (its state is kept). */
    fun saveOrUpdateConfig(config: SourceConfig) {
        val current = _configs.value.toMutableList()
        val index = current.indexOfFirst { it.id == config.id }
        if (index != -1) {
            current[index] = config.copy(isActive = current[index].isActive)
        } else {
            current.add(config.copy(isActive = true))
        }
        persistConfigs(current)
    }

    /** Enables or disables a source: the channels of every enabled source are shown together. */
    fun setSourceEnabled(configId: String, enabled: Boolean) {
        persistConfigs(_configs.value.map { if (it.id == configId) it.copy(isActive = enabled) else it })
    }

    fun deleteConfig(configId: String) {
        persistConfigs(_configs.value.filterNot { it.id == configId })
        forgetSourceData(configId)
        channelCache(configId).clear()
        guideCache(configId).clear()
        vodCatalogCache(configId).clear()
        // Library, rows and sheets hold its files (and their addresses): built again without it
        vodSnapshots.clear()
    }

    /** Displayed name of the source groups [groups] ([name] blank: back to the source name). */
    fun renameCategory(groups: Set<String>, name: String?) {
        val newName = name?.trim()?.takeIf { it.isNotEmpty() }
        val current = _categoryNames.value.toMutableMap()
        groups.forEach { group -> if (newName == null || newName == group) current.remove(group) else current[group] = newName }
        prefs.edit().putString(KEY_CATEGORY_NAMES, JSONObject(current as Map<*, *>).toString()).apply()
        _categoryNames.value = current
    }

    /** A renamed (or regrouped) category stays hidden under its new displayed names. */
    fun replaceHiddenGroup(oldDisplay: String, newDisplays: Set<String>) {
        if (oldDisplay !in _hiddenGroups.value) return
        val current = _hiddenGroups.value - oldDisplay + newDisplays
        prefs.edit().putStringSet(KEY_HIDDEN_GROUPS, current).apply()
        _hiddenGroups.value = current
    }

    fun setBouquet(preference: BouquetPreference) {
        prefs.edit().putString(KEY_BOUQUET, preference.name).apply()
        _bouquet.value = preference
    }

    fun setCategoryOrder(order: List<String>) {
        prefs.edit().putString(KEY_CATEGORY_ORDER, JSONArray(order).toString()).apply()
        _categoryOrder.value = order
    }

    /** Moves source [configId] by [step] places in the list: the order of the sources is the order of their channels. */
    fun moveSource(configId: String, step: Int) {
        val list = _configs.value.toMutableList()
        val from = list.indexOfFirst { it.id == configId }
        if (from == -1) return
        val to = (from + step).coerceIn(0, list.lastIndex)
        if (to == from) return
        list.add(to, list.removeAt(from))
        persistConfigs(list)
    }

    fun setCategoryMode(mode: CategoryMode) {
        prefs.edit().putString(KEY_CATEGORY_MODE, mode.name).apply()
        _categoryMode.value = mode
    }

    /**
     * Whole configuration, credentials included, to send to another TV (encrypted by the transfer):
     * sources, favorites, hidden channels and categories, category names and order, chosen streams, settings, and
 * the movies and series state (positions, my list, collections).
     */
    fun exportSettings(): JSONObject = JSONObject().apply {
        put(EXPORT_VERSION_KEY, EXPORT_VERSION)
        put("sources", JSONArray().apply { _configs.value.forEach { put(it.toJson()) } })
        put("favorites", JSONArray(_favoriteIds.value))
        put("channelLists", ChannelLists.toJson(_channelLists.value))
        put("hiddenChannels", JSONArray(_hiddenIds.value.toList()))
        put("hiddenCategories", JSONArray(_hiddenGroups.value.toList()))
        put("categoryNames", JSONObject(_categoryNames.value as Map<*, *>))
        put("categoryOrder", JSONArray(_categoryOrder.value))
        put("categoryMode", _categoryMode.value.name)
        put("bouquet", _bouquet.value.name)
        put("quality", _qualityPreference.value.name)
        put("previewDelay", _previewDelay.value.name)
        // Read by the previous versions
        put("preview", _previewDelay.value != PreviewDelay.OFF)
        put("density", _uiDensity.value.name)
        put("theme", _themeBackground.value.name)
        put("accent", _accentColor.value.name)
        put("pictureFormat", _pictureFormat.value.name)
        _audioLanguage.value?.let { put("audioLanguage", it) }
        put("vodEnabled", _vodEnabled.value)
        put("matchFrameRate", _matchFrameRate.value)
        put("sportAlerts", _sportAlerts.value)
        put("ultraLight", _ultraLight.value.name)
        put("audioLeveling", _audioLeveling.value.name)
        put("timeshift", _timeshift.value)
        put("vlcFallback", _vlcFallback.value)
        put("previewSound", _previewSound.value)
        put("dns", _dnsChoice.value.name)
        put("dnsUrl", _dnsCustomUrl.value)
        put("audioPassthrough", _audioPassthrough.value)
        put("bufferSize", _bufferSize.value.name)
        put("subtitleAppearance", _subtitleAppearance.value.toJson())
        put("homeLayout", _homeLayout.value.toJson())
        put("followedSport", JSONArray(_followedSport.value))
        // The Trakt application, not the access to the account: linked again on the other TV
        _traktApp.value.takeIf { it.clientId.isNotEmpty() }?.let { put("traktApp", JSONObject().put("id", it.clientId).put("secret", it.clientSecret)) }
        put("vodDisplay", _vodDisplay.value.toJson())
        _tmdbKey.value.takeIf { it.isNotEmpty() }?.let { put("tmdbKey", it) }
        _openSubtitlesKey.value.takeIf { it.isNotEmpty() }?.let { put("openSubtitlesKey", it) }
        _fanartKey.value.takeIf { it.isNotEmpty() }?.let { put("fanartKey", it) }
        put("artworkPriority", _artworkPriority.value.name)
        put("subtitleLanguages", _subtitleLanguages.value.joinToString(","))
        put("selectedStreams", JSONObject().apply {
            _selectedStreams.value.forEach { (channelId, stream) ->
                put(channelId, JSONObject().put("name", stream.name).put("url", stream.url).put("id", stream.id).put("provider", stream.provider))
            }
        })
        // Movies and series: positions, my list, collections, languages chosen
        put("vod", vodStore.exportJson())
    }

    /**
     * Applies a configuration received from another TV: its sources are added (or replace those with the
     * same id), the other settings replace the local ones. Unknown or invalid values are ignored.
     */
    fun importSettings(json: JSONObject) {
        require(json.optInt(EXPORT_VERSION_KEY) == EXPORT_VERSION) { "Unsupported configuration version" }
        json.optJSONObject("vod")?.let { vodStore.importJson(it) }
        fun strings(name: String): List<String>? = json.optJSONArray(name)?.let { array ->
            (0 until array.length()).mapNotNull { array.optString(it).takeIf { value -> value.isNotEmpty() } }
        }
        fun <T : Enum<T>> enumValue(values: Array<T>, name: String): T? =
            json.optStringOrNull(name)?.let { saved -> values.firstOrNull { it.name == saved } }

        json.optJSONArray("sources")?.let { array ->
            val received = (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(SourceConfig::fromJson) }
            val merged = _configs.value.filterNot { local -> received.any { it.id == local.id } } + received
            persistConfigs(merged)
        }
        strings("favorites")?.let { persistFavorites(it) }
        json.optJSONArray("channelLists")?.let { persistChannelLists(ChannelLists.fromJson(it)) }
        strings("hiddenChannels")?.toSet()?.let {
            prefs.edit().putStringSet(KEY_HIDDEN, it).apply()
            _hiddenIds.value = it
        }
        strings("hiddenCategories")?.toSet()?.let {
            prefs.edit().putStringSet(KEY_HIDDEN_GROUPS, it).apply()
            _hiddenGroups.value = it
        }
        json.optJSONObject("categoryNames")?.let { names ->
            val map = names.keys().asSequence().associateWith { names.optString(it) }.filterValues { it.isNotBlank() }
            prefs.edit().putString(KEY_CATEGORY_NAMES, JSONObject(map as Map<*, *>).toString()).apply()
            _categoryNames.value = map
        }
        strings("categoryOrder")?.let { setCategoryOrder(it) }
        enumValue(CategoryMode.entries.toTypedArray(), "categoryMode")?.let { setCategoryMode(it) }
        enumValue(BouquetPreference.entries.toTypedArray(), "bouquet")?.let { setBouquet(it) }
        enumValue(QualityPreference.entries.toTypedArray(), "quality")?.let { setQualityPreference(it) }
        val previewDelay = PreviewDelay.fromName(json.optString("previewDelay", ""))
            ?: if (json.has("preview")) (if (json.optBoolean("preview", true)) PreviewDelay.DEFAULT else PreviewDelay.OFF) else null
        previewDelay?.let { setPreviewDelay(it) }
        enumValue(UiDensity.entries.toTypedArray(), "density")?.let { setUiDensity(it) }
        enumValue(AppThemeBackground.entries.toTypedArray(), "theme")?.let { setThemeBackground(it) }
        enumValue(AppAccentColor.entries.toTypedArray(), "accent")?.let { setAccentColor(it) }
        enumValue(PictureFormat.entries.toTypedArray(), "pictureFormat")?.let { setPictureFormat(it) }
        setAudioLanguage(json.optStringOrNull("audioLanguage"))
        if (json.has("vodEnabled")) setVodEnabled(json.optBoolean("vodEnabled", false))
        if (json.has("matchFrameRate")) setMatchFrameRate(json.optBoolean("matchFrameRate", true))
        if (json.has("sportAlerts")) setSportAlerts(json.optBoolean("sportAlerts", true))
        if (json.has("ultraLight")) setUltraLight(io.github.sim7b.tele.data.model.UltraLightMode.of(json.optString("ultraLight")))
        AudioLeveling.entries.firstOrNull { it.name == json.optString("audioLeveling") }?.let { setAudioLeveling(it) }
        if (json.has("timeshift")) setTimeshift(json.optBoolean("timeshift", true))
        if (json.has("vlcFallback")) setVlcFallback(json.optBoolean("vlcFallback", false))
        if (json.has("previewSound")) setPreviewSound(json.optBoolean("previewSound", false))
        io.github.sim7b.tele.data.remote.DnsChoice.entries.firstOrNull { it.name == json.optString("dns") }?.let { setDns(it, json.optString("dnsUrl")) }
        if (json.has("audioPassthrough")) setAudioPassthrough(json.optBoolean("audioPassthrough", true))
        if (json.has("bufferSize")) setBufferSize(BufferSize.of(json.optString("bufferSize")))
        if (json.has("subtitleAppearance")) setSubtitleAppearance(SubtitleAppearance.fromJson(json.optString("subtitleAppearance")))
        json.optJSONObject("homeLayout")?.let { setHomeLayout(HomeLayout.fromJson(it)) }
        strings("followedSport")?.let { setFollowedSport(it.joinToString("\n")) }
        json.optJSONObject("traktApp")?.let { setTraktApp(it.optString("id"), it.optString("secret")) }
        json.optJSONObject("vodDisplay")?.let { setVodDisplay(VodDisplay.fromJson(it)) }
        json.optStringOrNull("tmdbKey")?.let { setTmdbKey(it) }
        json.optStringOrNull("openSubtitlesKey")?.let { setOpenSubtitlesKey(it) }
        json.optStringOrNull("fanartKey")?.let { setFanartKey(it) }
        io.github.sim7b.tele.data.remote.ArtworkPriority.entries.firstOrNull { it.name == json.optString("artworkPriority") }?.let { setArtworkPriority(it) }
        // Empty: every language, sent as such
        if (json.has("subtitleLanguages")) setSubtitleLanguages(json.optString("subtitleLanguages").split(','))
        json.optJSONObject("selectedStreams")?.let { streams ->
            streams.keys().forEach { channelId ->
                val stream = streams.optJSONObject(channelId) ?: return@forEach
                val name = stream.optStringOrNull("name") ?: return@forEach
                val url = stream.optStringOrNull("url") ?: return@forEach
                setSelectedStream(channelId, StreamSource(name = name, url = url, id = stream.optStringOrNull("id"), provider = stream.optStringOrNull("provider")))
            }
        }
        // The guide was already seen on the other TV
        setGuideSeen()
    }

    /**
     * Clears what belongs to a deleted source: saved first name and, for Xtream / M3U, the favorites
     * and selected streams of its channels (ids prefixed by the source; Dispatcharr ones are UUIDs).
     */
    private fun forgetSourceData(configId: String) {
        prefs.edit().remove(KEY_USER_NAME_PREFIX + configId).remove(KEY_VOD_GROUPS_PREFIX + configId)
            .remove(KEY_VOD_CATALOG_UNTIL_PREFIX + configId).apply()
        if (configId in _vodSelections.value) {
            val kept = _vodSelections.value - configId
            prefs.edit().putString(KEY_VOD_SELECTIONS, VodCategories.toJson(kept)).apply()
            _vodSelections.value = kept
        }
        val prefixes = listOf("xt-${configId.take(8)}-", "m3u-${configId.take(8)}-")
        fun ownedBySource(channelId: String) = prefixes.any { channelId.startsWith(it) }

        _favoriteIds.value.filter(::ownedBySource).takeIf { it.isNotEmpty() }?.let { owned ->
            persistFavorites(_favoriteIds.value - owned.toSet())
        }
        _selectedStreams.value.keys.filter(::ownedBySource).forEach { setSelectedStream(it, null) }
        persistChannelLists(ChannelLists.without(_channelLists.value, ::ownedBySource))
    }

    companion object {
        /** Encryption of the stored credentials; replaced in the JVM tests, which have no Android Keystore. */
        @VisibleForTesting
        internal var secretsFactory: () -> SecretBox = { SecretBox.androidKeystore() }

        private const val TAG = "Settings"
        private const val EXPORT_VERSION_KEY = "teleConfig"
        private const val EXPORT_VERSION = 1
        private const val PREFS_NAME = "iptv_dispatcharr_prefs"
        private const val KEY_CONFIGS = "dispatcharr_configs_list"
        private const val KEY_UI_DENSITY = "iptv_ui_density"
        private const val KEY_THEME_BG = "iptv_theme_bg"
        private const val KEY_ACCENT_COLOR = "iptv_accent_color"
        private const val KEY_FAVORITES = "iptv_favorite_ids"
        private const val KEY_CHANNEL_LISTS = "channel_lists"
        private const val KEY_FAVORITE_ORDER = "iptv_favorite_order"
        private const val KEY_HIDDEN_GROUPS = "iptv_hidden_groups"
        private const val KEY_HIDDEN = "iptv_hidden_ids"
        private const val KEY_CACHED_CHANNELS = "iptv_cached_channels_json"
        private const val KEY_SELECTED_STREAMS = "iptv_selected_streams"
        private const val KEY_USER_NAME_PREFIX = "iptv_user_name_"
        private const val KEY_GUIDE_SEEN = "guide_seen"
        private const val KEY_CHANNEL_PREVIEW = "home_channel_preview"
        private const val KEY_PREVIEW_DELAY = "home_preview_delay"
        private const val KEY_START_SCREEN = "start_screen"
        private const val KEY_REMOTE_PHONES = "remote_phones"
        private const val KEY_REMOTE_PORT = "remote_port"
        private const val KEY_LAST_SECTION = "last_section"
        private const val KEY_VOD_ENABLED = "vod_enabled"
        private const val KEY_MATCH_FRAME_RATE = "match_frame_rate"
        private const val KEY_SPORT_ALERTS = "sport_alerts"
        private const val KEY_ULTRA_LIGHT = "ultra_light"
        private const val KEY_AUDIO_LEVELING = "audio_leveling"
        private const val KEY_TIMESHIFT = "timeshift"
        private const val KEY_VLC_FALLBACK = "vlc_fallback"
        private const val KEY_PREVIEW_SOUND = "preview_sound"
        private const val KEY_DNS = "dns_choice"
        private const val KEY_DNS_URL = "dns_custom_url"
        private const val KEY_AUDIO_PASSTHROUGH = "audio_passthrough"
        private const val KEY_HOME_LAYOUT = "home_layout"
        private const val KEY_BUFFER_SIZE = "buffer_size"
        private const val KEY_SUBTITLE_APPEARANCE = "subtitle_appearance"
        private const val KEY_STYLE_CHOSEN = "style_chosen"
        private const val KEY_FOLLOWED_SPORT = "followed_sport"
        private const val KEY_TRAKT_APP = "trakt_app"
        private const val KEY_TRAKT_SESSION = "trakt_session"
        private const val KEY_SIMKL = "simkl"
        private const val KEY_SIMKL_WATCHLIST = "simkl_watchlist"
        private const val KEY_VOD_DISPLAY = "vod_display"
        private const val KEY_VOD_SELECTIONS = "vod_selections"
        private const val KEY_VOD_GROUPS_PREFIX = "vod_groups_"
        private const val KEY_VOD_CATALOG_UNTIL_PREFIX = "vod_catalog_until_"
        private const val VOD_STATE_FILE = "vod_state.json"
        private const val VOD_INDEX_FILE = "vod_tmdb_index.jsonl"
        private const val KEY_TMDB_KEY = "vod_tmdb_key"
        private const val KEY_OPENSUBTITLES_KEY = "opensubtitles_key"
        private const val KEY_FANART_KEY = "fanart_key"
        private const val KEY_ARTWORK_PRIORITY = "artwork_priority"
        private const val KEY_SUBTITLE_LANGUAGES = "subtitle_languages"
        private const val KEY_PICTURE_FORMAT = "picture_format"
        private const val KEY_AUDIO_LANGUAGE = "audio_language"
        private const val KEY_QUALITY_PREFERENCE = "stream_quality_preference"
        private const val KEY_CATEGORY_NAMES = "category_names"
        private const val KEY_CATEGORY_MODE = "category_mode"
        private const val KEY_CATEGORY_ORDER = "category_order"
        private const val KEY_BOUQUET = "reference_bouquet"
        private const val CHANNEL_CACHE_FILE = "channel_cache.jsonl"
    }
}
