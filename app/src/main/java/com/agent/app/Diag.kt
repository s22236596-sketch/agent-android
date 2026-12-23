package com.agent.app

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Local error log. Secrets are redacted and message or file contents are never passed in. */
object Diag {
    private var file: File? = null
    private val SECRET = Regex("(gh[pousr]_[A-Za-z0-9]{10,}|github_pat_[A-Za-z0-9_]{10,}|Bearer\\s+\\S+|(?i)(token|api[_-]?key|secret)=[^&\\s]+)")

    fun init(context: Context) {
        file = File(context.filesDir, "diagnostics.log")
    }

    fun redact(s: String) = s.replace(SECRET, "[redacted]")

    @Synchronized
    fun log(where: String, t: Throwable? = null) {
        val f = file ?: return
        val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
        if (f.length() > 200_000) f.writeText(f.readText().takeLast(100_000))
        f.appendText("$time ${redact(where)}${t?.let { "\n" + redact(it.stackTraceToString().take(3000)) } ?: ""}\n")
    }

    fun read(): String = file?.takeIf { it.exists() }?.readText().orEmpty()
    fun clear() { file?.delete() }
}
