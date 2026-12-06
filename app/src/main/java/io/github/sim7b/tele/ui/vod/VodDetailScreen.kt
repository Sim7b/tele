package io.github.sim7b.tele.ui.vod

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import io.github.sim7b.tele.R
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.produceState
import androidx.compose.material.icons.filled.Search
import io.github.sim7b.tele.data.subtitles.SubtitleQuery
import io.github.sim7b.tele.data.storage.VodCollection
import io.github.sim7b.tele.data.storage.VodProgress
import io.github.sim7b.tele.data.vod.VodDetails
import io.github.sim7b.tele.data.vod.VodEpisode
import io.github.sim7b.tele.data.vod.VodKind
import io.github.sim7b.tele.data.vod.VodLanguages
import io.github.sim7b.tele.data.vod.VodRows
import io.github.sim7b.tele.data.vod.VodTitle
import io.github.sim7b.tele.data.vod.VodVersion
import io.github.sim7b.tele.ui.components.glass
import io.github.sim7b.tele.ui.components.LocalImmersive
import io.github.sim7b.tele.ui.components.AdaptiveButtonRow
import io.github.sim7b.tele.ui.components.FadeInImage
import io.github.sim7b.tele.ui.components.ImageKind
import io.github.sim7b.tele.ui.components.LocalScreen
import io.github.sim7b.tele.ui.components.MenuRow
import io.github.sim7b.tele.ui.components.SelectionDot
import androidx.compose.material.icons.automirrored.filled.List
import io.github.sim7b.tele.ui.components.screenMargin
import io.github.sim7b.tele.ui.components.touchClick
import io.github.sim7b.tele.ui.components.ProgressLine
import io.github.sim7b.tele.ui.components.SectionLabel
import io.github.sim7b.tele.ui.components.Tag
import io.github.sim7b.tele.ui.components.focusRing
import io.github.sim7b.tele.ui.components.requestFocusWithRetry
import io.github.sim7b.tele.ui.theme.AccentCyan
import io.github.sim7b.tele.ui.theme.LocalAppColors
import io.github.sim7b.tele.ui.theme.SurfaceCard
import io.github.sim7b.tele.ui.theme.SurfaceDark
import io.github.sim7b.tele.ui.theme.TextPrimary
import io.github.sim7b.tele.ui.theme.TextSecondary

