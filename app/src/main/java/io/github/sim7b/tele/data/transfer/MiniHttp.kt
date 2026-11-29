package io.github.sim7b.tele.data.transfer

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder

/**
 * The few pieces of HTTP/1.1 the local servers of the app need (pages for a phone of the same network): one
 * request per connection, small heads and bodies only, read within their limits. Anything else is refused.
 */
object MiniHttp {

    class Request(val method: String, val target: String, val headers: Map<String, String>, val body: String) {
        val path: String get() = target.substringBefore('?')
        val query: Map<String, String> get() = target.substringAfter('?', "").let { if (it.isEmpty()) emptyMap() else parseForm(it) }

        fun header(name: String): String? = headers[name.lowercase()]

        /** Value of the cookie [name], null when absent. */
        fun cookie(name: String): String? = header("cookie")?.split(';')
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("$name=") }
            ?.substringAfter('=')
    }

    class Response(
        val status: Int,
        val body: ByteArray,
        val contentType: String = "text/html; charset=utf-8",
        val headers: Map<String, String> = emptyMap()
    ) {
        companion object {
            fun html(text: String, status: Int = 200) = Response(status, text.toByteArray())
            fun json(text: String, status: Int = 200) = Response(status, text.toByteArray(), "application/json; charset=utf-8")
            fun redirect(location: String, headers: Map<String, String> = emptyMap()) =
                Response(303, ByteArray(0), headers = headers + ("Location" to location))
            fun status(status: Int) = Response(status, ByteArray(0), "text/plain")
        }
    }

    /** Request line, headers and body; null when malformed or past [maxHead] / [maxBody] bytes. */
    fun read(input: InputStream, maxHead: Int = 8 * 1024, maxBody: Int = 4 * 1024): Request? {
        val head = readHead(input, maxHead) ?: return null
        val lines = head.split("\r\n")
        val parts = lines.first().split(' ')
        if (parts.size < 2) return null
        val headers = lines.drop(1).mapNotNull { line ->
            val name = line.substringBefore(':', "").trim().lowercase()
            if (name.isEmpty()) null else name to line.substringAfter(':').trim()
        }.toMap()
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        if (length !in 0..maxBody) return null
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val count = input.read(body, read, length - read)
            if (count < 0) return null
            read += count
        }
        return Request(parts[0], parts[1], headers, String(body, Charsets.UTF_8))
    }

    private fun readHead(input: InputStream, max: Int): String? {
        val bytes = ByteArrayOutputStream()
        var matched = 0
        val end = "\r\n\r\n"
        while (bytes.size() < max) {
            val value = input.read()
            if (value < 0) return null
            bytes.write(value)
            matched = if (value.toChar() == end[matched]) matched + 1 else if (value.toChar() == '\r') 1 else 0
            if (matched == end.length) return bytes.toString(Charsets.ISO_8859_1.name()).trimEnd()
        }
        return null
    }

    fun write(output: OutputStream, response: Response) {
        val reason = when (response.status) {
            200 -> "OK"
            303 -> "See Other"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            429 -> "Too Many Requests"
            else -> "Error"
        }
        val head = StringBuilder("HTTP/1.1 ${response.status} $reason\r\n")
            .append("Content-Type: ${response.contentType}\r\n")
            .append("Content-Length: ${response.body.size}\r\n")
            .append("Cache-Control: no-store\r\n")
            .append("X-Content-Type-Options: nosniff\r\n")
            .append("Referrer-Policy: no-referrer\r\n")
            .append("Connection: close\r\n")
        response.headers.forEach { (name, value) -> head.append("$name: $value\r\n") }
        head.append("\r\n")
        output.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        output.write(response.body)
        output.flush()
    }

    /** application/x-www-form-urlencoded pairs; malformed ones are left out. */
    fun parseForm(body: String): Map<String, String> =
        body.split('&').mapNotNull { pair ->
            val name = pair.substringBefore('=', "")
            if (name.isEmpty()) return@mapNotNull null
            try {
                URLDecoder.decode(name, "UTF-8") to URLDecoder.decode(pair.substringAfter('='), "UTF-8")
            } catch (e: IllegalArgumentException) {
                null
            }
        }.toMap()

    fun escape(text: String): String = text
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
}
