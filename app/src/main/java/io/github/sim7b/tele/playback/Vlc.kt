package io.github.sim7b.tele.playback

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import io.github.sim7b.tele.data.model.SourceType

/**
 * VLC, when the device has it, plays a stream the player of the app cannot (a codec, a container): opened with the
 * address of the stream, and for a movie or an episode it gives back where it stopped. Never for a Dispatcharr
 * stream: it needs the API key in a header, which must not leave the app (and VLC could not send it).
 */
object Vlc {
    const val PACKAGE = "org.videolan.vlc"
    private const val EXTRA_POSITION = "extra_position"
    private const val EXTRA_DURATION = "extra_duration"

    fun isInstalled(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(PACKAGE, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    /** Whether the stream [url] of a source of [type] may be opened in VLC. */
    fun canOpen(type: SourceType?, url: String?): Boolean {
        // Dispatcharr, Jellyfin, Plex: their key or token goes in a header, it must not leave the app
        if (type == null || type == SourceType.DISPATCHARR || type.mediaServer || url.isNullOrBlank()) return false
        val scheme = url.substringBefore("://", "").lowercase()
        return scheme in SCHEMES
    }

    private val SCHEMES = setOf("http", "https", "rtmp", "rtsp", "udp", "rtp", "mms")

    /** Opens [url] at [positionMs] (0: from the start), titled [title] in VLC. */
    fun intent(url: String, title: String, positionMs: Long): Intent =
        Intent(Intent.ACTION_VIEW)
            .setPackage(PACKAGE)
            .setDataAndTypeAndNormalize(Uri.parse(url), "video/*")
            .putExtra("title", title)
            .putExtra("from_start", positionMs <= 0)
            .apply { if (positionMs > 0) putExtra("position", positionMs) }

    /** Where VLC stopped and the length of the file, from its answer; null without them. */
    fun result(data: Intent?): Pair<Long, Long>? {
        data ?: return null
        val position = data.getLongExtra(EXTRA_POSITION, -1)
        val duration = data.getLongExtra(EXTRA_DURATION, -1)
        return if (position >= 0 && duration > 0) position to duration else null
    }
}
