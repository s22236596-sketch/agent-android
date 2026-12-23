package com.agent.app

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** Pure JVM text extraction, smart project ZIP indexing, and WAV helpers (unit tested off-device). */
object Text {
    private val TEXT_EXT = setOf(
        "txt", "md", "csv", "json", "xml", "log", "kt", "kts", "java", "py", "js", "jsx", "ts", "tsx",
        "html", "css", "scss", "sh", "bash", "zsh", "gradle", "yaml", "yml", "toml", "ini", "properties",
        "c", "cc", "cpp", "h", "hpp", "rs", "go", "sql", "tsv", "rb", "php", "swift", "dart", "proto",
        "graphql", "env", "gitignore", "dockerfile", "makefile",
    )

    private val NOISE_DIRS = setOf(
        "node_modules", ".git", "build", ".gradle", "dist", "out", "target", "__pycache__",
        ".idea", ".vscode", "vendor", "venv", ".venv", ".next", "coverage", ".cache", "pods",
    )

    private val NOISE_FILES = setOf(
        "package-lock.json", "yarn.lock", "pnpm-lock.yaml", "cargo.lock", "poetry.lock",
        "composer.lock", "gemfile.lock", "go.sum", "ds_store", ".ds_store",
    )

    private val PRIORITY_FILES = setOf(
        "readme.md", "readme.txt", "readme", "androidmanifest.xml", "build.gradle.kts", "build.gradle",
        "settings.gradle.kts", "package.json", "pyproject.toml", "cargo.toml", "go.mod", "pom.xml",
        "main.py", "main.kt", "mainactivity.kt", "app.kt", "app.tsx", "app.jsx", "app.js",
        "index.ts", "index.tsx", "index.js", "index.html", "dockerfile", "docker-compose.yml",
    )

    fun isTextName(name: String): Boolean {
        val base = name.substringAfterLast('/').lowercase()
        if (base == "dockerfile" || base == "makefile" || base == "readme" || base == "license") return true
        return base.substringAfterLast('.', "") in TEXT_EXT
    }

    fun isNoisePath(path: String): Boolean {
        val normalized = path.replace('\\', '/')
        val parts = normalized.split('/').filter { it.isNotEmpty() }
        if (parts.dropLast(1).any { it.lowercase() in NOISE_DIRS }) return true
        val file = parts.lastOrNull()?.lowercase() ?: return false
        if (file in NOISE_FILES) return true
        if (file.endsWith(".min.js") || file.endsWith(".min.css") || file.endsWith(".map") || file.endsWith(".lock")) return true
        return false
    }

    fun read(input: InputStream, limit: Int): String = input.use {
        if (limit <= 0) return@use ""
        val reader = it.reader()
        val buffer = CharArray(limit)
        var n = 0
        while (n < limit) {
            val got = reader.read(buffer, n, limit - n)
            if (got < 0) break
            n += got
        }
        String(buffer, 0, n)
    }

    fun xmlToText(xml: String): String = xml
        .replace(Regex("</w:p>"), "\n")
        .replace(Regex("<w:tab/>"), "\t")
        .replace(Regex("<[^>]+>"), "")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    fun docx(file: File, limit: Int): String = ZipFile(file).use { zip ->
        val entry = requireNotNull(zip.getEntry("word/document.xml")) { "Valid DOCX nahi hai" }
        xmlToText(read(zip.getInputStream(entry), limit * 8)).trim().take(limit)
    }

    private fun queryTerms(query: String): List<String> =
        query.lowercase().split(Regex("[^a-z0-9_.-]+")).filter { it.length >= 2 }.distinct().take(16)

    private fun scoreEntry(entry: ZipEntry, terms: List<String>): Int {
        val lower = entry.name.replace('\\', '/').lowercase()
        val base = lower.substringAfterLast('/')
        var score = 0
        if (base in PRIORITY_FILES) score += 30
        if (lower.startsWith("src/") || "/src/" in lower) score += 8
        for (t in terms) {
            if (base == t || base.substringBeforeLast('.') == t) score += 45
            else if (t in base) score += 25
            else if (t in lower) score += 12
        }
        // Prefer concise source files over huge dumps when budgets are tight.
        if (entry.size in 1..20_000) score += 6
        else if (entry.size > 200_000) score -= 12
        return score
    }

    /**
     * Context-smart ZIP preview: skips build/noise folders, builds a compact file tree,
     * and ranks text files by query relevance + entry points so local models never waste context.
     */
    fun zip(file: File, limit: Int, query: String = ""): String = ZipFile(file).use { zip ->
        val all = zip.entries().asSequence().filter { !it.isDirectory }.toList()
        val clean = all.filterNot { isNoisePath(it.name) }
        val skipped = all.size - clean.size
        val terms = queryTerms(query)
        val sorted = clean.sortedWith(compareByDescending<ZipEntry> { scoreEntry(it, terms) }.thenBy { it.name })
        val out = StringBuilder("ZIP contents (${clean.size} files")
        if (skipped > 0) out.append(", $skipped build/noise skipped")
        out.append("):\n")
        val treeCap = minOf(sorted.size, 80)
        val treeLimit = (limit * 0.30).toInt().coerceAtLeast(450)
        var listed = 0
        for (e in sorted.take(treeCap)) {
            val sizeLabel = if (e.size >= 0) "${e.size}B" else "?"
            val line = "- ${e.name} ($sizeLabel)\n"
            if (out.length + line.length > treeLimit && listed >= 8) break
            out.append(line)
            listed++
        }
        if (clean.size > listed) out.append("... (+${clean.size - listed} more files; use zip_list/zip_search/zip_read)\n")

        val textFiles = sorted.filter { isTextName(it.name) }
        val perFileCap = (limit / 3).coerceIn(800, 3500)
        for (e in textFiles) {
            val room = limit - out.length
            if (room < 180) break
            val header = "\n--- ${e.name} ---\n"
            if (room <= header.length + 40) break
            val snippet = runCatching { read(zip.getInputStream(e), minOf(room - header.length, perFileCap)) }.getOrDefault("")
            if (snippet.isNotBlank()) {
                out.append(header).append(snippet)
                if (e.size > snippet.length) out.append("\n...[truncated, total ~${e.size}B]")
            }
        }
        out.toString().take(limit)
    }

