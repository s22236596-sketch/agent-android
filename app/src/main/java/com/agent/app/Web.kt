package com.agent.app

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLDecoder
import java.net.URLEncoder

data class Hit(val title: String, val url: String, val snippet: String)

class Web(private val timeoutMs: Int = 15000, private val retries: Int = 1, private val searx: String = "", private val maxResults: Int = 5) {
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun get(url: String, publicOnly: Boolean = false) =
        Net.request(url, timeoutMs = timeoutMs, retries = retries, publicOnly = publicOnly)

    fun search(query: String): List<Hit> {
        val providers = buildList {
            if (searx.isNotBlank()) add({ searx(query) })
            add({ duck(query) })
            add({ wikipedia(query) })
        }
        var failure: Exception? = null
        for (provider in providers) {
            try {
                val hits = rank(query, provider())
                if (hits.isNotEmpty()) return hits.take(maxResults)
            } catch (e: Exception) {
                failure = e
            }
        }
        if (failure != null) throw IllegalStateException("Search fail: ${failure.message}")
        return emptyList()
    }

    private fun searx(query: String): List<Hit> {
        val r = get(searx.trimEnd('/') + "/search?format=json&q=" + enc(query))
        check(r.code in 200..299) { "SearXNG HTTP ${r.code}" }
        val a = JSONObject(r.text).getJSONArray("results")
        return (0 until a.length()).map { a.getJSONObject(it) }.map { Hit(it.optString("title"), it.optString("url"), it.optString("content")) }
    }

    private fun duck(query: String): List<Hit> {
        val r = get("https://html.duckduckgo.com/html/?q=" + enc(query))
        check(r.code == 200) { "DuckDuckGo HTTP ${r.code}" }
        return Jsoup.parse(r.text).select(".result:not(.result--ad)").mapNotNull { e ->
            val link = e.selectFirst("a.result__a") ?: return@mapNotNull null
            var url = link.attr("href")
            if ("uddg=" in url) url = URLDecoder.decode(url.substringAfter("uddg=").substringBefore("&"), "UTF-8")
            if (!url.startsWith("http")) null else Hit(link.text(), url, e.selectFirst(".result__snippet")?.text().orEmpty())
        }
    }

