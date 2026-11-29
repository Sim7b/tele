package io.github.sim7b.tele.ui.screens

import io.github.sim7b.tele.ui.components.LocalClock
import io.github.sim7b.tele.data.storage.VodCollection
import io.github.sim7b.tele.data.storage.VodProgress
import io.github.sim7b.tele.data.vod.VodTitle
import io.github.sim7b.tele.data.vod.VodKind
import io.github.sim7b.tele.ui.vod.ResumeRow
import io.github.sim7b.tele.ui.vod.VodTitleActions
import io.github.sim7b.tele.data.resolve
import io.github.sim7b.tele.data.UiText
import io.github.sim7b.tele.R
import io.github.sim7b.tele.ui.components.mediaServerLabel
import io.github.sim7b.tele.data.model.SourceType
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.tv.material3.*
import io.github.sim7b.tele.data.model.Categories
import io.github.sim7b.tele.data.model.Channel
import io.github.sim7b.tele.data.model.ChannelList
import io.github.sim7b.tele.data.model.ChannelListView
import io.github.sim7b.tele.data.model.HomeLists
import io.github.sim7b.tele.ui.vod.VodChip
import io.github.sim7b.tele.data.model.StreamSlots
import io.github.sim7b.tele.data.model.StreamSource
import androidx.activity.compose.BackHandler
import io.github.sim7b.tele.ui.components.CategoryActionDialog
import io.github.sim7b.tele.ui.components.ChannelNumberBadge
import io.github.sim7b.tele.ui.components.rememberChannelNumberEntry
import io.github.sim7b.tele.ui.components.ChannelActionMenuDialog
import io.github.sim7b.tele.ui.components.CompactChannelCard
import io.github.sim7b.tele.ui.components.Device
import io.github.sim7b.tele.ui.components.DiscreteCategoryChip
import io.github.sim7b.tele.ui.components.LocalScreen
import io.github.sim7b.tele.ui.components.screenMargin
import io.github.sim7b.tele.ui.components.FavoriteChannelCard
import io.github.sim7b.tele.ui.components.MenuRow
import io.github.sim7b.tele.ui.components.RoundIconButton
import io.github.sim7b.tele.ui.components.SectionLabel
import io.github.sim7b.tele.ui.components.groupLabel
import io.github.sim7b.tele.ui.components.requestFocusWithRetry
import io.github.sim7b.tele.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Sentinel of the "all categories" chip; its label comes from the resources. */
private const val ALL_CATEGORIES = "__all__"
private const val LIST_PREFIX = "__list__:"

private const val FAVORITE_KEY_PREFIX = "fav:"
private const val LIST_KEY_PREFIX = "list:"
private const val FAVORITE_COLUMNS = 4
private const val CHANNEL_COLUMNS = 4
// Phone: two tiles and two channels per row
private const val COMPACT_COLUMNS = 2

