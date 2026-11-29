package io.github.sim7b.tele.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.cast.Cast
import androidx.media3.cast.CastParams
import androidx.media3.cast.MediaItemConverter
import androidx.media3.cast.RemoteCastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaMetadata as CastMetadata
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.images.WebImage
import io.github.sim7b.tele.R
import io.github.sim7b.tele.data.UiText
import io.github.sim7b.tele.data.remote.ApiKeyAuth
import io.github.sim7b.tele.data.remote.ApiKeyInterceptor
import io.github.sim7b.tele.data.remote.HttpClients
import io.github.sim7b.tele.data.subtitles.ExternalSubtitle
import java.util.concurrent.TimeUnit
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Actual technical information of the stream (null until ExoPlayer knows it).
 */
data class StreamInfo(
    val resolution: String? = null,
    val fps: Float? = null,
    val videoCodec: String? = null,
    val audioCodec: String? = null,
    val audioChannels: Int? = null,
    val bitrateKbps: Int? = null
)

/**
 * What the playback statistics show: the picture and sound decoded, the bitrate of the video, the
 * bandwidth measured, the buffer ahead and the frames dropped since the stream started.
 */
data class PlaybackStats(
    val resolution: String?,
    val fps: Float?,
    val videoCodec: String?,
    val audioCodec: String?,
    val videoBitrateKbps: Int?,
    val bandwidthKbps: Int?,
    val bufferMs: Long,
    val droppedFrames: Int
)

/** Automatic reconnection in progress after the stream dropped: retry [attempt] of [maxAttempts]. */
data class Reconnection(val attempt: Int, val maxAttempts: Int)

/** An audio or subtitle track of the stream: [groupIndex] / [trackIndex] in the player tracks. */
data class TrackChoice(
    val groupIndex: Int,
    val trackIndex: Int,
    val language: String?,
    val label: String?,
    val channelCount: Int?,
    val selected: Boolean
)

/** What the Chromecast shows on the TV while it plays a stream: [title], [subtitle] (program) and [artworkUrl] (logo, poster). */
data class CastInfo(val title: String, val subtitle: String? = null, val artworkUrl: String? = null)

/** Audio and subtitle tracks of the current stream; [subtitlesOn] false when no subtitle is shown. */
data class PlaybackTracks(
    val audio: List<TrackChoice> = emptyList(),
    val subtitles: List<TrackChoice> = emptyList(),
    val subtitlesOn: Boolean = false
)

/**
 * Plays the streams with ExoPlayer; with [castEnabled] (phones and tablets), on a Chromecast while a Cast
 * session is open: the app is then only the remote, nothing is played on the device.
 */
@OptIn(UnstableApi::class)
class TvPlayerManager(private val context: Context, castEnabled: Boolean = false) {

    private var exoPlayer: ExoPlayer? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _playingUrl = MutableStateFlow<String?>(null)
    /** Address being played or started (the next stream after a failure): what the server says of it while it starts. */
    val playingUrl: StateFlow<String?> = _playingUrl.asStateFlow()
    private var currentUrl: String? = null
        set(value) {
            field = value
            _playingUrl.value = value
        }
    // Next streams to try when the current one fails for good (automatic choice by quality)
    private val fallbackUrls = ArrayDeque<String>()
    private var currentUserAgent: String? = null
    @Volatile
    private var currentAuths: List<ApiKeyAuth> = emptyList()

    /**
     * Player HTTP client, derived from the shared client (TLS connections reused from one channel to the next).
     * The API key is added by a network interceptor, run on each redirect: it is only sent
     * to the origin of the Dispatcharr server, never to the provider it redirects to.
     */
    private val streamHttpClient = HttpClients.base.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .addInterceptor(DispatcharrStartTimeout)
        .addNetworkInterceptor(ApiKeyInterceptor { request -> currentAuths.firstOrNull { it.appliesTo(request.url) } })
        .build()

