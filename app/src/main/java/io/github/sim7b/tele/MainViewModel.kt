package io.github.sim7b.tele

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.sim7b.tele.data.UiText
import io.github.sim7b.tele.data.storage.Profile
import io.github.sim7b.tele.data.model.StreamQuality
import io.github.sim7b.tele.data.model.QualityCap
import io.github.sim7b.tele.data.storage.Reminders
import io.github.sim7b.tele.data.sync.TvSync
import io.github.sim7b.tele.data.bouquet.Bouquet
import io.github.sim7b.tele.data.bouquet.BouquetPreference
import io.github.sim7b.tele.data.bouquet.ChannelGrouping
import io.github.sim7b.tele.data.bouquet.ChannelNames
import io.github.sim7b.tele.data.epg.Catchup
import io.github.sim7b.tele.data.epg.EpgResolver
import io.github.sim7b.tele.data.failure
import io.github.sim7b.tele.data.model.CategoryMode
import io.github.sim7b.tele.data.model.GuideScope
import io.github.sim7b.tele.data.model.Categories
import io.github.sim7b.tele.data.model.Channel
import io.github.sim7b.tele.data.model.DispatcharrEpgChannel
import io.github.sim7b.tele.data.model.GuideProgram
import io.github.sim7b.tele.data.model.ChannelListView
import io.github.sim7b.tele.data.model.ChannelLists
import io.github.sim7b.tele.data.model.HomeLists
import io.github.sim7b.tele.data.model.ProgramArtwork
import io.github.sim7b.tele.data.model.SourceConfig
import io.github.sim7b.tele.data.model.SourceType
import io.github.sim7b.tele.data.model.StreamSlots
import io.github.sim7b.tele.data.model.StreamSource
import io.github.sim7b.tele.data.remote.DispatcharrClient
import io.github.sim7b.tele.data.remote.CachedGuide
import io.github.sim7b.tele.data.remote.ChannelGuide
import io.github.sim7b.tele.data.remote.GuideLoader
import io.github.sim7b.tele.data.remote.HttpClients
import io.github.sim7b.tele.data.remote.M3uClient
import io.github.sim7b.tele.data.remote.XtreamClient
import io.github.sim7b.tele.data.storage.SettingsRepository
import io.github.sim7b.tele.data.storage.GuideStore
import io.github.sim7b.tele.data.subtitles.SubtitleCache
import io.github.sim7b.tele.data.subtitles.SubtitleRepository
import io.github.sim7b.tele.data.vod.VodRepository
import io.github.sim7b.tele.data.toUiText
import io.github.sim7b.tele.playback.TvPlayerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.text.Collator
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Main app state: loads channels and guide from every enabled source (Dispatcharr, Xtream Codes, M3U),
 * shown together in the order of the source list, refreshes the current program every 30 s, keeps the
 * selected streams and a local cache per source for an immediate display at startup.
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {

    val configRepository = SettingsRepository(application)
    // Movies and series module: loaded when its screen opens (off by default)
    val vod = VodRepository(configRepository, viewModelScope)
    // Subtitles from OpenSubtitles, on request, kept on the device by movie or episode
    val subtitles = SubtitleRepository(configRepository, SubtitleCache(java.io.File(application.filesDir, "subtitles"))) {
        vod.subtitleServer()
    }
    // Reminders of programs and recent channels of the guide
    val guideStore = GuideStore(application)
    // Connection test from a source form (each loaded Dispatcharr source has its own client)
    private val testClient = DispatcharrClient()

    // Cached channels are read off the main thread at startup (see showCachedChannels)
    private val _channels = MutableStateFlow<List<Channel>>(emptyList())
    val channels: StateFlow<List<Channel>> = _channels.asStateFlow()

    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _loadError = MutableStateFlow<UiText?>(null)
    val loadError: StateFlow<UiText?> = _loadError.asStateFlow()

    // Account first name (welcome message), known at startup when it was saved
    private val _userName = MutableStateFlow(savedUserName(configRepository.enabledConfigs.value))
    val userName: StateFlow<String?> = _userName.asStateFlow()

    // True once the first sync is over (channels, guide and artwork), even when it failed
    private val _initialSyncDone = MutableStateFlow(false)
    val initialSyncDone: StateFlow<Boolean> = _initialSyncDone.asStateFlow()

    // Free / total playback slots of the Dispatcharr provider accounts, all servers together (null: not shown)
    private val _streamSlots = MutableStateFlow<StreamSlots?>(null)
    val streamSlots: StateFlow<StreamSlots?> = _streamSlots.asStateFlow()
    // Messages of the Dispatcharr admins for the TVs (Télé API plugin), read again every few minutes. Declared
    // before the init block: its first sync refreshes them
    private val _serverMessage = MutableStateFlow<String?>(null)
    val serverMessage: StateFlow<String?> = _serverMessage.asStateFlow()
    private var serverMessageAt = 0L
    // Sync between the TVs of the user (Télé API plugin): one at a time, every few minutes. Declared before the
    // init block too
    private val tvSyncLock = Mutex()
    private var tvSyncAt = 0L
    private var slotsJob: Job? = null

    /** One enabled source with its client, channels and guide. Read and written on the main thread. */
    private class LoadedSource(val config: SourceConfig) {
        val dispatcharr: DispatcharrClient? = config.takeIf { it.type == SourceType.DISPATCHARR }?.let { DispatcharrClient(it) }
        var channels: List<Channel> = emptyList()
        var programs: Map<String, List<GuideProgram>> = emptyMap()
        // XMLTV guides of an Xtream / M3U source, kept for the periodic guide reload
        var guideUrls: List<String> = emptyList()
        // Their guide as last downloaded: shown at startup, then only downloaded again when it changed
        var guideCache: CachedGuide? = null
        var error: UiText? = null
        var job: Job? = null
        // Channels not received yet (spinner); done = first load over, guide included, even when it failed
        var loading = false
        var done = false
    }

    private var sources: List<LoadedSource> = emptyList()

    // Displayed channels: names, numbers and categories of the reference bouquet, versions of a same channel
    // grouped, categories cleaned, renamed and merged / separated (see ChannelGrouping and Categories)
    private val _displayChannels = MutableStateFlow<List<Channel>>(emptyList())
    val displayChannels: StateFlow<List<Channel>> = _displayChannels.asStateFlow()

    /** Lists of the screens (visible channels, favorites, category counts), built off the main thread. */
    val homeLists: StateFlow<HomeLists> = combine(
        _displayChannels,
        configRepository.hiddenIds,
        combine(configRepository.hiddenGroups, configRepository.parental.hiddenGroupsFlow()) { hidden, locked -> hidden to locked },
        configRepository.favoriteIds,
        configRepository.categoryOrder
    ) { display, hiddenIds, (hiddenGroups, lockedGroups), favoriteIds, categoryOrder ->
        withContext(Dispatchers.Default) { HomeLists.build(display, hiddenIds, hiddenGroups, favoriteIds, categoryOrder, lockedGroups) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, HomeLists.EMPTY)
    // Lists of channels made by the user, with their channels (among the ones not hidden)
    val channelLists: StateFlow<List<ChannelListView>> = combine(homeLists, configRepository.channelLists) { lists, saved ->
        withContext(Dispatchers.Default) { ChannelLists.resolve(saved, lists.unhidden) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    // Same channels before the renames: the categories a rename applies to
    @Volatile
    private var groupedChannels: List<Channel> = emptyList()
    private val channelNames = ChannelNames(ChannelNames.homeTokens(Locale.getDefault()))
    // Reference bouquets already built (their names are cached): switching back and forth stays instant
    private val bouquets = ConcurrentHashMap<BouquetPreference, Bouquet>()

    // Names of the loaded channels that the reference bouquet does not know (empty without bouquet)
    private val _unmatchedChannels = MutableStateFlow<List<String>>(emptyList())
    val unmatchedChannels: StateFlow<List<String>> = _unmatchedChannels.asStateFlow()

    private class DisplayInput(
        val channels: List<Channel>,
        val renames: Map<String, String>,
        val mode: CategoryMode,
        val bouquet: BouquetPreference,
        val configs: List<SourceConfig>,
        val favoriteIds: List<String>
    ) {
        fun sameSettings(other: DisplayInput) = renames == other.renames && mode == other.mode &&
            bouquet == other.bouquet && configs == other.configs && favoriteIds == other.favoriteIds
    }

    // Last displayed channels with what they were built from (only used by the display pipeline, in sequence)
    private class DisplayMemo(val structure: List<Channel>, val input: DisplayInput, val display: List<Channel>)
    @Volatile
    private var displayMemo: DisplayMemo? = null

    // EPG programs of every source by channel id (ids are unique across sources), sorted by start time:
    // moves the current program forward, and shows the coming ones in the channel panel and the guide grid
    private val _schedules = MutableStateFlow<Map<String, List<GuideProgram>>>(emptyMap())
    val schedules: StateFlow<Map<String, List<GuideProgram>>> = _schedules.asStateFlow()
    // Only the latest publication is applied (several sources may finish at the same time)
    private var publishGeneration = 0

    // Streams of the Dispatcharr channels recently opened (source/server id -> time, streams).
    // Declared before init {}: the first source sync runs while the ViewModel is being built.
    private val streamsCache = ConcurrentHashMap<String, Pair<Long, List<StreamSource>>>()

    init {
        viewModelScope.launch(Dispatchers.IO) { configRepository.vodStore.load() }
        // The phones paired for the remote are served while the app runs
        viewModelScope.launch(Dispatchers.IO) { io.github.sim7b.tele.data.remotecontrol.RemoteControl.init(application, configRepository) }
        viewModelScope.launch {
            configRepository.enabledConfigs.collect { configs -> syncSources(configs) }
        }
        viewModelScope.launch {
            val settings = combine(configRepository.enabledConfigs, configRepository.favoriteIds) { configs, favorites -> configs to favorites }
            combine(
                _channels, configRepository.categoryNames, configRepository.categoryMode, configRepository.bouquet, settings
            ) { channels, renames, mode, bouquet, (configs, favorites) ->
                DisplayInput(channels, renames, mode, bouquet, configs, favorites)
            }.collectLatest { input ->
                _displayChannels.value = withContext(Dispatchers.Default) { buildDisplay(input) }
            }
        }
        // A category shown again: its guide is loaded (the ones of the hidden categories are not)
        viewModelScope.launch {
            configRepository.hiddenGroups.drop(1).collectLatest {
                delay(GUIDE_SCOPE_DELAY_MS)
                sources.forEach { reloadGuide(it) }
            }
        }
        viewModelScope.launch {
            var ticks = 0
            while (isActive) {
                delay(EPG_TICK_MS)
                refreshCurrentPrograms()
                refreshStreamSlots()
                ticks++
                // The guide only covers a limited window (the TV may stay on for days): reload it periodically
                if (ticks % GUIDE_RELOAD_TICKS == 0) {
                    sources.forEach { reloadGuide(it) }
                } else if (ticks % ARTWORK_REFRESH_TICKS == 0) {
                    // Artwork only covers the next hours: renew it regularly
                    sources.filter { it.dispatcharr != null }.forEach { refreshArtwork(it) }
                }
            }
        }
    }

    /**
     * Reloads the Dispatcharr playback slots (cheap request), added up over the enabled servers. Called every
     * 30 s and when the home screen is shown again, since leaving the player frees a slot.
     */
    private fun refreshServerMessage(clients: List<DispatcharrClient>) {
        val now = SystemClock.elapsedRealtime()
        if (serverMessageAt != 0L && now - serverMessageAt < SERVER_MESSAGE_EVERY_MS) return
        serverMessageAt = now
        viewModelScope.launch {
            _serverMessage.value = clients.map { async { it.getServerMessage() } }.awaitAll().filterNotNull()
                .distinct().joinToString("\n").ifEmpty { null }
        }
    }

    /**
     * Sync of the favorites, VOD positions, my list, collections and reminders with the other TVs of the user,
     * through the first Dispatcharr source (when its server has the Télé API plugin). [force]: now, else at
     * most every [TV_SYNC_EVERY_MS].
     */
    private fun syncTvs(force: Boolean = false) {
        val source = sources.firstOrNull { it.dispatcharr != null } ?: return
        val client = source.dispatcharr ?: return
        val now = SystemClock.elapsedRealtime()
        if (!force && tvSyncAt != 0L && now - tvSyncAt < TV_SYNC_EVERY_MS) return
        tvSyncAt = now
        viewModelScope.launch {
            if (!tvSyncLock.tryLock()) return@launch
            try {
                runTvSync(source.config.id, client, configRepository.profiles.current.value)
            } finally {
                tvSyncLock.unlock()
            }
        }
    }

    /** Items of the profile in use; the reminders are of the TV, synced with its main profile only. */
    private fun localSyncItems(withReminders: Boolean): Map<String, Map<String, TvSync.Local>> {
        val vod = configRepository.vodStore
        return buildMap {
            put(TvSync.FAVORITES, TvSync.favorites(configRepository.favoriteIds.value))
            put(TvSync.VOD_PROGRESS, TvSync.progress(vod.progress.value))
            put(TvSync.MY_LIST, TvSync.myList(vod.myList.value))
            put(TvSync.COLLECTIONS, TvSync.collections(vod.collections.value))
            if (withReminders) put(TvSync.REMINDERS, TvSync.reminders(guideStore.reminders.value))
        }
    }

    /**
     * Sync of [profile]: the main one with its former items on the server, another one with the items of the
     * profiles of the same name on the other TVs ([TvSync.profileKey]). Nothing is applied when the profile changed
     * meanwhile.
     */
    private suspend fun runTvSync(sourceId: String, client: DispatcharrClient, profile: Profile) {
        val profileKey = if (profile.isMain) null else TvSync.profileKey(profile.name) ?: return
        val app = getApplication<Application>()
        val prefs = app.getSharedPreferences(TV_SYNC_PREFS, Context.MODE_PRIVATE)
        val key = if (profileKey == null) "synced_$sourceId" else "synced_${sourceId}_${profile.id}_$profileKey"
        val synced = withContext(Dispatchers.IO) { TvSync.fromJson(prefs.getString(key, null)) }
        val sent = localSyncItems(withReminders = profile.isMain)
        val answer = client.syncTvs(TvSync.changes(sent, synced, System.currentTimeMillis()), profileKey) ?: return
        if (configRepository.profiles.current.value.id != profile.id) return
        val (kept, remembered) = withContext(Dispatchers.Default) {
            TvSync.resolve(TvSync.items(answer), sent, localSyncItems(withReminders = profile.isMain))
        }
        configRepository.replaceFavorites(TvSync.favoriteOrder(kept[TvSync.FAVORITES].orEmpty()))
        withContext(Dispatchers.IO) {
            configRepository.vodStore.replaceSynced(
                TvSync.progressOf(kept[TvSync.VOD_PROGRESS].orEmpty()),
                TvSync.myListOrder(kept[TvSync.MY_LIST].orEmpty()),
                TvSync.collectionsOf(kept[TvSync.COLLECTIONS].orEmpty())
            )
            prefs.edit().putString(key, TvSync.toJson(remembered)).apply()
        }
        if (profile.isMain) {
            guideStore.replaceReminders(Reminders.pending(TvSync.remindersOf(kept[TvSync.REMINDERS].orEmpty()), System.currentTimeMillis()))
        }
    }

    /** Uses [profile] (its code already checked): its favorites and movies and series come in place. */
    fun switchProfile(profile: Profile) {
        viewModelScope.launch(Dispatchers.IO) {
            configRepository.switchProfile(profile)
            // Its items on the other TVs at once
            withContext(Dispatchers.Main) { syncTvs(force = true) }
        }
    }

    /** Removes [profile] and its data (the main one is kept). */
    fun removeProfile(profile: Profile) {
        viewModelScope.launch(Dispatchers.IO) { configRepository.removeProfile(profile) }
    }

    fun refreshStreamSlots() {
        val clients = sources.mapNotNull { it.dispatcharr }
        if (clients.isEmpty()) {
            _streamSlots.value = null
            _serverMessage.value = null
            return
        }
        refreshServerMessage(clients)
        syncTvs()
        if (slotsJob?.isActive == true) return
        slotsJob = viewModelScope.launch {
            val slots = clients.map { async { it.getStreamSlots() } }.awaitAll().filterNotNull()
            _streamSlots.value = slots.takeIf { it.isNotEmpty() }?.let { all ->
                StreamSlots(used = all.sumOf { it.used }, total = all.sumOf { it.total })
            }
        }
    }

    /** The Dispatcharr source that passes playback between the TVs of the user (Télé API plugin), when there is one. */
    private suspend fun handoffClient(): DispatcharrClient? = sources.mapNotNull { it.dispatcharr }.firstOrNull { it.hasHandoff() }

    /** Tells the other TVs what this one ([name]) plays now ([item]), or nothing (null). */
    fun reportPlaying(name: String?, item: io.github.sim7b.tele.data.remote.HandoffItem?) {
        viewModelScope.launch { handoffClient()?.reportPlaying(name, item) }
    }

    /** What the other TVs of the user play, and what one of them sent here (null: no server passes it). */
    suspend fun handoff(): io.github.sim7b.tele.data.remote.HandoffState? = handoffClient()?.getHandoff()

    /** The Sport section: the competitions asked for, their calendars and standings, and whether a server gives them. */
    data class SportState(
        val topics: List<String> = emptyList(),
        val competitions: List<io.github.sim7b.tele.data.sport.SportCompetition> = emptyList(),
        val loading: Boolean = false,
        // False: no source has the Télé API plugin with the sport (the section shows the guide only)
        val available: Boolean = true,
        val at: Long = 0L
    )

    private val _sport = MutableStateFlow(SportState())
    val sport: StateFlow<SportState> = _sport.asStateFlow()

    /**
     * Reads the competitions of [topics] again when they changed, or when the last answer is older than a while
     * (shorter with a match on); [force] always.
     */
    fun refreshSport(topics: List<String>, force: Boolean = false) {
        val current = _sport.value
        if (topics.isEmpty()) {
            if (current.topics.isNotEmpty()) _sport.value = SportState()
            return
        }
        val live = current.competitions.any { c -> c.fixtures.any { it.state == io.github.sim7b.tele.data.sport.SportFixture.State.LIVE } }
        val maxAge = if (live) SPORT_LIVE_REFRESH_MS else SPORT_REFRESH_MS
        if (current.loading || (!force && current.topics == topics && System.currentTimeMillis() - current.at < maxAge)) return
        _sport.value = current.copy(loading = true)
        viewModelScope.launch {
            var found: List<io.github.sim7b.tele.data.sport.SportCompetition>? = null
            for (client in sources.mapNotNull { it.dispatcharr }) {
                found = client.getSport(topics)
                if (found != null) break
            }
            val kept = current.competitions.takeIf { current.topics == topics }.orEmpty()
            _sport.value = SportState(topics, found ?: kept, loading = false, available = found != null || kept.isNotEmpty(), at = System.currentTimeMillis())
        }
    }

    /** Sends [item] to another TV of the user. */
    fun sendTo(device: String, item: io.github.sim7b.tele.data.remote.HandoffItem) {
        viewModelScope.launch { handoffClient()?.sendTo(device, item) }
    }

    /**
     * The provider connection of the paused movie or episode at [url] kept for its resume ([hold]), or given back
     * (Dispatcharr with the Télé API plugin). In the scope of the app: a release still goes out when the player closes.
     */
    fun holdVod(url: String?, hold: Boolean) {
        val client = url?.let { u -> sources.mapNotNull { it.dispatcharr }.firstOrNull { it.isProxyUrl(u) } } ?: return
        viewModelScope.launch { client.holdVod(hold) }
    }

    /** What the Dispatcharr server of [url] is doing with it while it starts (Télé API plugin); null otherwise. */
    suspend fun startState(url: String): io.github.sim7b.tele.data.remote.ChannelStartState? =
        sources.mapNotNull { it.dispatcharr }.firstOrNull { it.isProxyUrl(url) }?.getChannelState(url)

    /**
     * A stream of a Dispatcharr server found no free provider connection: the sessions this TV left open there
     * are closed (Télé API plugin), so the next attempt can take their connection.
     */
    fun releaseSessionsOfThisTv(streamUrl: String) {
        val client = sources.mapNotNull { it.dispatcharr }.firstOrNull { it.isProxyUrl(streamUrl) } ?: return
        viewModelScope.launch {
            client.releaseThisDevice()
            // Connections given back: the header count follows
            refreshStreamSlots()
        }
    }

    /** Manual refresh: every source is reloaded, including the reference tables cached by the clients. */
    fun refresh() {
        streamsCache.clear()
        sources.forEach { source ->
            source.dispatcharr?.clearCaches()
            load(source)
        }
    }

    private fun sourceOf(channel: Channel): LoadedSource? = sources.firstOrNull { it.config.id == channel.sourceId }

    /** Displayed channels from the loaded ones (off the main thread: tens of thousands of channels). */
    private fun buildDisplay(input: DisplayInput): List<Channel> {
        // Every 30 s only the current programs change: the grouping is kept, the programs updated
        val structure = ChannelGrouping.structureOf(input.channels)
        val memo = displayMemo
        if (memo != null && memo.structure == structure && memo.input.sameSettings(input)) {
            return ChannelGrouping.withPrograms(memo.display, input.channels).also { displayMemo = DisplayMemo(structure, input, it) }
        }
        val bouquet = if (input.bouquet == BouquetPreference.NONE) null else bouquets.getOrPut(input.bouquet) {
            requireNotNull(Bouquet.of(input.bouquet, Locale.getDefault()))
        }
        val sourceNames = input.configs.associate { it.id to it.name }
        val resources = getApplication<Application>().resources
        val grouped = ChannelGrouping(bouquet, bouquet?.names ?: channelNames).build(
            channels = input.channels,
            mergeAcrossSources = input.mode == CategoryMode.MERGE,
            favoriteIds = input.favoriteIds.toSet(),
            sourceNames = sourceNames,
            categoryLabel = { resources.getString(it.labelRes) },
            // Dispatcharr fails over by itself, on the server
            failover = ChannelGrouping.Failover(
                sources = input.configs.filter { it.type != SourceType.DISPATCHARR }.mapTo(HashSet()) { it.id },
                userAgents = input.configs.associate { it.id to it.playerUserAgent }
            )
        )
        groupedChannels = grouped
        _unmatchedChannels.value = bouquet?.let { unmatchedNames(it, input.channels) }.orEmpty()
        return Categories.apply(grouped, input.renames, input.mode, sourceNames).also { displayMemo = DisplayMemo(structure, input, it) }
    }

    private fun unmatchedNames(bouquet: Bouquet, channels: List<Channel>): List<String> {
        val collator = Collator.getInstance()
        return channels.asSequence()
            .filter { bouquet.match(it.name) == null }
            .map { bouquet.names.channelDisplay(it.name) }
            .distinctBy { bouquet.names.channelKey(it) }
            .sortedWith(collator)
            .toList()
    }

    private fun sourceGroupsOf(category: String): Set<String> = Categories.sourceGroupsOf(
        category,
        groupedChannels,
        configRepository.categoryNames.value,
        configRepository.categoryMode.value,
        configRepository.enabledConfigs.value.associate { it.id to it.name }
    )

    fun isCategoryRenamed(category: String): Boolean =
        sourceGroupsOf(category).any { it in configRepository.categoryNames.value }

    /** Renames displayed category [category] ([name] null or blank: back to its own name); it stays hidden if it was. */
    fun renameCategory(category: String, name: String?) {
        val groups = sourceGroupsOf(category)
        configRepository.renameCategory(groups, name)
        val grouped = groupedChannels
        val sourceNames = configRepository.enabledConfigs.value.associate { it.id to it.name }
        val renamed = Categories.apply(grouped, configRepository.categoryNames.value, configRepository.categoryMode.value, sourceNames)
        val newNames = grouped.indices.filter { grouped[it].group in groups }.mapTo(HashSet()) { renamed[it].group }
        configRepository.replaceHiddenGroup(category, newNames)
    }

    /** Streams available for a channel (loaded on demand, when the menu opens). */
    suspend fun loadStreams(channel: Channel): Result<List<StreamSource>> {
        // Grouped channel: its versions ("TF1 HD", "TF1 FHD"...), by quality preference, each with its own streams
        if (channel.memberIds.size > 1) {
            return Result.success(withVersionStreams(configRepository.qualityPreference.value.sort(channel.availableStreams)))
        }
        // Xtream: TS / HLS variants already known
        if (channel.availableStreams.isNotEmpty()) return Result.success(channel.availableStreams)
        // M3U: a single stream per playlist entry
        val client = sourceOf(channel)?.dispatcharr ?: return Result.success(emptyList())
        val serverId = channel.serverId
            ?: return failure(R.string.error_sync_channels_for_streams)
        return client.getChannelStreams(serverId).onSuccess { streams ->
            streamsCache[streamsKey(channel, serverId)] = SystemClock.elapsedRealtime() to streams
            freshSelection(channel.id, streams)?.let { selectStream(channel, it) }
        }.map { configRepository.qualityPreference.value.sort(it) }
    }

    private fun streamsKey(channel: Channel, serverId: String) = "${channel.sourceId}/$serverId"

    /**
     * Versions of a grouped channel, each followed by the provider streams behind it when it is a
     * Dispatcharr channel ("TF1" then its 12 streams): a single stream can be chosen, not only the version.
     * A version whose streams cannot be read stays alone.
     */
    private suspend fun withVersionStreams(versions: List<StreamSource>): List<StreamSource> = coroutineScope {
        val channels = _channels.value
        val preference = configRepository.qualityPreference.value
        val subStreams = versions.map { version ->
            async {
                val versionId = ChannelGrouping.versionIdOf(version) ?: return@async emptyList()
                val member = channels.firstOrNull { it.id == versionId } ?: return@async emptyList()
                val client = sourceOf(member)?.dispatcharr ?: return@async emptyList()
                val serverId = member.serverId ?: return@async emptyList()
                val key = streamsKey(member, serverId)
                val cached = streamsCache[key]?.takeIf { SystemClock.elapsedRealtime() - it.first < STREAMS_CACHE_MS }?.second
                val streams = cached ?: withTimeoutOrNull(STREAMS_TIMEOUT_MS) { client.getChannelStreams(serverId).getOrNull() }
                    ?.also { streamsCache[key] = SystemClock.elapsedRealtime() to it }
                ChannelGrouping.subStreams(version, preference.sort(streams.orEmpty()))
            }
        }.awaitAll()
        versions.zip(subStreams).flatMap { (version, streams) -> listOf(version) + streams }
    }

    /**
     * URLs to play for [channel] in automatic mode, by quality preference: its streams through the Dispatcharr
     * proxy, best first, then the channel itself (Dispatcharr failover) as a last resort. Empty when the
     * server order applies (manual choice, other source, streams unavailable, "server order" preference unless
     * the first stream of the server failed lately: [QualityPreference.automaticOrder]).
     * The same channel in the other Xtream / M3U sources comes after them ([Channel.failoverUrls]).
     */
    suspend fun automaticStreamUrls(channel: Channel): List<String> {
        if (channel.selectedStreamUrl != null) return emptyList()
        val urls = ownStreamUrls(channel)
        // The same channel in another Xtream / M3U source, when every stream of this one failed
        if (channel.failoverUrls.isEmpty()) return urls
        return (urls.ifEmpty { listOf(channel.activeStreamUrl) } + channel.failoverUrls).distinct()
    }

    private suspend fun ownStreamUrls(channel: Channel): List<String> {
        val preference = configRepository.qualityPreference.value
        val cap = qualityCap.current()
        // Grouped channel: every version, preferred quality first (the next ones if it fails), within the limit of a
        // weak connection
        if (channel.memberIds.size > 1) return qualityCap.apply(preference.sort(channel.availableStreams)).map { it.url }
        val client = sourceOf(channel)?.dispatcharr ?: return emptyList()
        // Already in this order on the server (Télé API plugin): the channel at once, Dispatcharr fails over
        if (preference.followsServerOrder(client.ordersStreams(), cap != null)) return emptyList()
        // Server order: the streams are only read when the plugin tells which ones fail, or for a weak connection
        if (!preference.reordersStreams && !client.knowsStreamHealth() && cap == null) return emptyList()
        val serverId = channel.serverId ?: return emptyList()
        val key = streamsKey(channel, serverId)
        val cached = streamsCache[key]?.takeIf { SystemClock.elapsedRealtime() - it.first < STREAMS_CACHE_MS }?.second
        val streams = cached ?: withTimeoutOrNull(STREAMS_TIMEOUT_MS) {
            client.getChannelStreams(serverId).getOrNull()
        }?.also { streamsCache[key] = SystemClock.elapsedRealtime() to it }
        if (streams.isNullOrEmpty()) return emptyList()
        // The streams that failed lately on the server (Télé API plugin) come last; the channel itself at the end
        val ordered = preference.automaticOrder(streams)
        val limited = if (cap != null) qualityCap.apply(ordered ?: streams) else ordered
        if (limited == null || (ordered == null && limited == streams)) return emptyList()
        return limited.map { it.url } + channel.streamUrl
    }

    // Picture limit after stalls of a weak connection, for the automatic choice of the streams
    private val qualityCap = QualityCap { SystemClock.elapsedRealtime() }

    /**
     * A playing channel stalled at [resolution] ("1920x1080"): true when the connection proved too weak for it (two
     * stalls in a short while), the limit lowered: worth starting a lower stream.
     */
    fun onLiveStall(resolution: String?): Boolean {
        val playing = StreamQuality.parseHeight(resolution)?.let(StreamQuality::fromHeight) ?: return false
        return qualityCap.onStall(playing)
    }

    /**
     * Up-to-date version of the stream selected for a channel, when its URL changed (provider token,
     * new Xtream password): the selection follows its stream id. Null when there is nothing to update.
     */
    private fun freshSelection(channelId: String, streams: List<StreamSource>): StreamSource? {
        val selected = configRepository.selectedStreams.value[channelId] ?: return null
        val fresh = streams.firstOrNull { it.id != null && it.id == selected.id } ?: return null
        return fresh.takeIf { it.url != selected.url }
    }

    /**
     * Stream selection of a channel, kept across sessions. Null [stream] (or without id) = automatic mode.
     */
    fun selectStream(channel: Channel, stream: StreamSource?) {
        configRepository.setSelectedStream(channel.id, stream?.takeIf { it.id != null })
        _channels.update { withSelectedStreams(it) }
    }

    /** Connection test from a source form (success message or readable error). */
    suspend fun testConnection(config: SourceConfig): Result<UiText> = when (config.type) {
        SourceType.DISPATCHARR -> testClient.testConnection(config)
            .map { count -> UiText.Plural(R.plurals.test_dispatcharr_success, count, count) }
        SourceType.XTREAM -> XtreamClient.authenticate(config).map { account ->
            val resources = getApplication<Application>().resources
            UiText.Raw(
                listOfNotNull(
                    resources.getString(R.string.test_xtream_account_active),
                    account.expiresAtMillis?.let {
                        resources.getString(R.string.test_xtream_expires, DateFormat.getDateInstance(DateFormat.SHORT).format(Date(it)))
                    },
                    account.maxConnections?.let { resources.getQuantityString(R.plurals.test_xtream_max_connections, it, it) }
                ).joinToString(" · ")
            )
        }
        SourceType.M3U -> M3uClient.probe(config)
        SourceType.JELLYFIN, SourceType.PLEX -> try {
            if (config.type == SourceType.JELLYFIN) io.github.sim7b.tele.data.media.JellyfinVod.session(config, fresh = true)
            val libraries = mediaLibraries(config).size
            Result.success(UiText.Plural(R.plurals.test_media_success, libraries, libraries))
        } catch (e: io.github.sim7b.tele.data.media.MediaServerAuthException) {
            Result.failure(io.github.sim7b.tele.data.UserFacingException(UiText.Res(R.string.error_media_server_refused)))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Result.failure(e)
        }
    }

    private suspend fun mediaLibraries(config: SourceConfig) = when (config.type) {
        SourceType.JELLYFIN -> io.github.sim7b.tele.data.media.JellyfinVod.categoriesOf(config)
        else -> io.github.sim7b.tele.data.media.PlexVod.categoriesOf(config)
    }

    /**
     * Earlier versions saved the provider URL of a chosen Dispatcharr stream, played without
     * Dispatcharr (no stats, no connection limits): those selections go back to automatic mode.
     */
    private fun dropDirectSelections(channels: List<Channel>, client: DispatcharrClient) {
        val selections = configRepository.selectedStreams.value
        channels.forEach { channel ->
            val selected = selections[channel.id] ?: return@forEach
            if (!client.isProxyUrl(selected.url)) configRepository.setSelectedStream(channel.id, null)
        }
    }

    private fun withSelectedStreams(channels: List<Channel>): List<Channel> {
        val selections = configRepository.selectedStreams.value
        return channels.map { channel ->
            val selected = selections[channel.id]
            if (selected?.url == channel.selectedStreamUrl && selected?.name == channel.selectedStreamName) {
                channel
            } else {
                channel.copy(selectedStreamUrl = selected?.url, selectedStreamName = selected?.name)
            }
        }
    }

    /**
     * Follows the enabled sources: an unchanged source keeps its channels, a new or edited one shows its
     * cache then loads, a disabled one disappears right away.
     */
    private fun syncSources(configs: List<SourceConfig>) {
        val previous = sources
        val next = configs.map { config -> previous.firstOrNull { it.config == config } ?: LoadedSource(config) }
        previous.filter { old -> next.none { it === old } }.forEach { it.job?.cancel() }
        sources = next
        streamsCache.clear()
        // Fanart.tv artwork through the plugin of a Dispatcharr server (its key stays there)
        val dispatcharrClients = next.mapNotNull { it.dispatcharr }
        io.github.sim7b.tele.data.remote.Fanart.server = if (dispatcharrClients.isEmpty()) null else { kind, id, language ->
            dispatcharrClients.firstNotNullOfOrNull { it.getArtwork(kind, id, language) }
        }
        _userName.value = savedUserName(configs)

        slotsJob?.cancel()
        _streamSlots.value = null
        refreshStreamSlots()

        if (next.isEmpty()) {
            _schedules.value = emptyMap()
            _channels.value = emptyList()
            _isLoading.value = false
            _loadError.value = null
            _initialSyncDone.value = true
            return
        }

        val added = next.filter { old -> previous.none { it === old } }
        viewModelScope.launch { publishAll() }
        added.forEach { source ->
            showCachedChannels(source)
            load(source)
        }
    }

    private fun load(source: LoadedSource) {
        // A new load replaces the previous one (prevents an old response from overwriting the latest one)
        source.job?.cancel()
        source.loading = true
        source.error = null
        updateLoadingState()
        source.job = viewModelScope.launch {
            val startedAt = SystemClock.elapsedRealtime()
            try {
                when (source.config.type) {
                    SourceType.DISPATCHARR -> loadDispatcharr(source, startedAt)
                    SourceType.XTREAM, SourceType.M3U -> loadPlaylistSource(source, startedAt)
                    // Movies and series only: nothing for the live TV
                    SourceType.JELLYFIN, SourceType.PLEX -> Unit
                }
            } finally {
                // A load replaced by a newer one (cancelled) leaves the state to it
                if (source.job === coroutineContext.job) {
                    source.loading = false
                    source.done = true
                    updateLoadingState()
                }
            }
        }
    }

    private fun updateLoadingState() {
        val current = sources
        _isLoading.value = current.any { it.loading }
        if (current.all { it.done }) _initialSyncDone.value = true
    }

    /** Shows the cached channels and guide of [source] while it loads, unless the load has already published its own. */
    private fun showCachedChannels(source: LoadedSource) {
        viewModelScope.launch {
            val id = source.config.id
            val (cached, guide) = withContext(Dispatchers.IO) {
                val channels = configRepository.getCachedChannels(id).map { it.copy(sourceId = id) }
                val guide = if (source.dispatcharr == null) cachedGuide(id) else null
                channels to guide
            }
            if (cached.isEmpty() || source.channels.isNotEmpty() || sources.none { it === source }) return@launch
            source.channels = cached
            if (guide != null && source.programs.isEmpty()) {
                source.guideCache = guide
                source.programs = guide.programs
            }
            publishAll()
        }
    }

    private fun cachedGuide(configId: String): CachedGuide? =
        // The longest past window: the programs kept for the replay of a source are read back too
        configRepository.getCachedGuide(configId, System.currentTimeMillis() - Catchup.GUIDE_PAST_WINDOW_MS)

    /**
     * XMLTV guide of an Xtream / M3U [source], downloaded again only when it changed since the cached one.
     * A guide that failed to download does not erase the previous one.
     */
    /** [channels] of a source whose guide is loaded: not the ones of the hidden categories (see GuideScope). */
    private suspend fun guideChannels(channels: List<Channel>): List<Channel> {
        val hidden = configRepository.hiddenGroups.value
        if (hidden.isEmpty() || channels.isEmpty()) return channels
        // The categories come from the display built from the channels: waited for a moment on a first load
        val display = withTimeoutOrNull(DISPLAY_WAIT_MS) { _displayChannels.first { it.isNotEmpty() } } ?: return channels
        val favorites = configRepository.favoriteIds.value
        return withContext(Dispatchers.Default) { GuideScope.visible(channels, display, hidden, favorites) }
    }

    private suspend fun loadGuide(source: LoadedSource): ChannelGuide {
        val id = source.config.id
        val previous = source.guideCache ?: withContext(Dispatchers.IO) { cachedGuide(id) }
        val pastWindow = if (source.channels.any { it.catchupDays > 0 }) Catchup.GUIDE_PAST_WINDOW_MS else GuideLoader.PAST_WINDOW_MS
        val guide = GuideLoader.load(source.guideUrls, guideChannels(source.channels), userAgent(source.config), previous, pastWindow)
        if (guide.programs.isNotEmpty() || guide.error == null) source.programs = guide.programs
        guide.cache?.let { cache ->
            source.guideCache = cache
            if (!guide.unchanged) withContext(Dispatchers.IO) { configRepository.saveCachedGuide(id, cache) }
        }
        return guide
    }

    private suspend fun loadDispatcharr(source: LoadedSource, startedAt: Long) = coroutineScope {
        val client = source.dispatcharr ?: return@coroutineScope
        val config = source.config
        // Account first name, in parallel: does not delay the channel load
        launch {
            client.getCurrentUser()?.let { (firstName, username) ->
                displayFirstName(firstName, username)?.let { saveUserName(config, it) }
            }
        }

        // Program artwork in parallel with channels and guide: it only depends on the time
        val now = System.currentTimeMillis()
        val artworkDeferred = async { client.getProgramArtwork(now, now + ARTWORK_WINDOW_MS) }
        // A day of past programs for the replay when the channels (of the cache) have catch-up
        val pastHours = if (source.channels.any { it.catchupDays > 0 }) CATCHUP_PAST_HOURS else 1
        val epgDeferred = async { client.getEpgGrid(pastHours = pastHours) }
        val channelsResult = client.getChannels()
        // Télé API plugin: the channels come with their current and next program, shown while the guide loads
        val nowNext = channelsResult.getOrNull()?.let { list ->
            list.filter { it.programs.isNotEmpty() }.associate { it.uuid to it.programs }
        }.orEmpty()
        if (nowNext.isNotEmpty() && !epgDeferred.isCompleted) {
            source.channels = withContext(Dispatchers.Default) {
                channelsResult.getOrThrow().map { it.toChannel().copy(sourceId = config.id) }
            }
            if (source.programs.isEmpty()) source.programs = nowNext
            publishAll()
        }
        // Catch-up found with the channels but not in the cache: the guide again, with the past day
        val catchup = channelsResult.getOrNull()?.any { it.catchupDays > 0 } == true
        val epgResult = if (catchup && pastHours == 1) {
            epgDeferred.cancel()
            client.getEpgGrid(pastHours = CATCHUP_PAST_HOURS)
        } else {
            epgDeferred.await()
        }
        Log.i(TvPlayerManager.PERF_TAG, "Load: channels + guide in ${SystemClock.elapsedRealtime() - startedAt} ms")

        channelsResult.onSuccess { dChannels ->
            val channels = withContext(Dispatchers.Default) { dChannels.map { it.toChannel().copy(sourceId = config.id) } }
            dropDirectSelections(channels, client)
            // Without the guide: at least the current and next programs of the plugin
            source.programs = if (epgResult.isFailure && nowNext.isNotEmpty()) {
                nowNext
            } else {
                matchDispatcharrGuide(guideChannels(channels), epgResult.getOrNull().orEmpty(), client)
            }
            source.channels = channels
            source.error = epgResult.exceptionOrNull()?.let { UiText.Res(R.string.error_guide_unavailable, it.toUiText()) }
            publishAll()
            source.loading = false
            updateLoadingState()
            // The favorites, positions and reminders of the other TVs of the user, once the channels are there
            syncTvs(force = true)

            applyArtwork(source, artworkDeferred.await())
            Log.i(TvPlayerManager.PERF_TAG, "Load: artwork included in ${SystemClock.elapsedRealtime() - startedAt} ms")
            saveCache(source)
        }.onFailure { error ->
            artworkDeferred.cancel()
            source.error = UiText.Res(R.string.error_load_channels, error.toUiText())
            publishAll()
        }
    }

    /**
     * Xtream Codes and M3U: channels shown as soon as received, then the XMLTV guide (often large).
     */
    private suspend fun loadPlaylistSource(source: LoadedSource, startedAt: Long) {
        val config = source.config
        val result = when (config.type) {
            SourceType.XTREAM -> XtreamClient.loadChannels(config)
            else -> M3uClient.loadChannels(config)
        }
        result.onSuccess { loaded ->
            loaded.userName?.let { displayFirstName(null, it) }?.let { saveUserName(config, it) }
            io.github.sim7b.tele.data.model.Subscriptions.set(config.id, loaded.subscription)
            source.guideUrls = loaded.guideUrls
            // The guide already loaded for this source stays shown while the new one downloads
            source.channels = withContext(Dispatchers.Default) { loaded.channels.map { it.copy(sourceId = config.id) } }
            publishAll()
            source.loading = false
            // Ready for the welcome screen: the XMLTV guide (up to tens of MB) completes the home later
            source.done = true
            updateLoadingState()
            Log.i(TvPlayerManager.PERF_TAG, "Load: ${loaded.channels.size} channels in ${SystemClock.elapsedRealtime() - startedAt} ms")

            val guide = loadGuide(source)
            source.error = guide.error
            publishAll()
            Log.i(
                TvPlayerManager.PERF_TAG,
                "Load: guide of ${guide.programs.size} channels (${if (guide.unchanged) "unchanged" else "downloaded"}) " +
                    "in ${SystemClock.elapsedRealtime() - startedAt} ms"
            )
            saveCache(source)
        }.onFailure { error ->
            source.error = UiText.Res(R.string.error_load_channels, error.toUiText())
            publishAll()
        }
    }

    /**
     * Periodic guide reload of [source], without reloading its channels. Skipped while it loads;
     * a failed reload keeps the previous guide.
     */
    private fun reloadGuide(source: LoadedSource) {
        if (source.job?.isActive == true || source.channels.isEmpty()) return

        source.job = viewModelScope.launch {
            val client = source.dispatcharr
            if (client != null) {
                val now = System.currentTimeMillis()
                val artworkDeferred = async { client.getProgramArtwork(now, now + ARTWORK_WINDOW_MS) }
                client.getEpgGrid().onSuccess { epg ->
                    source.programs = matchDispatcharrGuide(guideChannels(source.channels), epg, client)
                }
                applyArtwork(source, artworkDeferred.await())
            } else {
                loadGuide(source)
            }
            publishAll()
            saveCache(source)
        }
    }

    /**
     * Programs of each channel (by app channel id) from the Dispatcharr grid: by tvg_id, channel uuid,
     * else by normalized name.
     */
    private suspend fun matchDispatcharrGuide(
        channels: List<Channel>,
        epg: List<DispatcharrEpgChannel>,
        client: DispatcharrClient
    ): Map<String, List<GuideProgram>> = withContext(Dispatchers.Default) {
        val epgByKey = epg.associate { it.channelUuid to it.programs }
        val epgKeyByName = buildNameIndex(epgByKey.keys, client)
        val programsMap = HashMap<String, List<GuideProgram>>()
        channels.forEach { channel ->
            programsMap[channel.id] = channel.tvgId?.let { epgByKey[it] }
                ?: epgByKey[channel.id]
                ?: epgKeyByName[EpgResolver.normalizeName(channel.name)]?.let { epgByKey[it] }
                ?: emptyList()
        }
        programsMap
    }

    private fun userAgent(config: SourceConfig) =
        config.customUserAgent?.takeIf { it.isNotBlank() } ?: HttpClients.DEFAULT_USER_AGENT

    /**
     * Publishes the channels of every source, in the order of the source list, with their current program
     * and the stream selected by the user. The error shown is the first one, with its source name when
     * several sources are enabled.
     */
    private suspend fun publishAll() {
        val generation = ++publishGeneration
        val snapshot = sources
        val channels = snapshot.flatMap { it.channels }
        val programs = withContext(Dispatchers.Default) {
            HashMap<String, List<GuideProgram>>().apply { snapshot.forEach { putAll(it.programs) } }
        }
        // Xtream: stream variants come with the channels, the selections follow their new URLs
        val selections = configRepository.selectedStreams.value
        if (selections.isNotEmpty()) {
            val updates = withContext(Dispatchers.Default) {
                channels.mapNotNull { channel ->
                    if (channel.availableStreams.isEmpty() || channel.id !in selections) return@mapNotNull null
                    freshSelection(channel.id, channel.availableStreams)?.let { channel.id to it }
                }
            }
            updates.forEach { (channelId, stream) -> configRepository.setSelectedStream(channelId, stream) }
        }
        // Off the main thread: playlists may hold tens of thousands of channels
        val published = withContext(Dispatchers.Default) {
            val now = System.currentTimeMillis()
            withSelectedStreams(
                channels.map { channel ->
                    programs[channel.id]?.let { channel.copy(currentProgram = EpgResolver.currentProgram(it, now)) } ?: channel
                }
            )
        }
        if (generation != publishGeneration) return
        _schedules.value = programs
        configRepository.applyLegacyFavoriteOrder(published.map { it.id })
        _channels.value = published
        _loadError.value = snapshot.firstNotNullOfOrNull { source ->
            source.error?.let { error ->
                if (snapshot.size > 1) UiText.Res(R.string.error_with_source, source.config.name, error) else error
            }
        }
    }

    private suspend fun saveCache(source: LoadedSource) {
        val id = source.config.id
        val channels = _channels.value.filter { it.sourceId == id }
        withContext(Dispatchers.IO) { configRepository.saveCachedChannels(id, channels) }
    }

    private fun saveUserName(config: SourceConfig, name: String) {
        configRepository.saveUserDisplayName(config.id, name)
        _userName.value = savedUserName(sources.map { it.config })
    }

    /** First name of the first enabled source that knows it. */
    private fun savedUserName(configs: List<SourceConfig>): String? =
        configs.firstNotNullOfOrNull { configRepository.getUserDisplayName(it.id) }

    /**
     * Renews the 16:9 artwork and categories of the programs aired in the next hours (Dispatcharr).
     */
    private suspend fun refreshArtwork(source: LoadedSource) {
        val client = source.dispatcharr ?: return
        if (source.programs.isEmpty()) return
        val now = System.currentTimeMillis()
        applyArtwork(source, client.getProgramArtwork(now, now + ARTWORK_WINDOW_MS))
    }

    private suspend fun applyArtwork(source: LoadedSource, artwork: Map<String, ProgramArtwork>) {
        val programsMap = source.programs
        if (artwork.isEmpty() || programsMap.isEmpty()) return

        source.programs = withContext(Dispatchers.Default) {
            programsMap.mapValues { (_, programs) ->
                programs.map { program ->
                    val art = artwork[program.id] ?: return@map program
                    program.copy(
                        posterUrl = art.imageUrl ?: program.posterUrl,
                        category = art.category ?: program.category
                    )
                }
            }
        }
        publishAll()
    }

    /**
     * Normalized name -> EPG key index, for channels without epg_data_id or tvg_id
     * (e.g. "France 2" <-> "France2.fr"). Exact match only, never partial.
     */
    private suspend fun buildNameIndex(epgKeys: Set<String>, client: DispatcharrClient): Map<String, String> {
        val index = mutableMapOf<String, String>()
        client.getEpgData().forEach { data ->
            if (data.tvgId in epgKeys) {
                index.putIfAbsent(EpgResolver.normalizeName(data.name), data.tvgId)
                index.putIfAbsent(EpgResolver.normalizeName(data.tvgId), data.tvgId)
            }
        }
        epgKeys.forEach { key -> index.putIfAbsent(EpgResolver.normalizeName(key), key) }
        return index
    }

    /**
     * Moves the progress bars forward and switches to the next program when the current one ends.
     */
    private suspend fun refreshCurrentPrograms() {
        val programsMap = _schedules.value
        // Off the main thread (every channel, every 30 s); atomic update against a concurrent stream selection
        withContext(Dispatchers.Default) {
            val now = System.currentTimeMillis()
            _channels.update { channels ->
                var changed = false
                val updated = channels.map { channel ->
                    val programs = programsMap[channel.id]
                    val program = if (programs != null) {
                        EpgResolver.currentProgram(programs, now)
                    } else {
                        channel.currentProgram?.let { EpgResolver.refreshCached(it, now) }
                    }
                    if (program == channel.currentProgram) {
                        channel
                    } else {
                        changed = true
                        channel.copy(currentProgram = program)
                    }
                }
                // Same list when nothing moved: the display is not rebuilt
                if (changed) updated else channels
            }
        }
    }

    /**
     * First name to display: account first_name, else the start of the username ("jean.dupont" -> "Jean").
     * A technical username (digits, a single letter: "a8f3k2", "user123") is not displayed.
     * Each part always starts with an uppercase letter, even when the API returns everything in lowercase.
     */
    private fun displayFirstName(firstName: String?, username: String?): String? {
        val base = firstName?.trim()?.takeIf { it.isNotEmpty() }
            ?: username?.takeIf { name -> name.none { it.isDigit() } }
                ?.split(Regex("""[^\p{L}'-]+"""))
                ?.firstOrNull { it.isNotBlank() }
                ?.takeIf { it.length >= 2 }
            ?: return null
        return base.split(" ").filter { it.isNotBlank() }.joinToString(" ") { word ->
            word.split("-").joinToString("-") { part ->
                part.replaceFirstChar { it.titlecase(Locale.getDefault()) }
            }
        }
    }

    companion object {
        private const val SPORT_REFRESH_MS = 10 * 60_000L
        private const val SPORT_LIVE_REFRESH_MS = 2 * 60_000L
        private const val EPG_TICK_MS = 30_000L
        private const val DISPLAY_WAIT_MS = 5_000L
        private const val GUIDE_SCOPE_DELAY_MS = 3_000L
        private const val ARTWORK_WINDOW_MS = 4 * 60 * 60 * 1000L
        private const val ARTWORK_REFRESH_TICKS = 120 // every hour
        private const val GUIDE_RELOAD_TICKS = 720 // every 6 hours
        // Channel streams kept for the automatic choice: zapping back to a channel costs no request
        private const val STREAMS_CACHE_MS = 10 * 60 * 1000L
        private const val SERVER_MESSAGE_EVERY_MS = 5 * 60 * 1000L
        private const val CATCHUP_PAST_HOURS = 24
        private const val TV_SYNC_EVERY_MS = 5 * 60 * 1000L
        private const val TV_SYNC_PREFS = "tv_sync"
        // Past this delay the channel plays in server order rather than making the user wait
        private const val STREAMS_TIMEOUT_MS = 2_000L
    }
}
