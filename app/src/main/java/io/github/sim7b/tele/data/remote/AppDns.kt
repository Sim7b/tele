package io.github.sim7b.tele.data.remote

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/** Where the app resolves the names of the servers: the system, or a DNS over HTTPS service (against blocks). */
enum class DnsChoice { SYSTEM, CLOUDFLARE, GOOGLE, QUAD9, CUSTOM }

/**
 * The DNS of every request of the app (catalogs, guides, images, streams): set once on the shared client, then
 * switched at once by [use]. A DNS over HTTPS answer that fails falls back to the system: a service that is down
 * never cuts the TV off.
 */
object AppDns : Dns {

    @Volatile
    private var resolver: Dns = Dns.SYSTEM

    // Its own client, with the system DNS and the known addresses of the services: no loop through itself
    private val bootstrap = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()

    override fun lookup(hostname: String): List<InetAddress> {
        // A plex.direct name carries its own address: no DNS asked (rebinding protections answer nothing for it)
        io.github.sim7b.tele.data.media.PlexDirect.addressOf(hostname)?.let { return listOf(it) }
        val current = resolver
        if (current === Dns.SYSTEM) return Dns.SYSTEM.lookup(hostname)
        return try {
            current.lookup(hostname).ifEmpty { Dns.SYSTEM.lookup(hostname) }
        } catch (e: UnknownHostException) {
            Dns.SYSTEM.lookup(hostname)
        }
    }

    /** Resolves with [choice] from now on; [customUrl]: the https address of a DNS over HTTPS service. */
    fun use(choice: DnsChoice, customUrl: String?) {
        resolver = resolverFor(choice, customUrl) ?: Dns.SYSTEM
    }

    internal fun resolverFor(choice: DnsChoice, customUrl: String?): Dns? {
        val (url, hosts) = when (choice) {
            DnsChoice.SYSTEM -> return null
            DnsChoice.CLOUDFLARE -> "https://cloudflare-dns.com/dns-query" to listOf("1.1.1.1", "1.0.0.1")
            DnsChoice.GOOGLE -> "https://dns.google/dns-query" to listOf("8.8.8.8", "8.8.4.4")
            DnsChoice.QUAD9 -> "https://dns.quad9.net/dns-query" to listOf("9.9.9.9", "149.112.112.112")
            DnsChoice.CUSTOM -> (validCustomUrl(customUrl) ?: return null) to emptyList()
        }
        val httpUrl = url.toHttpUrlOrNull() ?: return null
        return DnsOverHttps.Builder()
            .client(bootstrap)
            .url(httpUrl)
            .apply { if (hosts.isNotEmpty()) bootstrapDnsHosts(hosts.map { InetAddress.getByName(it) }) }
            .includeIPv6(false)
            .build()
    }

    /** A custom service: an https address only (a DNS answer must not travel in clear). */
    fun validCustomUrl(url: String?): String? =
        url?.trim()?.takeIf { it.length <= MAX_URL && it.startsWith("https://") && it.toHttpUrlOrNull() != null }

    private const val MAX_URL = 300
}
