package com.agent.app

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class Approval(
    val title: String,
    val detail: String,
    val answer: CompletableDeferred<Boolean>,
    val category: String = "Permission",
    val source: String = "AGENT",
)

/** Asks the user before anything that changes data outside the app. No answer means no. */
class Approvals {
    val pending = MutableStateFlow<Approval?>(null)
    var onRequest: ((Approval) -> Unit)? = null
    var onCleared: (() -> Unit)? = null

    fun resolve(allow: Boolean) {
        pending.value?.answer?.complete(allow)
    }

    fun cancelPending() {
        pending.value?.answer?.complete(false)
    }

    @Synchronized
    fun ask(title: String, detail: String, category: String = "Action", source: String = "AGENT"): Boolean {
        val request = Approval(title, detail.take(1800), CompletableDeferred(), category, source)
        pending.value = request
        runCatching { onRequest?.invoke(request) }
        val ok = runBlocking { withTimeoutOrNull(120_000) { request.answer.await() } } == true
        pending.value = null
        runCatching { onCleared?.invoke() }
        return ok
    }
}

enum class McpStatus { DISCONNECTED, CONNECTING, AUTH_REQUIRED, CONNECTED, ERROR }

data class McpPreset(
    val title: String,
    val subtitle: String,
    val url: String,
    val needsToken: Boolean,
    val defaultHeaders: Map<String, String> = emptyMap(),
)

val MCP_PRESETS = listOf(
    McpPreset(
        "GitHub MCP",
        "Official • Read-only (PAT)",
        "https://api.githubcopilot.com/mcp/readonly",
        needsToken = true,
    ),
    McpPreset(
        "GitHub Full",
        "Official • Repos/PRs/Issues",
        "https://api.githubcopilot.com/mcp/",
        needsToken = true,
    ),
    McpPreset(
        "DeepWiki",
        "Public repo docs • No auth",
        "https://mcp.deepwiki.com/mcp",
        needsToken = false,
    ),
    McpPreset(
        "Context7",
        "Live library docs • Streamable HTTP",
        "https://mcp.context7.com/mcp",
        needsToken = false,
    ),
)

data class McpServer(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean,
    val autoAllow: Boolean,
    val disabledTools: Set<String>,
    val headers: Map<String, String> = emptyMap(),
    val authMode: String = "auto",
)

data class McpState(
    val status: String = "Disconnected",
    val phase: McpStatus = McpStatus.DISCONNECTED,
    val tools: List<JSONObject> = emptyList(),
    val resources: List<JSONObject> = emptyList(),
    val prompts: List<JSONObject> = emptyList(),
    val serverInfo: McpServerInfo? = null,
    val latencyMs: Long = 0L,
    val wwwAuth: String = "",
    val log: List<String> = emptyList(),
)

class McpManager(context: Context, private val secrets: Secrets, private val approvals: Approvals) {
    private val prefs = context.getSharedPreferences("mcp", Context.MODE_PRIVATE)
    private val clients = ConcurrentHashMap<String, McpClient>()
    private val pendingOAuthMap = ConcurrentHashMap<String, PendingMcpOAuth>()
    val servers = MutableStateFlow(load())
    val states = MutableStateFlow<Map<String, McpState>>(emptyMap())

    private fun load(): List<McpServer> = runCatching {
        val a = JSONArray(prefs.getString("servers", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            val off = o.optJSONArray("off") ?: JSONArray()
            val hdrObj = o.optJSONObject("headers")
            val hdrMap = buildMap {
                if (hdrObj != null) {
                    val keys = hdrObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        put(k, hdrObj.optString(k))
                    }
                }
            }
            McpServer(
                id = o.getString("id"),
                name = o.getString("name"),
                url = o.getString("url"),
                enabled = o.optBoolean("enabled", true),
                autoAllow = o.optBoolean("auto"),
                disabledTools = (0 until off.length()).map { off.getString(it) }.toSet(),
                headers = hdrMap,
                authMode = o.optString("authMode", "auto"),
            )
        }
    }.getOrDefault(emptyList())

    private fun save(list: List<McpServer>) {
        servers.value = list
        prefs.edit().putString(
            "servers",
            JSONArray(list.map { s ->
                val hdrJson = JSONObject()
                s.headers.forEach { (k, v) -> hdrJson.put(k, v) }
                JSONObject()
                    .put("id", s.id)
                    .put("name", s.name)
                    .put("url", s.url)
                    .put("enabled", s.enabled)
                    .put("auto", s.autoAllow)
                    .put("off", JSONArray(s.disabledTools.toList()))
                    .put("headers", hdrJson)
                    .put("authMode", s.authMode)
            }).toString(),
        ).apply()
    }

