package com.agent.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

/** Raised when a Streamable HTTP MCP server requires OAuth/Bearer authorization (HTTP 401). */
class McpAuthRequiredException(val wwwAuthenticate: String, message: String) : Exception(message)

data class McpServerInfo(
    val name: String = "",
    val version: String = "",
    val protocolVersion: String = "2025-06-18",
    val instructions: String = "",
    val hasTools: Boolean = true,
    val hasResources: Boolean = false,
    val hasPrompts: Boolean = false,
)

/**
 * Full Model Context Protocol client for Streamable HTTP transport (2025-06-18 / 2025-03-26 / 2025-11-25).
 * Supports tools, resources, prompts, ping, custom headers, session DELETE cleanup, and 401 auth detection.
 */
class McpClient(
    private val url: String,
    private val token: String?,
    private val customHeaders: Map<String, String> = emptyMap(),
    private val timeoutMs: Int = 20000,
) {
    @Volatile private var session: String? = null
    @Volatile private var protocolVersion: String = "2025-06-18"
    private val nextId = AtomicInteger(1)
    @Volatile var info: McpServerInfo = McpServerInfo()
        private set

    private fun buildHeaders(includeJson: Boolean = true): Map<String, String> = buildMap {
        if (includeJson) put("Content-Type", "application/json")
        put("Accept", "application/json, text/event-stream")
        put("MCP-Protocol-Version", protocolVersion)
        session?.let { put("Mcp-Session-Id", it) }
        val reserved = setOf("authorization", "proxy-authorization", "host", "cookie", "content-length",
            "transfer-encoding", "connection", "content-type", "accept", "mcp-protocol-version", "mcp-session-id")
        customHeaders.forEach { (k, v) ->
            val key = k.trim()
            val value = v.trim()
            val tokenPunctuation = setOf('!', '#', '$', '%', '&', '\'', '*', '+', '-', '.', '^', '_', '`', '|', '~')
            require(key.isNotBlank() && key.all { it.isLetterOrDigit() || it in tokenPunctuation } &&
                '\r' !in value && '\n' !in value) {
                "Invalid MCP header"
            }
            require(key.lowercase() !in reserved) { "Reserved MCP header cannot be overridden: $key" }
            if (key.isNotBlank() && value.isNotBlank()) put(key, value)
        }
        if (!token.isNullOrBlank()) {
            require(isSecureForToken(url)) { "Token sirf https ya exact localhost par bheja jayega" }
            put("Authorization", "Bearer $token")
        }
    }

    private fun post(payload: JSONObject): Response {
        val r = Net.request(url, "POST", buildHeaders(true), payload.toString(), timeoutMs)
        if (r.code == 401) {
            val wwwAuth = r.headers["www-authenticate"].orEmpty()
            throw McpAuthRequiredException(wwwAuth, "MCP HTTP 401: Sign in ya token chahiye")
        }
        check(r.code in 200..299) { "MCP HTTP ${r.code}: ${r.text.take(200)}" }
        r.headers["mcp-session-id"]?.takeIf { it.isNotBlank() }?.let { session = it }
        return r
    }

    private fun rpc(method: String, params: JSONObject = JSONObject()): JSONObject {
        val id = nextId.getAndIncrement()
        val r = post(JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params))
        val reply = parse(r.type, r.text, id)
        require(reply.optString("jsonrpc") == "2.0") { "MCP response has an invalid JSON-RPC version" }
        require(reply.has("id") && reply.optInt("id", Int.MIN_VALUE) == id) { "MCP response ID does not match the request" }
        reply.optJSONObject("error")?.let { error("MCP: ${it.optString("message", it.toString())}") }
        return reply.optJSONObject("result") ?: JSONObject()
    }

    fun connect(): McpServerInfo {
        validateServerUrl(url)
        session = null
        val result = rpc(
            "initialize",
            JSONObject()
                .put("protocolVersion", "2025-06-18")
                .put("capabilities", JSONObject())
                .put("clientInfo", JSONObject().put("name", "AGENT").put("version", "0.3.0")),
        )
        val negotiated = result.optString("protocolVersion").ifBlank { "2025-06-18" }
        protocolVersion = negotiated
        val srv = result.optJSONObject("serverInfo")
        val caps = result.optJSONObject("capabilities") ?: JSONObject()
        info = McpServerInfo(
            name = srv?.optString("name").orEmpty(),
            version = srv?.optString("version").orEmpty(),
            protocolVersion = negotiated,
            instructions = result.optString("instructions").take(800),
            hasTools = caps.has("tools") || caps.length() == 0,
            hasResources = caps.has("resources"),
            hasPrompts = caps.has("prompts"),
        )
        runCatching { post(JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized")) }
        return info
    }

    fun close() {
        val sid = session ?: return
        session = null
        runCatching {
            val h = buildHeaders(includeJson = false).toMutableMap()
            h["Mcp-Session-Id"] = sid
            Net.request(url, "DELETE", h, null, timeoutMs = 4000)
        }
    }

    fun ping(): Long {
        val start = System.currentTimeMillis()
        runCatching { rpc("ping") }.onFailure { if (it is McpAuthRequiredException) throw it }
        return (System.currentTimeMillis() - start).coerceAtLeast(1L)
    }

    fun listTools(maxCount: Int = 150): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        var cursor: String? = null
        do {
            val result = rpc("tools/list", JSONObject().apply { cursor?.let { put("cursor", it) } })
            val a = result.optJSONArray("tools") ?: break
            for (i in 0 until a.length()) out.add(a.getJSONObject(i))
            cursor = result.optString("nextCursor").ifEmpty { null }
        } while (cursor != null && out.size < maxCount)
        return out
    }

    fun listResources(maxCount: Int = 80): List<JSONObject> {
        if (!info.hasResources) return emptyList()
        val out = mutableListOf<JSONObject>()
        var cursor: String? = null
        do {
            val result = runCatching {
                rpc("resources/list", JSONObject().apply { cursor?.let { put("cursor", it) } })
            }.getOrNull() ?: break
            val a = result.optJSONArray("resources") ?: break
            for (i in 0 until a.length()) out.add(a.getJSONObject(i))
            cursor = result.optString("nextCursor").ifEmpty { null }
        } while (cursor != null && out.size < maxCount)
        return out
    }

    fun readResource(uri: String): String {
        val result = rpc("resources/read", JSONObject().put("uri", uri))
        val contents = result.optJSONArray("contents") ?: JSONArray()
        return (0 until contents.length()).joinToString("\n") { i ->
            val item = contents.getJSONObject(i)
            item.optString("text").ifBlank { "[${item.optString("mimeType", "binary")} resource: ${item.optString("uri", uri)}]" }
        }.ifBlank { "Empty resource" }
    }

    fun listPrompts(maxCount: Int = 60): List<JSONObject> {
        if (!info.hasPrompts) return emptyList()
        val out = mutableListOf<JSONObject>()
        var cursor: String? = null
        do {
            val result = runCatching {
                rpc("prompts/list", JSONObject().apply { cursor?.let { put("cursor", it) } })
            }.getOrNull() ?: break
            val a = result.optJSONArray("prompts") ?: break
            for (i in 0 until a.length()) out.add(a.getJSONObject(i))
            cursor = result.optString("nextCursor").ifEmpty { null }
        } while (cursor != null && out.size < maxCount)
        return out
    }

    fun getPrompt(name: String, args: JSONObject = JSONObject()): String {
        val params = JSONObject().put("name", name)
        if (args.length() > 0) params.put("arguments", args)
        val result = rpc("prompts/get", params)
        val messages = result.optJSONArray("messages") ?: JSONArray()
        return (0 until messages.length()).joinToString("\n\n") { i ->
            val msg = messages.getJSONObject(i)
            val role = msg.optString("role", "user")
            val content = msg.optJSONObject("content")
            val text = content?.optString("text").orEmpty().ifBlank { msg.optString("content") }
            "[$role]\n$text"
        }.ifBlank { result.optString("description", "Empty prompt") }
    }

    fun call(name: String, args: JSONObject): String {
        val result = rpc("tools/call", JSONObject().put("name", name).put("arguments", args))
        val content = result.optJSONArray("content") ?: JSONArray()
        val text = (0 until content.length()).map { content.getJSONObject(it) }.joinToString("\n") { item ->
            when (item.optString("type")) {
                "text" -> item.optString("text")
                "resource" -> item.optJSONObject("resource")?.optString("text").orEmpty().ifBlank { "[resource]" }
                else -> "[${item.optString("type", "data")} content]"
            }
        }
        check(!result.optBoolean("isError")) { text.ifBlank { "Tool reported an error" } }
        return text.ifBlank { result.optJSONObject("structuredContent")?.toString().orEmpty().ifBlank { "OK" } }
    }

    companion object {
        private fun isLoopbackHost(host: String): Boolean {
            val normalized = host.lowercase().removePrefix("[").removeSuffix("]").trimEnd('.')
            return normalized == "localhost" || normalized == "127.0.0.1" || normalized == "::1"
        }

        /** Validate an MCP endpoint before saving it or making a network request. */
        fun validateServerUrl(raw: String): String {
            val uri = URI(raw.trim())
            val scheme = uri.scheme?.lowercase()
            val host = uri.host
            require(uri.isAbsolute && (scheme == "https" || scheme == "http") && !host.isNullOrBlank()) {
                "MCP URL must be an absolute HTTP(S) URL with a valid host"
            }
            require(uri.rawUserInfo == null && uri.rawFragment == null) {
                "MCP URL must not contain credentials or a fragment"
            }
            require(uri.port == -1 || uri.port in 1..65535) { "Invalid MCP URL port" }
            require(scheme == "https" || isLoopbackHost(host)) {
                "Remote MCP servers must use HTTPS; HTTP is allowed only for localhost"
            }
            return uri.toASCIIString()
        }

        fun isSecureForToken(url: String): Boolean = runCatching {
            val uri = URI(validateServerUrl(url))
            uri.scheme.equals("https", true) ||
                (uri.scheme.equals("http", true) && isLoopbackHost(uri.host.orEmpty()))
        }.getOrDefault(false)

        /** True only for an explicitly configured loopback MCP endpoint. */
        fun isLoopbackUrl(url: String): Boolean = runCatching {
            isLoopbackHost(URI(validateServerUrl(url)).host.orEmpty())
        }.getOrDefault(false)

        /** Parses JSON or SSE stream responses, safely ignoring keepalive comments and unrelated notifications. */
        fun parse(type: String, body: String, id: Int): JSONObject {
            val trimmed = body.trim()
            if (trimmed.isEmpty()) error("MCP server ne khaali reply diya")
            if (!type.contains("event-stream", ignoreCase = true) && trimmed.startsWith("{")) {
                return JSONObject(trimmed).also { response ->
                    require(response.has("id") && response.optInt("id", Int.MIN_VALUE) == id) {
                        "MCP response ID does not match the request"
                    }
                }
            }
            val events = body.replace("\r\n", "\n").split("\n\n")
            for (event in events) {
                val dataLines = event.lines()
                    .filter { it.startsWith("data:") }
                    .map { it.removePrefix("data:").trimStart() }
                if (dataLines.isEmpty()) continue
                val data = dataLines.joinToString("\n").trim()
                if (data.isEmpty() || data == "[DONE]") continue
                val json = runCatching { JSONObject(data) }.getOrNull() ?: continue
                if (json.has("id") && json.optInt("id", -1) == id) return json
            }
            // Fallback: plain JSON body even if server mislabeled Content-Type.
            val json = runCatching { JSONObject(trimmed) }.getOrNull() ?: error("MCP server ne reply nahi diya")
            require(json.has("id") && json.optInt("id", Int.MIN_VALUE) == id) {
                "MCP response ID does not match the request"
            }
            return json
        }
    }
}