/**
 * Sheet of a movie or a series: wide image, poster, year, duration, genres, rating, summary, play /
 * resume / my list, then the chosen file's quality, audio and subtitles (as the provider describes them);
 * for a series, its seasons and episodes.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun VodDetailScreen(
    title: VodTitle,
    details: VodDetails?,
    loadFailed: Boolean,
    progress: Map<String, VodProgress>,
    inMyList: Boolean,
    collections: List<VodCollection>,
    onPlay: (VodPlayRequest) -> Unit,
    onToggleMyList: () -> Unit,
    onToggleCollection: (collectionId: String) -> Unit,
    onCreateCollection: (name: String) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    // Episode marked watched (true) or unwatched, by its progress key
    onSetEpisodeWatched: (episodeKey: String, watched: Boolean) -> Unit = { _, _ -> },
    subtitles: VodSubtitles? = null,
    // Trailer (its YouTube id) opened in the YouTube app
    onPlayTrailer: (String) -> Unit = {},
    // The languages of the title were measured on the server (Télé API plugin), not estimated from the names
    languagesMeasured: Boolean = false,
    // Titles of the library that may also please (TMDB recommendations, then similar titles), and opening one
    related: List<VodTitle> = emptyList(),
    onOpenTitle: (VodTitle) -> Unit = {},
    // Season shown at first, by its number (asked by voice): else the one of the next episode
    initialSeason: Int? = null
) {
    BackHandler(onBack = onBack)
    val compact = LocalScreen.current.compact
    val shown = details?.title ?: title
    val playFocus = remember { FocusRequester() }
    // The first composition of a sheet can be slow: up to 2 s to take the focus
    LaunchedEffect(Unit) { playFocus.requestFocusWithRetry(attempts = 40) }

    var versionIndex by rememberSaveable(title.key) { mutableIntStateOf(0) }
    val versions = details?.versions.orEmpty()
    val version = versions.getOrNull(versionIndex) ?: versions.firstOrNull()
    // Series: the file chosen for an episode, the like of which is played for the others (same source and quality)
    var preferredFile by remember(title.key) { mutableStateOf<VodVersion?>(null) }
    // Choice of the file: of the movie, of the episode to play, or of an episode (its menu, then played at once)
    var pickingFile by remember { mutableStateOf(false) }
    var pickingEpisodeFile by remember { mutableStateOf<VodEpisode?>(null) }
    val seasons = details?.seasons.orEmpty()
    var seasonIndex by rememberSaveable(title.key) { mutableIntStateOf(-1) }
    var focusedEpisode by remember(title.key) { mutableStateOf<VodEpisode?>(null) }
    var pickingCollections by remember { mutableStateOf(false) }
    var episodeMenu by remember { mutableStateOf<VodEpisode?>(null) }
    // OpenSubtitles search open for a movie or an episode (its key and query)
    var subtitleTarget by remember { mutableStateOf<Pair<String, SubtitleQuery>?>(null) }
    var downloadedToken by remember { mutableIntStateOf(0) }
    val inSomeCollection = inMyList || collections.any { title.key in it.titleKeys }

    // Series: the episode to play (the one in progress, else the one after the last watched, else the first)
    val episodes = seasons.flatMap { it.episodes }
    val nextEpisode = remember(episodes, progress) { nextEpisode(title.key, episodes, progress) }
    val askedSeason = initialSeason?.let { asked -> seasons.indexOfFirst { it.number == asked } }?.takeIf { it >= 0 }
    val currentSeason = if (seasonIndex >= 0) seasonIndex else askedSeason ?: seasons.indexOfFirst { it.number == nextEpisode?.season }.coerceAtLeast(0)

    val moviePosition = progress[title.key]?.takeIf { !it.finished && it.positionMs > 0 }
    val episodePosition = nextEpisode?.let { progress[VodRows.progressKey(title.key, it.key)] }?.takeIf { !it.finished && it.positionMs > 0 }
    val resumeAt = if (title.kind == VodKind.MOVIE) moviePosition else episodePosition

    fun request(episode: VodEpisode?, files: List<VodVersion>, chosen: VodVersion?, fromStart: Boolean): VodPlayRequest? {
        val key = VodRows.progressKey(title.key, episode?.key)
        val position = if (fromStart) 0L else progress[key]?.takeIf { !it.finished }?.positionMs ?: 0L
        return playRequest(shown, title.key, episode, files, chosen, position)
    }

    // Subtitles downloaded for the movie, or for the episode shown under the episodes
    val shownEpisode = focusedEpisode ?: nextEpisode
    val downloadedKey = if (title.kind == VodKind.MOVIE) title.key else shownEpisode?.let { VodRows.progressKey(title.key, it.key) }
    val downloaded by produceState(emptyList<String>(), downloadedKey, downloadedToken) {
        value = downloadedKey?.let { key -> subtitles?.cached?.invoke(key)?.map { it.language }?.distinct() }.orEmpty()
    }

    fun play(fromStart: Boolean) {
        val playRequest = if (title.kind == VodKind.MOVIE) {
            request(null, versions, version, fromStart)
        } else {
            nextEpisode?.let { request(it, it.versions, matchingVersion(it.versions, preferredFile), fromStart) }
        }
        playRequest?.let(onPlay)
    }
    // The files offered by the "File" button: the movie's, or the episode to play
    val buttonFiles = if (title.kind == VodKind.MOVIE) versions else nextEpisode?.versions.orEmpty()
    val buttonFile = if (title.kind == VodKind.MOVIE) version else nextEpisode?.let { matchingVersion(it.versions, preferredFile) ?: it.versions.firstOrNull() }
    // Sources of the title known before its sheet loads: the button is there at once, its files listed once loaded
    val sourceCount = remember(title) { title.entries.distinctBy { it.sourceId to it.providerId }.size }
    val sourcesPending = details == null && !loadFailed && sourceCount > 1
    LaunchedEffect(loadFailed) { if (loadFailed && buttonFile == null) pickingFile = false }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(LocalAppColors.current.background)
    ) {
        shown.backdropUrl?.let { url ->
            FadeInImage(url = url, contentDescription = null, modifier = Modifier.fillMaxSize(), alpha = 0.32f)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, LocalAppColors.current.background), startY = 200f))
            )
        }

        LazyColumn(
            contentPadding = PaddingValues(start = screenMargin(48.dp), end = screenMargin(48.dp), top = 36.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            item {
                Row {
                    Box(
                        modifier = Modifier
                            // Phone: smaller poster, the text keeps some room
                            .width(if (compact) 96.dp else 150.dp)
                            .height(if (compact) 144.dp else 225.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(SurfaceCard)
                    ) {
                        FadeInImage(url = shown.posterUrl, contentDescription = shown.title, modifier = Modifier.fillMaxSize(), kind = ImageKind.POSTER)
                    }
                    Spacer(modifier = Modifier.width(if (compact) 16.dp else 26.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = shown.title, fontSize = if (compact) 22.sp else 28.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                            val meta = listOfNotNull(
                                shown.year?.toString(),
                                durationLabel(details?.durationSecs),
                                if (title.kind == VodKind.SERIES && seasons.isNotEmpty()) pluralStringResource(R.plurals.vod_seasons, seasons.size, seasons.size) else null,
                                if (title.kind == VodKind.SERIES && episodes.isNotEmpty()) pluralStringResource(R.plurals.vod_episodes, episodes.size, episodes.size) else null,
                                shown.genres.take(3).joinToString(", ").ifBlank { null }
                            ).joinToString(" · ")
                            Text(text = meta, fontSize = 14.sp, color = TextSecondary)
                            shown.rating?.let {
                                Spacer(modifier = Modifier.width(12.dp))
                                RatingText(rating = it, fontSize = 14)
                            }
                        }
                        details?.director?.let {
                            Text(text = stringResource(R.string.vod_director, it), fontSize = 13.sp, color = TextSecondary, modifier = Modifier.padding(top = 4.dp))
                        }
                        shown.plot?.let {
                            Text(
                                text = it,
                                fontSize = 14.sp,
                                color = TextPrimary.copy(alpha = 0.85f),
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .padding(top = 12.dp)
                                    .fillMaxWidth(0.85f)
                            )
                        }
                        // Phone: the buttons wrap on several lines
                        AdaptiveButtonRow(wrap = compact, modifier = Modifier.padding(top = 16.dp)) {
                            VodButton(
                                label = resumeAt?.let { stringResource(R.string.vod_resume, positionLabel(it.positionMs)) }
                                    ?: if (title.kind == VodKind.SERIES && nextEpisode != null) "${stringResource(R.string.vod_play)} · ${episodeShort(nextEpisode)}" else stringResource(R.string.vod_play),
                                icon = Icons.Filled.PlayArrow,
                                primary = true,
                                onClick = { play(fromStart = false) },
                                modifier = Modifier.focusRequester(playFocus)
                            )
                            if (resumeAt != null) {
                                VodButton(label = stringResource(R.string.vod_restart), icon = Icons.Filled.Refresh, onClick = { play(fromStart = true) })
                            }
                            // Several files: which one to play
                            if (buttonFiles.size > 1 && buttonFile != null) {
                                VodButton(
                                    label = stringResource(R.string.vod_file_button, versionLabel(buttonFile)),
                                    icon = Icons.AutoMirrored.Filled.List,
                                    onClick = { pickingFile = true }
                                )
                            } else if (sourcesPending) {
                                VodButton(
                                    label = stringResource(R.string.vod_file_button, pluralStringResource(R.plurals.vod_sources, sourceCount, sourceCount)),
                                    icon = Icons.AutoMirrored.Filled.List,
                                    onClick = { pickingFile = true }
                                )
                            }
                            VodButton(
                                label = stringResource(R.string.vod_add_to),
                                icon = if (inSomeCollection) Icons.Filled.Check else Icons.Filled.Add,
                                onClick = { pickingCollections = true }
                            )
                            details?.trailerKey?.let { key ->
                                VodButton(label = stringResource(R.string.vod_trailer), icon = Icons.Filled.PlayArrow, onClick = { onPlayTrailer(key) })
                            }
                            if (title.kind == VodKind.MOVIE && subtitles?.canSearch == true) {
                                VodButton(
                                    label = stringResource(R.string.subtitles_button),
                                    icon = Icons.Filled.Search,
                                    onClick = { subtitleTarget = title.key to subtitleQuery(shown, null) }
                                )
                            }
                            if (details == null && !loadFailed) {
                                CircularProgressIndicator(color = AccentCyan, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                                Text(text = stringResource(R.string.vod_loading_details), fontSize = 12.sp, color = TextSecondary)
                            }
                            if (loadFailed) {
                                VodButton(label = stringResource(R.string.vod_refresh), icon = Icons.Filled.Refresh, onClick = onRetry)
                            }
                        }
                    }
                }
            }

            // Movie: the chosen file, its audio and subtitles
            if (title.kind == VodKind.MOVIE && details != null) {
                item {
                    if (versions.isEmpty()) {
                        Text(text = stringResource(R.string.vod_no_files), fontSize = 13.sp, color = TextSecondary)
                    } else {
                        FileInfo(versions = versions, selected = versionIndex.coerceIn(0, versions.lastIndex), estimated = title.languages, measured = languagesMeasured, downloaded = downloaded)
                    }
                }
            }

            // Series: seasons, then the episodes of the chosen season
            if (title.kind == VodKind.SERIES && seasons.isNotEmpty()) {
                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(seasons) { index, season ->
                            VodChip(
                                label = if (season.number == 0) stringResource(R.string.vod_specials) else stringResource(R.string.vod_season, season.number),
                                selected = index == currentSeason,
                                onClick = { seasonIndex = index }
                            )
                        }
                    }
                }
                item {
                    val season = seasons.getOrNull(currentSeason)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(end = 24.dp)) {
                        items(season?.episodes.orEmpty(), key = { it.key }) { episode ->
                            EpisodeCard(
                                episode = episode,
                                progress = progress[VodRows.progressKey(title.key, episode.key)],
                                onFocused = { focusedEpisode = episode },
                                onClick = { request(episode, episode.versions, matchingVersion(episode.versions, preferredFile), fromStart = false)?.let(onPlay) },
                                onLongClick = { episodeMenu = episode }
                            )
                        }
                    }
                }
                item {
                    val episode = shownEpisode
                    if (episode != null) {
                        Column {
                            Text(
                                text = episodeLabel(episode),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = TextPrimary
                            )
                            episode.plot?.let {
                                Text(text = it, fontSize = 13.sp, color = TextSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp).fillMaxWidth(0.8f))
                            }
                            if (episode.versions.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(12.dp))
                                val chosen = matchingVersion(episode.versions, preferredFile)
                                FileInfo(
                                    versions = episode.versions,
                                    selected = chosen?.let { episode.versions.indexOf(it) }?.takeIf { it >= 0 } ?: 0,
                                    estimated = title.languages,
                                    measured = languagesMeasured,
                                    downloaded = downloaded
                                )
                                // Several files: chosen here, not only from the menu of the episode
                                if (episode.versions.size > 1) {
                                    Spacer(modifier = Modifier.height(10.dp))
                                    VodButton(
                                        label = stringResource(R.string.vod_file_button, versionLabel(chosen ?: episode.versions.first())),
                                        icon = Icons.AutoMirrored.Filled.List,
                                        onClick = { pickingEpisodeFile = episode }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            details?.cast?.takeIf { it.isNotEmpty() }?.let { cast ->
                item {
                    Column {
                        SectionLabel(text = stringResource(R.string.vod_cast))
                        Text(text = cast.joinToString(" · "), fontSize = 13.sp, color = TextSecondary, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
            if (related.isNotEmpty()) {
                item(key = "related") {
                    PosterRow(
                        label = stringResource(R.string.vod_related),
                        titles = related,
                        progress = emptyMap(),
                        onOpenTitle = onOpenTitle,
                        findPoster = null
                    )
                }
            }
        }
    }

    episodeMenu?.let { episode ->
        val key = VodRows.progressKey(title.key, episode.key)
        val state = progress[key]
        val firstFocus = remember { FocusRequester() }
        LaunchedEffect(Unit) { firstFocus.requestFocusWithRetry() }
        VodDialogFrame(title = episodeLabel(episode), onDismiss = { episodeMenu = null }) {
            val watched = state?.finished == true
            MenuRow(
                label = stringResource(if (watched) R.string.vod_menu_mark_unwatched else R.string.vod_menu_mark_watched),
                icon = Icons.Filled.Check,
                onClick = {
                    onSetEpisodeWatched(key, !watched)
                    episodeMenu = null
                },
                modifier = Modifier.focusRequester(firstFocus)
            )
            if (episode.versions.size > 1) {
                MenuRow(
                    label = stringResource(R.string.vod_menu_choose_file),
                    icon = Icons.AutoMirrored.Filled.List,
                    onClick = {
                        episodeMenu = null
                        pickingEpisodeFile = episode
                    }
                )
            }
            if (subtitles?.canSearch == true) {
                MenuRow(
                    label = stringResource(R.string.subtitles_search),
                    icon = Icons.Filled.Search,
                    onClick = {
                        subtitleTarget = key to subtitleQuery(shown, episode)
                        episodeMenu = null
                    }
                )
            }
            if (state != null && !state.finished && state.positionMs > 0) {
                MenuRow(
                    label = stringResource(R.string.vod_menu_remove_continue),
                    icon = Icons.Filled.Refresh,
                    onClick = {
                        onSetEpisodeWatched(key, false)
                        episodeMenu = null
                    }
                )
            }
        }
    }

    subtitleTarget?.let { (itemKey, query) ->
        val source = subtitles ?: return@let
        VodDialogFrame(title = stringResource(R.string.subtitles_search_title), onDismiss = { subtitleTarget = null }) {
            SubtitleSearchList(
                search = { all -> source.search(query, all) },
                download = { result -> source.download(itemKey, result) },
                onDownloaded = {
                    subtitleTarget = null
                    downloadedToken++
                },
                remaining = source.remaining,
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)
            )
        }
    }

    if (pickingFile && buttonFile != null) {
        FilePickerDialog(
            files = buttonFiles,
            selected = buttonFile,
            estimated = title.languages,
            measured = languagesMeasured,
            onSelect = { file ->
                if (title.kind == VodKind.MOVIE) versionIndex = versions.indexOf(file).coerceAtLeast(0) else preferredFile = file
                pickingFile = false
            },
            onDismiss = { pickingFile = false }
        )
    }
    // Asked before the sheet is loaded: its files are listed as soon as they are
    if (pickingFile && buttonFile == null && details == null) {
        VodDialogFrame(title = stringResource(R.string.vod_file_choose_title), onDismiss = { pickingFile = false }) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 12.dp)) {
                CircularProgressIndicator(color = AccentCyan, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(10.dp))
                Text(text = stringResource(R.string.vod_loading_details), fontSize = 13.sp, color = TextSecondary)
            }
        }
    }
    pickingEpisodeFile?.let { episode ->
        FilePickerDialog(
            files = episode.versions,
            selected = matchingVersion(episode.versions, preferredFile) ?: episode.versions.first(),
            estimated = title.languages,
            measured = languagesMeasured,
            onSelect = { file ->
                // Kept for the next episodes, and this one played at once
                preferredFile = file
                pickingEpisodeFile = null
                request(episode, episode.versions, file, fromStart = false)?.let(onPlay)
            },
            onDismiss = { pickingEpisodeFile = null }
        )
    }

    if (pickingCollections) {
        CollectionPickerDialog(
            collections = collections,
            titleKey = title.key,
            inMyList = inMyList,
            onToggleMyList = onToggleMyList,
            onToggle = onToggleCollection,
            onCreate = onCreateCollection,
            onDismiss = { pickingCollections = false }
        )
    }
}

/** Quality, audio and subtitles of the file to play (the "File" button chooses it when there are several). */
@Composable
private fun FileInfo(
    versions: List<VodVersion>,
    selected: Int,
    estimated: VodLanguages = VodLanguages(),
    measured: Boolean = false,
    // Languages of the subtitles downloaded from OpenSubtitles
    downloaded: List<String> = emptyList()
) {
    val version = versions[selected]
    val fileBlock: @Composable (Modifier) -> Unit = { modifier ->
        InfoBlock(title = stringResource(R.string.vod_version), modifier = modifier) {
            Text(text = versionLabel(version), fontSize = 13.sp, color = TextPrimary)
            Text(text = version.name, fontSize = 12.sp, color = TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (versions.size > 1) {
                Text(text = pluralStringResource(R.plurals.vod_versions, versions.size, versions.size), fontSize = 12.sp, color = TextSecondary)
            }
        }
    }
    val audioBlock: @Composable (Modifier) -> Unit = { modifier ->
        InfoBlock(title = stringResource(R.string.vod_audio), modifier = modifier) {
            ValueList(audioLabels(version, estimated, measured))
        }
    }
    val subtitlesBlock: @Composable (Modifier) -> Unit = { modifier ->
        InfoBlock(title = stringResource(R.string.vod_subtitles), modifier = modifier) {
            ValueList(
                downloaded.map { stringResource(R.string.subtitles_online_label, languageName(it) ?: it) } +
                    subtitleLabels(version, estimated, measured)
            )
        }
    }
    // Phone: one block under the other
    if (LocalScreen.current.compact) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            fileBlock(Modifier.fillMaxWidth())
            audioBlock(Modifier.fillMaxWidth())
            subtitlesBlock(Modifier.fillMaxWidth())
        }
    } else {
        // The three blocks as high as the tallest one
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max)) {
            fileBlock(Modifier.weight(1.2f).fillMaxHeight())
            audioBlock(Modifier.weight(1f).fillMaxHeight())
            subtitlesBlock(Modifier.weight(1f).fillMaxHeight())
        }
    }
}

