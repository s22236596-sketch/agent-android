package com.agent.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Base64

class GitHub(private val token: () -> String?, private val approve: (String, String) -> Boolean = { _, _ -> false }) {
    private fun api(path: String, method: String = "GET", body: JSONObject? = null): String {
        val headers = buildMap {
            put("Accept", "application/vnd.github+json")
            token()?.let { put("Authorization", "Bearer $it") }
            if (body != null) put("Content-Type", "application/json")
        }
        val r = Net.request("https://api.github.com$path", method, headers, body?.toString())
        when (r.code) {
            401 -> error("GitHub login expire ya galat hai. Plugins mein dobara connect karo.")
            403 -> error("GitHub ne mana kiya (permission ya rate limit)")
            404 -> error("GitHub par nahi mila ya access nahi hai")
        }
        check(r.code in 200..299) { "GitHub HTTP ${r.code}" }
        return r.text
    }

    private fun objects(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it) }
    private fun repoPath(repo: String): String {
        require(Regex("[\\w.-]+/[\\w.-]+").matches(repo) && ".." !in repo) { "repo 'owner/name' format mein do" }
        return "/repos/$repo"
    }

    fun user(): String = JSONObject(api("/user")).getString("login")
    fun repos(): List<String> = objects(JSONArray(api("/user/repos?per_page=100&sort=pushed"))).map { it.getString("full_name") }

    /** Directory listing, or file text. */
    fun browse(repo: String, path: String): Pair<List<Pair<String, Boolean>>?, String?> {
        require(".." !in path.split('/')) { "Invalid path" }
        val encoded = path.split('/').filter { it.isNotEmpty() }.joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val raw = api("${repoPath(repo)}/contents/$encoded")
        if (raw.trimStart().startsWith("[")) {
            return objects(JSONArray(raw)).map { it.getString("path") to (it.getString("type") == "dir") } to null
        }
        val content = JSONObject(raw).optString("content").replace("\n", "")
        return null to String(Base64.getDecoder().decode(content))
    }

    fun tools(): List<AgentTool> {
        val repo = Param("repo", "owner/name")
        return listOf(
            AgentTool("github_my_repos", "List the user's GitHub repositories.", emptyList<Param>()) { _, _ -> repos().joinToString("\n").ifEmpty { "No repositories" } },
            AgentTool("github_search_repos", "Search public GitHub repositories.", listOf(Param("query", "search text"))) { a, _ ->
                val r = JSONObject(api("/search/repositories?per_page=8&q=" + URLEncoder.encode(a.getString("query"), "UTF-8")))
                objects(r.getJSONArray("items")).joinToString("\n") { "${it.getString("full_name")} (${it.optInt("stargazers_count")} stars): ${it.optString("description")}" }
            },
            AgentTool("github_repo", "Details of one repository.", listOf(repo)) { a, _ ->
                val r = JSONObject(api(repoPath(a.getString("repo"))))
                listOf("full_name", "description", "language", "default_branch", "private", "open_issues_count", "stargazers_count", "pushed_at", "html_url")
                    .joinToString("\n") { "$it: ${r.opt(it)}" }
            },
            AgentTool("github_read", "List a folder or read a file in a repository.", listOf(repo, Param("path", "file or folder path, empty for root", false))) { a, _ ->
                val (dir, file) = browse(a.getString("repo"), a.optString("path"))
                file ?: dir!!.joinToString("\n") { if (it.second) it.first + "/" else it.first }
            },
            AgentTool("github_issues", "Open issues and pull requests of a repository.", listOf(repo)) { a, _ ->
                objects(JSONArray(api(repoPath(a.getString("repo")) + "/issues?per_page=15"))).joinToString("\n") {
                    "#${it.getInt("number")} ${if (it.has("pull_request")) "[PR]" else "[issue]"} ${it.getString("title")} ${it.getString("html_url")}"
                }.ifEmpty { "No open issues or pull requests" }
            },
            AgentTool("github_commits", "Recent commits of a repository.", listOf(repo)) { a, _ ->
                objects(JSONArray(api(repoPath(a.getString("repo")) + "/commits?per_page=10"))).joinToString("\n") {
                    "${it.getString("sha").take(7)} ${it.getJSONObject("commit").getString("message").lineSequence().first()}"
                }
            },
            AgentTool("github_create_issue", "Create an issue. The user must approve it first.", listOf(repo, Param("title", "issue title"), Param("body", "issue text", false))) { a, _ ->
                val path = repoPath(a.getString("repo"))
                check(approve("GitHub issue banayein?", "${a.getString("repo")}\n${a.getString("title")}\n\n${a.optString("body")}")) { "User ne mana kar diya" }
                JSONObject(api("$path/issues", "POST", JSONObject().put("title", a.getString("title")).put("body", a.optString("body")))).getString("html_url")
            },
        )
    }

    companion object {
        private fun form(url: String, fields: Map<String, String>): JSONObject {
            val body = fields.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
            return JSONObject(Net.request(url, "POST", mapOf("Accept" to "application/json", "Content-Type" to "application/x-www-form-urlencoded"), body).text)
        }

        fun deviceStart(clientId: String, scope: String) = form("https://github.com/login/device/code", mapOf("client_id" to clientId, "scope" to scope))

        fun devicePoll(clientId: String, deviceCode: String) = form(
            "https://github.com/login/oauth/access_token",
            mapOf("client_id" to clientId, "device_code" to deviceCode, "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"),
        )
    }
}
