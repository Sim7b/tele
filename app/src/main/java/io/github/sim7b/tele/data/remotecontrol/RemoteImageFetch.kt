package io.github.sim7b.tele.data.remotecontrol

import io.github.sim7b.tele.data.media.MediaServer
import io.github.sim7b.tele.data.remote.ApiKeyInterceptor
import io.github.sim7b.tele.data.remote.HttpClients
import io.github.sim7b.tele.data.transfer.MiniHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.ByteArrayOutputStream

/** A picture given to the phone ([RemoteImages]), fetched by the TV with the token of its server when it needs one. */
internal object RemoteImageFetch {

    private const val MAX_BYTES = 4 * 1024 * 1024

    // The token of a Jellyfin or Plex server only to its own address, as for the images of the TV
    private val client by lazy {
        HttpClients.base.newBuilder()
            // The light posters of the Télé API plugin fall back to the images of Dispatcharr
            .addInterceptor(io.github.sim7b.tele.data.remote.PosterFallback)
            .addNetworkInterceptor(ApiKeyInterceptor { request -> MediaServer.imageAuths.firstOrNull { it.appliesTo(request.url) } })
            .build()
    }

    suspend fun fetch(url: String): MiniHttp.Response? = withContext(Dispatchers.IO) {
        try {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                val type = response.body.contentType()?.toString().orEmpty()
                // Pictures only, not an SVG (a script could run in it on the page's origin)
                if (!response.isSuccessful || !type.startsWith("image/") || type.startsWith("image/svg")) return@use null
                if (response.body.contentLength() > MAX_BYTES) return@use null
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                response.body.byteStream().use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (out.size() + read > MAX_BYTES) return@use null
                        out.write(buffer, 0, read)
                    }
                }
                MiniHttp.Response(200, out.toByteArray(), type, mapOf("Cache-Control" to "private, max-age=86400", "X-Content-Type-Options" to "nosniff"))
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            null
        }
    }
}