    fun hasToken(id: String): Boolean = !secrets.get("mcp_$id").isNullOrBlank()

    fun add(name: String, url: String, token: String, headers: Map<String, String> = emptyMap()): McpServer {
        val cleanUrl = McpClient.validateServerUrl(url)
        val server = McpServer(
            id = UUID.randomUUID().toString().take(8),
            name = name.trim().ifBlank { "MCP Server" },
            url = cleanUrl,
            enabled = true,
            autoAllow = false,
            disabledTools = emptySet(),
            headers = headers.filterKeys { it.isNotBlank() }.filterValues { it.isNotBlank() },
            authMode = if (token.isNotBlank()) "token" else "auto",
        )
        if (token.isNotBlank()) secrets.put("mcp_${server.id}", token.trim())
        save(servers.value + server)
        return server
    }

    fun edit(server: McpServer, newToken: String?) {
        val cleanUrl = McpClient.validateServerUrl(server.url)
        if (newToken != null && newToken.isNotBlank()) {
            secrets.put("mcp_${server.id}", newToken.trim())
        }
        update(server.copy(url = cleanUrl, name = server.name.trim().ifBlank { "MCP Server" }))
    }

    fun update(server: McpServer) = save(servers.value.map { if (it.id == server.id) server else it })

    fun remove(id: String) {
        disconnect(id)
        secrets.put("mcp_$id", null)
        secrets.put("mcp_refresh_$id", null)
        save(servers.value.filter { it.id != id })
        states.update { it - id }
    }

    private fun updateState(
        id: String,
        line: String,
        status: String? = null,
        phase: McpStatus? = null,
        tools: List<JSONObject>? = null,
        resources: List<JSONObject>? = null,
        prompts: List<JSONObject>? = null,
        serverInfo: McpServerInfo? = null,
        latencyMs: Long? = null,
        wwwAuth: String? = null,
    ) {
        states.update { map ->
            val old = map[id] ?: McpState()
            map + (id to McpState(
                status = status ?: old.status,
                phase = phase ?: old.phase,
                tools = tools ?: old.tools,
                resources = resources ?: old.resources,
                prompts = prompts ?: old.prompts,
                serverInfo = serverInfo ?: old.serverInfo,
                latencyMs = latencyMs ?: old.latencyMs,
                wwwAuth = wwwAuth ?: old.wwwAuth,
                log = (old.log + Diag.redact(line)).takeLast(80),
            ))
        }
    }

    /** Blocking; call off the main thread. */
    fun connect(server: McpServer, timeoutMs: Int = 20_000): Boolean {
        updateState(server.id, "Connecting to ${server.url}", "Connecting…", McpStatus.CONNECTING, wwwAuth = "")
        return try {
            val start = System.currentTimeMillis()
            val client = McpClient(server.url, secrets.get("mcp_${server.id}"), server.headers, timeoutMs)
            val info = client.connect()
            val tools = runCatching { client.listTools() }.getOrDefault(emptyList())
            val resources = runCatching { client.listResources() }.getOrDefault(emptyList())
            val prompts = runCatching { client.listPrompts() }.getOrDefault(emptyList())
            val latency = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            clients.put(server.id, client)?.close()
            val label = "Connected • ${tools.size} tools" +
                (if (resources.isNotEmpty()) ", ${resources.size} res" else "") +
                (if (prompts.isNotEmpty()) ", ${prompts.size} prompts" else "")
            updateState(
                server.id,
                "$label (${latency} ms)",
                label,
                McpStatus.CONNECTED,
                tools = tools,
                resources = resources,
                prompts = prompts,
                serverInfo = info,
                latencyMs = latency,
            )
            true
        } catch (e: McpAuthRequiredException) {
            clients.remove(server.id)?.close()
            updateState(
                server.id,
                "Auth required: ${e.message}",
                "Sign in required (401)",
                McpStatus.AUTH_REQUIRED,
                tools = emptyList(),
                resources = emptyList(),
                prompts = emptyList(),
                wwwAuth = e.wwwAuthenticate,
            )
            false
        } catch (e: Exception) {
            clients.remove(server.id)?.close()
            val msg = Diag.redact(e.message ?: e.javaClass.simpleName)
            updateState(
                server.id,
                "Error: $msg",
                "Error: ${msg.take(100)}",
                McpStatus.ERROR,
                tools = emptyList(),
                resources = emptyList(),
                prompts = emptyList(),
            )
            false
        }
    }