@Composable
private fun ValueList(values: List<String>) {
    if (values.isEmpty()) {
        Text(text = stringResource(R.string.vod_not_specified), fontSize = 12.sp, color = TextSecondary)
    } else {
        values.forEach { Text(text = it, fontSize = 13.sp, color = TextPrimary, modifier = Modifier.padding(bottom = 2.dp)) }
    }
}

@Composable
private fun InfoBlock(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(SurfaceDark.copy(alpha = 0.9f))
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        SectionLabel(text = title, modifier = Modifier.padding(bottom = 8.dp))
        content()
    }
}

/**
 * Choice of the file to play among [files]: each with its quality and source, its name as given by the provider,
 * its audio languages and subtitles. OK chooses it.
 */
@Composable
internal fun FilePickerDialog(
    files: List<VodVersion>,
    selected: VodVersion,
    estimated: VodLanguages,
    measured: Boolean = false,
    onSelect: (VodVersion) -> Unit,
    onDismiss: () -> Unit
) {
    val selectedFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { selectedFocus.requestFocusWithRetry() }
    VodDialogFrame(title = stringResource(R.string.vod_file_choose_title), onDismiss = onDismiss) {
        LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
            items(files) { file ->
                val details = listOfNotNull(
                    file.name.takeIf { it.isNotBlank() && it != versionLabel(file) },
                    audioLabels(file, estimated, measured).take(3).joinToString(", ").ifBlank { null }?.let { stringResource(R.string.vod_file_audio, it) },
                    subtitleLabels(file, estimated, measured).take(3).joinToString(", ").ifBlank { null }?.let { stringResource(R.string.vod_file_subtitles, it) },
                    file.bitrateKbps?.let { "%.1f Mb/s".format(it / 1000f) }
                ).joinToString("  ·  ")
                MenuRow(
                    label = versionLabel(file),
                    subtitle = details.ifBlank { null },
                    leading = { focused -> SelectionDot(selected = file == selected, focused = focused) },
                    onClick = { onSelect(file) },
                    modifier = if (file == selected) Modifier.focusRequester(selectedFocus) else Modifier
                )
            }
        }
    }
}