    // TS: non-IDR keyframes (common in IPTV) are enough to show the first frame sooner
    private val extractorsFactory = DefaultExtractorsFactory()
        .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES)
    private var retryCount = 0
    // Muted home preview in progress (see preview)
    private var previewing = false
    // The current stream got "no free connection" (HTTP 503) once already: the next one goes to the next stream
    private var noFreeConnectionRetried = false
    // Called with the stream URL on its first "no free connection": closes the sessions this TV left open on the
    // server (the attempt after the pause can then take their connection)
    var onNoFreeConnection: ((url: String) -> Unit)? = null
    // The current stream has played at least once: a drop gets more (and visible) reconnection attempts
    private var hasPlayed = false
    // HLS playlist served without the .m3u8 extension: detected when the progressive extractors reject it
    private var forceHls = false
    // Start of the current channel switch (measures the time to the first frame)
    private var zapStartedAt = 0L
    // Movie or episode (not a live stream): played from this position, and resumed where it stopped on a retry
    private var vodStartMs: Long? = null
    // Subtitle files added to the movie or episode (OpenSubtitles), and the one to show once loaded
    private var externalSubtitles: List<ExternalSubtitle> = emptyList()
    private var pendingSubtitleId: String? = null
    private val retryRunnable = Runnable { prepareCurrent() }
    // Stuck loading with no error (stream frozen at the provider): the next stream, else a new attempt
    private val stallRunnable = Runnable { onStalled() }
    // Shown on the TV by the Chromecast
    private var castInfo: CastInfo? = null
    // Streams of the current channel before they were ordered for the Chromecast
    private var beforeCast: List<String>? = null
    // Loudness of the decoded sound (evened out, night mode)
    private val levelingEffect = AudioLevelingEffect()
    private var audioLeveling = AudioLeveling.OFF
    // The stream asked of the Chromecast has not failed yet (its error is handled once)
    private var castActive = false
    // The Chromecast played the stream asked of it
    private var castStarted = false
    private val castTimeoutRunnable = Runnable { if (!castStarted) castFailed() }

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<UiText?>(null)
    val error: StateFlow<UiText?> = _error.asStateFlow()

    private val _streamInfo = MutableStateFlow(StreamInfo())
    val streamInfo: StateFlow<StreamInfo> = _streamInfo.asStateFlow()

    // Playback statistics shown over the picture (for this session), and the frames dropped by the stream
    private val _showStats = MutableStateFlow(false)
    val showStats: StateFlow<Boolean> = _showStats.asStateFlow()
    @Volatile
    private var droppedFrames = 0

    fun toggleStats() {
        _showStats.value = !_showStats.value
    }

    /** Statistics of the stream playing on the TV, null when nothing plays (to call on the main thread). */
    fun playbackStats(): PlaybackStats? {
        val player = exoPlayer ?: return null
        if (player.playbackState == Player.STATE_IDLE) return null
        val video = player.videoFormat
        val audio = player.audioFormat
        return PlaybackStats(
            resolution = video?.takeIf { it.width > 0 && it.height > 0 }?.let { "${it.width}x${it.height}" },
            fps = video?.frameRate?.takeIf { it > 0f },
            videoCodec = video?.let { codecLabel(it) },
            audioCodec = audio?.let { codecLabel(it) },
            videoBitrateKbps = (video?.bitrate ?: Format.NO_VALUE).takeIf { it > 0 }?.div(1000),
            bandwidthKbps = DefaultBandwidthMeter.getSingletonInstance(context).bitrateEstimate.takeIf { it > 0 }?.div(1000)?.toInt(),
            bufferMs = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0),
            droppedFrames = droppedFrames
        )
    }

    private val _reconnection = MutableStateFlow<Reconnection?>(null)
    val reconnection: StateFlow<Reconnection?> = _reconnection.asStateFlow()

    // Times the channel went over to another of its streams by itself (shown a moment on the picture)
    private val _liveStalls = MutableStateFlow(0)
    /** Stalls of a live channel that was playing (not of its start, nor of the timeshift on the device). */
    val liveStalls: StateFlow<Int> = _liveStalls.asStateFlow()

    private val _streamSwitches = MutableStateFlow(0)
    val streamSwitches: StateFlow<Int> = _streamSwitches.asStateFlow()

    private val _tracks = MutableStateFlow(PlaybackTracks())
    val tracks: StateFlow<PlaybackTracks> = _tracks.asStateFlow()

    private val _castDevice = MutableStateFlow<String?>(null)

    /** Name of the Chromecast the streams play on (empty when unknown); null when they play on the device. */
    val castDevice: StateFlow<String?> = _castDevice.asStateFlow()

    private val casting: Boolean get() = _castDevice.value != null

    // Errors of the Chromecast (the remote player does not report them)
    private var castClient: RemoteMediaClient? = null
    private val castStatusCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            val status = castClient?.mediaStatus ?: return
            if (status.playerState == MediaStatus.PLAYER_STATE_IDLE && status.idleReason == MediaStatus.IDLE_REASON_ERROR) {
                mainHandler.post { castFailed() }
            }
        }
    }

    private val remoteListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!casting) return
            _isPlaying.value = isPlaying
            if (isPlaying) {
                castStarted = true
                mainHandler.removeCallbacks(castTimeoutRunnable)
                _isLoading.value = false
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (!casting) return
            _isLoading.value = playbackState == Player.STATE_BUFFERING
            if (playbackState == Player.STATE_READY) _error.value = null
        }
    }

    private val remotePlayer: RemoteCastPlayer? = if (castEnabled) createRemotePlayer() else null

    /** A Chromecast can be chosen (Google Play services there). */
    val castAvailable: Boolean get() = remotePlayer != null

    /** Player of the controls (position, pause, seek): the Chromecast's while casting, else ExoPlayer. */
    fun controlPlayer(): Player = remotePlayer?.takeIf { casting } ?: getPlayer()

    // Network back after a failure (Wi-Fi or router restart): the stream is retried right away
    private val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            mainHandler.post {
                if (_error.value != null && currentUrl != null) retry()
            }
        }
    }

    init {
        try {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback)
        } catch (e: RuntimeException) {
            Log.w(PERF_TAG, "Network callback unavailable: ${e.javaClass.simpleName}")
        }
        // Session kept from a previous launch
        if (remotePlayer?.isCastSessionAvailable == true) onCastSessionStarted()
    }

    private fun createRemotePlayer(): RemoteCastPlayer? = try {
        val cast = Cast.getSingletonInstance(context)
        if (cast.needsInitialization()) {
            cast.initialize(
                CastParams.Builder()
                    .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
                    .build()
            )
        }
        RemoteCastPlayer.Builder(context)
            .setMediaItemConverter(CastItemConverter())
            .setSeekBackIncrementMs(10000)
            .setSeekForwardIncrementMs(10000)
            .build().apply {
                addListener(remoteListener)
                setSessionAvailabilityListener(object : SessionAvailabilityListener {
                    override fun onCastSessionAvailable() = onCastSessionStarted()
                    override fun onCastSessionUnavailable() = onCastSessionEnded()
                })
            }
    } catch (e: RuntimeException) {
        // No Google Play services (or too old): no Chromecast
        Log.w(PERF_TAG, "Cast unavailable: ${e.javaClass.simpleName}")
        null
    }

    /** A Chromecast was chosen: the stream being played moves to it, the device stops playing. */
    private fun onCastSessionStarted() {
        val session = Cast.getSingletonInstance(context).currentCastSession
        _castDevice.value = session?.castDevice?.friendlyName.orEmpty()
        castClient?.unregisterCallback(castStatusCallback)
        castClient = session?.remoteMediaClient?.also { it.registerCallback(castStatusCallback) }
        if (currentUrl == null) return
        mainHandler.removeCallbacks(retryRunnable)
        // A movie goes on where it is
        exoPlayer?.let { player ->
            if (vodStartMs != null && hasPlayed) vodStartMs = player.currentPosition.coerceAtLeast(0)
            player.stop()
        }
        _streamInfo.value = StreamInfo()
        droppedFrames = 0
        _tracks.value = PlaybackTracks()
        _reconnection.value = null
        orderForCast()
        prepareCurrent()
    }

    /** The Chromecast session ended: the stream comes back on the device. */
    private fun onCastSessionEnded() {
        if (!casting) return
        val position = remotePlayer?.currentPosition ?: 0L
        _castDevice.value = null
        castClient?.unregisterCallback(castStatusCallback)
        castClient = null
        castActive = false
        mainHandler.removeCallbacks(castTimeoutRunnable)
        beforeCast?.let { urls ->
            currentUrl = urls.first()
            fallbackUrls.clear()
            fallbackUrls.addAll(urls.drop(1))
        }
        beforeCast = null
        if (currentUrl == null) return
        if (vodStartMs != null && castStarted && position > 0) vodStartMs = position
        retryCount = 0
        hasPlayed = false
        prepareCurrent()
    }

    // The HLS variants first: the Chromecast reads them better than MPEG-TS (and the formats Dispatcharr can
    // serve for it); the streams as they were come back with the playback on the device
    private fun orderForCast() {
        val url = currentUrl ?: return
        beforeCast = listOf(url) + fallbackUrls
        val ordered = CastMedia.castOrder(listOf(url) + fallbackUrls, live = vodStartMs == null)
        currentUrl = ordered.first()
        fallbackUrls.clear()
        fallbackUrls.addAll(ordered.drop(1))
    }

    /** The Chromecast could not play the stream: the next one, else the error. */
    private fun castFailed() {
        if (!casting || !castActive) return
        mainHandler.removeCallbacks(castTimeoutRunnable)
        if (fallbackUrls.isNotEmpty()) {
            currentUrl = fallbackUrls.removeFirst()
            prepareCurrent()
        } else {
            castActive = false
            _isLoading.value = false
            _isPlaying.value = false
            val insecure = currentUrl?.let { CastMedia.insecureAdaptive(it, live = vodStartMs == null) } == true
            _error.value = UiText.Res(if (insecure) R.string.cast_error_insecure else R.string.cast_error_stream)
        }
    }

    /** Asks the Chromecast to play the current stream (a movie at its position). */
    private fun prepareOnCast(remote: RemoteCastPlayer) {
        closeTimeshift()
        val url = currentUrl ?: return
        val live = vodStartMs == null
        val info = castInfo
        val item = MediaItem.Builder()
            .setUri(url)
            .setMimeType(CastMedia.mimeType(url, live))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(info?.title)
                    .setSubtitle(info?.subtitle)
                    .setArtworkUri(info?.artworkUrl?.toUri())
                    .setMediaType(if (live) MediaMetadata.MEDIA_TYPE_TV_CHANNEL else MediaMetadata.MEDIA_TYPE_MOVIE)
                    .build()
            )
            .build()
        _error.value = null
        _isLoading.value = true
        castActive = true
        castStarted = false
        val start = vodStartMs
        if (start != null) remote.setMediaItem(item, start) else remote.setMediaItem(item)
        remote.prepare()
        remote.play()
        mainHandler.removeCallbacks(castTimeoutRunnable)
        mainHandler.postDelayed(castTimeoutRunnable, CAST_START_TIMEOUT_MS)
    }

    fun getPlayer(): ExoPlayer {
        return exoPlayer ?: createPlayer().also { exoPlayer = it }
    }

    private fun createPlayer(): ExoPlayer {
        // Fast channel switching (playback starts with 500 ms buffered), then a comfortable buffer
        // against network hiccups: the channel switch speed only depends on bufferForPlaybackMs
        // Durations of the setting (BufferSize): kept ahead, at most, needed to start, needed after a stall
        val buffer = bufferSize
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(buffer.minMs, buffer.maxMs, buffer.startMs, buffer.afterStallMs)
            .setPrioritizeTimeOverSizeThresholds(buffer.timeOverSize)
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        // Multichannel sound (Dolby Digital, Atmos) sent as it is to the amplifier when the TV allows it, or decoded here
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? =
                if (audioPassthrough) {
                    super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)
                } else {
                    // Decoded by the TV (PCM): the capabilities of a sink without passthrough, as Media3 has no
                    // other way to refuse the passthrough the device offers
                    @Suppress("DEPRECATION")
                    DefaultAudioSink.Builder(context).setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES).build()
                }
        }
        return ExoPlayer.Builder(context, renderers)
            .setLoadControl(loadControl)
            // Audio focus handling: pauses/resumes cleanly around other apps
            .setAudioAttributes(audioAttributes, true)
            .setSeekBackIncrementMs(10000)
            .setSeekForwardIncrementMs(10000)
            .build().apply {
                playWhenReady = true
                addAnalyticsListener(object : AnalyticsListener {
                    override fun onAudioSessionIdChanged(eventTime: AnalyticsListener.EventTime, audioSessionId: Int) {
                        levelingEffect.apply(audioSessionId, audioLeveling)
                    }

                    override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, count: Int, elapsedMs: Long) {
                        droppedFrames += count
                    }
                })
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(playing: Boolean) {
                        _isPlaying.value = playing
                        // Radio-like streams have no video frame: playing audio is the proof they work
                        if (playing && !currentTracks.isTypeSupported(C.TRACK_TYPE_VIDEO)) markPlaying()
                    }

                    override fun onRenderedFirstFrame() {
                        markPlaying()
                        if (zapStartedAt > 0) {
                            Log.i(PERF_TAG, "Channel switch: first frame in ${SystemClock.elapsedRealtime() - zapStartedAt} ms")
                            zapStartedAt = 0
                        }
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        _isLoading.value = playbackState == Player.STATE_BUFFERING
                        mainHandler.removeCallbacks(stallRunnable)
                        if (playbackState == Player.STATE_BUFFERING && hasPlayed && vodStartMs == null && playWhenReady &&
                            currentUrl?.startsWith("http") == true
                        ) {
                            _liveStalls.value++
                        }
                        if (playbackState == Player.STATE_BUFFERING) {
                            mainHandler.postDelayed(stallRunnable, ReconnectPolicy.stallTimeoutMs(
                                live = vodStartMs == null, hasPlayed = hasPlayed,
                                dispatcharr = currentUrl?.let(ReconnectPolicy::isDispatcharrLive) == true
                            ))
                        }
                        if (playbackState == Player.STATE_READY) {
                            _error.value = null
                            updateStreamInfo()
                        }
                    }

                    override fun onTracksChanged(tracks: Tracks) {
                        updateStreamInfo()
                        pendingSubtitleId?.let { id -> if (selectSubtitleById(tracks, id)) pendingSubtitleId = null }
                        _tracks.value = readTracks(tracks)
                    }

                    override fun onPlayerError(playbackError: PlaybackException) {
                        handlePlaybackError(playbackError)
                    }
                })
            }
    }

    /**
     * The stream really plays (first frame shown, or audio of a stream without video): the attempt budget is
     * restored. Not on STATE_READY: a broken HLS stream can reach it, then fail, without ever playing.
     */
    private fun markPlaying() {
        retryCount = 0
        hasPlayed = true
        _reconnection.value = null
    }

    /**
     * Retries with a backoff ([ReconnectPolicy]); a definitive refusal or the last failed attempt shows the error.
     */
    private fun handlePlaybackError(playbackError: PlaybackException) {
        val player = exoPlayer ?: return
        // Fell behind the live window: back to the live edge, within the same attempt budget (a broken
        // HLS playlist can raise it in a loop, which used to leave an endless spinner)
        if (playbackError.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
            retryCount < ReconnectPolicy.maxAttempts(hasPlayed)
        ) {
            retryCount++
            player.seekToDefaultPosition()
            player.prepare()
            return
        }

        // A stream unreadable as a file may be an HLS playlist without its extension; never a Dispatcharr channel,
        // always MPEG-TS: an empty answer there (no working provider stream) is a failed attempt like the others
        if (playbackError.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED && !forceHls &&
            currentUrl?.let { isHlsUrl(it) || isDispatcharrTs(it) } == false
        ) {
            forceHls = true
            prepareCurrent()
            return
        }

        val httpCode = (playbackError.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        // Definitive refusals from the provider: no point retrying
        val isDefinitive = httpCode in DEFINITIVE_HTTP_ERRORS
        // No free connection at the start (Dispatcharr answers 503 when every provider connection is in use):
        // a single attempt after a pause, the time for a connection that just ended (the home preview, the
        // previous channel) to be closed on the server, then the next stream, else the limit message. Retrying
        // every stream several times only kept the server busy for minutes.
        val noFreeConnection = httpCode == HTTP_NO_FREE_CONNECTION && !hasPlayed
        if (noFreeConnection && !noFreeConnectionRetried && currentUrl != null) {
            noFreeConnectionRetried = true
            currentUrl?.let { url -> onNoFreeConnection?.invoke(url) }
            _isLoading.value = true
            _error.value = null
            mainHandler.removeCallbacks(retryRunnable)
            mainHandler.postDelayed(retryRunnable, ReconnectPolicy.NO_FREE_CONNECTION_DELAY_MS)
            return
        }

        val maxAttempts = ReconnectPolicy.maxAttempts(hasPlayed)
        if (!isDefinitive && !noFreeConnection && retryCount < maxAttempts && currentUrl != null) {
            keepTimeshiftForResume(player)
            val delayMs = ReconnectPolicy.delayMs(retryCount)
            retryCount++
            _isLoading.value = true
            _error.value = null
            if (hasPlayed) _reconnection.value = Reconnection(retryCount, maxAttempts)
            mainHandler.removeCallbacks(retryRunnable)
            mainHandler.postDelayed(retryRunnable, delayMs)
        } else if (fallbackUrls.isNotEmpty()) {
            nextStream()
        } else {
            _isLoading.value = false
            _reconnection.value = null
            _error.value = describeError(playbackError, httpCode)
        }
    }

    /** Next stream of the channel, with a fresh attempt budget; noticed on the picture when the channel was playing. */
    private fun nextStream() {
        if (hasPlayed) _streamSwitches.value++
        currentUrl = fallbackUrls.removeFirst()
        retryCount = 0
        noFreeConnectionRetried = false
        hasPlayed = false
        forceHls = false
        _reconnection.value = null
        prepareCurrent()
    }

    /**
     * Loading for too long without an error (provider stream frozen, timeshift fed no more): the next stream
     * of the channel at once, else an attempt like after a network failure.
     */
    private fun onStalled() {
        val player = exoPlayer ?: return
        if (casting || currentUrl == null || player.playbackState != Player.STATE_BUFFERING || !player.playWhenReady) return
        Log.i(PERF_TAG, "Stream stalled")
        if (fallbackUrls.isNotEmpty()) {
            nextStream()
        } else {
            handlePlaybackError(PlaybackException("Stream stalled", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        }
    }

    private fun describeError(playbackError: PlaybackException, httpCode: Int?): UiText = when {
        httpCode == 401 || httpCode == 403 -> UiText.Res(R.string.player_error_access_denied, httpCode)
        httpCode == 404 || httpCode == 410 -> UiText.Res(R.string.player_error_stream_not_found, httpCode)
        httpCode == 429 || httpCode == 458 || httpCode == 509 || httpCode == HTTP_NO_FREE_CONNECTION ->
            UiText.Res(R.string.player_error_connection_limit, httpCode)
        httpCode != null -> UiText.Res(R.string.player_error_http, httpCode)
        playbackError.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            playbackError.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            UiText.Res(R.string.player_error_connection_failed)
        playbackError.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ->
            UiText.Res(R.string.player_error_live_window)
        playbackError.errorCode in PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED..PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
            playbackError.errorCode in PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
            UiText.Res(R.string.player_error_unsupported_format)
        else -> UiText.Res(R.string.player_error_generic, playbackError.errorCodeName)
    }

    private fun updateStreamInfo() {
        val player = exoPlayer ?: return
        val videoFormat = player.videoFormat
        val audioFormat = player.audioFormat

        _streamInfo.value = StreamInfo(
            resolution = videoFormat?.takeIf { it.width > 0 && it.height > 0 }?.let { "${it.width}x${it.height}" },
            fps = videoFormat?.frameRate?.takeIf { it > 0f },
            videoCodec = videoFormat?.let { codecLabel(it) },
            audioCodec = audioFormat?.let { codecLabel(it) },
            audioChannels = audioFormat?.channelCount?.takeIf { it != Format.NO_VALUE && it > 0 },
            bitrateKbps = (videoFormat?.bitrate ?: Format.NO_VALUE).takeIf { it > 0 }?.div(1000)
        )
    }

    private fun codecLabel(format: Format): String? {
        val mime = format.sampleMimeType ?: return null
        if (mime == MimeTypes.AUDIO_E_AC3_JOC) return "E-AC3 ATMOS"
        return mime.substringAfter('/').uppercase()
    }

    /**
     * Plays [url]; when it fails for good (refused, or every retry spent), [fallbacks] are tried in order
     * before the error is shown.
     */
    fun playStream(
        url: String,
        customUserAgent: String? = null,
        auths: List<ApiKeyAuth> = emptyList(),
        fallbacks: List<String> = emptyList(),
        info: CastInfo? = null
    ) {
        start(url, customUserAgent, auths, fallbacks, vodStart = null, subtitles = emptyList(), info = info)
    }

    /**
     * Plays a movie or an episode from [startPositionMs]; [fallbacks] are its other files, [subtitles] the
     * subtitle files downloaded for it.
     */
    fun playVod(
        url: String,
        startPositionMs: Long,
        customUserAgent: String? = null,
        auths: List<ApiKeyAuth> = emptyList(),
        fallbacks: List<String> = emptyList(),
        subtitles: List<ExternalSubtitle> = emptyList(),
        info: CastInfo? = null
    ) {
        start(url, customUserAgent, auths, fallbacks, vodStart = startPositionMs.coerceAtLeast(0), subtitles = subtitles, info = info)
    }

    /**
     * Adds [subtitle] to the movie or episode being played and shows it: the stream is prepared again
     * at the current position, with the subtitle file beside it.
     */
    fun addSubtitle(subtitle: ExternalSubtitle) {
        val player = exoPlayer ?: return
        if (currentUrl == null || vodStartMs == null || casting) return
        if (externalSubtitles.none { it.uri == subtitle.uri }) externalSubtitles = externalSubtitles + subtitle
        pendingSubtitleId = subtitleId(subtitle)
        vodStartMs = player.currentPosition.coerceAtLeast(0)
        hasPlayed = false
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setPreferredTextLanguage(subtitle.language)
            .build()
        prepareCurrent()
    }

    private fun subtitleId(subtitle: ExternalSubtitle) = "external:" + subtitle.uri.hashCode().toUInt().toString(16)

    /** Shows the text track loaded from the subtitle file [id]; false while it is not there yet. */
    private fun selectSubtitleById(tracks: Tracks, id: String): Boolean {
        val player = exoPlayer ?: return false
        tracks.groups.forEach { group ->
            if (group.type != C.TRACK_TYPE_TEXT) return@forEach
            for (index in 0 until group.length) {
                if (group.getTrackFormat(index).id?.contains(id) == true) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
                        .build()
                    return true
                }
            }
        }
        return false
    }

    private fun start(
        url: String,
        customUserAgent: String?,
        auths: List<ApiKeyAuth>,
        fallbacks: List<String>,
        vodStart: Long?,
        subtitles: List<ExternalSubtitle>,
        info: CastInfo?
    ) {
        // The home preview of this very channel keeps playing: the sound comes back without a new start
        val player = exoPlayer
        if (previewing && url == currentUrl && player != null && _error.value == null &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
        ) {
            endPreviewMode(player)
            fallbackUrls.clear()
            fallbackUrls.addAll(fallbacks)
            currentAuths = auths
            return
        }
        player?.let {
            endPreviewMode(it)
            // Tracks chosen on the previous stream do not apply to the new one (the language preference stays)
            it.trackSelectionParameters = it.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .build()
        }
        _tracks.value = PlaybackTracks()
        vodStartMs = vodStart
        externalSubtitles = subtitles
        pendingSubtitleId = null
        fallbackUrls.clear()
        fallbackUrls.addAll(fallbacks)
        zapStartedAt = SystemClock.elapsedRealtime()
        currentUrl = url
        currentUserAgent = customUserAgent
        currentAuths = auths
        castInfo = info
        retryCount = 0
        noFreeConnectionRetried = false
        hasPlayed = false
        forceHls = false
        mainHandler.removeCallbacks(retryRunnable)
        _reconnection.value = null
        _streamInfo.value = StreamInfo()
        mainHandler.removeCallbacks(stallRunnable)
        droppedFrames = 0
        if (casting) orderForCast()
        prepareCurrent()
    }

    /**
     * Muted preview of [url] on the home screen, in at most 720p (less bandwidth). Opening the channel
     * afterwards keeps it playing with the sound (see [playStream]).
     */
    fun preview(url: String, customUserAgent: String? = null, auths: List<ApiKeyAuth> = emptyList()) {
        if (previewing && url == currentUrl) return
        playStream(url, customUserAgent, auths)
        val player = getPlayer()
        previewing = true
        player.volume = if (previewSound) 1f else 0f
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(PREVIEW_MAX_WIDTH, PREVIEW_MAX_HEIGHT)
            .build()
    }

    /** The preview of the home and the guide plays with its sound (setting), else muted. */
    var previewSound = false
        set(value) {
            field = value
            if (previewing) exoPlayer?.volume = if (value) 1f else 0f
        }

    /** True while the muted home preview plays (it holds a provider connection). */
    val isPreviewing: Boolean get() = previewing

    /** Stops the home preview (focus moved, home screen left); a channel played in full is not affected. */
    fun stopPreview() {
        if (previewing) stop()
    }

    /** Video output of the home preview (a TextureView: it can sit inside a scrolling list). */
    fun attachPreviewSurface(view: TextureView) = getPlayer().setVideoTextureView(view)

    fun detachPreviewSurface(view: TextureView) {
        exoPlayer?.clearVideoTextureView(view)
    }

    private fun endPreviewMode(player: ExoPlayer) {
        previewing = false
        player.volume = 1f
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearVideoSizeConstraints()
            .build()
    }

    /** New series of attempts on the current stream (OK on the error message, network back). */
    fun retry() {
        if (currentUrl == null) return
        exoPlayer?.let { keepTimeshiftForResume(it) }
        retryCount = 0
        noFreeConnectionRetried = false
        mainHandler.removeCallbacks(retryRunnable)
        _reconnection.value = null
        _isLoading.value = true
        prepareCurrent()
    }

    private fun prepareCurrent() {
        // After a cut: the recording kept goes on from where the player stopped, else a new one at live
        val resume = resumeAt
        resumeAt = null
        val kept = resume?.let { from -> timeshift?.takeIf { it.uri.toString() == currentUrl && it.restart() }?.let { it to from } }
        if (kept == null) closeTimeshift()
        val url = currentUrl ?: return
        val remote = remotePlayer
        if (remote != null && casting) {
            prepareOnCast(remote)
            return
        }
        _error.value = null
        val player = getPlayer()

        // Custom User-Agent (shows up in the Dispatcharr stats)
        val userAgent = currentUserAgent?.takeIf { it.isNotBlank() } ?: HttpClients.DEFAULT_USER_AGENT

        val httpDataSourceFactory = OkHttpDataSource.Factory(streamHttpClient)
            .setUserAgent(userAgent)

        val hls = forceHls || isHlsUrl(url)
        val subtitles = externalSubtitles
        val mediaItem = MediaItem.Builder()
            .setUri(url)
            .setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setMaxPlaybackSpeed(1.02f)
                    .setMinPlaybackSpeed(0.98f)
                    .build()
            )
            .apply {
                if (subtitles.isNotEmpty()) {
                    setSubtitleConfigurations(subtitles.map { subtitle ->
                        MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitle.uri))
                            .setId(subtitleId(subtitle))
                            .setMimeType(subtitle.mimeType)
                            .setLanguage(subtitle.language)
                            .setLabel(subtitle.label)
                            .build()
                    })
                    if (hls) setMimeType(MimeTypes.APPLICATION_M3U8)
                }
            }
            .build()

        val mediaSource: MediaSource = if (subtitles.isNotEmpty()) {
            // Subtitle files on the device beside the stream: the default factory merges them, and reads
            // both the network (OkHttp, with the API key interceptor) and the local files
            DefaultMediaSourceFactory(DefaultDataSource.Factory(context, httpDataSourceFactory), extractorsFactory)
                .createMediaSource(mediaItem)
        } else if (url.startsWith("file:")) {
            // A recording on the device
            DefaultMediaSourceFactory(DefaultDataSource.Factory(context, httpDataSourceFactory), extractorsFactory)
                .createMediaSource(mediaItem)
        } else if (hls) {
            HlsMediaSource.Factory(httpDataSourceFactory)
                .setAllowChunklessPreparation(true)
                .createMediaSource(mediaItem)
        } else {
            // A live channel goes through the timeshift recording (to pause it, go back in it), when there is room
            kept?.let { (buffer, from) -> timeshiftSource(buffer, from) }
                ?: startTimeshift(url, httpDataSourceFactory)?.let { buffer -> timeshiftSource(buffer, buffer.startOffset()) }
                ?: DefaultMediaSourceFactory(httpDataSourceFactory, extractorsFactory).createMediaSource(mediaItem)
        }

        // A movie restarts where it stopped (a live stream always at its live edge)
        val start = vodStartMs
        if (start != null) {
            if (hasPlayed) vodStartMs = player.currentPosition.coerceAtLeast(start)
            player.setMediaSource(mediaSource, vodStartMs ?: start)
        } else {
            player.setMediaSource(mediaSource)
        }
        player.prepare()
        player.play()
    }

    private fun isHlsUrl(url: String) = url.contains(".m3u8", ignoreCase = true)

    private fun isDispatcharrTs(url: String) = ReconnectPolicy.isDispatcharrLive(url)

    private fun readTracks(tracks: Tracks): PlaybackTracks {
        fun choices(type: Int) = tracks.groups.withIndex()
            .filter { (_, group) -> group.type == type }
            .flatMap { (groupIndex, group) ->
                (0 until group.length).filter { group.isTrackSupported(it) }.map { trackIndex ->
                    val format = group.getTrackFormat(trackIndex)
                    TrackChoice(
                        groupIndex = groupIndex,
                        trackIndex = trackIndex,
                        language = format.language?.takeIf { it.isNotBlank() && it != C.LANGUAGE_UNDETERMINED },
                        label = format.label?.takeIf { it.isNotBlank() },
                        channelCount = format.channelCount.takeIf { it != Format.NO_VALUE && it > 0 },
                        selected = group.isTrackSelected(trackIndex)
                    )
                }
            }
        val subtitles = choices(C.TRACK_TYPE_TEXT)
        return PlaybackTracks(audio = choices(C.TRACK_TYPE_AUDIO), subtitles = subtitles, subtitlesOn = subtitles.any { it.selected })
    }

    /** Plays audio track [choice]; its language becomes the preferred one for the next channels. */
    fun selectAudio(choice: TrackChoice) {
        val player = exoPlayer ?: return
        val group = player.currentTracks.groups.getOrNull(choice.groupIndex) ?: return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, choice.trackIndex))
            .setPreferredAudioLanguage(choice.language)
            .build()
    }

    /** Shows subtitle track [choice], or hides the subtitles when null. */
    fun selectSubtitles(choice: TrackChoice?) {
        val player = exoPlayer ?: return
        val builder = player.trackSelectionParameters.buildUpon()
        if (choice == null) {
            builder.clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            val group = player.currentTracks.groups.getOrNull(choice.groupIndex) ?: return
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, choice.trackIndex))
        }
        player.trackSelectionParameters = builder.build()
    }

    /** Audio language chosen in a previous session (null: the stream's default track). */
    fun setPreferredAudioLanguage(language: String?) {
        val player = getPlayer()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage(language)
            .build()
    }

    /**
     * Languages kept for a movie or a series: [audioLanguage] null keeps the stream's default track;
     * subtitles in [subtitleLanguage] when [subtitlesOn]. Set after [playVod].
     */
    /** Prefers the audio in [language] (when the stream has it), the subtitles left as they are. */
    fun preferAudioLanguage(language: String) {
        val player = getPlayer()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setPreferredAudioLanguage(language).build()
    }

    fun applyTrackPreferences(audioLanguage: String?, subtitlesOn: Boolean, subtitleLanguage: String?) {
        val player = getPlayer()
        val builder = player.trackSelectionParameters.buildUpon()
        audioLanguage?.let { builder.setPreferredAudioLanguage(it) }
        builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !subtitlesOn)
        if (subtitlesOn) builder.setPreferredTextLanguage(subtitleLanguage)
        player.trackSelectionParameters = builder.build()
    }


    // ---------------------------------------------------------------- Timeshift (pause and go back in live TV)

    /** Live channels kept on the device to pause them (set from the settings). */
    var timeshiftEnabled = true
        set(value) {
            field = value
            if (!value) closeTimeshift()
        }

    private val timeshiftDir = File(context.noBackupFilesDir, "timeshift").also { dir ->
        // Left by a previous run stopped abruptly
        dir.listFiles()?.forEach { it.deleteRecursively() }
    }
    private var timeshift: TimeshiftBuffer? = null
    // How far behind live it plays (paused: since the pause too)
    private var behindMs = 0L
    private var pausedAtMs: Long? = null

    /** The recording of a live channel played on the device (the home preview too: opening it keeps it), or null (movie, HLS, casting, no room). */
    @OptIn(UnstableApi::class)
    private fun startTimeshift(url: String, factory: HttpDataSource.Factory): TimeshiftBuffer? {
        if (!timeshiftEnabled || vodStartMs != null || casting) return null
        timeshiftDir.mkdirs()
        if (timeshiftDir.usableSpace < TimeshiftBuffer.MIN_FREE_BYTES) return null
        val dir = File(timeshiftDir, System.nanoTime().toString())
        return TimeshiftBuffer(dir, factory.createDataSource(), url.toUri()).also {
            it.start()
            timeshift = it
            behindMs = 0
            pausedAtMs = null
        }
    }

    @OptIn(UnstableApi::class)
    private fun timeshiftSource(buffer: TimeshiftBuffer, from: Long): MediaSource =
        ProgressiveMediaSource.Factory(TimeshiftDataSource.Factory(buffer, from), extractorsFactory)
            // A failure is never loaded again from the start of the recording (see TimeshiftLoadErrorPolicy)
            .setLoadErrorHandlingPolicy(TimeshiftLoadErrorPolicy)
            .createMediaSource(MediaItem.fromUri("timeshift://live/$from"))

    // Byte of the recording kept after a cut where the next attempt goes on (null: a new recording at live)
    private var resumeAt: Long? = null

    /** Where the channel stopped after a cut: the end of the recording, less what the player had not shown yet. */
    private val _resumedBehindMs = MutableStateFlow<Long?>(null)
    /** Set when a channel went on after a cut from where it stopped (how far behind live), null otherwise. */
    val resumedBehindMs: StateFlow<Long?> = _resumedBehindMs.asStateFlow()

    /**
     * Before an attempt after a failure: a recording stopped by a network cut is kept, with the spot the player
     * reached. The next attempt records again after it and plays from there, instead of the live edge.
     */
    private fun keepTimeshiftForResume(player: Player) {
        val buffer = timeshift ?: return
        if (!hasPlayed || !buffer.hasFailed() || resumeAt != null) return
        val lastWrite = buffer.lastWriteMs() ?: return
        val now = SystemClock.elapsedRealtime()
        val unplayed = (player.bufferedPosition - player.currentPosition).coerceIn(0, MAX_UNPLAYED_MS)
        val stoppedAt = lastWrite - unplayed
        if (!Timeshift.resumable(now - stoppedAt)) return
        resumeAt = buffer.offsetAt(stoppedAt)
        behindMs = now - stoppedAt
        pausedAtMs = null
        _resumedBehindMs.value = behindMs
    }

    private fun closeTimeshift() {
        timeshift?.close()
        timeshift = null
        resumeAt = null
        _resumedBehindMs.value = null
        behindMs = 0
        pausedAtMs = null
    }

    private fun currentBehindMs(): Long = behindMs + (pausedAtMs?.let { SystemClock.elapsedRealtime() - it } ?: 0L)

    /** Where the live channel is, for the player screen (null without recording). */
    fun timeshiftState(): TimeshiftState? {
        val buffer = timeshift ?: return null
        val window = buffer.windowMs()
        return TimeshiftState(windowMs = window, behindMs = currentBehindMs().coerceAtMost(window), paused = pausedAtMs != null)
    }

    /** Pauses or resumes the live channel: the recording goes on meanwhile. */
    fun timeshiftPlayPause() {
        val player = exoPlayer ?: return
        if (timeshift == null) {
            togglePlayPause()
            return
        }
        val pausedAt = pausedAtMs
        if (pausedAt == null) {
            pausedAtMs = SystemClock.elapsedRealtime()
            player.pause()
        } else {
            behindMs += SystemClock.elapsedRealtime() - pausedAt
            pausedAtMs = null
            // Paused past what is kept: from the oldest part still there
            if (behindMs > (timeshift?.windowMs() ?: 0L)) timeshiftSeekTo(behindMs) else player.play()
        }
    }

    /** Goes [deltaMs] forward (positive) or back in the live channel, within what is kept; to live at the end. */
    fun timeshiftSeekBy(deltaMs: Long) {
        timeshiftSeekTo(currentBehindMs() - deltaMs)
    }

    fun timeshiftToLive() = timeshiftSeekTo(0)

    private fun timeshiftSeekTo(targetBehindMs: Long) {
        val buffer = timeshift ?: return
        val player = exoPlayer ?: return
        val paused = pausedAtMs != null
        val behind = targetBehindMs.coerceIn(0, (buffer.windowMs() - TIMESHIFT_MARGIN_MS).coerceAtLeast(0))
        val target = if (behind < TIMESHIFT_LIVE_MS) 0L else behind
        val from = buffer.offsetAt(SystemClock.elapsedRealtime() - target - TIMESHIFT_LIVE_MS)
        behindMs = target
        pausedAtMs = if (paused) SystemClock.elapsedRealtime() else null
        player.setMediaSource(timeshiftSource(buffer, from))
        player.prepare()
        if (paused) player.pause() else player.play()
    }
    fun togglePlayPause() {
        val player: Player = remotePlayer?.takeIf { casting } ?: exoPlayer ?: return
        if (player.isPlaying) player.pause() else player.play()
    }

    /** Position and duration of what plays (0 when unknown), read on the main thread. */
    fun positionAndDuration(): Pair<Long, Long> {
        val player: Player = remotePlayer?.takeIf { casting } ?: exoPlayer ?: return 0L to 0L
        return player.currentPosition.coerceAtLeast(0) to player.duration.takeIf { it > 0 }.let { it ?: 0L }
    }

    /**
     * Stops playback (back to home, app in background): releases the network stream and the audio.
     */
    fun stop() {
        closeTimeshift()
        mainHandler.removeCallbacks(retryRunnable)
        mainHandler.removeCallbacks(stallRunnable)
        mainHandler.removeCallbacks(castTimeoutRunnable)
        // Leaving the player stops the stream on the Chromecast too (the session stays open)
        if (casting && currentUrl != null) {
            remotePlayer?.run {
                stop()
                clearMediaItems()
            }
        }
        castActive = false
        castInfo = null
        previewing = false
        currentUrl = null
        fallbackUrls.clear()
        retryCount = 0
        _reconnection.value = null
        exoPlayer?.run {
            stop()
            clearMediaItems()
        }
        _isLoading.value = false
        _isPlaying.value = false
        _error.value = null
        _streamInfo.value = StreamInfo()
        droppedFrames = 0
        if (rebuildOnStop) rebuildPlayer()
    }

    /** Loudness of the decoded sound, applied at once to the current audio session. */
    /** Multichannel sound sent as it is to the amplifier (else decoded on the device). */
    var audioPassthrough = true
        set(value) {
            if (field == value) return
            field = value
            // The player is built again with it, now when nothing plays, else once stopped
            val player = exoPlayer ?: return
            if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) rebuildPlayer() else rebuildOnStop = true
        }
    private var rebuildOnStop = false

    /** Buffer of the player (setting): the player is built again with it, now when nothing plays, else once stopped. */
    var bufferSize = io.github.sim7b.tele.data.model.BufferSize.NORMAL
        set(value) {
            if (field == value) return
            field = value
            val player = exoPlayer ?: return
            if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) rebuildPlayer() else rebuildOnStop = true
        }

    private fun rebuildPlayer() {
        rebuildOnStop = false
        exoPlayer?.release()
        exoPlayer = null
    }

    fun setAudioLeveling(choice: AudioLeveling) {
        audioLeveling = choice
        levelingEffect.apply(exoPlayer?.audioSessionId ?: 0, choice)
    }

    fun release() {
        mainHandler.removeCallbacks(retryRunnable)
        mainHandler.removeCallbacks(stallRunnable)
        mainHandler.removeCallbacks(castTimeoutRunnable)
        castClient?.unregisterCallback(castStatusCallback)
        castClient = null
        // The Chromecast session stays open: the next launch finds it again
        remotePlayer?.release()
        try {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        } catch (e: RuntimeException) {
            Log.w(PERF_TAG, "Network callback not registered: ${e.javaClass.simpleName}")
        }
        levelingEffect.release()
        closeTimeshift()
        exoPlayer?.release()
        exoPlayer = null
    }

    companion object {
        // What the player had loaded and not shown yet when a cut stopped it, at most
        private const val MAX_UNPLAYED_MS = 60_000L
        const val PERF_TAG = "TVPerf"
        private const val PREVIEW_MAX_WIDTH = 1280
        private const val PREVIEW_MAX_HEIGHT = 720
        private val DEFINITIVE_HTTP_ERRORS = setOf(401, 403, 404, 410)
        // Dispatcharr: every connection of the provider accounts is in use
        private const val HTTP_NO_FREE_CONNECTION = 503
        // Time given to the Chromecast to start a stream before the next one is tried
        private const val CAST_START_TIMEOUT_MS = 20_000L
        // Not back to the very oldest part kept: it may be deleted while the player gets to it
        private const val TIMESHIFT_MARGIN_MS = 5_000L
        // Closer to live than this is live
        private const val TIMESHIFT_LIVE_MS = 1_500L
    }
}