/**
 * Home: favorites, categories and channel grid.
 * [channels] only contains the visible channels (hidden channels and categories filtered upstream),
 * [favorites] the 8 top tiles (see [HomeLists.pickFavorites]).
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun HomeScreen(
    channels: List<Channel>,
    favorites: List<Channel>,
    // At least one source is enabled (else the home screen invites to add one)
    hasSource: Boolean,
    favoriteIds: List<String> = emptyList(),
    isLoading: Boolean,
    loadError: UiText? = null,
    streamSlots: StreamSlots? = null,
    // Message of the Dispatcharr admin (Télé API plugin), shown under the header
    serverMessage: String? = null,
    updateAvailable: Boolean = false,
    onChannelSelected: (Channel) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onHideChannel: (String) -> Unit,
    loadStreams: suspend (Channel) -> Result<List<StreamSource>>,
    onSelectStream: (Channel, StreamSource?) -> Unit,
    onMoveFavorite: (channelId: String, toIndex: Int) -> Unit,
    onHideCategory: (String) -> Unit,
    // Category order chosen by the user (displayed names) and its change after a move
    categoryOrder: List<String> = emptyList(),
    onReorderCategories: (List<String>) -> Unit = {},
    automaticStreamDescription: (Channel) -> String,
    isCategoryRenamed: (String) -> Boolean = { false },
    onRenameCategory: (category: String, name: String?) -> Unit = { _, _ -> },
    onOpenSettings: () -> Unit,
    onOpenSearch: (voice: Boolean) -> Unit,
    onRefresh: () -> Unit,
    // Movies and series module, when enabled in the settings
    onOpenVod: ((VodKind) -> Unit)? = null,
    // The Jellyfin and Plex servers enabled, each its own section
    mediaServers: List<SourceType> = emptyList(),
    onOpenMediaServer: ((SourceType) -> Unit)? = null,
    // Guide grid of the channels (with a guide only)
    onOpenGuide: (() -> Unit)? = null,
    // Programs recorded or planned (shown when there is one)
    onOpenRecordings: (() -> Unit)? = null,
    // The Sport section (teams or competitions followed)
    onOpenSport: (() -> Unit)? = null,
    // Muted preview of the focused card: focus time before it starts (null: no preview), start / stop (null), video surface
    previewDelayMs: Long? = null,
    onPreviewChannel: (Channel?) -> Unit = {},
    previewSurface: @Composable () -> Unit = {},
    // Phone / tablet: Chromecast button of the header
    castButton: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
    // Lists of channels made by the user: categories of their own, and their rows in the channel menu
    channelLists: List<ChannelListView> = emptyList(),
    savedLists: List<ChannelList> = emptyList(),
    onToggleInList: (listId: String, Channel) -> Unit = { _, _ -> },
    onCreateList: (name: String, Channel) -> Unit = { _, _ -> },
    // Movies and series started (shown above the favorites), their sheet opened on OK
    resume: List<Pair<VodTitle, VodProgress>> = emptyList(),
    onOpenResume: (VodTitle) -> Unit = {},
    // Long press on them: the actions of the movies and series screen
    resumeActions: VodTitleActions? = null,
    vodMyList: List<String> = emptyList(),
    vodCollections: List<VodCollection> = emptyList()
) {
    val compact = LocalScreen.current.compact
    val favoriteColumns = if (compact) COMPACT_COLUMNS else FAVORITE_COLUMNS
    val channelColumns = if (compact) COMPACT_COLUMNS else CHANNEL_COLUMNS
    // Saved states: restored when coming back from the player or the settings
    var selectedCategory by rememberSaveable { mutableStateOf(ALL_CATEGORIES) }
    var lastFocusedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val categoriesState = rememberLazyListState()

    var actionMenuChannel by remember { mutableStateOf<Channel?>(null) }
    var categoryMenu by remember { mutableStateOf<String?>(null) }
    val restoreFocusRequester = remember { FocusRequester() }
    val emptyStateFocusRequester = remember { FocusRequester() }
    var focusRestoreRequest by remember { mutableIntStateOf(0) }
    // Last movie or series taken out of the resume row (long press): the row goes with the focused card
    var hadResume by remember { mutableStateOf(resume.isNotEmpty()) }
    LaunchedEffect(resume.isEmpty()) {
        if (resume.isEmpty() && hadResume) focusRestoreRequest++
        hadResume = resume.isNotEmpty()
    }

    // Actual favorites at the top of the grid (the following tiles only fill up the 8 slots)
    val favoriteChannels = favorites
    val movableCount = remember(favorites, favoriteIds) { favorites.takeWhile { it.id in favoriteIds }.size }
    val hasFavorites = movableCount > 0

    // "Move" mode: the chosen tile follows the arrows, OK or Back confirms
    var movingChannelId by remember { mutableStateOf<String?>(null) }
    val movingFocus = remember { FocusRequester() }
    LaunchedEffect(movingChannelId, favorites) {
        if (movingChannelId != null) movingFocus.requestFocusWithRetry()
    }

    fun moveBy(step: Int) {
        val movingId = movingChannelId ?: return
        val from = favorites.indexOfFirst { it.id == movingId }
        val to = from + step
        if (from == -1 || to < 0 || to >= movableCount) return
        onMoveFavorite(movingId, favoriteIds.indexOf(favorites[to].id))
    }

    fun endFavoriteMove() {
        movingChannelId = null
        focusRestoreRequest++
    }

    // Touch: a tap on another favorite moves the tile there, a tap on the tile itself (or elsewhere) ends the move
    fun touchMoveTo(target: Channel) {
        val movingId = movingChannelId ?: return
        if (target.id == movingId) return endFavoriteMove()
        val from = favorites.indexOfFirst { it.id == movingId }
        val to = favorites.indexOfFirst { it.id == target.id }
        if (from == -1 || to == -1 || to >= movableCount) return endFavoriteMove()
        moveBy(to - from)
    }

    // Categories
    // Lists of channels first, after all the channels (they are not moved with the categories)
    val listsByKey = remember(channelLists) { channelLists.filter { it.channels.isNotEmpty() }.associateBy { LIST_PREFIX + it.id } }
    val categories = remember(channels, categoryOrder, listsByKey) {
        listOf(ALL_CATEGORIES) + listsByKey.keys + Categories.ordered(channels.map { it.group }.distinct(), categoryOrder)
    }

    // Category "move" mode (from its long-press menu): the chip follows ← →, OK or Back confirms
    var movingCategory by remember { mutableStateOf<String?>(null) }
    val categoryMoveFocus = remember { FocusRequester() }
    LaunchedEffect(movingCategory, categories) {
        val moving = movingCategory ?: return@LaunchedEffect
        val index = categories.indexOf(moving)
        if (index >= 0) categoriesState.animateScrollToItem((index - 1).coerceAtLeast(0))
        categoryMoveFocus.requestFocusWithRetry()
    }

    // A category that disappeared (hidden channels, server change) must not leave an empty list
    val effectiveCategory = selectedCategory.takeIf { it in categories } ?: ALL_CATEGORIES

    // Filtered channels
    val filteredChannels = remember(channels, effectiveCategory, listsByKey) {
        when {
            effectiveCategory == ALL_CATEGORIES -> channels
            effectiveCategory in listsByKey -> listsByKey.getValue(effectiveCategory).channels
            else -> channels.filter { it.group == effectiveCategory }
        }
    }
    // Rows of the grid computed once per list change (and not on every grid recomposition)
    val channelRows = remember(filteredChannels, channelColumns) { filteredChannels.chunked(channelColumns) }

    // Item that gets the focus when shown: the last focused one, otherwise the first favorite.
    // Id sets built once per list change: the last focused key changes on every D-pad move.
    val favoriteIdSet = remember(favoriteChannels) { favoriteChannels.mapTo(HashSet()) { it.id } }
    val listIdSet = remember(filteredChannels) { filteredChannels.mapTo(HashSet(filteredChannels.size * 2)) { it.id } }
    val focusTargetKey = lastFocusedKey?.takeIf { key ->
        (key.startsWith(FAVORITE_KEY_PREFIX) && key.removePrefix(FAVORITE_KEY_PREFIX) in favoriteIdSet) ||
            (key.startsWith(LIST_KEY_PREFIX) && key.removePrefix(LIST_KEY_PREFIX) in listIdSet)
    }
        ?: favoriteChannels.firstOrNull()?.let { FAVORITE_KEY_PREFIX + it.id }
        ?: filteredChannels.firstOrNull()?.let { LIST_KEY_PREFIX + it.id }
    val hasContent = channels.isNotEmpty() || favorites.isNotEmpty()

    LaunchedEffect(focusRestoreRequest, hasContent) {
        // While moving, the moved tile (or category chip) keeps the focus
        if (movingChannelId != null || movingCategory != null) return@LaunchedEffect
        if (hasContent) {
            restoreFocusRequester.requestFocusWithRetry()
        } else {
            emptyStateFocusRequester.requestFocusWithRetry()
        }
    }

    // Down from the favorites always lands on the selected category: the 2D focus search would pick
    // the nearest item below, a grid channel under the right columns (the chips are short and on the left)
    val categoryFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    fun focusSelectedCategory() {
        scope.launch {
            val index = categories.indexOf(effectiveCategory).coerceAtLeast(0)
            if (categoriesState.layoutInfo.visibleItemsInfo.none { it.index == index }) {
                categoriesState.scrollToItem(index)
            }
            categoryFocus.requestFocusWithRetry()
        }
    }

    // Remote digits: open the channel of the typed number
    val numberEntry = rememberChannelNumberEntry(channels, onChannelSelected)
    BackHandler(enabled = numberEntry.isTyping) {
        numberEntry.cancel()
    }
    // Touch: Back ends a move even when the focus left the screen (the keys below need it)
    BackHandler(enabled = Device.isTouch && (movingChannelId != null || movingCategory != null)) {
        movingCategory = null
        endFavoriteMove()
    }

    // Card focused right now (key and channel), and the card showing the muted preview
    var focusedCard by remember { mutableStateOf<Pair<String, Channel>?>(null) }
    var previewKey by remember { mutableStateOf<String?>(null) }
    val previewAllowed = previewDelayMs != null && movingChannelId == null
    LaunchedEffect(focusedCard?.first, previewAllowed, previewDelayMs) {
        if (previewKey != null) {
            previewKey = null
            onPreviewChannel(null)
        }
        val (key, channel) = focusedCard ?: return@LaunchedEffect
        if (!previewAllowed) return@LaunchedEffect
        delay(previewDelayMs)
        previewKey = key
        onPreviewChannel(channel)
    }

    fun Modifier.trackFocus(key: String, channel: Channel): Modifier = this
        .then(if (key == focusTargetKey) Modifier.focusRequester(restoreFocusRequester) else Modifier)
        .onFocusChanged {
            if (it.isFocused) {
                lastFocusedKey = key
                focusedCard = key to channel
            } else if (focusedCard?.first == key) {
                focusedCard = null
            }
        }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (movingChannelId == null && hasContent && numberEntry.onKey(event)) return@onPreviewKeyEvent true
                // Search key of the remote (or keyboard): voice search directly
                if (movingChannelId == null && hasContent && event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_SEARCH) {
                    if (event.type == KeyEventType.KeyUp) onOpenSearch(true)
                    return@onPreviewKeyEvent true
                }
                // Category move mode: ← → move the chip, OK or Back confirm
                movingCategory?.let { moving ->
                    val code = event.nativeKeyEvent.keyCode
                    if (event.type == KeyEventType.KeyUp) {
                        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_BACK) {
                            movingCategory = null
                        }
                    } else if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        val step = if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else +1
                        onReorderCategories(Categories.moved(categories.drop(1 + listsByKey.size), moving, step))
                    }
                    return@onPreviewKeyEvent true
                }
                // In move mode, the arrows move the tile instead of moving the focus
                if (movingChannelId == null) return@onPreviewKeyEvent false
                val keyCode = event.nativeKeyEvent.keyCode
                val isConfirm = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER ||
                    keyCode == KeyEvent.KEYCODE_BACK
                if (event.type == KeyEventType.KeyUp) {
                    if (isConfirm) {
                        movingChannelId = null
                        focusRestoreRequest++
                    }
                    return@onPreviewKeyEvent true
                }
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> moveBy(-1)
                    KeyEvent.KEYCODE_DPAD_RIGHT -> moveBy(+1)
                    KeyEvent.KEYCODE_DPAD_UP -> moveBy(-favoriteColumns)
                    KeyEvent.KEYCODE_DPAD_DOWN -> moveBy(+favoriteColumns)
                }
                true
            }
            .padding(start = screenMargin(48.dp), end = screenMargin(48.dp), top = 22.dp, bottom = 8.dp) // TV Safe Area
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header: time and date, sync status, settings
            if (compact) CompactHomeHeader(
                hasContent = hasContent,
                isLoading = isLoading,
                loadError = loadError,
                streamSlots = streamSlots,
                updateAvailable = updateAvailable,
                onOpenGuide = onOpenGuide,
                onOpenVod = onOpenVod,
                mediaServers = mediaServers,
                onOpenMediaServer = onOpenMediaServer,
                onOpenRecordings = onOpenRecordings,
                onOpenSport = onOpenSport,
                onOpenSearch = onOpenSearch,
                onOpenSettings = onOpenSettings,
                castButton = castButton
            ) else Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                HeaderClock()

                Spacer(modifier = Modifier.weight(1f))

                if (isLoading && hasContent) {
                    CircularProgressIndicator(
                        color = TextSecondary,
                        strokeWidth = 1.5.dp,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = stringResource(R.string.home_syncing), fontSize = 12.sp, color = TextSecondary)
                    Spacer(modifier = Modifier.width(18.dp))
                } else if (loadError != null && hasContent) {
                    Text(
                        text = loadError.resolve(),
                        fontSize = 12.sp,
                        color = LiveRed.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        // Shrinks with the room left: the buttons on the right always stay on screen
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .widthIn(max = 420.dp)
                    )
                    Spacer(modifier = Modifier.width(18.dp))
                }

                streamSlots?.let { slots ->
                    StreamSlotsBadge(slots)
                    Spacer(modifier = Modifier.width(14.dp))
                }

                onOpenGuide?.let { openGuide ->
                    VodChip(label = stringResource(R.string.home_open_guide), selected = false, onClick = openGuide)
                    Spacer(modifier = Modifier.width(10.dp))
                }

                onOpenVod?.let { openVod ->
                    VodChip(label = stringResource(R.string.nav_vod), selected = false, onClick = { openVod(VodKind.MOVIE) })
                    Spacer(modifier = Modifier.width(10.dp))
                }
                onOpenMediaServer?.let { openServer ->
                    mediaServers.forEach { server ->
                        VodChip(label = stringResource(mediaServerLabel(server)), selected = false, onClick = { openServer(server) })
                        Spacer(modifier = Modifier.width(10.dp))
                    }
                }

                onOpenSport?.let { openSport ->
                    VodChip(label = stringResource(R.string.sport_title), selected = false, onClick = openSport)
                    Spacer(modifier = Modifier.width(10.dp))
                }

                onOpenRecordings?.let { openRecordings ->
                    VodChip(label = stringResource(R.string.recordings_screen_title), selected = false, onClick = openRecordings)
                    Spacer(modifier = Modifier.width(10.dp))
                }

                if (hasContent) {
                    RoundIconButton(
                        icon = Icons.Filled.Search,
                        contentDescription = stringResource(R.string.home_search),
                        onClick = { onOpenSearch(false) }
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                }

                if (Device.isTouch) {
                    castButton()
                    Spacer(modifier = Modifier.width(10.dp))
                }

                SettingsButton(updateAvailable = updateAvailable, onClick = onOpenSettings)
            }

            serverMessage?.let { ServerMessage(it) }

            if (isLoading && !hasContent) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(
                            color = TextSecondary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(36.dp)
                        )
                        Spacer(modifier = Modifier.height(18.dp))
                        Text(
                            text = stringResource(R.string.home_loading),
                            fontSize = 15.sp,
                            color = TextSecondary
                        )
                    }
                }
            } else if (!hasContent) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = if (compact) Modifier.fillMaxWidth() else Modifier.width(460.dp)
                    ) {
                        Text(
                            text = if (!hasSource) stringResource(R.string.home_welcome) else stringResource(R.string.home_no_channels),
                            fontSize = 24.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TextPrimary
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = when {
                                !hasSource -> stringResource(R.string.home_add_source_hint)
                                loadError != null -> loadError.resolve()
                                else -> stringResource(R.string.home_no_channels_hint)
                            },
                            fontSize = 14.sp,
                            color = TextSecondary,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                        MenuRow(
                            label = stringResource(R.string.home_open_settings),
                            icon = Icons.Filled.Settings,
                            onClick = onOpenSettings,
                            modifier = Modifier.focusRequester(emptyStateFocusRequester)
                        )
                        if (hasSource) {
                            MenuRow(
                                label = stringResource(R.string.home_retry),
                                icon = Icons.Filled.Refresh,
                                onClick = onRefresh
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (resume.isNotEmpty()) {
                        item(key = "resume") {
                            ResumeRow(
                                items = resume,
                                onOpen = onOpenResume,
                                actions = resumeActions,
                                myList = vodMyList,
                                collections = vodCollections
                            )
                        }
                    }
                    // SECTION 1: FAVORITES (2 rows x 4 columns)
                    item {
                        Column {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(bottom = 10.dp)
                            ) {
                                SectionLabel(text = if (hasFavorites) stringResource(R.string.home_favorites) else stringResource(R.string.home_featured))
                                if (movingChannelId != null) {
                                    Spacer(modifier = Modifier.width(14.dp))
                                    Text(
                                        text = stringResource(if (Device.isTouch) R.string.home_move_touch_hint else R.string.home_move_hint),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = AccentCyan
                                    )
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                favoriteChannels.chunked(favoriteColumns).forEachIndexed { rowIndex, favRow ->
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        for ((column, channel) in favRow.withIndex()) {
                                            val isMoving = channel.id == movingChannelId
                                            // No favorite below this one: Down goes to the categories
                                            val isBottom = (rowIndex + 1) * favoriteColumns + column >= favoriteChannels.size
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    // The other tiles fade out during a move
                                                    .alpha(if (movingChannelId != null && !isMoving) 0.45f else 1f)
                                            ) {
                                                FavoriteChannelCard(
                                                    channel = channel,
                                                    // During a move only a tap gets here (the remote keys move the tile)
                                                    onClick = { if (movingChannelId != null) touchMoveTo(channel) else onChannelSelected(channel) },
                                                    onLongClick = { if (movingChannelId != null) touchMoveTo(channel) else actionMenuChannel = channel },
                                                    isMoving = isMoving,
                                                    preview = if (previewKey == FAVORITE_KEY_PREFIX + channel.id) previewSurface else null,
                                                    modifier = Modifier
                                                        .then(if (isMoving) Modifier.focusRequester(movingFocus) else Modifier)
                                                        .trackFocus(FAVORITE_KEY_PREFIX + channel.id, channel)
                                                        .onPreviewKeyEvent { event ->
                                                            val down = event.type == KeyEventType.KeyDown &&
                                                                event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                                                            if (down && isBottom) focusSelectedCategory()
                                                            down && isBottom
                                                        }
                                                )
                                            }
                                        }
                                        repeat(favoriteColumns - favRow.size) {
                                            Spacer(modifier = Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // SECTION 2: CATEGORIES
                    item {
                        if (movingCategory != null) {
                            Text(
                                text = stringResource(if (Device.isTouch) R.string.home_move_category_touch_hint else R.string.home_move_category_hint),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AccentCyan,
                                modifier = Modifier.padding(top = 8.dp, start = 4.dp)
                            )
                        }
                        LazyRow(
                            state = categoriesState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                            contentPadding = PaddingValues(vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(categories) { category ->
                                DiscreteCategoryChip(
                                    text = when {
                                        category == ALL_CATEGORIES -> stringResource(R.string.home_category_all)
                                        category in listsByKey -> listsByKey.getValue(category).name
                                        else -> groupLabel(category)
                                    },
                                    isSelected = category == effectiveCategory,
                                    onClick = {
                                        // During a move only a tap gets here: the chip goes to the tapped place, a tap on it ends the move
                                        val moving = movingCategory
                                        when {
                                            moving == null -> selectedCategory = category
                                            category == moving || category == ALL_CATEGORIES || category in listsByKey -> movingCategory = null
                                            else -> onReorderCategories(
                                                Categories.moved(categories.drop(1 + listsByKey.size), moving, categories.indexOf(category) - categories.indexOf(moving))
                                            )
                                        }
                                    },
                                    onLongClick = if (category == ALL_CATEGORIES || category in listsByKey) null else ({ categoryMenu = category }),
                                    modifier = when (category) {
                                        movingCategory -> Modifier.focusRequester(categoryMoveFocus)
                                        effectiveCategory -> Modifier.focusRequester(categoryFocus)
                                        else -> Modifier
                                    }.alpha(if (movingCategory != null && category != movingCategory) 0.45f else 1f)
                                )
                            }
                        }
                    }

                    // SECTION 3: CHANNEL GRID (4 columns)
                    items(
                        channelRows,
                        // Stable key: already composed rows are reused on guide updates
                        key = { row -> "row:${row.first().id}" },
                        contentType = { "channelRow" }
                    ) { rowChannels ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            for (channel in rowChannels) {
                                Box(modifier = Modifier.weight(1f)) {
                                    CompactChannelCard(
                                        channel = channel,
                                        // During a move only a tap gets here: it ends the move
                                        onClick = { if (movingChannelId != null) endFavoriteMove() else onChannelSelected(channel) },
                                        onLongClick = { if (movingChannelId != null) endFavoriteMove() else actionMenuChannel = channel },
                                        preview = if (previewKey == LIST_KEY_PREFIX + channel.id) previewSurface else null,
                                        modifier = Modifier.trackFocus(LIST_KEY_PREFIX + channel.id, channel)
                                    )
                                }
                            }
                            repeat(channelColumns - rowChannels.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        ChannelNumberBadge(
            entry = numberEntry,
            channels = channels,
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 64.dp)
        )

        // Context menu on long press
        actionMenuChannel?.let { ch ->
            val isFav = favoriteIds.contains(ch.id) || ch.isFavorite
            // Movable if it holds one of the favorite slots of the grid and there are at least two favorites
            val canMove = movableCount > 1 && favorites.take(movableCount).any { it.id == ch.id }
            ChannelActionMenuDialog(
                channel = ch,
                isFavorite = isFav,
                onToggleFavorite = { onToggleFavorite(ch.id) },
                onHideChannel = { onHideChannel(ch.id) },
                loadStreams = { loadStreams(ch) },
                onSelectStream = { stream -> onSelectStream(ch, stream) },
                onMove = if (canMove) ({ movingChannelId = ch.id }) else null,
                automaticDescription = automaticStreamDescription(ch),
                lists = savedLists,
                onToggleInList = { listId -> onToggleInList(listId, ch) },
                onCreateList = { name -> onCreateList(name, ch) },
                onDismiss = {
                    actionMenuChannel = null
                    // Give the focus back to the grid (the original card may have disappeared if the channel was hidden)
                    focusRestoreRequest++
                }
            )
        }

        // Category menu (long press on its chip)
        categoryMenu?.let { category ->
            CategoryActionDialog(
                category = category,
                channelCount = channels.count { it.group == category },
                onHide = { onHideCategory(category) },
                isRenamed = isCategoryRenamed(category),
                onRename = { name -> onRenameCategory(category, name) },
                onMove = { movingCategory = category },
                onDismiss = {
                    categoryMenu = null
                    focusRestoreRequest++
                }
            )
        }
    }
}

/** Settings button, with a discreet accent dot when an app update is available. */
@Composable
internal fun SettingsButton(updateAvailable: Boolean, onClick: () -> Unit) {
    Box {
        RoundIconButton(
            icon = Icons.Filled.Settings,
            contentDescription = stringResource(
                if (updateAvailable) R.string.home_settings_update else R.string.home_settings
            ),
            onClick = onClick
        )
        if (updateAvailable) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(AccentCyan)
            )
        }
    }
}