/** "4K HEVC HDR · Maison" / "1080p · Liste": the quality always said, "Quality unknown" when nothing tells it. */
@Composable
internal fun versionLabel(version: VodVersion): String =
    listOfNotNull(version.qualityLabel ?: stringResource(R.string.vod_quality_unknown), version.sourceName.ifBlank { null }).joinToString(" · ")

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun EpisodeCard(episode: VodEpisode, progress: VodProgress?, onFocused: () -> Unit, onClick: () -> Unit, onLongClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    LaunchedEffect(focused) { if (focused) onFocused() }
    val shape = RoundedCornerShape(8.dp)
    Column(modifier = Modifier.width(220.dp)) {
        Surface(
            onClick = onClick,
            onLongClick = onLongClick,
            interactionSource = interactionSource,
            modifier = Modifier
                .width(220.dp)
                .height(124.dp)
                .touchClick(onClick, onLongClick),
            shape = ClickableSurfaceDefaults.shape(shape = shape),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
            border = focusRing(shape),
            colors = ClickableSurfaceDefaults.colors(containerColor = SurfaceCard, focusedContainerColor = SurfaceCard)
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (episode.stillUrl != null) {
                    FadeInImage(url = episode.stillUrl, contentDescription = null, modifier = Modifier.fillMaxSize())
                } else {
                    Text(
                        text = stringResource(R.string.vod_episode, episode.number),
                        fontSize = 14.sp,
                        color = TextSecondary,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
                if (progress?.finished == true) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color.Black.copy(alpha = 0.6f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(text = stringResource(R.string.vod_watched), fontSize = 10.sp, color = Color.White)
                    }
                } else if (progress != null && progress.positionMs > 0) {
                    ProgressLine(progress = progress.fraction, height = 3.dp, modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth())
                }
            }
        }
        Text(
            text = episodeLabel(episode),
            fontSize = 12.sp,
            color = if (focused) TextPrimary else TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp)
        )
        val file = episode.versions.firstOrNull()
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
            durationLabel(episode.durationSecs)?.let { Text(text = it, fontSize = 11.sp, color = TextSecondary) }
            file?.qualityLabel?.let {
                Spacer(modifier = Modifier.width(6.dp))
                Tag(text = it)
            }
        }
    }
}