    private fun wikipedia(query: String): List<Hit> {
        val r = get("https://en.wikipedia.org/w/api.php?action=query&list=search&format=json&srlimit=$maxResults&srsearch=" + enc(query))
        check(r.code in 200..299) { "Wikipedia HTTP ${r.code}" }
        val root = JSONObject(r.text)
        root.optJSONObject("error")?.let { error("Wikipedia: ${it.optString("info", it.optString("code"))}") }
        val a = root.getJSONObject("query").getJSONArray("search")
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            val title = it.getString("title")
            Hit(title, "https://en.wikipedia.org/wiki/" + enc(title.replace(' ', '_')), Jsoup.parse(it.optString("snippet")).text())
        }
    }

    fun rank(query: String, hits: List<Hit>): List<Hit> {
        val words = query.lowercase().split(Regex("\\W+")).filter { it.length > 2 }
        return hits.distinctBy { it.url.substringAfter("://").removePrefix("www.").substringBefore('#').trimEnd('/') }
            .withIndex()
            .sortedByDescending { (i, h) ->
                val hay = (h.title + " " + h.snippet).lowercase()
                words.count { it in hay } * 2 - i
            }
            .map { it.value }
    }

    fun page(url: String, query: String): String {
        val r = get(url, publicOnly = true)
        check(r.code == 200) { "HTTP ${r.code}" }
        if (!r.type.contains("html")) {
            check(r.type.startsWith("text/") || r.type.contains("json")) { "Ye web page nahi hai (${r.type})" }
            return r.text.take(3500)
        }
        val doc = Jsoup.parse(r.text, r.url)
        val files = doc.select("a[href]").map { it.absUrl("href") }
            .filter { Regex("\\.(apk|zip|pdf|exe|dmg|tar\\.gz|msi|deb)($|\\?)", RegexOption.IGNORE_CASE).containsMatchIn(it) }
            .distinct().take(8)
        doc.select("script,style,nav,footer,header,aside,form,noscript,iframe").remove()
        val root = doc.selectFirst("article") ?: doc.selectFirst("main") ?: doc.body()
        val words = query.lowercase().split(Regex("\\W+")).filter { it.length > 2 }
        val parts = root.select("p,li,h1,h2,h3,td,pre").map { it.text() }.filter { it.length > 30 }.distinct()
        val chosen = parts.withIndex().sortedByDescending { (i, p) -> words.count { it in p.lowercase() } * 1000 - i }
            .take(12).sortedBy { it.index }.joinToString("\n") { it.value }
        val body = chosen.ifBlank { root.text() }.take(3500)
        return "Title: ${doc.title()}\nURL: ${r.url}\n$body" + if (files.isEmpty()) "" else "\nFile links on page:\n" + files.joinToString("\n")
    }

    /** Distinguishes a real file from a web page by following redirects and reading headers. */
    fun checkDownload(url: String): JSONObject {
        var r = Net.request(url, "HEAD", timeoutMs = timeoutMs, retries = retries, publicOnly = true)
        if (r.code == 405 || r.code == 403) r = Net.request(url, headers = mapOf("Range" to "bytes=0-0"), maxBytes = 1, timeoutMs = timeoutMs, publicOnly = true)
        val ok = r.code in 200..299
        val isFile = ok && (!r.type.contains("text/html") || r.headers["content-disposition"]?.contains("attachment") == true)
        return JSONObject().put("status", r.code).put("final_url", r.url).put("content_type", r.type)
            .put("size_bytes", r.headers["content-range"]?.substringAfter('/') ?: r.headers["content-length"])
            .put("is_direct_file", isFile)
    }

    private fun imagesResponse(url: String): JSONObject {
        var lastFailure: String? = null
        repeat(3) { attempt ->
            val response = get(url)
            val transientHttp = response.code == 429 || response.code in 500..504
            if (transientHttp) {
                lastFailure = "HTTP ${response.code}"
                if (attempt < 2) {
                    val retryAfter = response.headers["retry-after"]?.toLongOrNull()
                    val delayMs = retryAfter?.times(1000L)?.coerceIn(250L, 5000L) ?: (500L shl attempt)
                    try {
                        Thread.sleep(delayMs)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw IllegalStateException("Image search retry interrupted", e)
                    }
                }
                return@repeat
            }
            check(response.code in 200..299) { "Image search HTTP ${response.code}" }
            val root = JSONObject(response.text)
            val apiError = root.optJSONObject("error")
            if (apiError != null) {
                val code = apiError.optString("code")
                val info = apiError.optString("info", code)
                val transientApi = code in setOf("maxlag", "ratelimited", "readonly") ||
                    info.contains("too busy", ignoreCase = true) ||
                    info.contains("temporarily unavailable", ignoreCase = true)
                if (!transientApi) error("Image search: $info")
                lastFailure = "Image search: $info"
                if (attempt < 2) {
                    try {
                        Thread.sleep(500L shl attempt)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw IllegalStateException("Image search retry interrupted", e)
                    }
                }
                return@repeat
            }
            return root
        }
        error("Image search failed after 3 attempts: ${lastFailure ?: "unknown transient error"}")
    }

    fun images(query: String): JSONArray {
        val search = enc("$query filetype:bitmap")
        val commonsUrl =
            "https://commons.wikimedia.org/w/api.php?action=query&format=json&generator=search&gsrnamespace=6&gsrlimit=6" +
                "&prop=imageinfo&iiprop=url%7Cmime&iiurlwidth=640&gsrsearch=$search"
        val wikipediaUrl =
            "https://en.wikipedia.org/w/api.php?action=query&format=json&generator=search&gsrnamespace=6&gsrlimit=6" +
                "&prop=imageinfo&iiprop=url%7Cmime&iiurlwidth=640&gsrsearch=$search"
        val commons = runCatching { imagesResponse(commonsUrl) }.getOrNull()
        val commonsPages = commons?.optJSONObject("query")?.optJSONObject("pages")
        // Commons search can be temporarily unavailable; use Wikipedia's file index as a real fallback.
        val root = if (commonsPages != null && commonsPages.length() > 0) commons!! else imagesResponse(wikipediaUrl)
        val pages = root.optJSONObject("query")?.optJSONObject("pages") ?: return JSONArray()
        val items = pages.keys().asSequence().map { pages.getJSONObject(it) }.sortedBy { it.optInt("index") }.mapNotNull { p ->
            val info = p.optJSONArray("imageinfo")?.optJSONObject(0) ?: return@mapNotNull null
            val imageUrl = info.optString("thumburl").ifBlank { info.optString("url") }
            if (imageUrl.isBlank()) return@mapNotNull null
            JSONObject().put("url", imageUrl).put("page", info.optString("descriptionurl"))
                .put("title", p.optString("title").removePrefix("File:").substringBeforeLast('.'))
        }.toList()
        return JSONArray(items)
    }

    fun tools(): List<AgentTool> = listOf(
        AgentTool("web_search", "Search the internet for current or unknown facts. Cite results as [n].", listOf(Param("query", "search query"))) { a, run ->
            val hits = search(a.getString("query"))
            if (hits.isEmpty()) "No results" else hits.joinToString("\n\n") { "[${run.cite(it.url, it.title, it.snippet)}] ${it.title}\n${it.url}\n${it.snippet}" }
        },
        AgentTool("fetch_page", "Read the text of one web page to verify details.", listOf(Param("url", "page URL"), Param("query", "what to look for", false))) { a, run ->
            val text = page(a.getString("url"), a.optString("query"))
            val finalUrl = text.substringAfter("URL: ", "").substringBefore('\n').ifBlank { a.getString("url") }
            "[${run.cite(finalUrl, text.substringAfter("Title: ", "").substringBefore('\n').ifBlank { finalUrl })}] $text"
        },
        AgentTool("check_download", "Verify whether a URL is a direct file download before calling it one.", listOf(Param("url", "URL to check"))) { a, _ ->
            checkDownload(a.getString("url")).toString()
        },
        AgentTool("image_search", "Find photos of a place, thing or person to show the user. Call once per subject.", listOf(Param("subject", "what to show"))) { a, run ->
            val items = images(a.getString("subject"))
            if (items.length() == 0) "No images found" else {
                run.addImages(a.getString("subject"), items)
                "${items.length()} images of ${a.getString("subject")} are now shown to the user automatically. Do not write image links."
            }
        },
    )
}
