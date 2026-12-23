package com.agent.app

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class Approval(val title: String, val detail: String, val answer: CompletableDeferred<Boolean>)

/** Asks the user before anything that changes data outside the app. No answer means no. */
class Approvals {
    val pending = MutableStateFlow<Approval?>(null)

    @Synchronized
    fun ask(title: String, detail: String): Boolean {
        val request = Approval(title, detail.take(1500), CompletableDeferred())
        pending.value = request
        val ok = runBlocking { withTimeoutOrNull(120_000) { request.answer.await() } } == true
        pending.value = null
        return ok
    }
}

data class McpServer(
    val id: String, val name: String, val url: String, val enabled: Boolean, val autoAllow: Boolean,
    val disabledTools: Set<String>,
)

data class McpState(val status: String = "Disconnected", val tools: List<JSONObject> = emptyList(), val log: List<String> = emptyList())

class McpManager(context: Context, private val secrets: Secrets, private val approvals: Approvals) {
    private val prefs = context.getSharedPreferences("mcp", Context.MODE_PRIVATE)
    private val clients = java.util.concurrent.ConcurrentHashMap<String, McpClient>()
    val servers = MutableStateFlow(load())
    val states = MutableStateFlow<Map<String, McpState>>(emptyMap())

    private fun load(): List<McpServer> {
        val a = JSONArray(prefs.getString("servers", "[]"))
        return (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            val off = o.optJSONArray("off") ?: JSONArray()
            McpServer(o.getString("id"), o.getString("name"), o.getString("url"), o.optBoolean("enabled", true), o.optBoolean("auto"),
                (0 until off.length()).map { off.getString(it) }.toSet())
        }
    }

    private fun save(list: List<McpServer>) {
        servers.value = list
        prefs.edit().putString("servers", JSONArray(list.map {
            JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("enabled", it.enabled)
                .put("auto", it.autoAllow).put("off", JSONArray(it.disabledTools.toList()))
        }).toString()).apply()
    }

    fun add(name: String, url: String, token: String): McpServer {
        require(url.startsWith("http://") || url.startsWith("https://")) { "URL http(s):// se shuru ho" }
        val server = McpServer(UUID.randomUUID().toString().take(8), name.ifBlank { "server" }, url.trim(), true, false, emptySet())
        secrets.put("mcp_${server.id}", token.trim())
        save(servers.value + server)
        return server
    }

    fun update(server: McpServer) = save(servers.value.map { if (it.id == server.id) server else it })

    fun remove(id: String) {
        disconnect(id)
        secrets.put("mcp_$id", null)
        save(servers.value.filter { it.id != id })
    }

    private fun state(id: String, line: String, status: String? = null, tools: List<JSONObject>? = null) {
        states.update { map ->
            val old = map[id] ?: McpState()
            map + (id to McpState(status ?: old.status, tools ?: old.tools, (old.log + Diag.redact(line)).takeLast(60)))
        }
    }

    /** Blocking; call off the main thread. */
    fun connect(server: McpServer) {
        state(server.id, "Connecting to ${server.url}", "Connecting")
        try {
            val client = McpClient(server.url, secrets.get("mcp_${server.id}"))
            client.connect()
            val tools = client.listTools()
            clients[server.id] = client
            state(server.id, "Connected, ${tools.size} tools", "Connected", tools)
        } catch (e: Exception) {
            clients.remove(server.id)
            state(server.id, "Error: ${e.message}", "Error: ${e.message?.take(120)}", emptyList())
        }
    }

    fun disconnect(id: String) {
        clients.remove(id)
        state(id, "Disconnected", "Disconnected", emptyList())
    }

    /** Tools of every enabled server, connecting on demand. */
    fun tools(): List<AgentTool> = servers.value.filter { it.enabled }.flatMap { server ->
        if (clients[server.id] == null) connect(server)
        val client = clients[server.id] ?: return@flatMap emptyList()
        states.value[server.id]?.tools.orEmpty().filter { it.getString("name") !in server.disabledTools }.map { t ->
            val remote = t.getString("name")
            val local = ("mcp_${server.id}_$remote").replace(Regex("[^A-Za-z0-9_]"), "_").take(64)
            AgentTool(local, "${server.name}: ${t.optString("description").take(300)}",
                t.optJSONObject("inputSchema") ?: AgentTool.schemaOf(emptyList())) { args, _ ->
                check(server.autoAllow || approvals.ask("MCP tool chalayein?", "${server.name} → $remote\n$args")) { "User ne mana kar diya" }
                state(server.id, "call $remote")
                try {
                    client.call(remote, args).also { state(server.id, "ok $remote") }
                } catch (e: Exception) {
                    state(server.id, "failed $remote: ${e.message}")
                    throw e
                }
            }
        }
    }
}