/** Message of the Dispatcharr admin: read only, never focused (the remote goes on to the channels). */
@Composable
private fun ServerMessage(text: String) {
    Text(
        text = text,
        fontSize = 13.sp,
        color = TextPrimary,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .background(TextSecondary.copy(alpha = 0.14f), RoundedCornerShape(8.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp)
    )
}

/** Header of a phone: time, search and settings, then the guide, the movies and the sync status below them. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun CompactHomeHeader(
    hasContent: Boolean,
    isLoading: Boolean,
    loadError: UiText?,
    streamSlots: StreamSlots?,
    updateAvailable: Boolean,
    onOpenGuide: (() -> Unit)?,
    onOpenVod: ((VodKind) -> Unit)?,
    mediaServers: List<SourceType>,
    onOpenMediaServer: ((SourceType) -> Unit)?,
    onOpenRecordings: (() -> Unit)?,
    onOpenSport: (() -> Unit)?,
    onOpenSearch: (voice: Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    castButton: @Composable () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            HeaderClock()
            Spacer(modifier = Modifier.weight(1f))
            streamSlots?.let { slots ->
                StreamSlotsBadge(slots)
                Spacer(modifier = Modifier.width(10.dp))
            }
            if (hasContent) {
                RoundIconButton(
                    icon = Icons.Filled.Search,
                    contentDescription = stringResource(R.string.home_search),
                    onClick = { onOpenSearch(false) }
                )
                Spacer(modifier = Modifier.width(10.dp))
            }
            castButton()
            Spacer(modifier = Modifier.width(10.dp))
            SettingsButton(updateAvailable = updateAvailable, onClick = onOpenSettings)
        }
        val openGuide = onOpenGuide
        val syncing = isLoading && hasContent
        val error = loadError?.takeIf { hasContent }
        if (openGuide != null || onOpenVod != null || (onOpenMediaServer != null && mediaServers.isNotEmpty()) || onOpenRecordings != null || onOpenSport != null || syncing || error != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
            ) {
                openGuide?.let { VodChip(label = stringResource(R.string.home_open_guide), selected = false, onClick = it) }
                onOpenVod?.let { openVod ->
                    VodChip(label = stringResource(R.string.nav_vod), selected = false, onClick = { openVod(VodKind.MOVIE) })
                }
                onOpenMediaServer?.let { openServer ->
                    mediaServers.forEach { server -> VodChip(label = stringResource(mediaServerLabel(server)), selected = false, onClick = { openServer(server) }) }
                }
                onOpenSport?.let { VodChip(label = stringResource(R.string.sport_title), selected = false, onClick = it) }
                onOpenRecordings?.let { VodChip(label = stringResource(R.string.recordings_screen_title), selected = false, onClick = it) }
                if (syncing) {
                    CircularProgressIndicator(color = TextSecondary, strokeWidth = 1.5.dp, modifier = Modifier.size(12.dp))
                    Text(text = stringResource(R.string.home_syncing), fontSize = 12.sp, color = TextSecondary, maxLines = 1)
                } else if (error != null) {
                    Text(
                        text = error.resolve(),
                        fontSize = 12.sp,
                        color = LiveRed.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            }
        }
    }
}

/** Discreet time and date at the top of the home screen. */
@Composable
internal fun HeaderClock() {
    val clock = LocalClock.current
    val now by produceState(initialValue = LocalDateTime.now(clock)) {
        while (true) {
            value = LocalDateTime.now(clock)
            delay(5_000)
        }
    }
    val time = remember(now.hour, now.minute) { now.format(DateTimeFormatter.ofPattern("HH:mm")) }
    val locale = LocalConfiguration.current.locales[0]
    val datePattern = stringResource(R.string.home_date_pattern)
    val date = remember(now.toLocalDate(), locale, datePattern) {
        now.format(DateTimeFormatter.ofPattern(datePattern, locale))
            .replaceFirstChar { it.titlecase(locale) }
    }

    Row(verticalAlignment = Alignment.Bottom) {
        Text(
            text = time,
            fontSize = 26.sp,
            fontWeight = FontWeight.Light,
            color = TextPrimary
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = date,
            fontSize = 13.sp,
            color = TextSecondary,
            modifier = Modifier.padding(bottom = 4.dp)
        )
    }
}

/**
 * Discreet Dispatcharr slots indicator: green dot when a playback slot is free, red when all are
 * taken, followed by the number of free slots.
 */
@Composable
internal fun StreamSlotsBadge(slots: StreamSlots) {
    val description = stringResource(R.string.home_stream_slots, slots.free, slots.total)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(SurfaceDark)
            .padding(horizontal = 9.dp, vertical = 4.dp)
            .semantics(mergeDescendants = true) { contentDescription = description }
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(if (slots.free > 0) SlotFreeGreen else LiveRed)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = slots.free.toString(),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = TextSecondary
        )
    }
}