/** Pending OAuth 2.1 + PKCE session for a remote MCP server. */
data class PendingMcpOAuth(
    val serverId: String,
    val serverUrl: String,
    val tokenEndpoint: String,
    val clientId: String,
    val codeVerifier: String,
    val state: String,
    val redirectUri: String,
    val allowLoopbackOAuth: Boolean = false,
)

data class McpOAuthStart(
    val authorizeUrl: String,
    val pending: PendingMcpOAuth,
)

/**
 * Pure-Kotlin MCP OAuth 2.1 discovery & PKCE helper:
 * RFC 9728 Protected Resource Metadata -> RFC 8414 Auth Server Metadata -> RFC 7591 Dynamic Client Registration.
 */
object McpOAuth {
    const val REDIRECT_URI = "agent://oauth/callback"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun randomUrlSafe(bytes: Int): String {
        val raw = ByteArray(bytes)
        SecureRandom().nextBytes(raw)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
    }

    fun pkceChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    private fun isLoopbackHost(host: String): Boolean {
        val normalized = host.lowercase().removePrefix("[").removeSuffix("]").trimEnd('.')
        return normalized == "localhost" || normalized == "127.0.0.1" || normalized == "::1"
    }

    /** OAuth endpoints must be HTTPS; plain HTTP is permitted only for a loopback dev server. */
    fun validateOAuthEndpoint(raw: String, allowLoopbackHttp: Boolean = false): String {
        val uri = URI(raw.trim())
        val scheme = uri.scheme?.lowercase()
        val host = uri.host
        val loopback = !host.isNullOrBlank() && isLoopbackHost(host)
        require(uri.isAbsolute && !host.isNullOrBlank() &&
            (if (loopback) allowLoopbackHttp && (scheme == "http" || scheme == "https") else scheme == "https")) {
            "OAuth endpoints must use HTTPS (HTTP only on localhost MCP servers)"
        }
        require(uri.rawUserInfo == null && uri.rawFragment == null) {
            "OAuth endpoint must not contain credentials or a fragment"
        }
        require(uri.port == -1 || uri.port in 1..65535) { "Invalid OAuth endpoint port" }
        return uri.toASCIIString()
    }

