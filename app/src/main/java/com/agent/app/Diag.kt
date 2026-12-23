package com.agent.app

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Local error log. Secrets are redacted and message or file contents are never passed in. */
object Diag {
    private var file: File? = null
    val count = MutableStateFlow(0)
    private val SECRET = Regex(
        "(gh[pousr]_[A-Za-z0-9]{10,}|github_pat_[A-Za-z0-9_]{10,}|sk-[A-Za-z0-9_-]{12,}|Bearer\\s+\\S+|" +
            "(?i)(access_token|refresh_token|client_secret|token|api[_-]?key|secret|code)=[^&\\s\"']+)"
    )

    fun init(context: Context) {
        file = File(context.filesDir, "diagnostics.log")
        count.value = runCatching { file?.readLines()?.count { it.matches(Regex("^\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2} .*")) } ?: 0 }.getOrDefault(0)
    }

    fun redact(s: String) = s.replace(SECRET, "[redacted]")

    @Synchronized
    fun log(where: String, t: Throwable? = null) {
        val f = file ?: return
        val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
        if (f.length() > 200_000) f.writeText(f.readText().takeLast(100_000))
        f.appendText("$time ${redact(where)}${t?.let { "\n" + redact(it.stackTraceToString().take(3000)) } ?: ""}\n")
        count.update { it + 1 }
    }

    fun read(): String = file?.takeIf { it.exists() }?.readText().orEmpty()
    fun clear() {
        file?.delete()
        count.value = 0
    }
}