    fun ping(server: McpServer): Result<Long> = runCatching {
        val client = clients[server.id] ?: run {
            check(connect(server, 10_000)) { states.value[server.id]?.status ?: "Connect fail" }
            clients[server.id]!!
        }
        val ms = client.ping()
        updateState(server.id, "Ping OK (${ms} ms)", latencyMs = ms)
        ms
    }

    fun disconnect(id: String) {
        clients.remove(id)?.close()
        updateState(id, "Disconnected", "Disconnected", McpStatus.DISCONNECTED, emptyList(), emptyList(), emptyList(), latencyMs = 0L)
    }

    fun startOAuth(server: McpServer, staticClientId: String = ""): Result<String> = runCatching {
        val wwwAuth = states.value[server.id]?.wwwAuth.orEmpty()
        val started = McpOAuth.discoverAndStart(server.id, server.url, wwwAuth, staticClientId)
        pendingOAuthMap[started.pending.state] = started.pending
        updateState(server.id, "Browser OAuth login shuru hua…", "Waiting for browser login…", McpStatus.AUTH_REQUIRED)
        started.authorizeUrl
    }

    /** Completes browser OAuth redirect (agent://oauth/callback?code=...&state=...). */
    fun finishOAuth(uri: Uri): Result<McpServer> = runCatching {
        check(uri.scheme == "agent" && uri.host == "oauth" && uri.path == "/callback" && uri.fragment == null) {
            "Invalid OAuth callback URL"
        }
        val error = uri.getQueryParameter("error")
        if (!error.isNullOrBlank()) {
            val desc = uri.getQueryParameter("error_description") ?: error
            error("OAuth cancel/fail: $desc")
        }
        val state = uri.getQueryParameter("state").orEmpty()
        val code = uri.getQueryParameter("code").orEmpty()
        val pending = pendingOAuthMap.remove(state) ?: error("OAuth session expire ya invalid state")
        check(code.isNotBlank()) { "Authorization code nahi mila" }
        val server = servers.value.firstOrNull { it.id == pending.serverId } ?: error("Server hata diya gaya hai")
        check(server.url == pending.serverUrl) { "MCP server URL changed during OAuth; sign in again" }
        val tokens = McpOAuth.exchangeCode(pending, code)
        val access = tokens.optString("access_token").ifBlank { error("OAuth access_token nahi mila") }
        secrets.put("mcp_${pending.serverId}", access)
        tokens.optString("refresh_token").takeIf { it.isNotBlank() }?.let { secrets.put("mcp_refresh_${pending.serverId}", it) }
        update(server.copy(authMode = "oauth", enabled = true))
        updateState(server.id, "OAuth token mil gaya, connecting…", "Connecting…", McpStatus.CONNECTING)
        check(connect(server)) {
            states.value[server.id]?.status ?: "OAuth token saved, but MCP connection failed"
        }
        server
    }

    fun callDirect(server: McpServer, toolName: String, argsJson: String): Result<String> = runCatching {
        val client = clients[server.id] ?: run {
            check(connect(server, 10_000)) { states.value[server.id]?.status ?: "Connect fail" }
            clients[server.id]!!
        }
        val args = JSONObject(argsJson.ifBlank { "{}" })
        updateState(server.id, "test call $toolName")
        client.call(toolName, args).also { updateState(server.id, "ok $toolName") }
    }

    fun readResource(server: McpServer, uri: String): Result<String> = runCatching {
        val client = clients[server.id] ?: run {
            check(connect(server, 10_000)) { states.value[server.id]?.status ?: "Connect fail" }
            clients[server.id]!!
        }
        updateState(server.id, "read resource $uri")
        client.readResource(uri)
    }

    fun getPrompt(server: McpServer, name: String, argsJson: String = "{}"): Result<String> = runCatching {
        val client = clients[server.id] ?: run {
            check(connect(server, 10_000)) { states.value[server.id]?.status ?: "Connect fail" }
            clients[server.id]!!
        }
        updateState(server.id, "get prompt $name")
        client.getPrompt(name, JSONObject(argsJson.ifBlank { "{}" }))
    }

