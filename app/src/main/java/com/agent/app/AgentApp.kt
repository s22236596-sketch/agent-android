package com.agent.app

import android.app.Application
import android.content.ComponentCallbacks2
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateList

class AgentApp : Application() {
    lateinit var db: Db
    lateinit var llm: Llm
    lateinit var models: Models
    lateinit var secrets: Secrets
    lateinit var approvals: Approvals
    lateinit var mcp: McpManager
    lateinit var generator: Generator

    /** Unsent composer text and files per chat ("" is the new chat). */
    val drafts = mutableStateMapOf<String, String>()
    private val files = HashMap<String, SnapshotStateList<Att>>()
    fun attachments(chatId: String) = files.getOrPut(chatId) { mutableStateListOf() }

    override fun onCreate() {
        super.onCreate()
        Diag.init(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            Diag.log("crash", error)
            previous?.uncaughtException(thread, error)
        }
        db = Db(this).also { it.recover() }
        llm = Llm(this)
        models = Models(this)
        secrets = Secrets(this)
        approvals = Approvals()
        mcp = McpManager(this, secrets, approvals)
        generator = Generator(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Free the model only when the app is far in the background; active generation holds a foreground service.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && !generator.busy) llm.unload()
    }
}
