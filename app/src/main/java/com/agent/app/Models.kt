package com.agent.app

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest

data class ModelSpec(val file: String, val repo: String, val label: String, val sizeLabel: String, val capabilities: String) {
    val url get() = "https://huggingface.co/$repo/resolve/main/$file"
}

data class ImportProgress(val name: String, val copied: Long, val total: Long) {
    val fraction get() = if (total > 0) (copied.toFloat() / total).coerceIn(0f, 1f) else -1f
}

val CATALOG = listOf(
    ModelSpec(
        "gemma-4-E2B-it.litertlm",
        "litert-community/gemma-4-E2B-it-litert-lm",
        "Gemma 4 E2B",
        "2.5 GB",
        "Text • Photo • Audio • Tools",
    ),
    ModelSpec(
        "Qwen3-0.6B.litertlm",
        "litert-community/Qwen3-0.6B",
        "Qwen3 0.6B (Low RAM)",
        "0.6 GB",
        "Text • Fast • Low Memory",
    ),
)

class Models(private val context: Context) {
    val dir: File = File(context.getExternalFilesDir(null), "models").apply { mkdirs() }
    private val dm = context.getSystemService(DownloadManager::class.java)
    private val prefs = context.getSharedPreferences("models", Context.MODE_PRIVATE)
    val importProgress = MutableStateFlow<ImportProgress?>(null)

    fun installed(): List<File> = dir.listFiles { f -> f.name.endsWith(".litertlm") }?.sortedBy { it.name }.orEmpty()

    fun isImported(file: File): Boolean = prefs.getStringSet("imported", emptySet()).orEmpty().contains(file.name)

    private fun markImported(name: String, imported: Boolean) {
        val set = prefs.getStringSet("imported", emptySet()).orEmpty().toMutableSet()
        if (imported) set.add(name) else set.remove(name)
        prefs.edit().putStringSet("imported", set).apply()
    }

    fun delete(file: File): Boolean {
        val ok = runCatching { file.delete() }.getOrDefault(false)
        if (ok) markImported(file.name, false)
        return ok
    }

    fun download(spec: ModelSpec) {
        if (progress(spec) != null) return
        val part = File(dir, spec.file + ".part")
        part.delete()
        val request = DownloadManager.Request(Uri.parse(spec.url))
            .setTitle(spec.label)
            .setDestinationUri(Uri.fromFile(part))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
        prefs.edit().putLong(spec.file, dm.enqueue(request)).apply()
    }

    /** Download fraction 0..1 when actively downloading, or null otherwise. */
    fun progressFraction(spec: ModelSpec): Float? {
        val id = prefs.getLong(spec.file, -1)
        if (id < 0) return null
        dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
            if (!c.moveToFirst()) return@use
            val got = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            val st = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)).toInt()
            if (st == DownloadManager.STATUS_SUCCESSFUL) return 1f
            if (total > 0 && (st == DownloadManager.STATUS_RUNNING || st == DownloadManager.STATUS_PAUSED)) {
                return (got.toFloat() / total).coerceIn(0f, 1f)
            }
        }
        return null
    }

    /** Human readable download state, or null when nothing is downloading. */
    fun progress(spec: ModelSpec): String? {
        val id = prefs.getLong(spec.file, -1)
        if (id < 0) return null
        dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
            if (!c.moveToFirst()) return@use
            fun long(n: String) = c.getLong(c.getColumnIndexOrThrow(n))
            val got = long(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val total = long(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            return when (long(DownloadManager.COLUMN_STATUS).toInt()) {
                DownloadManager.STATUS_SUCCESSFUL -> "ready-to-verify"
                DownloadManager.STATUS_FAILED -> "failed (code ${long(DownloadManager.COLUMN_REASON)})"
                DownloadManager.STATUS_PAUSED -> "paused, network ka wait"
                else -> if (total > 0) "${got * 100 / total}% (${got / 1_000_000} / ${total / 1_000_000} MB)" else "starting…"
            }
        }
        return null
    }

    fun cancel(spec: ModelSpec) {
        val id = prefs.getLong(spec.file, -1)
        if (id >= 0) dm.remove(id)
        prefs.edit().remove(spec.file).apply()
        File(dir, spec.file + ".part").delete()
    }

    /** Checks SHA-256 against what Hugging Face publishes before accepting the file. */
    suspend fun verify(spec: ModelSpec): String = withContext(Dispatchers.IO) {
        val part = File(dir, spec.file + ".part")
        val metadata = Net.request(
            "https://huggingface.co/api/models/${spec.repo}/tree/main",
            timeoutMs = 15_000,
            maxBytes = 2_000_000,
            publicOnly = true,
        )
        check(metadata.code in 200..299) { "Hugging Face metadata HTTP ${metadata.code}" }
        val tree = JSONArray(metadata.text)
        val expected = (0 until tree.length()).map { tree.getJSONObject(it) }
            .first { it.getString("path") == spec.file }.getJSONObject("lfs").getString("oid")
        val digest = MessageDigest.getInstance("SHA-256")
        part.inputStream().use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != expected) {
            cancel(spec)
            return@withContext "Checksum match nahi hua, file delete kar di"
        }
        val target = File(dir, spec.file)
        if (target.exists()) target.delete()
        check(part.renameTo(target)) { "Rename failed" }
        markImported(spec.file, false)
        prefs.edit().remove(spec.file).apply()
        "Model verified & ready"
    }

    suspend fun import(uri: Uri): String = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var name = "model.litertlm"
        var total = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) total = c.getLong(1)
            }
        }
        val safe = File(name).name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        require(safe.endsWith(".litertlm", ignoreCase = true)) { "Sirf .litertlm file chalegi" }
        val finalName = if (safe.endsWith(".litertlm")) safe else safe.dropLast(9) + ".litertlm"
        val part = File(dir, "$finalName.part")
        val target = File(dir, finalName)
        importProgress.value = ImportProgress(finalName, 0, total)
        try {
            val stream = checkNotNull(resolver.openInputStream(uri)) { "File open nahi ho rahi" }
            stream.use { input ->
                val header = ByteArray(8)
                var headerBytes = 0
                while (headerBytes < header.size) {
                    val count = input.read(header, headerBytes, header.size - headerBytes)
                    when {
                        count > 0 -> headerBytes += count
                        count < 0 -> break
                        else -> {
                            val next = input.read()
                            if (next < 0) break
                            header[headerBytes++] = next.toByte()
                        }
                    }
                }
                require(headerBytes == header.size && String(header, Charsets.US_ASCII) == "LITERTLM") {
                    "Ye valid LiteRT-LM model nahi hai"
                }
                var copied = 8L
                var lastEmit = 0L
                part.outputStream().use { out ->
                    out.write(header)
                    val buffer = ByteArray(1 shl 20)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        copied += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit > 120) {
                            lastEmit = now
                            importProgress.value = ImportProgress(finalName, copied, total)
                        }
                    }
                }
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
            }
            markImported(finalName, true)
        } finally {
            part.delete()
            importProgress.value = null
        }
        "Imported $finalName"
    }
}