    fun connectedCount(): Int = servers.value.count { it.enabled && states.value[it.id]?.phase == McpStatus.CONNECTED }
    fun totalToolCount(): Int = servers.value.filter { it.enabled }.sumOf { s ->
        val st = states.value[s.id] ?: return@sumOf 0
        st.tools.count { it.getString("name") !in s.disabledTools }
    }

    /** Short status summary injected into the system prompt so the AI always knows what is connected. */
    fun summaryForPrompt(): String {
        val list = servers.value
        if (list.isEmpty()) return ""
        return buildString {
            append("Connected MCP servers:\n")
            list.forEach { s ->
                val st = states.value[s.id]
                val status = if (!s.enabled) "disabled" else st?.phase?.name?.lowercase() ?: "disconnected"
                val tCount = st?.tools?.count { it.getString("name") !in s.disabledTools } ?: 0
                val rCount = st?.resources?.size ?: 0
                val pCount = st?.prompts?.size ?: 0
                append("- ${s.name}: $status ($tCount tools, $rCount resources, $pCount prompts)\n")
            }
        }.trim()
    }

    /** Tools of every enabled server (fast connect timeout so unreachable servers never hang chat). */
    fun tools(localOnly: Boolean = false): List<AgentTool> {
        val configured = servers.value
        if (configured.isEmpty()) return emptyList()
        // Keep status visibility for every saved server, but while offline only
        // attempt connections to explicit loopback endpoints.
        val eligible = configured.filter { it.enabled && (!localOnly || McpClient.isLoopbackUrl(it.url)) }
        val out = mutableListOf<AgentTool>()

        // Always provide live MCP inspection tool so "check karo MCP se kya connected hai" works accurately.
        out += AgentTool(
            "mcp_status",
            "List all configured MCP servers, connection status, tools, resources, and prompts.",
            emptyList(),
        ) { _, _ ->
            buildString {
                configured.forEach { s ->
                    val st = states.value[s.id] ?: McpState()
                    append("${s.name} [${if (!s.enabled) "disabled" else st.phase.name}] (${s.url})\n")
                    if (st.tools.isNotEmpty()) append("  Tools: ${st.tools.joinToString { it.getString("name") }}\n")
                    if (st.resources.isNotEmpty()) append("  Resources: ${st.resources.joinToString { it.optString("uri") }}\n")
                    if (st.prompts.isNotEmpty()) append("  Prompts: ${st.prompts.joinToString { it.optString("name") }}\n")
                    if (st.phase == McpStatus.ERROR || st.phase == McpStatus.AUTH_REQUIRED) append("  Note: ${st.status}\n")
                }
            }.ifBlank { "No MCP servers configured" }
        }

        val hasResources = eligible.any { !states.value[it.id]?.resources.isNullOrEmpty() }
        if (hasResources) {
            out += AgentTool(
                "mcp_read_resource",
                "Read an MCP resource URI from a connected MCP server.",
                listOf(Param("server", "MCP server name"), Param("uri", "resource URI")),
            ) { a, _ ->
                val srv = eligible.firstOrNull { it.name.equals(a.getString("server"), true) }
                    ?: error("Server nahi mila: ${a.getString("server")}")
                readResource(srv, a.getString("uri")).getOrThrow()
            }
        }

        eligible.forEach { server ->
            if (clients[server.id] == null) connect(server, timeoutMs = 6000)
            val client = clients[server.id] ?: return@forEach
            val st = states.value[server.id] ?: return@forEach
            st.tools.filter { it.getString("name") !in server.disabledTools }.forEach { t ->
                val remote = t.getString("name")
                val local = ("mcp_${server.id}_$remote").replace(Regex("[^A-Za-z0-9_]"), "_").take(64)
                out += AgentTool(
                    local,
                    "${server.name}: ${t.optString("description").take(300)}",
                    t.optJSONObject("inputSchema") ?: AgentTool.schemaOf(emptyList()),
                ) { args, _ ->
                    check(
                        server.autoAllow || approvals.ask(
                            "MCP tool chalayein?",
                            "$remote\n\n$args",
                            category = "MCP Tool",
                            source = server.name,
                        )
                    ) { "User ne mana kar diya" }
                    updateState(server.id, "call $remote")
                    try {
                        client.call(remote, args).also { updateState(server.id, "ok $remote") }
                    } catch (e: Exception) {
                        updateState(server.id, "failed $remote: ${e.message}")
                        throw e
                    }
                }
            }
        }
        return out
    }
}
