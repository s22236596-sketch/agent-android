package com.agent.app

import org.json.JSONArray
import org.json.JSONObject

/** Live record of what tools did during one answer; persisted as the message's meta. */
class ToolRun(private val onChange: () -> Unit = {}) {
    private val events = mutableListOf<JSONObject>()
    private val sources = LinkedHashMap<String, JSONObject>()
    private val images = mutableListOf<JSONObject>()
    private var thinking = false
    private var phase: String? = null
    var tokens: JSONObject? = null

    fun setThinking(active: Boolean, notify: Boolean = true) {
        val changed = synchronized(this) {
            if (thinking == active) false else {
                thinking = active
                true
            }
        }
        if (changed && notify) onChange()
    }

    fun setPhase(text: String?, notify: Boolean = true) {
        val changed = synchronized(this) {
            if (phase == text) false else {
                phase = text
                true
            }
        }
        if (changed && notify) onChange()
    }

    fun start(name: String, args: String): JSONObject {
        val e = JSONObject()
            .put("name", name)
            .put("args", args.take(240))
            .put("state", "running")
            .put("startedAt", System.currentTimeMillis())
        synchronized(this) { events.add(e) }
        onChange()
        return e
    }

    fun finish(e: JSONObject, ok: Boolean, detail: String) {
        synchronized(this) {
            val start = e.optLong("startedAt", 0L)
            if (start > 0L) e.put("ms", (System.currentTimeMillis() - start).coerceAtLeast(0L))
            e.put("state", if (ok) "done" else "failed").put("detail", detail.take(900))
        }
        onChange()
    }

    /** Returns the citation number for a URL. Stores optional snippet for rich source previews. */
    @Synchronized
    fun cite(url: String, title: String, snippet: String = ""): Int {
        val existing = sources[url]
        if (existing == null) {
            sources[url] = JSONObject()
                .put("url", url)
                .put("title", title.ifBlank { url })
                .put("snippet", snippet.take(240))
        } else {
            if (existing.optString("title").isBlank() && title.isNotBlank()) existing.put("title", title)
            if (existing.optString("snippet").isBlank() && snippet.isNotBlank()) existing.put("snippet", snippet.take(240))
        }
        return sources.keys.indexOf(url) + 1
    }

    @Synchronized
    fun addImages(query: String, items: JSONArray) {
        images.add(JSONObject().put("query", query).put("items", items))
    }

    @Synchronized
    fun json(): String = JSONObject()
        .put("tools", JSONArray(events))
        .put("sources", JSONArray(sources.values.toList()))
        .put("images", JSONArray(images))
        .put("thinking", thinking)
        .put("phase", phase)
        .put("tokens", tokens)
        .toString()
}

class Param(val name: String, val description: String, val required: Boolean = true, val type: String = "string")

class AgentTool(val name: String, val description: String, val schema: JSONObject, private val body: (JSONObject, ToolRun) -> String) {
    constructor(name: String, description: String, params: List<Param>, body: (JSONObject, ToolRun) -> String) :
        this(name, description, schemaOf(params), body)

    fun description(): String = JSONObject().put("name", name).put("description", description).put("parameters", schema).toString()

    /** Validates arguments, runs, records status. Failures are reported to the model as errors, never invented results. */
    fun execute(raw: String, run: ToolRun): String {
        val event = run.start(name, raw)
        return try {
            val args = JSONObject(raw.ifBlank { "{}" })
            val required = schema.optJSONArray("required") ?: JSONArray()
            for (i in 0 until required.length()) require(args.has(required.getString(i))) { "Missing argument: ${required.getString(i)}" }
            val result = body(args, run).take(6000)
            run.finish(event, true, result)
            result
        } catch (t: Exception) {
            val message = Diag.redact(t.message ?: t.javaClass.simpleName)
            Diag.log("tool $name: $message")
            run.finish(event, false, message)
            JSONObject().put("error", message).toString()
        }
    }

    companion object {
        fun schemaOf(params: List<Param>): JSONObject {
            val props = JSONObject()
            params.forEach { props.put(it.name, JSONObject().put("type", it.type).put("description", it.description)) }
            return JSONObject().put("type", "object").put("properties", props)
                .put("required", JSONArray(params.filter { it.required }.map { it.name }))
        }
    }
}
