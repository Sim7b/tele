package io.github.sim7b.tele.data.media

import io.github.sim7b.tele.data.media.MediaServer.objects
import io.github.sim7b.tele.data.media.MediaServer.text
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import java.net.InetAddress

/**
 * The secure address of a Plex server on the local network. Its certificate is issued for
 * `*.<hash>.plex.direct`, never for its IP, so `https://192.168.0.10:32400` fails the hostname check:
 * the server is reached as `https://192-168-0-10.<hash>.plex.direct:32400`, the name plex.tv lists for it.
 * That name carries its IP, read here without asking a DNS (routers that block DNS rebinding answer nothing
 * for it), and the certificate is still fully checked.
 */
object PlexDirect {

    private val NAME = Regex("""^(\d{1,3})-(\d{1,3})-(\d{1,3})-(\d{1,3})\.[0-9a-f]{16,64}\.plex\.direct$""")

    /** The IPv4 address carried by a plex.direct [host], else null. */
    fun addressOf(host: String): InetAddress? {
        val match = NAME.matchEntire(host.lowercase()) ?: return null
        val bytes = match.groupValues.drop(1).map { it.toInt() }
        if (bytes.any { it > 255 }) return null
        return InetAddress.getByAddress(host, ByteArray(4) { bytes[it].toByte() })
    }

    /** Whether [host] is a plex.direct name of the IPv4 address [ip]. */
    fun isNameOf(host: String, ip: String): Boolean = addressOf(host)?.hostAddress == ip

    /** Whether [host] is an IPv4 address written as such (the case plex.direct is for). */
    fun isIpv4(host: String): Boolean =
        host.split('.').let { parts -> parts.size == 4 && parts.all { it.length in 1..3 && it.all(Char::isDigit) && it.toInt() <= 255 } }

    /**
     * The external (internet) address of the first server of the account in the plex.tv list [resources]: its https
     * connection that is not local, as a base URL (no trailing slash). Null when the account lists none.
     */
    fun external(resources: JSONArray?): String? {
        for (resource in objects(resources, 200)) {
            if (resource.text("provides", 100)?.split(',')?.contains("server") != true) continue
            for (connection in objects(resource.optJSONArray("connections"), 50)) {
                if (connection.optBoolean("local", true)) continue
                val uri = connection.text("uri", 300)?.toHttpUrlOrNull() ?: continue
                if (uri.scheme == "https") return uri.newBuilder().encodedPath("/").query(null).build().toString().trimEnd('/')
            }
        }
        return null
    }

    /**
     * The plex.direct address, from the plex.tv list of the servers of the account ([resources]), of the server
     * reached at [address]: the same IP and port, https only. Null when the account does not list it.
     */
    fun pick(resources: JSONArray?, address: HttpUrl): HttpUrl? {
        for (resource in objects(resources, 200)) {
            if (resource.text("provides", 100)?.split(',')?.contains("server") != true) continue
            for (connection in objects(resource.optJSONArray("connections"), 50)) {
                if (connection.text("address", 100) != address.host || connection.optInt("port") != address.port) continue
                val uri = connection.text("uri", 300)?.toHttpUrlOrNull() ?: continue
                if (uri.scheme == "https" && uri.port == address.port && isNameOf(uri.host, address.host)) {
                    return uri.newBuilder().encodedPath("/").query(null).build()
                }
            }
        }
        return null
    }
}
