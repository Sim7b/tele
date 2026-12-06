package io.github.sim7b.tele.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AppDnsTest {
    @Test
    fun `only an https address is a custom service`() {
        assertEquals("https://dns.example/dns-query", AppDns.validCustomUrl(" https://dns.example/dns-query "))
        assertNull(AppDns.validCustomUrl("http://dns.example/dns-query"))
        assertNull(AppDns.validCustomUrl("not a url"))
        assertNull(AppDns.validCustomUrl(null))
    }

    @Test
    fun `the services resolve through DNS over HTTPS, the system is left as it is`() {
        assertNull(AppDns.resolverFor(DnsChoice.SYSTEM, null))
        assertNotNull(AppDns.resolverFor(DnsChoice.CLOUDFLARE, null))
        assertNull(AppDns.resolverFor(DnsChoice.CUSTOM, "ftp://x"))
        assertNotNull(AppDns.resolverFor(DnsChoice.CUSTOM, "https://dns.example/dns-query"))
    }
}