    fun isSafeOAuthEndpoint(raw: String): Boolean =
        runCatching { validateOAuthEndpoint(raw); true }.getOrDefault(false)

    fun isMatchingIssuer(expected: String, actual: String, allowLoopbackHttp: Boolean = false): Boolean =
        runCatching {
            validateOAuthEndpoint(expected, allowLoopbackHttp).trimEnd('/') ==
                validateOAuthEndpoint(actual, allowLoopbackHttp).trimEnd('/')
        }.getOrDefault(false)

    private fun fetchJson(rawUrl: String, allowLoopbackHttp: Boolean = false): JSONObject? = runCatching {
        val endpoint = validateOAuthEndpoint(rawUrl, allowLoopbackHttp)
        val local = allowLoopbackHttp && isLoopbackHost(URI(endpoint).host.orEmpty())
        val r = Net.request(endpoint, "GET", mapOf("Accept" to "application/json"),
            timeoutMs = 10_000, publicOnly = !local, followRedirects = !local)
        if (r.code in 200..299) JSONObject(r.text) else null
    }.getOrNull()

    fun discoverAndStart(serverId: String, serverUrl: String, wwwAuthenticate: String = "", staticClientId: String = ""): McpOAuthStart {
        val safeServerUrl = McpClient.validateServerUrl(serverUrl)
        val parsed = URI(safeServerUrl)
        val allowLoopbackOAuth = isLoopbackHost(parsed.host.orEmpty())
        val origin = "${parsed.scheme}://${parsed.rawAuthority}"
        val resourcePath = parsed.path.orEmpty().trimEnd('/')

        // 1. Parse resource_metadata from WWW-Authenticate header if present.
        val metaHint = Regex("resource_metadata=\"([^\"]+)\"").find(wwwAuthenticate)?.groupValues?.get(1)
        val prmCandidates = buildList {
            if (!metaHint.isNullOrBlank()) add(metaHint)
            if (resourcePath.isNotEmpty()) add("$origin/.well-known/oauth-protected-resource$resourcePath")
            add("$origin/.well-known/oauth-protected-resource")
        }
        val prm = prmCandidates.firstNotNullOfOrNull { fetchJson(it, allowLoopbackOAuth) }
        val authServerRaw = prm?.optJSONArray("authorization_servers")?.optString(0)?.trimEnd('/')?.ifBlank { null } ?: origin
        val authServer = validateOAuthEndpoint(authServerRaw, allowLoopbackOAuth).trimEnd('/')
        val scope = prm?.optJSONArray("scopes_supported")?.let { a ->
            (0 until minOf(a.length(), 6)).joinToString(" ") { a.getString(it) }
        }.orEmpty()

        // 2. Fetch Authorization Server metadata (RFC 8414 or OpenID fallback).
        val asMeta = fetchJson("$authServer/.well-known/oauth-authorization-server", allowLoopbackOAuth)
            ?: fetchJson("$authServer/.well-known/openid-configuration", allowLoopbackOAuth)
            ?: error("Is server par OAuth metadata nahi mila. Personal Access Token / Bearer token se connect karo.")
        val issuer = asMeta.optString("issuer").ifBlank { error("OAuth metadata issuer missing") }
        check(isMatchingIssuer(authServer, issuer, allowLoopbackOAuth)) { "OAuth metadata issuer mismatch" }
        val authEndpoint = validateOAuthEndpoint(
            asMeta.optString("authorization_endpoint").ifBlank { error("OAuth authorization_endpoint missing") }, allowLoopbackOAuth)
        val authHost = URI(authEndpoint).host.orEmpty()
        if (isLoopbackHost(authHost)) require(allowLoopbackOAuth) { "OAuth authorization endpoint cannot target localhost" }
        else Net.requirePublic(authHost)
        val tokenEndpoint = validateOAuthEndpoint(
            asMeta.optString("token_endpoint").ifBlank { error("OAuth token_endpoint missing") }, allowLoopbackOAuth)

        // 3. Use static Client ID or RFC 7591 Dynamic Client Registration.
        val clientId = staticClientId.trim().ifBlank {
            val regEndpointRaw = asMeta.optString("registration_endpoint")
            if (regEndpointRaw.isBlank()) {
                error("Ye server auto OAuth login (Dynamic Client Registration) support nahi karta. Token (PAT) se connect karo.")
            }
            val regEndpoint = validateOAuthEndpoint(regEndpointRaw, allowLoopbackOAuth)
            val regLocal = allowLoopbackOAuth && isLoopbackHost(URI(regEndpoint).host.orEmpty())
            val payload = JSONObject()
                .put("client_name", "AGENT Android")
                .put("redirect_uris", JSONArray().put(REDIRECT_URI))
                .put("grant_types", JSONArray().put("authorization_code").put("refresh_token"))
                .put("response_types", JSONArray().put("code"))
                .put("token_endpoint_auth_method", "none")
            val reg = Net.request(regEndpoint, "POST", mapOf("Content-Type" to "application/json", "Accept" to "application/json"),
                payload.toString(), timeoutMs = 12_000, publicOnly = !regLocal)
            check(reg.code in 200..299) { "OAuth registration fail (HTTP ${reg.code}). Token se connect karo." }
            JSONObject(reg.text).optString("client_id").ifBlank { error("OAuth server ne client_id nahi diya") }
        }

        val verifier = randomUrlSafe(32)
        val challenge = pkceChallenge(verifier)
        val state = randomUrlSafe(16)
        val sep = if ('?' in authEndpoint) "&" else "?"
        val authUrl = buildString {
            append(authEndpoint).append(sep)
            append("response_type=code")
            append("&client_id=").append(enc(clientId))
            append("&redirect_uri=").append(enc(REDIRECT_URI))
            append("&code_challenge=").append(enc(challenge))
            append("&code_challenge_method=S256")
            append("&state=").append(enc(state))
            append("&resource=").append(enc(safeServerUrl))
            if (scope.isNotBlank()) append("&scope=").append(enc(scope))
        }
        return McpOAuthStart(authUrl, PendingMcpOAuth(serverId, safeServerUrl, tokenEndpoint, clientId, verifier, state, REDIRECT_URI, allowLoopbackOAuth))
    }

    fun exchangeCode(pending: PendingMcpOAuth, code: String): JSONObject {
        val endpoint = validateOAuthEndpoint(pending.tokenEndpoint, pending.allowLoopbackOAuth)
        val local = pending.allowLoopbackOAuth && isLoopbackHost(URI(endpoint).host.orEmpty())
        val body = listOf(
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to pending.redirectUri,
            "client_id" to pending.clientId,
            "code_verifier" to pending.codeVerifier,
            "resource" to pending.serverUrl,
        ).joinToString("&") { "${it.first}=${enc(it.second)}" }
        val r = Net.request(
            endpoint,
            "POST",
            mapOf("Content-Type" to "application/x-www-form-urlencoded", "Accept" to "application/json"),
            body,
            timeoutMs = 15_000,
            publicOnly = !local,
        )
        check(r.code in 200..299) { "Token exchange fail (HTTP ${r.code}): ${r.text.take(180)}" }
        return JSONObject(r.text).also { tokens ->
            val tokenType = tokens.optString("token_type")
            require(tokenType.isBlank() || tokenType.equals("Bearer", true)) { "OAuth server returned an unsupported token type" }
        }
    }
}