    /** Lists files inside a ZIP optionally filtered by prefix or substring. */
    fun zipList(file: File, filter: String = "", maxItems: Int = 120): String = ZipFile(file).use { zip ->
        val needle = filter.trim().lowercase()
        val matches = zip.entries().asSequence()
            .filter { !it.isDirectory && !isNoisePath(it.name) }
            .filter { needle.isEmpty() || needle in it.name.lowercase() }
            .sortedBy { it.name }
            .toList()
        if (matches.isEmpty()) return@use "No files matched '$filter'"
        buildString {
            append("Found ${matches.size} files:\n")
            matches.take(maxItems).forEach { e ->
                append("- ").append(e.name).append(" (").append(if (e.size >= 0) "${e.size}B" else "?").append(")\n")
            }
            if (matches.size > maxItems) append("... +${matches.size - maxItems} more")
        }
    }

    /** Reads a slice of a specific file inside a ZIP with offset pagination. */
    fun zipRead(file: File, entryPath: String, offset: Int = 0, maxChars: Int = 3500): String = ZipFile(file).use { zip ->
        val normalized = entryPath.trim().replace('\\', '/').removePrefix("./")
        val entry = zip.getEntry(normalized)
            ?: zip.entries().asSequence().firstOrNull { !it.isDirectory && it.name.replace('\\', '/').equals(normalized, true) }
            ?: zip.entries().asSequence().firstOrNull { !it.isDirectory && it.name.replace('\\', '/').endsWith("/$normalized", true) }
            ?: return@use "File not found in ZIP: $entryPath"
        val safeOffset = offset.coerceAtLeast(0)
        val safeMax = maxChars.coerceIn(200, 8000)
        val full = read(zip.getInputStream(entry), minOf(250_000, safeOffset + safeMax + 1))
        if (safeOffset >= full.length) return@use "Offset $safeOffset past end of ${entry.name} (${full.length} chars)"
        val slice = full.substring(safeOffset, minOf(full.length, safeOffset + safeMax))
        val more = if (full.length > safeOffset + safeMax) "\n...[more at offset=${safeOffset + safeMax}]" else ""
        "File: ${entry.name} (offset=$safeOffset, showing ${slice.length} chars)\n```\n$slice\n```$more"
    }

    /** Searches text inside all non-noise text files of a ZIP, returning file:line snippets. */
    fun zipSearch(file: File, query: String, maxHits: Int = 25): String = ZipFile(file).use { zip ->
        val needle = query.trim().lowercase()
        require(needle.isNotEmpty()) { "Search query empty hai" }
        val hits = mutableListOf<String>()
        for (e in zip.entries().asSequence().filter { !it.isDirectory && !isNoisePath(it.name) && isTextName(it.name) }) {
            if (hits.size >= maxHits) break
            if (e.size > 512_000) continue
            val content = runCatching { read(zip.getInputStream(e), 120_000) }.getOrNull() ?: continue
            content.lineSequence().forEachIndexed { idx, line ->
                if (hits.size < maxHits && needle in line.lowercase()) {
                    hits += "${e.name}:${idx + 1}: ${line.trim().take(160)}"
                }
            }
        }
        if (hits.isEmpty()) "No matches for '$query'" else hits.joinToString("\n")
    }
}

object Wav {
    fun header(dataSize: Int, rate: Int = 16000): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt(36 + dataSize); put("WAVEfmt ".toByteArray()); putInt(16)
        putShort(1); putShort(1); putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
        put("data".toByteArray()); putInt(dataSize)
    }.array()

    fun to16kMono(pcm: ByteArray, rate: Int, channels: Int, maxSeconds: Int): ByteArray {
        if (pcm.isEmpty() || rate <= 0 || channels <= 0 || maxSeconds <= 0) return ByteArray(0)
        val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val frames = samples.limit() / channels
        if (frames <= 0) return ByteArray(0)
        val outFrames = minOf((frames.toLong() * 16000 / rate).toInt(), 16000 * maxSeconds)
        if (outFrames <= 0) return ByteArray(0)
        val out = ByteBuffer.allocate(outFrames * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until outFrames) {
            val src = minOf((i.toLong() * rate / 16000).toInt(), frames - 1)
            var sum = 0
            for (c in 0 until channels) sum += samples.get(src * channels + c)
            out.putShort((sum / channels).toShort())
        }
        return out.array()
    }
}
