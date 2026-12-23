package com.agent.app

import org.json.JSONArray
import org.json.JSONObject

/** Minimal Model Context Protocol client for the Streamable HTTP transport. */
class McpClient(private val url: String, private val token: String?, private val timeoutMs: Int = 20000) {
    private var session: String? = null
    private var nextId = 1

    private fun post(payload: JSONObject): Response {
        val headers = buildMap {
            put("Content-Type", "application/json")
            put("Accept", "application/json, text/event-stream")
            put("MCP-Protocol-Version", "2025-06-18")
            session?.let { put("Mcp-Session-Id", it) }
            if (!token.isNullOrBlank()) {
                require(url.startsWith("https://") || url.startsWith("http://127.0.0.1") || url.startsWith("http://localhost")) {
                    "Token sirf https ya localhost par bheja jayega"
                }
                put("Authorization", "Bearer $token")
            }
        }
        val r = Net.request(url, "POST", headers, payload.toString(), timeoutMs)
        check(r.code in 200..299) { "MCP HTTP ${r.code}: ${r.text.take(200)}" }
        r.headers["mcp-session-id"]?.let { session = it }
        return r
    }

    private fun rpc(method: String, params: JSONObject): JSONObject {
        val id = nextId++
        val r = post(JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params))
        val reply = parse(r.type, r.text, id)
        reply.optJSONObject("error")?.let { error("MCP: ${it.optString("message")}") }
        return reply.getJSONObject("result")
    }

    fun connect() {
        session = null
        rpc("initialize", JSONObject().put("protocolVersion", "2025-06-18").put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "AGENT").put("version", "0.2")))
        post(JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized"))
    }

    fun listTools(): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        var cursor: String? = null
        do {
            val result = rpc("tools/list", JSONObject().apply { cursor?.let { put("cursor", it) } })
            val a = result.getJSONArray("tools")
            for (i in 0 until a.length()) out.add(a.getJSONObject(i))
            cursor = result.optString("nextCursor").ifEmpty { null }
        } while (cursor != null && out.size < 100)
        return out
    }

    fun call(name: String, args: JSONObject): String {
        val result = rpc("tools/call", JSONObject().put("name", name).put("arguments", args))
        val content = result.optJSONArray("content") ?: JSONArray()
        val text = (0 until content.length()).map { content.getJSONObject(it) }
            .joinToString("\n") { if (it.optString("type") == "text") it.optString("text") else "[${it.optString("type")} content]" }
        check(!result.optBoolean("isError")) { text.ifBlank { "Tool reported an error" } }
        return text
    }

    companion object {
        fun parse(type: String, body: String, id: Int): JSONObject {
            if (!type.contains("event-stream")) return JSONObject(body)
            val events = body.replace("\r\n", "\n").split("\n\n")
            for (event in events) {
                val data = event.lines().filter { it.startsWith("data:") }.joinToString("\n") { it.removePrefix("data:").trim() }
                if (data.isEmpty()) continue
                val json = JSONObject(data)
                if (json.optInt("id", -1) == id) return json
            }
            error("MCP server ne reply nahi diya")
        }
    }
}
