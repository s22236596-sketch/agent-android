package com.agent.app

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

class Response(val code: Int, val url: String, val headers: Map<String, String>, val body: ByteArray) {
    val text get() = String(body, Charsets.UTF_8)
    val type get() = headers["content-type"].orEmpty()
}

object Net {
    const val UA = "Mozilla/5.0 (Linux; Android 14) AGENT/0.3"

    fun request(
        url: String, method: String = "GET", headers: Map<String, String> = emptyMap(), body: String? = null,
        timeoutMs: Int = 15000, maxBytes: Int = 2_000_000, retries: Int = 0, publicOnly: Boolean = false,
        followRedirects: Boolean = true,
    ): Response {
        var failure: Exception? = null
        repeat(retries + 1) {
            try {
                return once(url, method, headers, body, timeoutMs, maxBytes, publicOnly, followRedirects)
            } catch (e: java.io.IOException) {
                failure = e
            }
        }
        throw failure!!
    }

    private fun once(start: String, method: String, headers: Map<String, String>, body: String?, timeoutMs: Int, maxBytes: Int,
        publicOnly: Boolean, followRedirects: Boolean): Response {
        var url = URL(start)
        repeat(6) {
            require(url.protocol == "http" || url.protocol == "https") { "Sirf http/https allowed hai" }
            if (publicOnly) requirePublic(url.host)
            val c = url.openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = timeoutMs
                c.readTimeout = timeoutMs
                c.requestMethod = method
                c.setRequestProperty("User-Agent", UA)
                headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
                if (body != null && method != "GET" && method != "HEAD") {
                    c.doOutput = true
                    c.outputStream.use { it.write(body.toByteArray()) }
                }
                val code = c.responseCode
                val location = c.getHeaderField("Location")
                if (followRedirects && code in 300..399 && location != null && (method == "GET" || method == "HEAD")) {
                    url = URL(url, location)
                    return@repeat
                }
                val map = c.headerFields.entries.filter { it.key != null }.associate { it.key.lowercase() to it.value.joinToString(",") }
                val out = ByteArrayOutputStream()
                if (method != "HEAD" && code != 204 && code != 304) {
                    val stream = runCatching { if (code >= 400) c.errorStream else c.inputStream }.getOrNull()
                    stream?.use { input ->
                        val buffer = ByteArray(16384)
                        while (out.size() < maxBytes) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                        }
                    }
                }
                return Response(code, url.toString(), map, out.toByteArray())
            } finally {
                c.disconnect()
            }
        }
        throw java.io.IOException("Bahut zyada redirects")
    }

    /** Stops a web page from steering the model into the phone or home network (checks all DNS records). */
    fun requirePublic(host: String) {
        val addresses = InetAddress.getAllByName(host)
        require(addresses.isNotEmpty()) { "Host resolve nahi hua" }
        for (a in addresses) {
            val bytes = a.address
            val uniqueLocal = bytes.size == 16 && (bytes[0].toInt() and 0xfe) == 0xfc
            val ipv6Documentation = bytes.size == 16 &&
                bytes[0] == 0x20.toByte() && bytes[1] == 0x01.toByte() &&
                bytes[2] == 0x0d.toByte() && bytes[3] == 0xb8.toByte()
            val v4 = bytes.size == 4
            val first = if (v4) bytes[0].toInt() and 0xff else -1
            val second = if (v4) bytes[1].toInt() and 0xff else -1
            val third = if (v4) bytes[2].toInt() and 0xff else -1
            val cgnat = v4 && first == 100 && (second and 0xc0) == 64
            val unspecified = v4 && first == 0
            // Non-global special-purpose IPv4 ranges not consistently classified by
            // InetAddress (documentation, benchmarking, deprecated relay, reserved).
            val reservedV4 = v4 && (
                (first == 192 && second == 0 && third == 0) ||
                    (first == 192 && second == 0 && third == 2) ||
                    (first == 192 && second == 88 && third == 99) ||
                    (first == 198 && second in 18..19) ||
                    (first == 198 && second == 51 && third == 100) ||
                    (first == 203 && second == 0 && third == 113) ||
                    first >= 240
                )
            require(
                !(a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || a.isAnyLocalAddress ||
                    a.isMulticastAddress || uniqueLocal || ipv6Documentation || cgnat || unspecified || reservedV4)
            ) { "Non-public network address blocked" }
        }
    }
}
