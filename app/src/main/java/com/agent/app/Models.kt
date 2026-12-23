package com.agent.app

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.URL
import java.security.MessageDigest

data class ModelSpec(val file: String, val repo: String, val label: String) {
    val url get() = "https://huggingface.co/$repo/resolve/main/$file"
}

val CATALOG = listOf(
    ModelSpec("gemma-4-E2B-it.litertlm", "litert-community/gemma-4-E2B-it-litert-lm", "Gemma 4 E2B • 2.5 GB • text, photo, audio"),
    ModelSpec("Qwen3-0.6B.litertlm", "litert-community/Qwen3-0.6B", "Low memory: Qwen3 0.6B • 0.6 GB • sirf text"),
)

class Models(private val context: Context) {
    val dir: File = File(context.getExternalFilesDir(null), "models").apply { mkdirs() }
    private val dm = context.getSystemService(DownloadManager::class.java)
    private val prefs = context.getSharedPreferences("models", Context.MODE_PRIVATE)

    fun installed(): List<File> = dir.listFiles { f -> f.name.endsWith(".litertlm") }?.sortedBy { it.name }.orEmpty()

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
                else -> if (total > 0) "${got * 100 / total}% (${got / 1_000_000} MB)" else "starting"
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
        val tree = JSONArray(URL("https://huggingface.co/api/models/${spec.repo}/tree/main").readText())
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
        check(part.renameTo(File(dir, spec.file))) { "Rename failed" }
        prefs.edit().remove(spec.file).apply()
        "Model verified"
    }

    suspend fun import(uri: Uri): String = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "model.litertlm"
        val safe = File(name).name
        require(safe.endsWith(".litertlm")) { "Sirf .litertlm file chalegi" }
        val part = File(dir, "$safe.part")
        try {
            resolver.openInputStream(uri)!!.use { input ->
                val header = ByteArray(8)
                require(input.read(header) == 8 && String(header) == "LITERTLM") { "Ye valid LiteRT-LM model nahi hai" }
                part.outputStream().use { out -> out.write(header); input.copyTo(out, 1 shl 20) }
            }
            check(part.renameTo(File(dir, safe))) { "Rename failed" }
        } finally {
            part.delete()
        }
        "Imported $safe"
    }
}