/**
 * Media item -> Chromecast item: the URL and its type, live or not, the title and the image the TV shows.
 * Nothing else goes to the Chromecast (no API key, no header).
 */
@OptIn(UnstableApi::class)
private class CastItemConverter : MediaItemConverter {

    override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem {
        val configuration = checkNotNull(mediaItem.localConfiguration)
        val url = configuration.uri.toString()
        val live = mediaItem.mediaMetadata.mediaType == MediaMetadata.MEDIA_TYPE_TV_CHANNEL
        val metadata = CastMetadata(if (live) CastMetadata.MEDIA_TYPE_GENERIC else CastMetadata.MEDIA_TYPE_MOVIE).apply {
            mediaItem.mediaMetadata.title?.let { putString(CastMetadata.KEY_TITLE, it.toString()) }
            mediaItem.mediaMetadata.subtitle?.let { putString(CastMetadata.KEY_SUBTITLE, it.toString()) }
            mediaItem.mediaMetadata.artworkUri?.let { addImage(WebImage(it)) }
        }
        val info = MediaInfo.Builder(url)
            .setContentUrl(url)
            .setContentType(configuration.mimeType ?: CastMedia.mimeType(url, live))
            .setStreamType(if (live) MediaInfo.STREAM_TYPE_LIVE else MediaInfo.STREAM_TYPE_BUFFERED)
            .setMetadata(metadata)
            .build()
        return MediaQueueItem.Builder(info).build()
    }

    override fun toMediaItem(mediaQueueItem: MediaQueueItem): MediaItem {
        val info = mediaQueueItem.media
        val live = info?.streamType == MediaInfo.STREAM_TYPE_LIVE
        return MediaItem.Builder()
            .setUri(info?.contentUrl ?: info?.contentId.orEmpty())
            .setMimeType(info?.contentType)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(info?.metadata?.getString(CastMetadata.KEY_TITLE))
                    .setSubtitle(info?.metadata?.getString(CastMetadata.KEY_SUBTITLE))
                    .setMediaType(if (live) MediaMetadata.MEDIA_TYPE_TV_CHANNEL else MediaMetadata.MEDIA_TYPE_MOVIE)
                    .build()
            )
            .build()
    }
}