/** "5. Broken to the Fist", or "Episode 5" without a title. */
@Composable
private fun episodeLabel(episode: VodEpisode): String =
    if (episode.title.isBlank()) stringResource(R.string.vod_episode, episode.number) else "${episode.number}. ${episode.title}"

@Composable
private fun episodeShort(episode: VodEpisode): String = "S${episode.season} " + stringResource(R.string.vod_episode_short, episode.number)

/** Episode in progress (the latest), else the one after the last watched, else the first. */
internal fun nextEpisode(titleKey: String, episodes: List<VodEpisode>, progress: Map<String, VodProgress>): VodEpisode? {
    if (episodes.isEmpty()) return null
    val ordered = watchingOrder(episodes)
    val withProgress = ordered.mapNotNull { episode -> progress[VodRows.progressKey(titleKey, episode.key)]?.let { episode to it } }
    withProgress.filter { !it.second.finished && it.second.positionMs > 0 }.maxByOrNull { it.second.updatedAt }?.let { return it.first }
    val lastWatched = withProgress.filter { it.second.finished }.maxByOrNull { it.second.updatedAt }?.first ?: return ordered.first()
    val index = ordered.indexOf(lastWatched)
    return ordered.getOrNull(index + 1) ?: ordered.first()
}

/** Pill button of the sheet; [primary] is filled at rest. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun VodButton(label: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = false) {
    val shape = RoundedCornerShape(50)
    // As everywhere: white when focused; immersive style: the others in glass over the picture
    val glass = LocalImmersive.current && !primary
    Surface(
        onClick = onClick,
        modifier = modifier
            .then(if (glass) Modifier.glass(shape) else Modifier)
            .touchClick(onClick),
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = when {
                primary -> TextPrimary.copy(alpha = 0.9f)
                glass -> Color.Transparent
                else -> SurfaceDark
            },
            contentColor = if (primary) LocalAppColors.current.background else TextPrimary,
            focusedContainerColor = TextPrimary,
            focusedContentColor = LocalAppColors.current.background
        )
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 14.dp, end = 18.dp, top = 9.dp, bottom = 9.dp)) {
            Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(text = label, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
        }
    }
}
